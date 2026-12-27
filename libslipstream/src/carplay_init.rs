use deku::prelude::*;
use iap2_proto::{
    error::Iap2Error,
    iap2::{Iap2, Stream},
    ops::{
        control::{
            ControlMessage, ControlMessageId, ControlMessageSet, GetParam, Parameter, ParameterId,
            TryFromParam,
        },
        ea::EaFrame,
    },
    packet::ControlByte,
    stream::SessionType,
};
use std::net::{IpAddr, SocketAddr};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::sync::{mpsc, oneshot};
use tokio::time::Instant;
use tokio_util::sync::CancellationToken;
use uuid::Uuid;

/// Epoch seconds, minutes east of UTC, DST flag.
fn local_time() -> (u64, u16, u8) {
    let now = chrono::Local::now();
    let secs = now.timestamp().max(0) as u64;
    let offset_minutes = ((now.offset().local_minus_utc() / 60) as i16) as u16;
    (secs, offset_minutes, 0)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TouchEventType {
    Down,
    Motion,
    Up,
}

#[derive(Debug, Clone)]
pub struct TouchEvent {
    pub event_type: TouchEventType,
    pub slot: u32,
    pub x: f64,
    pub y: f64,
}

/// Coprocessor 3.0 (ECC) signs SHA-256 digests, 2.0C (RSA) SHA-1.
const SHA256_CHALLENGE_LEN: usize = 32;
const SHA1_CHALLENGE_LEN: usize = 20;

/// DER body of 1.2.840.10045.
const OID_ANSI_X962_EC: &[u8] = &[0x2a, 0x86, 0x48, 0xce, 0x3d];

/// A mismatched length kills the link.
fn challenge_len_for_certificate(certificate: &[u8]) -> usize {
    if certificate
        .windows(OID_ANSI_X962_EC.len())
        .any(|window| window == OID_ANSI_X962_EC)
    {
        SHA256_CHALLENGE_LEN
    } else {
        SHA1_CHALLENGE_LEN
    }
}

fn other_challenge_len(len: usize) -> usize {
    if len == SHA256_CHALLENGE_LEN {
        SHA1_CHALLENGE_LEN
    } else {
        SHA256_CHALLENGE_LEN
    }
}

const MSG_DEVICE_INFORMATION_UPDATE: u16 = 0x4E09;
const MSG_CARPLAY_AVAILABILITY: u16 = 0x4300;

#[derive(Debug, Clone)]
pub struct WifiCredentials {
    pub ssid: String,
    pub passphrase: Option<String>,
    pub bssid: Option<String>,
    /// From 0x4301 only. Lacks the scope id, which the caller attaches.
    pub airplay: Option<SocketAddr>,
    /// Lets us pair-verify with accessories that never send an invite.
    pub pairing_id: Option<Uuid>,
}

/// As it identifies itself, before it authenticates.
#[derive(Debug, Clone)]
pub struct Accessory {
    pub name: String,
    pub model: Option<String>,
    pub manufacturer: Option<String>,
    pub vehicle: Option<String>,
    pub firmware: Option<String>,
    pub hardware: Option<String>,
}

fn group_string(data: &[u8], id: ParameterId) -> Option<String> {
    let mut rest = data;
    while rest.len() >= 4 {
        let len = u16::from_be_bytes([rest[0], rest[1]]) as usize;
        let pid = u16::from_be_bytes([rest[2], rest[3]]);
        if len < 4 || len > rest.len() {
            return None;
        }
        if pid == id.0 {
            return String::try_from_param(&rest[4..len]);
        }
        rest = &rest[len..];
    }
    None
}

const DEFAULT_AIRPLAY_PORT: u16 = 7000;
/// An accessory that keeps re-SYNing is better off with a fresh channel.
const MAX_RESYNCS: u8 = 3;
/// How long an accessory that signed nothing has to send its WiFi config; a bike takes about 3 s.
const UNSIGNED_WIFI_CONFIG_WAIT: Duration = Duration::from_secs(10);

/// The WiFi config carries the Bluetooth address, as an iPhone's does, not the WiFi MAC.
#[derive(Debug, Clone)]
pub struct DeviceIdentity {
    pub name: String,
    pub bluetooth_address: String,
}

enum SessionPhase {
    Auth,
    WaitingForWifiConfig,
    /// Authentication fails if the wait ends without the config.
    WaitingUnsigned { until: Instant },
    EaReady,
}

pub struct CarplayInit<S: Stream> {
    pub iap2: Iap2<S>,
    pub wifi_tx: mpsc::Sender<WifiCredentials>,
    accessory_tx: mpsc::Sender<Accessory>,
    identity: DeviceIdentity,
    phase: SessionPhase,
    ea_session_id: u8,
    /// Empty means the older dialect.
    accepted_messages: Vec<u16>,
    challenge_len: usize,
    /// One retry at the other length: a certificate can misstate its coprocessor's digest.
    challenge_retried: bool,
    ready_tx: Option<oneshot::Sender<()>>,
    resyncs: u8,
    /// After this, losing the link is the expected ending.
    handover: CancellationToken,
}

impl<S: Stream> CarplayInit<S> {
    pub fn new(
        iap2: Iap2<S>,
        accessory_tx: mpsc::Sender<Accessory>,
        wifi_tx: mpsc::Sender<WifiCredentials>,
        ready_tx: oneshot::Sender<()>,
        identity: DeviceIdentity,
        handover: CancellationToken,
    ) -> Self {
        CarplayInit {
            iap2,
            wifi_tx,
            accessory_tx,
            identity,
            phase: SessionPhase::Auth,
            ea_session_id: 0,
            accepted_messages: Vec::new(),
            challenge_len: 0,
            challenge_retried: false,
            ready_tx: Some(ready_tx),
            resyncs: 0,
            handover,
        }
    }

    fn accepts(&self, message_id: u16) -> bool {
        self.accepted_messages.contains(&message_id)
    }

    pub async fn run(&mut self) -> Result<(), Iap2Error> {
        let result = self.run_inner().await;
        // Otherwise the accessory waits out its retransmit timeout before re-SYNing.
        if !matches!(&result, Err(Iap2Error::LinkReset)) && !self.handover.is_cancelled() {
            let _ = self.iap2.send_reset().await;
        }
        match result {
            Err(e) if self.unsigned_deadline().is_some() => {
                tracing::error!("Accessory signed nothing and sent no WiFi config ({e:?})");
                Err(Iap2Error::AuthenticationFailed)
            }
            result => result,
        }
    }

    fn unsigned_deadline(&self) -> Option<Instant> {
        match self.phase {
            SessionPhase::WaitingUnsigned { until } => Some(until),
            _ => None,
        }
    }

    async fn run_inner(&mut self) -> Result<(), Iap2Error> {
        self.do_identification().await?;

        let mut handed_over = false;
        loop {
            let unsigned_deadline = self.unsigned_deadline();
            tokio::select! {
                packet = self.iap2.receive_packet() => {
                    let packet = match packet {
                        Ok(packet) => packet,
                        // The accessory drops RFCOMM once AirPlay connects.
                        Err(e) if handed_over => {
                            tracing::info!("Accessory closed the iAP2 link after the handover ({e})");
                            return Ok(());
                        }
                        Err(e) => return Err(e),
                    };
                    if packet.header.control.syn {
                        // Before the EA session is up nothing depends on the old link.
                        if self.ready_tx.is_none()
                            || self.resyncs == MAX_RESYNCS
                            || unsigned_deadline.is_some()
                        {
                            tracing::warn!("Accessory re-sent SYN mid-session; ending");
                            return Err(Iap2Error::LinkReset);
                        }
                        self.resyncs += 1;
                        tracing::warn!("Accessory re-sent SYN mid-session; renegotiating");
                        self.iap2.resync(packet).await?;
                        self.phase = SessionPhase::Auth;
                        self.accepted_messages.clear();
                        self.challenge_len = 0;
                        self.challenge_retried = false;
                        self.do_identification().await?;
                        continue;
                    }
                    if let Err(e) = self.dispatch_packet(packet).await {
                        tracing::warn!("Dispatch error: {e}");
                    }
                }
                _ = tokio::time::sleep_until(unsigned_deadline.unwrap_or_else(Instant::now)),
                    if unsigned_deadline.is_some() =>
                {
                    return Err(Iap2Error::AuthenticationFailed);
                }
                // Only the wait is in the select, so maintain() is never cancelled midway.
                _ = self.iap2.wait_for_link_work() => {
                    self.iap2.maintain().await?;
                }
                // Guarded: a cancelled token stays ready.
                _ = self.handover.cancelled(), if !handed_over => {
                    handed_over = true;
                    tracing::info!("Handover complete; the accessory drops Bluetooth from here");
                }
            }
        }
    }

    async fn do_identification(&mut self) -> Result<(), Iap2Error> {
        tracing::debug!("Sending StartIdentification");
        self.send_ctrl(ControlMessage::start_identification()).await
    }

    async fn send_challenge(&mut self, len: usize) -> Result<(), Iap2Error> {
        let seed = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos();
        let mut challenge = vec![0u8; len];
        let mut state = seed;
        for byte in challenge.iter_mut() {
            state = state
                .wrapping_mul(6364136223846793005)
                .wrapping_add(1442695040888963407);
            *byte = (state >> 32) as u8;
        }
        self.challenge_len = len;
        self.send_ctrl(ControlMessage::authentication_challenge(&challenge))
            .await
    }

    async fn dispatch_packet(
        &mut self,
        packet: iap2_proto::packet::Packet,
    ) -> Result<(), Iap2Error> {
        let session_id = packet.header.session_id;
        let session_table = self.iap2.session_table.lock().await;
        let entry = session_table.get(session_id).cloned();
        drop(session_table);

        match entry {
            Some(entry) if entry.session_type == SessionType::Control => {
                self.handle_control(&packet.payload).await
            }
            Some(entry) if entry.session_type == SessionType::ExternalAccessory => {
                self.handle_ea(&packet.payload).await
            }
            _ => {
                tracing::warn!(session_id, "Unknown session");
                Ok(())
            }
        }
    }

    async fn handle_control(&mut self, payload: &[u8]) -> Result<(), Iap2Error> {
        tracing::trace!("Control payload size: {0}", payload.len());
        let (_, set) = ControlMessageSet::from_bytes((payload, 0))?;
        tracing::trace!("{:?}", set);
        for msg in set.messages {
            self.handle_control_message(msg).await?;
        }
        Ok(())
    }

    async fn send_ctrl(&self, message: ControlMessage) -> Result<(), Iap2Error> {
        let payload = message.to_bytes()?;
        let session_id = self.iap2.control_session_id().await?;
        self.iap2
            .send_packet(ControlByte::with_ack(), session_id, payload)
            .await
    }

    async fn handle_control_message(&mut self, msg: ControlMessage) -> Result<(), Iap2Error> {
        tracing::debug!(
            "Control message: {:?}, {} params",
            msg.message_id,
            msg.parameters.len()
        );

        match msg.message_id {
            ControlMessageId::IdentificationInformation => {
                let name = msg
                    .parameters
                    .get_param::<String>(ParameterId::ACCESSORY_NAME)
                    .or_else(|| {
                        msg.parameters
                            .get_param::<String>(ParameterId::DISPLAY_NAME)
                    })
                    .unwrap_or_else(|| String::from("Unknown"));
                let model = msg.parameters.get_param::<String>(ParameterId::MODEL_IDENTIFIER);
                let manufacturer = msg.parameters.get_param::<String>(ParameterId::MANUFACTURER);
                let vehicle = msg
                    .parameters
                    .iter()
                    .find(|p| p.id == ParameterId::VEHICLE_INFORMATION)
                    .and_then(|p| group_string(&p.data, ParameterId::VEHICLE_DISPLAY_NAME));
                let ids: Vec<u16> = msg.parameters.iter().map(|p| p.id.0).collect();
                let firmware = msg.parameters.get_param::<String>(ParameterId::FIRMWARE_VERSION);
                let hardware = msg.parameters.get_param::<String>(ParameterId::HARDWARE_VERSION);
                tracing::info!(
                    ?model,
                    ?manufacturer,
                    ?vehicle,
                    ?firmware,
                    ?hardware,
                    ?ids,
                    "Accessory identified: {}",
                    name
                );
                let _ = self.accessory_tx.try_send(Accessory {
                    name,
                    model,
                    manufacturer,
                    vehicle,
                    firmware,
                    hardware,
                });
                self.accepted_messages = msg
                    .parameters
                    .get_param::<Vec<u16>>(ParameterId::MESSAGES_RECEIVED_FROM_DEVICE)
                    .unwrap_or_default();
                tracing::debug!(
                    "Accessory accepts message ids: {:04x?}",
                    self.accepted_messages
                );
                tracing::debug!(
                    "Accessory sends message ids: {:04x?}",
                    msg.parameters
                        .get_param::<Vec<u16>>(ParameterId::MESSAGES_SENT_BY_ACCESSORY)
                        .unwrap_or_default()
                );
                self.send_ctrl(ControlMessage::identification_accepted())
                    .await?;
                self.send_ctrl(ControlMessage::request_auth_certificate_serial())
                    .await?;
            }
            ControlMessageId::AccessoryAuthenticationSerialNumber => {
                tracing::debug!("Received accessory serial number");
                self.send_ctrl(ControlMessage::request_auth_certificate())
                    .await?;
            }
            ControlMessageId::AuthenticationCertificate => {
                let certificate = msg
                    .parameters
                    .get_param::<Vec<u8>>(ParameterId::AUTH_DATA)
                    .unwrap_or_default();
                let len = challenge_len_for_certificate(&certificate);
                tracing::info!(
                    "Received authentication certificate ({} bytes, auth IC {}); challenging \
                     with {} bytes",
                    certificate.len(),
                    if len == SHA256_CHALLENGE_LEN {
                        "3.0 (ECC)"
                    } else {
                        "2.0C (RSA)"
                    },
                    len
                );
                self.send_challenge(len).await?;
            }
            ControlMessageId::AuthenticationResponse => {
                let signature = msg
                    .parameters
                    .get_param::<Vec<u8>>(ParameterId::AUTH_DATA)
                    .unwrap_or_default();
                if signature.is_empty() {
                    if !self.challenge_retried {
                        let other = other_challenge_len(self.challenge_len);
                        tracing::warn!(
                            "Accessory returned an empty AuthenticationResponse to our {}-byte \
                             challenge; retrying with {} bytes",
                            self.challenge_len,
                            other
                        );
                        self.challenge_retried = true;
                        return self.send_challenge(other).await;
                    }
                    tracing::warn!(
                        "Accessory returned an empty AuthenticationResponse to {}- and {}-byte \
                         challenges; proceeding unsigned",
                        other_challenge_len(self.challenge_len),
                        self.challenge_len
                    );
                    self.phase = SessionPhase::WaitingUnsigned {
                        until: Instant::now() + UNSIGNED_WIFI_CONFIG_WAIT,
                    };
                } else {
                    tracing::info!(
                        "Authentication complete ({} byte signature)",
                        signature.len()
                    );
                    self.phase = SessionPhase::WaitingForWifiConfig;
                }
                self.send_ctrl(ControlMessage::authentication_succeeded())
                    .await?;
                // Undeclared, it drops the session.
                if self.accepts(MSG_DEVICE_INFORMATION_UPDATE) {
                    self.send_ctrl(ControlMessage::device_information_update(
                        &self.identity.name,
                    ))
                    .await?;
                }
                if self.accepts(MSG_CARPLAY_AVAILABILITY) {
                    tracing::debug!("Declaring CarPlay availability (0x4300)");
                    self.send_ctrl(ControlMessage::carplay_availability(
                        &self.identity.bluetooth_address,
                    ))
                    .await?;
                } else {
                    tracing::debug!("Requesting WiFi config (0x5702, flat)");
                    self.send_ctrl(ControlMessage::request_accessory_wifi_config())
                        .await?;
                }
            }
            ControlMessageId::RequestAppLaunch
            | ControlMessageId::StatusExternalAccessoryProtocolSession => {
                tracing::info!("Received EA session request");
                self.ea_session_id = match msg
                    .parameters
                    .get_param::<u32>(ParameterId::SESSION_IDENTIFIER)
                {
                    Some(v) if v <= 0xFF => v as u8,
                    _ => 2,
                };
                let payload = ControlMessage::start_ea_session("com.apple.carplay");
                self.send_ctrl(payload).await?;
                tracing::info!("Started EA session");
                self.phase = SessionPhase::EaReady;
                if let Some(tx) = self.ready_tx.take() {
                    // The link goes quiet during AirPlay setup.
                    self.iap2.set_keepalive_enabled(true).await;
                    let _ = tx.send(());
                }
            }
            ControlMessageId::AccessoryWiFiConfigurationInformation
            | ControlMessageId::CarPlayStartSession => {
                tracing::debug!("Received {:?}", msg.message_id);
                let grouped = msg.message_id == ControlMessageId::CarPlayStartSession;
                let creds = if grouped {
                    let group = msg
                        .parameters
                        .get_param::<Vec<Parameter>>(ParameterId::WIFI_CONFIG_GROUP)
                        .unwrap_or_default();
                    let port = msg
                        .parameters
                        .get_param::<u32>(ParameterId::WIFI_CONFIG_PORT)
                        .and_then(|p| u16::try_from(p).ok())
                        .unwrap_or(DEFAULT_AIRPLAY_PORT);
                    let airplay = group
                        .get_param::<String>(ParameterId::WIFI_CONFIG_IPV6)
                        .and_then(|a| match a.parse::<IpAddr>() {
                            Ok(ip) => Some(SocketAddr::new(ip, port)),
                            Err(e) => {
                                tracing::warn!("Accessory AirPlay address {a:?} unparseable: {e}");
                                None
                            }
                        });
                    match airplay {
                        Some(addr) => tracing::info!("Accessory AirPlay endpoint: {addr}"),
                        None => tracing::warn!(
                            "Accessory gave no AirPlay address; will have to discover it"
                        ),
                    }
                    if let Some(v) = msg
                        .parameters
                        .get_param::<String>(ParameterId::WIFI_CONFIG_VERSION)
                    {
                        tracing::debug!("Accessory firmware version: {}", v);
                    }
                    if let Some(ch) = group.get_param::<u8>(ParameterId::WIFI_CONFIG_CHANNEL) {
                        tracing::info!("Accessory WiFi: channel={}", ch);
                    }
                    let pairing_id = msg
                        .parameters
                        .get_param::<String>(ParameterId::WIFI_CONFIG_UUID)
                        .and_then(|u| Uuid::parse_str(&u).ok());
                    group
                        .get_param::<String>(ParameterId::WIFI_CONFIG_SSID)
                        .map(|ssid| WifiCredentials {
                            ssid,
                            passphrase: group
                                .get_param::<String>(ParameterId::WIFI_CONFIG_PASSPHRASE),
                            bssid: msg
                                .parameters
                                .get_param::<String>(ParameterId::WIFI_CONFIG_MAC),
                            airplay,
                            pairing_id,
                        })
                } else {
                    // Parameters 3 and 4 here aren't a BSSID.
                    msg.parameters
                        .get_param::<String>(ParameterId::SSID)
                        .map(|ssid| WifiCredentials {
                            ssid,
                            passphrase: msg.parameters.get_param::<String>(ParameterId::PASSPHRASE),
                            bssid: None,
                            airplay: None,
                            pairing_id: None,
                        })
                };
                if let Some(creds) = creds {
                    tracing::info!("Accessory WiFi: ssid={}", creds.ssid);
                    if let Some(ref pw) = creds.passphrase {
                        // Logs leave the device.
                        tracing::info!("Accessory WiFi: passphrase of {} chars", pw.chars().count());
                    }
                    if let Some(ref b) = creds.bssid {
                        tracing::info!("Accessory WiFi: bssid={}", b);
                    }
                    let _ = self.wifi_tx.try_send(creds);
                } else {
                    tracing::warn!("{:?} carried no SSID", msg.message_id);
                    for p in &msg.parameters {
                        let id = p.id.raw();
                        tracing::info!(
                            "  WiFi param 0x{id:04x}: {} bytes: {:02x?}",
                            p.data.len(),
                            p.data
                        );
                    }
                }
                // The EA session waits for the accessory to ask.
                if !matches!(self.phase, SessionPhase::EaReady) {
                    let (secs, offset_minutes, dst) = local_time();
                    self.send_ctrl(ControlMessage::device_time_update(
                        secs,
                        offset_minutes,
                        dst,
                    ))
                    .await?;
                    self.send_ctrl(ControlMessage::device_language_update("en"))
                        .await?;
                    self.send_ctrl(ControlMessage::wireless_carplay_update(true))
                        .await?;
                    tracing::info!("Sent time, language and wireless-CarPlay updates");
                    self.phase = SessionPhase::EaReady;
                }
                if let Some(tx) = self.ready_tx.take() {
                    self.iap2.set_keepalive_enabled(true).await;
                    let _ = tx.send(());
                }
            }
            ControlMessageId::RequestWiFiInformation => {
                tracing::info!("Accessory requested WiFi information");
                if let Some(ssid) = msg.parameters.get_param::<String>(ParameterId::SSID) {
                    let passphrase = msg
                        .parameters
                        .get_param::<String>(ParameterId::PASSPHRASE)
                        .unwrap_or_default();
                    let bssid = msg.parameters.get_param::<String>(ParameterId::BSSID);
                    let creds = WifiCredentials {
                        ssid,
                        passphrase: Some(passphrase),
                        bssid,
                        airplay: None,
                        pairing_id: None,
                    };
                    let _ = self.wifi_tx.send(creds).await;
                }
                let payload = ControlMessage::wifi_information("Slipstream-WiFi", "slipstream123");
                self.send_ctrl(payload).await?;
            }
            ControlMessageId::StartNowPlayingUpdates => {
                tracing::debug!("Accessory requested now playing updates");
                self.send_ctrl(ControlMessage::now_playing_update()).await?;
            }
            ControlMessageId::WirelessCarPlayUpdate => {
                tracing::debug!("Received WirelessCarPlayUpdate");
                for p in &msg.parameters {
                    let id = p.id.raw();
                    tracing::info!(
                        "  WirelessCarPlay param 0x{id:04x}: {:?} bytes",
                        p.data.len()
                    );
                }
                self.send_ctrl(ControlMessage::wireless_carplay_update(true))
                    .await?;
            }
            ControlMessageId::BluetoothComponentInformation => {
                tracing::debug!("Received BluetoothComponentInformation");
            }
            ControlMessageId::DeviceInformationUpdate => {
                tracing::debug!("Received DeviceInformationUpdate");
            }
            ControlMessageId::DeviceTimeUpdate
            | ControlMessageId::DeviceLanguageUpdate
            | ControlMessageId::DeviceUUIDUpdate => {
                tracing::debug!("Received device info update: {:?}", msg.message_id);
            }
            _ => {
                tracing::info!(
                    "Unhandled control message: {:?} {:?}",
                    msg.message_id,
                    msg.parameters
                );
            }
        }
        Ok(())
    }

    async fn handle_ea(&mut self, payload: &[u8]) -> Result<(), Iap2Error> {
        // Touch comes over AirPlay HID.
        let _ = EaFrame::from_bytes(payload);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn unhex(s: &str) -> Vec<u8> {
        (0..s.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap())
            .collect()
    }

    /// Coprocessor 2.0C.
    const RSA_CERTIFICATE_PREFIX: &str = concat!(
        "3082038806092a864886f70d010702a0820379308203750201013100300b",
        "06092a864886f70d010701a082035d3082035930820241a003020102020f2222",
        "aa180511aa06aa5392aa151525300d06092a864886f70d010105050030818331",
        "0b300906035504061302555331133011060355040a130a4170706c6520496e63",
        "2e31263024060355040b131d4170706c",
    );

    /// Coprocessor 3.0.
    const ECC_CERTIFICATE_PREFIX: &str = concat!(
        "3082025d06092a864886f70d010702a082024e3082024a0201013100300b",
        "06092a864886f70d010701a08202303082022c308201d1a003020102021024fb",
        "0606902e707205d314b0059a193d300a06082a8648ce3d040302308189310b30",
        "0906035504061302555331133011060355040a130a4170706c6520496e632e31",
        "263024060355040b131d4170706c6520",
    );

    #[test]
    fn challenge_length_follows_certificate_key_type() {
        assert_eq!(
            challenge_len_for_certificate(&unhex(RSA_CERTIFICATE_PREFIX)),
            SHA1_CHALLENGE_LEN
        );
        assert_eq!(
            challenge_len_for_certificate(&unhex(ECC_CERTIFICATE_PREFIX)),
            SHA256_CHALLENGE_LEN
        );
    }

    /// The longer challenge hangs 2.0C.
    #[test]
    fn missing_certificate_falls_back_to_the_shorter_challenge() {
        assert_eq!(challenge_len_for_certificate(&[]), SHA1_CHALLENGE_LEN);
    }

    /// What an accessory that can't sign does once told it authenticated.
    #[derive(Clone, Copy, PartialEq)]
    enum Unsigned {
        Silent,
        HangsUp,
        SendsWifi,
    }

    /// Identifies, then answers challenges unsigned; returns their lengths.
    async fn accessory_that_cannot_sign(
        mut link: tokio::io::DuplexStream,
        then: Unsigned,
    ) -> Vec<usize> {
        use iap2_proto::packet::{Frame, Packet};
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        // SYN at seq 0xa8, control session id 1.
        link.write_all(&unhex("ff5a001780a8000068017fffff07d003e81e0601000299"))
            .await
            .unwrap();
        let mut seq = 0xa8;
        let mut challenges = Vec::new();
        let mut unread = Vec::new();
        let mut chunk = [0u8; 1024];
        while let Ok(n @ 1..) = link.read(&mut chunk).await {
            unread.extend_from_slice(&chunk[..n]);
            while let Ok((frame, len)) = Frame::read(&unread) {
                unread.drain(..len);
                let Frame::Iap2(packet) = frame else { continue };
                let message = if packet.payload.is_empty() || packet.header.control.syn {
                    None
                } else {
                    Some(ControlMessage::from_bytes((&packet.payload, 0)).unwrap().1)
                };
                let reply = match message.as_ref().map(|m| m.message_id) {
                    Some(ControlMessageId::StartIdentification) => Some(ControlMessage::new(
                        ControlMessageId::IdentificationInformation,
                        vec![
                            Parameter::new(ParameterId::ACCESSORY_NAME, &b"Bike\0"[..]),
                            Parameter::new(ParameterId::FIRMWARE_VERSION, &b"02.00.00\0"[..]),
                            Parameter::new(
                                ParameterId::MESSAGES_RECEIVED_FROM_DEVICE,
                                &[0x4e, 0x09, 0x43, 0x00][..],
                            ),
                        ],
                    )),
                    Some(ControlMessageId::RequestAuthenticationCertificate) => {
                        Some(ControlMessage::new(
                            ControlMessageId::AuthenticationCertificate,
                            vec![Parameter::new(
                                ParameterId::AUTH_DATA,
                                &unhex(ECC_CERTIFICATE_PREFIX)[..],
                            )],
                        ))
                    }
                    Some(ControlMessageId::RequestAuthenticationChallengeResponse) => {
                        let challenge = message
                            .unwrap()
                            .parameters
                            .get_param::<Vec<u8>>(ParameterId::AUTH_DATA)
                            .unwrap();
                        challenges.push(challenge.len());
                        Some(ControlMessage::new(
                            ControlMessageId::AuthenticationResponse,
                            vec![],
                        ))
                    }
                    Some(ControlMessageId::CarPlayAvailability) => match then {
                        Unsigned::Silent => None,
                        Unsigned::HangsUp => return challenges,
                        Unsigned::SendsWifi => Some(ControlMessage::new(
                            ControlMessageId::CarPlayStartSession,
                            vec![Parameter::new(
                                ParameterId::WIFI_CONFIG_GROUP,
                                vec![Parameter::new(ParameterId::WIFI_CONFIG_SSID, "Bike")],
                            )],
                        )),
                    },
                    _ => None,
                };
                let (session, payload) = match reply {
                    Some(reply) => {
                        seq += 1;
                        (1, reply.to_bytes().unwrap())
                    }
                    None if packet.header.control.syn => (0, vec![]),
                    None => continue,
                };
                let packet =
                    Packet::new(ControlByte::with_ack(), seq, packet.header.seq, session, payload);
                link.write_all(&Frame::Iap2(packet).to_bytes().unwrap())
                    .await
                    .unwrap();
            }
        }
        challenges
    }

    struct UnsignedRun {
        /// None while still running, past the unsigned wait.
        result: Option<Result<(), Iap2Error>>,
        accessory: Accessory,
        wifi: Option<WifiCredentials>,
        challenges: Vec<usize>,
    }

    async fn run_unsigned(then: Unsigned) -> UnsignedRun {
        let (ours, theirs) = tokio::io::duplex(8192);
        let accessory = tokio::spawn(accessory_that_cannot_sign(theirs, then));
        let (accessory_tx, mut accessory_rx) = mpsc::channel(1);
        let (wifi_tx, mut wifi_rx) = mpsc::channel(1);
        let limit = UNSIGNED_WIFI_CONFIG_WAIT + Duration::from_secs(5);
        let result = tokio::time::timeout(limit, async {
            let (ready_tx, _ready_rx) = oneshot::channel();
            let identity = DeviceIdentity {
                name: "phone".into(),
                bluetooth_address: "00:11:22:33:44:55".into(),
            };
            let iap2 = Iap2::start(ours).await.unwrap();
            CarplayInit::new(
                iap2,
                accessory_tx,
                wifi_tx,
                ready_tx,
                identity,
                CancellationToken::new(),
            )
            .run()
            .await
        })
        .await
        .ok();
        UnsignedRun {
            result,
            accessory: accessory_rx.recv().await.expect("it identified itself"),
            wifi: wifi_rx.recv().await,
            challenges: accessory.await.unwrap(),
        }
    }

    #[tokio::test(start_paused = true)]
    async fn an_unsigned_accessory_that_stays_silent_fails_authentication() {
        let run = run_unsigned(Unsigned::Silent).await;
        assert_eq!(run.accessory.name, "Bike");
        assert_eq!(run.accessory.firmware.as_deref(), Some("02.00.00"));
        assert_eq!(run.accessory.hardware, None);
        assert_eq!(run.challenges, [SHA256_CHALLENGE_LEN, SHA1_CHALLENGE_LEN]);
        assert!(run.wifi.is_none());
        assert!(
            matches!(run.result, Some(Err(Iap2Error::AuthenticationFailed))),
            "{:?}",
            run.result
        );
    }

    #[tokio::test(start_paused = true)]
    async fn an_unsigned_accessory_that_hangs_up_fails_authentication() {
        let run = run_unsigned(Unsigned::HangsUp).await;
        assert!(
            matches!(run.result, Some(Err(Iap2Error::AuthenticationFailed))),
            "{:?}",
            run.result
        );
    }

    #[tokio::test(start_paused = true)]
    async fn an_unsigned_accessory_that_sends_its_wifi_carries_on() {
        let run = run_unsigned(Unsigned::SendsWifi).await;
        assert_eq!(run.wifi.expect("credentials").ssid, "Bike");
        assert!(run.result.is_none(), "{:?}", run.result);
    }
}

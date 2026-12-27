//! One CarPlay connection, the app's side behind [`Platform`].

use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use backon::{ConstantBuilder, Retryable};
use catplay_carplay::video::AvccConfig;
use eyre::{Result, eyre};
use iap2_proto::error::Iap2Error;
use iap2_proto::iap2::Iap2;
use libslipstream::access_unit::{NAL_SIZE_LEN, split_access_unit};
use libslipstream::airplay::{AirPlayConnection, EncodedFrame, MediaAudioConfig, VideoCodec};
use libslipstream::carplay_ctrl::wait_for_carplay_ctrl_probe;
use libslipstream::carplay_init::{
    Accessory, CarplayInit, DeviceIdentity, TouchEvent, WifiCredentials,
};
use tokio::net::UnixStream;
use tokio::sync::{mpsc, oneshot};
use tokio_util::sync::CancellationToken;
use tokio_util::task::AbortOnDropHandle;

/// An ordinary end: stopped, or the accessory went away. Not reported as an error.
#[derive(Debug)]
pub struct Ended(pub String);

impl std::fmt::Display for Ended {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for Ended {}

/// The accessory couldn't sign our challenge, already reported as an error.
#[derive(Debug)]
pub struct Unauthenticated;

impl std::fmt::Display for Unauthenticated {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("Accessory failed authentication")
    }
}

impl std::error::Error for Unauthenticated {}

/// What the app does for a session. Called from runtime threads; none of these may block.
pub trait Platform: Send + Sync + 'static {
    fn identified(&self, accessory: &Accessory);
    /// Join the accessory's AP, answering through [`SessionCtl::wifi_joined`].
    fn join_wifi(&self, creds: &WifiCredentials);
    /// Ask the platform to capture media playback and feed samples to [`SessionCtl::push_audio`].
    fn start_audio(&self, audio: &MediaAudioConfig);
    fn stop_audio(&self);
    /// Start encoding at the accessory's size, feeding [`SessionCtl::push_frame`].
    fn start_video(&self, video: &VideoConfig);
    fn request_keyframe(&self);
    fn touch(&self, event: &TouchEvent);
    /// A key from the accessory's switchgear, as an Android key code going down or up.
    fn key(&self, event: libslipstream::hid::KeyEvent);
}

/// The stream the accessory wants, and where on it the app's picture goes.
#[derive(Debug, Clone)]
pub struct VideoConfig {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    /// The part of the panel left to us; the whole of it when the accessory reserves nothing.
    pub view: (u32, u32, u32, u32),
    pub codec: VideoCodec,
    /// The panel's pixels per inch; 0 where the accessory doesn't say.
    pub dpi: f32,
}

/// Where the app's WiFi join landed.
pub struct JoinedWifi {
    pub iface: String,
    pub mac: String,
}

struct FrameSink {
    tx: mpsc::Sender<EncodedFrame>,
    codec: VideoCodec,
    /// Set by a keyframe request: the next keyframe carries the parameter sets.
    answer_with_config: Arc<AtomicBool>,
    /// The encoder's last parameter sets, for a keyframe that arrives without its own.
    parameter_sets: Vec<u8>,
}

/// The app's handle on a running session.
#[derive(Default)]
pub struct SessionCtl {
    wifi: Mutex<Option<oneshot::Sender<Result<JoinedWifi, String>>>>,
    video: Mutex<Option<FrameSink>>,
    audio: Mutex<Option<mpsc::Sender<Vec<i16>>>>,
    dropped_audio_chunks: AtomicU64,
    pub cancel: CancellationToken,
}

impl SessionCtl {
    pub fn wifi_joined(&self, result: Result<JoinedWifi, String>) {
        if let Some(tx) = self.wifi.lock().unwrap().take() {
            let _ = tx.send(result);
        }
    }

    fn prepare_audio_capture(&self) -> mpsc::Receiver<Vec<i16>> {
        let (audio_tx, audio_rx) = mpsc::channel(16);
        *self.audio.lock().unwrap() = Some(audio_tx);
        audio_rx
    }

    pub fn audio_capture_status(&self, result: Result<(), String>) {
        match result {
            Ok(()) => tracing::info!("Android media playback capture started"),
            Err(e) => tracing::warn!("Android media playback capture unavailable: {e}"),
        }
    }

    pub fn push_audio(&self, samples: &[i16]) {
        let Some(tx) = self.audio.lock().unwrap().as_ref().cloned() else {
            return;
        };
        match tx.try_send(samples.to_vec()) {
            Ok(()) => {}
            Err(mpsc::error::TrySendError::Full(_)) => {
                let dropped = self.dropped_audio_chunks.fetch_add(1, Ordering::Relaxed) + 1;
                if dropped == 1 || dropped.is_multiple_of(100) {
                    tracing::warn!(
                        dropped,
                        "Dropping captured audio chunks to keep stream latency bounded"
                    );
                }
            }
            Err(mpsc::error::TrySendError::Closed(_)) => {
                tracing::debug!("Audio capture stopped: receiver closed");
            }
        }
    }

    fn stop_audio_capture(&self) {
        self.audio.lock().unwrap().take();
    }

    /// One encoder output buffer, Annex-B. Blocks while the stream is backed up, which is the
    /// encoder's cue to drop frames.
    pub fn push_frame(&self, data: &[u8], keyframe: bool, codec_config: bool) {
        let (tx, frame) = {
            let mut video = self.video.lock().unwrap();
            let Some(sink) = video.as_mut() else { return };
            let au = split_access_unit(data, sink.codec);
            if !au.parameter_sets.is_empty() {
                if au.parameter_sets != sink.parameter_sets {
                    // To set against a reference stream when a device shows nothing.
                    tracing::info!(sets = ?au.parameter_sets, "Encoder parameter sets");
                }
                sink.parameter_sets = au.parameter_sets;
            }
            if codec_config || au.data.is_empty() {
                return;
            }
            let config = (keyframe
                && !sink.parameter_sets.is_empty()
                && sink.answer_with_config.swap(false, Ordering::Relaxed))
            .then(|| AvccConfig {
                nal_size_len: NAL_SIZE_LEN,
                sps_pps: sink.parameter_sets.clone(),
            });
            if config.is_some() {
                tracing::debug!("Keyframe sent with the parameter sets");
            }
            let frame = EncodedFrame {
                data: au.data,
                nals: au.nals,
                keyframe,
                config,
            };
            (sink.tx.clone(), frame)
        };
        let _ = tx.blocking_send(frame);
    }
}

/// How hard to try the AirPlay endpoint before giving up on the session.
const AIRPLAY_CONNECT_ATTEMPTS: usize = 4;
const AIRPLAY_CONNECT_DELAY: Duration = Duration::from_millis(500);

/// How long a keyframe request waits for its answer before the next is passed on: up to 1 s.
const KEYFRAME_ANSWER_POLL: Duration = Duration::from_millis(10);
const KEYFRAME_ANSWER_POLLS: usize = 100;

/// How long to wait for the accessory's invite before giving up on it.
const INVITE_WAIT: Duration = Duration::from_secs(15);

/// Link-local addresses need the interface's scope id; without one, connecting fails.
fn with_scope_id(addr: SocketAddr, iface: &str) -> SocketAddr {
    let SocketAddr::V6(mut v6) = addr else {
        return addr;
    };
    if !v6.ip().is_unicast_link_local() || v6.scope_id() != 0 {
        return addr;
    }
    let Ok(name) = std::ffi::CString::new(iface) else {
        return addr;
    };
    // SAFETY: `name` is NUL-terminated and outlives the call.
    let index = unsafe { libc::if_nametoindex(name.as_ptr()) };
    if index == 0 {
        tracing::warn!("Couldn't resolve interface index for {iface}; no scope id");
        return addr;
    }
    v6.set_scope_id(index);
    SocketAddr::V6(v6)
}

async fn connect_airplay_endpoint(
    addr: SocketAddr,
    remote_homekit_id: Option<uuid::Uuid>,
    device_id: String,
    mac_address: String,
) -> Result<AirPlayConnection> {
    tracing::info!("Connecting to AirPlay endpoint {addr}");
    (move || {
        libslipstream::airplay::connect_airplay(
            addr,
            remote_homekit_id,
            device_id.clone(),
            mac_address.clone(),
        )
    })
    .retry(
        ConstantBuilder::new()
            .with_delay(AIRPLAY_CONNECT_DELAY)
            .with_max_times(AIRPLAY_CONNECT_ATTEMPTS),
    )
    .notify(|e, delay| tracing::warn!("AirPlay connect to {addr} failed ({e}); retry in {delay:?}"))
    .await
    .map_err(|e| eyre!("AirPlay endpoint {addr} never came up: {e}"))
}

/// The endpoint the accessory named over iAP2, or the one it invites us to on its network.
async fn discover_airplay_endpoint(
    airplay_hint: Option<(SocketAddr, Option<uuid::Uuid>)>,
    iface: &str,
    bluetooth_id: &str,
) -> Result<(SocketAddr, Option<uuid::Uuid>)> {
    if let Some(hint) = airplay_hint {
        tracing::info!("Accessory named its AirPlay receiver over iAP2 at {}", hint.0);
        return Ok(hint);
    }
    tracing::info!("Accessory WiFi connected, waiting for the accessory's CarPlay invite...");
    wait_for_carplay_ctrl_probe(iface, bluetooth_id, INVITE_WAIT)
        .await
        .map_err(|e| eyre!("Accessory neither invited us nor named an AirPlay receiver: {e}"))
}

/// Until the WiFi credentials arrive, any end of the CarPlay task ends the session.
fn carplay_ended(result: Result<Result<(), Iap2Error>, tokio::task::JoinError>) -> eyre::Report {
    match result {
        Ok(Ok(())) => Ended("CarPlay session ended before it was ready".into()).into(),
        Ok(Err(Iap2Error::AuthenticationFailed)) => Unauthenticated.into(),
        Ok(Err(e)) => Ended(format!("CarPlay session error: {e:?}")).into(),
        Err(e) => eyre!("CarPlay task panicked: {e}"),
    }
}

pub struct SessionParams {
    pub identity: DeviceIdentity,
    /// Upper-case colon form, the AirPlay device id and Bonjour id.
    pub bluetooth_id: String,
    /// Overrides what the accessory's declaration implies.
    pub codec: Option<VideoCodec>,
}

/// Run a session to its end. `iap` is the app's end of the RFCOMM relay.
pub async fn run(
    platform: Arc<dyn Platform>,
    ctl: Arc<SessionCtl>,
    iap: UnixStream,
    params: SessionParams,
) -> Result<()> {
    let (accessory_tx, mut accessory_rx) = mpsc::channel::<Accessory>(4);
    let (creds_tx, mut creds_rx) = mpsc::channel::<WifiCredentials>(4);
    let (ready_tx, ready_rx) = oneshot::channel::<()>();
    let handover = CancellationToken::new();

    let iap2 = Iap2::start(iap)
        .await
        .map_err(|e| Ended(format!("iAP2 link did not come up: {e:?}")))?;
    tracing::info!("iAP2 link established");

    let mut carplay = AbortOnDropHandle::new(tokio::spawn({
        let identity = params.identity.clone();
        let handover = handover.clone();
        async move {
            CarplayInit::new(iap2, accessory_tx, creds_tx, ready_tx, identity, handover)
                .run()
                .await
        }
    }));

    // Join as soon as credentials arrive; move on once the EA session is up.
    let mut join: Option<oneshot::Receiver<Result<JoinedWifi, String>>> = None;
    let mut airplay_hint = None;
    let mut offer = |creds: WifiCredentials, join: &mut Option<_>| {
        airplay_hint = airplay_hint.or(creds.airplay.map(|a| (a, creds.pairing_id)));
        if join.is_none() {
            tracing::info!(ssid = %creds.ssid, "Got WiFi creds, joining");
            let (tx, rx) = oneshot::channel();
            *ctl.wifi.lock().unwrap() = Some(tx);
            platform.join_wifi(&creds);
            *join = Some(rx);
        }
    };
    let mut ready_rx = Some(ready_rx);
    loop {
        tokio::select! {
            biased;
            // Ahead of the end, whose report carries it.
            Some(accessory) = accessory_rx.recv() => platform.identified(&accessory),
            result = &mut carplay => return Err(carplay_ended(result)),
            Some(creds) = creds_rx.recv() => offer(creds, &mut join),
            _ = async { ready_rx.as_mut()?.await.ok() } => {
                tracing::info!("EA session ready");
                break;
            }
        }
    }
    if join.is_none() {
        let creds = tokio::select! {
            result = &mut carplay => return Err(carplay_ended(result)),
            creds = creds_rx.recv() => {
                creds.ok_or_else(|| eyre!("No WiFi credentials received from accessory"))?
            }
        };
        offer(creds, &mut join);
    }
    // With the credentials in hand the join outlives the iAP link, which some devices reset here.
    let wifi = join
        .take()
        .ok_or_else(|| eyre!("No WiFi join started"))?
        .await
        .map_err(|_| Ended("WiFi join abandoned".into()))?
        .map_err(|e| Ended(format!("WiFi join failed: {e}")))?;
    tracing::info!(iface = %wifi.iface, mac = %wifi.mac, "On the accessory's WiFi");
    handover.cancel();

    let (endpoint, remote_homekit_id) =
        discover_airplay_endpoint(airplay_hint, &wifi.iface, &params.bluetooth_id).await?;
    let endpoint = with_scope_id(endpoint, &wifi.iface);
    let conn = connect_airplay_endpoint(
        endpoint,
        remote_homekit_id,
        params.bluetooth_id.clone(),
        wifi.mac.clone(),
    )
    .await?;

    let codec = params.codec.unwrap_or(if conn.hevc_expected {
        VideoCodec::Hevc
    } else {
        VideoCodec::H264
    });
    let view = conn.view.as_ref().map_or((0, 0, conn.width, conn.height), |v| {
        (v.origin_x as u32, v.origin_y as u32, v.width as u32, v.height as u32)
    });
    let video = VideoConfig {
        width: conn.width,
        height: conn.height,
        fps: if conn.max_fps == 0 { 30 } else { conn.max_fps },
        view,
        codec,
        dpi: conn.dpi.unwrap_or(0.0),
    };
    tracing::info!(?video, "Streaming to the accessory");

    let audio_rx = if let Some(audio) = conn.media_audio {
        let audio_rx = ctl.prepare_audio_capture();
        platform.start_audio(&audio);
        Some(audio_rx)
    } else {
        tracing::info!("Accessory has no supported media audio format");
        None
    };

    let mut audio_setup_tx = None;
    let mut _audio_setup_guard = None;
    if audio_rx.is_some() {
        let (tx, mut rx) = mpsc::unbounded_channel::<Result<(), String>>();
        audio_setup_tx = Some(tx);
        _audio_setup_guard = Some(AbortOnDropHandle::new(tokio::spawn({
            let platform = platform.clone();
            async move {
                if let Some(Err(error)) = rx.recv().await {
                    tracing::warn!("CarPlay media audio setup failed: {error}");
                    platform.stop_audio();
                }
            }
        })));
    }

    let (video_tx, video_rx) = mpsc::channel::<EncodedFrame>(4);
    let (keyframe_tx, mut keyframe_rx) = mpsc::channel::<()>(1);
    let (touch_tx, mut touch_rx) = mpsc::channel::<TouchEvent>(64);
    let (key_tx, mut key_rx) = mpsc::channel::<libslipstream::hid::KeyEvent>(64);
    let answer_with_config = Arc::new(AtomicBool::new(true));
    *ctl.video.lock().unwrap() = Some(FrameSink {
        tx: video_tx,
        codec,
        answer_with_config: answer_with_config.clone(),
        parameter_sets: Vec::new(),
    });
    platform.start_video(&video);

    let _keyframes = AbortOnDropHandle::new(tokio::spawn({
        let platform = platform.clone();
        async move {
            while keyframe_rx.recv().await.is_some() {
                answer_with_config.store(true, Ordering::Relaxed);
                platform.request_keyframe();
                // MediaCodec folds requests close together into one keyframe, and a device that
                // asked twice waits for two; so the next request waits for this one's answer.
                for _ in 0..KEYFRAME_ANSWER_POLLS {
                    if !answer_with_config.load(Ordering::Relaxed) {
                        break;
                    }
                    tokio::time::sleep(KEYFRAME_ANSWER_POLL).await;
                }
            }
        }
    }));
    let _touches = AbortOnDropHandle::new(tokio::spawn({
        let platform = platform.clone();
        async move {
            while let Some(event) = touch_rx.recv().await {
                platform.touch(&event);
            }
        }
    }));
    let _keys = AbortOnDropHandle::new(tokio::spawn({
        let platform = platform.clone();
        async move {
            while let Some(event) = key_rx.recv().await {
                platform.key(event);
            }
        }
    }));

    let stream = libslipstream::airplay::run_video_stream(
        conn,
        codec,
        video_rx,
        audio_rx,
        audio_setup_tx,
        touch_tx,
        Some(key_tx),
        keyframe_tx,
        handover,
    );
    tokio::pin!(stream);
    let mut carplay_done = false;
    let result = loop {
        tokio::select! {
            result = &mut carplay, if !carplay_done => {
                carplay_done = true;
                match result {
                    Ok(Ok(())) => tracing::info!("CarPlay (Bluetooth) session ended"),
                    Ok(Err(e)) => tracing::info!("CarPlay (Bluetooth) session ended: {e}"),
                    Err(e) => tracing::warn!("CarPlay task panicked: {e}"),
                }
            }
            result = &mut stream => break result,
        }
    };
    ctl.video.lock().unwrap().take();
    ctl.stop_audio_capture();
    platform.stop_audio();
    // Once streaming, an end is the accessory's.
    result.map_err(|e| Ended(e.to_string()).into())
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEYFRAME: &[u8] = &[
        0, 0, 0, 1, 0x40, 0x01, 0x0c, // VPS
        0, 0, 0, 1, 0x42, 0x01, 0x01, // SPS
        0, 0, 0, 1, 0x44, 0x01, 0xc0, // PPS
        0, 0, 0, 1, 0x26, 0x01, 0xaf, // IDR
    ];
    const BARE_KEYFRAME: &[u8] = &[0, 0, 0, 1, 0x26, 0x01, 0xaf];

    fn ctl_with_sink() -> (SessionCtl, mpsc::Receiver<EncodedFrame>, Arc<AtomicBool>) {
        let (tx, rx) = mpsc::channel(8);
        let answer = Arc::new(AtomicBool::new(true));
        let ctl = SessionCtl::default();
        *ctl.video.lock().unwrap() = Some(FrameSink {
            tx,
            codec: VideoCodec::Hevc,
            answer_with_config: answer.clone(),
            parameter_sets: Vec::new(),
        });
        (ctl, rx, answer)
    }

    /// MediaCodec hands over the parameter sets once, in a buffer of their own; a keyframe that
    /// comes without them must still open the stream with them.
    #[test]
    fn a_bare_keyframe_takes_the_codec_config_buffers_parameter_sets() {
        let (ctl, mut rx, _) = ctl_with_sink();
        ctl.push_frame(&KEYFRAME[..21], false, true);
        assert!(rx.try_recv().is_err(), "codec config is not a frame");
        ctl.push_frame(BARE_KEYFRAME, true, false);
        let frame = rx.try_recv().unwrap();
        assert_eq!(frame.config.unwrap().sps_pps, &KEYFRAME[..21]);
        assert_eq!(frame.data, BARE_KEYFRAME);
    }

    /// Only a keyframe request earns the next keyframe a config.
    #[test]
    fn the_config_rides_only_on_requested_keyframes() {
        let (ctl, mut rx, answer) = ctl_with_sink();
        ctl.push_frame(KEYFRAME, true, false);
        assert!(rx.try_recv().unwrap().config.is_some());
        ctl.push_frame(KEYFRAME, true, false);
        assert!(rx.try_recv().unwrap().config.is_none());
        answer.store(true, Ordering::Relaxed);
        ctl.push_frame(KEYFRAME, true, false);
        assert!(rx.try_recv().unwrap().config.is_some());
    }
}

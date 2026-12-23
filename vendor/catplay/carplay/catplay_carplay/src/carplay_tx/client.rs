use std::{sync::Arc, time::Duration};

use crate::{
    common::AIRPLAY_TX_SDK_USER_AGENT,
    modes::AirPlayModeState,
    msg::{
        Command, CommandModesChanged, FeedbackPayload, InfoMessage, InfoMessageResponse, InitialSetup, InitialSetupResponse, Setup,
        SetupResponse, TeardownPayload,
    },
    pairing::{PairingErrorTx, PairingHelperTx},
    rtsp_frame::{HttpHeader, RtspError, RtspFuture, RtspMethod, RtspQueue, RtspRequest, RtspResponse, RtspResult},
    rtsp_session::RtspTransmitterHandle,
};
use catplay_hap::{HomekitStorageRef, auth_setup::MfiSapSuccess};
use log::{debug, info};
use uuid::Uuid;

#[derive(Clone)]
pub struct AirPlayRtspClient {
    rtsp: RtspQueue,
    homekit: HomekitStorageRef,
    remote_uuid: Option<Uuid>,
    handle: Arc<RtspTransmitterHandle>,
    timeout: Duration,
}

impl AirPlayRtspClient {
    const DEFAULT_TIMEOUT: Duration = Duration::from_secs(11);
    const INFO_TIMEOUT: Duration = Duration::from_secs(10);

    pub fn new(rtsp: RtspQueue, handle: RtspTransmitterHandle, homekit: HomekitStorageRef, remote_uuid: Option<Uuid>) -> Self {
        Self {
            rtsp,
            homekit,
            remote_uuid,
            handle: Arc::new(handle),
            timeout: Self::DEFAULT_TIMEOUT,
        }
    }

    pub fn with_timeout(&self, timeout: Duration) -> Self {
        Self { timeout, ..self.clone() }
    }

    pub async fn initial_setup(&self, req: InitialSetup) -> RtspResult<InitialSetupResponse> {
        let mut req = RtspRequest::with_plist(RtspMethod::Setup, "/setup", req)?;
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        let resp = self.rtsp.request_timeout(req, self.timeout).await?.ok_payload()?;

        Ok(resp)
    }

    pub async fn setup(&self, req: Setup) -> RtspResult<SetupResponse> {
        let mut req = RtspRequest::with_plist(RtspMethod::Setup, "/", req)?;
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        let resp = self.rtsp.request_timeout(req, self.timeout).await?.ok()?;
        log_headers("SETUP", &resp);
        let parsed: SetupResponse = resp.get_plist()?;

        Ok(parsed)
    }

    pub async fn info(&self) -> RtspResult<InfoMessageResponse> {
        let mut req = RtspRequest::with_plist(RtspMethod::Get, "/info", InfoMessage::default())?;
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        let resp = self.rtsp.request_timeout(req, Self::INFO_TIMEOUT).await?.ok()?;
        let mut info: InfoMessageResponse = resp.get_plist()?;
        info.raw = catplay_plist::from_bytes(&resp.payload).ok();

        Ok(info)
    }

    pub async fn teardown(&self, req: TeardownPayload) -> RtspResult<()> {
        let mut req = RtspRequest::with_plist(RtspMethod::Teardown, "/", req)?;
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        let _resp = self.rtsp.request_timeout(req, self.timeout).await?.ok()?;

        Ok(())
    }

    /// RECORD with the initial RTP sequence number and timestamp, which the stream starts from.
    pub async fn record(&self, seq: u16, rtptime: u32) -> RtspResult<()> {
        let mut req = RtspRequest::new(RtspMethod::Record, "/");
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        req.set_header(HttpHeader::RTPInfo, format!("seq={seq};rtptime={rtptime}"));
        info!("RECORD sent with RTP-Info seq={seq};rtptime={rtptime}");
        let resp = self.rtsp.request_timeout(req, self.timeout).await?.ok()?;
        log_headers("RECORD", &resp);

        Ok(())
    }

    /// SET_PARAMETER volume, in dB: 0 is full scale, -30 is quiet, -144 is mute.
    pub async fn set_volume(&self, db: f32) -> RtspResult<()> {
        let body = format!("volume: {db:.6}\r\n");
        info!("SET_PARAMETER volume: {db:.6} dB");
        let mut req = RtspRequest::with_payload(RtspMethod::SetParameter, "/", body.as_bytes());
        req.set_header(HttpHeader::ContentType, "text/parameters");
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        let resp = self.rtsp.request_timeout(req, self.timeout).await?.ok()?;
        log_headers("SET_PARAMETER", &resp);

        Ok(())
    }

    pub fn command_unchecked(&self, cmd: &Command) -> RtspResult<RtspFuture> {
        let ev = cmd.serialize().map_err(RtspError::SerializationFailed)?;
        let mut req = RtspRequest::with_payload(RtspMethod::Post, "/command", &ev[..]);
        req.set_header(HttpHeader::ContentType, "application/x-apple-binary-plist");
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        let resp = self.rtsp.request_timeout(req, self.timeout);

        Ok(resp)
    }

    pub async fn feedback(&self) -> RtspResult<()> {
        let mut req = RtspRequest::new(RtspMethod::Post, "/feedback");
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        let _resp = self.rtsp.request_timeout(req, self.timeout).await?.ok()?;

        Ok(())
    }

    pub async fn feedback_payload(&self) -> RtspResult<Option<FeedbackPayload>> {
        let mut req = RtspRequest::new(RtspMethod::Post, "/feedback");
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        let resp = self.rtsp.request_timeout(req, self.timeout).await?.ok()?;

        if resp.payload.is_empty() {
            return Ok(None);
        }

        Ok(Some(resp.get_plist()?))
    }

    pub fn feedback_throwaway(&self) {
        let mut req = RtspRequest::new(RtspMethod::Post, "/feedback");
        req.set_header(HttpHeader::UserAgent, AIRPLAY_TX_SDK_USER_AGENT);
        drop(self.rtsp.request(req));
    }

    pub async fn pair(&self) -> Result<[u8; 32], PairingErrorTx> {
        let mut helper = PairingHelperTx::new(self.homekit.clone(), self.rtsp.clone(), self.remote_uuid);
        let key = helper.pair().await?;
        debug!("Passing key to encrypt callback");
        self.handle.encrypt(key);
        Ok(key)
    }

    pub async fn auth_setup(&self) -> Result<MfiSapSuccess, PairingErrorTx> {
        let mut helper = PairingHelperTx::new(self.homekit.clone(), self.rtsp.clone(), self.remote_uuid);
        helper.auth_setup().await
    }

    pub fn close_connection(&self) {
        self.handle.close();
    }

    pub async fn assert_modes(&self, modes: AirPlayModeState) -> RtspResult<()> {
        let cmd = Command::ModesChanged(CommandModesChanged(modes.serialize()));
        let fut = self.command_unchecked(&cmd)?;
        let _resp = fut.await?.ok()?;
        Ok(())
    }
}

/// Every header of a unit response, so what the unit reports (e.g. Audio-Jack-Status,
/// Audio-Latency) shows in the logs.
fn log_headers(request: &str, resp: &RtspResponse) {
    let headers: Vec<String> = resp.headers.iter().map(|(h, v)| format!("{h}: {v}")).collect();
    info!("{request} response headers: {}", headers.join(" | "));
}
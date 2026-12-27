use std::net::SocketAddr;
use std::path::Path;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use bytes::BytesMut;
use deku::prelude::*;

use catplay_carplay::carplay_tx::{
    AirPlayTransmitter, AirPlayTransmitterBootstrap, AirPlayTransmitterProxy,
    AirPlayTransmitterProxyRef,
};
use catplay_carplay::audio::{AudioRecorder, AudioSinkBox};
use catplay_carplay::common::AirPlayFeature;
use catplay_carplay::modes::{
    EntityEnum, Resource, ResourceConstraint, ResourceController, ResourceID,
    ResourceTransferPriority,
};
use catplay_carplay::msg::{
    AudioFormat, AudioFormatStruct, AudioLatency, AudioType, Command, SiriAction, StreamType,
};
use catplay_carplay::rtsp_frame::{HttpStatus, RtspResult};
use catplay_carplay::screen::tx::{ScreenTransmitError, ScreenTransmitSink};
use catplay_carplay::video::{
    AvccConfig, AvccConfigExtended, EncodedVideoFrame, NalChunk, Pts, VideoView,
};
use catplay_hap::{HomekitStorageFile, HomekitStorageRef};
use eyre::{eyre, Result};
use tokio::sync::{mpsc, Mutex as AsyncMutex};
use tokio::task::JoinHandle;
use tokio_util::sync::CancellationToken;
use uuid::Uuid;

use crate::carplay_init::{TouchEvent, TouchEventType};

pub struct EncodedFrame {
    /// Annex-B, coded slices only.
    pub data: Vec<u8>,
    /// Start code offsets into `data`, for catplay's NAL cache.
    pub nals: Vec<NalChunk>,
    /// Any IDR, with or without `config`: catplay only opens a stream on one.
    pub keyframe: bool,
    pub config: Option<AvccConfig>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VideoCodec {
    H264,
    Hevc,
}

impl VideoCodec {
    pub fn is_hevc(self) -> bool {
        matches!(self, Self::Hevc)
    }

    pub fn describe(self) -> &'static str {
        match self {
            Self::H264 => "H264",
            Self::Hevc => "HEVC",
        }
    }
}

/// Whether an iPhone would send HEVC. The version threshold is inferred, not documented.
pub fn expects_hevc(hevc_info: bool, multi_codec: bool, source_version: &str) -> bool {
    const HEVC_FROM_SOURCE_VERSION: u32 = 400;
    let major = source_version
        .split('.')
        .next()
        .and_then(|m| m.parse::<u32>().ok())
        .unwrap_or(0);
    hevc_info || multi_codec || major >= HEVC_FROM_SOURCE_VERSION
}

pub struct AirPlayConnection {
    tx: AirPlayTransmitterProxyRef,
    pub width: u32,
    pub height: u32,
    pub max_fps: u32,
    pub view: Option<VideoView>,
    pub hevc_expected: bool,
    pub media_audio: Option<MediaAudioConfig>,
    /// None when the panel declares no physical width.
    pub dpi: Option<f32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MediaAudioConfig {
    pub stream_type: StreamType,
    pub audio_format: AudioFormat,
    pub audio_type: AudioType,
    pub sample_rate: u32,
    pub channels: u8,
    pub latency: Duration,
}

fn media_audio_config(
    formats: &[AudioFormatStruct],
    latencies: &[AudioLatency],
) -> Option<MediaAudioConfig> {
    let stream_type = StreamType::MainHighAudio;
    let audio_type = AudioType::Media;
    let output_formats = formats
        .iter()
        .filter(|f| f.stream_type == stream_type && f.audio_type == Some(audio_type))
        .filter_map(|f| f.audio_output_formats)
        .fold(AudioFormat::empty(), |all, supported| all | supported);

    let (audio_format, sample_rate, channels) = [
        (AudioFormat::AAC_LC_44100_STEREO, 44_100, 2),
        (AudioFormat::AAC_LC_48000_STEREO, 48_000, 2),
        (AudioFormat::PCM_44100_STEREO, 44_100, 2),
        (AudioFormat::PCM_48000_STEREO, 48_000, 2),
    ]
    .into_iter()
    .find(|(format, _, _)| output_formats.contains(*format))?;

    let latency = latencies
        .iter()
        .find(|l| l.stream_type == Some(stream_type) && l.audio_type == Some(audio_type))
        .and_then(|l| l.output_latency_micros)
        .map(Duration::from_micros)
        .unwrap_or(Duration::from_millis(100));

    Some(MediaAudioConfig {
        stream_type,
        audio_format,
        audio_type,
        sample_rate,
        channels,
        latency,
    })
}

/// Unset, each connection gets a throwaway identity.
static HOMEKIT: OnceLock<HomekitStorageRef> = OnceLock::new();

/// Corrupt storage costs one re-pair; catplay starts a fresh identity.
pub fn init_homekit_storage(path: &Path) -> Result<()> {
    let path = path
        .to_str()
        .ok_or_else(|| eyre!("HomeKit storage path {path:?} is not UTF-8"))?;
    let storage = HomekitStorageFile::file(path).map_err(|e| eyre!("{e:?}"))?;
    tracing::info!(
        "HomeKit identity {} from {path} ({} accessory pairing(s) known)",
        storage.device_id(),
        storage.paired_ids().len()
    );
    let _ = HOMEKIT.set(storage);
    Ok(())
}

pub async fn connect_airplay(
    peer_addr: SocketAddr,
    remote_homekit_id: Option<Uuid>,
    device_id: String,
    mac_address: String,
) -> Result<AirPlayConnection> {
    let homekit = HOMEKIT
        .get()
        .cloned()
        .unwrap_or_else(HomekitStorageFile::memory);

    let remote_homekit_id = remote_homekit_id.filter(|id| homekit.find_paired_by_id(id).is_some());
    match remote_homekit_id {
        Some(id) => tracing::info!("Known HomeKit accessory {id}; expecting pair-verify"),
        None => tracing::info!("Unknown HomeKit accessory; expecting a full pair-setup"),
    }

    let bootstrap = AirPlayTransmitterBootstrap {
        homekit,
        peer_ip: peer_addr,
        controller_features: vec![],
        remote_homekit_id,
        device_id,
        mac_address,
        pair_verify_first: remote_homekit_id.is_some(),
    };

    let tx = AirPlayTransmitterProxy::connect(bootstrap).await?;
    tracing::info!("AirPlay bootstrap complete!");
    {
        let info = tx.info_cached();
        tracing::info!(
            extended_features = ?info.extended_features,
            bluetooth_ids = ?info.bluetooth_ids,
            "Accessory AirPlay features"
        );
        tracing::info!(
            manufacturer = %info.manufacturer,
            model = %info.model,
            oem_icon_label = ?info.oem_icon_label,
            "Accessory AirPlay identity"
        );
    }

    let info = tx.info_cached();
    let media_audio = media_audio_config(&info.audio_formats, &info.audio_latencies);
    match media_audio {
        Some(config) => tracing::info!(
            stream_type = ?config.stream_type,
            audio_format = ?config.audio_format,
            sample_rate = config.sample_rate,
            channels = config.channels,
            ?config.latency,
            "Accessory media audio format"
        ),
        None => tracing::info!("Accessory declares no supported media audio output format"),
    }
    let disp = info
        .displays
        .first()
        .ok_or_else(|| eyre!("accessory declared no display in /info"))?;
    let max_fps = disp.max_fps.unwrap_or(0);
    let disp_uuid = disp.uuid.clone();
    let dpi = (disp.width_physical > 0 && disp.width_pixels > 0).then(|| disp.dpi());
    tracing::info!(
        "Accessory display: {}x{} ({}x{} mm) @ {max_fps} fps, uuid={disp_uuid}",
        disp.width_pixels,
        disp.height_pixels,
        disp.width_physical,
        disp.height_physical
    );
    tracing::info!(
        panels = ?info.display_panels,
        view_areas = ?disp.view_areas,
        initial_view_area = ?disp.initial_view_area,
        view_area_transition = ?disp.view_area_transition_control,
        "Accessory display layout"
    );

    // Whole, as the parsed fields drop keys catplay doesn't know; blobs (icons, EDID) as sizes only.
    if let Some(raw) = &info.raw {
        tracing::info!(
            "Accessory /info: {}",
            catplay_plist::pretty_plist_value_with_limit(raw, 0)
        );
    }

    // The accessory scales the stream to the whole panel; any reserved strip is left blank.
    let (width, height) = (disp.width_pixels, disp.height_pixels);
    let view = panel_view(info, &disp_uuid);
    match &view {
        Some(v) => tracing::info!(
            "Accessory panel reserves part of itself: video at ({}, {}) sized {}x{}",
            v.origin_x,
            v.origin_y,
            v.width,
            v.height
        ),
        None => tracing::debug!("Accessory gave no panel geometry; video covers the display"),
    }

    let multi_codec = info
        .features
        .contains(AirPlayFeature::SUPPORTS_SCREEN_MULTI_CODEC);
    let hevc_expected = expects_hevc(info.hevc_info.is_some(), multi_codec, &info.source_version);
    tracing::info!(
        hevc_expected,
        hevc_info = info.hevc_info.is_some(),
        multi_codec,
        source_version = %info.source_version,
        "Accessory codec declaration"
    );

    Ok(AirPlayConnection {
        tx,
        width,
        height,
        max_fps,
        view,
        hevc_expected,
        media_audio,
        dpi,
    })
}

/// None when the stream covers the whole panel.
fn panel_view(
    info: &catplay_carplay::msg::InfoMessageResponse,
    display_uuid: &str,
) -> Option<VideoView> {
    let panel = info.display_panels.iter().find(|p| {
        p.initial_video_streams
            .iter()
            .any(|s| s.uuid == display_uuid)
    })?;
    let stream = panel
        .initial_video_streams
        .iter()
        .find(|s| s.uuid == display_uuid)?;
    let origin_x = stream.origin_x_pixels.unwrap_or(0);
    let origin_y = stream.origin_y_pixels.unwrap_or(0);
    if origin_x == 0 && origin_y == 0 {
        return None;
    }
    let width = panel.width_pixels?.saturating_sub(origin_x);
    let height = panel.height_pixels?.saturating_sub(origin_y);
    (width > 0 && height > 0).then_some(VideoView {
        origin_x: origin_x as f32,
        origin_y: origin_y as f32,
        width: width as f32,
        height: height as f32,
    })
}

pub async fn run_video_stream(
    conn: AirPlayConnection,
    codec: VideoCodec,
    mut video_rx: mpsc::Receiver<EncodedFrame>,
    audio_rx: Option<mpsc::Receiver<Vec<i16>>>,
    audio_setup_tx: Option<mpsc::UnboundedSender<Result<(), String>>>,
    touch_tx: mpsc::Sender<TouchEvent>,
    key_tx: Option<mpsc::Sender<crate::hid::KeyEvent>>,
    keyframe_tx: mpsc::Sender<()>,
    handover: CancellationToken,
) -> Result<()> {
    let AirPlayConnection {
        tx,
        width,
        height,
        max_fps,
        view,
        hevc_expected: _,
        media_audio,
        dpi: _,
    } = conn;

    // Before the screen stream, or the unit tears the session down when video arrives.
    let mut modes = ResourceController::from_change_modes(&tx.info_cached().modes);
    take_screen(&mut modes);
    // Units like CFMOTO's start out owning main audio, and play nothing of ours until it is taken.
    if media_audio.is_some() && audio_rx.is_some() {
        take_main_audio(&mut modes);
    }
    tx.assert_modes(modes.serialize_to_state()).await?;
    tracing::info!(
        screen = ?modes.screen.entity(),
        main_audio = ?modes.main_audio.entity(),
        "Asserted modes"
    );

    let (tunnel_stream, tunnel) = crate::iap2_tunnel::open(tx.clone());
    let tunnel_used = tunnel.when_used();
    let _tunnel_guard = abort_on_drop(tokio::spawn(async move {
        match crate::iap2_tunnel::start_session(tunnel_stream, tunnel_used).await {
            Ok(iap2) => crate::iap2_tunnel::run(iap2).await,
            Err(e) => tracing::warn!(?e, "iAP2 tunnel session did not come up"),
        }
    }));

    let _cmd_guard = abort_on_drop(tokio::spawn(handle_accessory_commands(
        tx.clone(),
        modes,
        touch_tx,
        key_tx,
        keyframe_tx.clone(),
        tunnel,
        handover,
    )));

    let latency = Duration::from_millis(100);

    // Units give up if SETUP doesn't follow promptly.
    let mut screen_guard = tx.setup_screen(latency).await?;

    let first_frame = wait_for_first_keyframe(&mut video_rx, &keyframe_tx).await?;

    tx.record().await?;
    tracing::info!("RECORD sent, streaming video");

    // As a phone does: the audio stream is set up during the session, after RECORD.
    let _audio_guard = match (media_audio, audio_rx) {
        (Some(audio), Some(audio_rx)) => match tx.setup_audio(
            requested_audio_latency(audio.latency),
            audio.stream_type,
            audio.audio_format,
            audio.audio_type,
            None,
            Box::new(MediaPcmRecorder::new(audio_rx)),
        ).await {
            Ok(guard) => {
                if let Some(tx) = &audio_setup_tx {
                    let _ = tx.send(Ok(()));
                }
                tracing::info!(
                    stream_type = ?audio.stream_type,
                    audio_format = ?audio.audio_format,
                    "CarPlay media audio stream ready"
                );
                Some(guard)
            }
            Err(e) => {
                if let Some(tx) = &audio_setup_tx {
                    let _ = tx.send(Err(format!("{e:?}")));
                }
                tracing::warn!(
                    ?e,
                    "CarPlay media audio setup failed; continuing with video"
                );
                None
            }
        },
        (Some(_), None) => {
            tracing::info!("No media capture source; continuing with video");
            None
        }
        (None, _) => None,
    };

    let mut sent_keyframe = false;
    // One request per stall, or the encoder ends up all-IDR.
    let mut requested_keyframe = false;
    let mut dropped_full: u64 = 0;
    let mut frames_sent: u64 = 0;
    let mut last_heartbeat = std::time::Instant::now();
    let mut frames_at_last_heartbeat: u64 = 0;
    const HEARTBEAT_INTERVAL: Duration = Duration::from_secs(5);
    /// Queued behind the frame being written; more and the picture lags.
    const MAX_QUEUED_FRAMES: usize = 3;

    // Evenly spaced PTS for smooth playback (`respect_timestamps`), re-anchored when it drifts
    // into the past, which units reject, or too far ahead.
    let fps = if max_fps == 0 { 30 } else { max_fps };
    let frame_dur = Duration::from_nanos(1_000_000_000 / fps as u64);
    const AHEAD_LIMIT: Duration = Duration::from_millis(200);
    let mut next_pts: Option<std::time::Instant> = None;

    let mut pending = Some(first_frame);
    loop {
        let encoded = match pending.take() {
            Some(frame) => frame,
            None => match video_rx.recv().await {
                Some(frame) => frame,
                None => break,
            },
        };
        let data_len = encoded.data.len();
        let is_keyframe = encoded.keyframe;

        if !sent_keyframe && !is_keyframe {
            continue;
        }

        // Waiting for a slot would turn the backlog into latency. Keyframes always go: they recover a drop.
        if !is_keyframe && screen_guard.queue_len() >= MAX_QUEUED_FRAMES {
            dropped_full += 1;
            if !requested_keyframe {
                tracing::warn!(
                    queued = screen_guard.queue_len(),
                    "Accessory's screen queue is full; dropping frame and forcing a keyframe"
                );
                let _ = keyframe_tx.try_send(());
                requested_keyframe = true;
            }
            sent_keyframe = false;
            continue;
        }

        let now = std::time::Instant::now();
        let ideal = now + latency;
        let pts_instant = match next_pts {
            Some(t) if t > now && t <= ideal + AHEAD_LIMIT => t,
            _ => ideal,
        };
        next_pts = Some(pts_instant + frame_dur);

        let frame = EncodedVideoFrame {
            pts: Pts(pts_instant),
            width,
            height,
            data: BytesMut::from(&encoded.data[..]),
            config: encoded.config.map(|avcc| AvccConfigExtended {
                hevc: codec.is_hevc(),
                avcc,
                video_latency: Duration::ZERO,
                width,
                height,
                respect_timestamps: true,
                view,
            }),
            nal_offsets: Some(encoded.nals),
            is_keyframe: Some(is_keyframe),
            header_buf: BytesMut::new(),
            chacha_tag_buf: BytesMut::new(),
        };

        if let Err((err, _)) = screen_guard.push_frame(frame).await {
            if matches!(err, ScreenTransmitError::Closed) {
                return Err(eyre!("Screen socket closed by accessory"));
            }
            if matches!(err, ScreenTransmitError::NeedsKeyframe) {
                if !requested_keyframe {
                    tracing::warn!("Screen stream needs a keyframe; requesting one");
                    let _ = keyframe_tx.try_send(());
                    requested_keyframe = true;
                }
                sent_keyframe = false;
                continue;
            }
            tracing::warn!("push_frame error: {err}");
        } else {
            frames_sent += 1;
            sent_keyframe = true;
            requested_keyframe = false;
        }

        let elapsed = last_heartbeat.elapsed();
        if elapsed >= HEARTBEAT_INTERVAL {
            let sent = frames_sent - frames_at_last_heartbeat;
            let rate = sent as f64 / elapsed.as_secs_f64();
            tracing::info!(
                "Streaming heartbeat: {rate:.1} fps ({sent} frames / {:.1}s), last frame {data_len} bytes, target {fps} fps, {dropped_full} dropped to backpressure",
                elapsed.as_secs_f64()
            );
            last_heartbeat = std::time::Instant::now();
            frames_at_last_heartbeat = frames_sent;
        }
    }

    tracing::info!("Video stream ended");
    Ok(())
}

struct MediaPcmRecorder {
    rx: Arc<AsyncMutex<mpsc::Receiver<Vec<i16>>>>,
    sink: Arc<Mutex<Option<AudioSinkBox<i16>>>>,
    task: Option<JoinHandle<()>>,
    cancel: Option<CancellationToken>,
}

impl MediaPcmRecorder {
    fn new(rx: mpsc::Receiver<Vec<i16>>) -> Self {
        Self {
            rx: Arc::new(AsyncMutex::new(rx)),
            sink: Arc::new(Mutex::new(None)),
            task: None,
            cancel: None,
        }
    }
}

impl AudioRecorder for MediaPcmRecorder {
    type Sample = i16;

    fn init(&mut self, sink: AudioSinkBox<Self::Sample>) -> RtspResult<()> {
        *self.sink.lock().unwrap() = Some(sink);
        Ok(())
    }

    fn start(&mut self) {
        if self.task.as_ref().is_some_and(|task| !task.is_finished()) {
            return;
        }

        let rx = self.rx.clone();
        let sink = self.sink.clone();
        let cancel = CancellationToken::new();
        let task_cancel = cancel.clone();
        self.task = Some(tokio::spawn(async move {
            loop {
                let samples = tokio::select! {
                    () = task_cancel.cancelled() => break,
                    samples = async { rx.lock().await.recv().await } => samples,
                };
                let Some(samples) = samples else {
                    break;
                };
                if let Some(sink) = sink.lock().unwrap().as_mut() {
                    sink.write(&samples);
                }
            }
        }));
        self.cancel = Some(cancel);
    }

    fn stop(&mut self, _drain: bool) {
        if let Some(cancel) = self.cancel.take() {
            cancel.cancel();
        }
        if let Some(task) = self.task.take() {
            task.abort();
        }
    }
}

impl Drop for MediaPcmRecorder {
    fn drop(&mut self) {
        self.stop(false);
    }
}

const FIRST_KEYFRAME_TIMEOUT: Duration = Duration::from_secs(10);

/// RECORD starts the unit's watchdog, so it waits for this.
async fn wait_for_first_keyframe(
    video_rx: &mut mpsc::Receiver<EncodedFrame>,
    keyframe_tx: &mpsc::Sender<()>,
) -> Result<EncodedFrame> {
    // Queued frames are stale, and dropping them can leave us mid-GOP.
    let mut dropped = 0;
    while video_rx.try_recv().is_ok() {
        dropped += 1;
    }
    if dropped > 0 {
        tracing::info!("Dropped {dropped} stale buffered frames; requesting a keyframe");
        let _ = keyframe_tx.try_send(());
    }

    let started = std::time::Instant::now();
    let mut deltas = 0u32;
    let first = async {
        loop {
            let next = tokio::time::timeout(Duration::from_secs(1), video_rx.recv()).await;
            match next {
                Ok(Some(frame)) if frame.config.is_some() => {
                    tracing::info!(
                        "First keyframe after {:?} ({deltas} delta frames skipped)",
                        started.elapsed()
                    );
                    return Ok(frame);
                }
                Ok(Some(_)) => deltas += 1,
                Ok(None) => return Err(eyre!("encoder stopped before producing a keyframe")),
                Err(_) => tracing::warn!(
                    "Still waiting for the encoder's first keyframe after {:?} ({deltas} delta \
                     frames so far) - the accessory tears the session down ~2s from here",
                    started.elapsed()
                ),
            }
        }
    };

    match tokio::time::timeout(FIRST_KEYFRAME_TIMEOUT, first).await {
        Ok(frame) => frame,
        Err(_) => Err(eyre!(
            "no keyframe from the encoder within {:?}; not sending RECORD. The video source \
             produced nothing - check that the compositor is rendering (source=app) or that the \
             portal/PipeWire stream is live (source=desktop)",
            FIRST_KEYFRAME_TIMEOUT
        )),
    }
}

fn take_screen(modes: &mut ResourceController) {
    if modes.screen.entity() != EntityEnum::Controller {
        modes.screen.take_by_controller(&Resource::take(
            ResourceID::MainScreen,
            ResourceTransferPriority::UserInitiated,
            ResourceConstraint::Anytime,
            ResourceConstraint::Anytime,
        ));
    }
}

/// Latency to ask for on the media audio SETUP. The unit advertises 35 ms in /info, but the
/// reference iPhone asks for 1000 ms, so this is the experiment. `None` keeps the advertised value.
const REQUESTED_MEDIA_AUDIO_LATENCY: Option<Duration> = Some(Duration::from_millis(1000));

fn requested_audio_latency(advertised: Duration) -> Duration {
    let requested = REQUESTED_MEDIA_AUDIO_LATENCY.unwrap_or(advertised);
    tracing::info!(
        advertised_ms = advertised.as_millis() as u64,
        requested_ms = requested.as_millis() as u64,
        "Media audio latency"
    );
    requested
}

fn take_main_audio(modes: &mut ResourceController) {
    if modes.main_audio.entity() != EntityEnum::Controller {
        let taken = modes.main_audio.take_by_controller(&Resource::take(
            ResourceID::MainAudio,
            ResourceTransferPriority::UserInitiated,
            ResourceConstraint::Anytime,
            ResourceConstraint::Anytime,
        ));
        if !taken {
            tracing::warn!("The accessory doesn't allow taking main audio");
        }
    }
}

/// Answer the CarPlay control commands the accessory sends over the AirPlay event channel. With no
/// real iPhone to proxy to, each command just needs acknowledging: ChangeModes gets a mode-state
/// response, RequestUI the screen back, everything else an OK. Touch arrives here too, as `HidSendReport` reports.
async fn handle_accessory_commands(
    tx: AirPlayTransmitterProxyRef,
    mut modes: ResourceController,
    touch_tx: mpsc::Sender<TouchEvent>,
    key_tx: Option<mpsc::Sender<crate::hid::KeyEvent>>,
    keyframe_tx: mpsc::Sender<()>,
    tunnel: crate::iap2_tunnel::Tunnel,
    handover: CancellationToken,
) {
    let mut touching = [false; 2];
    let mut voice_down = false;
    let mut voice_screen_taken = false;
    let mut switchgear = crate::hid::devices(
        tx.info_cached()
            .hid_devices
            .iter()
            .map(|d| (d.uuid.as_str(), d.name.as_str(), d.hid_descriptor.as_ref())),
    );
    // Descriptors logged so unmapped controls can be worked out.
    for d in &tx.info_cached().hid_devices {
        tracing::info!(
            uuid = %d.uuid,
            name = %d.name,
            switchgear = switchgear.contains_key(&d.uuid),
            descriptor = %hex(d.hid_descriptor.as_ref()),
            "Accessory HID device"
        );
    }
    while let Some(mut cmd) = tx.pop_command().await {
        tracing::debug!("Accessory command: {:?}", cmd.command().get_type());
        match cmd.command() {
            Command::ChangeModes(change) => {
                let resp = modes.process_request_to_response(change);
                tracing::info!(
                    ?change,
                    main_audio = ?modes.main_audio.entity(),
                    "Accessory changed modes"
                );
                if cmd.respond_plist(HttpStatus::Ok, resp).is_err() {
                    cmd.respond_err();
                }
            }
            Command::ForceKeyFrame(_) => {
                tracing::debug!("Accessory requested a keyframe");
                let _ = keyframe_tx.try_send(());
                cmd.respond_ok();
            }
            Command::HidSendReport(r) if switchgear.contains_key(&r.uuid) => {
                let report = r.hid_report.as_ref();
                let device = switchgear.get_mut(&r.uuid).expect("checked above");
                let keys = device.decode(report);
                tracing::info!(name = %device.name, report = ?report, ?keys, "Switchgear");
                if let Some(key_tx) = &key_tx {
                    for key in keys {
                        let _ = key_tx.try_send(key);
                    }
                }
                cmd.respond_ok();
            }
            Command::HidSendReport(r) => {
                let report = r.hid_report.as_ref();
                let events = parse_touch_report(report, &mut touching);
                for event in &events {
                    // Panel coordinates, which are also the compositor's.
                    tracing::debug!(
                        "touch {:?} slot={} panel=({},{}) report={report:02x?}",
                        event.event_type,
                        event.slot,
                        event.x,
                        event.y,
                    );
                    if touch_tx.try_send(event.clone()).is_err() {
                        // A dropped Down loses the whole gesture.
                        tracing::warn!("touch queue full, dropped a report");
                    }
                }
                if events.is_empty() && matches!(report.len(), 5 | 12) {
                    // Also what a missed Down looks like.
                    tracing::trace!("touch idle report={report:02x?}");
                } else if events.is_empty() {
                    tracing::info!(uuid = %r.uuid, report = %hex(report), "Unrecognised HID report");
                }
                cmd.respond_ok();
            }
            Command::DisableBluetooth(_) => {
                // Only marks the handover; the accessory drops RFCOMM itself.
                tracing::info!("Accessory asked us to disable Bluetooth");
                cmd.respond_ok();
                handover.cancel();
            }
            Command::IApSendMessage(m) => {
                // Respond first: catplay's event server blocks on it.
                let data = m.data.as_ref().to_vec();
                cmd.respond_ok();
                tunnel.deliver(data);
                continue;
            }
            Command::RequestSiri(siri) => {
                // Some units send only prewarm and up, so prewarm counts as the press.
                let down = !matches!(siri.siri_action, SiriAction::ButtonUp);
                tracing::info!(action = ?siri.siri_action, "Accessory voice button");
                // From the unit's own screen: a press brings CarPlay back, holding also opens the assistant.
                if modes.screen.entity() != EntityEnum::Controller {
                    cmd.respond_ok();
                    take_screen(&mut modes);
                    if let Err(e) = tx.assert_modes(modes.serialize_to_state()).await {
                        tracing::warn!(?e, "Couldn't take the screen back");
                    }
                    voice_screen_taken = true;
                    continue;
                }
                if voice_screen_taken {
                    if matches!(siri.siri_action, SiriAction::ButtonDown)
                        && let Some(key_tx) = &key_tx {
                            let _ = key_tx.try_send(crate::hid::assist(true));
                            let _ = key_tx.try_send(crate::hid::assist(false));
                        }
                    if matches!(siri.siri_action, SiriAction::ButtonUp) {
                        voice_screen_taken = false;
                    }
                    cmd.respond_ok();
                    continue;
                }
                if down != voice_down {
                    voice_down = down;
                    if let Some(key_tx) = &key_tx {
                        let _ = key_tx.try_send(crate::hid::voice_assist(down));
                    }
                }
                cmd.respond_ok();
            }
            Command::RequestUI(ui) => {
                tracing::info!(url = ?ui.url, "Accessory asked for CarPlay back");
                cmd.respond_ok();
                take_screen(&mut modes);
                if let Err(e) = tx.assert_modes(modes.serialize_to_state()).await {
                    tracing::warn!(?e, "Couldn't take the screen back");
                }
            }
            _ => cmd.respond_ok(),
        }
    }
    tracing::debug!("Accessory command handler ended");
}

/// Status bit 0 is the tip switch.
#[derive(DekuRead, Debug, Clone, Copy, PartialEq)]
#[deku(endian = "little")]
struct ShortTouchReport {
    status: u8,
    x: u16,
    y: u16,
}

#[derive(DekuRead, Debug, Clone, Copy, PartialEq)]
#[deku(endian = "little")]
struct Contact {
    _index: u8,
    status: u8,
    x: u16,
    y: u16,
}

/// A contact's position is its slot.
#[derive(DekuRead, Debug, Clone, Copy, PartialEq)]
struct LongTouchReport {
    contacts: [Contact; 2],
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// The two report shapes are told apart by length.
fn parse_touch_report(bytes: &[u8], touching: &mut [bool; 2]) -> Vec<TouchEvent> {
    let contacts: Vec<(u8, u16, u16)> = match bytes.len() {
        5 => match ShortTouchReport::from_bytes((bytes, 0)) {
            Ok((_, r)) => vec![(r.status, r.x, r.y)],
            Err(_) => return Vec::new(),
        },
        12 => match LongTouchReport::from_bytes((bytes, 0)) {
            Ok((_, r)) => r.contacts.iter().map(|c| (c.status, c.x, c.y)).collect(),
            Err(_) => return Vec::new(),
        },
        _ => return Vec::new(),
    };
    let mut events = Vec::new();
    for (slot, (status, x, y)) in contacts.into_iter().enumerate() {
        let tip = status & 1 != 0;
        let event_type = match (touching[slot], tip) {
            (false, true) => TouchEventType::Down,
            (true, true) => TouchEventType::Motion,
            (true, false) => TouchEventType::Up,
            (false, false) => continue,
        };
        touching[slot] = tip;
        events.push(TouchEvent {
            event_type,
            slot: slot as u32,
            x: x as f64,
            y: y as f64,
        });
    }
    events
}

fn abort_on_drop(handle: tokio::task::JoinHandle<()>) -> impl Drop {
    struct Guard(tokio::task::JoinHandle<()>);
    impl Drop for Guard {
        fn drop(&mut self) {
            self.0.abort();
        }
    }
    Guard(handle)
}

#[cfg(test)]
mod tests {
    use super::*;
    use catplay_carplay::audio::AudioSink;

    struct PcmSink(Option<tokio::sync::oneshot::Sender<Vec<i16>>>);

    impl AudioSink for PcmSink {
        type Sample = i16;

        fn writable(&mut self) -> usize {
            usize::MAX
        }

        fn write(&mut self, samples: &[i16]) {
            if let Some(tx) = self.0.take() {
                let _ = tx.send(samples.to_vec());
            }
        }
    }

    fn media_format(
        stream_type: StreamType,
        audio_type: AudioType,
        input: Option<AudioFormat>,
        output: Option<AudioFormat>,
    ) -> AudioFormatStruct {
        AudioFormatStruct {
            audio_input_formats: input,
            audio_output_formats: output,
            stream_type,
            audio_type: Some(audio_type),
        }
    }

    #[test]
    fn selects_advertised_media_output_and_latency() {
        let selected = media_audio_config(
            &[
                media_format(
                    StreamType::MainHighAudio,
                    AudioType::Media,
                    None,
                    Some(AudioFormat::AAC_LC_44100_STEREO),
                ),
                media_format(
                    StreamType::MainAudio,
                    AudioType::Media,
                    None,
                    Some(AudioFormat::AAC_LC_48000_STEREO),
                ),
            ],
            &[AudioLatency {
                stream_type: Some(StreamType::MainHighAudio),
                audio_type: Some(AudioType::Media),
                sr: None,
                ss: None,
                ch: None,
                input_latency_micros: None,
                output_latency_micros: Some(35_000),
            }],
        )
        .expect("media output");

        assert_eq!(selected.stream_type, StreamType::MainHighAudio);
        assert_eq!(selected.audio_format, AudioFormat::AAC_LC_44100_STEREO);
        assert_eq!(selected.sample_rate, 44_100);
        assert_eq!(selected.channels, 2);
        assert_eq!(selected.latency, Duration::from_millis(35));
    }

    #[test]
    fn ignores_input_only_media_formats() {
        assert!(
            media_audio_config(
                &[media_format(
                    StreamType::MainHighAudio,
                    AudioType::Media,
                    Some(AudioFormat::AAC_LC_44100_STEREO),
                    None,
                )],
                &[],
            )
            .is_none()
        );
    }

    #[test]
    fn falls_back_to_advertised_pcm_and_default_latency() {
        let selected = media_audio_config(
            &[media_format(
                StreamType::MainHighAudio,
                AudioType::Media,
                None,
                Some(AudioFormat::PCM_48000_STEREO),
            )],
            &[],
        )
        .expect("PCM media output");

        assert_eq!(selected.audio_format, AudioFormat::PCM_48000_STEREO);
        assert_eq!(selected.sample_rate, 48_000);
        assert_eq!(selected.latency, Duration::from_millis(100));
    }

    #[tokio::test]
    async fn pcm_recorder_delivers_captured_samples_to_catplay() {
        let (input_tx, input_rx) = mpsc::channel(1);
        let (samples_tx, samples_rx) = tokio::sync::oneshot::channel();
        let mut recorder = MediaPcmRecorder::new(input_rx);
        recorder.init(Box::new(PcmSink(Some(samples_tx)))).unwrap();
        recorder.start();
        input_tx.send(vec![11, -7, 24]).await.unwrap();

        let samples = tokio::time::timeout(Duration::from_secs(1), samples_rx)
            .await
            .expect("PCM was forwarded")
            .expect("sink remained open");
        assert_eq!(samples, [11, -7, 24]);
        recorder.stop(false);
    }

    #[test]
    fn hevc_follows_the_accessory_not_the_default() {
        assert!(expects_hevc(false, false, "475.8.2"));
        assert!(!expects_hevc(false, false, "320.14"));

        assert!(expects_hevc(true, false, "320.14"));
        assert!(expects_hevc(false, true, "320.14"));
        assert!(!expects_hevc(false, false, ""));
    }

    fn delta() -> EncodedFrame {
        EncodedFrame {
            data: vec![0u8; 4],
            nals: Vec::new(),
            keyframe: false,
            config: None,
        }
    }

    fn keyframe() -> EncodedFrame {
        EncodedFrame {
            data: vec![1u8; 8],
            nals: Vec::new(),
            keyframe: true,
            config: Some(AvccConfig {
                nal_size_len: 4,
                sps_pps: vec![0x67, 0x42, 0x68, 0xce],
            }),
        }
    }

    #[tokio::test]
    async fn first_keyframe_skips_deltas() {
        let (tx, mut rx) = mpsc::channel(8);
        let (kf_tx, _kf_rx) = mpsc::channel(1);
        // Sent after the wait has drained the channel.
        let producer = tokio::spawn(async move {
            for _ in 0..3 {
                tx.send(delta()).await.unwrap();
            }
            tx.send(keyframe()).await.unwrap();
        });

        let frame = wait_for_first_keyframe(&mut rx, &kf_tx)
            .await
            .expect("keyframe");
        assert!(frame.config.is_some());
        assert_eq!(frame.data.len(), 8);
        producer.await.unwrap();
    }

    #[tokio::test]
    async fn stale_frames_dropped_and_keyframe_requested() {
        let (tx, mut rx) = mpsc::channel(8);
        let (kf_tx, mut kf_rx) = mpsc::channel(1);
        // A stale keyframe is dropped too.
        tx.send(keyframe()).await.unwrap();
        tx.send(delta()).await.unwrap();

        let fresh = tokio::spawn(async move {
            tokio::time::sleep(Duration::from_millis(20)).await;
            tx.send(keyframe()).await.unwrap();
        });

        let frame = wait_for_first_keyframe(&mut rx, &kf_tx)
            .await
            .expect("keyframe");
        assert!(frame.config.is_some());
        assert!(
            kf_rx.try_recv().is_ok(),
            "a keyframe should have been requested"
        );
        fresh.await.unwrap();
    }

    #[tokio::test]
    async fn encoder_closing_without_a_keyframe_errors() {
        let (tx, mut rx) = mpsc::channel(8);
        let (kf_tx, _kf_rx) = mpsc::channel(1);
        tx.send(delta()).await.unwrap();
        drop(tx);

        assert!(wait_for_first_keyframe(&mut rx, &kf_tx).await.is_err());
    }

    fn only(events: Vec<TouchEvent>) -> (TouchEventType, u32, f64, f64) {
        assert_eq!(events.len(), 1, "{events:?}");
        let e = &events[0];
        (e.event_type, e.slot, e.x, e.y)
    }

    #[test]
    fn touch_report_gesture() {
        let mut touching = [false; 2];

        let down = parse_touch_report(&[0x01, 0xc7, 0x01, 0xeb, 0x02], &mut touching);
        assert_eq!(only(down), (TouchEventType::Down, 0, 455.0, 747.0));

        let mv = parse_touch_report(&[0x01, 0x47, 0x01, 0xfb, 0x02], &mut touching);
        assert_eq!(only(mv), (TouchEventType::Motion, 0, 327.0, 763.0));

        let up = parse_touch_report(&[0x00, 0x00, 0x00, 0x32, 0x03], &mut touching);
        assert_eq!(only(up).0, TouchEventType::Up);
        assert_eq!(touching, [false; 2]);

        assert!(parse_touch_report(&[0, 0, 0, 0, 0], &mut touching).is_empty());
        assert!(parse_touch_report(&[0x01], &mut touching).is_empty());
    }

    #[test]
    fn touch_report_gesture_long_format() {
        let mut touching = [false; 2];

        let down = parse_touch_report(
            &[0x00, 0x01, 0x04, 0x01, 0x72, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00],
            &mut touching,
        );
        assert_eq!(only(down), (TouchEventType::Down, 0, 260.0, 370.0));

        let mv = parse_touch_report(
            &[0x00, 0x01, 0x0b, 0x01, 0x6b, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00],
            &mut touching,
        );
        assert_eq!(only(mv), (TouchEventType::Motion, 0, 267.0, 363.0));

        let up = parse_touch_report(
            &[0x00, 0x00, 0x74, 0x00, 0x56, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00],
            &mut touching,
        );
        assert_eq!(only(up), (TouchEventType::Up, 0, 116.0, 342.0));
    }

    #[test]
    fn touch_report_two_fingers() {
        let mut touching = [false; 2];

        let first = parse_touch_report(
            &[0x00, 0x01, 0x08, 0x01, 0x5a, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00],
            &mut touching,
        );
        assert_eq!(only(first), (TouchEventType::Down, 0, 264.0, 90.0));

        let both = parse_touch_report(
            &[0x00, 0x01, 0x08, 0x01, 0x5a, 0x00, 0x01, 0x01, 0x7b, 0x03, 0xe2, 0x00],
            &mut touching,
        );
        let both: Vec<_> = both.iter().map(|e| (e.event_type, e.slot)).collect();
        assert_eq!(both, [(TouchEventType::Motion, 0), (TouchEventType::Down, 1)]);

        let first_up = parse_touch_report(
            &[0x00, 0x00, 0x08, 0x01, 0x5a, 0x00, 0x01, 0x01, 0x7b, 0x03, 0xe2, 0x00],
            &mut touching,
        );
        let first_up: Vec<_> = first_up.iter().map(|e| (e.event_type, e.slot)).collect();
        assert_eq!(first_up, [(TouchEventType::Up, 0), (TouchEventType::Motion, 1)]);

        let second_up = parse_touch_report(
            &[0x00, 0x00, 0x08, 0x01, 0x5a, 0x00, 0x01, 0x00, 0x7b, 0x03, 0xe2, 0x00],
            &mut touching,
        );
        assert_eq!(only(second_up), (TouchEventType::Up, 1, 891.0, 226.0));
        assert_eq!(touching, [false; 2]);
    }
}

#[cfg(test)]
mod main_audio_tests {
    use super::*;
    use catplay_carplay::modes::ResourceManager;

    /// The CFMOTO's `/info`: both resources permanently the accessory's, take constraint 500.
    #[test]
    fn takes_main_audio_from_the_accessory() {
        let owned = ResourceManager::accessory_owned(
            ResourceConstraint::UserInitiated,
            ResourceConstraint::UserInitiated,
        );
        let mut modes = ResourceController::new(owned, owned);
        take_screen(&mut modes);
        assert_eq!(modes.main_audio.entity(), EntityEnum::Accessory);
        take_main_audio(&mut modes);
        assert_eq!(modes.main_audio.entity(), EntityEnum::Controller);
    }
}

#[cfg(test)]
mod audio_latency_tests {
    use super::*;

    #[test]
    fn requested_latency_overrides_the_advertised_one() {
        assert_eq!(requested_audio_latency(Duration::from_millis(35)), REQUESTED_MEDIA_AUDIO_LATENCY.unwrap());
    }
}

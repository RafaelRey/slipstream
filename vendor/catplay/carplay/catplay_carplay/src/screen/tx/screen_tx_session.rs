use std::{
    collections::VecDeque,
    net::TcpStream,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

use async_trait::async_trait;
use catplay_tokio::{CItem, TcpSession, TcpSink};
use catplay_util::{AsyncShutdown, EventSleeper, EventToken, deadline, event_select, notify::Notify};
use log::{debug, warn};

use crate::{
    cipher::AirPlayStreamEncryption,
    clock::MediaClockBox,
    rtsp_frame::{RtspError, RtspResult},
    screen::{ScreenFrame, ScreenFrameCodec, ScreenSenderStats, tx::screen_tx_proxy::ScreenTransmitProxy},
    video::{AvccConfigExtended, EncodedVideoFrame, Pts},
};

pub enum ScreenTransmitOp {
    Configure(AvccConfigExtended, Pts),
    Frame(EncodedVideoFrame),
    TransmitterDropped,
}

impl ScreenTransmitOp {
    pub fn is_frame(&self) -> bool {
        matches!(self, ScreenTransmitOp::Frame(_))
    }

    pub fn is_shutdown(&self) -> bool {
        matches!(self, ScreenTransmitOp::TransmitterDropped)
    }

    pub fn is_configure(&self) -> bool {
        matches!(self, ScreenTransmitOp::Configure(..))
    }
}

pub struct ScreenTransmitSession {
    closed: Arc<Mutex<bool>>,

    clock: MediaClockBox,
    cipher: AirPlayStreamEncryption,
    stream_connection_id: u64,

    keep_alive_interval: Duration,
    last_keepalive: Instant,

    pending_ops: Arc<Mutex<VecDeque<ScreenTransmitOp>>>,
    nal_size_len: usize,
    /// Set by a config frame, cleared by the video frame that follows it - see
    /// [`ScreenFrame::mark_opening_frame`].
    opening_frame: bool,
    /// What the next keep-alive reports about the interval it closes.
    frames_since_keepalive: u32,
    bytes_since_keepalive: u64,
    queued_frames_sum: u64,
    queued_frames_samples: u64,

    notify_frame_added: Notify,
    notify_frame_consumed: Notify,
}

impl ScreenTransmitSession {
    pub const DEFAULT_MAX_PENDING_FRAMES: usize = 8;
    pub const DEFAULT_KEEP_ALIVE: Duration = Duration::from_millis(1000);
    const NOTSENT_LOWAT: libc::c_int = 32 * 1024;

    pub fn new(
        cipher: AirPlayStreamEncryption,
        stream_connection_id: u64,
        clock: MediaClockBox,
        max_pending_frames: usize,
        keep_alive_interval: Duration,
        stream_latency: Duration,
    ) -> (Self, ScreenTransmitProxy) {
        let pending_ops = Arc::new(Mutex::new(VecDeque::with_capacity(max_pending_frames * 4)));
        let closed = Arc::new(Mutex::new(false));
        let notify_frame_added = Notify::new();
        let notify_frame_consumed = Notify::new();

        let proxy = ScreenTransmitProxy::new(
            stream_latency,
            pending_ops.clone(),
            closed.clone(),
            notify_frame_added.clone(),
            notify_frame_consumed.clone(),
            max_pending_frames,
        );

        let me = Self {
            closed,

            clock,
            cipher,
            stream_connection_id,

            keep_alive_interval,
            last_keepalive: Instant::now(),
            nal_size_len: 4,
            opening_frame: false,
            frames_since_keepalive: 0,
            bytes_since_keepalive: 0,
            queued_frames_sum: 0,
            queued_frames_samples: 0,

            pending_ops,
            notify_frame_added,
            notify_frame_consumed,
        };
        (me, proxy)
    }

    fn close(&mut self) {
        *self.closed.lock().unwrap() = true;
        self.notify_frame_consumed.notify();
    }
}

#[async_trait]
impl TcpSession for ScreenTransmitSession {
    type Codec = ScreenFrameCodec;
    type Error = RtspError;

    fn init_codec(&mut self) -> RtspResult<ScreenFrameCodec> {
        let codec = ScreenFrameCodec::new(self.cipher, self.stream_connection_id, false);
        Ok(codec)
    }

    /// Bounds unsent bytes in the kernel, so a slow link backs up into the queue instead.
    fn init_stream(&mut self, stream: &mut TcpStream) -> RtspResult<()> {
        stream.set_nodelay(true)?;
        #[cfg(any(target_os = "linux", target_os = "android"))]
        {
            use std::os::fd::AsRawFd;
            let lowat: libc::c_int = Self::NOTSENT_LOWAT;
            // SAFETY: a valid fd and a c_int option the size passed.
            let ret = unsafe {
                libc::setsockopt(
                    stream.as_raw_fd(),
                    libc::IPPROTO_TCP,
                    libc::TCP_NOTSENT_LOWAT,
                    (&lowat as *const libc::c_int).cast(),
                    std::mem::size_of::<libc::c_int>() as libc::socklen_t,
                )
            };
            if ret != 0 {
                warn!("TCP_NOTSENT_LOWAT failed: {}", std::io::Error::last_os_error());
            }
        }
        Ok(())
    }

    async fn reconcile(&mut self, sink: &mut dyn TcpSink<Self>) -> RtspResult<()> {
        let mut ops = self.pending_ops.lock().unwrap();
        let shutting_down = ops.iter().any(|op| op.is_shutdown());
        let writable = sink.is_writable() || shutting_down;

        if !writable {
            debug!("Skip reconcile, socket unwritable");
            return Ok(());
        }

        // Sampled before the drain: how far behind the sink was when this woke.
        self.queued_frames_sum += ops.iter().filter(|op| op.is_frame()).count() as u64;
        self.queued_frames_samples += 1;

        // A frame at a time: frames left queued are ones the sender can still drop.
        while let Some(elem) = ops.pop_front() {
            if elem.is_frame() && !sink.is_writable() && !shutting_down {
                ops.push_front(elem);
                break;
            }
            match elem {
                ScreenTransmitOp::Configure(config, pts) => {
                    debug!("Writing AVCC config now");
                    self.nal_size_len = config.avcc.nal_size_len;
                    self.opening_frame = true;
                    sink.write(ScreenFrame::config(&config, pts.0, self.clock.as_ref()))?;
                }
                ScreenTransmitOp::Frame(frame) => {
                    warn!("Flushing video frame pts={:?} keyframe={}", frame.pts, frame.is_known_keyframe());
                    let mut screen_frame = ScreenFrame::video_proxied(frame, self.nal_size_len, self.clock.as_ref())
                        .map_err(|e| RtspError::UnexpectedState(format!("unexpected failure during NAL serialization: {e:?}")))?;
                    if std::mem::take(&mut self.opening_frame) {
                        screen_frame.mark_opening_frame();
                    }
                    self.frames_since_keepalive += 1;
                    self.bytes_since_keepalive += screen_frame.data.len() as u64;
                    sink.write_composite(screen_frame)?;
                    self.notify_frame_consumed.notify();
                }
                _ => {}
            }
        }

        // Send periodic keep-alives (if outside low-power mode)
        let now = Instant::now();
        if !self.keep_alive_interval.is_zero() && now > self.last_keepalive + self.keep_alive_interval {
            let elapsed = now.duration_since(self.last_keepalive).as_secs_f64().max(f64::MIN_POSITIVE);
            let frames = std::mem::take(&mut self.frames_since_keepalive);
            let stats = ScreenSenderStats {
                tx_usage_avg: std::mem::take(&mut self.bytes_since_keepalive) as f64 / elapsed,
                encoder_current_fps: (frames as f64 / elapsed).round() as u32,
                sent_frames_avg: frames,
                queued_frames_avg: (std::mem::take(&mut self.queued_frames_sum)
                    / std::mem::replace(&mut self.queued_frames_samples, 0).max(1)) as u32,
                loss_avg: 0.0,
            };
            self.last_keepalive = now;
            sink.write(ScreenFrame::keep_alive_with_stats(&stats))?;
        }

        if shutting_down {
            return Err(RtspError::DisconnectNow);
        }

        Ok(())
    }

    async fn on_eof(&mut self, status: Option<RtspError>) {
        warn!("Observed EOF on screen socket! {status:?}");
        self.close();
    }

    async fn on_msg(&mut self, _sink: &mut dyn TcpSink<Self>, _msg: CItem<Self::Codec>) -> RtspResult<()> {
        Err(RtspError::ProtocolViolationGeneric)
    }
}

impl EventSleeper for ScreenTransmitSession {
    async fn sleep(&mut self) -> Option<EventToken> {
        event_select!(self.notify_frame_added, deadline(Instant::now() + Duration::from_millis(100)))
    }
}

impl AsyncShutdown for ScreenTransmitSession {
    async fn shutdown(&mut self) {}
}

impl Drop for ScreenTransmitSession {
    fn drop(&mut self) {
        self.close();
    }
}

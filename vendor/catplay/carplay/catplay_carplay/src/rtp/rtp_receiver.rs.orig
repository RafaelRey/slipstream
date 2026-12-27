use std::{net::SocketAddr, sync::Arc, time::Duration};

use catplay_tokio::UdpHelper;
use catplay_util::{ArcBox, AsyncShutdown, EventReconciler, EventSleeper};
use log::{debug, info, warn};

use crate::{
    audio::{
        AudioPlayerBox, AudioRecorderBox, AudioStreamBasicDescription,
        codec::{
            AudioDecoderFactory, AudioEncoder, AudioEncoderFactory,
            runtime::{AudioDecoderDispatch, AudioEncoderDispatch},
        },
    },
    cipher::AirPlayStreamEncryption,
    clock::MediaClockProxy,
    msg::{StreamDescriptionAudio, StreamDescriptionResponseAudio, StreamType},
    rtp::{AudioTimeline, RTP_BUFFER_PAD, RTP_PACKET_MAX, RtcpSession, play::RtpSession, record::RtpSessionTx},
    rtsp_frame::{RtspError, RtspResult},
};

#[derive(EventSleeper, AsyncShutdown)]
pub struct RtpReceiver {
    _stream: StreamDescriptionAudio,

    #[sleep]
    #[shutdown(take)]
    socket_rx: Option<UdpHelper<RTP_PACKET_MAX, RTP_BUFFER_PAD, RtpSession<AudioDecoderDispatch>>>,
    #[sleep]
    #[shutdown(take)]
    socket_tx: Option<UdpHelper<RTP_PACKET_MAX, RTP_BUFFER_PAD, RtpSessionTx<AudioEncoderDispatch>>>,
    #[sleep]
    #[shutdown(take)]
    socket_ctrl: Option<UdpHelper<RTP_PACKET_MAX, RTP_BUFFER_PAD, RtcpSession>>,

    pub local_port_rtp: u16,
    pub local_port_rtcp: u16,
    pub latency: Duration,
    timeline: Arc<AudioTimeline>,
}

#[derive(Debug, thiserror::Error, Clone, PartialEq)]
pub enum RtpReceiverError {
    #[error("Stream closed: {stream_type:?} receiver={receiver}: {error}")]
    StreamClosed {
        stream_type: StreamType,
        receiver: bool,
        #[source]
        error: ArcBox<RtspError>,
    },
}

impl RtpReceiver {
    fn effective_audio_encryption(encryption: AirPlayStreamEncryption, stream_type: StreamType, receiver: bool) -> AirPlayStreamEncryption {
        if stream_type.supports_legacy_audio_aes() {
            return encryption;
        }

        match encryption {
            AirPlayStreamEncryption::Aes { .. } => {
                warn!(
                    "[{}] Downgrading {:?} encryption from AES to None",
                    if receiver { "RX" } else { "TX" },
                    stream_type
                );
                AirPlayStreamEncryption::None
            }
            encryption => encryption,
        }
    }

    pub fn init_codec(desc: &StreamDescriptionAudio) -> RtspResult<AudioDecoderDispatch> {
        let asbd = AudioStreamBasicDescription::try_from(desc.audio_format).map_err(|_| RtspError::NotSupported)?;

        let codec = match AudioDecoderDispatch::new(asbd) {
            Err(err) => {
                debug!("Failed to initialize audio codec: {err:?}");
                return Err(RtspError::NotSupported);
            }
            Ok(v) => v,
        };

        Ok(codec)
    }

    fn new_common(
        mut bind_ip: SocketAddr,
        peer_ip: SocketAddr,
        d: &StreamDescriptionAudio,
        session: RtpSession<AudioDecoderDispatch>,
        mut session_tx: Option<RtpSessionTx<AudioEncoderDispatch>>,
    ) -> RtspResult<Self> {
        let mut socket_tx = None;
        let session_ctrl = RtcpSession::default();

        bind_ip.set_port(0);
        let socket_rx = UdpHelper::bind(bind_ip, session)?;
        debug!("Bind RTP: {}", socket_rx.1);
        let socket_ctrl = UdpHelper::bind(bind_ip, session_ctrl)?;
        debug!("Bind RTCP: {}", socket_ctrl.1);

        if let Some(control_port) = d.control_port {
            let mut rtcp_remote = peer_ip;
            rtcp_remote.set_port(control_port);
            debug!("Bind RTCP reverse: {rtcp_remote}");
            socket_ctrl.0.connect_finish(rtcp_remote)?;
        }

        if let Some(mut session_tx) = session_tx.take() {
            debug!("Attaching recorder sink to RTP session");
            let Some(data_port) = d.data_port else {
                return Err(RtspError::ProtocolViolationGeneric);
            };

            let mut rtp_remote = peer_ip;
            rtp_remote.set_port(data_port);
            session_tx.start_recording();

            let (socket, rtp_remote_bind, _) = UdpHelper::connect(rtp_remote, session_tx)?;
            debug!("RTP connect tx: {rtp_remote_bind} -> {rtp_remote}");
            socket_tx.replace(socket);
        }

        Ok(Self {
            _stream: d.clone(),
            socket_rx: Some(socket_rx.0),
            socket_tx,
            socket_ctrl: Some(socket_ctrl.0),

            local_port_rtp: socket_rx.1.port(),
            local_port_rtcp: socket_ctrl.1.port(),
            latency: Duration::from_millis(d.audio_latency_ms),
            timeline: Default::default(),
        })
    }

    #[allow(clippy::too_many_arguments)]
    pub fn new(
        bind_ip: SocketAddr,
        peer_ip: SocketAddr,
        mut encryption: AirPlayStreamEncryption,
        d: &StreamDescriptionAudio,

        // Player
        codec: AudioDecoderDispatch,
        sink: AudioPlayerBox<i16>,
        // Recorder (optional)
        codec_record: Option<AudioEncoderDispatch>,
        sink_record: Option<AudioRecorderBox<i16>>,
    ) -> RtspResult<Self> {
        encryption = Self::effective_audio_encryption(encryption, d.stream_type, true);

        let latency = Duration::from_millis(d.audio_latency_ms);
        let stream_connection_id = d.stream_connection_id;
        let session = RtpSession::new(encryption, stream_connection_id, latency, codec, sink, true)?;
        let session_tx = match (encryption, codec_record, sink_record) {
            (encryption, Some(codec_record), Some(sink_record)) => Some(RtpSessionTx::new(
                encryption,
                stream_connection_id,
                d.stream_type,
                codec_record,
                sink_record,
                true,
            )?),
            _ => None,
        };

        Self::new_common(bind_ip, peer_ip, d, session, session_tx)
    }

    pub fn new_tx(
        mut bind_ip: SocketAddr,
        _peer_ip: SocketAddr,
        mut encryption: AirPlayStreamEncryption,
        d: &mut StreamDescriptionAudio,

        // Player (optional)
        player: Option<(AudioDecoderDispatch, AudioPlayerBox<i16>)>,
    ) -> RtspResult<Self> {
        encryption = Self::effective_audio_encryption(encryption, d.stream_type, false);

        let latency = Duration::from_millis(d.audio_latency_ms);
        let stream_connection_id = d.stream_connection_id;
        let mut socket_rx = None;
        let timeline = Arc::new(AudioTimeline::default());
        let session_ctrl = RtcpSession::new(timeline.clone());

        bind_ip.set_port(0);

        if let Some((codec, sink)) = player {
            debug!("Attaching player sink to RTP TX session");
            let session = RtpSession::new(encryption, stream_connection_id, latency, codec, sink, false)?;
            let socket = UdpHelper::bind(bind_ip, session)?;
            d.data_port.replace(socket.1.port());
            socket_rx.replace(socket.0);
        }

        let socket_ctrl = UdpHelper::bind(bind_ip, session_ctrl)?;
        debug!("Bind RTCP: {}", socket_ctrl.1);
        d.control_port.replace(socket_ctrl.1.port());

        Ok(Self {
            _stream: d.clone(),
            socket_rx,
            socket_tx: None,
            socket_ctrl: Some(socket_ctrl.0),

            local_port_rtp: 0,
            local_port_rtcp: 0,
            latency,
            timeline,
        })
    }

    /// The clock the receiver is synchronized to, for time announces.
    pub fn set_media_clock(&self, clock: MediaClockProxy) {
        self.timeline.set_clock(clock);
    }

    /// Call once RECORD is accepted: audio is sent and announced from here on.
    pub fn start_sending(&self) {
        self.timeline.arm();
        info!("Audio RTP enabled after RECORD");
    }

    pub fn finish_tx(
        &mut self,
        _bind_ip: SocketAddr,
        peer_ip: SocketAddr,

        mut encryption: AirPlayStreamEncryption,

        d: &StreamDescriptionResponseAudio,
        // Recorder (required)
        recorder: (AudioEncoderDispatch, AudioRecorderBox<i16>),
    ) -> RtspResult<()> {
        debug!("Attaching recorder sink to RTP TX session");

        encryption = Self::effective_audio_encryption(encryption, d.stream_type, false);

        let sample_rate = recorder.0.output_type().sample_rate;
        let mut session = RtpSessionTx::new(encryption, d.stream_connection_id, d.stream_type, recorder.0, recorder.1, false)?;
        let mut rtp_remote = peer_ip;
        rtp_remote.set_port(d.data_port);

        self.timeline.set_sample_rate(sample_rate);
        self.timeline.set_latency_ms(self.latency.as_millis() as u32);
        session.set_timeline(self.timeline.clone());
        session.start_recording();

        if let Some(socket_ctrl) = self.socket_ctrl.as_mut()
            && let Some(control_port) = d.control_port
        {
            let mut rtcp_remote = peer_ip;
            rtcp_remote.set_port(control_port);
            debug!("Bind RTCP reverse: {rtcp_remote}");
            socket_ctrl.connect_finish(rtcp_remote)?;
        }

        let (socket, rtp_remote_bind, _) = UdpHelper::connect(rtp_remote, session)?;
        debug!("RTP connect tx: {rtp_remote_bind} -> {rtp_remote}");

        self.socket_tx.replace(socket);
        Ok(())
    }

    // Recorder side

    pub fn choose_input_pcm(output: AudioStreamBasicDescription) -> Option<AudioStreamBasicDescription> {
        // Decide which PCM variant should be used by the recorder
        // This is primarly just choosing PCM i16 + exact copy of sample rate and channel count from the requested output ASBD
        let input = AudioStreamBasicDescription::fill_pcm(output.sample_rate, 16, 16, output.channels(), false);
        Some(input)
    }

    pub fn init_codec_record(desc: &StreamDescriptionAudio) -> RtspResult<AudioEncoderDispatch> {
        let output = AudioStreamBasicDescription::try_from(desc.audio_format).map_err(|_| RtspError::NotSupported)?;
        let input = Self::choose_input_pcm(output).ok_or(RtspError::NotSupported)?;

        let codec = match AudioEncoderDispatch::new(input, output) {
            Err(err) => {
                debug!("Failed to initialize audio codec: {err:?}");
                return Err(RtspError::NotSupported);
            }
            Ok(v) => v,
        };

        Ok(codec)
    }
}

impl EventReconciler for RtpReceiver {
    type Error = RtpReceiverError;

    async fn reconcile(&mut self) -> Result<(), RtpReceiverError> {
        if let Some(socket_rx) = self.socket_rx.as_mut()
            && let Err(rx_status) = socket_rx.reconcile().await
        {
            let ret = rx_status.unwrap_or(RtspError::Closed);
            return Err(RtpReceiverError::StreamClosed {
                stream_type: self._stream.stream_type,
                receiver: true,
                error: ret.into(),
            });
        }

        if let Some(socket_tx) = self.socket_tx.as_mut()
            && let Err(tx_status) = socket_tx.reconcile().await
        {
            let ret = tx_status.unwrap_or(RtspError::Closed);
            return Err(RtpReceiverError::StreamClosed {
                stream_type: self._stream.stream_type,
                receiver: false,
                error: ret.into(),
            });
        }

        Ok(())
    }
}

#[cfg(test)]
mod send_gate_tests {
    use super::*;
    use crate::{
        audio::{AudioRecorder, AudioSinkBox, codec::AudioEncoder},
        clock::TimingServer,
        msg::{AudioFormat, AudioType},
    };
    use std::net::UdpSocket;

    struct Tone(Option<AudioSinkBox<i16>>);
    impl AudioRecorder for Tone {
        type Sample = i16;
        fn init(&mut self, sink: AudioSinkBox<i16>) -> RtspResult<()> {
            self.0 = Some(sink);
            Ok(())
        }
        fn start(&mut self) {
            let mut sink = self.0.take().unwrap();
            tokio::spawn(async move {
                loop {
                    sink.write(&[1000i16; 882]);
                    tokio::time::sleep(Duration::from_millis(10)).await;
                }
            });
        }
        fn stop(&mut self, _drain: bool) {}
    }

    /// Nothing leaves before RECORD; after it, audio flows and every announce keeps the latency.
    #[tokio::test]
    async fn nothing_is_sent_before_record() {
        let data = UdpSocket::bind("127.0.0.1:0").unwrap();
        let ctrl = UdpSocket::bind("127.0.0.1:0").unwrap();
        for s in [&data, &ctrl] {
            s.set_nonblocking(true).unwrap();
        }
        let mut d = StreamDescriptionAudio::new(
            7,
            Duration::from_millis(35),
            StreamType::MainHighAudio,
            AudioFormat::AAC_LC_44100_STEREO,
            AudioType::Media,
            None,
            None,
            false,
            false,
            false,
        );
        let enc = RtpReceiver::init_codec_record(&d).unwrap();
        let bind: SocketAddr = "127.0.0.1:0".parse().unwrap();
        let crypto = AirPlayStreamEncryption::ChaCha { shared_secret: [3; 32] };
        let mut rtp = RtpReceiver::new_tx(bind, bind, crypto, &mut d, None).unwrap();
        let (_timing, clock) = TimingServer::new();
        rtp.set_media_clock(clock);
        let resp = StreamDescriptionResponseAudio {
            data_port: data.local_addr().unwrap().port(),
            stream_type: StreamType::MainHighAudio,
            stream_connection_id: 7,
            control_port: Some(ctrl.local_addr().unwrap().port()),
            sample_time: None,
            timestamp: None,
            timestamp_raw_ns: None,
            supports_rtp_packet_redundancy: false,
            supports_high_accuracy_timestamps: false,
        };
        rtp.finish_tx(bind, bind, crypto, &resp, (enc, Box::new(Tone(None)))).unwrap();

        let mut buf = [0u8; 2000];
        let mut first_ts: Option<u32> = None;
        let mut drain = |packets: &mut usize, announces: &mut Vec<Vec<u8>>, first_ts: &mut Option<u32>| {
            while let Ok(n) = data.recv(&mut buf) {
                if first_ts.is_none() && n >= 12 {
                    *first_ts = Some(u32::from_be_bytes(buf[4..8].try_into().unwrap()));
                }
                *packets += 1;
            }
            while let Ok(n) = ctrl.recv(&mut buf) {
                announces.push(buf[..n].to_vec());
            }
        };

        let (mut packets, mut announces) = (0, Vec::new());
        tokio::time::sleep(Duration::from_millis(800)).await;
        drain(&mut packets, &mut announces, &mut first_ts);
        assert_eq!((packets, announces.len()), (0, 0), "sent before RECORD");

        rtp.start_sending();
        tokio::time::sleep(Duration::from_millis(1500)).await;
        drain(&mut packets, &mut announces, &mut first_ts);
        assert_eq!(first_ts, Some(0), "RTP timeline must start at zero after RECORD");
        assert!(packets > 50, "packets {packets}");
        assert!(!announces.is_empty(), "no announces after RECORD");
        for a in &announces {
            let playing = u32::from_be_bytes(a[4..8].try_into().unwrap());
            let next = u32::from_be_bytes(a[16..20].try_into().unwrap());
            assert_eq!(next.wrapping_sub(playing), 1543, "announce {a:02x?}");
        }
    }
}

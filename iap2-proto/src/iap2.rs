use std::sync::atomic::{AtomicU8, Ordering};

use bytes::{Buf, BytesMut};
use futures::stream::{SplitSink, SplitStream};
use futures::{SinkExt, StreamExt};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::sync::Mutex;
use tokio_util::codec::{Decoder, Encoder, Framed};

use std::collections::VecDeque;

use crate::error::Iap2Error;
use crate::link::{LinkAction, LinkState};
use crate::ops::syn::Syn;
use crate::packet::{ControlByte, Frame, Packet};
use crate::stream::{SessionTable, SessionType};

#[derive(Debug)]
pub struct Iap2Codec;

impl Decoder for Iap2Codec {
    type Item = Frame;
    type Error = Iap2Error;

    fn decode(&mut self, src: &mut BytesMut) -> Result<Option<Frame>, Iap2Error> {
        let mut pos = 0;
        while pos + 2 <= src.len() {
            if src[pos] == 0xFF && (src[pos + 1] == 0x5A || src[pos + 1] == 0x55) {
                break;
            }
            pos += 1;
        }
        // A trailing 0xFF may start the magic.
        if pos + 2 > src.len() && src.get(pos) != Some(&0xFF) {
            pos = src.len();
        }
        if pos > 0 {
            let skipped = src[..pos]
                .iter()
                .map(|b| format!("{b:02X}"))
                .collect::<Vec<_>>()
                .join(" ");
            tracing::warn!("Skipping {pos} byte(s) before valid magic: {skipped}");
            src.advance(pos);
        }
        if src.len() < 2 {
            return Ok(None);
        }
        match Frame::read(&src[..]) {
            Ok((frame, consumed)) => {
                src.advance(consumed);
                Ok(Some(frame))
            }
            Err(deku::DekuError::Incomplete(_)) => Ok(None),
            Err(e) => Err(Iap2Error::PacketDecoding(src.clone().freeze(), e)),
        }
    }
}

impl Encoder<Frame> for Iap2Codec {
    type Error = Iap2Error;

    fn encode(&mut self, frame: Frame, dst: &mut BytesMut) -> Result<(), Iap2Error> {
        let bytes = frame
            .to_bytes()
            .map_err(|err| Iap2Error::FrameEncoding(frame, err))?;
        dst.extend_from_slice(&bytes);
        Ok(())
    }
}

/// Kept unbuilt so `ack` is filled in at transmit time.
struct Queued {
    control: ControlByte,
    session_id: u8,
    payload: Vec<u8>,
}

pub struct Iap2<T> {
    // Split so a blocked receive doesn't stop keepalives going out.
    sink: Mutex<SplitSink<Framed<T, Iap2Codec>, Frame>>,
    stream: Mutex<SplitStream<Framed<T, Iap2Codec>>>,
    /// Whether anything at all has arrived on this transport - see [`Iap2::heard_from_peer`].
    heard_from_peer: std::sync::atomic::AtomicBool,
    seq: AtomicU8,
    /// Negotiated parameters plus the send window, retransmit queue and cumulative-ack timers.
    pub link: Mutex<LinkState>,
    /// Packets that arrived while the send window was full, oldest first.
    tx_queue: Mutex<VecDeque<Queued>>,
    pub session_table: Mutex<SessionTable>,
}

pub trait Stream: AsyncWriteExt + AsyncReadExt + Unpin {}
impl<S: AsyncWriteExt + AsyncReadExt + Unpin> Stream for S {}

// From iap2-rs.
const INITIAL_SEQ: u8 = 0x9D;

/// For bare ACKs and keepalives, as an iPhone does.
pub const LINK_SESSION_ID: u8 = 0;

impl<S: Stream> Iap2<S> {
    /// From the accessory's SYN; accessories differ, and other IDs are silently dropped.
    pub async fn control_session_id(&self) -> Result<u8, Iap2Error> {
        self.session_table
            .lock()
            .await
            .find_type(SessionType::Control)
            .map(|s| s.id)
            .ok_or(Iap2Error::ControlSessionError(
                "No control session in session table",
            ))
    }

    fn wrap(stream: S) -> Self {
        let framed = Framed::new(stream, Iap2Codec);
        let (sink, stream) = framed.split();
        Iap2 {
            sink: Mutex::new(sink),
            stream: Mutex::new(stream),
            heard_from_peer: std::sync::atomic::AtomicBool::new(false),
            seq: AtomicU8::new(INITIAL_SEQ),
            link: Mutex::new(LinkState::new()),
            tx_queue: Mutex::new(VecDeque::new()),
            session_table: Mutex::new(SessionTable::new()),
        }
    }

    pub async fn start(stream: S) -> Result<Self, Iap2Error> {
        let iap2 = Iap2::wrap(stream);
        let table = Syn(&iap2).perform().await?;
        *iap2.session_table.lock().await = table;
        Ok(iap2)
    }

    /// Renegotiates the link on this channel from a SYN that arrived mid-session.
    pub async fn resync(&self, syn: Packet) -> Result<(), Iap2Error> {
        self.tx_queue.lock().await.clear();
        let table = Syn(self).answer(syn).await?;
        *self.session_table.lock().await = table;
        Ok(())
    }

    /// False on a channel with no iAP session behind it.
    pub(crate) fn heard_from_peer(&self) -> bool {
        self.heard_from_peer.load(Ordering::Relaxed)
    }

    pub async fn make_packet(
        &self,
        control: ControlByte,
        session_id: u8,
        payload: Vec<u8>,
    ) -> Packet {
        let ack = self.link.lock().await.ack_field();
        self.make_packet_with_ack(control, session_id, payload, ack)
    }

    fn make_packet_with_ack(
        &self,
        control: ControlByte,
        session_id: u8,
        payload: Vec<u8>,
        ack: u8,
    ) -> Packet {
        // `seq` is the next data packet's; acks repeat the last one.
        let next_seq = self.seq.load(Ordering::Relaxed);
        let seq = if payload.is_empty() {
            next_seq.wrapping_sub(1)
        } else {
            next_seq
        };
        Packet::new(control, seq, ack, session_id, payload)
    }

    /// Only payloads take a sequence number: acks repeat the last, and a gap freezes the
    /// accessory's cumulative ack.
    ///
    /// Never blocks on the window, since replies are sent from inside the receive loop that would
    /// read the ack. Packets that don't fit are queued for `maintain`.
    pub async fn send_packet(
        &self,
        control: ControlByte,
        session_id: u8,
        payload: Vec<u8>,
    ) -> Result<(), Iap2Error> {
        self.check_length(&payload).await?;

        // SYN completes before a window exists.
        let bypasses_window = payload.is_empty() || control.syn || control.rst;
        if !bypasses_window && self.link.lock().await.window_is_full() {
            tracing::debug!(
                session_id,
                bytes = payload.len(),
                "Send window full; queueing packet"
            );
            self.tx_queue.lock().await.push_back(Queued {
                control,
                session_id,
                payload,
            });
            return Ok(());
        }

        self.transmit(control, session_id, payload).await
    }

    async fn transmit(
        &self,
        control: ControlByte,
        session_id: u8,
        payload: Vec<u8>,
    ) -> Result<(), Iap2Error> {
        let consumes_seq = !payload.is_empty();
        let ack = self.link.lock().await.ack_field();
        let packet = self.make_packet_with_ack(control, session_id, payload.clone(), ack);
        {
            let mut sink = self.sink.lock().await;
            sink.send(Frame::Iap2(packet.clone())).await?;
        }
        if consumes_seq {
            self.seq.fetch_add(1, Ordering::Relaxed);
        }
        self.link.lock().await.record_sent(&packet, payload);
        Ok(())
    }

    async fn check_length(&self, payload: &[u8]) -> Result<(), Iap2Error> {
        let max = self.link.lock().await.params.max_length;
        let len = Packet::wire_len(payload.len());
        if len > usize::from(max) {
            return Err(Iap2Error::PacketTooLarge { len, max });
        }
        Ok(())
    }

    /// Returns how many went out.
    async fn drain_tx_queue(&self) -> Result<usize, Iap2Error> {
        let mut sent = 0;
        loop {
            if self.link.lock().await.window_is_full() {
                break;
            }
            let Some(queued) = self.tx_queue.lock().await.pop_front() else {
                break;
            };
            self.transmit(queued.control, queued.session_id, queued.payload)
                .await?;
            sent += 1;
        }
        Ok(sent)
    }

    /// Also the keepalive: silence for `retx_timeout * max_retx` drops the link.
    pub async fn send_ack(&self) -> Result<(), Iap2Error> {
        self.transmit(ControlByte::with_ack(), LINK_SESSION_ID, Vec::new())
            .await
    }

    /// Lets the accessory re-SYN without waiting out its timeout. Best effort.
    pub async fn send_reset(&self) -> Result<(), Iap2Error> {
        let control = ControlByte {
            rst: true,
            ..Default::default()
        };
        self.transmit(control, LINK_SESSION_ID, Vec::new()).await
    }

    /// Cancellation-safe.
    pub async fn wait_for_link_work(&self) {
        if !self.tx_queue.lock().await.is_empty() && !self.link.lock().await.window_is_full() {
            return;
        }
        let deadline = self.link.lock().await.next_deadline();
        tokio::time::sleep_until(deadline).await;
    }

    /// Not cancellation-safe; keep it out of `select!`.
    pub async fn maintain(&self) -> Result<(), Iap2Error> {
        if self.drain_tx_queue().await? > 0 {
            return Ok(());
        }
        let action = self.link.lock().await.next_action();
        match action {
            LinkAction::Idle(_) => Ok(()),
            LinkAction::SendAck => self.send_ack().await,
            LinkAction::Retransmit(unacked) => {
                tracing::warn!(
                    seq = format_args!("{:#04x}", unacked.seq),
                    retx = unacked.retx,
                    "Retransmitting unacknowledged packet"
                );
                let ack = self.link.lock().await.ack_field();
                let packet = Packet::new(
                    unacked.control,
                    unacked.seq,
                    ack,
                    unacked.session_id,
                    unacked.payload.clone(),
                );
                self.sink.lock().await.send(Frame::Iap2(packet)).await?;
                self.link.lock().await.record_retransmit(unacked.seq);
                Ok(())
            }
            LinkAction::Dead { seq, retx } => Err(Iap2Error::RetransmitsExhausted { seq, retx }),
        }
    }

    /// The same SYN+ACK again, seq and all.
    pub(crate) async fn resend_syn_ack(&self) -> Result<(), Iap2Error> {
        let mut link = self.link.lock().await;
        let Some(sent) = link.syn_ack() else {
            return Ok(());
        };
        let packet = Packet::new(sent.control, sent.seq, link.ack_field(), sent.session_id, sent.payload);
        link.record_retransmit(sent.seq);
        drop(link);
        self.sink.lock().await.send(Frame::Iap2(packet)).await?;
        Ok(())
    }

    /// Off during identification and auth, which keepalives confuse on some accessories.
    pub async fn set_keepalive_enabled(&self, enabled: bool) {
        self.link.lock().await.keepalive_enabled = enabled;
    }

    /// Returns every packet, acks and SYNs included, for the handshake; and whether it was new.
    pub(crate) async fn receive_raw(&self) -> Result<(Packet, bool), Iap2Error> {
        let packet = loop {
            let frame = {
                let mut stream = self.stream.lock().await;
                stream.next().await.ok_or(Iap2Error::NoPacket)??
            };
            self.heard_from_peer.store(true, Ordering::Relaxed);
            match frame {
                Frame::Iap2(packet) => break packet,
                // Detects come on RFCOMM and again on the AirPlay tunnel.
                Frame::Detect(detect) => {
                    tracing::debug!("Echoing iAP1 detect");
                    self.sink.lock().await.send(Frame::Detect(detect)).await?;
                }
            }
        };
        let control = packet.header.control;

        if control.rst {
            tracing::warn!("Accessory reset the link");
            return Err(Iap2Error::LinkReset);
        }
        if control.sleep {
            tracing::info!("Accessory signalled device sleep");
        }

        if control.ack {
            let retired = self.link.lock().await.retire_acked(packet.header.ack);
            if retired > 0 {
                tracing::trace!(retired, "Acknowledged in-flight packets");
            }
        }
        if control.eak && !packet.payload.is_empty() {
            let retired = self.link.lock().await.retire_eak(&packet.payload);
            tracing::debug!(retired, "Extended ack retired out-of-order packets");
        }
        self.drain_tx_queue().await?;

        // Including the SYN, whose number our SYN+ACK must acknowledge.
        let is_new = if packet.payload.is_empty() || (control.eak && !control.syn) {
            true
        } else {
            self.link.lock().await.accept_rx(packet.header.seq)
        };

        Ok((packet, is_new))
    }

    /// Session data only: absorbs acks and retransmissions.
    pub async fn receive_packet(&self) -> Result<Packet, Iap2Error> {
        loop {
            let (packet, is_new) = self.receive_raw().await?;
            let control = packet.header.control;

            // Renegotiation is the caller's to handle.
            if control.syn {
                return Ok(packet);
            }

            if packet.payload.is_empty() || control.eak {
                continue;
            }

            if !is_new {
                tracing::debug!(
                    seq = format_args!("{:#04x}", packet.header.seq),
                    "Duplicate packet; re-acknowledging without dispatching"
                );
                self.send_ack().await?;
                continue;
            }

            if self.link.lock().await.must_ack_now() {
                self.send_ack().await?;
            }
            return Ok(packet);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use bytes::BufMut;
    use tokio::io::AsyncReadExt;

    /// Non-iAP2 bytes before the SYN are skipped, not treated as a broken frame.
    #[test]
    fn junk_without_magic_waits_for_more() {
        let mut src = BytesMut::from(
            &[0x00, 0x08, 0x00, 0x04, 0x08, 0x01, 0x10, 0x00, 0x18, 0x02, 0x20, 0x24][..],
        );
        assert!(Iap2Codec.decode(&mut src).unwrap().is_none());
        assert!(src.is_empty());

        let mut src = BytesMut::from(&[0x20, 0x24, 0xFF][..]);
        assert!(Iap2Codec.decode(&mut src).unwrap().is_none());
        assert_eq!(&src[..], &[0xFF]);
    }

    fn control_payload() -> Vec<u8> {
        vec![0x40, 0x40, 0x00, 0x06, 0xaa, 0x05]
    }

    /// `(seq, payload_len)` per packet.
    async fn drain(peer: &mut tokio::io::DuplexStream) -> Vec<(u8, usize)> {
        let mut buf = Vec::new();
        let mut chunk = [0u8; 512];
        let n = peer.read(&mut chunk).await.unwrap();
        buf.extend_from_slice(&chunk[..n]);

        let mut packets = Vec::new();
        let mut rest = buf.as_slice();
        while !rest.is_empty() {
            let (frame, consumed) = Frame::read(rest).expect("a whole frame");
            if let Frame::Iap2(packet) = frame {
                packets.push((packet.header.seq, packet.payload.len()));
            }
            rest = &rest[consumed..];
        }
        packets
    }

    #[tokio::test]
    async fn pure_acks_do_not_consume_a_sequence_number() {
        let (ours, mut theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);

        iap2.send_packet(ControlByte::with_ack(), 2, control_payload())
            .await
            .unwrap();
        for _ in 0..3 {
            iap2.send_packet(ControlByte::with_ack(), LINK_SESSION_ID, Vec::new())
                .await
                .unwrap();
        }
        iap2.send_packet(ControlByte::with_ack(), 2, control_payload())
            .await
            .unwrap();

        assert_eq!(
            drain(&mut theirs).await,
            vec![
                (INITIAL_SEQ, 6),
                (INITIAL_SEQ, 0),
                (INITIAL_SEQ, 0),
                (INITIAL_SEQ, 0),
                (INITIAL_SEQ.wrapping_add(1), 6),
            ]
        );
    }

    async fn peer_sends(peer: &mut tokio::io::DuplexStream, packet: Packet) {
        use tokio::io::AsyncWriteExt;
        peer.write_all(&Frame::Iap2(packet).to_bytes().unwrap())
            .await
            .unwrap();
    }

    /// Runs `receive_packet` for its side effects; it would otherwise wait for session data.
    async fn pump<S: Stream>(iap2: &Iap2<S>) {
        let _ =
            tokio::time::timeout(std::time::Duration::from_millis(50), iap2.receive_packet()).await;
    }

    fn hex(s: &str) -> Vec<u8> {
        (0..s.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap())
            .collect()
    }

    #[tokio::test]
    async fn syn_handshake_acknowledges_the_accessorys_sequence() {
        use crate::ops::syn::Syn;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        let (ours, mut theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);

        // SYN at seq 0xa8, control session id 1.
        theirs
            .write_all(&hex("ff5a001780a8000068017fffff07d003e81e0601000299"))
            .await
            .unwrap();

        let peer = tokio::spawn(async move {
            let mut buf = [0u8; 128];
            let n = theirs.read(&mut buf).await.unwrap();
            let (Frame::Iap2(reply), _) = Frame::read(&buf[..n]).unwrap() else {
                panic!("expected an iAP2 packet");
            };
            let ack = Packet::new(
                ControlByte::with_ack(),
                0xa8,
                reply.header.seq,
                0,
                Vec::new(),
            );
            theirs
                .write_all(&Frame::Iap2(ack).to_bytes().unwrap())
                .await
                .unwrap();
            reply
        });

        let table = Syn(&iap2)
            .perform()
            .await
            .expect("the handshake should complete");
        let reply = peer.await.unwrap();

        assert!(
            reply.header.control.syn && reply.header.control.ack,
            "expected SYN+ACK"
        );
        assert_eq!(
            reply.header.ack, 0xa8,
            "SYN+ACK must acknowledge the accessory's SYN sequence number"
        );

        let control = table
            .find_type(SessionType::Control)
            .expect("SYN declared a control session");
        assert_eq!(control.id, 1);

        let params = iap2.link.lock().await.params;
        assert_eq!(params.max_outstanding, 127);
        assert_eq!(params.max_cumack, 6);
    }

    #[tokio::test]
    async fn a_mid_session_syn_is_answered_on_the_same_link() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        let (ours, mut theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);
        // An old session: something received, something unacknowledged.
        iap2.link.lock().await.accept_rx(0x10);
        iap2.send_packet(ControlByte::with_ack(), 2, control_payload())
            .await
            .unwrap();
        let mut stale = [0u8; 128];
        let _ = theirs.read(&mut stale).await.unwrap();

        let (Frame::Iap2(syn), _) =
            Frame::read(&hex("ff5a001780a8000068017fffff07d003e81e0601000299")).unwrap()
        else {
            panic!("expected an iAP2 packet");
        };
        let peer = tokio::spawn(async move {
            let mut buf = [0u8; 128];
            let n = theirs.read(&mut buf).await.unwrap();
            let (Frame::Iap2(reply), _) = Frame::read(&buf[..n]).unwrap() else {
                panic!("expected an iAP2 packet");
            };
            let ack = Packet::new(
                ControlByte::with_ack(),
                0xa8,
                reply.header.seq,
                0,
                Vec::new(),
            );
            theirs
                .write_all(&Frame::Iap2(ack).to_bytes().unwrap())
                .await
                .unwrap();
            reply
        });

        iap2.resync(syn)
            .await
            .expect("the handshake should complete");
        let reply = peer.await.unwrap();

        assert!(reply.header.control.syn && reply.header.control.ack);
        assert_eq!(reply.header.ack, 0xa8);
        assert_eq!(iap2.link.lock().await.in_flight(), 0);
        assert_eq!(iap2.control_session_id().await.unwrap(), 1);
    }

    #[tokio::test]
    async fn a_repeated_syn_gets_the_same_syn_ack_again() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        let (ours, mut theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);
        let syn_bytes = hex("ff5a001780a8000068017fffff07d003e81e0601000299");
        let (Frame::Iap2(syn), _) = Frame::read(&syn_bytes).unwrap() else {
            panic!("expected an iAP2 packet");
        };
        let peer = tokio::spawn(async move {
            async fn reply(theirs: &mut tokio::io::DuplexStream) -> Packet {
                let mut buf = [0u8; 128];
                let n = theirs.read(&mut buf).await.unwrap();
                let (Frame::Iap2(reply), _) = Frame::read(&buf[..n]).unwrap() else {
                    panic!("expected an iAP2 packet");
                };
                reply
            }
            let first = reply(&mut theirs).await;
            theirs.write_all(&syn_bytes).await.unwrap();
            let second = reply(&mut theirs).await;
            let ack = Packet::new(ControlByte::with_ack(), 0xa8, second.header.seq, 0, Vec::new());
            theirs
                .write_all(&Frame::Iap2(ack).to_bytes().unwrap())
                .await
                .unwrap();
            (first, second)
        });

        iap2.resync(syn)
            .await
            .expect("the handshake should survive a repeated SYN");
        let (first, second) = peer.await.unwrap();

        assert!(second.header.control.syn && second.header.control.ack);
        assert_eq!(second.header.seq, first.header.seq);
        assert_eq!(second.payload, first.payload);
        assert_eq!(iap2.link.lock().await.in_flight(), 0);
    }

    #[tokio::test]
    async fn a_full_window_queues_the_next_packet() {
        let (ours, mut theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);
        iap2.link.lock().await.params.max_outstanding = 1;

        iap2.send_packet(ControlByte::with_ack(), 2, control_payload())
            .await
            .unwrap();
        iap2.send_packet(ControlByte::with_ack(), 2, control_payload())
            .await
            .unwrap();

        assert_eq!(drain(&mut theirs).await, vec![(INITIAL_SEQ, 6)]);
        assert_eq!(iap2.link.lock().await.in_flight(), 1);

        peer_sends(
            &mut theirs,
            Packet::new(ControlByte::with_ack(), 0x2a, INITIAL_SEQ, 0, Vec::new()),
        )
        .await;
        pump(&iap2).await;

        assert_eq!(
            drain(&mut theirs).await,
            vec![(INITIAL_SEQ.wrapping_add(1), 6)]
        );
    }

    #[tokio::test]
    async fn an_oversized_payload_is_refused() {
        let (ours, _theirs) = tokio::io::duplex(4096);
        let iap2 = Iap2::wrap(ours);
        iap2.link.lock().await.params.max_length = 64;

        let err = iap2
            .send_packet(ControlByte::with_ack(), 2, vec![0u8; 128])
            .await
            .expect_err("a packet over max_length must not go out");
        assert!(matches!(err, Iap2Error::PacketTooLarge { max: 64, .. }));
    }

    #[tokio::test]
    async fn a_link_reset_is_surfaced_as_an_error() {
        let (ours, mut theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);

        let rst = ControlByte {
            rst: true,
            ..Default::default()
        };
        peer_sends(&mut theirs, Packet::new(rst, 0x2a, 0, 0, Vec::new())).await;

        assert!(matches!(
            iap2.receive_packet().await,
            Err(Iap2Error::LinkReset)
        ));
    }

    #[tokio::test]
    async fn a_duplicate_packet_is_not_dispatched_twice() {
        let (ours, mut theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);

        let data = Packet::new(ControlByte::with_ack(), 0x2a, 0, 2, control_payload());
        peer_sends(&mut theirs, data.clone()).await;
        let first = iap2.receive_packet().await.unwrap();
        assert_eq!(first.header.seq, 0x2a);

        peer_sends(&mut theirs, data).await;
        pump(&iap2).await;
        assert_eq!(iap2.link.lock().await.ack_field(), 0x2a);
    }

    #[tokio::test]
    async fn payload_packets_advance_the_sequence() {
        let (ours, mut theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);

        for _ in 0..3 {
            iap2.send_packet(ControlByte::with_ack(), 2, control_payload())
                .await
                .unwrap();
        }

        let seqs: Vec<u8> = drain(&mut theirs).await.into_iter().map(|p| p.0).collect();
        assert_eq!(
            seqs,
            vec![
                INITIAL_SEQ,
                INITIAL_SEQ.wrapping_add(1),
                INITIAL_SEQ.wrapping_add(2)
            ]
        );
    }

    #[test]
    fn a_partial_frame_is_not_an_error() {
        for wire in [hex(DETECT), hex(ACCESSORY_SYN)] {
            let mut buf = BytesMut::new();
            for byte in &wire[..wire.len() - 1] {
                buf.put_u8(*byte);
                assert!(
                    matches!(Iap2Codec.decode(&mut buf), Ok(None)),
                    "decoded early at {} of {} bytes",
                    buf.len(),
                    wire.len()
                );
            }
            buf.put_u8(wire[wire.len() - 1]);
            assert!(matches!(Iap2Codec.decode(&mut buf), Ok(Some(_))));
            assert!(buf.is_empty(), "decoder left bytes behind");
        }
    }

    const ACCESSORY_SYN: &str = "ff5a001780a8000068017fffff07d003e81e0601000299";

    const DETECT: &str = "ff550200ee10";

    #[tokio::test]
    async fn start_echoes_the_detect_for_an_iap1_accessory() {
        let (ours, mut theirs) = tokio::io::duplex(1024);
        theirs.write_all(&hex(DETECT)).await.unwrap();

        let peer = tokio::spawn(async move {
            let mut echo = [0u8; 6];
            theirs.read_exact(&mut echo).await.unwrap();
            theirs.write_all(&hex(ACCESSORY_SYN)).await.unwrap();
            let mut buf = [0u8; 128];
            let n = theirs.read(&mut buf).await.unwrap();
            let (Frame::Iap2(reply), _) = Frame::read(&buf[..n]).unwrap() else {
                panic!("expected an iAP2 packet");
            };
            let ack = Packet::new(
                ControlByte::with_ack(),
                0xa8,
                reply.header.seq,
                0,
                Vec::new(),
            );
            theirs
                .write_all(&Frame::Iap2(ack).to_bytes().unwrap())
                .await
                .unwrap();
            echo
        });

        Iap2::start(ours).await.expect("handshake should complete");
        assert_eq!(peer.await.unwrap(), hex(DETECT).as_slice());
    }

    /// Detects also arrive mid-session, on the AirPlay tunnel.
    #[tokio::test]
    async fn a_detect_is_echoed_wherever_it_arrives() {
        let (ours, mut theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);

        let data = Packet::new(ControlByte::with_ack(), 0x2a, 0, 2, control_payload());
        peer_sends(&mut theirs, data).await;
        theirs.write_all(&hex(DETECT)).await.unwrap();
        peer_sends(
            &mut theirs,
            Packet::new(ControlByte::with_ack(), 0x2b, 0, 2, control_payload()),
        )
        .await;

        assert_eq!(iap2.receive_packet().await.unwrap().header.seq, 0x2a);
        assert_eq!(iap2.receive_packet().await.unwrap().header.seq, 0x2b);

        let mut buf = [0u8; 64];
        let n = theirs.read(&mut buf).await.unwrap();
        assert!(
            buf[..n].windows(6).any(|w| w == hex(DETECT).as_slice()),
            "the detect was never echoed: {:02x?}",
            &buf[..n]
        );
    }

    /// On the tunnel the SYN can come after the first attempt times out.
    #[tokio::test(start_paused = true)]
    async fn a_late_syn_is_still_picked_up() {
        use crate::ops::syn::Syn;

        let (ours, mut theirs) = tokio::io::duplex(1024);
        theirs.write_all(&hex(DETECT)).await.unwrap();
        let iap2 = Iap2::wrap(ours);

        tokio::spawn(async move {
            let mut echo = [0u8; 6];
            theirs.read_exact(&mut echo).await.unwrap();
            tokio::time::sleep(std::time::Duration::from_secs(7)).await;
            theirs.write_all(&hex(ACCESSORY_SYN)).await.unwrap();

            let mut buf = [0u8; 128];
            let n = theirs.read(&mut buf).await.unwrap();
            let (Frame::Iap2(reply), _) = Frame::read(&buf[..n]).unwrap() else {
                panic!("expected an iAP2 packet");
            };
            let ack = Packet::new(
                ControlByte::with_ack(),
                0xa8,
                reply.header.seq,
                0,
                Vec::new(),
            );
            theirs
                .write_all(&Frame::Iap2(ack).to_bytes().unwrap())
                .await
                .unwrap();
        });

        Syn(&iap2)
            .perform()
            .await
            .expect("a late SYN should still complete the handshake");
    }

    /// A silent RFCOMM channel is the wrong one; retrying it loses the accessory.
    #[tokio::test(start_paused = true)]
    async fn a_silent_channel_is_abandoned_without_retrying() {
        use crate::ops::syn::Syn;

        let (ours, _theirs) = tokio::io::duplex(1024);
        let iap2 = Iap2::wrap(ours);
        let started = tokio::time::Instant::now();

        let err = Syn(&iap2)
            .perform()
            .await
            .expect_err("a silent channel must not hang");

        assert!(matches!(err, Iap2Error::Timeout(_)), "got {err:?}");
        assert!(
            started.elapsed() < std::time::Duration::from_secs(10),
            "gave up after {:?}; that is a retry loop, not a single attempt",
            started.elapsed()
        );
    }
}

//! Negotiated link parameters and the window, retransmit and cumulative-ack bookkeeping.

use std::collections::VecDeque;

use tokio::time::{Duration, Instant};

use crate::packet::{ControlByte, Packet};
use crate::stream::SynPayload;

/// The accessory drops the link after about `retx_timeout * max_retx` of silence, which AirPlay
/// setup would otherwise be.
pub const KEEPALIVE_INTERVAL: Duration = Duration::from_secs(1);

/// `SynPayload` with `Duration`s and fallbacks for zeros.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LinkParams {
    pub version: u8,
    /// Can be 1: strictly lock-step.
    pub max_outstanding: u8,
    /// Whole packet, header and checksums included.
    pub max_length: u16,
    pub retx_timeout: Duration,
    pub cumack_timeout: Duration,
    pub max_retx: u8,
    /// Zero means no limit.
    pub max_cumack: u8,
}

impl Default for LinkParams {
    fn default() -> Self {
        LinkParams::from(&SynPayload::new())
    }
}

impl From<&SynPayload> for LinkParams {
    fn from(syn: &SynPayload) -> Self {
        // Zero timeouts busy-loop and a zero window deadlocks.
        let defaults = SynPayload::new();
        let ms = |v: u16, fallback: u16| {
            Duration::from_millis(u64::from(if v == 0 { fallback } else { v }))
        };
        LinkParams {
            version: syn.version,
            max_outstanding: syn.max_outstanding.max(1),
            max_length: if syn.max_length < MIN_SANE_MAX_LENGTH {
                defaults.max_length
            } else {
                syn.max_length
            },
            retx_timeout: ms(syn.retx_timeout, defaults.retx_timeout),
            cumack_timeout: ms(syn.cumack_timeout, defaults.cumack_timeout),
            max_retx: syn.max_retx.max(1),
            max_cumack: syn.max_cumack,
        }
    }
}

/// Too small for any control message; treated as a bad SYN.
const MIN_SANE_MAX_LENGTH: u16 = 64;

impl LinkParams {
    /// Received packets that force an ack; unlimited leaves room for replies to piggyback.
    pub fn cumack_threshold(&self) -> u32 {
        if self.max_cumack == 0 {
            u32::MAX
        } else {
            u32::from(self.max_cumack)
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct Unacked {
    pub seq: u8,
    pub control: ControlByte,
    pub session_id: u8,
    pub payload: Vec<u8>,
    pub sent_at: Instant,
    pub retx: u8,
}

#[derive(Debug, Clone, PartialEq)]
pub enum LinkAction {
    Idle(Instant),
    /// Already counted against `max_retx`.
    Retransmit(Box<Unacked>),
    /// Cumack timer or keepalive.
    SendAck,
    Dead {
        seq: u8,
        retx: u8,
    },
}

#[derive(Debug)]
pub struct LinkState {
    pub params: LinkParams,
    /// Oldest first.
    unacked: VecDeque<Unacked>,
    /// What our `ack` field carries.
    last_rx_seq: Option<u8>,
    pending_acks: u32,
    first_pending_at: Option<Instant>,
    last_tx: Instant,
    /// Off during identification and auth, which keepalives confuse on some accessories.
    pub keepalive_enabled: bool,
}

impl LinkState {
    pub fn new() -> Self {
        LinkState {
            params: LinkParams::default(),
            unacked: VecDeque::new(),
            last_rx_seq: None,
            pending_acks: 0,
            first_pending_at: None,
            last_tx: Instant::now(),
            keepalive_enabled: false,
        }
    }

    /// Keeps the parameters; for retrying the SYN.
    pub fn reset(&mut self) {
        self.unacked.clear();
        self.last_rx_seq = None;
        self.pending_acks = 0;
        self.first_pending_at = None;
        self.last_tx = Instant::now();
    }

    pub fn ack_field(&self) -> u8 {
        self.last_rx_seq.unwrap_or(0)
    }

    pub fn in_flight(&self) -> usize {
        self.unacked.len()
    }

    pub fn window_is_full(&self) -> bool {
        self.unacked.len() >= usize::from(self.params.max_outstanding)
    }

    pub fn record_sent(&mut self, packet: &Packet, payload: Vec<u8>) {
        self.last_tx = Instant::now();
        if payload.is_empty() {
            self.pending_acks = 0;
            self.first_pending_at = None;
            return;
        }
        self.unacked.push_back(Unacked {
            seq: packet.header.seq,
            control: packet.header.control,
            session_id: packet.header.session_id,
            payload,
            sent_at: Instant::now(),
            retx: 0,
        });
        // The ack rides along.
        self.pending_acks = 0;
        self.first_pending_at = None;
    }

    /// Our SYN+ACK, while the handshake awaits its ACK.
    pub fn syn_ack(&self) -> Option<Unacked> {
        self.unacked.iter().find(|u| u.control.syn && u.control.ack).cloned()
    }

    pub fn record_retransmit(&mut self, seq: u8) {
        self.last_tx = Instant::now();
        if let Some(entry) = self.unacked.iter_mut().find(|u| u.seq == seq) {
            entry.sent_at = Instant::now();
        }
        self.pending_acks = 0;
        self.first_pending_at = None;
    }

    /// Searches what's in flight: a wrapping comparison reads an initial `ack = 0` as covering
    /// `0x9D`.
    pub fn retire_acked(&mut self, ack: u8) -> usize {
        let mut retired = 0;
        while let Some(front) = self.unacked.front() {
            let distance = usize::from(ack.wrapping_sub(front.seq));
            if distance >= self.unacked.len() {
                break;
            }
            self.unacked.pop_front();
            retired += 1;
        }
        retired
    }

    pub fn retire_eak(&mut self, seqs: &[u8]) -> usize {
        let before = self.unacked.len();
        self.unacked.retain(|u| !seqs.contains(&u.seq));
        before - self.unacked.len()
    }

    /// `false` for a retransmission, which is re-acked but not dispatched.
    pub fn accept_rx(&mut self, seq: u8) -> bool {
        if self.last_rx_seq == Some(seq) {
            return false;
        }
        self.last_rx_seq = Some(seq);
        self.pending_acks += 1;
        self.first_pending_at.get_or_insert_with(Instant::now);
        true
    }

    pub fn must_ack_now(&self) -> bool {
        self.pending_acks >= self.params.cumack_threshold()
    }

    /// Side-effect free, unlike `next_action`.
    pub fn next_deadline(&self) -> Instant {
        let now = Instant::now();

        let retx_due = self
            .unacked
            .front()
            .map(|u| u.sent_at + self.params.retx_timeout);
        let ack_due = self
            .first_pending_at
            .map(|at| at + self.params.cumack_timeout);
        let keepalive_due = self
            .keepalive_enabled
            .then(|| self.last_tx + KEEPALIVE_INTERVAL);

        if self.must_ack_now() {
            return now;
        }
        [retx_due, ack_due, keepalive_due]
            .into_iter()
            .flatten()
            .min()
            .unwrap_or(now + self.params.cumack_timeout)
    }

    pub fn next_action(&mut self) -> LinkAction {
        let now = Instant::now();

        if let Some(front) = self.unacked.front_mut()
            && now.duration_since(front.sent_at) >= self.params.retx_timeout
        {
            if front.retx >= self.params.max_retx {
                return LinkAction::Dead {
                    seq: front.seq,
                    retx: front.retx,
                };
            }
            front.retx += 1;
            return LinkAction::Retransmit(Box::new(front.clone()));
        }

        let ack_due = self
            .first_pending_at
            .map(|at| at + self.params.cumack_timeout);
        if ack_due.is_some_and(|due| now >= due) || self.must_ack_now() {
            return LinkAction::SendAck;
        }

        let keepalive_due = self
            .keepalive_enabled
            .then(|| self.last_tx + KEEPALIVE_INTERVAL);
        if keepalive_due.is_some_and(|due| now >= due) {
            return LinkAction::SendAck;
        }

        let retx_due = self
            .unacked
            .front()
            .map(|u| u.sent_at + self.params.retx_timeout);
        let deadline = [retx_due, ack_due, keepalive_due]
            .into_iter()
            .flatten()
            .min()
            .unwrap_or(now + self.params.cumack_timeout);
        LinkAction::Idle(deadline)
    }
}

impl Default for LinkState {
    fn default() -> Self {
        LinkState::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn params(max_outstanding: u8) -> LinkParams {
        LinkParams {
            max_outstanding,
            ..LinkParams::default()
        }
    }

    fn sent(state: &mut LinkState, seq: u8) {
        let packet = Packet::new(ControlByte::with_ack(), seq, 0, 2, vec![1, 2, 3]);
        state.record_sent(&packet, vec![1, 2, 3]);
    }

    #[test]
    fn syn_parameters_are_carried_through() {
        let syn = SynPayload::from_bytes(&[
            0x01, 0x01, 0x10, 0x00, 0x03, 0xe8, 0x01, 0xf4, 0x0f, 0x00, 0x02, 0x00, 0x02,
        ])
        .unwrap();
        let params = LinkParams::from(&syn);
        assert_eq!(params.max_outstanding, 1);
        assert_eq!(params.max_length, 4096);
        assert_eq!(params.retx_timeout, Duration::from_millis(1000));
        assert_eq!(params.cumack_timeout, Duration::from_millis(500));
        assert_eq!(params.max_retx, 15);
        assert_eq!(params.max_cumack, 0);
        assert_eq!(params.cumack_threshold(), u32::MAX);
    }

    #[test]
    fn an_unrelated_ack_retires_nothing() {
        let mut state = LinkState::new();
        state.params = params(4);
        sent(&mut state, 0x9d);
        assert_eq!(state.retire_acked(0x00), 0);
        assert_eq!(state.in_flight(), 1);
    }

    #[test]
    fn cumulative_ack_retires_a_prefix() {
        let mut state = LinkState::new();
        state.params = params(4);
        for seq in [0xa3, 0xa4, 0xa5] {
            sent(&mut state, seq);
        }
        assert_eq!(state.retire_acked(0xa4), 2);
        assert_eq!(state.in_flight(), 1);
        assert_eq!(state.retire_acked(0xa5), 1);
        assert_eq!(state.in_flight(), 0);
        assert_eq!(state.retire_acked(0xa5), 0);
    }

    #[test]
    fn cumulative_ack_wraps_past_255() {
        let mut state = LinkState::new();
        state.params = params(4);
        for seq in [0xfe, 0xff, 0x00, 0x01] {
            sent(&mut state, seq);
        }
        assert_eq!(state.retire_acked(0x00), 3);
        assert_eq!(state.in_flight(), 1);
    }

    #[test]
    fn the_window_fills_and_drains() {
        let mut state = LinkState::new();
        state.params = params(1);
        assert!(!state.window_is_full());
        sent(&mut state, 0xa3);
        assert!(state.window_is_full());
        state.retire_acked(0xa3);
        assert!(!state.window_is_full());
    }

    #[test]
    fn a_repeated_inbound_sequence_is_a_duplicate() {
        let mut state = LinkState::new();
        assert!(state.accept_rx(0x2f));
        assert!(!state.accept_rx(0x2f));
        assert!(state.accept_rx(0x30));
        assert_eq!(state.ack_field(), 0x30);
    }

    #[test]
    fn a_reply_piggybacks_the_pending_ack() {
        let mut state = LinkState::new();
        state.params = LinkParams {
            max_cumack: 0,
            ..params(4)
        };
        state.accept_rx(0x2f);
        assert!(!state.must_ack_now());
        assert!(matches!(state.next_action(), LinkAction::Idle(_)));

        sent(&mut state, 0xa3);
        assert!(!state.must_ack_now());
        assert!(matches!(state.next_action(), LinkAction::Idle(_)));
    }

    #[test]
    fn max_cumack_forces_an_immediate_ack() {
        let mut state = LinkState::new();
        state.params = LinkParams {
            max_cumack: 2,
            ..params(4)
        };
        state.accept_rx(0x2f);
        assert!(!state.must_ack_now());
        state.accept_rx(0x30);
        assert!(state.must_ack_now());
        assert_eq!(state.next_action(), LinkAction::SendAck);
    }

    #[test]
    fn extended_ack_retires_individual_packets() {
        let mut state = LinkState::new();
        state.params = params(4);
        for seq in [0xa3, 0xa4, 0xa5] {
            sent(&mut state, seq);
        }
        assert_eq!(state.retire_eak(&[0xa5]), 1);
        assert_eq!(state.in_flight(), 2);
    }

    #[tokio::test(start_paused = true)]
    async fn an_unacknowledged_packet_is_retransmitted() {
        let mut state = LinkState::new();
        state.params = LinkParams {
            retx_timeout: Duration::from_millis(1000),
            max_retx: 3,
            ..params(1)
        };
        sent(&mut state, 0xa3);
        assert!(matches!(state.next_action(), LinkAction::Idle(_)));

        tokio::time::advance(Duration::from_millis(1001)).await;
        let LinkAction::Retransmit(unacked) = state.next_action() else {
            panic!("expected a retransmit once the timer expired");
        };
        assert_eq!(unacked.seq, 0xa3);
        assert_eq!(unacked.retx, 1);

        state.record_retransmit(0xa3);
        assert!(matches!(state.next_action(), LinkAction::Idle(_)));
    }

    #[tokio::test(start_paused = true)]
    async fn retransmits_are_bounded_by_max_retx() {
        let mut state = LinkState::new();
        state.params = LinkParams {
            retx_timeout: Duration::from_millis(100),
            max_retx: 2,
            ..params(1)
        };
        sent(&mut state, 0xa3);

        for expected in 1..=2 {
            tokio::time::advance(Duration::from_millis(101)).await;
            let LinkAction::Retransmit(unacked) = state.next_action() else {
                panic!("expected retransmit {expected}");
            };
            assert_eq!(unacked.retx, expected);
            state.record_retransmit(0xa3);
        }

        tokio::time::advance(Duration::from_millis(101)).await;
        assert_eq!(state.next_action(), LinkAction::Dead { seq: 0xa3, retx: 2 });
    }

    #[tokio::test(start_paused = true)]
    async fn an_unanswered_packet_is_acknowledged_on_the_timer() {
        let mut state = LinkState::new();
        state.params = LinkParams {
            cumack_timeout: Duration::from_millis(500),
            max_cumack: 0,
            ..params(4)
        };
        state.accept_rx(0x2f);
        assert!(matches!(state.next_action(), LinkAction::Idle(_)));
        tokio::time::advance(Duration::from_millis(501)).await;
        assert_eq!(state.next_action(), LinkAction::SendAck);
    }

    #[tokio::test(start_paused = true)]
    async fn an_idle_link_emits_a_keepalive() {
        let mut state = LinkState::new();
        state.params = params(4);
        assert!(matches!(state.next_action(), LinkAction::Idle(_)));

        state.keepalive_enabled = true;
        tokio::time::advance(KEEPALIVE_INTERVAL + Duration::from_millis(1)).await;
        assert_eq!(state.next_action(), LinkAction::SendAck);
    }

    #[test]
    fn nonsense_syn_values_fall_back_to_defaults() {
        let mut syn = SynPayload::new();
        syn.max_outstanding = 0;
        syn.retx_timeout = 0;
        syn.cumack_timeout = 0;
        syn.max_retx = 0;
        syn.max_length = 1;
        let params = LinkParams::from(&syn);
        assert_eq!(params.max_outstanding, 1);
        assert_eq!(params.max_retx, 1);
        assert_eq!(params.max_length, SynPayload::new().max_length);
        assert!(params.retx_timeout > Duration::ZERO);
        assert!(params.cumack_timeout > Duration::ZERO);
    }
}

use std::{
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

use catplay_tokio::{UdpSession, UdpSocketPeer};
use catplay_util::{EventSleeper, EventToken};
use log::{info, warn};

use crate::{
    clock::{MediaClock, MediaClockProxy, NTP_UNIX_EPOCH_OFFSET_NS, NtpU64},
    rtsp_frame::RtspError,
};

const ANNOUNCE_INTERVAL: Duration = Duration::from_secs(1);
const POLL_INTERVAL: Duration = Duration::from_millis(100);

/// Where an outgoing audio stream stands, shared by its RTP sender and its control socket.
#[derive(Default)]
pub struct AudioTimeline {
    state: Mutex<TimelineState>,
}

#[derive(Default)]
struct TimelineState {
    clock: Option<MediaClockProxy>,
    sample_rate: u32,
    /// Declared audio latency; the announce asks for playback this far behind the next packet.
    latency_ms: u32,
    /// RTP timestamp of the next packet; `None` until something was sent after arming.
    next_ts: Option<u32>,
    /// Set after RECORD. Before that, captured audio is discarded and nothing is announced.
    armed: bool,
}

impl AudioTimeline {
    pub fn set_clock(&self, clock: MediaClockProxy) {
        self.state.lock().unwrap().clock = Some(clock);
    }

    pub fn set_sample_rate(&self, sample_rate: u32) {
        self.state.lock().unwrap().sample_rate = sample_rate;
    }

    pub fn set_latency_ms(&self, latency_ms: u32) {
        self.state.lock().unwrap().latency_ms = latency_ms;
    }

    pub fn arm(&self) {
        self.state.lock().unwrap().armed = true;
    }

    pub fn is_armed(&self) -> bool {
        self.state.lock().unwrap().armed
    }

    pub fn advance(&self, next_ts: u32) {
        self.state.lock().unwrap().next_ts = Some(next_ts);
    }

    /// AirPlay time announce: "RTP timestamp A plays at time T; the next packet is B".
    fn announce(&self, first: bool) -> Option<[u8; 20]> {
        let state = self.state.lock().unwrap();
        if !state.armed {
            return None;
        }
        let next_ts = state.next_ts?;
        let clock = state.clock.as_ref()?;
        // The domain the receiver synchronizes to through the timing port.
        let local = clock.encode_local(Instant::now()).as_nanos();
        let now = NtpU64::from_monotonic_nanos(local + NTP_UNIX_EPOCH_OFFSET_NS);
        let playing = playing_point(next_ts, state.sample_rate, state.latency_ms);
        Some(time_announce(first, playing, now.0, next_ts))
    }
}

/// The RTP timestamp to play now: one declared latency behind the next packet.
fn playing_point(next_ts: u32, sample_rate: u32, latency_ms: u32) -> u32 {
    let behind = (u64::from(sample_rate) * u64::from(latency_ms) / 1000) as u32;
    next_ts.wrapping_sub(behind)
}

fn time_announce(first: bool, playing: u32, ntp: u64, next_ts: u32) -> [u8; 20] {
    let mut packet = [0u8; 20];
    packet[..4].copy_from_slice(&[if first { 0x90 } else { 0x80 }, 0xD4, 0x00, 0x04]);
    packet[4..8].copy_from_slice(&playing.to_be_bytes());
    packet[8..16].copy_from_slice(&ntp.to_be_bytes());
    packet[16..].copy_from_slice(&next_ts.to_be_bytes());
    packet
}

#[derive(Default)]
pub struct RtcpSession {
    timeline: Arc<AudioTimeline>,
    last_announce: Option<Instant>,
    wake: Option<Instant>,
    announced: u64,
    received: u64,
}

impl RtcpSession {
    pub fn new(timeline: Arc<AudioTimeline>) -> Self {
        Self {
            timeline,
            ..Self::default()
        }
    }
}

impl UdpSession for RtcpSession {
    type Error = RtspError;

    fn on_datagram(&mut self, data: &mut [u8], _peer: std::net::SocketAddr, _sink: &dyn UdpSocketPeer<Self>) -> Result<(), Self::Error> {
        self.received += 1;
        if self.received <= 5 || self.received % 100 == 0 {
            let head = &data[..data.len().min(20)];
            info!("Audio control datagram #{} ({} bytes): {head:02x?}", self.received, data.len());
        }
        Ok(())
    }

    fn reconcile(&mut self, peer: Option<&dyn UdpSocketPeer<Self>>) -> Result<(), Self::Error> {
        let Some(peer) = peer else { return Ok(()) };
        if self.last_announce.is_some_and(|at| at.elapsed() < ANNOUNCE_INTERVAL) {
            return Ok(());
        }
        let Some(packet) = self.timeline.announce(self.announced == 0) else {
            return Ok(());
        };
        match peer.send(&packet) {
            Ok(()) => {
                self.announced += 1;
                if self.announced == 1 || self.announced % 10 == 0 {
                    info!("Audio time announce #{}: {packet:02x?}", self.announced);
                }
            }
            Err(err) => warn!("Couldn't send an audio time announce: {err}"),
        }
        self.last_announce = Some(Instant::now());
        Ok(())
    }
}

impl EventSleeper for RtcpSession {
    async fn sleep(&mut self) -> Option<EventToken> {
        let wake = *self.wake.get_or_insert_with(|| Instant::now() + POLL_INTERVAL);
        tokio::time::sleep_until(wake.into()).await;
        self.wake = None;
        Some(EventToken(1))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn time_announce_layout() {
        let packet = time_announce(true, 1, 0x0203_0405_0607_0809, 0x0a0b_0c0d);
        assert_eq!(packet, [0x90, 0xd4, 0, 4, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13]);
    }

    #[test]
    fn playing_point_is_one_latency_behind() {
        // 35 ms at 44.1 kHz is 1543 samples.
        assert_eq!(playing_point(10_000, 44_100, 35), 10_000 - 1543);
        assert_eq!(playing_point(100, 44_100, 35), 100u32.wrapping_sub(1543));
    }
}

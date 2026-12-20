use std::time::Duration;

use backon::{ConstantBuilder, Retryable};

use crate::{
    error::Iap2Error,
    iap2::{Iap2, LINK_SESSION_ID, Stream},
    link::LinkParams,
    packet::{ControlByte, Packet},
    stream::{SessionTable, SessionType, SynPayload},
};
use tap::prelude::*;

/// Answers to one SYN before the handshake gives up.
const MAX_SYN_ANSWERS: u32 = 4;

pub struct Syn<'a, S>(pub &'a Iap2<S>);

impl<S: Stream> Syn<'_, S> {
    pub async fn perform(&self) -> Result<SessionTable, Iap2Error> {
        (|| async {
            self.perform_inner()
                .await
                .tap_err(|e| tracing::warn!(?e, "Error performing syn"))
        })
        .retry(
            ConstantBuilder::new()
                .with_delay(Duration::from_secs(1))
                .with_max_times(5),
        )
        // A silent or closed transport never will; retrying it holds up the next RFCOMM channel.
        .when(|e| self.0.heard_from_peer() && !matches!(e, Iap2Error::NoPacket))
        .await
    }

    async fn perform_inner(&self) -> Result<SessionTable, Iap2Error> {
        // A previous attempt can leave the window occupied.
        self.0.link.lock().await.reset();

        tracing::debug!("Waiting for SYN from accessory");

        // `receive_packet` would swallow the bare ack that completes the handshake.
        let (packet, _) = tokio::time::timeout(Duration::from_secs(5), self.0.receive_raw())
            .await
            .map_err(|_| Iap2Error::Timeout(String::from("Timeout waiting for SYN")))??;
        self.handshake(packet).await
    }

    /// Completes the handshake for a SYN already taken off the link.
    pub async fn answer(&self, packet: Packet) -> Result<SessionTable, Iap2Error> {
        let mut link = self.0.link.lock().await;
        link.reset();
        link.accept_rx(packet.header.seq);
        drop(link);
        self.handshake(packet).await
    }

    async fn handshake(&self, packet: Packet) -> Result<SessionTable, Iap2Error> {
        if !packet.header.control.syn || packet.header.control.ack {
            return Err(Iap2Error::UnexpectedPacket(
                String::from("Expected SYN (not SYN+ACK)"),
                packet,
            ));
        }

        let accessory_sessions = SynPayload::from_bytes(&packet.payload)
            .map_err(|_| Iap2Error::Other(String::from("Bad SYN payload")))?;
        tracing::debug!(?accessory_sessions, "Received SYN from accessory");

        // Echoing the proposal accepts it, so the link must honour it.
        let params = LinkParams::from(&accessory_sessions);
        tracing::debug!(?params, "Negotiated link parameters");
        self.0.link.lock().await.params = params;

        let our_syn = accessory_sessions.clone();

        let control = ControlByte {
            syn: true,
            ack: true,
            ..Default::default()
        };
        self.0
            .send_packet(control, LINK_SESSION_ID, our_syn.to_bytes())
            .await?;
        tracing::debug!("Sent SYN+ACK, waiting for ACK");

        // Retransmit on the negotiated timeout, or at once if the accessory repeats its SYN.
        let retx_timeout = params.retx_timeout;
        let mut answers = 1;
        let ack_packet = loop {
            let next = tokio::time::timeout(retx_timeout, self.0.receive_raw()).await;
            let repeated = matches!(&next, Ok(Ok((p, _))) if p.header.control.syn
                && !p.header.control.ack
                && p.header.seq == packet.header.seq);
            if next.is_err() || repeated {
                if answers >= MAX_SYN_ANSWERS {
                    return Err(Iap2Error::Timeout(String::from("No ACK after SYN+ACK")));
                }
                answers += 1;
                tracing::warn!(answers, repeated, "Resending SYN+ACK");
                self.0.resend_syn_ack().await?;
                continue;
            }
            break next.unwrap()?.0;
        };

        if ack_packet.header.control.syn || !ack_packet.header.control.ack {
            return Err(Iap2Error::UnexpectedPacket(
                String::from("Expected ACK after SYN+ACK"),
                ack_packet,
            ));
        }
        tracing::debug!("Received ACK, handshake complete");

        // Only the accessory's sessions: `add` replaces by id, so our own entries would clobber
        // its numbering.
        let mut table = SessionTable::new();
        for s in accessory_sessions.sessions {
            table.add(s);
        }
        if table.find_type(SessionType::Control).is_none() {
            return Err(Iap2Error::ControlSessionError(
                "Accessory SYN declared no control session",
            ));
        }
        tracing::debug!(?table, "SYN exchange complete");
        Ok(table)
    }
}

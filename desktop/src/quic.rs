//! Protocol v3 QUIC transport endpoint for Desktop, backed by `pairup-core`.
//! Runs alongside the v2 UDP/TCP listener on `PORT + 1` (47801 -> or same port) for v2.0.0 phones.

use pairup_core::identity::NodeIdentity;
use pairup_core::media::{fragment_video_frame, OpusAudioDecoder, OpusAudioEncoder, VideoReassembler};
use pairup_core::proto::{DG_AUDIO_MIC, DG_AUDIO_SPEAKER, DG_INPUT, DG_INPUT_ACK, DG_PING, DG_PONG, DG_VIDEO_FRAG, DG_VIDEO_PLI};
use pairup_core::transport::QuicNode;
use std::collections::HashSet;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};

pub struct QuicBridge {
    pub identity: NodeIdentity,
    pub allowed: Arc<Mutex<HashSet<[u8; 32]>>>,
}

impl QuicBridge {
    pub fn new(identity: NodeIdentity) -> Self {
        Self {
            identity,
            allowed: Arc::new(Mutex::new(HashSet::new())),
        }
    }

    pub fn trust_device(&self, pubkey: [u8; 32]) {
        self.allowed.lock().unwrap().insert(pubkey);
    }

    pub async fn bind(&self, addr: SocketAddr) -> Result<QuicNode, String> {
        QuicNode::bind_server(addr, &self.identity, self.allowed.clone(), false).await
    }
}

pub fn encode_opus_speaker_20ms(enc: &mut OpusAudioEncoder, pcm: &[i16]) -> Result<Vec<u8>, String> {
    let payload = enc.encode_20ms(pcm)?;
    let mut out = Vec::with_capacity(1 + payload.len());
    out.push(DG_AUDIO_SPEAKER);
    out.extend_from_slice(&payload);
    Ok(out)
}

pub fn decode_opus_mic_20ms(dec: &mut OpusAudioDecoder, datagram: Option<&[u8]>) -> Result<Vec<i16>, String> {
    let opus_payload = datagram.and_then(|d| d.strip_prefix(&[DG_AUDIO_MIC]));
    dec.decode_20ms(opus_payload, false)
}

pub fn build_video_datagrams(frame_id: u32, keyframe: bool, annex_b: &[u8]) -> Vec<Vec<u8>> {
    fragment_video_frame(frame_id, keyframe, annex_b)
        .into_iter()
        .map(|frag| {
            let mut dg = Vec::with_capacity(1 + frag.len());
            dg.push(DG_VIDEO_FRAG);
            dg.extend_from_slice(&frag);
            dg
        })
        .collect()
}

pub fn build_pli_datagram(lost_frame_id: u32) -> Vec<u8> {
    let mut dg = Vec::with_capacity(5);
    dg.push(DG_VIDEO_PLI);
    dg.extend_from_slice(&lost_frame_id.to_le_bytes());
    dg
}

#[allow(dead_code)]
fn _proto_refs() -> &'static [u8] {
    &[DG_PING, DG_PONG, DG_INPUT, DG_INPUT_ACK]
}

#[allow(dead_code)]
fn _reassembler_ref() -> VideoReassembler {
    VideoReassembler::default()
}

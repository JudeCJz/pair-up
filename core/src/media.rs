//! Phase 3 Media Pipelines:
//! - Opus Audio (20 ms frames, 64-96 kbps stereo speaker, 24-32 kbps mono mic/voice, FEC + PLC)
//! - H.264 Annex-B Datagram Video + PLI/NACK dynamic keyframe recovery

use audiopus::coder::{Decoder as OpusDec, Encoder as OpusEnc};
use audiopus::{Application, Channels, SampleRate};
use std::collections::{BTreeMap, HashMap};

pub const OPUS_FRAME_MS: usize = 20;
pub const VIDEO_FRAG_MTU: usize = 1150;
pub const VIDEO_HDR_LEN: usize = 7; // [frame_id(4B LE) | frag_idx(1B) | frag_count(1B) | flags(1B)]

pub struct OpusAudioEncoder {
    enc: OpusEnc,
    channels: usize,
    frame_samples: usize,
}

impl OpusAudioEncoder {
    pub fn new(sample_rate_hz: u32, stereo: bool, bitrate_bps: i32) -> Result<Self, String> {
        let sr = match sample_rate_hz {
            48000 => SampleRate::Hz48000,
            16000 => SampleRate::Hz16000,
            _ => return Err("unsupported Opus sample rate (use 48000 or 16000)".into()),
        };
        let ch = if stereo { Channels::Stereo } else { Channels::Mono };
        let app = if stereo { Application::Audio } else { Application::Voip };
        let mut enc = OpusEnc::new(sr, ch, app).map_err(|e| format!("{e:?}"))?;
        let _ = enc.set_bitrate(audiopus::Bitrate::BitsPerSecond(bitrate_bps));
        let _ = enc.set_inband_fec(true);
        let _ = enc.set_packet_loss_perc(10);
        let frame_samples = (sample_rate_hz as usize * OPUS_FRAME_MS) / 1000;
        Ok(Self {
            enc,
            channels: if stereo { 2 } else { 1 },
            frame_samples,
        })
    }

    pub fn encode_20ms(&mut self, pcm_i16: &[i16]) -> Result<Vec<u8>, String> {
        let expected = self.frame_samples * self.channels;
        if pcm_i16.len() != expected {
            return Err(format!("expected {expected} samples, got {}", pcm_i16.len()));
        }
        let mut out = vec![0u8; 4000];
        let n = self.enc.encode(pcm_i16, &mut out).map_err(|e| format!("{e:?}"))?;
        out.truncate(n);
        Ok(out)
    }
}

pub struct OpusAudioDecoder {
    dec: OpusDec,
    channels: usize,
    frame_samples: usize,
}

impl OpusAudioDecoder {
    pub fn new(sample_rate_hz: u32, stereo: bool) -> Result<Self, String> {
        let sr = match sample_rate_hz {
            48000 => SampleRate::Hz48000,
            16000 => SampleRate::Hz16000,
            _ => return Err("unsupported Opus sample rate".into()),
        };
        let ch = if stereo { Channels::Stereo } else { Channels::Mono };
        let dec = OpusDec::new(sr, ch).map_err(|e| format!("{e:?}"))?;
        let frame_samples = (sample_rate_hz as usize * OPUS_FRAME_MS) / 1000;
        Ok(Self {
            dec,
            channels: if stereo { 2 } else { 1 },
            frame_samples,
        })
    }

    /// Decodes an Opus packet, or performs Packet Loss Concealment (PLC) when `packet` is None.
    pub fn decode_20ms(&mut self, packet: Option<&[u8]>, fec: bool) -> Result<Vec<i16>, String> {
        let mut pcm = vec![0i16; self.frame_samples * self.channels];
        let decoded = match packet {
            Some(p) => {
                let pkt = audiopus::packet::Packet::try_from(p).map_err(|e| format!("{e:?}"))?;
                let out = audiopus::MutSignals::try_from(pcm.as_mut_slice()).map_err(|e| format!("{e:?}"))?;
                self.dec.decode(Some(pkt), out, fec).map_err(|e| format!("{e:?}"))?
            }
            None => {
                let out = audiopus::MutSignals::try_from(pcm.as_mut_slice()).map_err(|e| format!("{e:?}"))?;
                self.dec.decode(None, out, false).map_err(|e| format!("{e:?}"))?
            }
        };
        pcm.truncate(decoded * self.channels);
        Ok(pcm)
    }
}

/// Fragments an H.264 Annex-B access unit into MTU-safe QUIC datagrams.
pub fn fragment_video_frame(frame_id: u32, keyframe: bool, annex_b: &[u8]) -> Vec<Vec<u8>> {
    let payload_max = VIDEO_FRAG_MTU - VIDEO_HDR_LEN;
    let chunks: Vec<&[u8]> = if annex_b.is_empty() {
        vec![&[]]
    } else {
        annex_b.chunks(payload_max).collect()
    };
    let total = chunks.len().min(255) as u8;
    let flags = if keyframe { 1u8 } else { 0u8 };
    chunks
        .into_iter()
        .take(total as usize)
        .enumerate()
        .map(|(i, c)| {
            let mut pkt = Vec::with_capacity(VIDEO_HDR_LEN + c.len());
            pkt.extend_from_slice(&frame_id.to_le_bytes());
            pkt.push(i as u8);
            pkt.push(total);
            pkt.push(flags);
            pkt.extend_from_slice(c);
            pkt
        })
        .collect()
}

struct PendingFrame {
    total: u8,
    keyframe: bool,
    parts: BTreeMap<u8, Vec<u8>>,
}

/// Reassembles H.264 Annex-B frames from QUIC datagrams and signals PLI on packet loss.
#[derive(Default)]
pub struct VideoReassembler {
    frames: HashMap<u32, PendingFrame>,
    last_completed: Option<u32>,
    awaiting_idr: bool,
}

impl VideoReassembler {
    /// Returns `(Some(complete_frame), needs_pli)`.
    pub fn push(&mut self, datagram: &[u8]) -> (Option<(u32, bool, Vec<u8>)>, bool) {
        if datagram.len() < VIDEO_HDR_LEN {
            return (None, false);
        }
        let frame_id = u32::from_le_bytes(datagram[0..4].try_into().unwrap());
        let idx = datagram[4];
        let total = datagram[5];
        let keyframe = datagram[6] & 1 != 0;
        if total == 0 || idx >= total {
            return (None, false);
        }
        if let Some(last) = self.last_completed {
            if frame_id <= last {
                return (None, false);
            }
            if frame_id > last + 1 && !keyframe && !self.awaiting_idr {
                self.awaiting_idr = true;
                return (None, true); // frame gap detected -> request PLI IDR
            }
        }
        if self.awaiting_idr && !keyframe {
            return (None, false);
        }

        let entry = self.frames.entry(frame_id).or_insert_with(|| PendingFrame {
            total,
            keyframe,
            parts: BTreeMap::new(),
        });
        entry.parts.insert(idx, datagram[VIDEO_HDR_LEN..].to_vec());

        if entry.parts.len() == entry.total as usize {
            let done = self.frames.remove(&frame_id).unwrap();
            self.frames.retain(|&id, _| id > frame_id);
            self.last_completed = Some(frame_id);
            if done.keyframe {
                self.awaiting_idr = false;
            }
            let mut out = Vec::new();
            for (_, part) in done.parts {
                out.extend_from_slice(&part);
            }
            return (Some((frame_id, done.keyframe, out)), false);
        }
        (None, false)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opus_encode_decode_and_plc_roundtrip() {
        let mut enc = OpusAudioEncoder::new(48000, true, 64000).expect("opus enc");
        let mut dec = OpusAudioDecoder::new(48000, true).expect("opus dec");
        let pcm: Vec<i16> = (0..960 * 2).map(|i| ((i * 37) % 1000) as i16).collect();
        let pkt = enc.encode_20ms(&pcm).expect("encode");
        assert!(!pkt.is_empty());
        let out = dec.decode_20ms(Some(&pkt), false).expect("decode");
        assert_eq!(out.len(), 960 * 2);
        let plc = dec.decode_20ms(None, false).expect("plc");
        assert_eq!(plc.len(), 960 * 2);
    }

    #[test]
    fn video_fragmentation_and_pli_on_loss() {
        let frame1 = vec![0xABu8; 3000];
        let frags1 = fragment_video_frame(1, true, &frame1);
        assert_eq!(frags1.len(), 3);

        let mut rx = VideoReassembler::default();
        for f in frags1 {
            if let (Some((id, kf, data)), pli) = rx.push(&f) {
                assert_eq!(id, 1);
                assert!(kf);
                assert_eq!(data, frame1);
                assert!(!pli);
            }
        }

        // Frame 2 lost, frame 3 (non-keyframe) arrives -> triggers PLI!
        let frags3 = fragment_video_frame(3, false, &[1, 2, 3, 4]);
        let (out, pli) = rx.push(&frags3[0]);
        assert!(out.is_none());
        assert!(pli);
    }
}

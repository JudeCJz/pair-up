//! Protocol v3 constants and binary reader/writer helpers.

pub const PROTOCOL_VERSION: u8 = 3;
pub const ALPN_V3: &[u8] = b"pairup-v3";

// QUIC Unreliable Datagram tags (first byte of every datagram).
pub const DG_PING: u8 = 0x01;
pub const DG_PONG: u8 = 0x02;
pub const DG_AUDIO_SPEAKER: u8 = 0x0A;
pub const DG_AUDIO_MIC: u8 = 0x0B;
pub const DG_VIDEO_FRAG: u8 = 0x0C;
pub const DG_VIDEO_PLI: u8 = 0x0D;
pub const DG_INPUT: u8 = 0x16;
pub const DG_INPUT_ACK: u8 = 0x17;
pub const DG_GAMEPAD: u8 = 0x30;
pub const DG_GAMEPAD_OFF: u8 = 0x31;
pub const DG_RUMBLE: u8 = 0x32;
pub const DG_SYSTEM: u8 = 0x40;
pub const DG_UNLOCK: u8 = 0x41;
pub const DG_UNLOCK_REPLY: u8 = 0x42;

// QUIC Stream kinds (first byte of a newly opened stream).
pub const STREAM_SCREEN_CTRL: u8 = 1;
pub const STREAM_AUDIO_CTRL: u8 = 2;
pub const STREAM_UPLOAD: u8 = 3;
pub const STREAM_DOWNLOAD: u8 = 4;
pub const STREAM_CLIP_GET: u8 = 5;
pub const STREAM_CLIP_SET: u8 = 6;
pub const STREAM_LIST: u8 = 7;
pub const STREAM_GET: u8 = 8;
pub const STREAM_SCREENSHOT: u8 = 9;
pub const STREAM_PHOTO: u8 = 10;
pub const STREAM_TASKS: u8 = 11;
pub const STREAM_PROJECT: u8 = 12;
pub const STREAM_DRAW: u8 = 13;
pub const STREAM_READ: u8 = 14;
pub const STREAM_THUMB: u8 = 15;
pub const STREAM_EXPLORER: u8 = 16;
pub const STREAM_LAUNCH: u8 = 17;
pub const STREAM_WINDOWS: u8 = 27;
pub const STREAM_MIXER: u8 = 28;
pub const STREAM_TERM: u8 = 29;
pub const STREAM_APPS: u8 = 30;
pub const STREAM_PREVIEW: u8 = 31;
pub const STREAM_GET_FROM: u8 = 32;
pub const STREAM_PUT: u8 = 33;
pub const STREAM_OUTBOX: u8 = 34;
pub const STREAM_MIC_CTRL: u8 = 35;
pub const STREAM_SPEAK_CTRL: u8 = 36;
pub const STREAM_FIND: u8 = 37;
pub const STREAM_CHAT: u8 = 38;
pub const STREAM_CHAT_MEDIA: u8 = 39;

// Pairing rate limit invariants.
pub const MAX_PAIR_ATTEMPTS: u32 = 5;
pub const PAIR_LOCKOUT_SECS: u64 = 60;

pub struct Reader<'a> {
    b: &'a [u8],
    i: usize,
}

impl<'a> Reader<'a> {
    pub fn new(b: &'a [u8]) -> Self {
        Self { b, i: 0 }
    }

    pub fn u8(&mut self) -> Option<u8> {
        let v = *self.b.get(self.i)?;
        self.i += 1;
        Some(v)
    }

    pub fn u16(&mut self) -> Option<u16> {
        let s = self.b.get(self.i..self.i + 2)?;
        self.i += 2;
        Some(u16::from_le_bytes(s.try_into().ok()?))
    }

    pub fn i16(&mut self) -> Option<i16> {
        self.u16().map(|v| v as i16)
    }

    pub fn u32(&mut self) -> Option<u32> {
        let s = self.b.get(self.i..self.i + 4)?;
        self.i += 4;
        Some(u32::from_le_bytes(s.try_into().ok()?))
    }

    pub fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        let s = self.b.get(self.i..self.i + n)?;
        self.i += n;
        Some(s)
    }

    pub fn rest(&self) -> &'a [u8] {
        &self.b[self.i..]
    }
}

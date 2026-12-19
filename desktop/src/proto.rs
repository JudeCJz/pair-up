//! Wire format shared with the Android app. See PROTOCOL.md.

pub const PORT: u16 = 47800;
pub const MAGIC: &[u8; 2] = b"PR";
pub const VERSION: u8 = 1;
pub const AUTH_HEADER: usize = 16;

pub const DISCOVER: u8 = 0x01;
pub const DISCOVER_REPLY: u8 = 0x02;
pub const PAIR: u8 = 0x03;
pub const PAIR_REPLY: u8 = 0x04;
pub const PING: u8 = 0x05;
pub const PONG: u8 = 0x06;
pub const ACK: u8 = 0x07;
pub const UNAUTHORIZED: u8 = 0x08;
pub const BYE: u8 = 0x09;
pub const MOVE: u8 = 0x10;
pub const BUTTON: u8 = 0x11;
pub const SCROLL: u8 = 0x12;
pub const KEY: u8 = 0x20;
pub const TEXT: u8 = 0x21;
pub const COMBO: u8 = 0x22;
pub const GAMEPAD: u8 = 0x30;
pub const GAMEPAD_OFF: u8 = 0x31;
pub const SYSTEM: u8 = 0x40;
/// Absolute pointer position over the streamed screen: x u16, y u16 (0..65535).
pub const ABS_MOVE: u8 = 0x13;
/// Fingers down on the streamed screen: n u8, n × (id u8, x u16, y u16). n = 0 lifts all.
pub const TOUCH: u8 = 0x14;
/// Phone asks for what's playing + volume; PC answers MEDIA_INFO_REPLY.
pub const MEDIA_INFO: u8 = 0x50;
pub const MEDIA_INFO_REPLY: u8 = 0x51;
/// volume u8 0..100 (latest wins).
pub const SET_VOLUME: u8 = 0x52;

pub const CAP_FILES_WAITING: u8 = 4;

// TCP streams (same port). Hello: "PR", version, kind, token u64.
pub const STREAM_SCREEN: u8 = 1;
pub const STREAM_AUDIO: u8 = 2;
pub const STREAM_UPLOAD: u8 = 3;
pub const STREAM_DOWNLOAD: u8 = 4;
pub const STREAM_CLIP_GET: u8 = 5;
pub const STREAM_CLIP_SET: u8 = 6;

pub const PAIR_OK: u8 = 0;
pub const PAIR_WRONG_PIN: u8 = 1;
pub const PAIR_LOCKED: u8 = 2;

pub const CAP_GAMEPAD: u8 = 1;
pub const CAP_POWER: u8 = 2;

/// Types the phone resends until ACKed (a lost "key up" would leave a key stuck).
pub fn is_reliable(ty: u8) -> bool {
    // TOUCH is resent only when it lifts all fingers; the PC applies it in seq order anyway.
    matches!(ty, BYE | BUTTON | KEY | TEXT | COMBO | GAMEPAD_OFF | SYSTEM)
}

pub fn open_header(ty: u8) -> Vec<u8> {
    vec![MAGIC[0], MAGIC[1], VERSION, ty]
}

pub fn auth_header(ty: u8, token: u64, seq: u32) -> Vec<u8> {
    let mut v = open_header(ty);
    v.extend_from_slice(&token.to_le_bytes());
    v.extend_from_slice(&seq.to_le_bytes());
    v
}

/// Bounds-checked little-endian reader; every getter returns None past the end.
pub struct Reader<'a> {
    b: &'a [u8],
    p: usize,
}

impl<'a> Reader<'a> {
    pub fn new(b: &'a [u8]) -> Self {
        Reader { b, p: 0 }
    }
    fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        let s = self.b.get(self.p..self.p + n)?;
        self.p += n;
        Some(s)
    }
    pub fn u8(&mut self) -> Option<u8> {
        self.take(1).map(|s| s[0])
    }
    pub fn u16(&mut self) -> Option<u16> {
        self.take(2).map(|s| u16::from_le_bytes([s[0], s[1]]))
    }
    pub fn i16(&mut self) -> Option<i16> {
        self.u16().map(|v| v as i16)
    }
    pub fn u32(&mut self) -> Option<u32> {
        self.take(4).map(|s| u32::from_le_bytes(s.try_into().unwrap()))
    }
    pub fn u64(&mut self) -> Option<u64> {
        self.take(8).map(|s| u64::from_le_bytes(s.try_into().unwrap()))
    }
    pub fn rest(&mut self) -> &'a [u8] {
        let s = &self.b[self.p.min(self.b.len())..];
        self.p = self.b.len();
        s
    }
}

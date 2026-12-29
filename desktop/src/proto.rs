//! Wire format shared with the Android app. See PROTOCOL.md.
//!
//! v2: everything after pairing is AES-256-GCM sealed (see crypto.rs).
//!   open packet:   "PR" 2 type payload                       (discovery, pairing, refusals)
//!   sealed packet: "PR" 2 0xE0 device-id u64 | seal(type u8, seq u32, payload)
//!                  aad = the 12 plain header bytes

pub const PORT: u16 = 47800;
/// [PORT], or in debug builds the one a test instance was given: it can run next to the
/// installed Pair Up without touching it (see tests/e2e.py).
pub fn port() -> u16 {
    test_port().unwrap_or(PORT)
}

pub fn test_port() -> Option<u16> {
    if cfg!(debug_assertions) {
        std::env::var("PAIRUP_TEST_PORT").ok()?.parse().ok()
    } else {
        None
    }
}

pub const MAGIC: &[u8; 2] = b"PR";
pub const VERSION: u8 = 2;
pub const SEALED: u8 = 0xE0;
pub const SEALED_HEADER: usize = 12;

pub const DISCOVER: u8 = 0x01;
pub const DISCOVER_REPLY: u8 = 0x02;
/// phone: kind u8 (0 PIN, 1 QR code), secret, old id … sealed with the ECDH key (see server.rs)
pub const PAIR: u8 = 0x03;
pub const PAIR_REPLY: u8 = 0x04;
pub const PING: u8 = 0x05;
pub const PONG: u8 = 0x06;
pub const ACK: u8 = 0x07;
/// Plain reply: this device id is unknown (forgotten on the PC) → pair again.
pub const UNAUTHORIZED: u8 = 0x08;
pub const BYE: u8 = 0x09;
/// Pairing step 1: phone's one-time public key → PC's one-time public key.
pub const PAIR_HELLO: u8 = 0x0B;
pub const PAIR_HELLO_REPLY: u8 = 0x0C;
pub const MOVE: u8 = 0x10;
pub const BUTTON: u8 = 0x11;
pub const SCROLL: u8 = 0x12;
/// Absolute pointer position over the streamed screen: x u16, y u16 (0..65535).
pub const ABS_MOVE: u8 = 0x13;
/// Fingers down on the streamed screen: n u8, n × (id u8, x u16, y u16). n = 0 lifts all.
pub const TOUCH: u8 = 0x14;
/// Laser pointer circle (see laser.rs), latest wins.
pub const LASER: u8 = 0x15;
/// v1.9: moves, scrolling, clicks and keys that survive lost packets (see ordered.rs), and the answer.
pub const INPUT: u8 = 0x16;
pub const INPUT_ACK: u8 = 0x17;
/// v1.9: addresses for a direct way over the internet (see direct.rs).
pub const DIRECT: u8 = 0x18;
pub const DIRECT_REPLY: u8 = 0x19;
pub const KEY: u8 = 0x20;
pub const TEXT: u8 = 0x21;
pub const COMBO: u8 = 0x22;
pub const GAMEPAD: u8 = 0x30;
pub const GAMEPAD_OFF: u8 = 0x31;
/// v1.4.26, PC to phone: large motor u8, small motor u8 (0..255) of this phone's virtual pad, so a
/// game's rumble vibrates the phone. Sent on change, non-zero values repeated every 1.5 s.
pub const RUMBLE: u8 = 0x32;
pub const SYSTEM: u8 = 0x40;
/// Phone sends lock-screen PIN/password (UTF-8); PC answers UNLOCK_REPLY status u8.
pub const UNLOCK: u8 = 0x41;
pub const UNLOCK_REPLY: u8 = 0x42;
/// Phone asks for what's playing + volume; PC answers MEDIA_INFO_REPLY.
pub const MEDIA_INFO: u8 = 0x50;
pub const MEDIA_INFO_REPLY: u8 = 0x51;
/// volume u8 0..100 (latest wins).
pub const SET_VOLUME: u8 = 0x52;
/// PC status (CPU, RAM, battery, GPU) for the stats card and widget.
pub const STATS: u8 = 0x53;
pub const STATS_REPLY: u8 = 0x54;

/// A phone notification to show on the PC: app, title, text (u16 length + UTF-8 each).
pub const NOTIFY: u8 = 0x60;

pub const CAP_GAMEPAD: u8 = 1;
pub const CAP_POWER: u8 = 2;
pub const CAP_FILES_WAITING: u8 = 4;
pub const CAP_FILE_BROWSE: u8 = 8;
pub const CAP_CAMERA: u8 = 16;
pub const CAP_TASKS: u8 = 32;
pub const CAP_UNLOCK: u8 = 64;
pub const CAP_SIGNIN: u8 = 128;

/// v1.9, second byte group of PING: bit 0 = the phone reads the feature byte at the end of PONG,
/// bit 1 = it is steering the pointer through the air.
pub const PING_FEATURES: u8 = 1;
pub const PING_AIR: u8 = 2;
pub const FEAT_INPUT: u8 = 1;
pub const FEAT_DIRECT: u8 = 2;
pub const FEAT_LOCKED: u8 = 4;

// TCP streams (same port). Hello: "PR" 2 kind id u64 | seal(aad = those 12 bytes, "hello").
// Then every message both ways is one frame: len u32 | seal(aad = [direction, kind], data).
pub const STREAM_SCREEN: u8 = 1;
pub const STREAM_AUDIO: u8 = 2;
pub const STREAM_UPLOAD: u8 = 3;
pub const STREAM_DOWNLOAD: u8 = 4;
pub const STREAM_CLIP_GET: u8 = 5;
pub const STREAM_CLIP_SET: u8 = 6;
pub const STREAM_LIST: u8 = 7;
pub const STREAM_GET: u8 = 8;
pub const STREAM_SCREENSHOT: u8 = 9;
/// Laptop camera photo: PC saves a PNG and sends it to the phone (same framing as screenshot).
pub const STREAM_PHOTO: u8 = 10;
/// Task manager: list processes / end one (see PROTOCOL.md).
pub const STREAM_TASKS: u8 = 11;
/// Phone to PC pictures: screen mirror, phone camera, one photo (see PROTOCOL.md).
pub const STREAM_PROJECT: u8 = 12;
/// v1.4.2: strokes drawn on the phone shown over the PC's main screen (see draw.rs).
pub const STREAM_DRAW: u8 = 13;
/// v1.4.2: random-access reads of one file (play videos / view pictures without downloading).
pub const STREAM_READ: u8 = 14;
/// v1.4.2: Windows thumbnails of files, as PNG.
pub const STREAM_THUMB: u8 = 15;
/// Open a file or folder in Windows File Explorer on the PC.
pub const STREAM_EXPLORER: u8 = 16;
/// Open or run a file on the PC with its default Windows handler (ShellExecuteW).
pub const STREAM_LAUNCH: u8 = 17;
/// PC clipboard text history list.
pub const STREAM_CLIP_HISTORY: u8 = 18;
/// Rename a file or folder on the PC.
pub const STREAM_RENAME: u8 = 19;
/// Delete a file or folder on the PC.
pub const STREAM_DELETE: u8 = 20;
/// List attached displays (JSON array).
pub const STREAM_DISPLAYS: u8 = 21;
/// Open an http/https URL in the PC's default browser.
pub const STREAM_OPEN_URL: u8 = 22;
/// Run a shell command on the PC via cmd /C.
pub const STREAM_RUN_CMD: u8 = 23;
/// List installed Start Menu apps (.lnk) as JSON.
pub const STREAM_LIST_APPS: u8 = 24;
/// Launch an app/shortcut on the PC.
pub const STREAM_LAUNCH_APP: u8 = 25;
/// Switch Windows display mode (clone, extend, internal, external, settings).
pub const STREAM_DISPLAY_MODE: u8 = 26;
/// v1.4.26: window switcher (list, focus, minimize, maximize, close). See winlist.rs.
pub const STREAM_WINDOWS: u8 = 27;
/// v1.4.26: volume mixer (per-app volume / mute, master, default playback device). See mixer.rs.
pub const STREAM_MIXER: u8 = 28;
/// Remote terminal in a pseudo console. See term.rs.
pub const STREAM_TERM: u8 = 29;
/// Start menu apps with icons. See apps.rs.
pub const STREAM_APPS: u8 = 30;
/// Small JPEG of the screen for the phone's Display tab.
pub const STREAM_PREVIEW: u8 = 31;
/// v1.8: downloads and uploads that go on where they stopped, and the "send to phone" queue. See transfer.rs.
pub const STREAM_GET_FROM: u8 = 32;
pub const STREAM_PUT: u8 = 33;
pub const STREAM_OUTBOX: u8 = 34;
/// v1.8: this PC's microphone to the phone, the phone's voice to this PC's speakers. See voice.rs.
pub const STREAM_MIC: u8 = 35;
pub const STREAM_SPEAK: u8 = 36;
/// v1.9: find files by name in a folder and below (see find.rs).
pub const STREAM_FIND: u8 = 37;
/// v1.10: chat messages, and the pictures, sound, videos and files in them (see chat.rs).
pub const STREAM_CHAT: u8 = 38;
pub const STREAM_CHAT_MEDIA: u8 = 39;

pub const PAIR_OK: u8 = 0;
pub const PAIR_WRONG_PIN: u8 = 1;
pub const PAIR_LOCKED: u8 = 2;
pub const PAIR_EXPIRED: u8 = 3;

/// Types the phone resends until ACKed (a lost "key up" would leave a key stuck).
pub fn is_reliable(ty: u8) -> bool {
    matches!(ty, BYE | BUTTON | KEY | TEXT | COMBO | GAMEPAD_OFF | SYSTEM | NOTIFY)
}

pub fn open_header(ty: u8) -> Vec<u8> {
    vec![MAGIC[0], MAGIC[1], VERSION, ty]
}

pub fn sealed_header(id: u64) -> Vec<u8> {
    let mut v = open_header(SEALED);
    v.extend_from_slice(&id.to_le_bytes());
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
    pub fn take(&mut self, n: usize) -> Option<&'a [u8]> {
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

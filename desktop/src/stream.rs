//! TCP side channel (same port 47800) for bulk data: screen video, audio, files, clipboard,
//! file browsing, screenshots, camera photos, the task list and pictures shown from the phone.
//! Everything is AES-256-GCM sealed.
//!
//! Hello: "PR" 2 kind id u64 | seal(aad = those 12 bytes, "hello"). Unknown id → closed.
//! Then every message, both ways, is one frame: len u32 | seal(aad = [direction, kind], data)
//! where direction is 0 phone→PC and 1 PC→phone (a frame can't be bounced back).

use crate::crypto::Cipher;
use crate::proto;
use crate::Shared;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::{Arc, Mutex};
use std::time::Duration;

const MAX_FRAME: usize = 8 << 20;

pub enum StreamIo {
    Tcp(TcpStream),
    Relay(crate::relay::RelayStream),
}

impl Read for StreamIo {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        match self {
            StreamIo::Tcp(s) => s.read(buf),
            StreamIo::Relay(s) => s.read(buf),
        }
    }
}

impl Write for StreamIo {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        match self {
            StreamIo::Tcp(s) => s.write(buf),
            StreamIo::Relay(s) => s.write(buf),
        }
    }

    fn flush(&mut self) -> std::io::Result<()> {
        match self {
            StreamIo::Tcp(s) => s.flush(),
            StreamIo::Relay(s) => s.flush(),
        }
    }
}

pub struct Secure {
    s: StreamIo,
    c: Cipher,
    kind: u8,
}

impl Secure {
    pub fn send(&mut self, data: &[u8]) -> std::io::Result<()> {
        let sealed = self.c.seal(&[1, self.kind], data);
        match &mut self.s {
            StreamIo::Tcp(s) => {
                let mut buf = Vec::with_capacity(4 + sealed.len());
                buf.extend_from_slice(&(sealed.len() as u32).to_le_bytes());
                buf.extend_from_slice(&sealed);
                s.write_all(&buf)
            }
            StreamIo::Relay(r) => r.send_frame(&sealed),
        }
    }

    pub fn recv(&mut self) -> std::io::Result<Vec<u8>> {
        let buf = match &mut self.s {
            StreamIo::Tcp(s) => {
                let mut len = [0u8; 4];
                s.read_exact(&mut len)?;
                let len = u32::from_le_bytes(len) as usize;
                if len > MAX_FRAME {
                    return Err(std::io::Error::other("frame too large"));
                }
                let mut buf = vec![0u8; len];
                s.read_exact(&mut buf)?;
                buf
            }
            StreamIo::Relay(r) => {
                let buf = r.recv_frame()?;
                if buf.len() > MAX_FRAME {
                    return Err(std::io::Error::other("frame too large"));
                }
                buf
            }
        };
        self.c.open(&[0, self.kind], &buf).ok_or_else(|| std::io::Error::other("bad frame"))
    }

    pub fn try_clone(&self) -> std::io::Result<Secure> {
        let s = match &self.s {
            StreamIo::Tcp(t) => StreamIo::Tcp(t.try_clone()?),
            StreamIo::Relay(r) => StreamIo::Relay(r.try_clone()?),
        };
        Ok(Secure { s, c: self.c.clone(), kind: self.kind })
    }

    /// A `recv` waiting longer than this fails (TimedOut / WouldBlock). None = wait forever.
    pub fn set_read_timeout(&self, t: Option<Duration>) {
        match &self.s {
            StreamIo::Tcp(s) => { let _ = s.set_read_timeout(t); }
            StreamIo::Relay(s) => s.set_read_timeout(t),
        }
    }

    /// Through the internet relay.
    pub fn is_relay(&self) -> bool {
        matches!(self.s, StreamIo::Relay(_))
    }

    /// Lets little pile up in the send buffer. Not for the relay: over its long way a small one
    /// also limits file transfers (measured: 0.3 instead of 1.2 MB/s).
    pub fn small_send_buffer(&self) {
        if let StreamIo::Tcp(t) = &self.s {
            set_send_buffer(t, 256 * 1024);
        }
    }

    /// Bytes waiting in the relay's queue (0 on the local network, where TCP itself holds back).
    pub fn backlog(&self) -> usize {
        match &self.s {
            StreamIo::Tcp(_) => 0,
            StreamIo::Relay(r) => r.backlog(),
        }
    }

    /// Closes the connection both ways, which also wakes a thread blocked in `recv` on a clone.
    pub fn shutdown(&self) {
        match &self.s {
            StreamIo::Tcp(s) => { let _ = s.shutdown(std::net::Shutdown::Both); }
            StreamIo::Relay(s) => s.shutdown(),
        }
    }
}

/// Live sound: which frames the phone hasn't answered (`[2]`) yet. The relay would take any amount
/// and hand it on at the phone's speed, seconds late; the PC's own queue shows nothing of that.
#[derive(Clone, Default)]
pub struct Unanswered(Arc<Mutex<std::collections::VecDeque<std::time::Instant>>>);

impl Unanswered {
    /// Starts taking the answers. The thread ends with the stream.
    pub fn listen(s: &Secure) -> std::io::Result<Unanswered> {
        let u = Unanswered::default();
        let (mut rx, q) = (s.try_clone()?, u.0.clone());
        std::thread::Builder::new().name("sound-acks".into()).spawn(move || {
            while rx.recv().is_ok() {
                q.lock().unwrap().pop_front();
            }
        })?;
        Ok(u)
    }

    pub fn sent(&self) {
        self.0.lock().unwrap().push_back(std::time::Instant::now());
    }

    /// The oldest one is on its way for more than a second: leave sound out until it catches up.
    pub fn late(&self) -> bool {
        self.0.lock().unwrap().front().is_some_and(|t| t.elapsed() > Duration::from_secs(1))
    }
}

/// Windows otherwise grows this to megabytes: on a slow line that is seconds of delay.
pub fn set_send_buffer(t: &TcpStream, bytes: i32) {
    use std::os::windows::io::AsRawSocket;
    use windows_sys::Win32::Networking::WinSock::{setsockopt, SOL_SOCKET, SO_SNDBUF};
    unsafe { setsockopt(t.as_raw_socket() as _, SOL_SOCKET, SO_SNDBUF, &bytes as *const i32 as *const _, 4) };
}

/// Sends a PNG as `size u64` then chunks of up to 256 KB (screenshot and camera photo).
fn send_png(sec: &mut Secure, png: &[u8]) -> std::io::Result<()> {
    sec.send(&(png.len() as u64).to_le_bytes())?;
    for chunk in png.chunks(256 * 1024) {
        sec.send(chunk)?;
    }
    Ok(())
}

pub fn run(shared: Arc<Mutex<Shared>>) {
    let Ok(listener) = TcpListener::bind(("0.0.0.0", proto::port())) else { return };
    for conn in listener.incoming().flatten() {
        let sh = shared.clone();
        let _ = std::thread::Builder::new().name("stream".into()).spawn(move || {
            let _ = handle(conn, sh);
        });
    }
}

fn handle(s: TcpStream, shared: Arc<Mutex<Shared>>) -> std::io::Result<()> {
    s.set_nodelay(true)?;
    s.set_read_timeout(Some(Duration::from_secs(10)))?;
    handle_io(StreamIo::Tcp(s), shared)
}

pub fn handle_relay(s: crate::relay::RelayStream, shared: Arc<Mutex<Shared>>) -> std::io::Result<()> {
    s.set_read_timeout(Some(Duration::from_secs(10)));
    let end = s.try_clone()?;
    let r = handle_io(StreamIo::Relay(s), shared);
    // A TCP stream closes by itself when it is dropped; a relay stream has to say so, or the
    // phone waits for more forever.
    end.shutdown();
    r
}

fn handle_io(mut s: StreamIo, shared: Arc<Mutex<Shared>>) -> std::io::Result<()> {
    let mut hello = [0u8; 12 + 12 + 5 + 16];
    s.read_exact(&mut hello)?;
    if &hello[0..2] != proto::MAGIC || hello[2] != proto::VERSION {
        return Ok(());
    }
    let kind = hello[3];
    let token = u64::from_le_bytes(hello[4..12].try_into().unwrap());
    let (name, key, files_allowed, camera_allowed) = {
        let sh = shared.lock().unwrap();
        match sh.cfg.device(token) {
            Some(d) => (d.name.clone(), d.key, sh.cfg.files_allowed, sh.cfg.camera_allowed),
            None => return Ok(()),
        }
    };
    let c = Cipher::new(&key);
    if c.open(&hello[..12], &hello[12..]).as_deref() != Some(b"hello".as_slice()) {
        return Ok(());
    }
    let mut sec = Secure { s, c, kind };
    sec.set_read_timeout(None);
    match kind {
        proto::STREAM_SCREEN => crate::screen::serve(sec),
        proto::STREAM_AUDIO => crate::audio::serve(sec),
        proto::STREAM_UPLOAD => crate::files::receive(sec, &shared, &name, files_allowed),
        proto::STREAM_DOWNLOAD => crate::files::send_pending(sec, &shared),
        proto::STREAM_GET_FROM => crate::transfer::get(sec, &shared, files_allowed),
        proto::STREAM_PUT => crate::transfer::put(sec, &shared, &name, files_allowed),
        proto::STREAM_OUTBOX => crate::transfer::outbox(sec, &shared),
        proto::STREAM_CHAT => crate::chat::serve(sec, &shared, &name),
        proto::STREAM_CHAT_MEDIA => crate::chat::media(sec, &shared, &name),
        proto::STREAM_MIC => crate::voice::mic(sec, &shared, &name),
        proto::STREAM_SPEAK => crate::voice::speak(sec, &shared, &name),
        proto::STREAM_LIST if files_allowed => {
            let path = String::from_utf8_lossy(&sec.recv()?).to_string();
            let listing = crate::files::list(&path);
            sec.send(&listing)
        }
        proto::STREAM_FIND if files_allowed => crate::find::serve(sec),
        proto::STREAM_GET if files_allowed => {
            let path = String::from_utf8_lossy(&sec.recv()?).to_string();
            crate::files::send_file(sec, &path)
        }
        proto::STREAM_READ if files_allowed => {
            let path = String::from_utf8_lossy(&sec.recv()?).to_string();
            crate::files::serve_read(sec, &path)
        }
        proto::STREAM_THUMB if files_allowed => crate::files::serve_thumbs(sec),
        proto::STREAM_EXPLORER if files_allowed => {
            let path = String::from_utf8_lossy(&sec.recv()?).to_string();
            let ok = crate::files::open_in_explorer(&path);
            sec.send(&[if ok { 0 } else { 1 }])
        }
        proto::STREAM_LAUNCH if files_allowed => {
            let path = String::from_utf8_lossy(&sec.recv()?).to_string();
            let ok = crate::files::launch_on_pc(&path);
            sec.send(&[if ok { 0 } else { 1 }])
        }
        proto::STREAM_RENAME if files_allowed => {
            let msg = sec.recv()?;
            let mut r = crate::proto::Reader::new(&msg);
            let old_len = r.u16().unwrap_or(0) as usize;
            let old_path = String::from_utf8_lossy(r.take(old_len).unwrap_or(&[])).to_string();
            let new_len = r.u16().unwrap_or(0) as usize;
            let new_name = String::from_utf8_lossy(r.take(new_len).unwrap_or(&[])).to_string();
            let ok = crate::files::rename_entry(&old_path, &new_name);
            sec.send(&[if ok { 0 } else { 1 }])
        }
        proto::STREAM_DELETE if files_allowed => {
            let path = String::from_utf8_lossy(&sec.recv()?).to_string();
            let ok = crate::files::delete_entry(&path);
            sec.send(&[if ok { 0 } else { 1 }])
        }
        // browsing turned off on the PC
        proto::STREAM_LIST
        | proto::STREAM_GET
        | proto::STREAM_READ
        | proto::STREAM_THUMB
        | proto::STREAM_EXPLORER
        | proto::STREAM_LAUNCH
        | proto::STREAM_RENAME
        | proto::STREAM_DELETE
        | proto::STREAM_FIND => {
            sec.send(&[0xFF])
        }
        proto::STREAM_SCREENSHOT => match crate::screen::screenshot_png() {
            Ok(png) => send_png(&mut sec, &png),
            // Empty = failed (all that older phones understand), then why.
            Err(why) => sec.send(&[]).and_then(|_| sec.send(why.as_bytes())),
        },
        // Reply is [0xFF] (turned off), [0x01] + message (error), or size u64 + PNG chunks.
        // A real PNG size frame is 8 bytes, so it can't be mistaken for the 1-byte-led replies
        // unless the message is exactly 7 bytes long, which none of ours are.
        proto::STREAM_PHOTO if !camera_allowed => sec.send(&[0xFF]),
        proto::STREAM_PHOTO => match crate::camera::capture_png_timeout(Duration::from_secs(20)) {
            Ok(png) => {
                // The camera light is easy to miss: say who took the photo and where it is.
                shared.lock().unwrap().balloons.push((
                    format!("{name} took a camera photo"),
                    "A copy is in Pictures\\Pair Up on this PC.".into(),
                ));
                crate::notify_ui(crate::NOTIFY_REFRESH);
                send_png(&mut sec, &png)
            }
            Err(msg) => {
                let mut out = vec![0x01];
                out.extend_from_slice(photo_error_text(&msg).as_bytes());
                sec.send(&out)
            }
        },
        proto::STREAM_TASKS => crate::tasks::serve(sec, &shared),
        proto::STREAM_WINDOWS => crate::winlist::serve(sec),
        proto::STREAM_MIXER => crate::mixer::serve(sec),
        proto::STREAM_PREVIEW => {
            sec.set_read_timeout(Some(std::time::Duration::from_millis(120)));
            let idx = sec.recv().ok().and_then(|b| b.first().copied()).map(|i| i as usize);
            sec.send(&crate::screen::preview_jpeg_for(idx).unwrap_or_default())
        }
        proto::STREAM_APPS => crate::apps::serve(sec, files_allowed),
        proto::STREAM_TERM => crate::term::serve(sec, files_allowed),
        proto::STREAM_PROJECT => crate::projector::serve(sec),
        proto::STREAM_DRAW => crate::draw::serve(sec),
        proto::STREAM_CLIP_GET => {
            let text = crate::clip::get().unwrap_or_default();
            sec.send(text.as_bytes())
        }
        proto::STREAM_CLIP_SET => {
            let data = sec.recv()?;
            crate::clip::set(&String::from_utf8_lossy(&data));
            sec.send(&[0])
        }
        proto::STREAM_CLIP_HISTORY => sec.send(&crate::clip::history_encoded()),
        proto::STREAM_DISPLAYS => sec.send(crate::screen::list_displays_json().as_bytes()),
        proto::STREAM_OPEN_URL => {
            if !shared.lock().unwrap().cfg.files_allowed {
                return send_ok_or_err(&mut sec, Err("Disabled on PC".into()));
            }
            let url = String::from_utf8_lossy(&sec.recv()?).to_string();
            send_ok_or_err(&mut sec, crate::files::open_url(&url))
        }
        proto::STREAM_RUN_CMD => {
            if !shared.lock().unwrap().cfg.files_allowed {
                return send_ok_or_err(&mut sec, Err("Disabled on PC".into()));
            }
            let cmd = String::from_utf8_lossy(&sec.recv()?).to_string();
            send_ok_or_err(&mut sec, crate::files::run_cmd(&cmd))
        }
        proto::STREAM_LIST_APPS => {
            if !shared.lock().unwrap().cfg.files_allowed {
                return sec.send(b"[]");
            }
            sec.send(crate::files::list_apps().as_bytes())
        }
        proto::STREAM_LAUNCH_APP => {
            if !shared.lock().unwrap().cfg.files_allowed {
                return send_ok_or_err(&mut sec, Err("Disabled on PC".into()));
            }
            let payload = String::from_utf8_lossy(&sec.recv()?).to_string();
            let path = json_str_field(&payload, "path").unwrap_or_default();
            let args = json_str_field(&payload, "args").unwrap_or_default();
            send_ok_or_err(&mut sec, crate::files::launch_app(&path, &args))
        }
        proto::STREAM_DISPLAY_MODE => {
            let mode = String::from_utf8_lossy(&sec.recv()?).to_string();
            send_ok_or_err(&mut sec, crate::files::set_display_mode(&mode))
        }
        _ => Ok(()),
    }
}

fn send_ok_or_err(sec: &mut Secure, res: Result<(), String>) -> std::io::Result<()> {
    match res {
        Ok(()) => sec.send(&[0]),
        Err(e) => {
            let mut out = Vec::with_capacity(1 + e.len());
            out.push(1);
            out.extend_from_slice(e.as_bytes());
            sec.send(&out)
        }
    }
}

/// Extracts a string field value from a flat JSON object (e.g. `{"path":"...","args":"..."}`).
fn json_str_field(json: &str, key: &str) -> Option<String> {
    let needle = format!("\"{key}\"");
    let mut rest = json;
    while let Some(pos) = rest.find(&needle) {
        rest = &rest[pos + needle.len()..];
        let after_ws = rest.trim_start();
        let Some(after_colon) = after_ws.strip_prefix(':') else {
            continue;
        };
        let after_ws2 = after_colon.trim_start();
        let Some(s) = after_ws2.strip_prefix('"') else {
            return None;
        };
        let mut out = String::new();
        let mut chars = s.chars();
        while let Some(c) = chars.next() {
            match c {
                '"' => return Some(out),
                '\\' => match chars.next()? {
                    '"' => out.push('"'),
                    '\\' => out.push('\\'),
                    '/' => out.push('/'),
                    'n' => out.push('\n'),
                    'r' => out.push('\r'),
                    't' => out.push('\t'),
                    other => out.push(other),
                },
                other => out.push(other),
            }
        }
        return None;
    }
    None
}

/// Error text for the PHOTO reply. Never exactly 7 bytes: [0x01] + 7 bytes would look like a
/// PNG size frame (8 bytes) to the phone.
fn photo_error_text(msg: &str) -> String {
    let mut m: String = msg.chars().take(300).collect();
    if m.trim().is_empty() {
        m = "The PC couldn't take a photo.".into();
    }
    if m.len() == 7 {
        m.push('.');
    }
    m
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn photo_error_never_looks_like_a_size() {
        assert_eq!(super::photo_error_text("Blocked").len(), 8);
        assert_eq!(super::photo_error_text(""), "The PC couldn't take a photo.");
        assert_eq!(super::photo_error_text("No camera found on the PC."), "No camera found on the PC.");
    }

    #[test]
    fn relay_secure_framing_has_no_length_prefix() {
        let key = [0x42u8; 32];
        let c = Cipher::new(&key);
        let kind = proto::STREAM_LIST;
        let (rs, in_tx, out_rx) = crate::relay::tests::test_stream_pair(1, 9);
        let mut sec = Secure { s: StreamIo::Relay(rs), c: c.clone(), kind };

        // Outgoing: [slot(2) | 0x01 | chanId(4) | raw_sealed_frame] with NO 4-byte length prefix
        sec.send(b"hello-world").unwrap();
        let wire = out_rx.next().unwrap();
        assert_eq!(&wire[0..3], &[1, 0, 0x01]);
        assert_eq!(&wire[3..7], &9u32.to_le_bytes());
        let raw_sealed = &wire[7..];
        assert_eq!(c.open(&[1, kind], raw_sealed).as_deref(), Some(b"hello-world".as_slice()));

        // Incoming: raw sealed frame with NO 4-byte length prefix
        let incoming = c.seal(&[0, kind], b"C:\\Users");
        in_tx.send(incoming).unwrap();
        assert_eq!(sec.recv().unwrap(), b"C:\\Users");
    }
}

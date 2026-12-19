//! TCP side channel (same port 47800) for bulk data: screen video, audio, files, clipboard,
//! file browsing and screenshots. Everything is AES-256-GCM sealed.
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

pub struct Secure {
    s: TcpStream,
    c: Cipher,
    kind: u8,
}

impl Secure {
    pub fn send(&mut self, data: &[u8]) -> std::io::Result<()> {
        let sealed = self.c.seal(&[1, self.kind], data);
        let mut buf = Vec::with_capacity(4 + sealed.len());
        buf.extend_from_slice(&(sealed.len() as u32).to_le_bytes());
        buf.extend_from_slice(&sealed);
        self.s.write_all(&buf)
    }

    pub fn recv(&mut self) -> std::io::Result<Vec<u8>> {
        let mut len = [0u8; 4];
        self.s.read_exact(&mut len)?;
        let len = u32::from_le_bytes(len) as usize;
        if len > MAX_FRAME {
            return Err(std::io::Error::other("frame too large"));
        }
        let mut buf = vec![0u8; len];
        self.s.read_exact(&mut buf)?;
        self.c.open(&[0, self.kind], &buf).ok_or_else(|| std::io::Error::other("bad frame"))
    }

    pub fn try_clone(&self) -> std::io::Result<Secure> {
        Ok(Secure { s: self.s.try_clone()?, c: self.c.clone(), kind: self.kind })
    }
}

pub fn run(shared: Arc<Mutex<Shared>>) {
    let Ok(listener) = TcpListener::bind(("0.0.0.0", proto::PORT)) else { return };
    for conn in listener.incoming().flatten() {
        let sh = shared.clone();
        let _ = std::thread::Builder::new().name("stream".into()).spawn(move || {
            let _ = handle(conn, sh);
        });
    }
}

fn handle(mut s: TcpStream, shared: Arc<Mutex<Shared>>) -> std::io::Result<()> {
    s.set_nodelay(true)?;
    s.set_read_timeout(Some(Duration::from_secs(10)))?;
    let mut hello = [0u8; 12 + 12 + 5 + 16];
    s.read_exact(&mut hello)?;
    if &hello[0..2] != proto::MAGIC || hello[2] != proto::VERSION {
        return Ok(());
    }
    let kind = hello[3];
    let token = u64::from_le_bytes(hello[4..12].try_into().unwrap());
    let (name, key, files_allowed) = {
        let sh = shared.lock().unwrap();
        match sh.cfg.device(token) {
            Some(d) => (d.name.clone(), d.key, sh.cfg.files_allowed),
            None => return Ok(()),
        }
    };
    let c = Cipher::new(&key);
    if c.open(&hello[..12], &hello[12..]).as_deref() != Some(b"hello".as_slice()) {
        return Ok(());
    }
    s.set_read_timeout(None)?;
    let mut sec = Secure { s, c, kind };
    match kind {
        proto::STREAM_SCREEN => crate::screen::serve(sec),
        proto::STREAM_AUDIO => crate::audio::serve(sec),
        proto::STREAM_UPLOAD => crate::files::receive(sec, &shared, &name),
        proto::STREAM_DOWNLOAD => crate::files::send_pending(sec, &shared),
        proto::STREAM_LIST if files_allowed => {
            let path = String::from_utf8_lossy(&sec.recv()?).to_string();
            let listing = crate::files::list(&path);
            sec.send(&listing)
        }
        proto::STREAM_GET if files_allowed => {
            let path = String::from_utf8_lossy(&sec.recv()?).to_string();
            crate::files::send_file(sec, &path)
        }
        proto::STREAM_LIST | proto::STREAM_GET => sec.send(&[0xFF]), // browsing turned off on the PC
        proto::STREAM_SCREENSHOT => match crate::screen::screenshot_png() {
            Ok(png) => {
                sec.send(&(png.len() as u64).to_le_bytes())?;
                for chunk in png.chunks(256 * 1024) {
                    sec.send(chunk)?;
                }
                Ok(())
            }
            Err(_) => sec.send(&[]),
        },
        proto::STREAM_PHOTO => match crate::camera::capture_png() {
            Ok(png) => {
                sec.send(&(png.len() as u64).to_le_bytes())?;
                for chunk in png.chunks(256 * 1024) {
                    sec.send(chunk)?;
                }
                Ok(())
            }
            Err(_) => sec.send(&[]),
        },
        proto::STREAM_CLIP_GET => {
            let text = crate::clip::get().unwrap_or_default();
            sec.send(text.as_bytes())
        }
        proto::STREAM_CLIP_SET => {
            let data = sec.recv()?;
            crate::clip::set(&String::from_utf8_lossy(&data));
            sec.send(&[0])
        }
        _ => Ok(()),
    }
}

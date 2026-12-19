//! TCP side channel (same port 47800) for bulk data: screen video, audio, files, clipboard.
//! Every connection starts with "PR", version, kind, token; unknown tokens are dropped.

use crate::proto;
use crate::Shared;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::{Arc, Mutex};
use std::time::Duration;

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
    let mut hello = [0u8; 12];
    s.read_exact(&mut hello)?;
    if &hello[0..2] != proto::MAGIC || hello[2] != proto::VERSION {
        return Ok(());
    }
    let kind = hello[3];
    let token = u64::from_le_bytes(hello[4..12].try_into().unwrap());
    let name = match shared.lock().unwrap().cfg.device_name(token) {
        Some(n) => n.to_string(),
        None => return Ok(()),
    };
    s.set_read_timeout(None)?;
    match kind {
        proto::STREAM_SCREEN => crate::screen::serve(s),
        proto::STREAM_AUDIO => crate::audio::serve(s),
        proto::STREAM_UPLOAD => crate::files::receive(s, &shared, &name),
        proto::STREAM_DOWNLOAD => crate::files::send_pending(s, &shared),
        proto::STREAM_CLIP_GET => {
            let text = crate::clip::get().unwrap_or_default();
            write_blob(&mut s, text.as_bytes())
        }
        proto::STREAM_CLIP_SET => {
            let data = read_blob(&mut s, 1 << 20)?;
            crate::clip::set(&String::from_utf8_lossy(&data));
            s.write_all(&[0])
        }
        _ => Ok(()),
    }
}

pub fn write_blob(s: &mut TcpStream, data: &[u8]) -> std::io::Result<()> {
    s.write_all(&(data.len() as u32).to_le_bytes())?;
    s.write_all(data)
}

pub fn read_blob(s: &mut TcpStream, max: usize) -> std::io::Result<Vec<u8>> {
    let mut len = [0u8; 4];
    s.read_exact(&mut len)?;
    let len = u32::from_le_bytes(len) as usize;
    if len > max {
        return Err(std::io::Error::other("too large"));
    }
    let mut buf = vec![0u8; len];
    s.read_exact(&mut buf)?;
    Ok(buf)
}

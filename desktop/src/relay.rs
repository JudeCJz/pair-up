//! Outbound WebSocket relay client for Internet control (Cloudflare Worker + Durable Object).
//!
//! All PR2 packets and stream frames remain AES-256-GCM encrypted end-to-end; the relay only
//! forwards opaque binary frames tagged with a 2-byte phone slot:
//!   [slot(2B LE) | 0x00 | pr2_packet]              (UDP-equivalent control/input)
//!   [slot(2B LE) | 0x01 | chanId(4B LE) | payload] (virtual stream data)
//!   [slot(2B LE) | 0x02 | chanId(4B LE)]           (virtual stream close)
//!   [slot(2B LE) | 0x03]                           (phone disconnected)

use crate::Shared;
use std::collections::HashMap;
use std::io::{self, Read, Write};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tungstenite::Message;

pub struct RelayUdpPacket {
    pub slot: u16,
    pub data: Vec<u8>,
}

#[derive(Clone)]
pub struct RelayHandle {
    out_tx: Sender<Vec<u8>>,
}

impl RelayHandle {
    pub fn send_udp(&self, slot: u16, data: &[u8]) {
        let mut msg = Vec::with_capacity(3 + data.len());
        msg.extend_from_slice(&slot.to_le_bytes());
        msg.push(0x00);
        msg.extend_from_slice(data);
        let _ = self.out_tx.send(msg);
    }

    pub fn send_stream(&self, slot: u16, chan_id: u32, data: &[u8]) {
        let mut msg = Vec::with_capacity(7 + data.len());
        msg.extend_from_slice(&slot.to_le_bytes());
        msg.push(0x01);
        msg.extend_from_slice(&chan_id.to_le_bytes());
        msg.extend_from_slice(data);
        let _ = self.out_tx.send(msg);
    }

    pub fn close_stream(&self, slot: u16, chan_id: u32) {
        let mut msg = Vec::with_capacity(7);
        msg.extend_from_slice(&slot.to_le_bytes());
        msg.push(0x02);
        msg.extend_from_slice(&chan_id.to_le_bytes());
        let _ = self.out_tx.send(msg);
    }
}

/// Virtual stream endpoint backed by an mpsc channel from the relay reader.
pub struct RelayStream {
    slot: u16,
    chan_id: u32,
    out: RelayHandle,
    in_rx: Arc<Mutex<Receiver<Vec<u8>>>>,
    buf: Vec<u8>,
    pos: usize,
    timeout: Arc<Mutex<Option<Duration>>>,
    closed: Arc<Mutex<bool>>,
}

impl RelayStream {
    pub fn send_frame(&self, sealed: &[u8]) -> io::Result<()> {
        if *self.closed.lock().unwrap() {
            return Err(io::Error::new(io::ErrorKind::BrokenPipe, "relay stream closed"));
        }
        self.out.send_stream(self.slot, self.chan_id, sealed);
        Ok(())
    }

    pub fn recv_frame(&mut self) -> io::Result<Vec<u8>> {
        let rx = self.in_rx.lock().unwrap();
        let to = *self.timeout.lock().unwrap();
        let res = match to {
            Some(d) => rx.recv_timeout(d).map_err(|e| match e {
                mpsc::RecvTimeoutError::Timeout => io::Error::new(io::ErrorKind::TimedOut, "timeout"),
                mpsc::RecvTimeoutError::Disconnected => io::Error::new(io::ErrorKind::UnexpectedEof, "closed"),
            }),
            None => rx.recv().map_err(|_| io::Error::new(io::ErrorKind::UnexpectedEof, "closed")),
        };
        res
    }

    pub fn try_clone(&self) -> io::Result<RelayStream> {
        Ok(RelayStream {
            slot: self.slot,
            chan_id: self.chan_id,
            out: self.out.clone(),
            in_rx: self.in_rx.clone(),
            buf: Vec::new(),
            pos: 0,
            timeout: self.timeout.clone(),
            closed: self.closed.clone(),
        })
    }

    pub fn set_read_timeout(&self, t: Option<Duration>) {
        *self.timeout.lock().unwrap() = t;
    }

    pub fn shutdown(&self) {
        *self.closed.lock().unwrap() = true;
        self.out.close_stream(self.slot, self.chan_id);
    }
}

impl Read for RelayStream {
    fn read(&mut self, dst: &mut [u8]) -> io::Result<usize> {
        while self.pos >= self.buf.len() {
            self.buf = self.recv_frame()?;
            self.pos = 0;
        }
        let n = (self.buf.len() - self.pos).min(dst.len());
        dst[..n].copy_from_slice(&self.buf[self.pos..self.pos + n]);
        self.pos += n;
        Ok(n)
    }
}

impl Write for RelayStream {
    fn write(&mut self, src: &[u8]) -> io::Result<usize> {
        self.send_frame(src)?;
        Ok(src.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

pub fn start(shared: Arc<Mutex<Shared>>, udp_tx: Sender<RelayUdpPacket>) -> RelayHandle {
    let (out_tx, out_rx) = mpsc::channel::<Vec<u8>>();
    let handle = RelayHandle { out_tx };
    let h_clone = handle.clone();
    let _ = std::thread::Builder::new().name("relay".into()).spawn(move || {
        run_loop(shared, udp_tx, out_rx, h_clone);
    });
    handle
}

fn run_loop(
    shared: Arc<Mutex<Shared>>,
    udp_tx: Sender<RelayUdpPacket>,
    out_rx: Receiver<Vec<u8>>,
    handle: RelayHandle,
) {
    let mut backoff = 2u64;
    loop {
        let (enabled, url, id) = {
            let sh = shared.lock().unwrap();
            (sh.cfg.relay_enabled, sh.cfg.relay_url.clone(), sh.cfg.relay_id.clone())
        };
        if !enabled || url.is_empty() || id.is_empty() {
            while out_rx.try_recv().is_ok() {}
            std::thread::sleep(Duration::from_secs(2));
            backoff = 2;
            continue;
        }
        let base = url.trim_end_matches('/');
        let full = format!("{base}/room/{id}?role=pc");
        match tungstenite::connect(&full) {
            Ok((mut ws, _)) => {
                backoff = 2;
                let _ = match ws.get_mut() {
                    tungstenite::stream::MaybeTlsStream::Plain(s) => s.set_read_timeout(Some(Duration::from_millis(20))),
                    tungstenite::stream::MaybeTlsStream::NativeTls(s) => s.get_mut().set_read_timeout(Some(Duration::from_millis(20))),
                    _ => Ok(()),
                };
                let mut streams: HashMap<(u16, u32), Sender<Vec<u8>>> = HashMap::new();
                loop {
                    // Drain outgoing messages
                    while let Ok(msg) = out_rx.try_recv() {
                        if ws.send(Message::Binary(msg)).is_err() {
                            break;
                        }
                    }
                    let still_on = shared.lock().unwrap().cfg.relay_enabled;
                    if !still_on {
                        let _ = ws.close(None);
                        break;
                    }
                    match ws.read() {
                        Ok(Message::Binary(b)) if b.len() >= 3 => {
                            let slot = u16::from_le_bytes([b[0], b[1]]);
                            match b[2] {
                                0x00 => {
                                    let _ = udp_tx.send(RelayUdpPacket { slot, data: b[3..].to_vec() });
                                }
                                0x01 if b.len() >= 7 => {
                                    let chan_id = u32::from_le_bytes([b[3], b[4], b[5], b[6]]);
                                    let payload = b[7..].to_vec();
                                    if let Some(tx) = streams.get(&(slot, chan_id)) {
                                        if tx.send(payload).is_err() {
                                            streams.remove(&(slot, chan_id));
                                        }
                                    } else {
                                        let (tx, rx) = mpsc::channel();
                                        let _ = tx.send(payload);
                                        streams.insert((slot, chan_id), tx);
                                        let rs = RelayStream {
                                            slot,
                                            chan_id,
                                            out: handle.clone(),
                                            in_rx: Arc::new(Mutex::new(rx)),
                                            buf: Vec::new(),
                                            pos: 0,
                                            timeout: Arc::new(Mutex::new(None)),
                                            closed: Arc::new(Mutex::new(false)),
                                        };
                                        let sh = shared.clone();
                                        let _ = std::thread::Builder::new().name("relay-stream".into()).spawn(move || {
                                            let _ = crate::stream::handle_relay(rs, sh);
                                        });
                                    }
                                }
                                0x02 if b.len() >= 7 => {
                                    let chan_id = u32::from_le_bytes([b[3], b[4], b[5], b[6]]);
                                    streams.remove(&(slot, chan_id));
                                }
                                0x03 => {
                                    streams.retain(|&(s, _), _| s != slot);
                                }
                                _ => {}
                            }
                        }
                        Ok(Message::Close(_)) => break,
                        Ok(_) => {}
                        Err(tungstenite::Error::Io(ref e))
                            if e.kind() == io::ErrorKind::WouldBlock || e.kind() == io::ErrorKind::TimedOut => {}
                        Err(_) => break,
                    }
                }
            }
            Err(_) => {
                std::thread::sleep(Duration::from_secs(backoff));
                backoff = (backoff * 2).min(15);
            }
        }
    }
}

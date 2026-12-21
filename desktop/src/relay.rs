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
use std::time::{Duration, Instant};
use tungstenite::Message;

const PING_INTERVAL: Duration = Duration::from_secs(20);
const DEAD_TIMEOUT: Duration = Duration::from_secs(45);

type StreamMap = Arc<Mutex<HashMap<(u16, u32), Sender<Vec<u8>>>>>;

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
    streams: StreamMap,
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
        match to {
            Some(d) => rx.recv_timeout(d).map_err(|e| match e {
                mpsc::RecvTimeoutError::Timeout => io::Error::new(io::ErrorKind::TimedOut, "timeout"),
                mpsc::RecvTimeoutError::Disconnected => io::Error::new(io::ErrorKind::UnexpectedEof, "closed"),
            }),
            None => rx.recv().map_err(|_| io::Error::new(io::ErrorKind::UnexpectedEof, "closed")),
        }
    }

    pub fn try_clone(&self) -> io::Result<RelayStream> {
        Ok(RelayStream {
            slot: self.slot,
            chan_id: self.chan_id,
            out: self.out.clone(),
            in_rx: self.in_rx.clone(),
            streams: self.streams.clone(),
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
        // Drop the Sender immediately so any thread blocked in recv_frame() wakes up.
        self.streams.lock().unwrap().remove(&(self.slot, self.chan_id));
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

fn send_ws_msg(
    ws: &mut tungstenite::WebSocket<tungstenite::stream::MaybeTlsStream<std::net::TcpStream>>,
    msg: Message,
) -> Result<(), tungstenite::Error> {
    match ws.write(msg) {
        Ok(()) => {}
        Err(tungstenite::Error::Io(ref e)) if e.kind() == io::ErrorKind::WouldBlock => {}
        Err(e) => return Err(e),
    }
    let start = Instant::now();
    loop {
        match ws.flush() {
            Ok(()) => return Ok(()),
            Err(tungstenite::Error::Io(ref e)) if e.kind() == io::ErrorKind::WouldBlock => {
                if start.elapsed() >= Duration::from_secs(5) {
                    return Err(tungstenite::Error::Io(io::Error::new(
                        io::ErrorKind::TimedOut,
                        "ws flush timeout",
                    )));
                }
                std::thread::sleep(Duration::from_millis(2));
            }
            Err(e) => return Err(e),
        }
    }
}

fn set_nonblocking(
    ws: &mut tungstenite::WebSocket<tungstenite::stream::MaybeTlsStream<std::net::TcpStream>>,
    nonblocking: bool,
) -> io::Result<()> {
    match ws.get_mut() {
        tungstenite::stream::MaybeTlsStream::Plain(s) => s.set_nonblocking(nonblocking),
        tungstenite::stream::MaybeTlsStream::NativeTls(s) => s.get_mut().set_nonblocking(nonblocking),
        _ => Ok(()),
    }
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
            (
                sh.cfg.relay_enabled,
                crate::config::normalize_relay_url(&sh.cfg.relay_url),
                sh.cfg.relay_id.clone(),
            )
        };
        if !enabled || url.is_empty() || id.is_empty() {
            while out_rx.try_recv().is_ok() {}
            std::thread::sleep(Duration::from_secs(2));
            backoff = 2;
            continue;
        }
        let full = format!("{url}/room/{id}?role=pc");
        match tungstenite::connect(&full) {
            Ok((mut ws, _)) => {
                backoff = 2;
                if set_nonblocking(&mut ws, true).is_err() {
                    std::thread::sleep(Duration::from_secs(backoff));
                    backoff = (backoff * 2).min(15);
                    continue;
                }
                let streams: StreamMap = Arc::new(Mutex::new(HashMap::new()));
                let mut last_rx = Instant::now();
                let mut last_ping = Instant::now();
                let mut config_changed = false;

                'ws: loop {
                    let (cur_enabled, cur_url, cur_id) = {
                        let sh = shared.lock().unwrap();
                        (
                            sh.cfg.relay_enabled,
                            crate::config::normalize_relay_url(&sh.cfg.relay_url),
                            sh.cfg.relay_id.clone(),
                        )
                    };
                    if !cur_enabled || cur_url != url || cur_id != id {
                        let _ = ws.close(None);
                        config_changed = true;
                        break 'ws;
                    }

                    let mut did_work = false;
                    while let Ok(msg) = out_rx.try_recv() {
                        did_work = true;
                        if send_ws_msg(&mut ws, Message::Binary(msg)).is_err() {
                            break 'ws;
                        }
                    }

                    if last_ping.elapsed() >= PING_INTERVAL {
                        last_ping = Instant::now();
                        if send_ws_msg(&mut ws, Message::Ping(Vec::new())).is_err() {
                            break 'ws;
                        }
                    }

                    if last_rx.elapsed() >= DEAD_TIMEOUT {
                        let _ = ws.close(None);
                        break 'ws;
                    }

                    match ws.read() {
                        Ok(Message::Binary(b)) => {
                            did_work = true;
                            last_rx = Instant::now();
                            if b.len() >= 3 {
                                let slot = u16::from_le_bytes([b[0], b[1]]);
                                match b[2] {
                                    0x00 => {
                                        let _ = udp_tx.send(RelayUdpPacket {
                                            slot,
                                            data: b[3..].to_vec(),
                                        });
                                    }
                                    0x01 if b.len() >= 7 => {
                                        let chan_id = u32::from_le_bytes([b[3], b[4], b[5], b[6]]);
                                        let payload = b[7..].to_vec();
                                        let mut map = streams.lock().unwrap();
                                        if let Some(tx) = map.get(&(slot, chan_id)) {
                                            if tx.send(payload).is_err() {
                                                map.remove(&(slot, chan_id));
                                            }
                                        } else {
                                            let (tx, rx) = mpsc::channel();
                                            let _ = tx.send(payload);
                                            map.insert((slot, chan_id), tx);
                                            drop(map);
                                            let rs = RelayStream {
                                                slot,
                                                chan_id,
                                                out: handle.clone(),
                                                in_rx: Arc::new(Mutex::new(rx)),
                                                streams: streams.clone(),
                                                buf: Vec::new(),
                                                pos: 0,
                                                timeout: Arc::new(Mutex::new(None)),
                                                closed: Arc::new(Mutex::new(false)),
                                            };
                                            let sh = shared.clone();
                                            let _ = std::thread::Builder::new()
                                                .name("relay-stream".into())
                                                .spawn(move || {
                                                    let _ = crate::stream::handle_relay(rs, sh);
                                                });
                                        }
                                    }
                                    0x02 if b.len() >= 7 => {
                                        let chan_id = u32::from_le_bytes([b[3], b[4], b[5], b[6]]);
                                        streams.lock().unwrap().remove(&(slot, chan_id));
                                    }
                                    0x03 => {
                                        streams.lock().unwrap().retain(|&(s, _), _| s != slot);
                                    }
                                    _ => {}
                                }
                            }
                        }
                        Ok(Message::Ping(_)) => {
                            did_work = true;
                            last_rx = Instant::now();
                            let _ = ws.flush();
                        }
                        Ok(Message::Pong(_)) | Ok(Message::Text(_)) | Ok(Message::Frame(_)) => {
                            did_work = true;
                            last_rx = Instant::now();
                        }
                        Ok(Message::Close(_)) => break 'ws,
                        Err(tungstenite::Error::Io(ref e))
                            if e.kind() == io::ErrorKind::WouldBlock || e.kind() == io::ErrorKind::TimedOut => {}
                        Err(_) => break 'ws,
                    }

                    if !did_work {
                        std::thread::sleep(Duration::from_millis(10));
                    }
                }

                streams.lock().unwrap().clear();
                if config_changed {
                    backoff = 2;
                    continue;
                }
            }
            Err(_) => {}
        }
        std::thread::sleep(Duration::from_secs(backoff));
        backoff = (backoff * 2).min(15);
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    pub(crate) fn test_stream_pair(slot: u16, chan_id: u32) -> (RelayStream, Sender<Vec<u8>>, Receiver<Vec<u8>>) {
        let (out_tx, out_rx) = mpsc::channel();
        let (in_tx, in_rx) = mpsc::channel();
        let streams: StreamMap = Arc::new(Mutex::new(HashMap::new()));
        streams.lock().unwrap().insert((slot, chan_id), in_tx.clone());
        let rs = RelayStream {
            slot,
            chan_id,
            out: RelayHandle { out_tx },
            in_rx: Arc::new(Mutex::new(in_rx)),
            streams,
            buf: Vec::new(),
            pos: 0,
            timeout: Arc::new(Mutex::new(None)),
            closed: Arc::new(Mutex::new(false)),
        };
        (rs, in_tx, out_rx)
    }

    #[test]
    fn shutdown_unblocks_blocked_recv() {
        let (mut rs, in_tx, out_rx) = test_stream_pair(7, 42);
        drop(in_tx);
        let rs_clone = rs.try_clone().unwrap();
        let h = std::thread::spawn(move || rs.recv_frame());
        std::thread::sleep(Duration::from_millis(30));
        rs_clone.shutdown();
        let res = h.join().unwrap();
        assert!(res.is_err(), "recv_frame should unblock with error on shutdown");
        let close_msg = out_rx.try_recv().expect("close_stream message sent");
        assert_eq!(close_msg, vec![7, 0, 0x02, 42, 0, 0, 0]);
    }
}

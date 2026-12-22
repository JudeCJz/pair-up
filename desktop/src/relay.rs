//! Outbound WebSocket relay client for Internet control (Cloudflare Worker + Durable Object).
//!
//! All PR2 packets and stream frames remain AES-256-GCM encrypted end-to-end; the relay only
//! forwards opaque binary frames tagged with a 2-byte phone slot:
//!   [slot(2B LE) | 0x00 | pr2_packet]              (UDP-equivalent control/input)
//!   [slot(2B LE) | 0x01 | chanId(4B LE) | payload] (virtual stream data)
//!   [slot(2B LE) | 0x02 | chanId(4B LE)]           (virtual stream close)
//!   [slot(2B LE) | 0x03]                           (phone disconnected)

use crate::Shared;
use std::collections::{HashMap, VecDeque};
use std::io::{self, Read, Write};
use std::net::{TcpStream, UdpSocket};
use std::os::windows::io::AsRawSocket;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};
use tungstenite::Message;

/// Short, so a dead connection (Wi-Fi changed, router restarted) is noticed and replaced quickly:
/// until then the phone can't reach this PC.
const PING_INTERVAL: Duration = Duration::from_secs(8);
const DEAD_TIMEOUT: Duration = Duration::from_secs(20);

type StreamMap = Arc<Mutex<HashMap<(u16, u32), Sender<Vec<u8>>>>>;

pub struct RelayUdpPacket {
    pub slot: u16,
    pub data: Vec<u8>,
}

/// What waits to go out. Input answers never queue behind bulk data, and bulk data waits in its
/// producer (file reader, video encoder) instead of piling up in memory.
#[derive(Default)]
struct Queue {
    urgent: VecDeque<Vec<u8>>,
    bulk: VecDeque<Vec<u8>>,
    bulk_bytes: usize,
}

/// Bulk bytes that may wait in the queue before senders have to.
const MAX_BULK: usize = 512 * 1024;

struct Outbox {
    q: Mutex<Queue>,
    room: Condvar,
    /// Wakes the relay thread out of its wait: a loopback socket connected to itself, waited on
    /// together with the WebSocket, so nothing sits until a next poll.
    sock: Option<UdpSocket>,
    pending: AtomicBool,
}

impl Outbox {
    fn new() -> Outbox {
        let sock = UdpSocket::bind(("127.0.0.1", 0))
            .ok()
            .filter(|s| s.local_addr().and_then(|a| s.connect(a)).is_ok() && s.set_nonblocking(true).is_ok());
        Outbox { q: Mutex::default(), room: Condvar::new(), sock, pending: AtomicBool::new(false) }
    }

    fn wake(&self) {
        if !self.pending.swap(true, Ordering::AcqRel) {
            if let Some(s) = &self.sock {
                let _ = s.send(&[0]);
            }
        }
    }

    /// Before looking at the queue: whatever is queued after this wakes the thread again.
    fn clear_wake(&self) {
        if self.pending.load(Ordering::Acquire) {
            if let Some(s) = &self.sock {
                let mut b = [0u8; 8];
                while s.recv(&mut b).is_ok() {}
            }
            self.pending.store(false, Ordering::Release);
        }
    }

    /// Sleeps until `ws` can be read (or written, if `write`), [wake] is called, or `ms` pass.
    fn wait(&self, ws: &TcpStream, write: bool, ms: i32) {
        use windows_sys::Win32::Networking::WinSock::{WSAPoll, POLLRDNORM, POLLWRNORM, WSAPOLLFD};
        let Some(own) = &self.sock else {
            std::thread::sleep(Duration::from_millis(5));
            return;
        };
        let fd = |s, events| WSAPOLLFD { fd: s, events, revents: 0 };
        let mut fds = [
            fd(ws.as_raw_socket() as _, if write { POLLRDNORM | POLLWRNORM } else { POLLRDNORM }),
            fd(own.as_raw_socket() as _, POLLRDNORM),
        ];
        if unsafe { WSAPoll(fds.as_mut_ptr(), 2, ms) } < 0 {
            std::thread::sleep(Duration::from_millis(5));
        }
    }

    fn urgent(&self, msg: Vec<u8>) {
        self.q.lock().unwrap().urgent.push_back(msg);
        self.wake();
    }

    /// Queues bulk data; `wait` blocks while too much is waiting. False when it never went down.
    fn bulk(&self, msg: Vec<u8>, wait: bool) -> bool {
        let mut q = self.q.lock().unwrap();
        if wait {
            let (guard, timeout) = self
                .room
                .wait_timeout_while(q, Duration::from_secs(30), |q| q.bulk_bytes >= MAX_BULK)
                .unwrap();
            if timeout.timed_out() {
                return false;
            }
            q = guard;
        }
        q.bulk_bytes += msg.len();
        q.bulk.push_back(msg);
        drop(q);
        self.wake();
        true
    }

    fn next(&self) -> Option<Vec<u8>> {
        let mut q = self.q.lock().unwrap();
        if let Some(m) = q.urgent.pop_front() {
            return Some(m);
        }
        let m = q.bulk.pop_front()?;
        q.bulk_bytes -= m.len();
        self.room.notify_all();
        Some(m)
    }

    fn drop_all(&self) {
        *self.q.lock().unwrap() = Queue::default();
        self.room.notify_all();
    }
}

#[derive(Clone)]
pub struct RelayHandle {
    out: Arc<Outbox>,
}

fn message(slot: u16, kind: u8, chan: Option<u32>, data: &[u8]) -> Vec<u8> {
    let mut msg = Vec::with_capacity(7 + data.len());
    msg.extend_from_slice(&slot.to_le_bytes());
    msg.push(kind);
    if let Some(c) = chan {
        msg.extend_from_slice(&c.to_le_bytes());
    }
    msg.extend_from_slice(data);
    msg
}

impl RelayHandle {
    fn new() -> RelayHandle {
        RelayHandle { out: Arc::new(Outbox::new()) }
    }

    pub fn send_udp(&self, slot: u16, data: &[u8]) {
        self.out.urgent(message(slot, 0x00, None, data));
    }

    fn send_stream(&self, slot: u16, chan_id: u32, data: &[u8]) -> bool {
        self.out.bulk(message(slot, 0x01, Some(chan_id), data), true)
    }

    /// Goes behind the stream's data, so nothing sent before it is lost.
    fn close_stream(&self, slot: u16, chan_id: u32) {
        self.out.bulk(message(slot, 0x02, Some(chan_id), &[]), false);
    }

    #[cfg(test)]
    pub fn next(&self) -> Option<Vec<u8>> {
        self.out.next()
    }

    fn backlog(&self) -> usize {
        self.out.q.lock().unwrap().bulk_bytes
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
        // Gone from the map: the phone closed it (or the relay connection was replaced).
        if *self.closed.lock().unwrap() || !self.streams.lock().unwrap().contains_key(&(self.slot, self.chan_id)) {
            return Err(io::Error::new(io::ErrorKind::BrokenPipe, "relay stream closed"));
        }
        if !self.out.send_stream(self.slot, self.chan_id, sealed) {
            return Err(io::Error::new(io::ErrorKind::TimedOut, "relay too slow"));
        }
        Ok(())
    }

    /// Bytes still waiting to go out (all streams together).
    pub fn backlog(&self) -> usize {
        self.out.backlog()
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
        if std::mem::replace(&mut *self.closed.lock().unwrap(), true) {
            return;
        }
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
    let handle = RelayHandle::new();
    let h_clone = handle.clone();
    let _ = std::thread::Builder::new().name("relay".into()).spawn(move || {
        run_loop(shared, udp_tx, h_clone);
    });
    handle
}

fn tcp_of(ws: &tungstenite::WebSocket<tungstenite::stream::MaybeTlsStream<TcpStream>>) -> Option<&TcpStream> {
    match ws.get_ref() {
        tungstenite::stream::MaybeTlsStream::Plain(s) => Some(s),
        tungstenite::stream::MaybeTlsStream::NativeTls(s) => Some(s.get_ref()),
        _ => None,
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
            handle.out.drop_all();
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
                if let Some(t) = tcp_of(&ws) {
                    let _ = t.set_nodelay(true); // input and small frames must not wait for more data
                }
                handle.out.drop_all(); // left over from the previous connection
                let streams: StreamMap = Arc::new(Mutex::new(HashMap::new()));
                let mut last_rx = Instant::now();
                let mut last_ping = Instant::now();
                let mut config_changed = false;
                // Since when a message is only partly out (the network is busy).
                let mut stuck: Option<Instant> = None;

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
                    handle.out.clear_wake();
                    // One message at a time, and never waiting for a busy network: the phone's
                    // input keeps being read while a file or video goes out.
                    if stuck.is_none() {
                        let msg = if last_ping.elapsed() >= PING_INTERVAL {
                            last_ping = Instant::now();
                            Some(Message::Ping(Vec::new()))
                        } else {
                            handle.out.next().map(Message::Binary)
                        };
                        if let Some(m) = msg {
                            did_work = true;
                            match ws.write(m) {
                                Ok(()) => {}
                                Err(tungstenite::Error::Io(ref e)) if e.kind() == io::ErrorKind::WouldBlock => {}
                                Err(_) => break 'ws,
                            }
                            stuck = Some(Instant::now());
                        }
                    }
                    if let Some(since) = stuck {
                        match ws.flush() {
                            // Look at the queue again at once: its wake-up may have come while stuck.
                            Ok(()) => {
                                stuck = None;
                                did_work = true;
                            }
                            Err(tungstenite::Error::Io(ref e)) if e.kind() == io::ErrorKind::WouldBlock => {
                                did_work = false;
                                if since.elapsed() >= Duration::from_secs(15) {
                                    break 'ws;
                                }
                            }
                            Err(_) => break 'ws,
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
                                        crate::server::wake();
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
                            stuck = stuck.or(Some(Instant::now())); // sends the pong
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
                        match tcp_of(&ws) {
                            Some(t) => handle.out.wait(t, stuck.is_some(), 1000),
                            None => std::thread::sleep(Duration::from_millis(10)),
                        }
                    }
                }

                streams.lock().unwrap().clear();
                handle.out.drop_all();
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

    pub(crate) fn test_stream_pair(slot: u16, chan_id: u32) -> (RelayStream, Sender<Vec<u8>>, RelayHandle) {
        let out = RelayHandle::new();
        let (in_tx, in_rx) = mpsc::channel();
        let streams: StreamMap = Arc::new(Mutex::new(HashMap::new()));
        streams.lock().unwrap().insert((slot, chan_id), in_tx.clone());
        let rs = RelayStream {
            slot,
            chan_id,
            out: out.clone(),
            in_rx: Arc::new(Mutex::new(in_rx)),
            streams,
            buf: Vec::new(),
            pos: 0,
            timeout: Arc::new(Mutex::new(None)),
            closed: Arc::new(Mutex::new(false)),
        };
        (rs, in_tx, out)
    }

    #[test]
    fn wake_ends_the_wait_at_once() {
        let l = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let ws = TcpStream::connect(l.local_addr().unwrap()).unwrap();
        let w = Arc::new(Outbox::new());
        // Nothing to do: sleeps the whole time.
        let t = Instant::now();
        w.wait(&ws, false, 100);
        assert!(t.elapsed() >= Duration::from_millis(80));
        let w2 = w.clone();
        let h = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(50));
            let t = Instant::now();
            w2.wake();
            t
        });
        w.wait(&ws, false, 3000);
        let late = h.join().unwrap().elapsed();
        println!("woken after {late:?}");
        assert!(late < Duration::from_millis(200));
        // Cleared, it sleeps again instead of spinning.
        w.clear_wake();
        let t = Instant::now();
        w.wait(&ws, false, 100);
        assert!(t.elapsed() >= Duration::from_millis(80));
    }

    #[test]
    fn bulk_data_waits_and_input_overtakes_it() {
        let h = RelayHandle::new();
        let h2 = h.clone();
        // A "file" ten times the limit: the sender must be held back, not the memory filled.
        let t = std::thread::spawn(move || (0..80u8).all(|i| h2.send_stream(1, 1, &vec![i; MAX_BULK / 8])));
        std::thread::sleep(Duration::from_millis(100));
        assert!(h.backlog() <= MAX_BULK + MAX_BULK / 8 + 7, "{}", h.backlog());
        h.send_udp(1, b"pong");
        assert_eq!(h.out.next().unwrap(), [1, 0, 0, b'p', b'o', b'n', b'g']);
        for i in 0..80u8 {
            let m = loop {
                match h.out.next() {
                    Some(m) => break m,
                    None => std::thread::yield_now(),
                }
            };
            assert_eq!(m[7], i, "in order");
        }
        assert!(t.join().unwrap());
        assert_eq!(h.backlog(), 0);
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
        let close_msg = out_rx.out.next().expect("close_stream message sent");
        assert_eq!(close_msg, vec![7, 0, 0x02, 42, 0, 0, 0]);
    }
}

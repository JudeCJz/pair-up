//! UDP server: discovery, pairing, and turning packets into input.
//! Runs on its own thread; blocks in recv so it uses no CPU while idle.
//!
//! Pairing (two round trips, nothing secret in the clear):
//!   1. PAIR_HELLO  phone one-time public key  →  PC one-time public key
//!   2. PAIR        phone key | seal(kind, secret (PIN or QR code), old id, name)
//!                  → PAIR_REPLY status | seal(new id, PC name)
//! Both sides derive the same AES key from ECDH; the PC stores it with the new id.

use crate::crypto::{Cipher, Ephemeral};
use crate::gamepad::{self, Pads};
use crate::input;
use crate::ordered::Step;
use crate::proto::{self, Reader};
use crate::worker::Job;
use crate::{notify_ui, Shared, NOTIFY_DISPLAY_OFF, NOTIFY_REFRESH};
use std::collections::{HashMap, HashSet, VecDeque};
use std::net::{SocketAddr, UdpSocket};
use std::sync::mpsc;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Clone, Copy)]
enum Peer {
    Udp(SocketAddr),
    Relay(u16),
}

const SESSION_TIMEOUT: Duration = Duration::from_secs(5);
const PAD_TIMEOUT: Duration = Duration::from_secs(1);
const MAX_PIN_FAILS: u32 = 5;
const LOCKOUT: Duration = Duration::from_secs(60);
const PUBKEY_LEN: usize = 65;

struct Session {
    name: String,
    peer: Peer,
    last_seen: Instant,
    held_keys: HashSet<u16>,
    held_buttons: HashSet<u8>,
    recent: VecDeque<u32>,
    pad_seq: Option<u32>,
    pad_last: Option<Instant>,
    /// Newest seq applied per key / mouse button. A resent "down" that arrives after
    /// its "up" is older than the "up", so it is ignored instead of sticking the key.
    key_seq: HashMap<u16, u32>,
    btn_seq: HashMap<u8, u32>,
    touch_seq: Option<u32>,
    abs_seq: Option<u32>,
    laser_seq: Option<u32>,
    ordered: crate::ordered::Ordered,
    /// Last packet that came straight, not through the relay.
    straight: Option<Instant>,
    /// Last release version hinted to this phone session via UPDATE_HINT.
    hinted_version: Option<String>,
}

/// Records `seq` for `k` and returns true if it is newer than anything seen for that key.
fn newer<K: std::hash::Hash + Eq>(map: &mut HashMap<K, u32>, k: K, seq: u32) -> bool {
    match map.get(&k) {
        Some(&last) if (seq.wrapping_sub(last) as i32) <= 0 => false,
        _ => {
            map.insert(k, seq);
            true
        }
    }
}

impl Session {
    fn new(name: String, peer: Peer) -> Session {
        Session {
            name,
            peer,
            last_seen: Instant::now(),
            held_keys: HashSet::new(),
            held_buttons: HashSet::new(),
            recent: VecDeque::new(),
            pad_seq: None,
            pad_last: None,
            key_seq: HashMap::new(),
            btn_seq: HashMap::new(),
            touch_seq: None,
            abs_seq: None,
            laser_seq: None,
            ordered: Default::default(),
            straight: None,
            hinted_version: None,
        }
    }

    fn release_all(&mut self) {
        for &vk in &self.held_keys {
            input::key_event(vk, false);
        }
        for &b in &self.held_buttons {
            input::mouse_button(b, false);
        }
        self.held_keys.clear();
        self.held_buttons.clear();
    }

    /// Returns false if this seq was already handled (a resend after a lost ACK).
    fn first_time(&mut self, seq: u32) -> bool {
        if self.recent.contains(&seq) {
            return false;
        }
        if self.recent.len() >= 64 {
            self.recent.pop_front();
        }
        self.recent.push_back(seq);
        true
    }
}

/// Wakes the server loop at once (a packet arrived through the relay).
pub fn wake() {
    static SOCK: std::sync::OnceLock<Option<UdpSocket>> = std::sync::OnceLock::new();
    if let Some(s) = SOCK.get_or_init(|| UdpSocket::bind(("127.0.0.1", 0)).ok()) {
        let _ = s.send_to(&[0], ("127.0.0.1", proto::port())); // too short to be a packet: ignored
    }
}

/// How long the loop may sleep: short only while a gamepad's rumble has to be forwarded.
/// (Windows rounds these up to its 15.6 ms clock: "20 ms" really takes about 31.)
const TICK_PAD: Duration = Duration::from_millis(20);
const TICK_IDLE: Duration = Duration::from_millis(250);

enum Side {
    Packet(SocketAddr, Vec<u8>),
    Answer { token: u64, peer: Peer, ty: u8, seq: u32, body: Vec<u8> },
    Challenge { token: u64, session_id: u64, nonce: [u8; crate::unlock_key::CHALLENGE_NONCE_LEN] },
}

struct Server {
    sock: UdpSocket,
    shared: Arc<Mutex<Shared>>,
    sessions: HashMap<u64, Session>,
    ciphers: HashMap<u64, Cipher>,
    /// Pairing in progress: phone public key → our one-time key.
    pending: HashMap<Vec<u8>, (Ephemeral, Instant)>,
    pads: Pads,
    touch: crate::touch::Touch,
    // Legacy unlock_cache removed (replaced by NectarLink-style challenge-response).
    worker: crate::worker::Worker,
    direct: crate::direct::Direct,
    /// Packets from other threads: over IPv6, and finished answers of the worker.
    side_tx: mpsc::Sender<Side>,
    side_rx: mpsc::Receiver<Side>,
    /// Phones steering through the air right now: the pointer is bigger for them.
    air: HashSet<u64>,
    mac: Option<[u8; 6]>,
    pin_fails: u32,
    locked_until: Option<Instant>,
    pc_name: String,
    /// Sign-in screen receiver (see unlock.rs): no pairing, input + power only.
    signin: bool,
    relay: Option<crate::relay::RelayHandle>,
}

/// NOTIFY payload: app, title, text (each u16 length + UTF-8) -> what the tray shows.
fn parse_note(p: &[u8]) -> Option<(String, String)> {
    let mut r = Reader::new(p);
    let mut next = |max: usize| -> Option<String> {
        let n = r.u16()? as usize;
        let s = String::from_utf8_lossy(r.take(n)?).to_string();
        Some(s.chars().map(|c| if c.is_control() && c != '\n' { ' ' } else { c }).take(max).collect())
    };
    let (app, title, text) = (next(30)?, next(60)?, next(250)?);
    let head = match (app.trim(), title.trim()) {
        ("", "") => "Phone".to_string(),
        (a, "") => a.to_string(),
        ("", t) => t.to_string(),
        (a, t) if a == t => a.to_string(),
        (a, t) => format!("{a}: {t}"),
    };
    // Windows drops a notification without text.
    let text = if text.trim().is_empty() { "New notification".to_string() } else { text.trim().to_string() };
    Some((head, text))
}

/// What the sign-in screen receiver answers. Everything else is ignored there.
fn signin_allowed(ty: u8) -> bool {
    matches!(
        ty,
        proto::PING
            | proto::BYE
            | proto::MOVE
            | proto::BUTTON
            | proto::SCROLL
            | proto::KEY
            | proto::TEXT
            | proto::COMBO
            | proto::SYSTEM
            | proto::UNLOCK_RESPONSE
            | proto::INPUT
    )
}

pub(crate) fn json_str(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if c.is_control() => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn pair_reply_json(pc_name: &str, relay_info: Option<(&str, &str)>) -> String {
    match relay_info {
        Some((rid, rurl)) => format!(
            r#"{{"name":{},"relayId":{},"relayUrl":{}}}"#,
            json_str(pc_name),
            json_str(rid),
            json_str(rurl),
        ),
        None => format!(r#"{{"name":{}}}"#, json_str(pc_name)),
    }
}

/// header(id) | seal(type, seq, payload): a sealed UDP reply.
fn sealed_packet(c: &Cipher, token: u64, ty: u8, seq: u32, payload: &[u8]) -> Vec<u8> {
    let mut plain = Vec::with_capacity(5 + payload.len());
    plain.push(ty);
    plain.extend_from_slice(&seq.to_le_bytes());
    plain.extend_from_slice(payload);
    let mut out = proto::sealed_header(token);
    let sealed = c.seal(&out, &plain);
    out.extend_from_slice(&sealed);
    out
}

/// Binds the UDP port, retrying for `patience`: right after sign-in the sign-in screen
/// receiver may still be letting go of it.
fn bind(patience: Duration) -> std::io::Result<UdpSocket> {
    let start = Instant::now();
    loop {
        match UdpSocket::bind(("0.0.0.0", proto::port())) {
            Ok(s) => return Ok(s),
            Err(e) if start.elapsed() >= patience => return Err(e),
            Err(_) => std::thread::sleep(Duration::from_millis(500)),
        }
    }
}

/// Sign-in screen receiver (SYSTEM, nobody signed in). Returns only if the port can't be bound.
pub fn run_signin(cfg: crate::config::Config) {
    let shared = Arc::new(Mutex::new(Shared {
        cfg,
        connected: Vec::new(),
        gamepad_ok: false,
        error: None,
        balloons: Vec::new(),
        phone_notes: Vec::new(),
        recent_notes: Vec::new(),
        revoke_all: false,
        outbox: Vec::new(),
        last_received: None,
        qr: None,
        qr_paired: false,
        update_hint: None,
        phone_info: None,
        phone_media: None,
        phone_cmds: Vec::new(),
        phone_type_q: Vec::new(),
        disconnect_req: false,
    }));
    run_mode(shared, true);
}

pub fn run(shared: Arc<Mutex<Shared>>) {
    run_mode(shared, false);
}

fn run_mode(shared: Arc<Mutex<Shared>>, signin: bool) {
    // COM for the volume / now-playing queries answered on this thread.
    unsafe {
        let _ = windows::Win32::System::Com::CoInitializeEx(None, windows::Win32::System::Com::COINIT_MULTITHREADED);
    }
    // A game using every core must not make the pointer wait. This thread only passes packets on.
    unsafe {
        use windows_sys::Win32::System::Threading::{GetCurrentThread, SetThreadPriority, THREAD_PRIORITY_HIGHEST};
        SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_HIGHEST);
    }
    let patience = Duration::from_secs(if signin { 3 } else { 20 });
    let sock = match bind(patience) {
        Ok(s) => s,
        Err(e) => {
            shared.lock().unwrap().error = Some(format!(
                "Can't listen on UDP port {} ({e}).\nAnother copy of Pair Up or another app may be using it.",
                proto::PORT
            ));
            notify_ui(NOTIFY_REFRESH);
            return;
        }
    };
    let _ = sock.set_read_timeout(Some(TICK_IDLE));
    let pc_name = std::env::var("COMPUTERNAME").unwrap_or_else(|_| "My PC".into());
    let (relay_tx, relay_rx) = mpsc::channel();
    let relay_handle = if !signin {
        Some(crate::relay::start(shared.clone(), relay_tx))
    } else {
        None
    };
    let (side_tx, side_rx) = mpsc::channel();
    let mut srv = Server {
        sock,
        shared,
        sessions: HashMap::new(),
        ciphers: HashMap::new(),
        pending: HashMap::new(),
        pads: Pads::new(),
        touch: crate::touch::Touch::new(),
        // legacy unlock_cache removed
        worker: crate::worker::Worker::start(),
        direct: Default::default(),
        side_tx,
        side_rx,
        air: HashSet::new(),
        mac: crate::tray::primary_mac(),
        pin_fails: 0,
        locked_until: None,
        pc_name,
        signin,
        relay: relay_handle,
    };
    if !signin {
        let ok = srv.pads.available();
        srv.shared.lock().unwrap().gamepad_ok = ok;
        let challenge_tx = srv.side_tx.clone();
        crate::unlock_credprov::spawn_pipe_server(move |token, session_id, nonce| {
            let sent = challenge_tx.send(Side::Challenge { token, session_id, nonce }).is_ok();
            if sent {
                wake();
            }
            sent
        });
        notify_ui(NOTIFY_REFRESH);
    }

    let mut buf = [0u8; 4096];
    let mut last_house = Instant::now();
    let mut tick = TICK_IDLE;
    loop {
        let want = if srv.pads.any() { TICK_PAD } else { TICK_IDLE };
        if want != tick {
            tick = want;
            let _ = srv.sock.set_read_timeout(Some(tick));
        }
        if let Ok((n, addr)) = srv.sock.recv_from(&mut buf) {
            if !srv.direct.stun(&buf[..n], addr) {
                srv.handle(&buf[..n], Peer::Udp(addr));
            }
        }
        while let Ok(side) = srv.side_rx.try_recv() {
            match side {
                // Over IPv6 only paired phones: pairing and searching stay at home.
                Side::Packet(addr, data) if data.get(3) == Some(&proto::SEALED) => srv.handle(&data, Peer::Udp(addr)),
                Side::Packet(..) => {}
                Side::Answer { token, peer, ty, seq, body } => srv.reply(token, peer, ty, seq, &body),
                Side::Challenge { token, session_id, nonce } => {
                    if let Some(peer) = srv.sessions.get(&token).map(|s| s.peer) {
                        let mut body = Vec::with_capacity(8 + 4 + nonce.len());
                        body.extend_from_slice(&session_id.to_le_bytes());
                        body.extend_from_slice(&(crate::unlock_key::CHALLENGE_TTL.as_millis() as u32).to_le_bytes());
                        body.extend_from_slice(&nonce);
                        srv.reply(token, peer, proto::UNLOCK_CHALLENGE, 0, &body);
                    }
                }
            }
        }
        while let Ok(pkt) = relay_rx.try_recv() {
            srv.handle(&pkt.data, Peer::Relay(pkt.slot));
        }
        if last_house.elapsed() >= Duration::from_millis(250) {
            last_house = Instant::now();
            crate::unlock::note_session_unlocked(crate::unlock::session_locked(crate::unlock::own_session()));
            srv.housekeeping();
        }
        srv.push_rumble();
    }
}

impl Server {
    fn send(&self, data: &[u8], peer: Peer) {
        match peer {
            Peer::Udp(addr) if addr.is_ipv6() => self.direct.send_v6(data, addr),
            Peer::Udp(addr) => { let _ = self.sock.send_to(data, addr); }
            Peer::Relay(slot) => {
                if let Some(ref r) = self.relay {
                    r.send_udp(slot, data);
                }
            }
        }
    }

    fn cipher(&mut self, token: u64) -> Option<Cipher> {
        if let Some(c) = self.ciphers.get(&token) {
            return Some(c.clone());
        }
        let key = self.shared.lock().unwrap().cfg.device(token)?.key;
        let c = Cipher::new(&key);
        self.ciphers.insert(token, c.clone());
        Some(c)
    }

    /// Sends a sealed reply: header(id) | seal(type, seq, payload).
    fn reply(&mut self, token: u64, peer: Peer, ty: u8, seq: u32, payload: &[u8]) {
        let Some(c) = self.cipher(token) else { return };
        let out = sealed_packet(&c, token, ty, seq, payload);
        self.send(&out, peer);
    }

    fn publish_sessions(&self) {
        // Phones on a USB cable (tethering) are marked, so the user can see which link is used.
        let usb = crate::tray::usb_subnets();
        let mut names: Vec<String> = self
            .sessions
            .values()
            .map(|s| match s.peer {
                Peer::Udp(addr) => match addr.ip() {
                    std::net::IpAddr::V4(ip) if crate::tray::in_subnets(ip, &usb) => format!("{} (USB)", s.name),
                    ip if crate::direct::is_public(ip) && self.direct.used => format!("{} (Internet)", s.name),
                    _ => s.name.clone(),
                },
                Peer::Relay(_) => format!("{} (Internet)", s.name),
            })
            .collect();
        names.sort();
        let mut sh = self.shared.lock().unwrap();
        if sh.connected != names {
            sh.connected = names;
            drop(sh);
            notify_ui(NOTIFY_REFRESH);
        }
    }

    /// Forwards games' gamepad rumble to the phones playing (within one 20 ms loop turn).
    fn push_rumble(&mut self) {
        for (token, large, small) in self.pads.due_rumble() {
            if let Some(peer) = self.sessions.get(&token).map(|s| s.peer) {
                self.reply(token, peer, proto::RUMBLE, 0, &[large, small]);
            }
        }
    }

    fn drop_session(&mut self, token: u64) {
        if let Some(mut s) = self.sessions.remove(&token) {
            s.release_all();
        }
        self.pads.remove(token);
        self.set_air(token, false);
    }

    fn set_air(&mut self, token: u64, on: bool) {
        let before = self.air.is_empty();
        if on { self.air.insert(token) } else { self.air.remove(&token) };
        if self.air.is_empty() != before {
            self.worker.give(Job::BigCursor(before));
        }
    }

    fn housekeeping(&mut self) {
        self.touch.watchdog();
        self.pending.retain(|_, (_, t)| t.elapsed() < Duration::from_secs(60));
        let mut changed = false;
        // Phones that were forgotten from the tray menu lose access right away.
        let revoked = std::mem::take(&mut self.shared.lock().unwrap().revoke_all);
        if revoked {
            self.ciphers.clear();
            let tokens: Vec<u64> = self.sessions.keys().copied().collect();
            for t in tokens {
                self.drop_session(t);
            }
            changed = true;
        }
        let stale: Vec<u64> = self
            .sessions
            .iter()
            .filter(|(_, s)| s.last_seen.elapsed() > SESSION_TIMEOUT)
            .map(|(t, _)| *t)
            .collect();
        for t in stale {
            self.drop_session(t);
            changed = true;
        }
        let idle_pads: Vec<u64> = self
            .sessions
            .iter_mut()
            .filter(|(_, s)| s.pad_last.is_some_and(|t| t.elapsed() > PAD_TIMEOUT))
            .map(|(t, s)| {
                s.pad_last = None;
                *t
            })
            .collect();
        for t in idle_pads {
            self.pads.neutral(t);
        }
        let (hint, cmds, type_q, want_disconnect) = {
            let mut sh = self.shared.lock().unwrap();
            let d = sh.disconnect_req;
            sh.disconnect_req = false;
            (sh.update_hint.clone(), std::mem::take(&mut sh.phone_cmds), std::mem::take(&mut sh.phone_type_q), d)
        };
        if want_disconnect {
            let tokens: Vec<(u64, Peer)> = self.sessions.iter().map(|(&t, s)| (t, s.peer)).collect();
            for (token, peer) in tokens {
                self.reply(token, peer, proto::BYE, 0, &[]);
                self.drop_session(token);
            }
            changed = true;
            let mut sh = self.shared.lock().unwrap();
            sh.phone_info = None;
            sh.phone_media = None;
            sh.phone_cmds.clear();
            sh.phone_type_q.clear();
        }
        if let Some(ver) = hint {
            let to_hint: Vec<(u64, Peer)> = self
                .sessions
                .iter_mut()
                .filter(|(_, s)| s.hinted_version.as_deref() != Some(ver.as_str()))
                .map(|(&t, s)| {
                    s.hinted_version = Some(ver.clone());
                    (t, s.peer)
                })
                .collect();
            for (token, peer) in to_hint {
                self.reply(token, peer, proto::UPDATE_HINT, 0, ver.as_bytes());
            }
        }
        if !cmds.is_empty() || !type_q.is_empty() {
            if let Some((&token, s)) = self.sessions.iter().next() {
                let peer = s.peer;
                for (cmd, val) in cmds {
                    self.reply(token, peer, proto::PHONE_CMD, 0, &[cmd, val]);
                }
                for (kind, data) in type_q {
                    let mut buf = Vec::with_capacity(1 + data.len());
                    buf.push(kind);
                    buf.extend_from_slice(&data);
                    self.reply(token, peer, proto::PHONE_TYPE, 0, &buf);
                }
            }
        }
        if changed {
            self.publish_sessions();
        }
    }

    fn handle(&mut self, p: &[u8], peer: Peer) {
        if p.len() < 4 || &p[0..2] != proto::MAGIC || p[2] != proto::VERSION {
            return;
        }
        // A direct way over the internet also lets others through some routers. They get no answer.
        if p[3] != proto::SEALED && self.direct.used && matches!(peer, Peer::Udp(a) if crate::direct::is_public(a.ip())) {
            return;
        }
        match p[3] {
            proto::DISCOVER => {
                let mut out = proto::open_header(proto::DISCOVER_REPLY);
                out.extend_from_slice(self.pc_name.as_bytes());
                self.send(&out, peer);
            }
            // Nobody can pair on the sign-in screen (the PIN belongs to a signed-in user).
            proto::PAIR_HELLO if self.signin => {}
            proto::PAIR if self.signin => {
                let mut out = proto::open_header(proto::PAIR_REPLY);
                out.push(proto::PAIR_LOCKED);
                self.send(&out, peer);
            }
            proto::PAIR_HELLO => {
                let Some(phone_pub) = p.get(4..4 + PUBKEY_LEN) else { return };
                if self.pending.len() > 32 {
                    self.pending.clear(); // flood guard
                }
                let eph = Ephemeral::new();
                let mut out = proto::open_header(proto::PAIR_HELLO_REPLY);
                out.extend_from_slice(&eph.public_bytes());
                self.pending.insert(phone_pub.to_vec(), (eph, Instant::now()));
                self.send(&out, peer);
            }
            proto::PAIR => self.pair(p, peer),
            proto::SEALED if p.len() >= proto::SEALED_HEADER + 28 => {
                let token = u64::from_le_bytes(p[4..12].try_into().unwrap());
                let plain = self.cipher(token).and_then(|c| c.open(&p[..proto::SEALED_HEADER], &p[proto::SEALED_HEADER..]));
                let Some(plain) = plain else {
                    // Unknown id (forgotten on the PC) or not sealed with its key: tell the phone.
                    if self.sessions.contains_key(&token) {
                        self.drop_session(token);
                        self.publish_sessions();
                    }
                    let mut out = proto::open_header(proto::UNAUTHORIZED);
                    out.extend_from_slice(&token.to_le_bytes());
                    self.send(&out, peer);
                    return;
                };
                if plain.len() >= 5 {
                    let ty = plain[0];
                    let seq = u32::from_le_bytes(plain[1..5].try_into().unwrap());
                    self.authed(token, ty, seq, &plain[5..], peer);
                }
            }
            _ => {}
        }
    }

    fn pair(&mut self, p: &[u8], peer: Peer) {
        let header = proto::open_header(proto::PAIR_REPLY);
        let plain_reply = |srv: &Server, status: u8| {
            let mut out = header.clone();
            out.push(status);
            srv.send(&out, peer);
        };
        if self.locked_until.is_some_and(|t| Instant::now() < t) {
            return plain_reply(self, proto::PAIR_LOCKED);
        }
        let Some(phone_pub) = p.get(4..4 + PUBKEY_LEN) else { return };
        let Some((eph, _)) = self.pending.remove(phone_pub) else {
            return plain_reply(self, proto::PAIR_EXPIRED);
        };
        let Some(key) = eph.shared_key(phone_pub) else { return };
        let cipher = Cipher::new(&key);
        let Some(plain) = cipher.open(&p[..4], &p[4 + PUBKEY_LEN..]) else { return };

        let mut r = Reader::new(&plain);
        let kind = r.u8().unwrap_or(0);
        let len = r.u8().unwrap_or(0) as usize;
        let secret = r.take(len).map(|b| String::from_utf8_lossy(b).to_string()).unwrap_or_default();
        let old_token = r.u64().unwrap_or(0);
        let name: String = String::from_utf8_lossy(r.rest()).chars().filter(|c| !c.is_control()).take(40).collect();
        let name = if name.trim().is_empty() { "Phone".to_string() } else { name.trim().to_string() };

        let mut sh = self.shared.lock().unwrap();
        let ok = match kind {
            // QR codes are single-use and expire after 10 minutes.
            1 => match sh.qr.take() {
                Some((code, made)) if code == secret && made.elapsed() < Duration::from_secs(600) => true,
                other => {
                    sh.qr = other;
                    false
                }
            },
            // An empty PIN (the sign-in receiver has none) never matches.
            _ => !sh.cfg.pin.is_empty() && secret == sh.cfg.pin,
        };
        if !ok {
            drop(sh);
            self.pin_fails += 1;
            if self.pin_fails >= MAX_PIN_FAILS {
                self.pin_fails = 0;
                self.locked_until = Some(Instant::now() + LOCKOUT);
                return plain_reply(self, proto::PAIR_LOCKED);
            }
            return plain_reply(self, proto::PAIR_WRONG_PIN);
        }
        self.pin_fails = 0;
        let token = crate::config::random_u64();
        let norm_name = crate::config::normalize_device_name(&name);
        // Replace any prior entry for this phone (by old_token or normalized name) so re-pairing
        // never creates duplicate entries in config.txt or the Pair Phone list.
        let mut removed_tokens = Vec::new();
        sh.cfg.devices.retain(|d| {
            let dup = (old_token != 0 && d.token == old_token)
                || crate::config::normalize_device_name(&d.name) == norm_name;
            if dup {
                removed_tokens.push(d.token);
            }
            !dup
        });
        for t in removed_tokens {
            self.ciphers.remove(&t);
        }
        let relay_info = if sh.cfg.relay_enabled && !sh.cfg.relay_url.is_empty() && !sh.cfg.relay_id.is_empty() {
            Some((sh.cfg.relay_id.clone(), crate::config::normalize_relay_url(&sh.cfg.relay_url)))
        } else {
            None
        };
        sh.cfg.devices.push(crate::config::Device { token, key, name: name.clone() });
        sh.cfg.save();
        sh.qr_paired = true;
        sh.balloons.push((format!("{name} is paired"), "Encrypted. It reconnects automatically from now on.".into()));
        drop(sh);
        notify_ui(NOTIFY_REFRESH);

        let mut out = header.clone();
        out.push(proto::PAIR_OK);
        let mut body = token.to_le_bytes().to_vec();
        let reply_json = pair_reply_json(
            &self.pc_name,
            relay_info.as_ref().map(|(id, url)| (id.as_str(), url.as_str())),
        );
        body.extend_from_slice(reply_json.as_bytes());
        let sealed = cipher.seal(&out, &body);
        out.extend_from_slice(&sealed);
        self.send(&out, peer);
    }

    /// One click, key or text. `seq` = came in a packet of its own, which may be late ([Ordered]
    /// events are in order already).
    fn event(&mut self, token: u64, ty: u8, seq: Option<u32>, data: &[u8]) {
        let mut r = Reader::new(data);
        let Some(s) = self.sessions.get_mut(&token) else { return };
        match ty {
            proto::BUTTON => {
                if let (Some(b), Some(action)) = (r.u8(), r.u8()) {
                    if seq.is_some_and(|n| !newer(&mut s.btn_seq, b, n)) {
                        return;
                    }
                    match action {
                        0 => {
                            s.held_buttons.remove(&b);
                            input::mouse_button(b, false);
                        }
                        1 => {
                            s.held_buttons.insert(b);
                            input::mouse_button(b, true);
                        }
                        _ => {
                            input::mouse_button(b, true);
                            input::mouse_button(b, false);
                        }
                    }
                }
            }
            proto::KEY => {
                if let (Some(vk), Some(action)) = (r.u16(), r.u8()) {
                    if seq.is_some_and(|n| !newer(&mut s.key_seq, vk, n)) {
                        return;
                    }
                    match action {
                        0 => {
                            s.held_keys.remove(&vk);
                            input::key_event(vk, false);
                        }
                        1 => {
                            s.held_keys.insert(vk);
                            input::key_event(vk, true);
                        }
                        _ => input::key_tap(vk),
                    }
                }
            }
            proto::TEXT => input::text(&String::from_utf8_lossy(r.rest())),
            proto::COMBO => {
                let n = r.u8().unwrap_or(0).min(8);
                let vks: Vec<u16> = (0..n).filter_map(|_| r.u16()).collect();
                input::combo(&vks);
            }
            _ => {}
        }
    }

    fn authed(&mut self, token: u64, ty: u8, seq: u32, payload: &[u8], peer: Peer) {
        let mut r = Reader::new(payload);
        let (name, power_allowed, files_waiting, files_allowed, camera_allowed, relay_info) = {
            let sh = self.shared.lock().unwrap();
            let Some(d) = sh.cfg.device(token) else { return };
            let r = if sh.cfg.relay_enabled && !sh.cfg.relay_url.is_empty() && !sh.cfg.relay_id.is_empty() {
                Some((sh.cfg.relay_id.clone(), sh.cfg.relay_url.clone()))
            } else {
                None
            };
            (d.name.clone(), sh.cfg.power_allowed, !sh.outbox.is_empty(), sh.cfg.files_allowed, sh.cfg.camera_allowed, r)
        };

        let is_new = !self.sessions.contains_key(&token);
        let s = self.sessions.entry(token).or_insert_with(|| Session::new(name, peer));
        // The phone keeps the relay ready while it talks to this PC directly, and in between uses
        // both: rumble goes the direct way as long as there is one.
        let now = Instant::now();
        let straight = matches!(peer, Peer::Udp(_));
        if straight {
            s.straight = Some(now);
        }
        let other_way = straight != matches!(s.peer, Peer::Udp(_));
        let moved = other_way && (straight || s.straight.is_none_or(|t| now - t > Duration::from_millis(1500)));
        if moved || !other_way {
            s.peer = peer;
        }
        s.last_seen = now;
        if is_new || moved {
            self.publish_sessions();
        }

        if proto::is_reliable(ty) {
            self.reply(token, peer, proto::ACK, seq, &[]);
            if !self.sessions.get_mut(&token).unwrap().first_time(seq) {
                return;
            }
        }
        if self.signin && !signin_allowed(ty) {
            return;
        }
        match ty {
            proto::PING if self.signin => {
                let t = r.u32().unwrap_or(0);
                let asks = r.u8().unwrap_or(0) & proto::PING_FEATURES != 0;
                let mut caps = proto::CAP_SIGNIN;
                if power_allowed {
                    caps |= proto::CAP_POWER;
                }
                if crate::unlock::signin_gate_ok() {
                    caps |= proto::CAP_UNLOCK;
                }
                let mut out = t.to_le_bytes().to_vec();
                out.push(caps);
                out.push(0); // no controller here
                out.extend_from_slice(&self.mac.unwrap_or([0; 6]));
                if asks {
                    out.extend_from_slice(&[0, 0, proto::FEAT_INPUT | proto::FEAT_LOCKED]);
                }
                self.reply(token, peer, proto::PONG, seq, &out);
            }
            proto::PING => {
                let t = r.u32().unwrap_or(0);
                let flags = r.u8().unwrap_or(0);
                self.set_air(token, flags & proto::PING_AIR != 0);
                let mut caps = 0;
                if self.pads.available() {
                    caps |= proto::CAP_GAMEPAD;
                }
                if power_allowed {
                    caps |= proto::CAP_POWER;
                }
                if crate::unlock::signin_gate_ok() {
                    caps |= proto::CAP_UNLOCK;
                }
                if files_waiting {
                    caps |= proto::CAP_FILES_WAITING;
                }
                if files_allowed {
                    caps |= proto::CAP_FILE_BROWSE;
                }
                if camera_allowed {
                    caps |= proto::CAP_CAMERA;
                }
                // Ending tasks shares the power-controls switch.
                if power_allowed {
                    caps |= proto::CAP_TASKS;
                }
                if crate::lockclient::installed() && crate::unlock::service_pid() != 0 {
                    caps |= proto::CAP_UNLOCK;
                }
                let gp = caps & proto::CAP_GAMEPAD != 0;
                {
                    let mut sh = self.shared.lock().unwrap();
                    if sh.gamepad_ok != gp {
                        sh.gamepad_ok = gp;
                        drop(sh);
                        notify_ui(NOTIFY_REFRESH);
                    }
                }
                let mut out = t.to_le_bytes().to_vec();
                out.push(caps);
                // Player number of this phone's controller (1-4), 0 = none, 5 = all 4 slots taken.
                out.push(self.pads.player(token));
                // Trailing 6-byte LAN MAC so the phone can send Wake-on-LAN packets while the
                // PC is off. Older phones ignore bytes past the player number.
                out.extend_from_slice(&self.mac.unwrap_or([0; 6]));
                let mut features = proto::FEAT_INPUT;
                if crate::lockclient::locked() {
                    features |= proto::FEAT_LOCKED;
                }
                let relay_info = relay_info.filter(|(i, u)| i.len() <= 255 && u.len() <= 255);
                if let Some((rid, rurl)) = &relay_info {
                    features |= proto::FEAT_DIRECT;
                    out.push(rid.len() as u8);
                    out.extend_from_slice(rid.as_bytes());
                    out.push(rurl.len() as u8);
                    out.extend_from_slice(rurl.as_bytes());
                }
                if flags & proto::PING_FEATURES != 0 {
                    if relay_info.is_none() {
                        out.extend_from_slice(&[0, 0]);
                    }
                    out.push(features);
                }
                self.reply(token, peer, proto::PONG, seq, &out);
            }
            proto::BYE => {
                self.drop_session(token);
                self.publish_sessions();
            }
            proto::INPUT => {
                let s = self.sessions.get_mut(&token).unwrap();
                let Some((steps, ack)) = s.ordered.accept(seq, payload) else { return };
                if let Some(a) = ack {
                    self.reply(token, peer, proto::INPUT_ACK, seq, &a);
                }
                for step in steps {
                    match step {
                        Step::Move(x, y) => input::mouse_move_far(x, y),
                        Step::Scroll(v, h) => input::scroll_far(v, h),
                        Step::Abs(x, y) => input::move_to(x, y),
                        Step::Event(ty, data) => self.event(token, ty, None, &data),
                    }
                }
            }
            proto::DIRECT if relay_info.is_some() => {
                let tx = self.side_tx.clone();
                let mine = self.direct.candidates(&self.sock, move |from, data| {
                    let _ = tx.send(Side::Packet(from, data.to_vec()));
                    wake();
                });
                let list = crate::direct::encode(&mine);
                self.reply(token, peer, proto::DIRECT_REPLY, seq, &list);
                // Straight to the phone too: opens the way through this side's router.
                for to in crate::direct::decode(payload) {
                    self.reply(token, Peer::Udp(to), proto::DIRECT_REPLY, seq, &list);
                }
            }
            proto::MOVE => {
                if let (Some(dx), Some(dy)) = (r.i16(), r.i16()) {
                    input::mouse_move(dx, dy);
                }
            }
            proto::TOUCH => {
                let s = self.sessions.get_mut(&token).unwrap();
                // Fingers must never jump back to an older state (UDP can reorder).
                if s.touch_seq.is_some_and(|last| (seq.wrapping_sub(last) as i32) <= 0) {
                    return;
                }
                s.touch_seq = Some(seq);
                let n = r.u8().unwrap_or(0).min(10);
                let pts: Vec<(u8, u16, u16)> = (0..n).filter_map(|_| Some((r.u8()?, r.u16()?, r.u16()?))).collect();
                self.touch.apply(&pts);
            }
            proto::ABS_MOVE => {
                let s = self.sessions.get_mut(&token).unwrap();
                // Drop out-of-order UDP packets so the cursor never snaps backward.
                if s.abs_seq.is_some_and(|last| (seq.wrapping_sub(last) as i32) <= 0) {
                    return;
                }
                s.abs_seq = Some(seq);
                if let (Some(x), Some(y)) = (r.u16(), r.u16()) {
                    input::move_to(x, y);
                }
            }
            proto::LASER => {
                let s = self.sessions.get_mut(&token).unwrap();
                if s.laser_seq.is_some_and(|last| (seq.wrapping_sub(last) as i32) <= 0) {
                    return;
                }
                s.laser_seq = Some(seq);
                if let Some(spot) = crate::laser::parse(payload) {
                    crate::laser::update(spot);
                }
            }
            proto::PHONE_INFO => {
                if let Some(info) = proto::PhoneInfo::parse(payload) {
                    self.shared.lock().unwrap().phone_info = Some(info);
                    notify_ui(NOTIFY_REFRESH);
                }
            }
            proto::PHONE_MEDIA => {
                if let Some(pm) = proto::PhoneMedia::parse(payload) {
                    self.shared.lock().unwrap().phone_media = Some(pm);
                    notify_ui(NOTIFY_REFRESH);
                }
            }
            proto::NOTIFY => {
                if let Some(note) = parse_note(payload) {
                    let mut sh = self.shared.lock().unwrap();
                    if sh.cfg.notify_allowed {
                        sh.recent_notes.insert(0, note.clone());
                        if sh.recent_notes.len() > 30 {
                            sh.recent_notes.truncate(30);
                        }
                        // The tray empties this at once; the limit only stops a flood.
                        if sh.phone_notes.len() < 8 {
                            sh.phone_notes.push(note);
                        }
                        drop(sh);
                        notify_ui(NOTIFY_REFRESH);
                    }
                }
            }
            proto::MEDIA_INFO | proto::STATS => {
                let tx = self.side_tx.clone();
                self.worker.give(Job::Ask(ty, Box::new(move |ty, body| {
                    let _ = tx.send(Side::Answer { token, peer, ty, seq, body });
                    wake();
                })));
            }
            proto::SET_VOLUME => {
                if let Some(v) = r.u8() {
                    self.worker.give(Job::Volume(v));
                }
            }
            proto::SCROLL => {
                if let (Some(v), Some(h)) = (r.i16(), r.i16()) {
                    input::scroll(v, h);
                }
            }
            proto::BUTTON | proto::KEY | proto::TEXT | proto::COMBO => self.event(token, ty, Some(seq), payload),
            proto::GAMEPAD => {
                let s = self.sessions.get_mut(&token).unwrap();
                if s.pad_seq.is_some_and(|last| (seq.wrapping_sub(last) as i32) <= 0) {
                    return;
                }
                s.pad_seq = Some(seq);
                s.pad_last = Some(Instant::now());
                let vals = (r.u16(), r.u8(), r.u8(), r.i16(), r.i16(), r.i16(), r.i16());
                if let (Some(b), Some(lt), Some(rt), Some(lx), Some(ly), Some(rx), Some(ry)) = vals {
                    self.pads.update(token, gamepad::state(b, lt, rt, lx, ly, rx, ry));
                }
            }
            proto::GAMEPAD_OFF => {
                self.pads.remove(token);
                let s = self.sessions.get_mut(&token).unwrap();
                s.pad_last = None;
                s.pad_seq = None;
            }
            // Sign-in screen: sleep, shut down, restart and cancel only (lock, sign out and
            // display off mean nothing there).
            proto::SYSTEM if self.signin => {
                if let Some(a @ 2..=5) = r.u8() {
                    input::system(a, power_allowed);
                }
            }
            proto::SYSTEM => {
                if let Some(a) = r.u8() {
                    if input::system(a, power_allowed) {
                        notify_ui(NOTIFY_DISPLAY_OFF);
                    }
                }
            }
            proto::UNLOCK_ENROLL => {
                let local_ok = match peer {
                    Peer::Udp(addr) => crate::unlock::is_local_ip(addr.ip()),
                    Peer::Relay(_) => false,
                };
                if !local_ok {
                    self.reply(token, peer, proto::UNLOCK_ENROLL_REPLY, seq, &[crate::unlock_key::ENROLL_NOT_LOCAL]);
                    return;
                }
                if payload.len() < crate::unlock_key::PUBKEY_SEC1_LEN {
                    self.reply(token, peer, proto::UNLOCK_ENROLL_REPLY, seq, &[crate::unlock_key::ENROLL_FAILED]);
                    return;
                }
                let pk = &payload[..crate::unlock_key::PUBKEY_SEC1_LEN];
                let label = std::str::from_utf8(&payload[crate::unlock_key::PUBKEY_SEC1_LEN..]).unwrap_or("");
                let status = crate::unlock_key::enroll_key(token, pk, label);
                self.reply(token, peer, proto::UNLOCK_ENROLL_REPLY, seq, &[status]);
            }
            proto::UNLOCK_RESPONSE => {
                let local_ok = match peer {
                    Peer::Udp(addr) => crate::unlock::is_local_ip(addr.ip()),
                    Peer::Relay(_) => false,
                };
                if !local_ok || payload.len() < 10 {
                    return;
                }
                let session_id = u64::from_le_bytes(payload[0..8].try_into().unwrap_or([0; 8]));
                let status = payload[8];
                let sig_len = payload[9] as usize;
                if payload.len() < 10 + sig_len {
                    return;
                }
                let sig = &payload[10..10 + sig_len];
                let _ = crate::unlock_key::handle_response(token, session_id, status, sig);
            }
            proto::UNLOCK_REMOVE => {
                crate::unlock_key::remove_key(token);
                self.reply(token, peer, proto::ACK, seq, &[]);
            }
            _ => {}
        }
    }
}

#[cfg(test)]
mod note_tests {
    use super::parse_note;

    fn note(parts: [&str; 3]) -> Vec<u8> {
        parts.iter().flat_map(|s| [&(s.len() as u16).to_le_bytes()[..], s.as_bytes()].concat()).collect()
    }

    #[test]
    fn notes() {
        assert_eq!(parse_note(&note(["Chat", "Sam", "hi"])).unwrap(), ("Chat: Sam".into(), "hi".into()));
        assert_eq!(parse_note(&note(["Chat", "", ""])).unwrap(), ("Chat".into(), "New notification".into()));
        assert!(parse_note(&note(["Chat", "Sam", "hi"])[..9]).is_none());
    }
}

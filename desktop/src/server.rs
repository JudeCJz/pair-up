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
use crate::proto::{self, Reader};
use crate::{notify_ui, Shared, NOTIFY_DISPLAY_OFF, NOTIFY_REFRESH};
use std::collections::{HashMap, HashSet, VecDeque};
use std::net::{SocketAddr, UdpSocket};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const SESSION_TIMEOUT: Duration = Duration::from_secs(5);
const PAD_TIMEOUT: Duration = Duration::from_secs(1);
const MAX_PIN_FAILS: u32 = 5;
const LOCKOUT: Duration = Duration::from_secs(60);
const PUBKEY_LEN: usize = 65;

struct Session {
    name: String,
    addr: SocketAddr,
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
    fn new(name: String, addr: SocketAddr) -> Session {
        Session {
            name,
            addr,
            last_seen: Instant::now(),
            held_keys: HashSet::new(),
            held_buttons: HashSet::new(),
            recent: VecDeque::new(),
            pad_seq: None,
            pad_last: None,
            key_seq: HashMap::new(),
            btn_seq: HashMap::new(),
            touch_seq: None,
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

struct Server {
    sock: UdpSocket,
    shared: Arc<Mutex<Shared>>,
    sessions: HashMap<u64, Session>,
    ciphers: HashMap<u64, Cipher>,
    /// Pairing in progress: phone public key → our one-time key.
    pending: HashMap<Vec<u8>, (Ephemeral, Instant)>,
    pads: Pads,
    touch: crate::touch::Touch,
    stats: crate::stats::Stats,
    mac: Option<[u8; 6]>,
    pin_fails: u32,
    locked_until: Option<Instant>,
    pc_name: String,
    /// UNLOCK resends are answered from here instead of typing the secret again.
    unlocks: Arc<Mutex<crate::lockclient::UnlockCache>>,
    /// v1.4.1 sign-in screen receiver (see unlock.rs): no pairing, input + Unlock + power only.
    signin: bool,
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
            | proto::UNLOCK
            | proto::SYSTEM
    )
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
        match UdpSocket::bind(("0.0.0.0", proto::PORT)) {
            Ok(s) => return Ok(s),
            Err(e) if start.elapsed() >= patience => return Err(e),
            Err(_) => std::thread::sleep(Duration::from_millis(500)),
        }
    }
}

/// v1.4.1: the sign-in screen receiver (SYSTEM, nobody signed in). Returns only if the port
/// can't be bound.
pub fn run_signin(cfg: crate::config::Config) {
    let shared = Arc::new(Mutex::new(Shared {
        cfg,
        connected: Vec::new(),
        gamepad_ok: false,
        error: None,
        balloons: Vec::new(),
        revoke_all: false,
        outbox: Vec::new(),
        last_received: None,
        qr: None,
        qr_paired: false,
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
    let patience = Duration::from_secs(if signin { 3 } else { 20 });
    let sock = match bind(patience) {
        Ok(s) => s,
        Err(e) => {
            shared.lock().unwrap().error = Some(format!(
                "Can't listen on UDP port {} ({e}).\nAnother copy of PC Remote or another app may be using it.",
                proto::PORT
            ));
            notify_ui(NOTIFY_REFRESH);
            return;
        }
    };
    let _ = sock.set_read_timeout(Some(Duration::from_millis(500)));
    let pc_name = std::env::var("COMPUTERNAME").unwrap_or_else(|_| "My PC".into());
    let mut srv = Server {
        sock,
        shared,
        sessions: HashMap::new(),
        ciphers: HashMap::new(),
        pending: HashMap::new(),
        pads: Pads::new(),
        touch: crate::touch::Touch::new(),
        stats: crate::stats::Stats::new(),
        mac: crate::tray::primary_mac(),
        pin_fails: 0,
        locked_until: None,
        pc_name,
        unlocks: Arc::new(Mutex::new(crate::lockclient::UnlockCache::default())),
        signin,
    };
    if !signin {
        let ok = srv.pads.available();
        srv.shared.lock().unwrap().gamepad_ok = ok;
        notify_ui(NOTIFY_REFRESH);
    }

    let mut buf = [0u8; 4096];
    let mut last_house = Instant::now();
    loop {
        if let Ok((n, addr)) = srv.sock.recv_from(&mut buf) {
            srv.handle(&buf[..n], addr);
        }
        if last_house.elapsed() >= Duration::from_millis(250) {
            last_house = Instant::now();
            srv.housekeeping();
        }
    }
}

impl Server {
    fn send(&self, data: &[u8], addr: SocketAddr) {
        let _ = self.sock.send_to(data, addr);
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
    fn reply(&mut self, token: u64, addr: SocketAddr, ty: u8, seq: u32, payload: &[u8]) {
        let Some(c) = self.cipher(token) else { return };
        let out = sealed_packet(&c, token, ty, seq, payload);
        self.send(&out, addr);
    }

    fn publish_sessions(&self) {
        // Phones on a USB cable (tethering) are marked, so the user can see which link is used.
        let usb = crate::tray::usb_subnets();
        let mut names: Vec<String> = self
            .sessions
            .values()
            .map(|s| match s.addr.ip() {
                std::net::IpAddr::V4(ip) if crate::tray::in_subnets(ip, &usb) => format!("{} (USB)", s.name),
                _ => s.name.clone(),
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

    fn drop_session(&mut self, token: u64) {
        if let Some(mut s) = self.sessions.remove(&token) {
            s.release_all();
        }
        self.pads.remove(token);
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
        if changed {
            self.publish_sessions();
        }
    }

    fn handle(&mut self, p: &[u8], addr: SocketAddr) {
        if p.len() < 4 || &p[0..2] != proto::MAGIC || p[2] != proto::VERSION {
            return;
        }
        match p[3] {
            proto::DISCOVER => {
                let mut out = proto::open_header(proto::DISCOVER_REPLY);
                out.extend_from_slice(self.pc_name.as_bytes());
                self.send(&out, addr);
            }
            // Nobody can pair on the sign-in screen (the PIN belongs to a signed-in user).
            proto::PAIR_HELLO if self.signin => {}
            proto::PAIR if self.signin => {
                let mut out = proto::open_header(proto::PAIR_REPLY);
                out.push(proto::PAIR_LOCKED);
                self.send(&out, addr);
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
                self.send(&out, addr);
            }
            proto::PAIR => self.pair(p, addr),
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
                    self.send(&out, addr);
                    return;
                };
                if plain.len() >= 5 {
                    let ty = plain[0];
                    let seq = u32::from_le_bytes(plain[1..5].try_into().unwrap());
                    self.authed(token, ty, seq, &plain[5..], addr);
                }
            }
            _ => {}
        }
    }

    /// UNLOCK: types the PIN / password on the lock screen via the service. Runs on its own
    /// thread (typing takes about a second) and answers UNLOCK_REPLY from there.
    fn unlock(&mut self, token: u64, seq: u32, secret: &[u8], addr: SocketAddr) {
        use crate::lockclient::Decision;
        let decision = self.unlocks.lock().unwrap().begin(token, seq);
        match decision {
            Decision::Cached(st) => self.reply(token, addr, proto::UNLOCK_REPLY, seq, &[st]),
            Decision::Ignore => {}
            Decision::Start => {
                let (Some(c), Ok(sock)) = (self.cipher(token), self.sock.try_clone()) else {
                    self.unlocks.lock().unwrap().finish(token, seq, crate::unlock::ST_FAILED);
                    return;
                };
                let cache = self.unlocks.clone();
                let mut secret = secret.to_vec();
                let spawned = std::thread::Builder::new().name("unlock".into()).spawn(move || {
                    let st = crate::lockclient::unlock(&secret);
                    crate::unlock::wipe(&mut secret);
                    cache.lock().unwrap().finish(token, seq, st);
                    let _ = sock.send_to(&sealed_packet(&c, token, proto::UNLOCK_REPLY, seq, &[st]), addr);
                });
                if spawned.is_err() {
                    self.unlocks.lock().unwrap().finish(token, seq, crate::unlock::ST_FAILED);
                }
            }
        }
    }

    fn pair(&mut self, p: &[u8], addr: SocketAddr) {
        let header = proto::open_header(proto::PAIR_REPLY);
        let plain_reply = |srv: &Server, status: u8| {
            let mut out = header.clone();
            out.push(status);
            srv.send(&out, addr);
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
        // Re-pairing the same phone replaces its old entry (matched by id, not name,
        // so two phones of the same model never unpair each other).
        if old_token != 0 {
            sh.cfg.devices.retain(|d| d.token != old_token);
            self.ciphers.remove(&old_token);
        }
        sh.cfg.devices.push(crate::config::Device { token, key, name: name.clone() });
        sh.cfg.save();
        sh.qr_paired = true;
        sh.balloons.push((format!("{name} is paired"), "Encrypted. It reconnects automatically from now on.".into()));
        drop(sh);
        notify_ui(NOTIFY_REFRESH);

        let mut out = header.clone();
        out.push(proto::PAIR_OK);
        let mut body = token.to_le_bytes().to_vec();
        body.extend_from_slice(self.pc_name.as_bytes());
        let sealed = cipher.seal(&out, &body);
        out.extend_from_slice(&sealed);
        self.send(&out, addr);
    }

    fn authed(&mut self, token: u64, ty: u8, seq: u32, payload: &[u8], addr: SocketAddr) {
        let mut r = Reader::new(payload);
        let (name, power_allowed, files_waiting, files_allowed, camera_allowed) = {
            let sh = self.shared.lock().unwrap();
            let Some(d) = sh.cfg.device(token) else { return };
            (d.name.clone(), sh.cfg.power_allowed, !sh.outbox.is_empty(), sh.cfg.files_allowed, sh.cfg.camera_allowed)
        };

        let is_new = !self.sessions.contains_key(&token);
        let s = self.sessions.entry(token).or_insert_with(|| Session::new(name, addr));
        s.addr = addr;
        s.last_seen = Instant::now();
        if is_new {
            self.publish_sessions();
        }

        if proto::is_reliable(ty) {
            self.reply(token, addr, proto::ACK, seq, &[]);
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
                let mut caps = proto::CAP_UNLOCK | proto::CAP_SIGNIN;
                if power_allowed {
                    caps |= proto::CAP_POWER;
                }
                let mut out = t.to_le_bytes().to_vec();
                out.push(caps);
                out.push(0); // no controller here
                out.extend_from_slice(&self.mac.unwrap_or([0; 6]));
                self.reply(token, addr, proto::PONG, seq, &out);
            }
            proto::PING => {
                let t = r.u32().unwrap_or(0);
                let mut caps = 0;
                if self.pads.available() {
                    caps |= proto::CAP_GAMEPAD;
                }
                if power_allowed {
                    caps |= proto::CAP_POWER;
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
                if crate::lockclient::installed() {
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
                self.reply(token, addr, proto::PONG, seq, &out);
            }
            proto::BYE => {
                self.drop_session(token);
                self.publish_sessions();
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
                if let (Some(x), Some(y)) = (r.u16(), r.u16()) {
                    input::move_to(x, y);
                }
            }
            proto::MEDIA_INFO => {
                let i = crate::media::info();
                let mut out = vec![i.volume, i.muted as u8, i.playing as u8];
                for s in [&i.title, &i.artist] {
                    let b: Vec<u8> = s.as_bytes().iter().copied().take(200).collect();
                    let b = String::from_utf8_lossy(&b).into_owned();
                    out.extend_from_slice(&(b.len() as u16).to_le_bytes());
                    out.extend_from_slice(b.as_bytes());
                }
                self.reply(token, addr, proto::MEDIA_INFO_REPLY, seq, &out);
            }
            proto::STATS => {
                let out = self.stats.sample().encode();
                self.reply(token, addr, proto::STATS_REPLY, seq, &out);
            }
            proto::SET_VOLUME => {
                if let Some(v) = r.u8() {
                    crate::media::set_volume(v);
                }
            }
            proto::SCROLL => {
                if let (Some(v), Some(h)) = (r.i16(), r.i16()) {
                    input::scroll(v, h);
                }
            }
            proto::BUTTON => {
                if let (Some(b), Some(action)) = (r.u8(), r.u8()) {
                    let s = self.sessions.get_mut(&token).unwrap();
                    if !newer(&mut s.btn_seq, b, seq) {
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
                    let s = self.sessions.get_mut(&token).unwrap();
                    if !newer(&mut s.key_seq, vk, seq) {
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
            proto::UNLOCK => self.unlock(token, seq, r.rest(), addr),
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
            _ => {}
        }
    }
}

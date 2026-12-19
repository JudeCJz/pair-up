//! UDP server: discovery, pairing, and turning packets into input.
//! Runs on its own thread; blocks in recv so it uses no CPU while idle.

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
    pads: Pads,
    touch: crate::touch::Touch,
    pin_fails: u32,
    locked_until: Option<Instant>,
    pc_name: String,
}

pub fn run(shared: Arc<Mutex<Shared>>) {
    // COM for the volume / now-playing queries answered on this thread.
    unsafe {
        let _ = windows::Win32::System::Com::CoInitializeEx(None, windows::Win32::System::Com::COINIT_MULTITHREADED);
    }
    let sock = match UdpSocket::bind(("0.0.0.0", proto::PORT)) {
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
        pads: Pads::new(),
        touch: crate::touch::Touch::new(),
        pin_fails: 0,
        locked_until: None,
        pc_name,
    };
    let ok = srv.pads.available();
    srv.shared.lock().unwrap().gamepad_ok = ok;
    notify_ui(NOTIFY_REFRESH);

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

    fn publish_sessions(&self) {
        let mut names: Vec<String> = self.sessions.values().map(|s| s.name.clone()).collect();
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
        let mut changed = false;
        // Phones that were forgotten from the tray menu lose access right away.
        let revoked = std::mem::take(&mut self.shared.lock().unwrap().revoke_all);
        if revoked {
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
            proto::PAIR => self.pair(&p[4..], addr),
            ty if p.len() >= proto::AUTH_HEADER => self.authed(ty, p, addr),
            _ => {}
        }
    }

    fn pair(&mut self, payload: &[u8], addr: SocketAddr) {
        let mut out = proto::open_header(proto::PAIR_REPLY);
        if self.locked_until.is_some_and(|t| Instant::now() < t) {
            out.push(proto::PAIR_LOCKED);
            self.send(&out, addr);
            return;
        }
        let pin = payload.get(0..4).map(|b| String::from_utf8_lossy(b).to_string()).unwrap_or_default();
        // Token this phone had before (0 if none): its old entry is replaced on re-pair.
        let old_token = payload
            .get(4..12)
            .map(|b| u64::from_le_bytes(b.try_into().unwrap()))
            .unwrap_or(0);
        let name: String = String::from_utf8_lossy(payload.get(12..).unwrap_or(&[]))
            .chars()
            .filter(|c| !c.is_control())
            .take(40)
            .collect();
        let name = if name.trim().is_empty() { "Phone".to_string() } else { name.trim().to_string() };

        let mut sh = self.shared.lock().unwrap();
        if pin != sh.cfg.pin {
            drop(sh);
            self.pin_fails += 1;
            if self.pin_fails >= MAX_PIN_FAILS {
                self.pin_fails = 0;
                self.locked_until = Some(Instant::now() + LOCKOUT);
                out.push(proto::PAIR_LOCKED);
            } else {
                out.push(proto::PAIR_WRONG_PIN);
            }
            self.send(&out, addr);
            return;
        }
        self.pin_fails = 0;
        let token = crate::config::random_u64();
        // Re-pairing the same phone replaces its old entry (matched by token, not name,
        // so two phones of the same model never unpair each other).
        if old_token != 0 {
            sh.cfg.devices.retain(|d| d.token != old_token);
        }
        sh.cfg.devices.push(crate::config::Device { token, name: name.clone() });
        sh.cfg.save();
        sh.balloons.push((format!("{name} is paired"), "It will reconnect automatically from now on.".into()));
        drop(sh);
        notify_ui(NOTIFY_REFRESH);

        out.push(proto::PAIR_OK);
        out.extend_from_slice(&token.to_le_bytes());
        out.extend_from_slice(self.pc_name.as_bytes());
        self.send(&out, addr);
    }

    fn authed(&mut self, ty: u8, p: &[u8], addr: SocketAddr) {
        let mut r = Reader::new(&p[4..]);
        let token = r.u64().unwrap();
        let seq = r.u32().unwrap();

        let (known, power_allowed, files_waiting) = {
            let sh = self.shared.lock().unwrap();
            (sh.cfg.device_name(token).map(str::to_string), sh.cfg.power_allowed, !sh.outbox.is_empty())
        };
        let Some(name) = known else {
            if self.sessions.contains_key(&token) {
                self.drop_session(token);
                self.publish_sessions();
            }
            self.send(&proto::auth_header(proto::UNAUTHORIZED, token, 0), addr);
            return;
        };

        let is_new = !self.sessions.contains_key(&token);
        let s = self.sessions.entry(token).or_insert_with(|| Session {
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
        });
        s.addr = addr;
        s.last_seen = Instant::now();
        if is_new {
            self.publish_sessions();
        }

        if proto::is_reliable(ty) {
            self.send(&proto::auth_header(proto::ACK, token, seq), addr);
            if !self.sessions.get_mut(&token).unwrap().first_time(seq) {
                return;
            }
        }

        match ty {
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
                let gp = caps & proto::CAP_GAMEPAD != 0;
                {
                    let mut sh = self.shared.lock().unwrap();
                    if sh.gamepad_ok != gp {
                        sh.gamepad_ok = gp;
                        drop(sh);
                        notify_ui(NOTIFY_REFRESH);
                    }
                }
                let mut out = proto::auth_header(proto::PONG, token, seq);
                out.extend_from_slice(&t.to_le_bytes());
                out.push(caps);
                self.send(&out, addr);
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
                let pts: Vec<(u8, u16, u16)> = (0..n)
                    .filter_map(|_| Some((r.u8()?, r.u16()?, r.u16()?)))
                    .collect();
                self.touch.apply(&pts);
            }
            proto::ABS_MOVE => {
                if let (Some(x), Some(y)) = (r.u16(), r.u16()) {
                    input::move_to(x, y);
                }
            }
            proto::MEDIA_INFO => {
                let i = crate::media::info();
                let mut out = proto::auth_header(proto::MEDIA_INFO_REPLY, token, seq);
                out.push(i.volume);
                out.push(i.muted as u8);
                out.push(i.playing as u8);
                for s in [&i.title, &i.artist] {
                    let b: Vec<u8> = s.as_bytes().iter().copied().take(200).collect();
                    let b = String::from_utf8_lossy(&b).into_owned();
                    out.extend_from_slice(&(b.len() as u16).to_le_bytes());
                    out.extend_from_slice(b.as_bytes());
                }
                self.send(&out, addr);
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
                            // click: press + release in one packet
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
                // Drop packets that arrive out of order (wrapping-safe compare).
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

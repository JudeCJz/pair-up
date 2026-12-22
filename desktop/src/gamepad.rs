//! One virtual Xbox 360 pad per connected phone, through the ViGEmBus driver.
//! Up to 4 phones play at once (XInput's limit); each learns its player number (1-4).

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use vigem_client::{Client, TargetId, XButtons, XGamepad, Xbox360Wired};

pub const MAX_PADS: usize = 4;

struct Pad {
    target: Xbox360Wired<Arc<Client>>,
    /// Player number shown to the phone (XInput user index + 1).
    player: u8,
}

pub struct Pads {
    client: Option<Arc<Client>>,
    last_try: Option<Instant>,
    pads: HashMap<u64, Pad>,
    /// Phones that wanted a pad while all 4 were taken (so they can show "controllers full").
    refused: HashMap<u64, Instant>,
    /// Newest rumble (large, small motor) per phone, written by each pad's notification thread.
    rumble_in: Arc<Mutex<HashMap<u64, (u8, u8)>>>,
    /// Last rumble sent to each phone and when.
    rumble_sent: HashMap<u64, ((u8, u8), Instant)>,
}

/// Non-zero rumble is repeated this often (the phone stops vibrating by itself after 2 s).
const RUMBLE_REPEAT: Duration = Duration::from_millis(1500);

impl Pads {
    pub fn new() -> Pads {
        Pads {
            client: None,
            last_try: None,
            pads: HashMap::new(),
            refused: HashMap::new(),
            rumble_in: Arc::new(Mutex::new(HashMap::new())),
            rumble_sent: HashMap::new(),
        }
    }

    /// True when the ViGEmBus driver is reachable. Retries at most every 5 s,
    /// so installing the driver while the app runs is picked up automatically.
    pub fn available(&mut self) -> bool {
        if self.client.is_some() {
            return true;
        }
        if self.last_try.is_some_and(|t| t.elapsed() < Duration::from_secs(5)) {
            return false;
        }
        self.last_try = Some(Instant::now());
        self.client = Client::connect().ok().map(Arc::new);
        self.client.is_some()
    }

    /// 1-4 = this phone's player number, 0 = no controller, 5 = all 4 slots are in use.
    pub fn player(&self, token: u64) -> u8 {
        if let Some(p) = self.pads.get(&token) {
            return p.player;
        }
        if self.refused.get(&token).is_some_and(|t| t.elapsed() < Duration::from_secs(3)) {
            return 5;
        }
        0
    }

    pub fn update(&mut self, token: u64, state: XGamepad) {
        if !self.available() {
            return;
        }
        if !self.pads.contains_key(&token) {
            if self.pads.len() >= MAX_PADS {
                self.refused.insert(token, Instant::now());
                return;
            }
            let client = self.client.clone().unwrap();
            let mut target = Xbox360Wired::new(client, TargetId::XBOX360_WIRED);
            if target.plugin().is_err() || target.wait_ready().is_err() {
                // Driver went away: forget the client so we reconnect later.
                self.client = None;
                return;
            }
            let used: Vec<u8> = self.pads.values().map(|p| p.player).collect();
            let player = target
                .get_user_index()
                .ok()
                .map(|i| i as u8 + 1)
                .filter(|p| (1..=4).contains(p))
                .unwrap_or_else(|| (1..=4).find(|n| !used.contains(n)).unwrap_or(1));
            // Games' force feedback for this pad, forwarded to the phone (see `due_rumble`).
            // The thread ends by itself when the pad is unplugged.
            if let Ok(req) = target.request_notification() {
                let sink = self.rumble_in.clone();
                req.spawn_thread(move |_, n| {
                    if let Ok(mut m) = sink.lock() {
                        m.insert(token, (n.large_motor, n.small_motor));
                    }
                });
            }
            self.refused.remove(&token);
            self.pads.insert(token, Pad { target, player });
        }
        if let Some(pad) = self.pads.get_mut(&token) {
            if pad.target.update(&state).is_err() {
                self.pads.remove(&token);
            }
        }
    }

    /// A virtual pad is plugged in (its rumble must be forwarded quickly).
    pub fn any(&self) -> bool {
        !self.pads.is_empty()
    }

    pub fn neutral(&mut self, token: u64) {
        if let Some(pad) = self.pads.get_mut(&token) {
            let _ = pad.target.update(&XGamepad::default());
        }
    }

    pub fn remove(&mut self, token: u64) {
        if let Some(mut pad) = self.pads.remove(&token) {
            let _ = pad.target.unplug();
        }
        if let Ok(mut m) = self.rumble_in.lock() {
            m.remove(&token);
        }
        self.rumble_sent.remove(&token);
    }

    /// Rumble to send now, per phone: what changed since the last send, plus non-zero rumble
    /// that is due for a repeat.
    pub fn due_rumble(&mut self) -> Vec<(u64, u8, u8)> {
        let fresh: Vec<(u64, (u8, u8))> = match self.rumble_in.lock() {
            Ok(mut m) => m.drain().collect(),
            Err(_) => Vec::new(),
        };
        let mut out = Vec::new();
        for (token, v) in fresh {
            if !self.pads.contains_key(&token) {
                continue;
            }
            let same = self.rumble_sent.get(&token).is_some_and(|(old, _)| *old == v);
            if !same {
                self.rumble_sent.insert(token, (v, Instant::now()));
                out.push((token, v.0, v.1));
            }
        }
        for (token, (v, at)) in self.rumble_sent.iter_mut() {
            if *v != (0, 0) && at.elapsed() >= RUMBLE_REPEAT && !out.iter().any(|o| o.0 == *token) {
                *at = Instant::now();
                out.push((*token, v.0, v.1));
            }
        }
        out
    }
}

pub fn state(buttons: u16, lt: u8, rt: u8, lx: i16, ly: i16, rx: i16, ry: i16) -> XGamepad {
    XGamepad {
        buttons: XButtons { raw: buttons },
        left_trigger: lt,
        right_trigger: rt,
        thumb_lx: lx,
        thumb_ly: ly,
        thumb_rx: rx,
        thumb_ry: ry,
    }
}

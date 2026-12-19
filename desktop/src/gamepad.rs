//! One virtual Xbox 360 pad per connected phone, through the ViGEmBus driver.

use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, Instant};
use vigem_client::{Client, TargetId, XButtons, XGamepad, Xbox360Wired};

pub struct Pads {
    client: Option<Arc<Client>>,
    last_try: Option<Instant>,
    pads: HashMap<u64, Xbox360Wired<Arc<Client>>>,
}

impl Pads {
    pub fn new() -> Pads {
        Pads { client: None, last_try: None, pads: HashMap::new() }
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

    pub fn update(&mut self, token: u64, state: XGamepad) {
        if !self.available() {
            return;
        }
        if !self.pads.contains_key(&token) {
            let client = self.client.clone().unwrap();
            let mut pad = Xbox360Wired::new(client, TargetId::XBOX360_WIRED);
            if pad.plugin().is_err() || pad.wait_ready().is_err() {
                // Driver went away: forget the client so we reconnect later.
                self.client = None;
                return;
            }
            self.pads.insert(token, pad);
        }
        if let Some(pad) = self.pads.get_mut(&token) {
            if pad.update(&state).is_err() {
                self.pads.remove(&token);
            }
        }
    }

    pub fn neutral(&mut self, token: u64) {
        if let Some(pad) = self.pads.get_mut(&token) {
            let _ = pad.update(&XGamepad::default());
        }
    }

    pub fn remove(&mut self, token: u64) {
        if let Some(mut pad) = self.pads.remove(&token) {
            let _ = pad.unplug();
        }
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

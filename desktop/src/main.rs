#![windows_subsystem = "windows"]
//! PC Remote desktop companion: a tiny tray app that receives input from the phone.

mod audio;
mod camera;
mod clip;
mod config;
mod crypto;
mod draw;
mod files;
mod gamepad;
mod input;
mod media;
mod projector;
mod proto;
mod qr;
mod screen;
mod server;
mod stats;
mod stream;
mod tasks;
mod touch;
mod tray;

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

/// State shared between the UI thread (tray) and the network thread.
pub struct Shared {
    pub cfg: config::Config,
    /// Names of phones currently connected.
    pub connected: Vec<String>,
    pub gamepad_ok: bool,
    /// Fatal startup problem to show the user (e.g. port already in use).
    pub error: Option<String>,
    /// (title, text) notifications waiting to be shown by the tray.
    pub balloons: Vec<(String, String)>,
    /// Set by "Forget all phones"; the server drops live sessions on its next tick.
    pub revoke_all: bool,
    /// Files waiting for the phone to pick up ("Send a file to the phone…").
    pub outbox: Vec<std::path::PathBuf>,
    /// Last file received from the phone (clicking its notification opens the folder).
    pub last_received: Option<std::path::PathBuf>,
    /// One-time QR pairing code and when it was made (valid 10 minutes, single use).
    pub qr: Option<(String, std::time::Instant)>,
    /// Set when a phone pairs, so the QR window can close itself.
    pub qr_paired: bool,
}

pub fn ui_hwnd() -> usize {
    UI_HWND.load(Ordering::Acquire)
}

pub const NOTIFY_REFRESH: u32 = 0;
pub const NOTIFY_DISPLAY_OFF: u32 = 1;

static UI_HWND: AtomicUsize = AtomicUsize::new(0);

/// Wakes the tray thread from any thread.
pub fn notify_ui(what: u32) {
    let hwnd = UI_HWND.load(Ordering::Acquire);
    if hwnd != 0 {
        tray::post(hwnd, what);
    }
}

fn main() {
    if !tray::single_instance() {
        return;
    }
    let cfg = config::Config::load();
    let first_run = cfg.first_run;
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
    if first_run {
        tray::set_autostart(true);
        shared.lock().unwrap().balloons.push((
            "PC Remote is running".into(),
            "Click here to see the pairing PIN. It starts with Windows (change this in its tray menu).".into(),
        ));
    } else if tray::autostart_enabled() {
        tray::set_autostart(true); // keep the path current if the exe moved
    }
    clip::start_watcher();
    tray::run(shared, |hwnd| UI_HWND.store(hwnd, Ordering::Release));
}

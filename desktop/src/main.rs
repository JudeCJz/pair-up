#![windows_subsystem = "windows"]
//! Pair Up desktop companion: a tiny tray app that receives input from the phone.

mod apps;
mod audio;
mod bigcursor;
mod camera;
mod chat;
mod clip;
mod config;
mod crypto;
mod direct;
mod dpapi;
mod draw;
mod files;
mod find;
mod gamepad;
mod input;
mod json;
mod laser;
mod lockclient;
mod lockinput;
mod mcp;
mod media;
mod mixer;
mod ordered;
mod pace;
mod projector;
mod proto;
mod qr;
mod quic;
mod relay;
mod screen;
mod server;
mod setup;
mod stats;
mod stream;
mod tasks;
mod term;
mod touch;
mod transfer;
mod tray;
mod ui;
mod unlock;
mod unlock_credprov;
mod unlock_key;
mod update;
mod voice;
mod web;
mod webcam;
mod winlist;
mod worker;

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
    /// Notifications from the phone, (title, text), shown like `balloons`.
    pub phone_notes: Vec<(String, String)>,
    /// Recent phone notifications kept in memory for the Messages tab (newest first).
    pub recent_notes: Vec<(String, String)>,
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
    /// Latest release version seen by the PC updater, hinted once per session to paired phones.
    pub update_hint: Option<String>,
    /// Latest live telemetry snapshot reported by the connected phone.
    pub phone_info: Option<proto::PhoneInfo>,
    /// Latest active phone media session from PHONE_MEDIA (0x64).
    pub phone_media: Option<proto::PhoneMedia>,
    /// Outgoing coalesced phone control commands `[cmd, val]` flushed by server housekeeping.
    pub phone_cmds: Vec<(u8, u8)>,
    /// Outgoing live typing packets `[kind, bytes...]` flushed by server housekeeping.
    pub phone_type_q: Vec<(u8, Vec<u8>)>,
    /// Set by UI Disconnect pill; cleared by server housekeeping().
    pub disconnect_req: bool,
}

/// A Shared for unit tests that only need the settings.
#[cfg(test)]
pub fn test_shared(ai_mode: u8) -> Shared {
    let mut cfg = config::Config::parse("");
    cfg.ai_mode = ai_mode;
    cfg.files_allowed = true;
    Shared {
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
    }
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

/// Gives memory back to Windows a moment after something big ended (screen view, webcam,
/// pictures): frees the heap's cached blocks and lets unused pages go.
pub fn trim_memory_soon() {
    static WAITING: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if WAITING.swap(true, Ordering::AcqRel) {
        return;
    }
    let spawned = std::thread::Builder::new().name("trim".into()).spawn(|| {
        std::thread::sleep(std::time::Duration::from_secs(3));
        WAITING.store(false, Ordering::Release);
        unsafe {
            use windows_sys::Win32::System::Memory::{GetProcessHeap, HeapCompact};
            HeapCompact(GetProcessHeap(), 0);
            windows_sys::Win32::System::ProcessStatus::K32EmptyWorkingSet(windows_sys::Win32::System::Threading::GetCurrentProcess());
        }
    });
    if spawned.is_err() {
        WAITING.store(false, Ordering::Release);
    }
}

fn main() {
    // Lock screen control modes (see unlock.rs). These never touch the tray, the config or
    // the network, and must be checked before anything else.
    let mut initial_outbox: Vec<std::path::PathBuf> = Vec::new();
    if let Some(mode) = std::env::args().nth(1) {
        match mode.as_str() {
            unlock::ARG_SERVICE => return unlock::run_service(),
            unlock::ARG_HELPER => std::process::exit(unlock::run_helper() as i32),
            unlock::ARG_SIGNIN => std::process::exit(unlock::run_signin() as i32),
            unlock::ARG_INSTALL => std::process::exit(unlock::install() as i32),
            unlock::ARG_REMOVE => std::process::exit(unlock::remove() as i32),
            update::ARG_TEST => return,
            mcp::ARG => return mcp::run_stdio(),
            term::ARG_VIEW => return term::run_viewer(&std::env::args().nth(2).unwrap_or_default()),
            term::ARG_SNATCH => return term::run_snatch(&std::env::args().nth(2).unwrap_or_default()),
            tray::ARG_SEND => {
                let paths: Vec<String> = std::env::args().skip(2).collect();
                if paths.is_empty() || tray::send_to_running(&paths) {
                    return;
                }
                initial_outbox = paths
                    .into_iter()
                    .map(std::path::PathBuf::from)
                    .filter(|p| p.is_file())
                    .collect();
            }
            update::ARG_APPLY => {
                let target = std::env::args_os().nth(2).unwrap_or_default();
                std::process::exit(update::apply(std::path::Path::new(&target)) as i32)
            }
            _ => {}
        }
    }
    // Phase 1.2: PairUp.exe always runs as an unprivileged standard user process for all
    // networking, UI, file browsing, media, chat, and MCP operations.
    if proto::test_port().is_none() && !tray::single_instance() {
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
        phone_notes: Vec::new(),
        recent_notes: Vec::new(),
        revoke_all: false,
        outbox: initial_outbox,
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
    if proto::test_port().is_some() {
        // Leaves this PC's startup settings alone.
    } else if first_run {
        tray::set_autostart(true); // and the setup opens (Config::load)
    } else if tray::autostart_enabled() && !tray::running_from_service_copy() {
        tray::set_autostart(true); // keep the path current if the exe moved
    }
    bigcursor::repair();
    clip::start_watcher();
    web::start(shared.clone());

    let autostart = std::env::args().any(|a| a == tray::ARG_AUTOSTART);
    let setup_pending = shared.lock().unwrap().cfg.setup != setup::DONE;
    let start_visible = !autostart;
    let start_tab = if setup_pending { ui::Tab::Pair } else { ui::Tab::Home };

    let tray_shared = shared.clone();
    std::thread::Builder::new()
        .name("tray".into())
        .spawn(move || tray::run(tray_shared, |hwnd| UI_HWND.store(hwnd, Ordering::Release)))
        .expect("spawn tray thread");

    ui::run(shared, start_visible, start_tab);
    std::process::exit(0);
}

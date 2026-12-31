//! Lock screen control: a small Windows service that lets paired phones use the touchpad and
//! keyboard on the lock screen, and type the PIN / password for one-tap unlock.
//!
//! Why a service: Windows shows the lock screen on the secure "Winlogon" desktop. No normal user
//! program (not even an elevated one) may send input there; only SYSTEM processes on that desktop
//! can. So:
//!
//! - `PairUpUnlock` service (LocalSystem, auto start) runs a copy of this exe from
//!   `C:\Program Files\PairUp\PairUpUnlock.exe` (only admins can replace it).
//! - While the console session is locked it keeps one helper (`--lock-helper`, SYSTEM, on
//!   `winsta0\winlogon` in that session) alive. The helper reads events from its stdin (an
//!   anonymous pipe only the service holds) and injects them with SendInput.
//! - The tray app talks to the service through `\\.\pipe\PairUpLockScreen`. The pipe allows
//!   SYSTEM and interactive users only, the service accepts clients from the console session
//!   only, and the tray checks that the pipe really belongs to the service before sending.
//!
//! Safety rule enforced by the helper before EVERY batch: the session is locked (WTS flags) and
//! the input desktop is "Winlogon". Otherwise the input is dropped. This keeps it from ever
//! typing into a UAC prompt or an elevated window, which also live on secure desktops or need
//! admin rights.
//!
//! v1.4.1, sign-in screen after a restart: while NOBODY is signed in on the console, the
//! service also keeps a sign-in receiver (`--signin-receiver`, SYSTEM, `winsta0\winlogon`)
//! alive. It answers paired phones on UDP 47800 itself (the tray app isn't running yet), with
//! the phones every Windows user of this PC paired. It only takes touchpad, mouse buttons,
//! scroll, keyboard, Unlock and power actions (no pairing, files, camera, screen or gamepad),
//! and injects input only while nobody is signed in and the input desktop is "Winlogon".
//! When someone signs in the service stops it (freeing the port) and starts that user's
//! Pair Up right away (if "Start with Windows" is on) instead of waiting for the Run key.
//!
//! v1.4.1, always administrator: the service starts the tray app with the signed-in user's full
//! (elevated) token, so it can control admin windows without a UAC prompt each time. Only the
//! Program Files copy is ever started elevated (only admins can change it), never a file the
//! user can write. A normal-rights copy that is byte-identical to it asks over the pipe (`'L'`)
//! to be replaced by the elevated one, and exits when that worked.

use crate::lockinput::{self, Ev};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc::{channel, sync_channel, Receiver, Sender, SyncSender};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Security::Authorization::{ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1};
use windows_sys::Win32::Security::*;
use windows_sys::Win32::Storage::FileSystem::{ReadFile, WriteFile, FILE_FLAG_FIRST_PIPE_INSTANCE, PIPE_ACCESS_DUPLEX};
use windows_sys::Win32::System::Pipes::*;
use windows_sys::Win32::System::RemoteDesktop::*;
use windows_sys::Win32::System::Services::*;
use windows_sys::Win32::System::StationsAndDesktops::*;
use windows_sys::Win32::System::Threading::*;

pub const SERVICE_NAME: &str = "PairUpUnlock";
const SERVICE_DISPLAY: &str = "Pair Up lock screen control";
const SERVICE_DESC: &str = "Lets phones paired with Pair Up use the touchpad and keyboard on the Windows lock screen \
                            and on the sign-in screen after a restart, and starts Pair Up as soon as you sign in. \
                            Only sends input while this PC is locked or nobody is signed in.";
/// Inbound rules for the service copy (the sign-in receiver and the elevated tray app run
/// from it). Not named "Pair Up*": the tray's firewall fix deletes those and re-adds its own.
const FW_RULES: [(&str, &str); 2] = [("PairUpUnlock (UDP)", "UDP"), ("PairUpUnlock (TCP)", "TCP")];
/// The single rule 1.4.1 test builds added; removed on install / remove.
const FW_RULE_OLD: &str = "PairUpUnlock sign-in screen (UDP)";
pub const PIPE_NAME: &str = r"\\.\pipe\PairUpLockScreen";
pub const EXE_NAME: &str = "PairUpUnlock.exe";

pub const ARG_SERVICE: &str = "--unlock-service";
pub const ARG_HELPER: &str = "--lock-helper";
pub const ARG_SIGNIN: &str = "--signin-receiver";
/// The tray app was started elevated by the service (never ask it again).
pub const ARG_FROM_SERVICE: &str = "--from-service";
pub const ARG_INSTALL: &str = "--lockscreen-install";
pub const ARG_REMOVE: &str = "--lockscreen-remove";

/// Pipe request kinds (strictly typed fixed-size binary struct, 164 bytes).
pub const PIPE_MAGIC: u32 = 0x5055_4C4B; // "PULK"
pub const PIPE_KIND_INPUT: u8 = 1;
pub const PIPE_KIND_UNLOCK: u8 = 2;

pub const MSG_INPUT: u8 = b'I';
pub const MSG_UNLOCK: u8 = b'U';

/// UNLOCK_REPLY status codes (see PROTOCOL.md).
pub const ST_TYPED: u8 = 0;
pub const ST_NOT_LOCKED: u8 = 1;
pub const ST_NOT_SET_UP: u8 = 2;
pub const ST_FAILED: u8 = 3;
pub const ST_RATE_LIMITED: u8 = 4;
pub const ST_NOT_LOCAL: u8 = 5;
pub const ST_PASSWORD_FIRST: u8 = 6;

const MAX_UNLOCK_FAILS: u32 = 5;
const UNLOCK_FAIL_WINDOW: Duration = Duration::from_secs(15 * 60);
const UNLOCK_LOCKOUT: Duration = Duration::from_secs(15 * 60);
const POST_BOOT_UNLOCKED_REQ: Duration = Duration::from_secs(30);
const BOOT_GRACE_MS: u64 = 120_000;

/// Only direct local-network/USB addresses are accepted for unlock.
/// Rejects relays, public IPs, and CGNAT/Tailscale (100.64.0.0/10).
pub fn is_local_ip(ip: std::net::IpAddr) -> bool {
    match ip {
        std::net::IpAddr::V4(v4) => {
            if v4.is_loopback() || v4.is_private() || v4.is_link_local() {
                return true;
            }
            let o = v4.octets();
            // Explicitly reject CGNAT / Tailscale (100.64.0.0/10).
            if o[0] == 100 && (64..=127).contains(&o[1]) {
                return false;
            }
            false
        }
        std::net::IpAddr::V6(v6) => {
            if let Some(mapped) = v6.to_ipv4_mapped() {
                return is_local_ip(std::net::IpAddr::V4(mapped));
            }
            let s = v6.segments();
            v6.is_loopback()
                || (s[0] & 0xffc0) == 0xfe80 // link-local fe80::/10
                || (s[0] & 0xfe00) == 0xfc00 // ULA fc00::/7
        }
    }
}

struct FailEntry {
    count: u32,
    window_start: Instant,
    locked_until: Option<Instant>,
}

struct UnlockRateLimit {
    entries: std::collections::HashMap<u64, FailEntry>,
}

impl UnlockRateLimit {
    fn new() -> Self {
        Self { entries: std::collections::HashMap::new() }
    }

    fn is_locked(&self, token: u64, now: Instant) -> bool {
        self.entries
            .get(&token)
            .and_then(|e| e.locked_until)
            .is_some_and(|until| now < until)
    }

    fn record(&mut self, token: u64, status: u8, now: Instant) {
        if status == ST_TYPED {
            self.entries.remove(&token);
            return;
        }
        if status != ST_FAILED {
            return;
        }
        let e = self.entries.entry(token).or_insert(FailEntry {
            count: 0,
            window_start: now,
            locked_until: None,
        });
        if now.duration_since(e.window_start) >= UNLOCK_FAIL_WINDOW {
            e.count = 0;
            e.window_start = now;
            e.locked_until = None;
        }
        e.count += 1;
        if e.count >= MAX_UNLOCK_FAILS {
            e.count = 0;
            e.locked_until = Some(now + UNLOCK_LOCKOUT);
        }
    }
}

static UNLOCK_LIMIT: std::sync::OnceLock<Mutex<UnlockRateLimit>> = std::sync::OnceLock::new();
static BOOT_UNLOCK_VERIFIED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
static UNLOCKED_SINCE: Mutex<Option<Instant>> = Mutex::new(None);

fn unlock_limit() -> &'static Mutex<UnlockRateLimit> {
    UNLOCK_LIMIT.get_or_init(|| Mutex::new(UnlockRateLimit::new()))
}

pub fn rate_limited(token: u64) -> bool {
    unlock_limit()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .is_locked(token, Instant::now())
}

pub fn record_attempt(token: u64, status: u8) {
    unlock_limit()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .record(token, status, Instant::now());
}

/// Tracks continuous unlocked duration after cold boot (30s required before phone unlock).
pub fn note_session_unlocked(locked: bool) {
    if BOOT_UNLOCK_VERIFIED.load(Ordering::Acquire) {
        return;
    }
    if locked {
        *UNLOCKED_SINCE.lock().unwrap_or_else(|e| e.into_inner()) = None;
        return;
    }
    let mut since = UNLOCKED_SINCE.lock().unwrap_or_else(|e| e.into_inner());
    let start = *since.get_or_insert_with(Instant::now);
    if start.elapsed() >= POST_BOOT_UNLOCKED_REQ {
        BOOT_UNLOCK_VERIFIED.store(true, Ordering::Release);
    }
}

/// Returns true once the session has stayed unlocked for 30s after cold boot,
/// or if Windows has already been running past the initial boot window.
pub fn post_boot_ready() -> bool {
    if BOOT_UNLOCK_VERIFIED.load(Ordering::Acquire) {
        return true;
    }
    let uptime_ms = unsafe { windows_sys::Win32::System::SystemInformation::GetTickCount64() };
    if uptime_ms >= BOOT_GRACE_MS {
        BOOT_UNLOCK_VERIFIED.store(true, Ordering::Release);
        return true;
    }
    false
}

pub const MAX_SECRET: usize = 128;
pub const PIPE_REQ_SIZE: usize = std::mem::size_of::<PipeRequest>();
/// Largest internal helper frame (one encoded Ev).
pub const MAX_MSG: usize = 8192;

#[repr(C)]
#[derive(Clone, Copy)]
pub struct PipeRequest {
    pub magic: u32,
    pub kind: u8,
    pub ev_tag: u8,
    pub b0: u8,
    pub b1: u8,
    pub v1: i32,
    pub v2: i32,
    pub secret_len: u16,
    pub combo_vks: [u16; 8],
    pub secret: [u8; MAX_SECRET],
}

impl PipeRequest {
    pub fn zeroed() -> Self {
        Self {
            magic: PIPE_MAGIC,
            kind: 0,
            ev_tag: 0,
            b0: 0,
            b1: 0,
            v1: 0,
            v2: 0,
            secret_len: 0,
            combo_vks: [0; 8],
            secret: [0; MAX_SECRET],
        }
    }

    pub fn unlock(secret: &[u8]) -> Option<Self> {
        if secret.is_empty() || secret.len() > MAX_SECRET || std::str::from_utf8(secret).is_err() {
            return None;
        }
        let mut r = Self::zeroed();
        r.kind = PIPE_KIND_UNLOCK;
        r.secret_len = secret.len() as u16;
        r.secret[..secret.len()].copy_from_slice(secret);
        Some(r)
    }

    pub fn to_bytes(&self) -> [u8; PIPE_REQ_SIZE] {
        let mut out = [0u8; PIPE_REQ_SIZE];
        unsafe {
            std::ptr::copy_nonoverlapping(self as *const Self as *const u8, out.as_mut_ptr(), PIPE_REQ_SIZE);
        }
        out
    }

    pub fn from_bytes(b: &[u8]) -> Option<Self> {
        if b.len() != PIPE_REQ_SIZE {
            return None;
        }
        let mut r = Self::zeroed();
        unsafe {
            std::ptr::copy_nonoverlapping(b.as_ptr(), &mut r as *mut Self as *mut u8, PIPE_REQ_SIZE);
        }
        if r.magic != PIPE_MAGIC {
            return None;
        }
        match r.kind {
            PIPE_KIND_INPUT => {
                if !(1..=8).contains(&r.ev_tag) {
                    return None;
                }
                if r.ev_tag == 7 && (r.b0 as usize == 0 || r.b0 as usize > 8) {
                    return None;
                }
                Some(r)
            }
            PIPE_KIND_UNLOCK => {
                let len = r.secret_len as usize;
                if len == 0 || len > MAX_SECRET || std::str::from_utf8(&r.secret[..len]).is_err() {
                    return None;
                }
                Some(r)
            }
            _ => None,
        }
    }

    pub fn into_ev(&self) -> Option<crate::lockinput::Ev> {
        use crate::lockinput::Ev;
        match self.ev_tag {
            1 => Some(Ev::Move(self.v1.clamp(i16::MIN as i32, i16::MAX as i32) as i16, self.v2.clamp(i16::MIN as i32, i16::MAX as i32) as i16)),
            2 => Some(Ev::Abs(self.v1.clamp(0, u16::MAX as i32) as u16, self.v2.clamp(0, u16::MAX as i32) as u16)),
            3 => Some(Ev::Button(self.b0, self.b1 != 0)),
            4 => Some(Ev::Scroll(self.v1.clamp(i16::MIN as i32, i16::MAX as i32) as i16, self.v2.clamp(i16::MIN as i32, i16::MAX as i32) as i16)),
            5 => Some(Ev::Key(self.v1.clamp(0, u16::MAX as i32) as u16, self.b0 != 0)),
            6 => Some(Ev::Tap(self.v1.clamp(0, u16::MAX as i32) as u16)),
            7 => {
                let n = (self.b0 as usize).min(8);
                Some(Ev::Combo(self.combo_vks[..n].to_vec()))
            }
            8 => {
                let unit = [self.v1.clamp(0, u16::MAX as i32) as u16];
                let s = String::from_utf16(&unit).ok()?;
                Some(Ev::Text(s))
            }
            _ => None,
        }
    }
}

pub fn w(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

/// Overwrites a secret so it doesn't linger in freed memory.
pub fn wipe(b: &mut [u8]) {
    for x in b.iter_mut() {
        unsafe { std::ptr::write_volatile(x, 0) };
    }
    std::sync::atomic::compiler_fence(Ordering::SeqCst);
}

// ---------- shared checks ----------

/// True only when Windows reports this session as locked. Unknown counts as not locked.
pub fn session_locked(session: u32) -> bool {
    unsafe {
        let mut buf: windows_sys::core::PWSTR = std::ptr::null_mut();
        let mut bytes = 0u32;
        if WTSQuerySessionInformationW(WTS_CURRENT_SERVER_HANDLE, session, WTSSessionInfoEx, &mut buf, &mut bytes) == 0
            || buf.is_null()
        {
            return false;
        }
        let mut locked = false;
        if bytes as usize >= std::mem::size_of::<WTSINFOEXW>() {
            let info = &*(buf as *const WTSINFOEXW);
            if info.Level == 1 {
                locked = info.Data.WTSInfoExLevel1.SessionFlags == WTS_SESSIONSTATE_LOCK as i32;
            }
        }
        WTSFreeMemory(buf as _);
        locked
    }
}

pub fn own_session() -> u32 {
    let mut s = u32::MAX;
    unsafe { ProcessIdToSessionId(GetCurrentProcessId(), &mut s) };
    s
}

/// True when a user is signed in to `session`. Unknown counts as signed in, so the sign-in
/// receiver never runs (or types) on a wrong reading.
pub fn session_has_user(session: u32) -> bool {
    unsafe {
        let mut buf: windows_sys::core::PWSTR = std::ptr::null_mut();
        let mut bytes = 0u32;
        if WTSQuerySessionInformationW(WTS_CURRENT_SERVER_HANDLE, session, WTSUserName, &mut buf, &mut bytes) == 0
            || buf.is_null()
        {
            return true;
        }
        let has = bytes >= 2 && *buf != 0;
        WTSFreeMemory(buf as _);
        has
    }
}

/// The console session, or None while Windows is switching sessions.
fn console_session() -> Option<u32> {
    let s = unsafe { WTSGetActiveConsoleSessionId() };
    (s != u32::MAX && s != 0).then_some(s)
}

/// `session` is the console and nobody is signed in to it (the sign-in screen after a
/// restart or a sign-out).
fn signin_state(session: u32) -> bool {
    console_session() == Some(session) && !session_has_user(session)
}

fn input_desktop_is_winlogon() -> bool {
    unsafe {
        let d = OpenInputDesktop(0, 0, DESKTOP_READOBJECTS);
        if d.is_null() {
            return false;
        }
        let ok = desktop_name(d).eq_ignore_ascii_case("Winlogon");
        CloseDesktop(d);
        ok
    }
}

/// Sign-in receiver only: may input be injected right now? Nobody is signed in on this
/// (console) session and the sign-in screen has the input. Refreshed every 300 ms.
pub fn signin_gate_ok() -> bool {
    static C: Mutex<Option<(Instant, bool)>> = Mutex::new(None);
    if let Some((at, v)) = *C.lock().unwrap_or_else(|e| e.into_inner()) {
        if at.elapsed() < Duration::from_millis(300) {
            return v;
        }
    }
    let v = signin_state(own_session()) && input_desktop_is_winlogon();
    *C.lock().unwrap_or_else(|e| e.into_inner()) = Some((Instant::now(), v));
    v
}

/// Sign-in receiver only: types the password on the sign-in screen (Enter, wait, the
/// secret, Enter). Returns an UNLOCK_REPLY status.
pub fn signin_unlock(secret: &[u8]) -> u8 {
    let _one = UNLOCKING.lock().unwrap_or_else(|e| e.into_inner());
    let Ok(s) = std::str::from_utf8(secret) else { return ST_FAILED };
    if s.is_empty() {
        return ST_FAILED;
    }
    let mut gate = Gate { session: own_session(), current: std::ptr::null_mut(), signin: true };
    type_secret(&mut gate, s)
}

/// Name of a desktop handle ("Default", "Winlogon", ...).
pub fn desktop_name(d: HDESK) -> String {
    let mut buf = [0u16; 64];
    let mut need = 0u32;
    let ok = unsafe { GetUserObjectInformationW(d as HANDLE, UOI_NAME, buf.as_mut_ptr() as *mut _, (buf.len() * 2) as u32, &mut need) };
    if ok == 0 {
        return String::new();
    }
    let n = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
    String::from_utf16_lossy(&buf[..n])
}

struct Sc(SC_HANDLE);
impl Drop for Sc {
    fn drop(&mut self) {
        unsafe { CloseServiceHandle(self.0) };
    }
}

fn open_service(scm_access: u32, access: u32) -> Option<(Sc, Sc)> {
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), scm_access);
        if scm.is_null() {
            return None;
        }
        let scm = Sc(scm);
        let svc = OpenServiceW(scm.0, w(SERVICE_NAME).as_ptr(), access);
        if svc.is_null() {
            return None;
        }
        Some((scm, Sc(svc)))
    }
}

/// Service status and process id, if the service exists.
fn service_status(svc: &Sc) -> Option<SERVICE_STATUS_PROCESS> {
    unsafe {
        let mut st: SERVICE_STATUS_PROCESS = std::mem::zeroed();
        let mut need = 0u32;
        let ok = QueryServiceStatusEx(
            svc.0,
            SC_STATUS_PROCESS_INFO,
            &mut st as *mut _ as *mut u8,
            std::mem::size_of::<SERVICE_STATUS_PROCESS>() as u32,
            &mut need,
        );
        (ok != 0).then_some(st)
    }
}

pub fn service_installed() -> bool {
    open_service(SC_MANAGER_CONNECT, SERVICE_QUERY_STATUS).is_some()
}

/// Process id of the running service (0 if it isn't running). The tray only talks to a pipe
/// served by this process.
pub fn service_pid() -> u32 {
    open_service(SC_MANAGER_CONNECT, SERVICE_QUERY_STATUS)
        .and_then(|(_, s)| service_status(&s))
        .filter(|st| st.dwCurrentState == SERVICE_RUNNING)
        .map(|st| st.dwProcessId)
        .unwrap_or(0)
}

/// `C:\Program Files\PairUp` from the known-folder database (not %ProgramFiles%, which the
/// calling user could change).
fn install_dir() -> Option<std::path::PathBuf> {
    known_folder(&windows_sys::Win32::UI::Shell::FOLDERID_ProgramFiles).map(|p| p.join("PairUp"))
}

/// `C:\Users` (where every user's profile folder lives).
fn profiles_dir() -> Option<std::path::PathBuf> {
    known_folder(&windows_sys::Win32::UI::Shell::FOLDERID_UserProfiles)
}

fn known_folder(id: &windows_sys::core::GUID) -> Option<std::path::PathBuf> {
    use windows_sys::Win32::UI::Shell::SHGetKnownFolderPath;
    unsafe {
        let mut p: windows_sys::core::PWSTR = std::ptr::null_mut();
        if SHGetKnownFolderPath(id, 0, std::ptr::null_mut(), &mut p) != 0 || p.is_null() {
            return None;
        }
        let mut n = 0;
        while *p.add(n) != 0 {
            n += 1;
        }
        let s = String::from_utf16_lossy(std::slice::from_raw_parts(p, n));
        windows::Win32::System::Com::CoTaskMemFree(Some(p as _));
        Some(std::path::PathBuf::from(s))
    }
}

/// netsh with an exact command line (its `name="..."` quoting differs from Rust's).
fn netsh(args: &str) {
    use std::os::windows::process::CommandExt;
    let _ = std::process::Command::new("netsh").raw_arg(args).creation_flags(CREATE_NO_WINDOW).status();
}

/// A rule lets phones reach the copy of Pair Up that is running.
pub fn phone_allowed() -> bool {
    use std::os::windows::process::CommandExt;
    let rule = if crate::tray::running_from_service_copy() { FW_RULES[0].0 } else { "Pair Up (UDP)" };
    std::process::Command::new("netsh")
        .raw_arg(format!("advfirewall firewall show rule name=\"{rule}\""))
        .creation_flags(CREATE_NO_WINDOW)
        .stdout(std::process::Stdio::null())
        .status()
        .is_ok_and(|s| s.success())
}

fn firewall_rule(program: Option<&std::path::Path>) {
    netsh(&format!("advfirewall firewall delete rule name=\"{FW_RULE_OLD}\""));
    for (name, proto) in FW_RULES {
        netsh(&format!("advfirewall firewall delete rule name=\"{name}\""));
        if let Some(p) = program {
            netsh(&format!(
                "advfirewall firewall add rule name=\"{name}\" dir=in action=allow program=\"{}\" \
                 protocol={proto} localport={} remoteip=localsubnet profile=any",
                p.display(),
                crate::proto::PORT
            ));
        }
    }
}

/// Ends every process running from `exe` except this one (the elevated tray app runs from the
/// Program Files copy and would keep it locked).
fn kill_running(exe: &std::path::Path) {
    use windows_sys::Win32::System::Diagnostics::ToolHelp::*;
    let want = exe.display().to_string().to_lowercase();
    let me = unsafe { GetCurrentProcessId() };
    unsafe {
        let snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
        if snap == INVALID_HANDLE_VALUE {
            return;
        }
        let mut e: PROCESSENTRY32W = std::mem::zeroed();
        e.dwSize = std::mem::size_of::<PROCESSENTRY32W>() as u32;
        let mut ok = Process32FirstW(snap, &mut e) != 0;
        while ok {
            if e.th32ProcessID != me && e.th32ProcessID != 0 {
                let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_TERMINATE, 0, e.th32ProcessID);
                if !h.is_null() {
                    let mut buf = [0u16; 1024];
                    let mut n = buf.len() as u32;
                    if QueryFullProcessImageNameW(h, PROCESS_NAME_WIN32, buf.as_mut_ptr(), &mut n) != 0
                        && String::from_utf16_lossy(&buf[..n as usize]).to_lowercase() == want
                    {
                        TerminateProcess(h, 1);
                        WaitForSingleObject(h, 3000);
                    }
                    CloseHandle(h);
                }
            }
            ok = Process32NextW(snap, &mut e) != 0;
        }
        CloseHandle(snap);
    }
}

pub fn installed_exe() -> Option<std::path::PathBuf> {
    install_dir().map(|d| d.join(EXE_NAME))
}

/// The installed service copy is byte-identical to this exe (false = an older version).
pub fn copy_is_current() -> bool {
    let (Some(dst), Ok(me)) = (installed_exe(), std::env::current_exe()) else { return false };
    match (std::fs::read(&dst), std::fs::read(&me)) {
        (Ok(a), Ok(b)) => a == b,
        _ => false,
    }
}

// ---------- install / remove (run elevated with ARG_INSTALL / ARG_REMOVE) ----------

pub const EXIT_OK: u32 = 0;
pub const EXIT_NO_ADMIN: u32 = 10;
pub const EXIT_COPY: u32 = 11;
pub const EXIT_CREATE: u32 = 12;
pub const EXIT_START: u32 = 13;

fn stop_and_wait(svc: &Sc) {
    unsafe {
        let mut st: SERVICE_STATUS = std::mem::zeroed();
        ControlService(svc.0, SERVICE_CONTROL_STOP, &mut st);
        for _ in 0..100 {
            match service_status(svc) {
                Some(s) if s.dwCurrentState != SERVICE_STOPPED => std::thread::sleep(Duration::from_millis(100)),
                _ => break,
            }
        }
    }
}

fn copy_with_retry(from: &std::path::Path, to: &std::path::Path) -> bool {
    for _ in 0..30 {
        if std::fs::copy(from, to).is_ok() {
            return true;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    false
}

pub fn install() -> u32 {
    let (Some(dir), Ok(me)) = (install_dir(), std::env::current_exe()) else { return EXIT_COPY };
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_ALL_ACCESS);
        if scm.is_null() {
            return EXIT_NO_ADMIN;
        }
        let scm = Sc(scm);
        let existing = OpenServiceW(scm.0, w(SERVICE_NAME).as_ptr(), SERVICE_ALL_ACCESS);
        let existing = (!existing.is_null()).then(|| Sc(existing));
        if let Some(s) = &existing {
            stop_and_wait(s); // its exe is in use while it runs
        }
        let dst = dir.join(EXE_NAME);
        // Run from the installed copy itself ("Update" from the elevated tray): nothing to copy.
        let same = std::fs::canonicalize(&me).ok().zip(std::fs::canonicalize(&dst).ok()).is_some_and(|(a, b)| a == b);
        if !same {
            kill_running(&dst);
            if std::fs::create_dir_all(&dir).is_err() || !copy_with_retry(&me, &dst) {
                return EXIT_COPY;
            }
        }
        // Quoted: an unquoted path with spaces is a classic privilege-escalation hole.
        let bin = w(&format!("\"{}\" {ARG_SERVICE}", dst.display()));
        let svc = match existing {
            Some(s) => {
                let ok = ChangeServiceConfigW(
                    s.0,
                    SERVICE_WIN32_OWN_PROCESS,
                    SERVICE_AUTO_START,
                    SERVICE_ERROR_NORMAL,
                    bin.as_ptr(),
                    std::ptr::null(),
                    std::ptr::null_mut(),
                    std::ptr::null(),
                    w("LocalSystem").as_ptr(),
                    std::ptr::null(),
                    w(SERVICE_DISPLAY).as_ptr(),
                );
                if ok == 0 {
                    return EXIT_CREATE;
                }
                s
            }
            None => {
                let h = CreateServiceW(
                    scm.0,
                    w(SERVICE_NAME).as_ptr(),
                    w(SERVICE_DISPLAY).as_ptr(),
                    SERVICE_ALL_ACCESS,
                    SERVICE_WIN32_OWN_PROCESS,
                    SERVICE_AUTO_START,
                    SERVICE_ERROR_NORMAL,
                    bin.as_ptr(),
                    std::ptr::null(),
                    std::ptr::null_mut(),
                    std::ptr::null(),
                    std::ptr::null(), // LocalSystem
                    std::ptr::null(),
                );
                if h.is_null() {
                    return EXIT_CREATE;
                }
                Sc(h)
            }
        };
        let mut desc = w(SERVICE_DESC);
        let d = SERVICE_DESCRIPTIONW { lpDescription: desc.as_mut_ptr() };
        ChangeServiceConfig2W(svc.0, SERVICE_CONFIG_DESCRIPTION, &d as *const _ as *const _);
        // The sign-in receiver runs from the service copy, so it needs its own firewall rule.
        firewall_rule(Some(&dst));
        if StartServiceW(svc.0, 0, std::ptr::null()) == 0 && GetLastError() != ERROR_SERVICE_ALREADY_RUNNING {
            return EXIT_START;
        }
        EXIT_OK
    }
}

pub fn remove() -> u32 {
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_ALL_ACCESS);
        if scm.is_null() {
            return EXIT_NO_ADMIN;
        }
        let scm = Sc(scm);
        let h = OpenServiceW(scm.0, w(SERVICE_NAME).as_ptr(), SERVICE_ALL_ACCESS);
        if !h.is_null() {
            let svc = Sc(h);
            stop_and_wait(&svc);
            DeleteService(svc.0);
        }
    }
    firewall_rule(None);
    crate::webcam::uninstall();
    if let Some(dir) = install_dir() {
        let exe = dir.join(EXE_NAME);
        let mut gone = !exe.exists();
        for _ in 0..25 {
            if gone {
                break;
            }
            gone = std::fs::remove_file(&exe).is_ok();
            if !gone {
                std::thread::sleep(Duration::from_millis(200));
            }
        }
        if !gone {
            // Still in use: Windows deletes it at the next restart.
            use windows_sys::Win32::Storage::FileSystem::{MoveFileExW, MOVEFILE_DELAY_UNTIL_REBOOT};
            unsafe { MoveFileExW(w(&exe.display().to_string()).as_ptr(), std::ptr::null(), MOVEFILE_DELAY_UNTIL_REBOOT) };
        }
        let _ = std::fs::remove_dir(&dir); // only if empty
    }
    EXIT_OK
}

// ---------- service ----------

static STATUS: AtomicUsize = AtomicUsize::new(0);
static STOP: AtomicUsize = AtomicUsize::new(0);
static WAKE: Mutex<Option<Sender<()>>> = Mutex::new(None);

fn set_status(state: u32, exit: u32) {
    let st = SERVICE_STATUS {
        dwServiceType: SERVICE_WIN32_OWN_PROCESS,
        dwCurrentState: state,
        dwControlsAccepted: if state == SERVICE_RUNNING {
            SERVICE_ACCEPT_STOP | SERVICE_ACCEPT_SHUTDOWN | SERVICE_ACCEPT_SESSIONCHANGE
        } else {
            0
        },
        dwWin32ExitCode: exit,
        dwServiceSpecificExitCode: 0,
        dwCheckPoint: 0,
        dwWaitHint: if state == SERVICE_RUNNING || state == SERVICE_STOPPED { 0 } else { 5000 },
    };
    unsafe { SetServiceStatus(STATUS.load(Ordering::Acquire) as SERVICE_STATUS_HANDLE, &st) };
}

fn wake_monitor() {
    if let Some(tx) = WAKE.lock().unwrap_or_else(|e| e.into_inner()).as_ref() {
        let _ = tx.send(());
    }
}

unsafe extern "system" fn handler(control: u32, _event: u32, _data: *mut core::ffi::c_void, _ctx: *mut core::ffi::c_void) -> u32 {
    match control {
        SERVICE_CONTROL_STOP | SERVICE_CONTROL_SHUTDOWN => {
            set_status(SERVICE_STOP_PENDING, 0);
            unsafe { SetEvent(STOP.load(Ordering::Acquire) as HANDLE) };
            NO_ERROR
        }
        // Lock / unlock / logon: start or stop the helper right away instead of at the next poll.
        SERVICE_CONTROL_SESSIONCHANGE => {
            wake_monitor();
            NO_ERROR
        }
        SERVICE_CONTROL_INTERROGATE => NO_ERROR,
        _ => ERROR_CALL_NOT_IMPLEMENTED,
    }
}

unsafe extern "system" fn service_main(_argc: u32, _argv: *mut windows_sys::core::PWSTR) {
    unsafe {
        let h = RegisterServiceCtrlHandlerExW(w(SERVICE_NAME).as_ptr(), Some(handler), std::ptr::null());
        if h.is_null() {
            return;
        }
        STATUS.store(h as usize, Ordering::Release);
        let stop = CreateEventW(std::ptr::null(), 1, 0, std::ptr::null());
        STOP.store(stop as usize, Ordering::Release);
        set_status(SERVICE_START_PENDING, 0);

        let (wtx, wrx) = channel::<()>();
        *WAKE.lock().unwrap_or_else(|e| e.into_inner()) = Some(wtx);
        let _ = std::thread::Builder::new().name("monitor".into()).spawn(move || monitor(wrx));
        let pipe_ok = start_pipe_server();
        if !pipe_ok {
            set_status(SERVICE_STOPPED, ERROR_PIPE_BUSY);
            return;
        }
        set_status(SERVICE_RUNNING, 0);
        WaitForSingleObject(stop, INFINITE);
        WAKE.lock().unwrap_or_else(|e| e.into_inner()).take();
        stop_helper(HELPER.lock().unwrap_or_else(|e| e.into_inner()).take());
        stop_helper(RECEIVER.lock().unwrap_or_else(|e| e.into_inner()).take());
        set_status(SERVICE_STOPPED, 0);
    }
}

/// Entry for `--unlock-service`. Returns when the service stops (the process then exits,
/// which also ends the pipe threads).
pub fn run_service() {
    let mut name = w(SERVICE_NAME);
    let table = [
        SERVICE_TABLE_ENTRYW { lpServiceName: name.as_mut_ptr(), lpServiceProc: Some(service_main) },
        SERVICE_TABLE_ENTRYW { lpServiceName: std::ptr::null_mut(), lpServiceProc: None },
    ];
    unsafe { StartServiceCtrlDispatcherW(table.as_ptr()) };
}

// ----- helper process management (service side) -----

struct Helper {
    process: usize,
    session: u32,
    /// Frames for the helper's stdin; dropping it closes stdin, which makes the helper exit.
    tx: SyncSender<Vec<u8>>,
    /// Status bytes the helper writes back after each unlock request.
    replies: Arc<Mutex<Receiver<u8>>>,
}

impl Helper {
    fn alive(&self) -> bool {
        unsafe { WaitForSingleObject(self.process as HANDLE, 0) == WAIT_TIMEOUT }
    }
}

static HELPER: Mutex<Option<Helper>> = Mutex::new(None);
/// v1.4.1: the sign-in screen receiver (see the module docs).
static RECEIVER: Mutex<Option<Helper>> = Mutex::new(None);
/// One unlock at a time.
static UNLOCKING: Mutex<()> = Mutex::new(());

fn stop_helper(h: Option<Helper>) {
    let Some(h) = h else { return };
    let process = h.process as HANDLE;
    drop(h); // closes stdin
    unsafe {
        if WaitForSingleObject(process, 2000) == WAIT_TIMEOUT {
            TerminateProcess(process, 1);
        }
        CloseHandle(process);
    }
}

fn console_locked() -> Option<u32> {
    let s = unsafe { WTSGetActiveConsoleSessionId() };
    (s != u32::MAX && (session_locked(s) || signin_state(s))).then_some(s)
}

/// Keeps exactly one helper alive while the console session is locked, and the sign-in
/// receiver while nobody is signed in.
fn monitor(wake: Receiver<()>) {
    let mut watch = Watch::default();
    loop {
        // Faster while waiting to start Pair Up for someone who just signed in.
        let wait = if watch.launch.is_some() { Duration::from_millis(500) } else { Duration::from_secs(2) };
        if let Err(std::sync::mpsc::RecvTimeoutError::Disconnected) = wake.recv_timeout(wait) {
            return;
        }
        ensure_helper();
        ensure_signin(&mut watch);
    }
}

#[derive(Default)]
struct Watch {
    /// Console session and whether someone was signed in to it, at the last check.
    last: Option<(u32, bool)>,
    /// Someone just signed in to this session: start their Pair Up (until this deadline).
    launch: Option<(u32, Instant)>,
    /// When the receiver was last started (a receiver that keeps dying, e.g. because the port
    /// is taken, is restarted at most every 10 s).
    receiver_started: Option<Instant>,
}

fn ensure_signin(st: &mut Watch) {
    let console = console_session();
    let user = console.is_some_and(session_has_user);
    {
        let want = if user { None } else { console };
        let mut g = RECEIVER.lock().unwrap_or_else(|e| e.into_inner());
        let keep = matches!((&*g, want), (Some(h), Some(s)) if h.session == s && h.alive());
        if !keep {
            let died_here = matches!((&*g, want), (Some(h), Some(s)) if h.session == s);
            let recent = st.receiver_started.is_some_and(|t| t.elapsed() < Duration::from_secs(10));
            if !(died_here && recent) {
                stop_helper(g.take());
                if let Some(s) = want {
                    *g = spawn_child(s, ARG_SIGNIN);
                    st.receiver_started = Some(Instant::now());
                }
            }
        }
    }
    if let Some(c) = console {
        if user && st.last == Some((c, false)) {
            st.launch = Some((c, Instant::now() + Duration::from_secs(60)));
        }
        st.last = Some((c, user));
    }
    if let Some((s, until)) = st.launch {
        if console != Some(s) || Instant::now() > until || launch_tray(s) {
            st.launch = None;
        }
    }
}

/// Reads the signed-in user's "Start with Windows" entry: Some(Some(exe)) = start it,
/// Some(None) = it's off (or disabled in Task Manager), None = not readable yet (retry).
fn user_autostart_exe(tok: HANDLE) -> Option<Option<std::path::PathBuf>> {
    use windows_sys::Win32::System::Registry::*;
    unsafe {
        if ImpersonateLoggedOnUser(tok) == 0 {
            return None;
        }
        let mut hk: HKEY = std::ptr::null_mut();
        let rc = RegOpenCurrentUser(KEY_READ, &mut hk);
        RevertToSelf();
        if rc != ERROR_SUCCESS {
            return None;
        }
        let mut buf = [0u16; 1024];
        let mut size = (buf.len() * 2) as u32;
        let rc = RegGetValueW(
            hk,
            w(crate::tray::RUN_KEY).as_ptr(),
            w(crate::tray::RUN_VALUE).as_ptr(),
            RRF_RT_REG_SZ,
            std::ptr::null_mut(),
            buf.as_mut_ptr() as *mut _,
            &mut size,
        );
        let mut approved = [0u8; 16];
        let mut asize = approved.len() as u32;
        let arc = RegGetValueW(
            hk,
            w(crate::tray::APPROVED_KEY).as_ptr(),
            w(crate::tray::RUN_VALUE).as_ptr(),
            RRF_RT_REG_BINARY,
            std::ptr::null_mut(),
            approved.as_mut_ptr() as *mut _,
            &mut asize,
        );
        RegCloseKey(hk);
        if rc != ERROR_SUCCESS {
            return Some(None);
        }
        if arc == ERROR_SUCCESS && crate::tray::approved_bytes_say_disabled(&approved[..(asize as usize).min(16)]) {
            return Some(None);
        }
        let n = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
        Some(run_command_exe(&String::from_utf16_lossy(&buf[..n])))
    }
}

/// The exe of a Run command such as `"C:\...\PairUp.exe" --autostart`. Only an existing
/// .exe counts.
pub fn run_command_exe(cmd: &str) -> Option<std::path::PathBuf> {
    let cmd = cmd.trim();
    let path = match cmd.strip_prefix('"') {
        Some(rest) => rest.split('"').next()?,
        None => cmd.split(' ').next()?,
    };
    let p = std::path::PathBuf::from(path);
    let is_exe = p.extension().is_some_and(|e| e.eq_ignore_ascii_case("exe"));
    (is_exe && p.is_file()).then_some(p)
}

/// Two exe files have the same bytes (the user's copy is the version installed in Program Files).
fn same_bytes(a: &std::path::Path, b: &std::path::Path) -> bool {
    match (std::fs::read(a), std::fs::read(b)) {
        (Ok(x), Ok(y)) => x == y,
        _ => false,
    }
}

/// The full (elevated) token of `tok`'s user: Some((token, must_close)), or None when this
/// user isn't an administrator.
unsafe fn admin_token(tok: HANDLE) -> Option<(HANDLE, bool)> {
    unsafe {
        let mut n = 0u32;
        let mut elev: TOKEN_ELEVATION = std::mem::zeroed();
        if GetTokenInformation(tok, TokenElevation, &mut elev as *mut _ as *mut _, std::mem::size_of::<TOKEN_ELEVATION>() as u32, &mut n) != 0
            && elev.TokenIsElevated != 0
        {
            return Some((tok, false)); // UAC is off: the token already has full rights
        }
        let mut ty: TOKEN_ELEVATION_TYPE = 0;
        if GetTokenInformation(tok, TokenElevationType, &mut ty as *mut _ as *mut _, 4, &mut n) == 0 || ty != TokenElevationTypeLimited {
            return None; // a standard user: nothing to elevate to
        }
        // As SYSTEM (SeTcbPrivilege) this is a primary token that can start processes.
        let mut linked: TOKEN_LINKED_TOKEN = std::mem::zeroed();
        if GetTokenInformation(tok, TokenLinkedToken, &mut linked as *mut _ as *mut _, std::mem::size_of::<TOKEN_LINKED_TOKEN>() as u32, &mut n) == 0
            || linked.LinkedToken.is_null()
        {
            return None;
        }
        Some((linked.LinkedToken, true))
    }
}

/// Starts `exe args` with `tok` on the user's normal desktop, with that user's environment.
unsafe fn start_as(tok: HANDLE, exe: &std::path::Path, args: &str) -> bool {
    use windows_sys::Win32::System::Environment::{CreateEnvironmentBlock, DestroyEnvironmentBlock};
    unsafe {
        let mut env: *mut core::ffi::c_void = std::ptr::null_mut();
        if CreateEnvironmentBlock(&mut env, tok, 0) == 0 {
            env = std::ptr::null_mut();
        }
        let mut desktop = w("winsta0\\default");
        let mut si: STARTUPINFOW = std::mem::zeroed();
        si.cb = std::mem::size_of::<STARTUPINFOW>() as u32;
        si.lpDesktop = desktop.as_mut_ptr();
        let app = w(&exe.display().to_string());
        let mut cmd = w(&format!("\"{}\" {args}", exe.display()));
        let dir = exe.parent().map(|d| w(&d.display().to_string()));
        let mut pi: PROCESS_INFORMATION = std::mem::zeroed();
        let ok = CreateProcessAsUserW(
            tok,
            app.as_ptr(),
            cmd.as_mut_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            0,
            CREATE_UNICODE_ENVIRONMENT,
            env,
            dir.as_ref().map_or(std::ptr::null(), |d| d.as_ptr()),
            &si,
            &mut pi,
        ) != 0;
        if !env.is_null() {
            DestroyEnvironmentBlock(env);
        }
        if ok {
            CloseHandle(pi.hThread);
            CloseHandle(pi.hProcess);
        }
        ok
    }
}

/// Starts the Program Files copy as administrator in `session`. Returns an MSG_LAUNCH status.
fn launch_elevated(session: u32) -> u8 {
    let Some(exe) = installed_exe().filter(|e| e.is_file()) else { return ST_FAILED };
    unsafe {
        let mut tok: HANDLE = std::ptr::null_mut();
        if WTSQueryUserToken(session, &mut tok) == 0 {
            return ST_FAILED;
        }
        let st = match admin_token(tok) {
            None => ST_NOT_LOCKED, // 1: this user can't be elevated
            Some((admin, close)) => {
                let args = format!("{} {}", ARG_FROM_SERVICE, crate::tray::ARG_AUTOSTART);
                let ok = start_as(admin, &exe, &args);
                if close {
                    CloseHandle(admin);
                }
                if ok { ST_TYPED } else { ST_FAILED }
            }
        };
        CloseHandle(tok);
        st
    }
}

/// Starts the user's Pair Up in `session` right after sign-in: as administrator from the
/// Program Files copy when it is the same version, else their own copy as the user.
/// Returns true when done (started, or "Start with Windows" is off), false to try again.
fn launch_tray(session: u32) -> bool {
    unsafe {
        let mut tok: HANDLE = std::ptr::null_mut();
        if WTSQueryUserToken(session, &mut tok) == 0 {
            return false;
        }
        let exe = match user_autostart_exe(tok) {
            None => {
                CloseHandle(tok);
                return false;
            }
            Some(None) => {
                CloseHandle(tok);
                return true;
            }
            Some(Some(e)) => e,
        };
        let current = installed_exe().is_some_and(|i| same_bytes(&i, &exe));
        if current && launch_elevated(session) == ST_TYPED {
            CloseHandle(tok);
            return true;
        }
        // --autostart: quietly exits if the Run key copy got there first (and the other way round).
        let ok = start_as(tok, &exe, crate::tray::ARG_AUTOSTART);
        CloseHandle(tok);
        ok
    }
}

/// Starts / stops the helper to match the lock state. Returns the helper's channels when one
/// is running in a locked console session.
fn ensure_helper() -> Option<(SyncSender<Vec<u8>>, Arc<Mutex<Receiver<u8>>>)> {
    let locked = console_locked();
    let mut g = HELPER.lock().unwrap_or_else(|e| e.into_inner());
    let keep = matches!((&*g, locked), (Some(h), Some(s)) if h.session == s && h.alive());
    if !keep {
        stop_helper(g.take());
        if let Some(s) = locked {
            *g = spawn_child(s, ARG_HELPER);
        }
    }
    g.as_ref().map(|h| (h.tx.clone(), h.replies.clone()))
}

/// Starts this exe with `arg` as SYSTEM in `session` on its Winlogon desktop, with stdin /
/// stdout pipes only the service holds (closing stdin makes it exit).
fn spawn_child(session: u32, arg: &str) -> Option<Helper> {
    let exe = std::env::current_exe().ok()?;
    unsafe {
        let mut own: HANDLE = std::ptr::null_mut();
        if OpenProcessToken(GetCurrentProcess(), TOKEN_ALL_ACCESS, &mut own) == 0 {
            return None;
        }
        let mut tok: HANDLE = std::ptr::null_mut();
        let dup_ok = DuplicateTokenEx(own, TOKEN_ALL_ACCESS, std::ptr::null(), SecurityImpersonation, TokenPrimary, &mut tok) != 0;
        CloseHandle(own);
        if !dup_ok {
            return None;
        }
        // Same SYSTEM token, moved into the user's session so it can reach its Winlogon desktop.
        if SetTokenInformation(tok, TokenSessionId, &session as *const u32 as *const _, 4) == 0 {
            CloseHandle(tok);
            return None;
        }
        // Phase 1.2: --signin-receiver runs with a low-privilege restricted token (all privileges
        // stripped) and forwards input/unlock requests to the SYSTEM broker over the pipe.
        if arg == ARG_SIGNIN {
            let mut restricted: HANDLE = std::ptr::null_mut();
            if CreateRestrictedToken(tok, DISABLE_MAX_PRIVILEGE, 0, std::ptr::null(), 0, std::ptr::null(), 0, std::ptr::null(), &mut restricted) != 0 {
                CloseHandle(tok);
                tok = restricted;
            }
        }
        let sa = SECURITY_ATTRIBUTES {
            nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: std::ptr::null_mut(),
            bInheritHandle: 1,
        };
        let (mut in_r, mut in_w, mut out_r, mut out_w): (HANDLE, HANDLE, HANDLE, HANDLE) =
            (std::ptr::null_mut(), std::ptr::null_mut(), std::ptr::null_mut(), std::ptr::null_mut());
        if CreatePipe(&mut in_r, &mut in_w, &sa, 64 * 1024) == 0 {
            CloseHandle(tok);
            return None;
        }
        if CreatePipe(&mut out_r, &mut out_w, &sa, 4096) == 0 {
            for h in [tok, in_r, in_w] {
                CloseHandle(h);
            }
            return None;
        }
        // Only the child's ends are inherited.
        SetHandleInformation(in_w, HANDLE_FLAG_INHERIT, 0);
        SetHandleInformation(out_r, HANDLE_FLAG_INHERIT, 0);

        let mut desktop = w("winsta0\\winlogon");
        let mut si: STARTUPINFOW = std::mem::zeroed();
        si.cb = std::mem::size_of::<STARTUPINFOW>() as u32;
        si.lpDesktop = desktop.as_mut_ptr();
        si.dwFlags = STARTF_USESTDHANDLES;
        si.hStdInput = in_r;
        si.hStdOutput = out_w;
        si.hStdError = out_w;
        let app = w(&exe.display().to_string());
        let mut cmd = w(&format!("\"{}\" {arg}", exe.display()));
        let mut pi: PROCESS_INFORMATION = std::mem::zeroed();
        let ok = CreateProcessAsUserW(
            tok,
            app.as_ptr(),
            cmd.as_mut_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            1,
            CREATE_NO_WINDOW,
            std::ptr::null(),
            std::ptr::null(),
            &si,
            &mut pi,
        ) != 0;
        CloseHandle(tok);
        CloseHandle(in_r);
        CloseHandle(out_w);
        if !ok {
            CloseHandle(in_w);
            CloseHandle(out_r);
            return None;
        }
        CloseHandle(pi.hThread);

        // Writer: stdin frames are len u32 + payload. Bounded so a stuck helper can't make
        // the service queue input forever; extra input is dropped.
        let (tx, rx) = sync_channel::<Vec<u8>>(256);
        let in_w = in_w as usize;
        let _ = std::thread::Builder::new().name("helper-in".into()).spawn(move || {
            let h = in_w as HANDLE;
            for mut frame in rx {
                let ok = write_all(h, &(frame.len() as u32).to_le_bytes()) && write_all(h, &frame);
                wipe(&mut frame);
                if !ok {
                    break;
                }
            }
            CloseHandle(h);
        });
        let (rtx, rrx) = channel::<u8>();
        let out_r = out_r as usize;
        let _ = std::thread::Builder::new().name("helper-out".into()).spawn(move || {
            let h = out_r as HANDLE;
            let mut b = [0u8; 1];
            let mut n = 0u32;
            while ReadFile(h, b.as_mut_ptr(), 1, &mut n, std::ptr::null_mut()) != 0 && n == 1 {
                if rtx.send(b[0]).is_err() {
                    break;
                }
            }
            CloseHandle(h);
        });
        Some(Helper { process: pi.hProcess as usize, session, tx, replies: Arc::new(Mutex::new(rrx)) })
    }
}

fn write_all(h: HANDLE, mut b: &[u8]) -> bool {
    while !b.is_empty() {
        let mut n = 0u32;
        if unsafe { WriteFile(h, b.as_ptr(), b.len() as u32, &mut n, std::ptr::null_mut()) } == 0 || n == 0 {
            return false;
        }
        b = &b[n as usize..];
    }
    true
}

fn read_exact(h: HANDLE, b: &mut [u8]) -> bool {
    let mut got = 0;
    while got < b.len() {
        let mut n = 0u32;
        let ok = unsafe { ReadFile(h, b[got..].as_mut_ptr(), (b.len() - got) as u32, &mut n, std::ptr::null_mut()) };
        if ok == 0 || n == 0 {
            return false;
        }
        got += n as usize;
    }
    true
}

/// Asks the helper to type `secret` on the lock screen. Returns a UNLOCK_REPLY status.
fn service_unlock(secret: &[u8]) -> u8 {
    let _one = UNLOCKING.lock().unwrap_or_else(|e| e.into_inner());
    if console_locked().is_none() {
        return ST_NOT_LOCKED;
    }
    let Some((tx, replies)) = ensure_helper() else { return ST_FAILED };
    let replies = replies.lock().unwrap_or_else(|e| e.into_inner());
    while replies.try_recv().is_ok() {} // stale answers from a timed-out request
    let mut frame = Vec::with_capacity(1 + secret.len());
    frame.push(MSG_UNLOCK);
    frame.extend_from_slice(secret);
    if tx.try_send(frame).is_err() {
        return ST_FAILED;
    }
    match replies.recv_timeout(Duration::from_secs(10)) {
        Ok(s) if s <= ST_FAILED => s,
        _ => ST_FAILED,
    }
}

// ----- pipe server (service side) -----

static CLIENTS: AtomicUsize = AtomicUsize::new(0);
const MAX_CLIENTS: usize = 8;

/// SYSTEM: full. Interactive users: read + write data + read/write attributes, but NOT
/// FILE_CREATE_PIPE_INSTANCE (which GENERIC_WRITE would include): users can't add their own
/// server instances to our pipe name.
const PIPE_SDDL: &str = "D:(A;;GA;;;SY)(A;;0x12018b;;;IU)";

fn create_instance(first: bool) -> HANDLE {
    unsafe {
        let mut sd: PSECURITY_DESCRIPTOR = std::ptr::null_mut();
        if ConvertStringSecurityDescriptorToSecurityDescriptorW(w(PIPE_SDDL).as_ptr(), SDDL_REVISION_1, &mut sd, std::ptr::null_mut()) == 0 {
            return INVALID_HANDLE_VALUE;
        }
        let sa = SECURITY_ATTRIBUTES {
            nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: sd,
            bInheritHandle: 0,
        };
        let mode = PIPE_ACCESS_DUPLEX | if first { FILE_FLAG_FIRST_PIPE_INSTANCE } else { 0 };
        let h = CreateNamedPipeW(
            w(PIPE_NAME).as_ptr(),
            mode,
            PIPE_TYPE_MESSAGE | PIPE_READMODE_MESSAGE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS,
            PIPE_UNLIMITED_INSTANCES,
            512,
            MAX_MSG as u32,
            0,
            &sa,
        );
        LocalFree(sd as _);
        h
    }
}

/// Creates the pipe (failing if someone else already owns the name) and serves clients.
fn start_pipe_server() -> bool {
    let first = create_instance(true);
    if first == INVALID_HANDLE_VALUE {
        return false;
    }
    let first = first as usize;
    std::thread::Builder::new()
        .name("pipe".into())
        .spawn(move || {
            let mut h = first as HANDLE;
            loop {
                let connected = unsafe { ConnectNamedPipe(h, std::ptr::null_mut()) } != 0
                    || unsafe { GetLastError() } == ERROR_PIPE_CONNECTED;
                // Next instance first, so the name is never free for someone else to take.
                let next = create_instance(false);
                if connected && CLIENTS.fetch_add(1, Ordering::AcqRel) < MAX_CLIENTS {
                    let c = h as usize;
                    let spawned = std::thread::Builder::new().name("pipe-client".into()).spawn(move || {
                        serve_client(c as HANDLE);
                        CLIENTS.fetch_sub(1, Ordering::AcqRel);
                    });
                    if spawned.is_err() {
                        CLIENTS.fetch_sub(1, Ordering::AcqRel);
                    }
                } else {
                    if connected {
                        CLIENTS.fetch_sub(1, Ordering::AcqRel);
                    }
                    unsafe {
                        DisconnectNamedPipe(h);
                        CloseHandle(h);
                    }
                }
                if next == INVALID_HANDLE_VALUE {
                    std::thread::sleep(Duration::from_secs(1));
                    h = create_instance(false);
                    if h == INVALID_HANDLE_VALUE {
                        continue;
                    }
                } else {
                    h = next;
                }
            }
        })
        .is_ok()
}

fn serve_client(h: HANDLE) {
    unsafe {
        // Only the user sitting at this PC (the console session) may drive its lock screen.
        let mut sid = u32::MAX;
        let console = WTSGetActiveConsoleSessionId();
        if GetNamedPipeClientSessionId(h, &mut sid) != 0 && sid == console {
            let mut buf = [0u8; PIPE_REQ_SIZE];
            loop {
                let mut n = 0u32;
                let ok = ReadFile(h, buf.as_mut_ptr(), buf.len() as u32, &mut n, std::ptr::null_mut()) != 0;
                if !ok {
                    if GetLastError() == ERROR_MORE_DATA {
                        let mut junk = [0u8; 1024];
                        while ReadFile(h, junk.as_mut_ptr(), junk.len() as u32, &mut n, std::ptr::null_mut()) == 0
                            && GetLastError() == ERROR_MORE_DATA
                        {}
                        continue;
                    }
                    break;
                }
                let Some(mut req) = PipeRequest::from_bytes(&buf[..n as usize]) else {
                    wipe(&mut buf);
                    let mut w = 0u32;
                    WriteFile(h, &ST_FAILED, 1, &mut w, std::ptr::null_mut());
                    FlushFileBuffers(h);
                    continue;
                };
                wipe(&mut buf);
                match req.kind {
                    PIPE_KIND_INPUT => {
                        if let Some(ev) = req.into_ev() {
                            let tx = HELPER.lock().unwrap_or_else(|e| e.into_inner()).as_ref().map(|h| h.tx.clone());
                            if let Some(tx) = tx {
                                let encoded = lockinput::encode(&[ev]);
                                let mut frame = Vec::with_capacity(1 + encoded.len());
                                frame.push(MSG_INPUT);
                                frame.extend_from_slice(&encoded);
                                let _ = tx.try_send(frame);
                            }
                        }
                    }
                    PIPE_KIND_UNLOCK => {
                        let len = req.secret_len as usize;
                        let status = service_unlock(&req.secret[..len]);
                        wipe(&mut req.secret);
                        let mut w = 0u32;
                        WriteFile(h, &status, 1, &mut w, std::ptr::null_mut());
                        FlushFileBuffers(h);
                    }
                    _ => {}
                }
            }
        }
        DisconnectNamedPipe(h);
        CloseHandle(h);
    }
}

use windows_sys::Win32::Storage::FileSystem::FlushFileBuffers;

// ---------- helper process (`--lock-helper`, SYSTEM on the Winlogon desktop) ----------

/// Switches this thread to the current input desktop if, and only if, the session is locked
/// and that desktop is Winlogon. Every batch of input goes through this check.
struct Gate {
    session: u32,
    current: HDESK,
    /// Sign-in receiver: "nobody signed in" instead of "locked".
    signin: bool,
}

impl Gate {
    /// The session is in the state where input may go to Winlogon.
    fn locked(&self) -> bool {
        session_locked(self.session) || signin_state(self.session)
    }

    fn check(&mut self) -> bool {
        if !self.locked() {
            return false;
        }
        unsafe {
            let d = OpenInputDesktop(0, 0, GENERIC_ALL);
            if d.is_null() {
                return false;
            }
            if !desktop_name(d).eq_ignore_ascii_case("Winlogon") || SetThreadDesktop(d) == 0 {
                CloseDesktop(d);
                return false;
            }
            if !self.current.is_null() {
                CloseDesktop(self.current);
            }
            self.current = d;
        }
        true
    }
}

/// Wake display, lift the lock curtain (VK_UP avoids submitting an already-open empty PIN box
/// with Enter), wait, type the secret as real VK keystrokes for LogonUI, then Enter.
fn type_secret(gate: &mut Gate, secret: &str) -> u8 {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::VkKeyScanW;
    if !gate.check() {
        return if gate.locked() { ST_FAILED } else { ST_NOT_LOCKED };
    }
    // Wake the display if it was off, then dismiss the lock curtain with Up arrow.
    lockinput::apply(&Ev::Move(1, 1));
    std::thread::sleep(Duration::from_millis(100));
    lockinput::apply(&Ev::Tap(0x26)); // VK_UP
    std::thread::sleep(Duration::from_millis(1200));
    if !gate.check() {
        return ST_FAILED;
    }
    for ch in secret.chars() {
        if !gate.check() {
            return ST_TYPED; // unlocked mid-way (e.g. auto-submitting PIN)
        }
        let scan = unsafe { VkKeyScanW(ch as u16) };
        if scan != -1 {
            let vk = (scan & 0xFF) as u16;
            let mods = (scan >> 8) & 0xFF;
            let mut vks = Vec::with_capacity(4);
            if mods & 1 != 0 {
                vks.push(0x10); // VK_SHIFT
            }
            if mods & 2 != 0 {
                vks.push(0x11); // VK_CONTROL
            }
            if mods & 4 != 0 {
                vks.push(0x12); // VK_MENU
            }
            if vks.is_empty() {
                lockinput::apply(&Ev::Tap(vk));
            } else {
                vks.push(vk);
                lockinput::apply(&Ev::Combo(vks));
            }
        } else {
            let mut s = ch.to_string();
            lockinput::apply(&Ev::Text(s.clone()));
            wipe(unsafe { s.as_bytes_mut() });
        }
        std::thread::sleep(Duration::from_millis(15));
    }
    std::thread::sleep(Duration::from_millis(300));
    // A PIN unlocks by itself after its last digit; then Enter must not reach the desktop.
    if gate.check() {
        lockinput::apply(&Ev::Tap(0x0D));
    }
    ST_TYPED
}

/// Entry for `--lock-helper`. Exits when stdin closes (service stopped it) or breaks.
pub fn run_helper() -> u32 {
    use windows_sys::Win32::System::Console::{GetStdHandle, STD_INPUT_HANDLE, STD_OUTPUT_HANDLE};
    crate::lockclient::set_direct();
    unsafe {
        windows_sys::Win32::UI::HiDpi::SetProcessDpiAwarenessContext(windows_sys::Win32::UI::HiDpi::DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    }
    let (stdin, stdout) = unsafe { (GetStdHandle(STD_INPUT_HANDLE), GetStdHandle(STD_OUTPUT_HANDLE)) };
    if stdin.is_null() || stdin == INVALID_HANDLE_VALUE {
        return 3;
    }
    let mut gate = Gate { session: own_session(), current: std::ptr::null_mut(), signin: false };
    loop {
        let mut len = [0u8; 4];
        if !read_exact(stdin, &mut len) {
            return 0;
        }
        let len = u32::from_le_bytes(len) as usize;
        if len == 0 || len > MAX_MSG {
            return 3;
        }
        let mut frame = vec![0u8; len];
        if !read_exact(stdin, &mut frame) {
            return 0;
        }
        match frame[0] {
            MSG_INPUT => {
                if gate.check() {
                    for ev in lockinput::decode(&frame[1..]) {
                        lockinput::apply(&ev);
                    }
                }
            }
            MSG_UNLOCK => {
                let status = match std::str::from_utf8(&frame[1..]) {
                    Ok(s) if !s.is_empty() => type_secret(&mut gate, s),
                    _ => ST_FAILED,
                };
                if !stdout.is_null() && stdout != INVALID_HANDLE_VALUE {
                    write_all(stdout, &[status]);
                }
            }
            _ => {}
        }
        wipe(&mut frame);
    }
}

/// Entry for `--signin-receiver` (SYSTEM, Winlogon desktop of a console session nobody is
/// signed in to). Answers paired phones until the service closes stdin.
pub fn run_signin() -> u32 {
    use windows_sys::Win32::System::Console::{GetStdHandle, STD_INPUT_HANDLE};
    crate::lockclient::set_signin();
    unsafe {
        windows_sys::Win32::UI::HiDpi::SetProcessDpiAwarenessContext(windows_sys::Win32::UI::HiDpi::DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    }
    let stdin = unsafe { GetStdHandle(STD_INPUT_HANDLE) };
    if stdin.is_null() || stdin == INVALID_HANDLE_VALUE {
        return 3;
    }
    // Someone signed in or the service stopped: stdin closes, exit at once (frees the port).
    let stdin = stdin as usize;
    let _ = std::thread::Builder::new().name("stdin".into()).spawn(move || {
        let mut b = [0u8; 64];
        let mut n = 0u32;
        while unsafe { ReadFile(stdin as HANDLE, b.as_mut_ptr(), b.len() as u32, &mut n, std::ptr::null_mut()) } != 0 {}
        std::process::exit(0);
    });
    let Some(profiles) = profiles_dir() else { return 4 };
    let cfg = crate::config::Config::load_signin(&profiles);
    crate::server::run_signin(cfg);
    5 // couldn't listen on the port
}

#[cfg(test)]
mod tests {
    #[test]
    fn run_command_parsing() {
        let me = std::env::current_exe().unwrap();
        assert_eq!(super::run_command_exe(&format!("\"{}\" --autostart", me.display())), Some(me.clone()));
        assert_eq!(super::run_command_exe(&format!("\"{}\"", me.display())), Some(me.clone()));
        assert_eq!(super::run_command_exe("\"C:\\nope\\missing.exe\" --autostart"), None);
        assert_eq!(super::run_command_exe("\"C:\\Windows\\win.ini\""), None);
        assert_eq!(super::run_command_exe(""), None);
    }

    #[test]
    fn wipe_clears() {
        let mut b = *b"1234";
        super::wipe(&mut b);
        assert_eq!(b, [0; 4]);
    }

    #[test]
    fn pipe_request_rejects_invalid_payloads() {
        assert!(super::PipeRequest::from_bytes(&[0u8; 10]).is_none());
        let mut bad_magic = [0u8; super::PIPE_REQ_SIZE];
        assert!(super::PipeRequest::from_bytes(&bad_magic).is_none());
        bad_magic[..4].copy_from_slice(&super::PIPE_MAGIC.to_le_bytes());
        assert!(super::PipeRequest::from_bytes(&bad_magic).is_none());

        let mut req = super::PipeRequest::unlock(b"1234").expect("valid unlock");
        let bytes = req.to_bytes();
        let parsed = super::PipeRequest::from_bytes(&bytes).expect("roundtrip unlock");
        assert_eq!(parsed.kind, super::PIPE_KIND_UNLOCK);
        assert_eq!(&parsed.secret[..parsed.secret_len as usize], b"1234");
        req.secret_len = (super::MAX_SECRET + 1) as u16;
        assert!(super::PipeRequest::from_bytes(&req.to_bytes()).is_none());
    }

    #[test]
    fn local_ip_guard() {
        use std::net::IpAddr;
        assert!(super::is_local_ip("127.0.0.1".parse::<IpAddr>().unwrap()));
        assert!(super::is_local_ip("192.168.1.25".parse::<IpAddr>().unwrap()));
        assert!(super::is_local_ip("10.0.0.5".parse::<IpAddr>().unwrap()));
        assert!(super::is_local_ip("172.16.0.12".parse::<IpAddr>().unwrap()));
        assert!(super::is_local_ip("169.254.10.2".parse::<IpAddr>().unwrap()));
        assert!(super::is_local_ip("fe80::1".parse::<IpAddr>().unwrap()));
        assert!(super::is_local_ip("fd00::1".parse::<IpAddr>().unwrap()));
        // CGNAT / Tailscale and public IPs must be rejected.
        assert!(!super::is_local_ip("100.64.0.1".parse::<IpAddr>().unwrap()));
        assert!(!super::is_local_ip("100.127.255.254".parse::<IpAddr>().unwrap()));
        assert!(!super::is_local_ip("8.8.8.8".parse::<IpAddr>().unwrap()));
        assert!(!super::is_local_ip("2001:4860:4860::8888".parse::<IpAddr>().unwrap()));
    }

    #[test]
    fn rate_limit_locks_after_five_failures() {
        let mut lim = super::UnlockRateLimit::new();
        let t0 = std::time::Instant::now();
        for _ in 0..4 {
            lim.record(42, super::ST_FAILED, t0);
            assert!(!lim.is_locked(42, t0));
        }
        // Non-failure statuses must not count.
        lim.record(42, super::ST_NOT_LOCKED, t0);
        lim.record(42, super::ST_NOT_LOCAL, t0);
        assert!(!lim.is_locked(42, t0));
        // 5th failure locks for 15 minutes.
        lim.record(42, super::ST_FAILED, t0);
        assert!(lim.is_locked(42, t0 + std::time::Duration::from_secs(60)));
        assert!(!lim.is_locked(42, t0 + std::time::Duration::from_secs(15 * 60 + 1)));
        // Success clears failures.
        lim.record(42, super::ST_FAILED, t0);
        lim.record(42, super::ST_TYPED, t0);
        assert!(!lim.is_locked(42, t0));
    }

    #[test]
    fn checks_do_not_crash() {
        // The test runner is not locked; nothing here may report a lock or need admin rights.
        assert!(!super::session_locked(super::own_session()));
        let _ = super::service_installed();
        let _ = super::service_pid();
        assert!(super::installed_exe().unwrap().ends_with("PairUp\\PairUpUnlock.exe"));
    }
}

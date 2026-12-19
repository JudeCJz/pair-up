//! Lock screen control: a small Windows service that lets paired phones use the touchpad and
//! keyboard on the lock screen, and type the PIN / password for one-tap unlock.
//!
//! Why a service: Windows shows the lock screen on the secure "Winlogon" desktop. No normal user
//! program (not even an elevated one) may send input there; only SYSTEM processes on that desktop
//! can. So:
//!
//! - `PCRemoteUnlock` service (LocalSystem, auto start) runs a copy of this exe from
//!   `C:\Program Files\PCRemote\PCRemoteUnlock.exe` (only admins can replace it).
//! - While the console session is locked it keeps one helper (`--lock-helper`, SYSTEM, on
//!   `winsta0\winlogon` in that session) alive. The helper reads events from its stdin (an
//!   anonymous pipe only the service holds) and injects them with SendInput.
//! - The tray app talks to the service through `\\.\pipe\PCRemoteLockScreen`. The pipe allows
//!   SYSTEM and interactive users only, the service accepts clients from the console session
//!   only, and the tray checks that the pipe really belongs to the service before sending.
//!
//! Safety rule enforced by the helper before EVERY batch: the session is locked (WTS flags) and
//! the input desktop is "Winlogon". Otherwise the input is dropped. This keeps it from ever
//! typing into a UAC prompt or an elevated window, which also live on secure desktops or need
//! admin rights.

use crate::lockinput::{self, Ev};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc::{channel, sync_channel, Receiver, Sender, SyncSender};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Security::Authorization::{ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1};
use windows_sys::Win32::Security::*;
use windows_sys::Win32::Storage::FileSystem::{ReadFile, WriteFile, FILE_FLAG_FIRST_PIPE_INSTANCE, PIPE_ACCESS_DUPLEX};
use windows_sys::Win32::System::Pipes::*;
use windows_sys::Win32::System::RemoteDesktop::*;
use windows_sys::Win32::System::Services::*;
use windows_sys::Win32::System::StationsAndDesktops::*;
use windows_sys::Win32::System::Threading::*;

pub const SERVICE_NAME: &str = "PCRemoteUnlock";
const SERVICE_DISPLAY: &str = "PC Remote lock screen control";
const SERVICE_DESC: &str = "Lets phones paired with PC Remote use the touchpad and keyboard on the Windows lock screen. \
                            Only active while this PC is locked.";
pub const PIPE_NAME: &str = r"\\.\pipe\PCRemoteLockScreen";
pub const EXE_NAME: &str = "PCRemoteUnlock.exe";

pub const ARG_SERVICE: &str = "--unlock-service";
pub const ARG_HELPER: &str = "--lock-helper";
pub const ARG_INSTALL: &str = "--lockscreen-install";
pub const ARG_REMOVE: &str = "--lockscreen-remove";

/// Pipe message kinds (first byte), tray -> service.
pub const MSG_INPUT: u8 = b'I';
pub const MSG_UNLOCK: u8 = b'U';

/// UNLOCK_REPLY status codes (see PROTOCOL.md).
pub const ST_TYPED: u8 = 0;
pub const ST_NOT_LOCKED: u8 = 1;
pub const ST_NOT_SET_UP: u8 = 2;
pub const ST_FAILED: u8 = 3;

pub const MAX_SECRET: usize = 128;
/// Largest pipe message (an input batch with a long text).
pub const MAX_MSG: usize = 8192;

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

/// `C:\Program Files\PCRemote` from the known-folder database (not %ProgramFiles%, which the
/// calling user could change).
fn install_dir() -> Option<std::path::PathBuf> {
    use windows_sys::Win32::UI::Shell::{SHGetKnownFolderPath, FOLDERID_ProgramFiles};
    unsafe {
        let mut p: windows_sys::core::PWSTR = std::ptr::null_mut();
        if SHGetKnownFolderPath(&FOLDERID_ProgramFiles, 0, std::ptr::null_mut(), &mut p) != 0 || p.is_null() {
            return None;
        }
        let mut n = 0;
        while *p.add(n) != 0 {
            n += 1;
        }
        let s = String::from_utf16_lossy(std::slice::from_raw_parts(p, n));
        windows::Win32::System::Com::CoTaskMemFree(Some(p as _));
        Some(std::path::PathBuf::from(s).join("PCRemote"))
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
        if std::fs::create_dir_all(&dir).is_err() || !copy_with_retry(&me, &dst) {
            return EXIT_COPY;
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
    (s != u32::MAX && session_locked(s)).then_some(s)
}

/// Keeps exactly one helper alive while the console session is locked.
fn monitor(wake: Receiver<()>) {
    loop {
        match wake.recv_timeout(Duration::from_secs(2)) {
            Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => return,
            _ => {}
        }
        ensure_helper();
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
            *g = spawn_helper(s);
        }
    }
    g.as_ref().map(|h| (h.tx.clone(), h.replies.clone()))
}

fn spawn_helper(session: u32) -> Option<Helper> {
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
        let mut cmd = w(&format!("\"{}\" {ARG_HELPER}", exe.display()));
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
            let mut buf = vec![0u8; MAX_MSG];
            loop {
                let mut n = 0u32;
                let ok = ReadFile(h, buf.as_mut_ptr(), buf.len() as u32, &mut n, std::ptr::null_mut()) != 0;
                if !ok {
                    if GetLastError() == ERROR_MORE_DATA {
                        // Oversized message: drain and ignore it.
                        let mut junk = [0u8; 1024];
                        while ReadFile(h, junk.as_mut_ptr(), junk.len() as u32, &mut n, std::ptr::null_mut()) == 0
                            && GetLastError() == ERROR_MORE_DATA
                        {}
                        continue;
                    }
                    break;
                }
                let msg = &mut buf[..n as usize];
                match msg.first() {
                    Some(&MSG_INPUT) => {
                        // Locked or not is re-checked by the helper; no helper = not locked.
                        let tx = HELPER.lock().unwrap_or_else(|e| e.into_inner()).as_ref().map(|h| h.tx.clone());
                        if let Some(tx) = tx {
                            let _ = tx.try_send(msg.to_vec());
                        }
                    }
                    Some(&MSG_UNLOCK) if msg.len() > 1 && msg.len() <= 1 + MAX_SECRET => {
                        let status = service_unlock(&msg[1..]);
                        wipe(msg);
                        let mut w = 0u32;
                        WriteFile(h, &status, 1, &mut w, std::ptr::null_mut());
                        FlushFileBuffers(h);
                    }
                    Some(&MSG_UNLOCK) => {
                        wipe(msg);
                        let mut w = 0u32;
                        WriteFile(h, &ST_FAILED, 1, &mut w, std::ptr::null_mut());
                    }
                    _ => {}
                }
            }
            wipe(&mut buf);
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
}

impl Gate {
    fn check(&mut self) -> bool {
        if !session_locked(self.session) {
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

/// Space (lift the lock curtain), wait, clear the box, the secret, Enter.
fn type_secret(gate: &mut Gate, secret: &str) -> u8 {
    if !gate.check() {
        return if session_locked(gate.session) { ST_FAILED } else { ST_NOT_LOCKED };
    }
    lockinput::apply(&Ev::Tap(0x20));
    std::thread::sleep(Duration::from_millis(700));
    if !gate.check() {
        return ST_FAILED;
    }
    // If the box was already showing, the Space went into it: select all and delete.
    lockinput::apply(&Ev::Combo(vec![0x11, 0x41]));
    lockinput::apply(&Ev::Tap(0x08));
    std::thread::sleep(Duration::from_millis(50));
    let mut buf = [0u8; 4];
    for ch in secret.chars() {
        // Re-checked per character: if Windows unlocks (PIN auto-submit), stop at once.
        if !gate.check() {
            return ST_FAILED;
        }
        lockinput::apply(&Ev::Text(ch.encode_utf8(&mut buf).to_string()));
        std::thread::sleep(Duration::from_millis(15));
    }
    wipe(&mut buf);
    std::thread::sleep(Duration::from_millis(150));
    // A PIN may have unlocked by itself already; then Enter must not reach the desktop.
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
    let mut gate = Gate { session: own_session(), current: std::ptr::null_mut() };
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

#[cfg(test)]
mod tests {
    #[test]
    fn wipe_clears() {
        let mut b = *b"1234";
        super::wipe(&mut b);
        assert_eq!(b, [0; 4]);
    }

    #[test]
    fn checks_do_not_crash() {
        // The test runner is not locked; nothing here may report a lock or need admin rights.
        assert!(!super::session_locked(super::own_session()));
        let _ = super::service_installed();
        let _ = super::service_pid();
        assert!(super::installed_exe().unwrap().ends_with("PCRemote\\PCRemoteUnlock.exe"));
    }
}

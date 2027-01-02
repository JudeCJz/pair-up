//! Tray side of lock screen control (the service side is unlock.rs).
//!
//! While this Windows session is locked, mouse and keyboard input from the phone can't be sent
//! with SendInput from here; it goes to the PairUpUnlock service instead, which hands it to
//! its helper on the lock screen. When the session isn't locked nothing changes.

use crate::lockinput::Ev;
use crate::unlock::{self, wipe, ST_FAILED, ST_NOT_SET_UP};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{sync_channel, SyncSender};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Storage::FileSystem::*;
use windows_sys::Win32::System::Pipes::{GetNamedPipeServerProcessId, WaitNamedPipeW};
use windows_sys::Win32::System::StationsAndDesktops::{CloseDesktop, OpenInputDesktop, DESKTOP_READOBJECTS};

/// Set in the helper process: it injects input itself and must never route it back.
static DIRECT: AtomicBool = AtomicBool::new(false);

pub fn set_direct() {
    DIRECT.store(true, Ordering::Release);
}

/// v1.4.1: set in the sign-in screen receiver (SYSTEM, on the Winlogon desktop, nobody signed
/// in). Input is injected directly, but only while [unlock::signin_gate_ok] holds.
static SIGNIN: AtomicBool = AtomicBool::new(false);

pub fn set_signin() {
    DIRECT.store(true, Ordering::Release);
    SIGNIN.store(true, Ordering::Release);
}

pub fn signin_mode() -> bool {
    SIGNIN.load(Ordering::Acquire)
}

struct Cache {
    locked: Option<(Instant, bool)>,
    installed: Option<(Instant, bool)>,
}

static CACHE: Mutex<Cache> = Mutex::new(Cache { locked: None, installed: None });

/// Locked = Windows says so AND our input desktop is no longer "Default" (on the lock screen
/// a user program can't open the input desktop at all). Both must agree, so a wrong reading
/// never takes normal input away.
fn locked_now() -> bool {
    if !unlock::session_locked(unlock::own_session()) {
        return false;
    }
    unsafe {
        let d = OpenInputDesktop(0, 0, DESKTOP_READOBJECTS);
        if d.is_null() {
            return true;
        }
        let default = unlock::desktop_name(d).eq_ignore_ascii_case("Default");
        CloseDesktop(d);
        !default
    }
}

fn cached(slot: fn(&mut Cache) -> &mut Option<(Instant, bool)>, ttl: Duration, read: fn() -> bool) -> bool {
    {
        let mut c = CACHE.lock().unwrap_or_else(|e| e.into_inner());
        if let Some((at, v)) = *slot(&mut c) {
            if at.elapsed() < ttl {
                return v;
            }
        }
    }
    let v = read(); // outside the lock: it talks to the system
    *slot(&mut CACHE.lock().unwrap_or_else(|e| e.into_inner())) = Some((Instant::now(), v));
    v
}

/// Session locked right now (refreshed every 500 ms).
pub fn locked() -> bool {
    cached(|c| &mut c.locked, Duration::from_millis(500), locked_now)
}

/// The lock screen service is installed (refreshed every 5 s). Drives CAP_UNLOCK.
pub fn installed() -> bool {
    cached(|c| &mut c.installed, Duration::from_secs(5), unlock::service_installed)
}

/// Called by every input function. Returns true when the event was sent to the lock screen
/// service instead (the caller must then not use SendInput).
pub fn route(ev: impl FnOnce() -> Ev) -> bool {
    if SIGNIN.load(Ordering::Acquire) {
        if !unlock::signin_gate_ok() {
            return true;
        }
        for req in encode_requests(&ev()) {
            let _ = sender().try_send(req);
        }
        return true;
    }
    if DIRECT.load(Ordering::Acquire) || !locked() || !installed() {
        return false;
    }
    // Never blocks the network thread: if the service is slow, extra input is dropped.
    for req in encode_requests(&ev()) {
        let _ = sender().try_send(req);
    }
    true
}

fn encode_requests(ev: &Ev) -> Vec<unlock::PipeRequest> {
    let mut out = Vec::new();
    let mut base = unlock::PipeRequest::zeroed();
    base.kind = unlock::PIPE_KIND_INPUT;
    match ev {
        Ev::Move(x, y) => {
            base.ev_tag = 1;
            base.v1 = *x as i32;
            base.v2 = *y as i32;
            out.push(base);
        }
        Ev::Abs(x, y) => {
            base.ev_tag = 2;
            base.v1 = *x as i32;
            base.v2 = *y as i32;
            out.push(base);
        }
        Ev::Button(b, down) => {
            base.ev_tag = 3;
            base.b0 = *b;
            base.b1 = *down as u8;
            out.push(base);
        }
        Ev::Scroll(v, h) => {
            base.ev_tag = 4;
            base.v1 = *v as i32;
            base.v2 = *h as i32;
            out.push(base);
        }
        Ev::Key(vk, down) => {
            base.ev_tag = 5;
            base.v1 = *vk as i32;
            base.b0 = *down as u8;
            out.push(base);
        }
        Ev::Tap(vk) => {
            base.ev_tag = 6;
            base.v1 = *vk as i32;
            out.push(base);
        }
        Ev::Combo(vks) => {
            let n = vks.len().min(8);
            if n > 0 {
                base.ev_tag = 7;
                base.b0 = n as u8;
                for (i, &vk) in vks[..n].iter().enumerate() {
                    base.combo_vks[i] = vk;
                }
                out.push(base);
            }
        }
        Ev::Text(s) => {
            for unit in s.encode_utf16() {
                let mut r = base;
                r.ev_tag = 8;
                r.v1 = unit as i32;
                out.push(r);
            }
        }
    }
    out
}

fn sender() -> &'static SyncSender<unlock::PipeRequest> {
    static TX: OnceLock<SyncSender<unlock::PipeRequest>> = OnceLock::new();
    TX.get_or_init(|| {
        let (tx, rx) = sync_channel::<unlock::PipeRequest>(256);
        let _ = std::thread::Builder::new().name("lock-input".into()).spawn(move || {
            let mut conn: Option<Pipe> = None;
            let mut last_try: Option<Instant> = None;
            for req in rx {
                if conn.is_none() && last_try.is_none_or(|t| t.elapsed() > Duration::from_secs(1)) {
                    last_try = Some(Instant::now());
                    conn = connect(false).ok();
                }
                if let Some(p) = &conn {
                    let mut msg = req.to_bytes();
                    let mut n = 0u32;
                    let ok = unsafe { WriteFile(p.0, msg.as_ptr(), msg.len() as u32, &mut n, std::ptr::null_mut()) } != 0;
                    wipe(&mut msg);
                    if !ok {
                        conn = None; // service restarted: reconnect on the next event
                    }
                }
            }
        });
        tx
    })
}

struct Pipe(HANDLE);
impl Drop for Pipe {
    fn drop(&mut self) {
        unsafe { CloseHandle(self.0) };
    }
}

/// Opens the service pipe and makes sure the PairUpUnlock service is the one serving it
/// (another program could have created a pipe with the same name). Err = UNLOCK status.
fn connect(overlapped: bool) -> Result<Pipe, u8> {
    let name = unlock::w(unlock::PIPE_NAME);
    let mut h = INVALID_HANDLE_VALUE;
    for _ in 0..3 {
        // Identification level only: the server can't act as this user.
        let flags = SECURITY_SQOS_PRESENT | SECURITY_IDENTIFICATION | if overlapped { FILE_FLAG_OVERLAPPED } else { 0 };
        h = unsafe {
            CreateFileW(name.as_ptr(), GENERIC_READ | FILE_WRITE_DATA, 0, std::ptr::null(), OPEN_EXISTING, flags, std::ptr::null_mut())
        };
        if h != INVALID_HANDLE_VALUE {
            break;
        }
        match unsafe { GetLastError() } {
            ERROR_PIPE_BUSY => unsafe {
                WaitNamedPipeW(name.as_ptr(), 1500);
            },
            ERROR_FILE_NOT_FOUND => return Err(ST_NOT_SET_UP),
            _ => return Err(ST_FAILED),
        }
    }
    if h == INVALID_HANDLE_VALUE {
        return Err(ST_FAILED);
    }
    let p = Pipe(h);
    let mut pid = 0u32;
    let ok = unsafe { GetNamedPipeServerProcessId(p.0, &mut pid) } != 0;
    if !ok || pid == 0 || pid != unlock::service_pid() {
        return Err(ST_FAILED);
    }
    Ok(p)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn not_routed_when_unlocked() {
        // The test runner's session isn't locked: input must go the normal way.
        assert!(!route(|| Ev::Tap(0x41)));
    }
}

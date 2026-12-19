//! Task manager stream: the phone asks for the process list and can end a task.
//! Only runs while a phone has the stream open; nothing is measured otherwise.
//!
//! Requests (one per frame) and replies:
//!   [0]           list  -> [0] count u16, per process: pid u32, cpu_tenths u16, mem_mb u32,
//!                          app u8, name (u16 len + UTF-8), title (u16 len + UTF-8)
//!   [1] pid u32   end   -> [0] ok, [1] failed / protected, [0xFF] power controls off

use crate::stream::Secure;
use crate::Shared;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::{CloseHandle, FILETIME, HWND, INVALID_HANDLE_VALUE, LPARAM};
use windows_sys::Win32::System::Diagnostics::ToolHelp::{
    CreateToolhelp32Snapshot, Process32FirstW, Process32NextW, PROCESSENTRY32W, TH32CS_SNAPPROCESS,
};
use windows_sys::Win32::System::ProcessStatus::{K32GetProcessMemoryInfo, PROCESS_MEMORY_COUNTERS};
use windows_sys::Win32::System::Threading::{
    GetProcessTimes, GetSystemTimes, OpenProcess, TerminateProcess, PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_TERMINATE,
};

/// Never ended from the phone: killing these crashes or logs out Windows, or cuts the phone off.
const PROTECTED: &[&str] = &[
    "csrss", "wininit", "winlogon", "lsass", "smss", "services", "svchost", "fontdrvhost", "dwm", "msmpeng",
    "system", "registry", "pcremoteunlock",
];

/// CPU is measured over at least this long (a fresh list waits for it once).
const SAMPLE: Duration = Duration::from_millis(400);

#[derive(Clone, Debug, PartialEq)]
pub struct Proc {
    pub pid: u32,
    /// Share of the whole machine x10 (125 = 12.5 %).
    pub cpu_tenths: u16,
    pub mem_mb: u32,
    pub app: bool,
    pub name: String,
    pub title: String,
}

/// One reading of every process's CPU time, to diff against the next one.
struct Times {
    at: Instant,
    system: u64,
    /// pid -> (creation time, kernel + user time). Creation time catches reused pids.
    procs: HashMap<u32, (u64, u64)>,
}

struct Raw {
    pid: u32,
    name: String,
    created: u64,
    cpu: u64,
    mem_mb: u32,
}

fn ft(t: FILETIME) -> u64 {
    ((t.dwHighDateTime as u64) << 32) | t.dwLowDateTime as u64
}

fn system_time() -> u64 {
    unsafe {
        let (mut idle, mut kernel, mut user) = (std::mem::zeroed(), std::mem::zeroed(), std::mem::zeroed());
        if GetSystemTimes(&mut idle, &mut kernel, &mut user) == 0 {
            return 0;
        }
        // Kernel time includes idle time, so kernel + user = all cores' time that passed.
        ft(kernel) + ft(user)
    }
}

/// `notepad.exe` -> `notepad` (case kept, only a trailing .exe removed).
pub fn display_name(exe: &str) -> String {
    match exe.len().checked_sub(4) {
        Some(n) if exe.is_char_boundary(n) && exe[n..].eq_ignore_ascii_case(".exe") => exe[..n].to_string(),
        _ => exe.to_string(),
    }
}

/// True for processes the phone may never end.
pub fn is_protected(pid: u32, name: &str, own_pid: u32) -> bool {
    if pid == 0 || pid == 4 || pid == own_pid {
        return true;
    }
    let n = display_name(name.trim()).to_ascii_lowercase();
    PROTECTED.contains(&n.as_str())
}

/// Every process in the system (pid, exe name). Empty on failure.
fn snapshot() -> Vec<(u32, String)> {
    let mut out = Vec::new();
    unsafe {
        let snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
        if snap == INVALID_HANDLE_VALUE || snap.is_null() {
            return out;
        }
        let mut e: PROCESSENTRY32W = std::mem::zeroed();
        e.dwSize = std::mem::size_of::<PROCESSENTRY32W>() as u32;
        let mut ok = Process32FirstW(snap, &mut e) != 0;
        while ok {
            let len = e.szExeFile.iter().position(|&c| c == 0).unwrap_or(e.szExeFile.len());
            out.push((e.th32ProcessID, String::from_utf16_lossy(&e.szExeFile[..len])));
            ok = Process32NextW(snap, &mut e) != 0;
        }
        CloseHandle(snap);
    }
    out
}

/// Reads CPU time and working set. Processes we may not open (other users, protected ones)
/// still appear, with zeros.
fn read_all() -> Vec<Raw> {
    snapshot()
        .into_iter()
        .filter(|(pid, _)| *pid != 0) // "System Idle Process" is not a real process
        .map(|(pid, name)| {
            let mut raw = Raw { pid, name, created: 0, cpu: 0, mem_mb: 0 };
            unsafe {
                let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
                if !h.is_null() {
                    let (mut c, mut x, mut k, mut u) =
                        (std::mem::zeroed(), std::mem::zeroed(), std::mem::zeroed(), std::mem::zeroed());
                    if GetProcessTimes(h, &mut c, &mut x, &mut k, &mut u) != 0 {
                        raw.created = ft(c);
                        raw.cpu = ft(k) + ft(u);
                    }
                    let mut m: PROCESS_MEMORY_COUNTERS = std::mem::zeroed();
                    m.cb = std::mem::size_of::<PROCESS_MEMORY_COUNTERS>() as u32;
                    if K32GetProcessMemoryInfo(h, &mut m, m.cb) != 0 {
                        raw.mem_mb = (m.WorkingSetSize / (1024 * 1024)) as u32;
                    }
                    CloseHandle(h);
                }
            }
            raw
        })
        .collect()
}

/// pid -> title of its first visible, unowned, titled top-level window (what the taskbar shows).
fn window_titles() -> HashMap<u32, String> {
    use windows_sys::Win32::Graphics::Dwm::{DwmGetWindowAttribute, DWMWA_CLOAKED};
    use windows_sys::Win32::UI::WindowsAndMessaging::*;
    unsafe extern "system" fn each(hwnd: HWND, lp: LPARAM) -> windows_sys::core::BOOL {
        let map = &mut *(lp as *mut HashMap<u32, String>);
        unsafe {
            if IsWindowVisible(hwnd) == 0 || !GetWindow(hwnd, GW_OWNER).is_null() {
                return 1;
            }
            if GetWindowLongPtrW(hwnd, GWL_EXSTYLE) as u32 & WS_EX_TOOLWINDOW != 0 {
                return 1;
            }
            // Suspended store apps keep "visible" but cloaked windows; they aren't on screen.
            let mut cloaked: u32 = 0;
            if DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED as u32, &mut cloaked as *mut u32 as *mut _, 4) == 0 && cloaked != 0 {
                return 1;
            }
            let mut buf = [0u16; 256];
            let n = GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32);
            if n <= 0 {
                return 1;
            }
            let mut pid = 0u32;
            GetWindowThreadProcessId(hwnd, &mut pid);
            if pid != 0 {
                map.entry(pid).or_insert_with(|| String::from_utf16_lossy(&buf[..n as usize]));
            }
        }
        1
    }
    let mut map: HashMap<u32, String> = HashMap::new();
    unsafe {
        EnumWindows(Some(each), &mut map as *mut _ as LPARAM);
    }
    map
}

/// CPU share x10 of `delta` process time over `system` machine time, capped at 100 %.
pub fn cpu_tenths(delta: u64, system: u64) -> u16 {
    if system == 0 {
        return 0;
    }
    ((delta as u128 * 1000 / system as u128).min(1000)) as u16
}

pub struct Tasks {
    prev: Option<Times>,
}

impl Tasks {
    pub fn new() -> Tasks {
        Tasks { prev: None }
    }

    fn times(raws: &[Raw]) -> Times {
        Times {
            at: Instant::now(),
            system: system_time(),
            procs: raws.iter().map(|r| (r.pid, (r.created, r.cpu))).collect(),
        }
    }

    /// Current processes sorted by CPU, then memory.
    pub fn list(&mut self) -> Vec<Proc> {
        // Without a recent reading the CPU column would be empty: take one and wait briefly.
        if self.prev.as_ref().map_or(true, |p| p.at.elapsed() > Duration::from_secs(10)) {
            self.prev = Some(Self::times(&read_all()));
            std::thread::sleep(SAMPLE);
        }
        let raws = read_all();
        let now = Self::times(&raws);
        let prev = self.prev.take().unwrap();
        let sys = now.system.saturating_sub(prev.system);
        let titles = window_titles();
        let mut out: Vec<Proc> = raws
            .into_iter()
            .map(|r| {
                let delta = match prev.procs.get(&r.pid) {
                    Some(&(created, cpu)) if created == r.created => r.cpu.saturating_sub(cpu),
                    _ => 0, // new process (or the pid was reused) since the last reading
                };
                let title = titles.get(&r.pid).cloned();
                Proc {
                    pid: r.pid,
                    cpu_tenths: cpu_tenths(delta, sys),
                    mem_mb: r.mem_mb,
                    app: title.is_some(),
                    name: display_name(&r.name),
                    title: title.unwrap_or_default(),
                }
            })
            .collect();
        self.prev = Some(now);
        sort(&mut out);
        out
    }
}

pub fn sort(v: &mut [Proc]) {
    v.sort_by(|a, b| {
        b.cpu_tenths
            .cmp(&a.cpu_tenths)
            .then(b.mem_mb.cmp(&a.mem_mb))
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
    });
}

/// Appends u16 length + UTF-8, cut at a character boundary to at most `max` bytes.
fn put_str(out: &mut Vec<u8>, s: &str, max: usize) {
    let mut end = s.len().min(max);
    while !s.is_char_boundary(end) {
        end -= 1;
    }
    out.extend_from_slice(&(end as u16).to_le_bytes());
    out.extend_from_slice(&s.as_bytes()[..end]);
}

pub fn encode(list: &[Proc]) -> Vec<u8> {
    let n = list.len().min(u16::MAX as usize);
    let mut out = Vec::with_capacity(3 + n * 48);
    out.push(0);
    out.extend_from_slice(&(n as u16).to_le_bytes());
    for p in &list[..n] {
        out.extend_from_slice(&p.pid.to_le_bytes());
        out.extend_from_slice(&p.cpu_tenths.to_le_bytes());
        out.extend_from_slice(&p.mem_mb.to_le_bytes());
        out.push(p.app as u8);
        put_str(&mut out, &p.name, 128);
        put_str(&mut out, &p.title, 200);
    }
    out
}

/// Ends one process. Returns the reply byte: 0 ok, 1 failed / protected.
fn end_task(pid: u32) -> u8 {
    let own = std::process::id();
    // Look the name up fresh: the phone's list may be seconds old.
    let Some((_, name)) = snapshot().into_iter().find(|(p, _)| *p == pid) else { return 1 };
    if is_protected(pid, &name, own) {
        return 1;
    }
    unsafe {
        let h = OpenProcess(PROCESS_TERMINATE, 0, pid);
        if h.is_null() {
            return 1;
        }
        let ok = TerminateProcess(h, 1) != 0;
        CloseHandle(h);
        if ok { 0 } else { 1 }
    }
}

pub fn serve(mut s: Secure, shared: &Arc<Mutex<Shared>>) -> std::io::Result<()> {
    let mut tasks = Tasks::new();
    loop {
        let req = s.recv()?;
        let reply = match req.first() {
            Some(0) => encode(&tasks.list()),
            Some(1) => {
                // The tray switch can change while the stream is open: check it every time.
                let allowed = shared.lock().unwrap().cfg.power_allowed;
                match req.get(1..5) {
                    _ if !allowed => vec![0xFF],
                    Some(b) => vec![end_task(u32::from_le_bytes(b.try_into().unwrap()))],
                    None => vec![1],
                }
            }
            _ => vec![1],
        };
        s.send(&reply)?;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn protected_names() {
        let own = 4242;
        assert!(is_protected(0, "anything.exe", own));
        assert!(is_protected(4, "System", own));
        assert!(is_protected(own, "PCRemote.exe", own));
        for n in ["csrss.exe", "WININIT.EXE", "winlogon", "lsass.exe", "smss.exe", "services.exe", "svchost.exe", "fontdrvhost.exe", "dwm.exe", "MsMpEng.exe"] {
            assert!(is_protected(1000, n, own), "{n}");
        }
        assert!(!is_protected(1000, "notepad.exe", own));
        assert!(!is_protected(1000, "svchost2.exe", own));
        assert_eq!(display_name("Code.exe"), "Code");
        assert_eq!(display_name("exe"), "exe");
        assert_eq!(display_name("a.EXE"), "a");
    }

    #[test]
    fn cpu_math() {
        assert_eq!(cpu_tenths(125, 1000), 125);
        assert_eq!(cpu_tenths(5, 0), 0);
        assert_eq!(cpu_tenths(2000, 1000), 1000);
    }

    #[test]
    fn encodes_list() {
        let mut v = vec![
            Proc { pid: 7, cpu_tenths: 5, mem_mb: 10, app: false, name: "b".into(), title: String::new() },
            Proc { pid: 9, cpu_tenths: 125, mem_mb: 300, app: true, name: "Code".into(), title: "main.rs - é".into() },
        ];
        sort(&mut v);
        assert_eq!(v[0].pid, 9);
        let b = encode(&v);
        let mut r = crate::proto::Reader::new(&b);
        assert_eq!(r.u8(), Some(0));
        assert_eq!(r.u16(), Some(2));
        assert_eq!(r.u32(), Some(9));
        assert_eq!(r.u16(), Some(125));
        assert_eq!(r.u32(), Some(300));
        assert_eq!(r.u8(), Some(1));
        let n = r.u16().unwrap() as usize;
        assert_eq!(r.take(n), Some(b"Code".as_slice()));
        let n = r.u16().unwrap() as usize;
        assert_eq!(std::str::from_utf8(r.take(n).unwrap()).unwrap(), "main.rs - é");
        assert_eq!(r.u32(), Some(7));
        assert_eq!(r.u16(), Some(5));
        assert_eq!(r.u32(), Some(10));
        assert_eq!(r.u8(), Some(0));
        assert_eq!(r.u16(), Some(1));
        assert_eq!(r.take(1), Some(b"b".as_slice()));
        assert_eq!(r.u16(), Some(0));
        assert!(r.rest().is_empty());
    }

    #[test]
    fn long_strings_cut_on_char_boundary() {
        let mut out = Vec::new();
        put_str(&mut out, "ééé", 5); // 6 bytes, cut to 4
        assert_eq!(&out[..2], &4u16.to_le_bytes());
        assert_eq!(std::str::from_utf8(&out[2..]).unwrap(), "éé");
    }

    #[test]
    fn lists_real_processes() {
        let mut t = Tasks::new();
        let list = t.list();
        assert!(list.iter().any(|p| p.pid == std::process::id()), "own process missing");
        assert!(list.windows(2).all(|w| w[0].cpu_tenths >= w[1].cpu_tenths));
    }
}

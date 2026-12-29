//! Remote terminal stream (kind 29): PowerShell or cmd in Windows pseudo consoles (ConPTY).
//!
//! The shells live here, not in the phone's connection: a session keeps running (and keeps its
//! recent output) while nobody looks at it, and several screens can show the same one, the phone
//! and a window on the PC.
//!
//! First phone frame:
//!   `[10]`                       list -> `[0] count u8`, per session `id u32, shell u8 (0 PowerShell,
//!                                1 cmd), on_pc u8, age_min u32, last line (u16 len + UTF-8)`; repeatable
//!   `[13, id u32]`               end it -> `[0]` / `[1]`; repeatable
//!   `[14, id u32]`               show it in a window on the PC -> `[0]` / `[1]`; repeatable
//!   `[15]`                       list running laptop consoles -> `[0] count u8`, per item
//!                                `pid u32, kind u8 (0 PowerShell, 1 cmd, 2 other), title (u16 len + UTF-8)`; repeatable
//!   `[16, pid u32, cols u16, rows u16]`  snatch/link running laptop console -> `[0, id u32]`, then attached; `[1] + UTF-8 error`
//!   `[11, shell, cols u16, rows u16]`  new session, `[12, id u32, cols u16, rows u16]` open one
//!                                -> `[0, id u32]`, then attached; `[1] + UTF-8 error`
//!   `[0 or 1 = shell, cols, rows]`     1.5.0 phones: attached to a new one that ends with the stream
//!                                -> `[0]`
//!   `[0xFF]` = turned off in the tray.
//! Attached, phone to PC: `[1] + UTF-8` keyboard input (Enter = `\r`, Ctrl+C = 0x03),
//! `[2, cols u16, rows u16]` this screen's size. PC to phone: `[1] + UTF-8` output (VT sequences,
//! never cut inside a character), `[3, cols u16, rows u16]` the console's size from here on,
//! `[4]` end of the replayed output, `[2]` the shell ended.
//!
//! One console has one size: the screen used last (typed in, opened, resized) decides it.

use crate::proto::Reader;
use crate::stream::Secure;
use std::collections::VecDeque;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::mpsc::{sync_channel, Receiver, SyncSender, TrySendError};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Storage::FileSystem::{ReadFile, WriteFile};
use windows_sys::Win32::System::Console::*;
use windows_sys::Win32::System::Pipes::CreatePipe;
use windows_sys::Win32::System::Threading::*;

/// PSReadLine redraws the whole line on every key; without it the output stays small and simple.
const POWERSHELL: &str =
    "powershell.exe -NoLogo -NoExit -Command \"Remove-Module PSReadLine -ErrorAction SilentlyContinue\"";
const CMD: &str = "cmd.exe";

struct Pty {
    con: HPCON,
    input: HANDLE,
    output: HANDLE,
    process: HANDLE,
    pid: u32,
}

fn coord(cols: u16, rows: u16) -> COORD {
    COORD { X: cols.clamp(20, 400) as i16, Y: rows.clamp(5, 200) as i16 }
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(Some(0)).collect()
}

fn start(cmdline: &str, cols: u16, rows: u16) -> Result<Pty, String> {
    unsafe {
        let (mut in_r, mut in_w): (HANDLE, HANDLE) = (null_mut(), null_mut());
        let (mut out_r, mut out_w): (HANDLE, HANDLE) = (null_mut(), null_mut());
        if CreatePipe(&mut in_r, &mut in_w, null(), 0) == 0 {
            return Err("Can't create a pipe".into());
        }
        if CreatePipe(&mut out_r, &mut out_w, null(), 0) == 0 {
            CloseHandle(in_r);
            CloseHandle(in_w);
            return Err("Can't create a pipe".into());
        }
        let mut con: HPCON = std::mem::zeroed();
        let hr = CreatePseudoConsole(coord(cols, rows), in_r, out_w, 0, &mut con);
        // The console holds its own copies of these ends.
        CloseHandle(in_r);
        CloseHandle(out_w);
        if hr < 0 {
            CloseHandle(in_w);
            CloseHandle(out_r);
            return Err(format!("Can't create a console (0x{hr:08X})"));
        }

        let mut len = 0usize;
        InitializeProcThreadAttributeList(null_mut(), 1, 0, &mut len);
        let mut attrs = vec![0usize; len.div_ceil(std::mem::size_of::<usize>())];
        let list = attrs.as_mut_ptr() as LPPROC_THREAD_ATTRIBUTE_LIST;
        let mut pi: PROCESS_INFORMATION = std::mem::zeroed();
        let mut ok = false;
        if InitializeProcThreadAttributeList(list, 1, 0, &mut len) != 0 {
            if UpdateProcThreadAttribute(
                list,
                0,
                PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE as usize,
                con as *const _,
                std::mem::size_of::<HPCON>(),
                null_mut(),
                null(),
            ) != 0
            {
                let mut si: STARTUPINFOEXW = std::mem::zeroed();
                si.StartupInfo.cb = std::mem::size_of::<STARTUPINFOEXW>() as u32;
                // Explicit null std handles: the child must use the pseudo console, not ours.
                si.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
                si.lpAttributeList = list;
                let mut cmd = wide(cmdline);
                let home = std::env::var("USERPROFILE").ok().map(|h| wide(&h));
                // "Ignore Ctrl+C" is inherited from whatever started Pair Up; without this the
                // phone's Ctrl+C could never stop a program.
                SetConsoleCtrlHandler(None, 0);
                ok = CreateProcessW(
                    null(),
                    cmd.as_mut_ptr(),
                    null(),
                    null(),
                    0,
                    EXTENDED_STARTUPINFO_PRESENT,
                    null(),
                    home.as_ref().map_or(null(), |h| h.as_ptr()),
                    &si.StartupInfo,
                    &mut pi,
                ) != 0;
            }
            DeleteProcThreadAttributeList(list);
        }
        if !ok {
            let e = GetLastError();
            CloseHandle(out_r);
            CloseHandle(in_w);
            ClosePseudoConsole(con);
            return Err(format!("Can't start the shell (error {e})"));
        }
        CloseHandle(pi.hThread);
        Ok(Pty { con, input: in_w, output: out_r, process: pi.hProcess, pid: pi.dwProcessId })
    }
}

fn write_all(h: HANDLE, mut data: &[u8]) -> bool {
    while !data.is_empty() {
        let mut n = 0u32;
        if unsafe { WriteFile(h, data.as_ptr(), data.len() as u32, &mut n, null_mut()) } == 0 || n == 0 {
            return false;
        }
        data = &data[n as usize..];
    }
    true
}

/// How many bytes of `b` can be sent now without cutting a UTF-8 character in half.
fn whole_chars(b: &[u8]) -> usize {
    for back in 1..=b.len().min(3) {
        let c = b[b.len() - back];
        if c & 0xC0 == 0x80 {
            continue; // continuation byte: look further back for its lead
        }
        let need = match c {
            0xC0..=0xDF => 2,
            0xE0..=0xEF => 3,
            0xF0..=0xF7 => 4,
            _ => 1,
        };
        return if need > back { b.len() - back } else { b.len() };
    }
    b.len()
}

const MAX_SESSIONS: usize = 12;
/// Output kept per session for screens that open it later.
const KEEP: usize = 512 * 1024;

enum Entry {
    Data(Vec<u8>),
    Size(u16, u16),
}

struct Client {
    id: u32,
    tx: SyncSender<Vec<u8>>,
    want: (u16, u16),
    /// The window on the PC.
    pc: bool,
}

struct State {
    size: (u16, u16),
    log: VecDeque<Entry>,
    log_bytes: usize,
    /// Console size where the kept output begins.
    first_size: (u16, u16),
    clients: Vec<Client>,
    closed: bool,
}

pub struct Session {
    id: u32,
    shell: u8,
    pid: u32,
    started: Instant,
    con: usize,
    input: Mutex<usize>,
    snatch_tx: Option<Mutex<std::process::ChildStdin>>,
    process: Mutex<usize>,
    st: Mutex<State>,
}

static SESSIONS: Mutex<Vec<Arc<Session>>> = Mutex::new(Vec::new());
static NEXT: AtomicU32 = AtomicU32::new(1);

/// Shells are running (an automatic update must not end them).
pub fn active() -> bool {
    !SESSIONS.lock().unwrap().is_empty()
}

fn find(id: u32) -> Option<Arc<Session>> {
    SESSIONS.lock().unwrap().iter().find(|s| s.id == id).cloned()
}

fn size_frame(kind: u8, (c, r): (u16, u16)) -> Vec<u8> {
    let mut f = vec![kind];
    f.extend_from_slice(&c.to_le_bytes());
    f.extend_from_slice(&r.to_le_bytes());
    f
}

impl State {
    fn push(&mut self, e: Entry) {
        if let Entry::Data(d) = &e {
            self.log_bytes += d.len();
        }
        self.log.push_back(e);
        while self.log_bytes > KEEP {
            match self.log.pop_front() {
                Some(Entry::Data(d)) => self.log_bytes -= d.len(),
                Some(Entry::Size(c, r)) => self.first_size = (c, r),
                None => break,
            }
        }
    }

    /// Hands `frame` to every screen. One that takes nothing for 3 s is dropped (it can open the
    /// session again and gets the output it missed).
    fn broadcast(&mut self, frame: &[u8]) {
        self.clients.retain(|c| {
            let mut f = frame.to_vec();
            let until = Instant::now() + Duration::from_secs(3);
            loop {
                match c.tx.try_send(f) {
                    Ok(()) => return true,
                    Err(TrySendError::Disconnected(_)) => return false,
                    Err(TrySendError::Full(_)) if Instant::now() > until => return false,
                    Err(TrySendError::Full(back)) => {
                        f = back;
                        std::thread::sleep(Duration::from_millis(5));
                    }
                }
            }
        });
    }
}

impl Session {
    fn create(shell: u8, cols: u16, rows: u16) -> Result<Arc<Session>, String> {
        let mut all = SESSIONS.lock().unwrap();
        if all.len() >= MAX_SESSIONS {
            return Err(format!("{MAX_SESSIONS} terminals are open already. End one first."));
        }
        let pty = start(if shell == 1 { CMD } else { POWERSHELL }, cols, rows)?;
        let s = Arc::new(Session {
            id: NEXT.fetch_add(1, Ordering::Relaxed),
            shell,
            pid: pty.pid,
            started: Instant::now(),
            con: pty.con as usize,
            input: Mutex::new(pty.input as usize),
            snatch_tx: None,
            process: Mutex::new(pty.process as usize),
            st: Mutex::new(State {
                size: (cols, rows),
                log: VecDeque::new(),
                log_bytes: 0,
                first_size: (cols, rows),
                clients: Vec::new(),
                closed: false,
            }),
        });
        // The console outlives the shell, so its output never ends by itself: watch the process.
        let w = s.clone();
        let proc_h = pty.process as usize;
        let _ = std::thread::Builder::new().name("term-wait".into()).spawn(move || {
            unsafe { WaitForSingleObject(proc_h as HANDLE, INFINITE) };
            // Not under the lock: closing waits for the reader, which needs it.
            w.st.lock().unwrap().closed = true;
            unsafe { ClosePseudoConsole(w.con as HPCON) };
        });
        let (r, out) = (s.clone(), pty.output as usize);
        let _ = std::thread::Builder::new().name("term-out".into()).spawn(move || r.pump(out as HANDLE));
        all.push(s.clone());
        Ok(s)
    }

    fn pump(&self, out: HANDLE) {
        let mut buf = [0u8; 8192];
        let mut have = 0usize; // bytes of an unfinished character kept from the last read
        loop {
            let mut n = 0u32;
            let ok = unsafe { ReadFile(out, buf[have..].as_mut_ptr(), (buf.len() - have) as u32, &mut n, null_mut()) };
            if ok == 0 || n == 0 {
                break;
            }
            let total = have + n as usize;
            let cut = whole_chars(&buf[..total]);
            if cut > 0 {
                let mut f = Vec::with_capacity(cut + 1);
                f.push(1);
                f.extend_from_slice(&buf[..cut]);
                let mut st = self.st.lock().unwrap();
                st.push(Entry::Data(buf[..cut].to_vec()));
                st.broadcast(&f);
            }
            buf.copy_within(cut..total, 0);
            have = total - cut;
        }
        SESSIONS.lock().unwrap().retain(|s| s.id != self.id);
        {
            let mut st = self.st.lock().unwrap();
            st.closed = true;
            st.broadcast(&[2]);
            st.clients.clear();
        }
        unsafe {
            CloseHandle(out);
            let mut i = self.input.lock().unwrap();
            CloseHandle(*i as HANDLE);
            *i = 0;
            let mut p = self.process.lock().unwrap();
            if *p != 0 {
                CloseHandle(*p as HANDLE);
                *p = 0;
            }
        }
    }

    fn resize(&self, st: &mut State, size: (u16, u16)) {
        if st.size == size || st.closed {
            return;
        }
        st.size = size;
        if self.con != 0 {
            unsafe { ResizePseudoConsole(self.con as HPCON, coord(size.0, size.1)) };
        } else if let Some(tx) = &self.snatch_tx {
            if let Ok(mut w) = tx.lock() {
                let _ = write_frame(&mut *w, &size_frame(2, size));
            }
        }
        st.push(Entry::Size(size.0, size.1));
        st.broadcast(&size_frame(3, size));
    }

    /// Adds a screen: what it must show first, then what comes.
    fn attach(&self, size: (u16, u16), pc: bool) -> (u32, Vec<Vec<u8>>, Receiver<Vec<u8>>) {
        let (tx, rx) = sync_channel(256);
        let id = NEXT.fetch_add(1, Ordering::Relaxed);
        let mut st = self.st.lock().unwrap();
        let mut replay = vec![size_frame(3, st.first_size)];
        for e in &st.log {
            match e {
                Entry::Size(c, r) => replay.push(size_frame(3, (*c, *r))),
                Entry::Data(d) => match replay.last_mut() {
                    Some(l) if l[0] == 1 && l.len() + d.len() < 60_000 => l.extend_from_slice(d),
                    _ => replay.push([&[1u8][..], d].concat()),
                },
            }
        }
        replay.push(vec![4]);
        st.clients.push(Client { id, tx, want: size, pc });
        self.resize(&mut st, size);
        (id, replay, rx)
    }

    fn detach(&self, client: u32) {
        let mut st = self.st.lock().unwrap();
        st.clients.retain(|c| c.id != client);
        if let Some(want) = st.clients.last().map(|c| c.want) {
            self.resize(&mut st, want);
        }
    }

    /// One frame from a screen: keyboard input or its new size.
    fn from_client(&self, client: u32, f: &[u8]) {
        match f.first() {
            Some(1) => {
                {
                    let mut st = self.st.lock().unwrap();
                    if let Some(want) = st.clients.iter().find(|c| c.id == client).map(|c| c.want) {
                        self.resize(&mut st, want);
                    }
                }
                if let Some(tx) = &self.snatch_tx {
                    if let Ok(mut w) = tx.lock() {
                        let _ = write_frame(&mut *w, f);
                    }
                } else {
                    let h = self.input.lock().unwrap();
                    if *h != 0 {
                        write_all(*h as HANDLE, &f[1..]);
                    }
                }
            }
            Some(2) => {
                let mut r = Reader::new(&f[1..]);
                if let (Some(c), Some(w)) = (r.u16(), r.u16()) {
                    let size = (c.clamp(20, 400), w.clamp(5, 200));
                    let mut st = self.st.lock().unwrap();
                    if let Some(cl) = st.clients.iter_mut().find(|c| c.id == client) {
                        cl.want = size;
                    }
                    self.resize(&mut st, size);
                }
            }
            _ => {}
        }
    }

    fn end(&self) {
        let st = self.st.lock().unwrap();
        if !st.closed {
            let p = self.process.lock().unwrap();
            if *p != 0 {
                unsafe { TerminateProcess(*p as HANDLE, 0) };
            }
        }
    }

    /// The last line with something on it, without escape sequences: a hint what runs there.
    fn last_line(&self) -> String {
        let st = self.st.lock().unwrap();
        let mut tail: Vec<&[u8]> = Vec::new();
        let mut n = 0;
        for e in st.log.iter().rev() {
            if let Entry::Data(d) = e {
                tail.push(d);
                n += d.len();
                if n > 2000 {
                    break;
                }
            }
        }
        tail.reverse();
        plain(&String::from_utf8_lossy(&tail.concat())).lines().rev().map(str::trim).find(|l| !l.is_empty()).unwrap_or("").chars().take(80).collect()
    }
}

/// Text without VT sequences.
fn plain(s: &str) -> String {
    let mut out = String::new();
    let mut it = s.chars().peekable();
    while let Some(c) = it.next() {
        if c != '\u{1b}' {
            if c == '\n' || !c.is_control() {
                out.push(c);
            }
            continue;
        }
        match it.next() {
            Some('[') => {
                let end = it.by_ref().find(|c| ('@'..='~').contains(c));
                if matches!(end, Some('H' | 'f')) {
                    out.push('\n');
                }
            }
            Some(']') => {
                while let Some(c) = it.next() {
                    if c == '\u{7}' || (c == '\u{1b}' && it.next().is_some()) {
                        break;
                    }
                }
            }
            _ => {}
        }
    }
    out
}

fn list() -> Vec<u8> {
    let all: Vec<Arc<Session>> = SESSIONS.lock().unwrap().clone();
    let mut out = vec![0, all.len() as u8];
    for s in all {
        out.extend_from_slice(&s.id.to_le_bytes());
        out.push(s.shell);
        out.push(s.st.lock().unwrap().clients.iter().any(|c| c.pc) as u8);
        out.extend_from_slice(&((s.started.elapsed().as_secs() / 60) as u32).to_le_bytes());
        let l = s.last_line();
        out.extend_from_slice(&(l.len() as u16).to_le_bytes());
        out.extend_from_slice(l.as_bytes());
    }
    out
}

pub fn serve(mut s: Secure, allowed: bool) -> std::io::Result<()> {
    loop {
        let f = s.recv()?;
        if !allowed {
            return s.send(&[0xFF]);
        }
        let mut r = Reader::new(&f);
        let op = r.u8().unwrap_or(0);
        let ok = |b: bool| if b { [0u8] } else { [1u8] };
        match op {
            10 => s.send(&list())?,
            13 => {
                let it = r.u32().and_then(find);
                it.iter().for_each(|x| x.end());
                // The answer means "gone": a list right after must not show it any more.
                for _ in 0..40 {
                    if it.as_ref().is_none_or(|x| find(x.id).is_none()) {
                        break;
                    }
                    std::thread::sleep(Duration::from_millis(25));
                }
                s.send(&ok(it.is_some()))?
            }
            14 => {
                let done = r.u32().and_then(find).is_some_and(show_on_pc);
                s.send(&ok(done))?
            }
            15 => s.send(&list_laptop_consoles())?,
            _ => {
                let made = match op {
                    12 => r.u32().and_then(find).ok_or_else(|| "That terminal has ended".to_string()),
                    11 => Ok(r.u8().unwrap_or(0)).and_then(|sh| Session::create(sh, 80, 30)),
                    16 => {
                        let pid = r.u32().unwrap_or(0);
                        let c = r.u16().unwrap_or(80).clamp(20, 400);
                        let rw = r.u16().unwrap_or(30).clamp(5, 200);
                        return match Session::snatch(pid, c, rw) {
                            Ok(x) => attached(s, x, (c, rw), false),
                            Err(e) => {
                                let mut out = vec![1];
                                out.extend_from_slice(e.as_bytes());
                                s.send(&out)
                            }
                        };
                    }
                    _ => Session::create(op, 80, 30),
                };
                let size = (r.u16().unwrap_or(80).clamp(20, 400), r.u16().unwrap_or(30).clamp(5, 200));
                return match made {
                    Ok(x) => attached(s, x, size, op < 10),
                    Err(e) => {
                        let mut out = vec![1];
                        out.extend_from_slice(e.as_bytes());
                        s.send(&out)
                    }
                };
            }
        }
    }
}

/// Runs one phone's view of a session until either side leaves.
fn attached(mut s: Secure, x: Arc<Session>, size: (u16, u16), old_phone: bool) -> std::io::Result<()> {
    let (me, replay, rx) = x.attach(size, false);
    let mut hello = vec![0];
    if !old_phone {
        hello.extend_from_slice(&x.id.to_le_bytes());
    }
    let r = (|| {
        s.send(&hello)?;
        let mut tx = s.try_clone()?;
        std::thread::Builder::new().name("term-tx".into()).spawn(move || {
            for f in replay.into_iter().chain(rx) {
                // 1.5.0 phones know output and "ended" only.
                if old_phone && !matches!(f[0], 1 | 2) {
                    continue;
                }
                if tx.send(&f).is_err() {
                    break;
                }
            }
            tx.shutdown(); // the shell ended, or this screen was dropped
        })?;
        while let Ok(f) = s.recv() {
            x.from_client(me, &f);
        }
        Ok(())
    })();
    x.detach(me);
    if old_phone {
        x.end();
    }
    r
}

// ---------------------------------------------------------------- the window on the PC

pub const ARG_VIEW: &str = "--term-view";

/// Opens the session in a console window. The window is a small copy of this exe ([run_viewer])
/// that talks to us through its own two pipes, so no other program can reach the shell.
fn show_on_pc(x: Arc<Session>) -> bool {
    use std::process::{Command, Stdio};
    if x.st.lock().unwrap().clients.iter().any(|c| c.pc) {
        return true;
    }
    let name = if x.shell == 1 { "Command Prompt" } else { "PowerShell" };
    let Ok(exe) = std::env::current_exe() else { return false };
    let child = Command::new(exe)
        .arg(ARG_VIEW)
        .arg(format!("{name} (Pair Up)"))
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn();
    let Ok(mut child) = child else { return false };
    let (Some(mut to), Some(mut from)) = (child.stdin.take(), child.stdout.take()) else { return false };
    // Its first frame is its size.
    let Some(size) = read_frame(&mut from).and_then(|f| {
        let mut r = Reader::new(f.get(1..)?);
        Some((r.u16()?.clamp(20, 400), r.u16()?.clamp(5, 200)))
    }) else {
        let _ = child.kill();
        return false;
    };
    let (me, replay, rx) = x.attach(size, true);
    let _ = std::thread::Builder::new().name("term-pc-tx".into()).spawn(move || {
        for f in replay.into_iter().chain(rx) {
            if write_frame(&mut to, &f).is_err() {
                break;
            }
        }
    });
    let _ = std::thread::Builder::new().name("term-pc-rx".into()).spawn(move || {
        while let Some(f) = read_frame(&mut from) {
            x.from_client(me, &f);
        }
        x.detach(me); // the window was closed: the shell goes on
        let _ = child.wait();
    });
    true
}

fn write_frame(w: &mut impl std::io::Write, f: &[u8]) -> std::io::Result<()> {
    w.write_all(&(f.len() as u32).to_le_bytes())?;
    w.write_all(f)?;
    w.flush()
}

fn read_frame(r: &mut impl std::io::Read) -> Option<Vec<u8>> {
    let mut n = [0u8; 4];
    r.read_exact(&mut n).ok()?;
    let n = u32::from_le_bytes(n) as usize;
    if n == 0 || n > 1 << 20 {
        return None;
    }
    let mut f = vec![0u8; n];
    r.read_exact(&mut f).ok()?;
    Some(f)
}

/// [ARG_VIEW] mode: a console window showing what comes in on stdin, sending keys to stdout.
pub fn run_viewer(title: &str) {
    use std::fs::File;
    use std::os::windows::io::FromRawHandle;
    use windows_sys::Win32::Storage::FileSystem::*;
    unsafe {
        // Before the console exists: it would replace these.
        let mut from = File::from_raw_handle(GetStdHandle(STD_INPUT_HANDLE) as _);
        let to = Arc::new(Mutex::new(File::from_raw_handle(GetStdHandle(STD_OUTPUT_HANDLE) as _)));
        if AllocConsole() == 0 {
            return;
        }
        let open = |n: &str| {
            CreateFileW(wide(n).as_ptr(), GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, null(), OPEN_EXISTING, 0, null_mut())
        };
        let (con_in, con_out) = (open("CONIN$"), open("CONOUT$"));
        SetConsoleTitleW(wide(title).as_ptr());
        SetConsoleCP(65001);
        SetConsoleOutputCP(65001);
        SetConsoleMode(con_out, ENABLE_PROCESSED_OUTPUT | ENABLE_WRAP_AT_EOL_OUTPUT | ENABLE_VIRTUAL_TERMINAL_PROCESSING);
        // Raw keys: Ctrl+C belongs to the shell, not to this window.
        SetConsoleMode(con_in, ENABLE_VIRTUAL_TERMINAL_INPUT);
        windows_sys::Win32::UI::WindowsAndMessaging::SetForegroundWindow(GetConsoleWindow());
        let (hin, hout) = (con_in as usize, con_out as usize);
        let size = move || {
            let mut i: CONSOLE_SCREEN_BUFFER_INFO = std::mem::zeroed();
            GetConsoleScreenBufferInfo(hout as HANDLE, &mut i);
            let w = i.srWindow;
            ((w.Right - w.Left + 1).max(20) as u16, (w.Bottom - w.Top + 1).max(5) as u16)
        };
        std::thread::sleep(Duration::from_millis(300)); // Windows Terminal settles its size late
        let mut last = size();
        if write_frame(&mut *to.lock().unwrap(), &size_frame(2, last)).is_err() {
            return;
        }
        let t2 = to.clone();
        std::thread::spawn(move || loop {
            std::thread::sleep(Duration::from_millis(400));
            let now = size();
            if now != last {
                last = now;
                if write_frame(&mut *t2.lock().unwrap(), &size_frame(2, now)).is_err() {
                    std::process::exit(0);
                }
            }
        });
        std::thread::spawn(move || {
            let mut buf = [0u16; 512];
            let mut half: Option<u16> = None;
            loop {
                let mut n = 0u32;
                if ReadConsoleW(hin as HANDLE, buf.as_mut_ptr() as *mut _, buf.len() as u32, &mut n, null()) == 0 {
                    std::process::exit(0);
                }
                let mut u: Vec<u16> = half.take().into_iter().chain(buf[..n as usize].iter().copied()).collect();
                if u.last().is_some_and(|c| (0xD800..0xDC00).contains(c)) {
                    half = u.pop();
                }
                let mut f = vec![1];
                f.extend_from_slice(String::from_utf16_lossy(&u).as_bytes());
                if f.len() > 1 && write_frame(&mut *to.lock().unwrap(), &f).is_err() {
                    std::process::exit(0);
                }
            }
        });
        while let Some(f) = read_frame(&mut from) {
            match f[0] {
                1 => {
                    write_all(con_out, &f[1..]);
                }
                2 => break,
                _ => {}
            }
        }
    }
}

// ---------------------------------------------------------------- terminal snatch (attach to running console)

pub const ARG_SNATCH: &str = "--term-snatch";

fn find_window_title(target_pid: u32) -> Option<String> {
    use windows_sys::Win32::UI::WindowsAndMessaging::{EnumWindows, GetWindowTextW, GetWindowThreadProcessId, IsWindowVisible};
    struct Ctx {
        pid: u32,
        title: Option<String>,
    }
    unsafe extern "system" fn cb(hwnd: HWND, lparam: LPARAM) -> i32 {
        let ctx = &mut *(lparam as *mut Ctx);
        let mut wpid = 0u32;
        GetWindowThreadProcessId(hwnd, &mut wpid);
        if wpid == ctx.pid && IsWindowVisible(hwnd) != 0 {
            let mut buf = [0u16; 256];
            let len = GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32);
            if len > 0 {
                let t = String::from_utf16_lossy(&buf[..len as usize]).trim().to_string();
                if !t.is_empty() {
                    ctx.title = Some(t);
                    return 0;
                }
            }
        }
        1
    }
    let mut ctx = Ctx { pid: target_pid, title: None };
    unsafe {
        EnumWindows(Some(cb), &mut ctx as *mut Ctx as LPARAM);
    }
    ctx.title
}

fn list_laptop_consoles() -> Vec<u8> {
    use windows_sys::Win32::System::Diagnostics::ToolHelp::*;
    let own_pid = std::process::id();
    let active_pids: Vec<u32> = SESSIONS.lock().unwrap().iter().map(|s| s.pid).collect();
    let mut items: Vec<(u32, u8, String)> = Vec::new();
    unsafe {
        let snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
        if snap == INVALID_HANDLE_VALUE {
            return vec![0, 0];
        }
        let mut pe: PROCESSENTRY32W = std::mem::zeroed();
        pe.dwSize = std::mem::size_of::<PROCESSENTRY32W>() as u32;
        if Process32FirstW(snap, &mut pe) != 0 {
            loop {
                let pid = pe.th32ProcessID;
                if pid != 0 && pid != own_pid && pe.th32ParentProcessID != own_pid && !active_pids.contains(&pid) {
                    let end = pe.szExeFile.iter().position(|&c| c == 0).unwrap_or(pe.szExeFile.len());
                    let exe = String::from_utf16_lossy(&pe.szExeFile[..end]);
                    let lower = exe.to_ascii_lowercase();
                    let kind = match lower.as_str() {
                        "powershell.exe" | "pwsh.exe" => Some(0u8),
                        "cmd.exe" => Some(1u8),
                        "bash.exe" | "wsl.exe" | "sh.exe" | "zsh.exe" | "fish.exe" => Some(2u8),
                        _ => None,
                    };
                    if let Some(k) = kind {
                        let label = match k {
                            0 => "PowerShell",
                            1 => "Command Prompt",
                            _ => exe.as_str(),
                        };
                        let title = find_window_title(pid).unwrap_or_else(|| format!("{label} (PID {pid})"));
                        let title: String = title.chars().take(120).collect();
                        items.push((pid, k, title));
                        if items.len() >= 255 {
                            break;
                        }
                    }
                }
                if Process32NextW(snap, &mut pe) == 0 {
                    break;
                }
            }
        }
        CloseHandle(snap);
    }
    let mut out = vec![0, items.len() as u8];
    for (pid, kind, title) in items {
        out.extend_from_slice(&pid.to_le_bytes());
        out.push(kind);
        out.extend_from_slice(&(title.len() as u16).to_le_bytes());
        out.extend_from_slice(title.as_bytes());
    }
    out
}

fn detect_shell_kind(pid: u32) -> u8 {
    unsafe {
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if h.is_null() {
            return 2;
        }
        let mut buf = [0u16; 260];
        let mut len = buf.len() as u32;
        let ok = QueryFullProcessImageNameW(h, 0, buf.as_mut_ptr(), &mut len) != 0;
        CloseHandle(h);
        if !ok || len == 0 {
            return 2;
        }
        let path = String::from_utf16_lossy(&buf[..len as usize]);
        let exe = path.rsplit(['\\', '/']).next().unwrap_or("").to_ascii_lowercase();
        match exe.as_str() {
            "powershell.exe" | "pwsh.exe" => 0,
            "cmd.exe" => 1,
            _ => 2,
        }
    }
}

impl Session {
    fn snatch(pid: u32, cols: u16, rows: u16) -> Result<Arc<Session>, String> {
        use std::os::windows::io::AsRawHandle;
        use std::os::windows::process::CommandExt;
        use std::process::{Command, Stdio};
        if pid == 0 {
            return Err("Invalid process ID".into());
        }
        {
            let all = SESSIONS.lock().unwrap();
            if let Some(existing) = all.iter().find(|s| s.pid == pid && !s.st.lock().unwrap().closed) {
                return Ok(existing.clone());
            }
            if all.len() >= MAX_SESSIONS {
                return Err(format!("{MAX_SESSIONS} terminals are open already. End one first."));
            }
        }
        let shell_kind = detect_shell_kind(pid);
        let exe = std::env::current_exe().map_err(|_| "Cannot locate PairUp.exe".to_string())?;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let mut child = Command::new(exe)
            .arg(ARG_SNATCH)
            .arg(pid.to_string())
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .map_err(|e| format!("Cannot start snatch helper: {e}"))?;
        let to = child.stdin.take().ok_or_else(|| "Missing helper stdin".to_string())?;
        let mut from = child.stdout.take().ok_or_else(|| "Missing helper stdout".to_string())?;
        let init = read_frame(&mut from).ok_or_else(|| {
            let _ = child.kill();
            "Could not attach to console".to_string()
        })?;
        let init_size = match init.first() {
            Some(3) => {
                let mut r = Reader::new(&init[1..]);
                (
                    r.u16().unwrap_or(cols).clamp(20, 400),
                    r.u16().unwrap_or(rows).clamp(5, 200),
                )
            }
            Some(1) => {
                let msg = String::from_utf8_lossy(&init[1..]).to_string();
                let _ = child.kill();
                return Err(msg);
            }
            _ => {
                let _ = child.kill();
                return Err("Unexpected helper handshake".into());
            }
        };

        let proc_handle = child.as_raw_handle() as usize;
        let s = Arc::new(Session {
            id: NEXT.fetch_add(1, Ordering::Relaxed),
            shell: shell_kind,
            pid,
            started: Instant::now(),
            con: 0,
            input: Mutex::new(0),
            snatch_tx: Some(Mutex::new(to)),
            process: Mutex::new(proc_handle),
            st: Mutex::new(State {
                size: init_size,
                log: VecDeque::new(),
                log_bytes: 0,
                first_size: init_size,
                clients: Vec::new(),
                closed: false,
            }),
        });
        {
            let mut all = SESSIONS.lock().unwrap();
            if all.len() >= MAX_SESSIONS {
                let _ = child.kill();
                return Err(format!("{MAX_SESSIONS} terminals are open already. End one first."));
            }
            all.push(s.clone());
        }
        let s_out = s.clone();
        let _ = std::thread::Builder::new().name("term-snatch-out".into()).spawn(move || {
            while let Some(f) = read_frame(&mut from) {
                match f.first() {
                    Some(1) if f.len() > 1 => {
                        let mut st = s_out.st.lock().unwrap();
                        st.push(Entry::Data(f[1..].to_vec()));
                        st.broadcast(&f);
                    }
                    Some(3) => {
                        let mut r = Reader::new(&f[1..]);
                        if let (Some(c), Some(rw)) = (r.u16(), r.u16()) {
                            let sz = (c.clamp(20, 400), rw.clamp(5, 200));
                            let mut st = s_out.st.lock().unwrap();
                            st.size = sz;
                            st.push(Entry::Size(sz.0, sz.1));
                            st.broadcast(&f);
                        }
                    }
                    Some(2) => break,
                    _ => {}
                }
            }
            SESSIONS.lock().unwrap().retain(|x| x.id != s_out.id);
            {
                let mut st = s_out.st.lock().unwrap();
                st.closed = true;
                *s_out.process.lock().unwrap() = 0;
                st.broadcast(&[2]);
                st.clients.clear();
            }
            let _ = child.wait();
        });
        Ok(s)
    }
}

fn read_console_snapshot(con_out: HANDLE) -> Option<((u16, u16), String)> {
    unsafe {
        let mut csbi: CONSOLE_SCREEN_BUFFER_INFO = std::mem::zeroed();
        if GetConsoleScreenBufferInfo(con_out, &mut csbi) == 0 {
            return None;
        }
        let cols = (csbi.srWindow.Right - csbi.srWindow.Left + 1).max(1) as u16;
        let rows = (csbi.srWindow.Bottom - csbi.srWindow.Top + 1).max(1) as u16;
        let buf_size = COORD { X: cols as i16, Y: rows as i16 };
        let mut cells = vec![std::mem::zeroed::<CHAR_INFO>(); (cols as usize) * (rows as usize)];
        let mut region = csbi.srWindow;
        if ReadConsoleOutputW(con_out, cells.as_mut_ptr(), buf_size, COORD { X: 0, Y: 0 }, &mut region) == 0 {
            return None;
        }
        let mut lines: Vec<String> = Vec::with_capacity(rows as usize);
        for row in 0..rows as usize {
            let start = row * cols as usize;
            let row_u16: Vec<u16> = cells[start..start + cols as usize]
                .iter()
                .map(|c| c.Char.UnicodeChar)
                .collect();
            let s = String::from_utf16_lossy(&row_u16);
            lines.push(s.trim_end().to_string());
        }
        while lines.last().is_some_and(|l| l.is_empty()) {
            lines.pop();
        }
        let cur_row = (csbi.dwCursorPosition.Y - csbi.srWindow.Top + 1).max(1);
        let cur_col = (csbi.dwCursorPosition.X - csbi.srWindow.Left + 1).max(1);
        let mut text = lines.join("\r\n");
        text.push_str(&format!("\x1b[{cur_row};{cur_col}H"));
        Some(((cols.clamp(20, 400), rows.clamp(5, 200)), text))
    }
}

fn push_key_event(events: &mut Vec<INPUT_RECORD>, vk: u16, ch: u16, ctrl: u32) {
    for down in [1i32, 0i32] {
        let mut rec: INPUT_RECORD = unsafe { std::mem::zeroed() };
        rec.EventType = KEY_EVENT as u16;
        rec.Event.KeyEvent = KEY_EVENT_RECORD {
            bKeyDown: down,
            wRepeatCount: 1,
            wVirtualKeyCode: vk,
            wVirtualScanCode: 0,
            uChar: KEY_EVENT_RECORD_0 { UnicodeChar: ch },
            dwControlKeyState: ctrl,
        };
        events.push(rec);
    }
}

fn inject_console_input(con_in: HANDLE, bytes: &[u8]) {
    const SHIFT_PRESSED: u32 = 0x0010;
    const LEFT_CTRL_PRESSED: u32 = 0x0008;
    let text = String::from_utf8_lossy(bytes);
    let chars: Vec<char> = text.chars().collect();
    let mut events: Vec<INPUT_RECORD> = Vec::with_capacity(chars.len() * 2);
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if c == '\x1b' {
            if i + 2 < chars.len() && chars[i + 1] == '[' {
                match chars[i + 2] {
                    'A' => { push_key_event(&mut events, 0x26, 0, 0); i += 3; continue; }
                    'B' => { push_key_event(&mut events, 0x28, 0, 0); i += 3; continue; }
                    'C' => { push_key_event(&mut events, 0x27, 0, 0); i += 3; continue; }
                    'D' => { push_key_event(&mut events, 0x25, 0, 0); i += 3; continue; }
                    'H' => { push_key_event(&mut events, 0x24, 0, 0); i += 3; continue; }
                    'F' => { push_key_event(&mut events, 0x23, 0, 0); i += 3; continue; }
                    'Z' => { push_key_event(&mut events, 0x09, 0x09, SHIFT_PRESSED); i += 3; continue; }
                    '3' if i + 3 < chars.len() && chars[i + 3] == '~' => {
                        push_key_event(&mut events, 0x2E, 0, 0);
                        i += 4;
                        continue;
                    }
                    '5' if i + 3 < chars.len() && chars[i + 3] == '~' => {
                        push_key_event(&mut events, 0x21, 0, 0);
                        i += 4;
                        continue;
                    }
                    '6' if i + 3 < chars.len() && chars[i + 3] == '~' => {
                        push_key_event(&mut events, 0x22, 0, 0);
                        i += 4;
                        continue;
                    }
                    _ => {}
                }
            }
            push_key_event(&mut events, 0x1B, 0x1B, 0);
            i += 1;
            continue;
        }
        match c {
            '\r' => {
                push_key_event(&mut events, 0x0D, 0x0D, 0);
                if chars.get(i + 1) == Some(&'\n') {
                    i += 1;
                }
            }
            '\n' => push_key_event(&mut events, 0x0D, 0x0D, 0),
            '\x08' | '\x7f' => push_key_event(&mut events, 0x08, 0x08, 0),
            '\t' => push_key_event(&mut events, 0x09, 0x09, 0),
            '\x01'..='\x1a' => {
                let code = c as u32;
                let vk = ('A' as u32 + (code - 1)) as u16;
                push_key_event(&mut events, vk, code as u16, LEFT_CTRL_PRESSED);
            }
            _ => {
                let mut buf = [0u16; 2];
                for &u in c.encode_utf16(&mut buf).iter() {
                    push_key_event(&mut events, 0, u, 0);
                }
            }
        }
        i += 1;
    }
    if !events.is_empty() {
        let mut written = 0u32;
        unsafe {
            WriteConsoleInputW(con_in, events.as_ptr(), events.len() as u32, &mut written);
        }
    }
}

fn try_resize_console(con_out: HANDLE, cols: u16, rows: u16) -> Option<(u16, u16)> {
    unsafe {
        let mut csbi: CONSOLE_SCREEN_BUFFER_INFO = std::mem::zeroed();
        if GetConsoleScreenBufferInfo(con_out, &mut csbi) == 0 {
            return None;
        }
        let max_sz = GetLargestConsoleWindowSize(con_out);
        let target_cols = (cols as i16).clamp(20, max_sz.X.max(20));
        let target_rows = (rows as i16).clamp(5, max_sz.Y.max(5));
        let cur_w = csbi.srWindow.Right - csbi.srWindow.Left + 1;
        let cur_h = csbi.srWindow.Bottom - csbi.srWindow.Top + 1;
        if target_cols < cur_w || target_rows < cur_h {
            let sr = SMALL_RECT {
                Left: 0,
                Top: 0,
                Right: target_cols.min(cur_w) - 1,
                Bottom: target_rows.min(cur_h) - 1,
            };
            SetConsoleWindowInfo(con_out, 1, &sr);
        }
        let new_buf = COORD {
            X: target_cols.max(csbi.dwSize.X),
            Y: csbi.dwSize.Y.max(target_rows),
        };
        SetConsoleScreenBufferSize(con_out, new_buf);
        let sr = SMALL_RECT {
            Left: 0,
            Top: 0,
            Right: target_cols - 1,
            Bottom: target_rows - 1,
        };
        SetConsoleWindowInfo(con_out, 1, &sr);
        let mut after: CONSOLE_SCREEN_BUFFER_INFO = std::mem::zeroed();
        if GetConsoleScreenBufferInfo(con_out, &mut after) != 0 {
            let ac = (after.srWindow.Right - after.srWindow.Left + 1).clamp(20, 400) as u16;
            let ar = (after.srWindow.Bottom - after.srWindow.Top + 1).clamp(5, 200) as u16;
            Some((ac, ar))
        } else {
            None
        }
    }
}

/// [ARG_SNATCH] mode: attaches to an existing console process `pid`, streams screen buffer diffs
/// to stdout, and injects stdin key frames via `WriteConsoleInputW`.
pub fn run_snatch(pid_str: &str) {
    use std::fs::File;
    use std::os::windows::io::FromRawHandle;
    use windows_sys::Win32::Storage::FileSystem::*;
    let Ok(pid) = pid_str.trim().parse::<u32>() else { return };
    unsafe {
        let mut from = File::from_raw_handle(GetStdHandle(STD_INPUT_HANDLE) as _);
        let to = Arc::new(Mutex::new(File::from_raw_handle(GetStdHandle(STD_OUTPUT_HANDLE) as _)));
        if AttachConsole(pid) == 0 {
            let e = GetLastError();
            let mut err = vec![1u8];
            err.extend_from_slice(format!("Could not attach to console (error {e})").as_bytes());
            let _ = write_frame(&mut *to.lock().unwrap(), &err);
            return;
        }
        SetConsoleCtrlHandler(None, 1);
        let open = |n: &str| {
            CreateFileW(
                wide(n).as_ptr(),
                GENERIC_READ | GENERIC_WRITE,
                FILE_SHARE_READ | FILE_SHARE_WRITE,
                null(),
                OPEN_EXISTING,
                0,
                null_mut(),
            )
        };
        let (con_in, con_out) = (open("CONIN$"), open("CONOUT$"));
        if con_in == INVALID_HANDLE_VALUE || con_out == INVALID_HANDLE_VALUE {
            let mut err = vec![1u8];
            err.extend_from_slice(b"Could not open console handles");
            let _ = write_frame(&mut *to.lock().unwrap(), &err);
            return;
        }
        let Some((mut last_size, mut last_snap)) = read_console_snapshot(con_out) else {
            let mut err = vec![1u8];
            err.extend_from_slice(b"Could not read console buffer");
            let _ = write_frame(&mut *to.lock().unwrap(), &err);
            return;
        };
        if write_frame(&mut *to.lock().unwrap(), &size_frame(3, last_size)).is_err() {
            return;
        }
        if !last_snap.is_empty() {
            let mut f = vec![1u8];
            f.extend_from_slice(b"\x1b[2J\x1b[H");
            f.extend_from_slice(last_snap.as_bytes());
            if write_frame(&mut *to.lock().unwrap(), &f).is_err() {
                return;
            }
        }
        let hin = con_in as usize;
        let hout = con_out as usize;
        let to_rx = to.clone();
        std::thread::spawn(move || {
            while let Some(f) = read_frame(&mut from) {
                match f.first() {
                    Some(1) if f.len() > 1 => {
                        inject_console_input(hin as HANDLE, &f[1..]);
                    }
                    Some(2) => {
                        let mut r = Reader::new(&f[1..]);
                        if let (Some(c), Some(rw)) = (r.u16(), r.u16()) {
                            let req = (c.clamp(20, 400), rw.clamp(5, 200));
                            if let Some(actual) = try_resize_console(hout as HANDLE, req.0, req.1) {
                                if actual != req {
                                    let _ = write_frame(&mut *to_rx.lock().unwrap(), &size_frame(3, actual));
                                }
                            }
                        }
                    }
                    _ => {}
                }
            }
            std::process::exit(0);
        });
        let proc_h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, 0, pid);
        loop {
            std::thread::sleep(Duration::from_millis(60));
            if proc_h != null_mut() && WaitForSingleObject(proc_h, 0) != WAIT_TIMEOUT {
                let _ = write_frame(&mut *to.lock().unwrap(), &[2]);
                break;
            }
            let Some((sz, snap)) = read_console_snapshot(con_out) else {
                let _ = write_frame(&mut *to.lock().unwrap(), &[2]);
                break;
            };
            if sz != last_size {
                last_size = sz;
                if write_frame(&mut *to.lock().unwrap(), &size_frame(3, sz)).is_err() {
                    break;
                }
            }
            if snap != last_snap {
                last_snap = snap;
                let mut f = vec![1u8];
                f.extend_from_slice(b"\x1b[2J\x1b[H");
                f.extend_from_slice(last_snap.as_bytes());
                if write_frame(&mut *to.lock().unwrap(), &f).is_err() {
                    break;
                }
            }
        }
        if proc_h != null_mut() {
            CloseHandle(proc_h);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn never_cuts_a_character() {
        assert_eq!(whole_chars(b""), 0);
        assert_eq!(whole_chars(b"abc"), 3);
        let s = "a\u{20ac}\u{1f600}".as_bytes(); // 1 + 3 + 4 bytes
        assert_eq!(whole_chars(s), 8);
        assert_eq!(whole_chars(&s[..7]), 4);
        assert_eq!(whole_chars(&s[..5]), 4);
        assert_eq!(whole_chars(&s[..3]), 1);
    }

    #[test]
    fn cmd_runs_in_a_console() {
        let p = start("cmd.exe /c echo pty-works", 80, 25).unwrap();
        let (con, proc_h) = (p.con as usize, p.process as usize);
        let w = std::thread::spawn(move || unsafe {
            WaitForSingleObject(proc_h as HANDLE, 10_000);
            ClosePseudoConsole(con as HPCON);
        });
        let mut all = Vec::new();
        let mut buf = [0u8; 1024];
        loop {
            let mut n = 0u32;
            if unsafe { ReadFile(p.output, buf.as_mut_ptr(), 1024, &mut n, null_mut()) } == 0 || n == 0 {
                break;
            }
            all.extend_from_slice(&buf[..n as usize]);
        }
        w.join().unwrap();
        assert!(String::from_utf8_lossy(&all).contains("pty-works"));
    }

    fn wait(rx: &Receiver<Vec<u8>>, seen: &mut String, what: &str) {
        let t = Instant::now();
        while !seen.contains(what) {
            assert!(t.elapsed() < Duration::from_secs(20), "no {what:?} in {seen:?}");
            if let Ok(f) = rx.recv_timeout(Duration::from_millis(500)) {
                if f[0] == 1 {
                    seen.push_str(&String::from_utf8_lossy(&f[1..]));
                }
            }
        }
    }

    /// A session outlives its screens, a new screen gets the old output, two screens see the
    /// same thing, and the size follows the one in use.
    #[test]
    fn session_survives_and_is_shared() {
        let x = Session::create(1, 80, 25).unwrap();
        let (a, _, rx) = x.attach((50, 20), false);
        let mut seen = String::new();
        wait(&rx, &mut seen, ">");
        x.from_client(a, b"\x01echo first-%OS%\r");
        wait(&rx, &mut seen, "first-Windows_NT");
        x.detach(a);
        drop(rx);
        assert!(list()[1] >= 1 && find(x.id).is_some(), "still there without a screen");

        let (b, replay, rb) = x.attach((60, 22), false);
        assert!(replay.iter().any(|f| f[0] == 1 && String::from_utf8_lossy(f).contains("first-Windows_NT")));
        assert_eq!(replay.first().unwrap()[0], 3);
        assert_eq!(replay.last().unwrap(), &[4]);
        let (c, _, rc) = x.attach((100, 30), true);
        assert_eq!(x.st.lock().unwrap().size, (100, 30));
        x.from_client(b, b"\x01echo second\r");
        assert_eq!(x.st.lock().unwrap().size, (60, 22), "the screen typed in decides");
        let (mut sb, mut sc) = (String::new(), String::new());
        wait(&rb, &mut sb, "second");
        wait(&rc, &mut sc, "second");
        x.detach(b);
        assert_eq!(x.st.lock().unwrap().size, (100, 30));
        x.end();
        let t = Instant::now();
        while find(x.id).is_some() {
            assert!(t.elapsed() < Duration::from_secs(5));
            std::thread::sleep(Duration::from_millis(20));
        }
        assert!(rc.iter().any(|f| f == [2]), "told that it ended");
        let _ = c;
    }

    #[test]
    fn plain_text() {
        assert_eq!(plain("\u{1b}[31mred\u{1b}[0m\r\n\u{1b}]0;title\u{7}C:\\>"), "red\nC:\\>");
    }

    #[test]
    fn lists_laptop_consoles() {
        let out = list_laptop_consoles();
        assert!(out.len() >= 2);
        assert_eq!(out[0], 0);
    }
}

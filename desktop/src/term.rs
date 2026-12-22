//! Remote terminal stream (kind 29): PowerShell or cmd in a Windows pseudo console (ConPTY).
//!
//! Phone, first frame: `[shell u8 (0 PowerShell, 1 cmd), cols u16, rows u16]`.
//! PC answers `[0]` started, `[1] + UTF-8 error`, or `[0xFF]` turned off in the tray.
//! Then phone to PC: `[1] + UTF-8` keyboard input (Enter = `\r`, Ctrl+C = 0x03),
//! `[2, cols u16, rows u16]` resize. PC to phone: `[1] + UTF-8` output (with VT sequences,
//! never cut inside a character), `[2]` the shell ended.
//! Closing the stream ends the shell and the programs attached to its console.

use crate::proto::Reader;
use crate::stream::Secure;
use std::ptr::{null, null_mut};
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
}

fn size(cols: u16, rows: u16) -> COORD {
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
        let hr = CreatePseudoConsole(size(cols, rows), in_r, out_w, 0, &mut con);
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
                // "Ignore Ctrl+C" is inherited from whatever started PC Remote; without this the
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
        Ok(Pty { con, input: in_w, output: out_r, process: pi.hProcess })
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

pub fn serve(mut s: Secure, allowed: bool) -> std::io::Result<()> {
    let first = s.recv()?;
    if !allowed {
        return s.send(&[0xFF]);
    }
    let mut r = Reader::new(&first);
    let shell = r.u8().unwrap_or(0);
    let (cols, rows) = (r.u16().unwrap_or(80), r.u16().unwrap_or(30));
    let pty = match start(if shell == 1 { CMD } else { POWERSHELL }, cols, rows) {
        Ok(p) => p,
        Err(e) => {
            let mut out = vec![1];
            out.extend_from_slice(e.as_bytes());
            return s.send(&out);
        }
    };

    let started = s.send(&[0]);
    let out_h = pty.output as usize;
    let reader = s.try_clone().ok().and_then(|mut tx| {
        std::thread::Builder::new()
            .name("term-out".into())
            .spawn(move || {
                let h = out_h as HANDLE;
                let mut buf = [0u8; 8192];
                let mut have = 0usize; // bytes of an unfinished character kept from the last read
                let mut alive = true;
                loop {
                    let mut n = 0u32;
                    let ok = unsafe {
                        ReadFile(h, buf[have..].as_mut_ptr(), (buf.len() - have) as u32, &mut n, null_mut())
                    };
                    if ok == 0 || n == 0 {
                        break;
                    }
                    let total = have + n as usize;
                    let cut = whole_chars(&buf[..total]);
                    if alive && cut > 0 {
                        let mut out = Vec::with_capacity(cut + 1);
                        out.push(1);
                        out.extend_from_slice(&buf[..cut]);
                        // Phone gone: keep draining, or ClosePseudoConsole would wait forever.
                        alive = tx.send(&out).is_ok();
                    }
                    buf.copy_within(cut..total, 0);
                    have = total - cut;
                }
                if alive {
                    let _ = tx.send(&[2]);
                }
                tx.shutdown();
            })
            .ok()
    });

    // The console outlives the shell, so its output pipe never ends by itself: watch the process.
    let done = std::sync::Arc::new(std::sync::Mutex::new(false));
    let (d2, con, proc_h) = (done.clone(), pty.con as usize, pty.process as usize);
    let close_con = move |d: &std::sync::Mutex<bool>| {
        let mut closed = d.lock().unwrap();
        if !*closed {
            *closed = true;
            unsafe { ClosePseudoConsole(con as HPCON) };
        }
    };
    let waiter = std::thread::Builder::new().name("term-wait".into()).spawn(move || {
        unsafe { WaitForSingleObject(proc_h as HANDLE, INFINITE) };
        close_con(&d2);
    });

    if started.is_ok() && reader.is_some() {
        while let Ok(f) = s.recv() {
            match f.first() {
                Some(1) => {
                    if !write_all(pty.input, &f[1..]) {
                        break;
                    }
                }
                Some(2) => {
                    let mut r = Reader::new(&f[1..]);
                    if let (Some(c), Some(w)) = (r.u16(), r.u16()) {
                        let closed = done.lock().unwrap();
                        if !*closed {
                            unsafe { ResizePseudoConsole(pty.con, size(c, w)) };
                        }
                    }
                }
                _ => {}
            }
        }
    }
    s.shutdown();
    unsafe {
        TerminateProcess(pty.process, 0);
        if let Ok(w) = waiter {
            let _ = w.join();
        } else {
            close_con(&done);
        }
        if let Some(t) = reader {
            let _ = t.join();
        }
        CloseHandle(pty.input);
        CloseHandle(pty.output);
        CloseHandle(pty.process);
    }
    Ok(())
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
}

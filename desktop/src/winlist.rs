//! Window switcher stream (kind 27, v1.4.26): the phone lists the PC's open windows (what the
//! taskbar shows) and focuses, minimizes, maximizes / restores or closes one. Launching Start
//! menu apps is the existing kinds 24 / 25.
//!
//! Requests (one per frame) and replies:
//!   [0]                    list -> [0] count u16, per window: id u64 (HWND), flags u8
//!                          (bit0 minimized, bit1 maximized, bit2 the foreground window),
//!                          title (u16 len + UTF-8), app (u16 len + UTF-8, exe without .exe)
//!   [1] id u64 action u8   0 focus, 1 minimize, 2 maximize / restore, 3 close (asks the app to
//!                          close, like the X button: unsaved work prompts on the PC)
//!                          -> [0] ok, [1] not a switchable window any more / failed
//!   anything else          -> [1]
//! Only windows that pass the same filter as the list can be acted on, never PC Remote's own.

use crate::stream::Secure;
use std::collections::HashMap;
use windows_sys::Win32::Foundation::{HWND, LPARAM};
use windows_sys::Win32::Graphics::Dwm::{DwmGetWindowAttribute, DWMWA_CLOAKED};
use windows_sys::Win32::UI::WindowsAndMessaging::*;

#[derive(Debug, Clone, PartialEq)]
pub struct Win {
    pub id: u64,
    pub flags: u8,
    pub title: String,
    pub app: String,
}

/// A taskbar-style window: visible, unowned, not a tool window, not cloaked, has a title,
/// and not ours. Returns (title, pid).
fn switchable(hwnd: HWND) -> Option<(String, u32)> {
    unsafe {
        if IsWindow(hwnd) == 0 || IsWindowVisible(hwnd) == 0 || !GetWindow(hwnd, GW_OWNER).is_null() {
            return None;
        }
        if GetWindowLongPtrW(hwnd, GWL_EXSTYLE) as u32 & WS_EX_TOOLWINDOW != 0 {
            return None;
        }
        let mut cloaked: u32 = 0;
        if DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED as u32, &mut cloaked as *mut u32 as *mut _, 4) == 0 && cloaked != 0 {
            return None;
        }
        let mut buf = [0u16; 256];
        let n = GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32);
        if n <= 0 {
            return None;
        }
        let mut pid = 0u32;
        GetWindowThreadProcessId(hwnd, &mut pid);
        if pid == 0 || pid == std::process::id() {
            return None;
        }
        let title = String::from_utf16_lossy(&buf[..n as usize]);
        if title == "Program Manager" {
            return None; // the desktop itself
        }
        Some((title, pid))
    }
}

/// Open windows in Z order (topmost first), like Alt+Tab.
pub fn list() -> Vec<Win> {
    unsafe extern "system" fn each(hwnd: HWND, lp: LPARAM) -> windows_sys::core::BOOL {
        let v = unsafe { &mut *(lp as *mut Vec<(HWND, String, u32)>) };
        if let Some((title, pid)) = switchable(hwnd) {
            v.push((hwnd, title, pid));
        }
        1
    }
    let mut raw: Vec<(HWND, String, u32)> = Vec::new();
    unsafe {
        EnumWindows(Some(each), &mut raw as *mut _ as LPARAM);
    }
    let names: HashMap<u32, String> = crate::tasks::snapshot().into_iter().collect();
    let fg = unsafe { GetForegroundWindow() };
    raw.into_iter()
        .take(100)
        .map(|(hwnd, title, pid)| {
            let mut flags = 0u8;
            unsafe {
                if IsIconic(hwnd) != 0 {
                    flags |= 1;
                }
                if IsZoomed(hwnd) != 0 {
                    flags |= 2;
                }
            }
            if hwnd == fg {
                flags |= 4;
            }
            let app = names.get(&pid).map(|n| crate::tasks::display_name(n)).unwrap_or_default();
            Win { id: hwnd as usize as u64, flags, title, app }
        })
        .collect()
}

/// Full path of the program a listed window belongs to.
pub fn program_of(id: u64) -> Option<String> {
    use windows_sys::Win32::Foundation::CloseHandle;
    use windows_sys::Win32::System::Threading::{OpenProcess, QueryFullProcessImageNameW, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION};
    let (_, pid) = switchable(id as usize as HWND)?;
    unsafe {
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if h.is_null() {
            return None;
        }
        let mut buf = [0u16; 1024];
        let mut n = buf.len() as u32;
        let ok = QueryFullProcessImageNameW(h, PROCESS_NAME_WIN32, buf.as_mut_ptr(), &mut n) != 0;
        CloseHandle(h);
        ok.then(|| String::from_utf16_lossy(&buf[..n as usize]))
    }
}

fn put_str(out: &mut Vec<u8>, s: &str) {
    let mut n = s.len().min(600);
    while !s.is_char_boundary(n) {
        n -= 1;
    }
    out.extend_from_slice(&(n as u16).to_le_bytes());
    out.extend_from_slice(&s.as_bytes()[..n]);
}

pub fn encode(list: &[Win]) -> Vec<u8> {
    let mut out = vec![0u8];
    out.extend_from_slice(&(list.len() as u16).to_le_bytes());
    for w in list {
        out.extend_from_slice(&w.id.to_le_bytes());
        out.push(w.flags);
        put_str(&mut out, &w.title);
        put_str(&mut out, &w.app);
    }
    out
}

/// Brings a window to the front. Windows only lets the foreground app hand focus over, so we
/// briefly join the foreground window's input queue.
fn focus(hwnd: HWND) -> bool {
    use windows_sys::Win32::System::Threading::{AttachThreadInput, GetCurrentThreadId};
    unsafe {
        if IsIconic(hwnd) != 0 {
            ShowWindow(hwnd, SW_RESTORE);
        }
        let fg = GetForegroundWindow();
        let fg_thread = if fg.is_null() { 0 } else { GetWindowThreadProcessId(fg, std::ptr::null_mut()) };
        let me = GetCurrentThreadId();
        let attached = fg_thread != 0 && fg_thread != me && AttachThreadInput(me, fg_thread, 1) != 0;
        BringWindowToTop(hwnd);
        let ok = SetForegroundWindow(hwnd) != 0;
        if attached {
            AttachThreadInput(me, fg_thread, 0);
        }
        ok || GetForegroundWindow() == hwnd
    }
}

fn act(id: u64, action: u8) -> bool {
    let hwnd = id as usize as HWND;
    if switchable(hwnd).is_none() {
        return false;
    }
    unsafe {
        match action {
            0 => focus(hwnd),
            1 => {
                ShowWindow(hwnd, SW_MINIMIZE);
                true
            }
            2 => {
                let cmd = if IsZoomed(hwnd) != 0 { SW_RESTORE } else { SW_MAXIMIZE };
                ShowWindow(hwnd, cmd);
                if cmd == SW_MAXIMIZE {
                    focus(hwnd);
                }
                true
            }
            3 => PostMessageW(hwnd, WM_CLOSE, 0, 0) != 0,
            _ => false,
        }
    }
}

pub fn serve(mut s: Secure) -> std::io::Result<()> {
    loop {
        let req = s.recv()?;
        let reply = match req.first() {
            Some(0) => encode(&list()),
            Some(1) => match (req.get(1..9), req.get(9)) {
                (Some(b), Some(&a)) => vec![if act(u64::from_le_bytes(b.try_into().unwrap()), a) { 0 } else { 1 }],
                _ => vec![1],
            },
            _ => vec![1],
        };
        s.send(&reply)?;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_list() {
        let w = vec![Win { id: 0x1234, flags: 5, title: "Notes".into(), app: "notepad".into() }];
        let b = encode(&w);
        assert_eq!(b[0], 0);
        assert_eq!(u16::from_le_bytes([b[1], b[2]]), 1);
        assert_eq!(u64::from_le_bytes(b[3..11].try_into().unwrap()), 0x1234);
        assert_eq!(b[11], 5);
        assert_eq!(u16::from_le_bytes([b[12], b[13]]), 5);
        assert_eq!(&b[14..19], b"Notes");
    }

    #[test]
    fn long_titles_are_cut_on_a_char_boundary() {
        let t = "\u{e9}".repeat(400); // 800 bytes
        let b = encode(&[Win { id: 1, flags: 0, title: t, app: String::new() }]);
        let n = u16::from_le_bytes([b[12], b[13]]) as usize;
        assert!(n <= 600);
        assert!(std::str::from_utf8(&b[14..14 + n]).is_ok());
    }
}

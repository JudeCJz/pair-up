//! Laser pointer (UDP type 0x15): a big see-through circle over the PC's screen that follows
//! the phone as it is moved in the air.
//!
//! Payload: `show u8, x u16, y u16 (0..65535 over the monitor), size u16 (diameter, 1/1000 of the
//! monitor height), color u32 ARGB, style u8 (0 filled, 1 ring)`. Every packet is complete, so a
//! lost one doesn't matter; without packets for [SILENCE] the circle hides by itself.
//!
//! The circle is one small click-through layered window: moving it costs no redraw. Its thread
//! and pixels are freed after [LINGER] without use.

use crate::proto::Reader;
use std::sync::Mutex;
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

const SILENCE: Duration = Duration::from_millis(700);
const LINGER: Duration = Duration::from_secs(15);
const WM_APP_MOVED: u32 = WM_APP + 1;

#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Spot {
    show: bool,
    x: u16,
    y: u16,
    size: u16,
    argb: u32,
    ring: bool,
}

pub fn parse(p: &[u8]) -> Option<Spot> {
    let mut r = Reader::new(p);
    Some(Spot {
        show: r.u8()? != 0,
        x: r.u16()?,
        y: r.u16()?,
        size: r.u16()?.clamp(10, 900),
        argb: r.u32()?,
        ring: r.u8()? == 1,
    })
}

struct State {
    spot: Option<(Spot, Instant)>,
    /// Window thread: 0 = none, 1 = starting, else its HWND.
    hwnd: usize,
    /// A "moved" message is already waiting: don't queue another.
    posted: bool,
}

static STATE: Mutex<State> = Mutex::new(State { spot: None, hwnd: 0, posted: false });

pub fn update(spot: Spot) {
    let Ok(mut st) = STATE.lock() else { return };
    st.spot = Some((spot, Instant::now()));
    match st.hwnd {
        0 if spot.show => {
            st.hwnd = 1;
            if std::thread::Builder::new().name("laser".into()).spawn(window_thread).is_err() {
                st.hwnd = 0;
            }
        }
        0 | 1 => {}
        h if !st.posted => {
            st.posted = unsafe { PostMessageW(h as HWND, WM_APP_MOVED, 0, 0) } != 0;
        }
        _ => {}
    }
}

/// Premultiplied BGRA pixels of a `d` x `d` circle with a soft edge.
fn draw(d: i32, argb: u32, ring: bool, px: &mut [u32]) {
    let r = d as f32 / 2.0;
    let line = (d as f32 * 0.045).max(3.0);
    let a = (argb >> 24) as f32 / 255.0;
    for y in 0..d {
        for x in 0..d {
            let (dx, dy) = (x as f32 + 0.5 - r, y as f32 + 0.5 - r);
            let dist = (dx * dx + dy * dy).sqrt();
            let edge = (r - dist).clamp(0.0, 1.0);
            let rim = edge * (dist - (r - line) + 0.5).clamp(0.0, 1.0);
            // Filled: see-through inside with a stronger rim, so it shows on any slide.
            let alpha = if ring { rim * a.max(0.35) } else { (edge * a).max(rim * (a * 1.8).min(1.0)) };
            let c = |s: u32| (((argb >> s) & 0xFF) as f32 * alpha).round() as u32;
            px[(y * d + x) as usize] = ((alpha * 255.0).round() as u32) << 24 | c(16) << 16 | c(8) << 8 | c(0);
        }
    }
}

struct Look {
    d: i32,
    argb: u32,
    ring: bool,
}

struct View {
    look: Option<Look>,
    /// Monitor the circle is on, chosen when it appears (left, top, width, height).
    mon: Option<(i32, i32, i32, i32)>,
}

/// The monitor of the window in front (the slide show, wherever it runs).
fn pick_monitor() -> (i32, i32, i32, i32) {
    unsafe {
        let mon = MonitorFromWindow(GetForegroundWindow(), MONITOR_DEFAULTTOPRIMARY);
        let mut mi: MONITORINFO = std::mem::zeroed();
        mi.cbSize = std::mem::size_of::<MONITORINFO>() as u32;
        if GetMonitorInfoW(mon, &mut mi) != 0 {
            let r = mi.rcMonitor;
            return (r.left, r.top, r.right - r.left, r.bottom - r.top);
        }
        (0, 0, GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN))
    }
}

unsafe fn apply(hwnd: HWND, v: &mut View, s: &Spot) {
    unsafe {
        let (ml, mt, mw, mh) = *v.mon.get_or_insert_with(pick_monitor);
        let d = (s.size as i32 * mh / 1000).clamp(12, 2000);
        let pos = POINT {
            x: ml + (s.x as i64 * (mw - 1) as i64 / 65535) as i32 - d / 2,
            y: mt + (s.y as i64 * (mh - 1) as i64 / 65535) as i32 - d / 2,
        };
        let same = v.look.as_ref().is_some_and(|l| l.d == d && l.argb == s.argb && l.ring == s.ring);
        if same {
            // Topmost again on every move: slide shows are topmost windows too.
            SetWindowPos(hwnd, HWND_TOPMOST, pos.x, pos.y, 0, 0, SWP_NOSIZE | SWP_NOACTIVATE | SWP_SHOWWINDOW);
            return;
        }
        let dc = CreateCompatibleDC(std::ptr::null_mut());
        let mut bi: BITMAPINFO = std::mem::zeroed();
        bi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
        bi.bmiHeader.biWidth = d;
        bi.bmiHeader.biHeight = -d;
        bi.bmiHeader.biPlanes = 1;
        bi.bmiHeader.biBitCount = 32;
        bi.bmiHeader.biCompression = BI_RGB;
        let mut bits: *mut core::ffi::c_void = std::ptr::null_mut();
        let dib = CreateDIBSection(dc, &bi, DIB_RGB_COLORS, &mut bits, std::ptr::null_mut(), 0);
        if !dib.is_null() && !bits.is_null() {
            draw(d, s.argb, s.ring, std::slice::from_raw_parts_mut(bits as *mut u32, (d * d) as usize));
            let old = SelectObject(dc, dib as HGDIOBJ);
            let size = SIZE { cx: d, cy: d };
            let origin = POINT { x: 0, y: 0 };
            let blend =
                BLENDFUNCTION { BlendOp: AC_SRC_OVER as u8, BlendFlags: 0, SourceConstantAlpha: 255, AlphaFormat: AC_SRC_ALPHA as u8 };
            // Windows keeps its own copy of the pixels: ours can go right after this.
            UpdateLayeredWindow(hwnd, std::ptr::null_mut(), &pos, &size, dc, &origin, 0, &blend, ULW_ALPHA);
            SelectObject(dc, old);
            DeleteObject(dib as HGDIOBJ);
            v.look = Some(Look { d, argb: s.argb, ring: s.ring });
        }
        DeleteDC(dc);
        SetWindowPos(hwnd, HWND_TOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_SHOWWINDOW);
    }
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_NCHITTEST => HTTRANSPARENT as LRESULT,
        WM_MOUSEACTIVATE => MA_NOACTIVATE as LRESULT,
        _ => unsafe { DefWindowProcW(hwnd, msg, wp, lp) },
    }
}

fn window_thread() {
    unsafe {
        let wide = |s: &str| s.encode_utf16().chain(Some(0)).collect::<Vec<u16>>();
        let inst = GetModuleHandleW(std::ptr::null());
        let class = wide("PCRemoteLaser");
        let mut wc: WNDCLASSW = std::mem::zeroed();
        wc.lpfnWndProc = Some(wndproc);
        wc.hInstance = inst;
        wc.lpszClassName = class.as_ptr();
        RegisterClassW(&wc); // fails harmlessly when already registered
        let hwnd = CreateWindowExW(
            WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
            class.as_ptr(),
            wide("PC Remote pointer").as_ptr(),
            WS_POPUP,
            0,
            0,
            1,
            1,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            inst,
            std::ptr::null(),
        );
        if hwnd.is_null() {
            if let Ok(mut st) = STATE.lock() {
                st.hwnd = 0;
            }
            return;
        }
        if let Ok(mut st) = STATE.lock() {
            st.hwnd = hwnd as usize;
            st.posted = PostMessageW(hwnd, WM_APP_MOVED, 0, 0) != 0;
        }
        SetTimer(hwnd, 1, 200, None);
        let mut v = View { look: None, mon: None };
        let mut msg: MSG = std::mem::zeroed();
        while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {
            if msg.hwnd == hwnd && (msg.message == WM_APP_MOVED || msg.message == WM_TIMER) {
                let Ok(mut st) = STATE.lock() else { break };
                if msg.message == WM_APP_MOVED {
                    st.posted = false;
                }
                let Some((spot, at)) = st.spot else { continue };
                if at.elapsed() > LINGER {
                    st.hwnd = 0; // under the lock: the next packet starts a fresh thread
                    st.posted = false;
                    drop(st);
                    break;
                }
                drop(st);
                if spot.show && at.elapsed() < SILENCE {
                    if msg.message == WM_APP_MOVED {
                        apply(hwnd, &mut v, &spot);
                    }
                } else if v.mon.take().is_some() {
                    ShowWindow(hwnd, SW_HIDE);
                }
                continue;
            }
            DispatchMessageW(&msg);
        }
        DestroyWindow(hwnd);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_and_draws() {
        let mut p = vec![1u8];
        for v in [100u16, 200, 300] {
            p.extend_from_slice(&v.to_le_bytes());
        }
        p.extend_from_slice(&0x60FF0000u32.to_le_bytes());
        p.push(0);
        let s = parse(&p).unwrap();
        assert_eq!((s.x, s.y, s.size, s.argb, s.ring, s.show), (100, 200, 300, 0x60FF0000, false, true));
        assert!(parse(&p[..8]).is_none());
        let mut px = vec![0u32; 100 * 100];
        draw(100, s.argb, false, &mut px);
        assert_eq!(px[0], 0, "corner is empty");
        let mid = px[50 * 100 + 50];
        assert_eq!(mid >> 24, 0x60, "see-through middle");
        assert_eq!(mid >> 16 & 0xFF, 0x60, "premultiplied red");
        draw(100, s.argb, true, &mut px);
        assert_eq!(px[50 * 100 + 50], 0, "ring has an empty middle");
    }

    /// A real window appears, moves, and hides by itself.
    #[test]
    fn window_shows_and_hides() {
        let find = || unsafe {
            let c: Vec<u16> = "PCRemoteLaser\0".encode_utf16().collect();
            FindWindowW(c.as_ptr(), std::ptr::null())
        };
        let s = Spot { show: true, x: 2000, y: 2000, size: 30, argb: 0x40FF0000, ring: false };
        for i in 0..20u16 {
            update(Spot { x: 2000 + i * 50, ..s });
            std::thread::sleep(Duration::from_millis(15));
        }
        let h = find();
        assert!(!h.is_null());
        assert!(unsafe { IsWindowVisible(h) } != 0);
        std::thread::sleep(Duration::from_millis(1200));
        assert!(unsafe { IsWindowVisible(h) } == 0, "hides without packets");
    }
}

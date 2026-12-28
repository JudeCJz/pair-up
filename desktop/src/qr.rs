//! "Pair with QR code" window. The QR holds pairup://pair?h=<ips>&n=<pc name>&c=<one-time code>.
//! Scanning it with the phone's camera opens Pair Up, which pairs without typing a PIN.
//! The code works once and for 10 minutes; the window closes itself when a phone pairs.

use std::cell::RefCell;
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

const MODULE: i32 = 7; // px per QR module (at 100% scaling)
const TIMER: usize = 1;

struct State {
    modules: Vec<bool>,
    width: usize,
    code_text: String,
    shared: std::sync::Arc<std::sync::Mutex<crate::Shared>>,
}

thread_local! {
    static QR: RefCell<Option<State>> = const { RefCell::new(None) };
    static WND: RefCell<HWND> = const { RefCell::new(std::ptr::null_mut()) };
}

fn w(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

fn url_enc(s: &str) -> String {
    s.bytes()
        .map(|b| if b.is_ascii_alphanumeric() || b"-_.".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") })
        .collect()
}

/// Makes a one-time code valid and returns the link for its QR code.
pub fn new_link(shared: &std::sync::Arc<std::sync::Mutex<crate::Shared>>) -> String {
    let (code, relay_info) = {
        let code = crate::config::new_qr_code();
        let mut sh = shared.lock().unwrap();
        sh.qr = Some((code.clone(), std::time::Instant::now()));
        sh.qr_paired = false;
        let r = if sh.cfg.relay_enabled && !sh.cfg.relay_url.is_empty() && !sh.cfg.relay_id.is_empty() {
            Some((sh.cfg.relay_id.clone(), crate::config::normalize_relay_url(&sh.cfg.relay_url)))
        } else {
            None
        };
        (code, r)
    };
    let pc = std::env::var("COMPUTERNAME").unwrap_or_default();
    let hosts: Vec<String> = crate::tray::local_ips().iter().filter_map(|s| s.split_whitespace().next().map(str::to_string)).collect();
    let mut url = format!("pairup://pair?h={}&n={}&c={}", hosts.join(","), url_enc(&pc), code);
    if let Some((rid, rurl)) = relay_info {
        url.push_str(&format!("&relayId={}&relayUrl={}", url_enc(&rid), url_enc(&rurl)));
    }
    url
}

/// Renders an SVG QR code for the given URL, styled for the PairUp Hub.
pub fn svg_for(url: &str) -> Option<String> {
    let qr = qrcode::QrCode::new(url.as_bytes()).ok()?;
    let w = qr.width();
    let colors = qr.to_colors();
    let mut rects = String::new();
    for (i, c) in colors.into_iter().enumerate() {
        if c == qrcode::Color::Dark {
            let x = (i % w) + 2;
            let y = (i / w) + 2;
            rects.push_str(&format!("<rect x=\"{x}\" y=\"{y}\" width=\"1\" height=\"1\"/>"));
        }
    }
    let vb = w + 4;
    Some(format!(
        "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 {vb} {vb}\" shape-rendering=\"crispEdges\">\
         <rect width=\"{vb}\" height=\"{vb}\" fill=\"#141414\"/>\
         <g fill=\"#f2f2f2\">{rects}</g></svg>"
    ))
}

pub fn show(owner: HWND, shared: std::sync::Arc<std::sync::Mutex<crate::Shared>>) {
    // Already open: just bring it forward.
    let existing = WND.with(|w| *w.borrow());
    if !existing.is_null() {
        unsafe { SetForegroundWindow(existing) };
        return;
    }
    let url = new_link(&shared);
    let Ok(qr) = qrcode::QrCode::new(url.as_bytes()) else { return };
    let width = qr.width();
    let modules = qr.to_colors().into_iter().map(|c| c == qrcode::Color::Dark).collect();
    QR.with(|q| {
        *q.borrow_mut() = Some(State { modules, width, code_text: format!("PIN instead: {}", shared.lock().unwrap().cfg.pin), shared })
    });

    unsafe {
        let inst = GetModuleHandleW(std::ptr::null());
        let class = w("PairUpQR");
        let wc = WNDCLASSW {
            style: CS_HREDRAW | CS_VREDRAW,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: inst,
            hIcon: std::ptr::null_mut(),
            hCursor: LoadCursorW(std::ptr::null_mut(), IDC_ARROW),
            hbrBackground: std::ptr::null_mut(),
            lpszMenuName: std::ptr::null(),
            lpszClassName: class.as_ptr(),
        };
        RegisterClassW(&wc);
        let dpi = windows_sys::Win32::UI::HiDpi::GetDpiForSystem() as i32;
        let m = MODULE * dpi / 96;
        let side = (width as i32 + 8) * m; // 4-module quiet zone each side
        let (cw, ch) = (side, side + 90 * dpi / 96);
        let mut r = RECT { left: 0, top: 0, right: cw, bottom: ch };
        let style = WS_CAPTION | WS_SYSMENU | WS_POPUP;
        AdjustWindowRectEx(&mut r, style, 0, WS_EX_TOPMOST);
        let (ww, wh) = (r.right - r.left, r.bottom - r.top);
        let (sw, sh) = (GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN));
        let hwnd = CreateWindowExW(
            WS_EX_TOPMOST,
            class.as_ptr(),
            w("Pair Up: scan to pair").as_ptr(),
            style | WS_VISIBLE,
            (sw - ww) / 2,
            (sh - wh) / 2,
            ww,
            wh,
            owner,
            std::ptr::null_mut(),
            inst,
            std::ptr::null(),
        );
        WND.with(|w| *w.borrow_mut() = hwnd);
        SetTimer(hwnd, TIMER, 500, None);
        SetForegroundWindow(hwnd);
    }
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_PAINT => {
            unsafe {
                let mut ps: PAINTSTRUCT = std::mem::zeroed();
                let dc = BeginPaint(hwnd, &mut ps);
                let mut rc: RECT = std::mem::zeroed();
                GetClientRect(hwnd, &mut rc);
                let white = CreateSolidBrush(0x00FFFFFF);
                let black = CreateSolidBrush(0x00000000);
                FillRect(dc, &rc, white);
                QR.with(|q| {
                    if let Some(s) = q.borrow().as_ref() {
                        let m = (rc.right / (s.width as i32 + 8)).max(1);
                        let off = (rc.right - m * s.width as i32) / 2;
                        for y in 0..s.width {
                            for x in 0..s.width {
                                if s.modules[y * s.width + x] {
                                    let r = RECT {
                                        left: off + x as i32 * m,
                                        top: off + y as i32 * m,
                                        right: off + (x as i32 + 1) * m,
                                        bottom: off + (y as i32 + 1) * m,
                                    };
                                    FillRect(dc, &r, black);
                                }
                            }
                        }
                        SetBkMode(dc, TRANSPARENT as _);
                        let font = GetStockObject(DEFAULT_GUI_FONT);
                        SelectObject(dc, font);
                        let lines = format!(
                            "Open the phone's camera and point it at this code.\n{}  ·  works once, for 10 minutes",
                            s.code_text
                        );
                        let mut tr = RECT { left: 8, top: rc.right - m * 2, right: rc.right - 8, bottom: rc.bottom - 4 };
                        let wl = w(&lines);
                        DrawTextW(dc, wl.as_ptr(), -1, &mut tr, DT_CENTER | DT_WORDBREAK);
                    }
                });
                DeleteObject(white as _);
                DeleteObject(black as _);
                EndPaint(hwnd, &ps);
            }
            0
        }
        WM_TIMER => {
            // Close as soon as a phone has paired with this code.
            let done = QR.with(|q| q.borrow().as_ref().map(|s| s.shared.lock().unwrap().qr_paired).unwrap_or(false));
            if done {
                unsafe { DestroyWindow(hwnd) };
            }
            0
        }
        WM_KEYDOWN if wp == 0x1B => {
            // Esc closes the window
            unsafe { DestroyWindow(hwnd) };
            0
        }
        WM_DESTROY => {
            unsafe { KillTimer(hwnd, TIMER) };
            WND.with(|w| *w.borrow_mut() = std::ptr::null_mut());
            QR.with(|q| {
                if let Some(s) = q.borrow_mut().take() {
                    s.shared.lock().unwrap().qr = None; // unused code dies with the window
                }
            });
            0
        }
        _ => unsafe { DefWindowProcW(hwnd, msg, wp, lp) },
    }
}

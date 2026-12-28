//! First-start setup: let the phone reach this PC, get the phone app, scan to pair, ready. Everything
//! happens on the same Wi-Fi; what the phone may do and control over the internet are options on the
//! last page. Whoever starts with the phone app lands on the same codes, so both orders work.
//!
//! config.txt keeps the page (`setup=`), because lock screen control restarts Pair Up as administrator.

use crate::{tray, Shared};
use std::cell::RefCell;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

const APP_URL: &str = "https://github.com/JudeCJz/pair-up/releases/latest/download/PairUp.apk";
const SITE: &str = "judecjz.github.io/pair-up";

pub const DONE: u8 = 0;
const ALLOW: u8 = 1;
const GET_APP: u8 = 2;
const PAIR: u8 = 3;
const READY: u8 = 4;

/// Client size at 100 % scaling.
const W: i32 = 520;
const H: i32 = 640;
const PAD: i32 = 36;
const TIMER: usize = 1;

// The app's Obsidian Red, as 0xRRGGBB.
const BASE: u32 = 0x1A1B1E;
const CARD: u32 = 0x25282E;
const LINE: u32 = 0x2B2E36;
const INK: u32 = 0xF2F3F5;
const MUTED: u32 = 0xA0A4AB;
const RED: u32 = 0xFF2E2E;
const GREEN: u32 = 0x35C46A;

/// The rules for the phone exist. Asked in the background: netsh takes a moment.
static REACHABLE: AtomicBool = AtomicBool::new(false);
static OPEN: AtomicBool = AtomicBool::new(false);

#[derive(Clone, Copy, PartialEq, Debug)]
enum Hit {
    Main,
    Back,
    Skip,
    Row(usize),
}

struct Code {
    width: usize,
    dark: Vec<bool>,
}

impl Code {
    fn new(url: String) -> Option<Code> {
        let q = qrcode::QrCode::new(url.as_bytes()).ok()?;
        Some(Code { width: q.width(), dark: q.to_colors().into_iter().map(|c| c == qrcode::Color::Dark).collect() })
    }
}

/// What a page shows; made fresh for every picture.
#[derive(Default)]
struct Page {
    step: u8,
    pin: String,
    phone: String,
    reachable: bool,
    /// (title, what it means, on)
    rows: Vec<(&'static str, &'static str, bool)>,
}

struct State {
    shared: Arc<Mutex<Shared>>,
    step: u8,
    code: Option<Code>,
    code_at: Instant,
    /// Phones paired when the pairing page opened: one more means it worked, by code or by PIN.
    phones: usize,
    hover: Option<Hit>,
    focus: Option<Hit>,
}

thread_local! {
    static STATE: RefCell<Option<State>> = const { RefCell::new(None) };
    static WND: RefCell<HWND> = const { RefCell::new(std::ptr::null_mut()) };
}

fn w(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

fn rgb(c: u32) -> COLORREF {
    (c & 0xFF) << 16 | (c & 0xFF00) | c >> 16
}

/// Row number to tray command, in the order of [rows].
const ROWS: [usize; 7] = [
    tray::ID_AUTOSTART,
    tray::ID_FILES_ALLOWED,
    tray::ID_POWER,
    tray::ID_MIC,
    tray::ID_NOTIFY,
    tray::ID_LOCKSCREEN,
    tray::ID_RELAY,
];

fn page(s: &State) -> Page {
    let cfg = s.shared.lock().unwrap();
    let mut p = Page {
        step: s.step,
        pin: cfg.cfg.pin.clone(),
        phone: cfg.cfg.devices.last().map(|d| d.name.clone()).unwrap_or_default(),
        reachable: REACHABLE.load(Ordering::Relaxed),
        rows: Vec::new(),
    };
    if s.step == READY {
        p.rows = vec![
            ("Start with Windows", "Your phone finds this PC right away", tray::autostart_enabled()),
            ("Files, commands and terminal", "Browse, send and open files", cfg.cfg.files_allowed),
            ("Power", "Sleep, restart and shut down", cfg.cfg.power_allowed),
            ("Microphone and speaking", "The PC always shows when it is on", cfg.cfg.mic_allowed),
            ("Phone notifications", "Shown on this PC, if the phone sends them", cfg.cfg.notify_allowed),
            ("Lock screen and admin windows", "Windows asks for permission once", crate::unlock::service_installed()),
            ("Use it over the internet", "Optional, needs your own free relay", cfg.cfg.relay_enabled && !cfg.cfg.relay_url.is_empty()),
        ];
    }
    p
}

// ---------- layout (100 % scaling) ----------

const BUTTON: RECT = RECT { left: PAD, top: H - 100, right: W - PAD, bottom: H - 54 };
const LOWER_LEFT: RECT = RECT { left: PAD, top: H - 46, right: W / 2, bottom: H - 14 };
const LOWER_RIGHT: RECT = RECT { left: W / 2, top: H - 46, right: W - PAD, bottom: H - 14 };
const ROW_TOP: i32 = 150;
const ROW_H: i32 = 54;
const CODE_TOP: i32 = 168;
const CODE_SIDE: i32 = 250;

fn row_rect(i: usize) -> RECT {
    let top = ROW_TOP + i as i32 * ROW_H;
    RECT { left: PAD, top, right: W - PAD, bottom: top + ROW_H }
}

/// What can be clicked on a page, in Tab order.
fn hits(p: &Page) -> Vec<(Hit, RECT)> {
    let mut v: Vec<(Hit, RECT)> = (0..p.rows.len()).map(|i| (Hit::Row(i), row_rect(i))).collect();
    if p.step != PAIR {
        v.push((Hit::Main, BUTTON));
    }
    if matches!(p.step, GET_APP | PAIR) {
        v.push((Hit::Back, LOWER_LEFT));
    }
    if matches!(p.step, ALLOW | PAIR) {
        v.push((Hit::Skip, LOWER_RIGHT));
    }
    v
}

fn inside(r: &RECT, x: i32, y: i32) -> bool {
    x >= r.left && x < r.right && y >= r.top && y < r.bottom
}

// ---------- drawing ----------

/// Shapes are drawn four times as large and scaled down: smooth edges without another library.
const FINE: i32 = 4;

struct Pen {
    dc: HDC,
    /// Pixels per unit.
    k: f32,
}

impl Pen {
    fn px(&self, v: i32) -> i32 {
        (v as f32 * self.k).round() as i32
    }

    fn rect(&self, r: &RECT) -> RECT {
        RECT { left: self.px(r.left), top: self.px(r.top), right: self.px(r.right), bottom: self.px(r.bottom) }
    }

    fn fill(&self, r: &RECT, color: u32) {
        unsafe {
            let b = CreateSolidBrush(rgb(color));
            FillRect(self.dc, &self.rect(r), b);
            DeleteObject(b as _);
        }
    }

    fn round(&self, r: &RECT, radius: i32, color: u32) {
        unsafe {
            let b = CreateSolidBrush(rgb(color));
            let old = SelectObject(self.dc, b as _);
            let pen = SelectObject(self.dc, GetStockObject(NULL_PEN));
            let q = self.rect(r);
            RoundRect(self.dc, q.left, q.top, q.right + 1, q.bottom + 1, self.px(radius * 2), self.px(radius * 2));
            SelectObject(self.dc, pen);
            SelectObject(self.dc, old);
            DeleteObject(b as _);
        }
    }

    fn text(&self, s: &str, r: &RECT, size: i32, weight: i32, color: u32, flags: u32) {
        unsafe {
            let font = CreateFontW(
                -self.px(size), 0, 0, 0, weight, 0, 0, 0, DEFAULT_CHARSET as _, OUT_DEFAULT_PRECIS as _, CLIP_DEFAULT_PRECIS as _,
                CLEARTYPE_QUALITY as _, DEFAULT_PITCH as _, w("Segoe UI").as_ptr(),
            );
            let old = SelectObject(self.dc, font as _);
            SetBkMode(self.dc, TRANSPARENT as _);
            SetTextColor(self.dc, rgb(color));
            let mut q = self.rect(r);
            DrawTextW(self.dc, w(s).as_ptr(), -1, &mut q, flags | DT_NOPREFIX);
            SelectObject(self.dc, old);
            DeleteObject(font as _);
        }
    }
}

fn shapes(p: &Pen, page: &Page, hover: Option<Hit>, focus: Option<Hit>) {
    p.fill(&RECT { left: 0, top: 0, right: W, bottom: H }, BASE);
    // Where we are.
    for i in 0..4 {
        let on = i < page.step as i32;
        let left = PAD + i * 40;
        p.round(&RECT { left, top: 34, right: left + 32, bottom: 38 }, 2, if on { RED } else { LINE });
    }
    for (hit, r) in hits(page) {
        if focus == Some(hit) {
            let g = if matches!(hit, Hit::Row(_)) { 8 } else { 3 };
            let edge = |d: i32| RECT { left: r.left - d, top: r.top - d.min(3), right: r.right + d, bottom: r.bottom + d.min(3) };
            p.round(&edge(g), 14, INK);
            p.round(&RECT { left: r.left - g + 2, top: r.top - 1, right: r.right + g - 2, bottom: r.bottom + 1 }, 12, BASE);
        }
        match hit {
            Hit::Main => p.round(&r, 14, if hover == Some(hit) { 0xFF4A4A } else { RED }),
            Hit::Row(i) => {
                let on = page.rows[i].2;
                let mid = (r.top + r.bottom) / 2;
                let t = RECT { left: r.right - 44, top: mid - 12, right: r.right, bottom: mid + 12 };
                p.round(&t, 12, if on { RED } else { CARD });
                let x = if on { t.right - 21 } else { t.left + 3 };
                p.round(&RECT { left: x, top: t.top + 3, right: x + 18, bottom: t.bottom - 3 }, 9, if on { 0xFFFFFF } else { MUTED });
                if i + 1 < page.rows.len() && focus.is_none() {
                    p.fill(&RECT { left: r.left, top: r.bottom - 1, right: r.right, bottom: r.bottom }, LINE);
                }
            }
            _ => {}
        }
    }
    if matches!(page.step, GET_APP | PAIR) {
        let left = (W - CODE_SIDE) / 2;
        p.round(&RECT { left, top: CODE_TOP, right: left + CODE_SIDE, bottom: CODE_TOP + CODE_SIDE }, 18, 0xFFFFFF);
    }
    if page.step == ALLOW {
        // PC and phone in the same network.
        let y = 300;
        p.round(&RECT { left: 130, top: y, right: 250, bottom: y + 78 }, 10, CARD);
        p.round(&RECT { left: 138, top: y + 8, right: 242, bottom: y + 70 }, 5, BASE);
        p.round(&RECT { left: 116, top: y + 82, right: 264, bottom: y + 90 }, 4, CARD);
        p.round(&RECT { left: 342, top: y - 6, right: 398, bottom: y + 92 }, 12, CARD);
        p.round(&RECT { left: 348, top: y + 4, right: 392, bottom: y + 78 }, 6, BASE);
        for i in 0..3 {
            let x = 284 + i * 16;
            p.round(&RECT { left: x, top: y + 38, right: x + 8, bottom: y + 46 }, 4, if page.reachable { GREEN } else { RED });
        }
    }
}

fn words(p: &Pen, page: &Page, hover: Option<Hit>) {
    let line = |top: i32, h: i32| RECT { left: PAD, top, right: W - PAD, bottom: top + h };
    let (title, text) = match page.step {
        ALLOW => ("Welcome to Pair Up", "Put this PC and your phone on the same Wi-Fi. Then let your phone reach this PC. Windows asks for permission once.".to_string()),
        GET_APP => ("Get the app on your phone", "Point the phone's camera at the code and install the app. Already have it? Just continue.".to_string()),
        PAIR => ("Scan to pair", "Point the phone's camera at this code and open the link. That's all.".to_string()),
        _ => (
            "You're ready",
            if page.phone.is_empty() { "Pair a phone at any time from the icon next to the clock.".to_string() } else { format!("{} is paired. Change these at any time from the icon next to the clock.", page.phone) },
        ),
    };
    p.text(title, &line(54, 40), 27, 600, INK, DT_SINGLELINE);
    p.text(&text, &line(96, 50), 15, 400, MUTED, DT_WORDBREAK);
    for (hit, r) in hits(page) {
        let tint = if hover == Some(hit) { INK } else { MUTED };
        match hit {
            Hit::Main => {
                let t = match page.step {
                    ALLOW if !page.reachable => "Allow",
                    READY => "Done",
                    _ => "Continue",
                };
                p.text(t, &r, 16, 600, 0x1A0404, DT_CENTER | DT_VCENTER | DT_SINGLELINE);
            }
            Hit::Back => p.text("Back", &r, 14, 400, tint, DT_LEFT | DT_VCENTER | DT_SINGLELINE),
            Hit::Skip => p.text(if page.step == PAIR { "Pair later" } else { "Skip" }, &r, 14, 400, tint, DT_RIGHT | DT_VCENTER | DT_SINGLELINE),
            Hit::Row(i) => {
                let (name, about, _) = page.rows[i];
                p.text(name, &RECT { left: r.left, top: r.top + 7, right: r.right - 56, bottom: r.top + 29 }, 15, 600, INK, DT_SINGLELINE | DT_END_ELLIPSIS);
                p.text(about, &RECT { left: r.left, top: r.top + 28, right: r.right - 56, bottom: r.bottom }, 13, 400, MUTED, DT_SINGLELINE | DT_END_ELLIPSIS);
            }
        }
    }
    let below = CODE_TOP + CODE_SIDE + 18;
    match page.step {
        ALLOW => {
            let t = if page.reachable { "Your phone can reach this PC." } else { "Only devices in your own network can." };
            p.text(t, &line(420, 24), 14, 400, if page.reachable { GREEN } else { MUTED }, DT_CENTER | DT_SINGLELINE);
        }
        GET_APP => p.text(&format!("Or open {SITE} on the phone"), &line(below, 24), 14, 400, MUTED, DT_CENTER | DT_SINGLELINE),
        PAIR => {
            p.text("Or open the app, tap this PC and type", &line(below, 24), 14, 400, MUTED, DT_CENTER | DT_SINGLELINE);
            let spaced: String = page.pin.chars().map(|c| format!("{c} ")).collect();
            p.text(spaced.trim_end(), &line(below + 24, 44), 30, 600, INK, DT_CENTER | DT_SINGLELINE);
            p.text("Waiting for your phone. It must be on the same Wi-Fi.", &line(below + 80, 24), 14, 400, MUTED, DT_CENTER | DT_SINGLELINE);
        }
        _ => {}
    }
}

/// Draws the page into `dc`, `k` pixels per unit.
fn draw(dc: HDC, k: f32, page: &Page, code: Option<&Code>, hover: Option<Hit>, focus: Option<Hit>) {
    unsafe {
        let p = Pen { dc, k };
        let (cw, ch) = (p.px(W), p.px(H));
        let fine = CreateCompatibleDC(dc);
        let big = CreateCompatibleBitmap(dc, cw * FINE, ch * FINE);
        let old = SelectObject(fine, big as _);
        shapes(&Pen { dc: fine, k: k * FINE as f32 }, page, hover, focus);
        SetStretchBltMode(dc, HALFTONE);
        SetBrushOrgEx(dc, 0, 0, std::ptr::null_mut());
        StretchBlt(dc, 0, 0, cw, ch, fine, 0, 0, cw * FINE, ch * FINE, SRCCOPY);
        SelectObject(fine, old);
        DeleteObject(big as _);
        DeleteDC(fine);
        words(&p, page, hover);
        if let (true, Some(c)) = (matches!(page.step, GET_APP | PAIR), code) {
            // Whole pixels per module, so phones read it easily.
            let side = p.px(CODE_SIDE);
            let m = (side / (c.width as i32 + 6)).max(1);
            let left = (cw - m * c.width as i32) / 2;
            let top = p.px(CODE_TOP) + (side - m * c.width as i32) / 2;
            let black = CreateSolidBrush(0);
            for (i, _) in c.dark.iter().enumerate().filter(|(_, d)| **d) {
                let (x, y) = (left + (i % c.width) as i32 * m, top + (i / c.width) as i32 * m);
                FillRect(dc, &RECT { left: x, top: y, right: x + m, bottom: y + m }, black);
            }
            DeleteObject(black as _);
        }
    }
}

// ---------- behaviour ----------

/// Shows the setup, or brings it forward.
pub fn show(owner_icon: HICON, shared: Arc<Mutex<Shared>>) {
    let existing = WND.with(|w| *w.borrow());
    if !existing.is_null() {
        unsafe { SetForegroundWindow(existing) };
        return;
    }
    let step = match shared.lock().unwrap().cfg.setup {
        s @ ALLOW..=READY => s,
        _ => ALLOW,
    };
    STATE.with(|s| {
        *s.borrow_mut() = Some(State { shared, step: ALLOW, code: None, code_at: Instant::now(), phones: 0, hover: None, focus: None });
    });
    OPEN.store(true, Ordering::Relaxed);
    let _ = std::thread::Builder::new().name("setup-check".into()).spawn(|| {
        while OPEN.load(Ordering::Relaxed) {
            REACHABLE.store(crate::unlock::phone_allowed(), Ordering::Relaxed);
            std::thread::sleep(Duration::from_millis(1500));
        }
    });
    go(step);
    unsafe {
        let inst = GetModuleHandleW(std::ptr::null());
        let class = w("PairUpSetup");
        let wc = WNDCLASSW {
            style: CS_HREDRAW | CS_VREDRAW,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: inst,
            hIcon: owner_icon,
            hCursor: LoadCursorW(std::ptr::null_mut(), IDC_ARROW),
            hbrBackground: std::ptr::null_mut(),
            lpszMenuName: std::ptr::null(),
            lpszClassName: class.as_ptr(),
        };
        RegisterClassW(&wc);
        let dpi = windows_sys::Win32::UI::HiDpi::GetDpiForSystem();
        let k = dpi as f32 / 96.0;
        let style = WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX;
        let mut r = RECT { left: 0, top: 0, right: (W as f32 * k).round() as i32, bottom: (H as f32 * k).round() as i32 };
        windows_sys::Win32::UI::HiDpi::AdjustWindowRectExForDpi(&mut r, style, 0, 0, dpi);
        let (ww, wh) = (r.right - r.left, r.bottom - r.top);
        let (sw, sh) = (GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN));
        let hwnd = CreateWindowExW(
            WS_EX_APPWINDOW, class.as_ptr(), w("Pair Up").as_ptr(), style, (sw - ww) / 2, ((sh - wh) / 2).max(0), ww, wh,
            std::ptr::null_mut(), std::ptr::null_mut(), inst, std::ptr::null(),
        );
        if hwnd.is_null() {
            OPEN.store(false, Ordering::Relaxed);
            return;
        }
        let dark: i32 = 1;
        windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute(hwnd, 20, &dark as *const i32 as *const _, 4);
        WND.with(|w| *w.borrow_mut() = hwnd);
        SetTimer(hwnd, TIMER, 500, None);
        ShowWindow(hwnd, SW_SHOW);
        SetForegroundWindow(hwnd);
    }
}

/// Opens page `step` and remembers it.
fn go(step: u8) {
    STATE.with(|cell| {
        let mut guard = cell.borrow_mut();
        let Some(s) = guard.as_mut() else { return };
        s.step = step;
        s.focus = None;
        s.hover = None;
        s.code = None;
        match step {
            GET_APP => s.code = Code::new(APP_URL.into()),
            PAIR => {
                s.code_at = Instant::now();
                s.code = Code::new(crate::qr::new_link(&s.shared));
            }
            _ => {}
        }
        let mut sh = s.shared.lock().unwrap();
        s.phones = sh.cfg.devices.len();
        if step != PAIR {
            sh.qr = None; // an unused code dies with its page
        }
        sh.qr_paired = false;
        if sh.cfg.setup != step {
            sh.cfg.setup = step;
            sh.cfg.save();
        }
    });
    repaint();
}

fn repaint() {
    let hwnd = WND.with(|w| *w.borrow());
    if !hwnd.is_null() {
        unsafe { InvalidateRect(hwnd, std::ptr::null(), 0) };
    }
}

fn with<T>(f: impl FnOnce(&mut State) -> T) -> Option<T> {
    STATE.with(|s| s.borrow_mut().as_mut().map(f))
}

/// Never called with STATE borrowed: the tray's questions run a message loop.
fn act(hwnd: HWND, hit: Hit) {
    let Some(step) = with(|s| s.step) else { return };
    match (hit, step) {
        (Hit::Main, ALLOW) => {
            if REACHABLE.load(Ordering::Relaxed) {
                go(GET_APP);
            } else {
                tray::allow_phone(hwnd); // the timer goes on once the rule is there
            }
        }
        (Hit::Main, GET_APP) => go(PAIR),
        (Hit::Main, _) => unsafe {
            DestroyWindow(hwnd);
        },
        (Hit::Back, _) => go(if step == PAIR { GET_APP } else { ALLOW }),
        (Hit::Skip, ALLOW) => go(GET_APP),
        (Hit::Skip, _) => go(READY),
        (Hit::Row(i), _) => {
            // One question at a time: the window waits while the tray asks.
            unsafe { EnableWindow(hwnd, 0) };
            tray::command(match ROWS[i] {
                tray::ID_LOCKSCREEN if crate::unlock::service_installed() => tray::ID_LOCKSCREEN_REMOVE,
                id => id,
            });
            if !tray::closing() {
                unsafe {
                    EnableWindow(hwnd, 1);
                    SetForegroundWindow(hwnd);
                }
            }
            repaint();
        }
    }
}

fn hit_at(hwnd: HWND, lp: LPARAM) -> Option<Hit> {
    let k = unsafe { windows_sys::Win32::UI::HiDpi::GetDpiForWindow(hwnd) } as f32 / 96.0;
    let (x, y) = ((lp & 0xFFFF) as i16 as f32 / k, (lp >> 16 & 0xFFFF) as i16 as f32 / k);
    with(|s| hits(&page(s)).into_iter().find(|(_, r)| inside(r, x as i32, y as i32)).map(|h| h.0)).flatten()
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_PAINT => {
            unsafe {
                let mut ps: PAINTSTRUCT = std::mem::zeroed();
                let dc = BeginPaint(hwnd, &mut ps);
                let mut rc: RECT = std::mem::zeroed();
                GetClientRect(hwnd, &mut rc);
                let mem = CreateCompatibleDC(dc);
                let bmp = CreateCompatibleBitmap(dc, rc.right, rc.bottom);
                let old = SelectObject(mem, bmp as _);
                let k = windows_sys::Win32::UI::HiDpi::GetDpiForWindow(hwnd) as f32 / 96.0;
                with(|s| draw(mem, k, &page(s), s.code.as_ref(), s.hover, s.focus));
                BitBlt(dc, 0, 0, rc.right, rc.bottom, mem, 0, 0, SRCCOPY);
                SelectObject(mem, old);
                DeleteObject(bmp as _);
                DeleteDC(mem);
                EndPaint(hwnd, &ps);
            }
            0
        }
        WM_ERASEBKGND => 1,
        WM_MOUSEMOVE => {
            let h = hit_at(hwnd, lp);
            if with(|s| std::mem::replace(&mut s.hover, h) != h) == Some(true) {
                repaint();
            }
            0
        }
        WM_SETCURSOR if (lp & 0xFFFF) as u32 == HTCLIENT => {
            let hand = with(|s| s.hover.is_some()) == Some(true);
            unsafe { SetCursor(LoadCursorW(std::ptr::null_mut(), if hand { IDC_HAND } else { IDC_ARROW })) };
            1
        }
        WM_LBUTTONUP => {
            if let Some(h) = hit_at(hwnd, lp) {
                with(|s| s.focus = None);
                act(hwnd, h);
            }
            0
        }
        WM_KEYDOWN => {
            match wp as u16 {
                VK_TAB => {
                    let back = unsafe { GetKeyState(VK_SHIFT as i32) } < 0;
                    with(|s| {
                        let all: Vec<Hit> = hits(&page(s)).into_iter().map(|h| h.0).collect();
                        let n = all.len();
                        let at = s.focus.and_then(|f| all.iter().position(|h| *h == f));
                        s.focus = (n > 0).then(|| all[match at {
                            None => if back { n - 1 } else { 0 },
                            Some(i) => (i + if back { n - 1 } else { 1 }) % n,
                        }]);
                    });
                    repaint();
                }
                VK_RETURN | VK_SPACE => {
                    let first = if with(|s| s.step) == Some(PAIR) { None } else { Some(Hit::Main) };
                    if let Some(h) = with(|s| s.focus).flatten().or(first) {
                        act(hwnd, h);
                    }
                }
                _ => {}
            }
            0
        }
        WM_TIMER => {
            let reachable = REACHABLE.load(Ordering::Relaxed);
            // (page, a phone was paired, the code is about to run out)
            let now = with(|s| {
                let sh = s.shared.lock().unwrap();
                (s.step, sh.qr_paired || sh.cfg.devices.len() > s.phones, s.code_at.elapsed() > Duration::from_secs(540))
            });
            match now {
                Some((ALLOW, false, _)) if reachable && ASKED.swap(false, Ordering::Relaxed) => go(GET_APP),
                Some((ALLOW | GET_APP | PAIR, true, _)) => {
                    go(READY);
                    unsafe { SetForegroundWindow(hwnd) };
                }
                Some((PAIR, false, true)) => go(PAIR), // a fresh code
                Some((ALLOW | READY, ..)) => repaint(),
                _ => {}
            }
            0
        }
        WM_DESTROY => {
            unsafe { KillTimer(hwnd, TIMER) };
            OPEN.store(false, Ordering::Relaxed);
            WND.with(|w| *w.borrow_mut() = std::ptr::null_mut());
            if let Some(s) = STATE.with(|s| s.borrow_mut().take()) {
                let mut sh = s.shared.lock().unwrap();
                sh.qr = None;
                // Pair Up itself is closing (lock screen control restarts it): goes on afterwards.
                if !tray::closing() {
                    sh.cfg.setup = DONE;
                    sh.cfg.save();
                }
            }
            0
        }
        _ => unsafe { DefWindowProcW(hwnd, msg, wp, lp) },
    }
}

/// "Allow" was pressed: go on by itself when it worked.
static ASKED: AtomicBool = AtomicBool::new(false);

pub fn asked() {
    ASKED.store(true, Ordering::Relaxed);
}

pub fn is_reachable() -> bool {
    REACHABLE.load(Ordering::Relaxed)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Draws every page into a file instead of the screen: `cargo test setup_pages`, then look at
    /// %TEMP%\pairup-setup-*.bmp.
    #[test]
    fn setup_pages() {
        let rows: Vec<_> = ["Start with Windows", "Files, commands and terminal", "Power", "Microphone and speaking", "Phone notifications", "Lock screen and admin windows", "Use it over the internet"]
            .iter()
            .enumerate()
            .map(|(i, t)| (*t, "What it means, in a few words", i < 5))
            .collect();
        for step in ALLOW..=READY {
            let p = Page { step, pin: "4821".into(), phone: "Pixel 9".into(), reachable: false, rows: if step == READY { rows.clone() } else { Vec::new() } };
            let code = Code::new(if step == GET_APP { APP_URL.into() } else { format!("pairup://pair?h=192.168.1.20,10.0.0.2&n=MY-PC&c={}", "A".repeat(16)) }).unwrap();
            assert!(code.dark.len() == code.width * code.width);
            // Nothing that can be pressed lies on something else.
            let all = hits(&p);
            for (i, (a, r)) in all.iter().enumerate() {
                assert!(r.left >= 0 && r.right <= W && r.top >= 0 && r.bottom <= H, "{a:?}");
                for (b, q) in &all[i + 1..] {
                    assert!(r.right <= q.left || q.right <= r.left || r.bottom <= q.top || q.bottom <= r.top, "{a:?} {b:?}");
                }
            }
            unsafe {
                let screen = GetDC(std::ptr::null_mut());
                let dc = CreateCompatibleDC(screen);
                let k = 1.5;
                let (cw, ch) = ((W as f32 * k) as i32, (H as f32 * k) as i32);
                let mut bi: BITMAPINFO = std::mem::zeroed();
                bi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
                bi.bmiHeader.biWidth = cw;
                bi.bmiHeader.biHeight = -ch;
                bi.bmiHeader.biPlanes = 1;
                bi.bmiHeader.biBitCount = 32;
                let mut bits: *mut core::ffi::c_void = std::ptr::null_mut();
                let bmp = CreateDIBSection(dc, &bi, DIB_RGB_COLORS, &mut bits, std::ptr::null_mut(), 0);
                let old = SelectObject(dc, bmp as _);
                draw(dc, k, &p, Some(&code), None, (step == READY).then_some(Hit::Row(1)));
                GdiFlush();
                let px = std::slice::from_raw_parts(bits as *const u8, (cw * ch * 4) as usize);
                assert!(px.chunks(4).any(|c| c[2] > 200 && c[1] < 90), "no red on page {step}");
                let mut f = b"BM".to_vec();
                for v in [54 + px.len() as u32, 0, 54, 40, cw as u32, (-ch) as u32, 1 | 32 << 16, 0, 0, 0, 0, 0, 0] {
                    f.extend(v.to_le_bytes());
                }
                f.extend(px);
                std::fs::write(std::env::temp_dir().join(format!("pairup-setup-{step}.bmp")), f).unwrap();
                SelectObject(dc, old);
                DeleteObject(bmp as _);
                DeleteDC(dc);
                ReleaseDC(std::ptr::null_mut(), screen);
            }
        }
    }
}

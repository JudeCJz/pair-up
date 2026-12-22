//! PROJECT stream: pictures from the phone (screen mirror, phone camera, one photo) shown in a
//! window on the PC.
//!
//! Threads per stream:
//! - the stream thread reads frames and decodes JPEGs with WIC; only the newest picture is kept,
//! - one window thread owns the window and its message loop (never touches the network),
//! - one writer thread sends credits `[1]` and the final `[0]` back to the phone.
//!
//! Flow control: after each picture is drawn (or dropped for a newer one) the phone gets one
//! credit back; it keeps at most 2 pictures in flight, so lag never builds up.

use crate::stream::Secure;
use std::cell::RefCell;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc::{channel, Sender};
use std::sync::{Arc, Mutex};
use windows::Win32::Graphics::Imaging::*;
use windows::Win32::System::Com::{CoCreateInstance, CoInitializeEx, CoUninitialize, CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::{VK_ESCAPE, VK_F11};
use windows_sys::Win32::UI::WindowsAndMessaging::*;

const WM_APP_FRAME: u32 = WM_APP + 1;
const WM_APP_END: u32 = WM_APP + 2;
/// More windows than this at once is surely a mistake (or abuse): refuse the stream.
const MAX_WINDOWS: usize = 4;
static OPEN: AtomicUsize = AtomicUsize::new(0);

pub struct Frame {
    w: u32,
    h: u32,
    /// BGRA, top-down, w * 4 bytes per row.
    px: Vec<u8>,
    mirrored: bool,
}

impl Frame {
    fn flip(&mut self) {
        let row = self.w as usize * 4;
        for r in self.px.chunks_exact_mut(row) {
            let w = self.w as usize;
            for x in 0..w / 2 {
                let (a, b) = (x * 4, (w - 1 - x) * 4);
                for k in 0..4 {
                    r.swap(a + k, b + k);
                }
            }
        }
        self.mirrored = !self.mirrored;
    }
}

/// Handed from the stream thread to the window thread.
#[derive(Default)]
struct Slot {
    frame: Option<Frame>,
    /// Pictures received but not yet credited back to the phone.
    owed: u32,
    mirror: bool,
}

enum Out {
    Credit,
    Close,
}

/// Largest rectangle with the picture's aspect ratio inside `cw` x `ch`, centered: (x, y, w, h).
pub fn letterbox(iw: u32, ih: u32, cw: i32, ch: i32) -> (i32, i32, i32, i32) {
    if iw == 0 || ih == 0 || cw <= 0 || ch <= 0 {
        return (0, 0, 0, 0);
    }
    let (iw, ih, cwu, chu) = (iw as u64, ih as u64, cw as u64, ch as u64);
    let (w, h) = if iw * chu > ih * cwu {
        (cwu, (ih * cwu / iw).max(1))
    } else {
        ((iw * chu / ih).max(1), chu)
    };
    let (w, h) = (w as i32, h as i32);
    ((cw - w) / 2, (ch - h) / 2, w, h)
}

/// First window size: the picture's aspect ratio in about 60 % of the work area.
pub fn initial_client(iw: u32, ih: u32, work_w: i32, work_h: i32) -> (i32, i32) {
    let (_, _, w, h) = letterbox(iw, ih, work_w * 6 / 10, work_h * 6 / 10);
    (w.max(160), h.max(120))
}

fn clean_title(raw: &[u8], mode: u8) -> String {
    let t: String = String::from_utf8_lossy(raw).chars().filter(|c| !c.is_control()).take(80).collect();
    let t = t.trim();
    if !t.is_empty() {
        return t.to_string();
    }
    match mode {
        1 => "Phone screen".into(),
        2 => "Phone camera".into(),
        _ => "Photo".into(),
    }
}

fn decode(factory: &IWICImagingFactory, jpeg: &[u8]) -> Option<Frame> {
    if jpeg.is_empty() {
        return None;
    }
    unsafe {
        let stream = factory.CreateStream().ok()?;
        // The WIC stream reads straight from `jpeg`, which outlives every object below.
        stream.InitializeFromMemory(jpeg).ok()?;
        let dec = factory.CreateDecoderFromStream(&stream, std::ptr::null(), WICDecodeMetadataCacheOnDemand).ok()?;
        let src = dec.GetFrame(0).ok()?;
        let conv = factory.CreateFormatConverter().ok()?;
        conv.Initialize(&src, &GUID_WICPixelFormat32bppPBGRA, WICBitmapDitherTypeNone, None::<&IWICPalette>, 0.0, WICBitmapPaletteTypeCustom)
            .ok()?;
        let (mut w, mut h) = (0u32, 0u32);
        conv.GetSize(&mut w, &mut h).ok()?;
        if w == 0 || h == 0 || w > 8192 || h > 8192 {
            return None;
        }
        let mut px = vec![0u8; w as usize * h as usize * 4];
        conv.CopyPixels(std::ptr::null(), w * 4, &mut px).ok()?;
        Some(Frame { w, h, px, mirrored: false })
    }
}

/// Undoes the window counter however the stream ends.
struct OpenGuard;
impl Drop for OpenGuard {
    fn drop(&mut self) {
        OPEN.fetch_sub(1, Ordering::AcqRel);
    }
}

pub fn serve(mut s: Secure) -> std::io::Result<()> {
    if OPEN.fetch_add(1, Ordering::AcqRel) >= MAX_WINDOWS {
        OPEN.fetch_sub(1, Ordering::AcqRel);
        return s.send(&[0]);
    }
    let _guard = OpenGuard;
    let com = unsafe { CoInitializeEx(None, COINIT_MULTITHREADED) }.is_ok();
    let r = serve_inner(s);
    if com {
        unsafe { CoUninitialize() };
    }
    crate::trim_memory_soon();
    r
}

fn serve_inner(mut s: Secure) -> std::io::Result<()> {
    let head = s.recv()?;
    let mode = head.first().copied().unwrap_or(1);
    let title = format!("PC Remote: {}", clean_title(head.get(1..).unwrap_or(&[]), mode));
    let factory: IWICImagingFactory = match unsafe { CoCreateInstance(&CLSID_WICImagingFactory, None, CLSCTX_INPROC_SERVER) } {
        Ok(f) => f,
        Err(_) => return s.send(&[0]), // can't show pictures: tell the phone to stop
    };

    if mode == 4 {
        return crate::webcam::serve(s, &factory);
    }

    // Writer: the only place that sends on this stream after the hello.
    let (tx, rx) = channel::<Out>();
    let mut w = s.try_clone()?;
    std::thread::Builder::new().name("project-tx".into()).spawn(move || {
        for m in rx {
            match m {
                Out::Credit => {
                    if w.send(&[1]).is_err() {
                        break;
                    }
                }
                Out::Close => {
                    let _ = w.send(&[0]);
                    w.shutdown(); // also ends the reader's recv
                    break;
                }
            }
        }
    })?;

    let slot = Arc::new(Mutex::new(Slot::default()));
    let mut hwnd: usize = 0;
    loop {
        let Ok(msg) = s.recv() else { break };
        match msg.first() {
            Some(1) => {
                let Some(frame) = decode(&factory, &msg[1..]) else {
                    let _ = tx.send(Out::Credit); // bad picture: still free its slot on the phone
                    continue;
                };
                if hwnd == 0 {
                    slot.lock().unwrap().owed += 1;
                    match open_window(title.clone(), frame, slot.clone(), tx.clone()) {
                        Some(h) => {
                            hwnd = h;
                            // Picks up the first picture's credit (and any mirror flag sent early).
                            unsafe { PostMessageW(hwnd as HWND, WM_APP_FRAME, 0, 0) };
                        }
                        None => {
                            let _ = tx.send(Out::Close);
                            break;
                        }
                    }
                } else {
                    {
                        let mut sl = slot.lock().unwrap();
                        sl.frame = Some(frame); // an undrawn older picture is dropped here
                        sl.owed += 1;
                    }
                    unsafe { PostMessageW(hwnd as HWND, WM_APP_FRAME, 0, 0) };
                }
            }
            Some(2) => {
                slot.lock().unwrap().mirror = msg.get(1).copied().unwrap_or(0) != 0;
                if hwnd != 0 {
                    unsafe { PostMessageW(hwnd as HWND, WM_APP_FRAME, 0, 0) };
                }
            }
            _ => {}
        }
    }
    // Phone stopped: close the PC window for all modes (screen, camera, and photo).
    if hwnd != 0 {
        unsafe { PostMessageW(hwnd as HWND, WM_APP_END, 0, 0) };
    }
    Ok(())
}

// ---------- window thread ----------

struct Win {
    slot: Arc<Mutex<Slot>>,
    tx: Sender<Out>,
    frame: Frame,
    owed: u32,
    /// Saved placement and style while full screen.
    full: Option<(WINDOWPLACEMENT, isize)>,
}

thread_local! {
    static WIN: RefCell<Option<Win>> = const { RefCell::new(None) };
}

/// Runs `f` on this thread's window state. Returns None (does nothing) if the state is
/// missing or already borrowed: a re-entrant message must never panic the whole app.
fn with_win<R>(f: impl FnOnce(&mut Win) -> R) -> Option<R> {
    WIN.with(|c| c.try_borrow_mut().ok().and_then(|mut g| g.as_mut().map(f)))
}

fn w(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

/// Starts the window thread; returns its HWND once the window exists.
fn open_window(title: String, first: Frame, slot: Arc<Mutex<Slot>>, tx: Sender<Out>) -> Option<usize> {
    let (htx, hrx) = channel::<usize>();
    let close_tx = tx.clone();
    std::thread::Builder::new()
        .name("project-win".into())
        .spawn(move || {
            let hwnd = unsafe { create(&title, &first) };
            if hwnd.is_null() {
                let _ = htx.send(0);
                return;
            }
            WIN.with(|c| *c.borrow_mut() = Some(Win { slot, tx, frame: first, owed: 0, full: None }));
            let _ = htx.send(hwnd as usize);
            unsafe {
                bring_to_front(hwnd);
                let mut msg: MSG = std::mem::zeroed();
                while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {
                    TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }
            }
            WIN.with(|c| c.borrow_mut().take());
        })
        .ok()?;
    match hrx.recv() {
        Ok(h) if h != 0 => Some(h),
        _ => {
            let _ = close_tx.send(Out::Close);
            None
        }
    }
}

unsafe fn create(title: &str, first: &Frame) -> HWND {
    unsafe {
        let inst = GetModuleHandleW(std::ptr::null());
        let class = w("PCRemoteProjector");
        // Registered once per process (the class and its icon live until exit).
        static REGISTERED: std::sync::Once = std::sync::Once::new();
        REGISTERED.call_once(|| {
            let wc = WNDCLASSW {
                style: CS_DBLCLKS | CS_HREDRAW | CS_VREDRAW,
                lpfnWndProc: Some(wndproc),
                cbClsExtra: 0,
                cbWndExtra: 0,
                hInstance: inst,
                hIcon: crate::tray::app_icon(32),
                hCursor: LoadCursorW(std::ptr::null_mut(), IDC_ARROW),
                hbrBackground: std::ptr::null_mut(),
                lpszMenuName: std::ptr::null(),
                lpszClassName: class.as_ptr(),
            };
            RegisterClassW(&wc);
        });

        // Monitor under the mouse: that's where the user is looking.
        let mut pt = POINT { x: 0, y: 0 };
        GetCursorPos(&mut pt);
        let mon = MonitorFromPoint(pt, MONITOR_DEFAULTTOPRIMARY);
        let mut mi: MONITORINFO = std::mem::zeroed();
        mi.cbSize = std::mem::size_of::<MONITORINFO>() as u32;
        let work = if GetMonitorInfoW(mon, &mut mi) != 0 { mi.rcWork } else { RECT { left: 0, top: 0, right: 1280, bottom: 720 } };
        let (ww, wh) = (work.right - work.left, work.bottom - work.top);
        let (cw, ch) = initial_client(first.w, first.h, ww, wh);
        let mut r = RECT { left: 0, top: 0, right: cw, bottom: ch };
        AdjustWindowRectEx(&mut r, WS_OVERLAPPEDWINDOW, 0, 0);
        let (ow, oh) = (r.right - r.left, r.bottom - r.top);
        let x = work.left + (ww - ow).max(0) / 2;
        let y = work.top + (wh - oh).max(0) / 2;
        CreateWindowExW(
            0,
            class.as_ptr(),
            w(title).as_ptr(),
            WS_OVERLAPPEDWINDOW,
            x,
            y,
            ow,
            oh,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            inst,
            std::ptr::null(),
        )
    }
}

/// Windows only lets the foreground app steal focus; raise the window anyway and flash it if
/// focus is refused.
unsafe fn bring_to_front(hwnd: HWND) {
    unsafe {
        ShowWindow(hwnd, SW_SHOWNORMAL);
        SetWindowPos(hwnd, HWND_TOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE);
        SetWindowPos(hwnd, HWND_NOTOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE);
        if SetForegroundWindow(hwnd) == 0 {
            FlashWindow(hwnd, 1);
        }
        UpdateWindow(hwnd);
    }
}

fn send_credits(win: &mut Win) {
    for _ in 0..std::mem::take(&mut win.owed) {
        let _ = win.tx.send(Out::Credit);
    }
}

unsafe fn paint(hwnd: HWND) {
    unsafe {
        let mut ps: PAINTSTRUCT = std::mem::zeroed();
        let hdc = BeginPaint(hwnd, &mut ps);
        let mut rc: RECT = std::mem::zeroed();
        GetClientRect(hwnd, &mut rc);
        let (cw, ch) = (rc.right, rc.bottom);
        if cw > 0 && ch > 0 {
            // Draw into a back buffer, then copy once: no flicker while resizing or streaming.
            let mem = CreateCompatibleDC(hdc);
            let bmp = CreateCompatibleBitmap(hdc, cw, ch);
            let old = SelectObject(mem, bmp as _);
            FillRect(mem, &rc, GetStockObject(BLACK_BRUSH) as HBRUSH);
            with_win(|win| {
                let f = &win.frame;
                let (x, y, dw, dh) = letterbox(f.w, f.h, cw, ch);
                let mut bmi: BITMAPINFO = std::mem::zeroed();
                bmi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
                bmi.bmiHeader.biWidth = f.w as i32;
                bmi.bmiHeader.biHeight = -(f.h as i32); // top-down
                bmi.bmiHeader.biPlanes = 1;
                bmi.bmiHeader.biBitCount = 32;
                bmi.bmiHeader.biCompression = BI_RGB;
                SetStretchBltMode(mem, HALFTONE);
                SetBrushOrgEx(mem, 0, 0, std::ptr::null_mut());
                StretchDIBits(mem, x, y, dw, dh, 0, 0, f.w as i32, f.h as i32, f.px.as_ptr() as *const _, &bmi, DIB_RGB_COLORS, SRCCOPY);
            });
            BitBlt(hdc, 0, 0, cw, ch, mem, 0, 0, SRCCOPY);
            SelectObject(mem, old);
            DeleteObject(bmp as _);
            DeleteDC(mem);
        }
        EndPaint(hwnd, &ps);
        with_win(send_credits);
    }
}

/// Borderless full screen on the monitor the window is on, and back.
unsafe fn toggle_full(hwnd: HWND) {
    unsafe {
        let saved = with_win(|win| win.full.take()).flatten();
        match saved {
            Some((wp, style)) => {
                SetWindowLongPtrW(hwnd, GWL_STYLE, style);
                SetWindowPlacement(hwnd, &wp);
                SetWindowPos(
                    hwnd,
                    std::ptr::null_mut(),
                    0,
                    0,
                    0,
                    0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOOWNERZORDER | SWP_FRAMECHANGED,
                );
            }
            None => {
                let mut wp: WINDOWPLACEMENT = std::mem::zeroed();
                wp.length = std::mem::size_of::<WINDOWPLACEMENT>() as u32;
                let mut mi: MONITORINFO = std::mem::zeroed();
                mi.cbSize = std::mem::size_of::<MONITORINFO>() as u32;
                let mon = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
                if GetWindowPlacement(hwnd, &mut wp) == 0 || GetMonitorInfoW(mon, &mut mi) == 0 {
                    return;
                }
                let style = GetWindowLongPtrW(hwnd, GWL_STYLE);
                with_win(|win| win.full = Some((wp, style)));
                SetWindowLongPtrW(hwnd, GWL_STYLE, style & !(WS_OVERLAPPEDWINDOW as isize));
                let m = mi.rcMonitor;
                SetWindowPos(
                    hwnd,
                    HWND_TOP,
                    m.left,
                    m.top,
                    m.right - m.left,
                    m.bottom - m.top,
                    SWP_NOOWNERZORDER | SWP_FRAMECHANGED,
                );
            }
        }
    }
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    unsafe {
        match msg {
            WM_APP_FRAME => {
                let iconic = IsIconic(hwnd) != 0;
                with_win(|win| {
                    let (frame, owed, mirror) = {
                        let mut sl = win.slot.lock().unwrap();
                        (sl.frame.take(), std::mem::take(&mut sl.owed), sl.mirror)
                    };
                    if let Some(f) = frame {
                        win.frame = f;
                    }
                    win.owed += owed;
                    if win.frame.mirrored != mirror {
                        win.frame.flip();
                    }
                    // Minimized windows get no WM_PAINT; don't stall the phone meanwhile.
                    if iconic {
                        send_credits(win);
                    }
                });
                InvalidateRect(hwnd, std::ptr::null(), 0);
                0
            }
            WM_PAINT => {
                paint(hwnd);
                0
            }
            WM_ERASEBKGND => 1, // everything is painted in WM_PAINT
            WM_LBUTTONDBLCLK => {
                toggle_full(hwnd);
                0
            }
            WM_KEYDOWN => {
                let full = with_win(|win| win.full.is_some()).unwrap_or(false);
                if (wp as u16 == VK_ESCAPE && full) || wp as u16 == VK_F11 {
                    toggle_full(hwnd);
                }
                0
            }
            WM_GETMINMAXINFO => {
                let mm = &mut *(lp as *mut MINMAXINFO);
                mm.ptMinTrackSize = POINT { x: 200, y: 150 };
                0
            }
            WM_APP_END => {
                DestroyWindow(hwnd);
                0
            }
            WM_DESTROY => {
                // Closed by the user (or the stream ended): tell the phone to stop capturing.
                with_win(|win| {
                    send_credits(win);
                    let _ = win.tx.send(Out::Close);
                });
                PostQuitMessage(0);
                0
            }
            _ => DefWindowProcW(hwnd, msg, wp, lp),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn letterbox_math() {
        // Wide picture in a square: full width, centered vertically.
        assert_eq!(letterbox(1920, 1080, 1000, 1000), (0, 219, 1000, 562));
        // Tall picture in a wide window: full height, centered horizontally.
        assert_eq!(letterbox(1080, 2400, 1600, 900), (597, 0, 405, 900));
        // Same aspect: fills exactly.
        assert_eq!(letterbox(640, 480, 1280, 960), (0, 0, 1280, 960));
        assert_eq!(letterbox(0, 480, 100, 100), (0, 0, 0, 0));
        assert_eq!(letterbox(640, 480, 0, 100), (0, 0, 0, 0));
    }

    #[test]
    fn initial_size_keeps_aspect() {
        let (w, h) = initial_client(1080, 2400, 1920, 1040);
        assert_eq!(h, 624);
        assert!((w as f64 / h as f64 - 1080.0 / 2400.0).abs() < 0.01);
        let (w, h) = initial_client(1920, 1080, 1920, 1040);
        assert_eq!((w, h), (1109, 624));
        assert_eq!(initial_client(10, 10, 100, 100), (160, 120));
    }

    #[test]
    fn mirror_flips_rows() {
        let mut f = Frame { w: 3, h: 1, px: vec![1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3], mirrored: false };
        f.flip();
        assert_eq!(f.px, vec![3, 3, 3, 3, 2, 2, 2, 2, 1, 1, 1, 1]);
        assert!(f.mirrored);
    }

    #[test]
    fn titles() {
        assert_eq!(clean_title(b"Pixel 8 screen", 1), "Pixel 8 screen");
        assert_eq!(clean_title(b"  \n", 2), "Phone camera");
        assert_eq!(clean_title(b"", 3), "Photo");
    }

    #[test]
    fn decodes_jpeg_with_wic() {
        // Smallest valid baseline JPEG we can build: encode via WIC itself is overkill, so use a
        // known 1x1 grey JPEG.
        const JPEG: &[u8] = &[
            0xFF, 0xD8, 0xFF, 0xDB, 0x00, 0x43, 0x00, 0x08, 0x06, 0x06, 0x07, 0x06, 0x05, 0x08, 0x07, 0x07, 0x07, 0x09, 0x09,
            0x08, 0x0A, 0x0C, 0x14, 0x0D, 0x0C, 0x0B, 0x0B, 0x0C, 0x19, 0x12, 0x13, 0x0F, 0x14, 0x1D, 0x1A, 0x1F, 0x1E, 0x1D,
            0x1A, 0x1C, 0x1C, 0x20, 0x24, 0x2E, 0x27, 0x20, 0x22, 0x2C, 0x23, 0x1C, 0x1C, 0x28, 0x37, 0x29, 0x2C, 0x30, 0x31,
            0x34, 0x34, 0x34, 0x1F, 0x27, 0x39, 0x3D, 0x38, 0x32, 0x3C, 0x2E, 0x33, 0x34, 0x32, 0xFF, 0xC0, 0x00, 0x0B, 0x08,
            0x00, 0x01, 0x00, 0x01, 0x01, 0x01, 0x11, 0x00, 0xFF, 0xC4, 0x00, 0x1F, 0x00, 0x00, 0x01, 0x05, 0x01, 0x01, 0x01,
            0x01, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
            0x09, 0x0A, 0x0B, 0xFF, 0xC4, 0x00, 0xB5, 0x10, 0x00, 0x02, 0x01, 0x03, 0x03, 0x02, 0x04, 0x03, 0x05, 0x05, 0x04,
            0x04, 0x00, 0x00, 0x01, 0x7D, 0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51,
            0x61, 0x07, 0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xA1, 0x08, 0x23, 0x42, 0xB1, 0xC1, 0x15, 0x52, 0xD1, 0xF0, 0x24,
            0x33, 0x62, 0x72, 0x82, 0x09, 0x0A, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x25, 0x26, 0x27, 0x28, 0x29, 0x2A, 0x34, 0x35,
            0x36, 0x37, 0x38, 0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58,
            0x59, 0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7A, 0x83,
            0x84, 0x85, 0x86, 0x87, 0x88, 0x89, 0x8A, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3, 0xA4,
            0xA5, 0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3, 0xC4, 0xC5,
            0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA, 0xE1, 0xE2, 0xE3, 0xE4, 0xE5,
            0xE6, 0xE7, 0xE8, 0xE9, 0xEA, 0xF1, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8, 0xF9, 0xFA, 0xFF, 0xDA, 0x00, 0x08,
            0x01, 0x01, 0x00, 0x00, 0x3F, 0x00, 0xFB, 0xD3, 0x28, 0xA2, 0x80, 0x3F, 0xFF, 0xD9,
        ];
        unsafe {
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        }
        let factory: IWICImagingFactory = unsafe { CoCreateInstance(&CLSID_WICImagingFactory, None, CLSCTX_INPROC_SERVER) }.unwrap();
        let f = decode(&factory, JPEG).expect("decode");
        assert_eq!((f.w, f.h), (1, 1));
        assert_eq!(f.px.len(), 4);
        assert_eq!(f.px[3], 255); // opaque
        assert!(decode(&factory, b"not a jpeg").is_none());
    }
}

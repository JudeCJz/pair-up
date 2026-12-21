//! DRAW stream (kind 13, v1.4.2): strokes drawn on the phone, shown over the PC's viewed (else primary)
//! monitor in a transparent, click-through, always-on-top layer. Because it is a real window,
//! the drawings also show up in the screen view video. Closing the stream removes them.
//!
//! PC -> phone: first frame `[1]` ready, `[0]` can't draw.
//! phone -> PC (little-endian; x, y are 0..65535 over the primary monitor):
//!   `[1, color u32 ARGB, width u16, x u16, y u16]` start a stroke (width in 1/1000 of the
//!   screen height), `[2, n u8, n × (x u16, y u16)]` more points, `[3]` end the stroke,
//!   `[4]` undo, `[5]` clear, `[6]` keepalive. No frame for 45 s = the phone is gone: close.
//!
//! Threads: the stream thread parses frames and paints into a CPU buffer; one window thread
//! owns the layered window and copies the changed area to it (coalesced, so a fast stroke
//! never queues up redraws).

use crate::stream::Secure;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc::channel;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

const WM_APP_PAINT: u32 = WM_APP + 1;
const WM_APP_END: u32 = WM_APP + 2;
/// Two phones drawing at once is plenty; more is a mistake (or abuse).
const MAX_OVERLAYS: usize = 2;
static OPEN: AtomicUsize = AtomicUsize::new(0);

const MAX_STROKES: usize = 1000;
const MAX_POINTS: usize = 20_000;
const IDLE_TIMEOUT: Duration = Duration::from_secs(45);

struct Stroke {
    /// Premultiplied BGRA (as a little-endian u32).
    color: [f32; 4],
    radius: f32,
    pts: Vec<(f32, f32)>,
}

/// The drawing: strokes plus the pixels they make (premultiplied BGRA, top-down).
pub struct Canvas {
    w: i32,
    h: i32,
    px: Vec<u32>,
    strokes: Vec<Stroke>,
    /// The last stroke is still being drawn.
    open: bool,
    /// Changed area not yet copied to the window: (x0, y0, x1, y1), exclusive end.
    dirty: Option<(i32, i32, i32, i32)>,
    /// A repaint message is already on its way to the window thread.
    pending: bool,
}

fn rd16(b: &[u8], i: usize) -> Option<u16> {
    Some(u16::from_le_bytes(b.get(i..i + 2)?.try_into().ok()?))
}

impl Canvas {
    pub fn new(w: i32, h: i32) -> Canvas {
        Canvas { w, h, px: vec![0; (w.max(0) * h.max(0)) as usize], strokes: Vec::new(), open: false, dirty: None, pending: false }
    }

    fn to_px(&self, x: u16, y: u16) -> (f32, f32) {
        (x as f32 * (self.w - 1).max(0) as f32 / 65535.0, y as f32 * (self.h - 1).max(0) as f32 / 65535.0)
    }

    fn mark(&mut self, x0: i32, y0: i32, x1: i32, y1: i32) {
        let r = match self.dirty {
            Some((a, b, c, d)) => (a.min(x0), b.min(y0), c.max(x1), d.max(y1)),
            None => (x0, y0, x1, y1),
        };
        self.dirty = Some((r.0.max(0), r.1.max(0), r.2.min(self.w), r.3.min(self.h)));
    }

    /// Paints one round-capped segment, anti-aliased, "over" what is there.
    fn segment(&mut self, a: (f32, f32), b: (f32, f32), radius: f32, color: [f32; 4]) {
        let pad = radius + 1.5;
        let x0 = ((a.0.min(b.0) - pad).floor() as i32).max(0);
        let y0 = ((a.1.min(b.1) - pad).floor() as i32).max(0);
        let x1 = ((a.0.max(b.0) + pad).ceil() as i32).min(self.w - 1);
        let y1 = ((a.1.max(b.1) + pad).ceil() as i32).min(self.h - 1);
        if x0 > x1 || y0 > y1 {
            return;
        }
        let (dx, dy) = (b.0 - a.0, b.1 - a.1);
        let len2 = dx * dx + dy * dy;
        for y in y0..=y1 {
            let py = y as f32 + 0.5;
            let row = (y * self.w) as usize;
            for x in x0..=x1 {
                let px = x as f32 + 0.5;
                let t = if len2 > 0.0 { (((px - a.0) * dx + (py - a.1) * dy) / len2).clamp(0.0, 1.0) } else { 0.0 };
                let (qx, qy) = (a.0 + t * dx - px, a.1 + t * dy - py);
                let cov = (radius + 0.5 - (qx * qx + qy * qy).sqrt()).clamp(0.0, 1.0);
                if cov <= 0.0 {
                    continue;
                }
                let i = row + x as usize;
                let d = self.px[i];
                let inv = 1.0 - color[3] * cov;
                let ch = |k: u32, s: f32| -> u32 {
                    let dv = ((d >> k) & 0xFF) as f32;
                    ((s * cov * 255.0 + dv * inv).round().clamp(0.0, 255.0) as u32) << k
                };
                // color = [b, g, r, a], premultiplied, 0..1
                self.px[i] = ch(0, color[0]) | ch(8, color[1]) | ch(16, color[2]) | ch(24, color[3]);
            }
        }
        self.mark(x0, y0, x1 + 1, y1 + 1);
    }

    fn paint_stroke(&mut self, idx: usize) {
        let (color, radius, pts) = {
            let s = &self.strokes[idx];
            (s.color, s.radius, s.pts.clone())
        };
        if let Some(&p) = pts.first() {
            self.segment(p, p, radius, color);
        }
        for w in pts.windows(2) {
            self.segment(w[0], w[1], radius, color);
        }
    }

    fn repaint_all(&mut self) {
        self.px.iter_mut().for_each(|p| *p = 0);
        for i in 0..self.strokes.len() {
            self.paint_stroke(i);
        }
        self.mark(0, 0, self.w, self.h);
    }

    /// Applies one phone frame. Returns true when pixels changed.
    pub fn apply(&mut self, f: &[u8]) -> bool {
        match f.first() {
            Some(1) if f.len() >= 11 => {
                if self.strokes.len() >= MAX_STROKES {
                    self.open = false;
                    return false;
                }
                let argb = u32::from_le_bytes(f[1..5].try_into().unwrap());
                let a = (argb >> 24) as f32 / 255.0;
                let ch = |s: u32| ((argb >> s) & 0xFF) as f32 / 255.0 * a;
                let color = [ch(0), ch(8), ch(16), a];
                let width = rd16(f, 5).unwrap_or(8).clamp(1, 200) as f32;
                let radius = (width * self.h as f32 / 1000.0 / 2.0).max(0.75);
                let p = self.to_px(rd16(f, 7).unwrap(), rd16(f, 9).unwrap());
                self.strokes.push(Stroke { color, radius, pts: vec![p] });
                self.open = true;
                self.segment(p, p, radius, color);
                true
            }
            Some(2) if self.open && f.len() >= 2 => {
                let n = f[1] as usize;
                let mut changed = false;
                for k in 0..n {
                    let (Some(x), Some(y)) = (rd16(f, 2 + k * 4), rd16(f, 4 + k * 4)) else { break };
                    let p = self.to_px(x, y);
                    let last = self.strokes.len() - 1;
                    let s = &mut self.strokes[last];
                    if s.pts.len() >= MAX_POINTS {
                        break;
                    }
                    let prev = *s.pts.last().unwrap();
                    s.pts.push(p);
                    let (color, radius) = (s.color, s.radius);
                    self.segment(prev, p, radius, color);
                    changed = true;
                }
                changed
            }
            Some(3) => {
                self.open = false;
                false
            }
            Some(4) => {
                self.open = false;
                if self.strokes.pop().is_none() {
                    return false;
                }
                self.repaint_all();
                true
            }
            Some(5) => {
                self.open = false;
                self.strokes.clear();
                self.repaint_all();
                true
            }
            _ => false, // 6 keepalive, or unknown
        }
    }
}

struct Guard;
impl Drop for Guard {
    fn drop(&mut self) {
        OPEN.fetch_sub(1, Ordering::AcqRel);
    }
}

pub fn serve(mut s: Secure) -> std::io::Result<()> {
    if OPEN.fetch_add(1, Ordering::AcqRel) >= MAX_OVERLAYS {
        OPEN.fetch_sub(1, Ordering::AcqRel);
        return s.send(&[0]);
    }
    let _guard = Guard;
    // Over the monitor the phone is viewing (the primary when nothing is streamed).
    let (l, t, r, b) = crate::screen::view_rect();
    let (w, h) = (r - l, b - t);
    if w <= 0 || h <= 0 {
        return s.send(&[0]);
    }
    let canvas = Arc::new(Mutex::new(Canvas::new(w, h)));
    let (tx, rx) = channel::<usize>();
    let c2 = canvas.clone();
    let th = std::thread::Builder::new().name("draw-window".into()).spawn(move || window_thread(c2, l, t, w, h, tx))?;
    let hwnd = rx.recv().unwrap_or(0);
    if hwnd == 0 {
        let _ = th.join();
        return s.send(&[0]);
    }
    s.set_read_timeout(Some(IDLE_TIMEOUT));
    let res = s.send(&[1]).and_then(|_| loop {
        let f = s.recv()?;
        let mut c = canvas.lock().unwrap();
        if c.apply(&f) && !c.pending {
            c.pending = true;
            unsafe { PostMessageW(hwnd as HWND, WM_APP_PAINT, 0, 0) };
        }
    });
    unsafe { PostMessageW(hwnd as HWND, WM_APP_END, 0, 0) };
    let _ = th.join();
    match res {
        Err(e) if matches!(e.kind(), std::io::ErrorKind::UnexpectedEof | std::io::ErrorKind::TimedOut | std::io::ErrorKind::WouldBlock) => Ok(()),
        r => r,
    }
}

/// Window thread state, reached from the window procedure.
struct Painter {
    canvas: Arc<Mutex<Canvas>>,
    mem_dc: HDC,
    bits: *mut u32,
    w: i32,
    h: i32,
}

impl Painter {
    /// Copies the changed area into the window's bitmap and shows it.
    fn flush(&mut self, hwnd: HWND) {
        let dirty = {
            let mut c = self.canvas.lock().unwrap();
            c.pending = false;
            let Some((x0, y0, x1, y1)) = c.dirty.take() else { return };
            if x1 <= x0 || y1 <= y0 {
                return;
            }
            for y in y0..y1 {
                let row = (y * self.w) as usize;
                let src = &c.px[row + x0 as usize..row + x1 as usize];
                unsafe { std::ptr::copy_nonoverlapping(src.as_ptr(), self.bits.add(row + x0 as usize), src.len()) };
            }
            RECT { left: x0, top: y0, right: x1, bottom: y1 }
        };
        self.show(hwnd, Some(&dirty));
    }

    fn show(&self, hwnd: HWND, dirty: Option<&RECT>) {
        let size = SIZE { cx: self.w, cy: self.h };
        let origin = POINT { x: 0, y: 0 };
        // pptDst null: keep the window where it was created (over the viewed monitor).
        let blend = BLENDFUNCTION { BlendOp: AC_SRC_OVER as u8, BlendFlags: 0, SourceConstantAlpha: 255, AlphaFormat: AC_SRC_ALPHA as u8 };
        let info = UPDATELAYEREDWINDOWINFO {
            cbSize: std::mem::size_of::<UPDATELAYEREDWINDOWINFO>() as u32,
            hdcDst: std::ptr::null_mut(),
            pptDst: std::ptr::null(),
            psize: &size,
            hdcSrc: self.mem_dc,
            pptSrc: &origin,
            crKey: 0,
            pblend: &blend,
            dwFlags: ULW_ALPHA,
            prcDirty: dirty.map_or(std::ptr::null(), |r| r as *const RECT),
        };
        unsafe { UpdateLayeredWindowIndirect(hwnd, &info) };
    }
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    unsafe {
        let p = GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *mut Painter;
        match msg {
            WM_APP_PAINT if !p.is_null() => {
                (*p).flush(hwnd);
                0
            }
            WM_APP_END => {
                DestroyWindow(hwnd);
                0
            }
            // Never takes the mouse, even where something is drawn.
            WM_NCHITTEST => HTTRANSPARENT as LRESULT,
            WM_MOUSEACTIVATE => MA_NOACTIVATE as LRESULT,
            WM_DESTROY => {
                PostQuitMessage(0);
                0
            }
            _ => DefWindowProcW(hwnd, msg, wp, lp),
        }
    }
}

fn w_str(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(Some(0)).collect()
}

fn window_thread(canvas: Arc<Mutex<Canvas>>, x: i32, y: i32, w: i32, h: i32, ready: std::sync::mpsc::Sender<usize>) {
    unsafe {
        let inst = GetModuleHandleW(std::ptr::null());
        let class = w_str("PCRemoteDraw");
        let wc = WNDCLASSW {
            style: 0,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: inst,
            hIcon: std::ptr::null_mut(),
            hCursor: std::ptr::null_mut(),
            hbrBackground: std::ptr::null_mut(),
            lpszMenuName: std::ptr::null(),
            lpszClassName: class.as_ptr(),
        };
        RegisterClassW(&wc); // fails harmlessly when already registered
        let hwnd = CreateWindowExW(
            WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
            class.as_ptr(),
            w_str("PC Remote drawing").as_ptr(),
            WS_POPUP,
            x,
            y,
            w,
            h,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            inst,
            std::ptr::null(),
        );
        if hwnd.is_null() {
            let _ = ready.send(0);
            return;
        }
        let screen = GetDC(std::ptr::null_mut());
        let mem_dc = CreateCompatibleDC(screen);
        ReleaseDC(std::ptr::null_mut(), screen);
        let mut bi: BITMAPINFO = std::mem::zeroed();
        bi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
        bi.bmiHeader.biWidth = w;
        bi.bmiHeader.biHeight = -h; // top-down, like the canvas
        bi.bmiHeader.biPlanes = 1;
        bi.bmiHeader.biBitCount = 32;
        bi.bmiHeader.biCompression = BI_RGB;
        let mut bits: *mut core::ffi::c_void = std::ptr::null_mut();
        let dib = CreateDIBSection(mem_dc, &bi, DIB_RGB_COLORS, &mut bits, std::ptr::null_mut(), 0);
        if dib.is_null() || bits.is_null() {
            DeleteDC(mem_dc);
            DestroyWindow(hwnd);
            let _ = ready.send(0);
            return;
        }
        let old = SelectObject(mem_dc, dib as HGDIOBJ);
        let painter = Box::into_raw(Box::new(Painter { canvas, mem_dc, bits: bits as *mut u32, w, h }));
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, painter as isize);
        (*painter).show(hwnd, None); // fully transparent to start
        ShowWindow(hwnd, SW_SHOWNOACTIVATE);
        SetWindowPos(hwnd, HWND_TOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE);
        let _ = ready.send(hwnd as usize);

        let mut msg: MSG = std::mem::zeroed();
        while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
        drop(Box::from_raw(painter));
        SelectObject(mem_dc, old);
        DeleteObject(dib as HGDIOBJ);
        DeleteDC(mem_dc);
    }
}

#[cfg(test)]
mod tests {
    use super::Canvas;

    fn start(color: u32, width: u16, x: u16, y: u16) -> Vec<u8> {
        let mut f = vec![1];
        f.extend_from_slice(&color.to_le_bytes());
        f.extend_from_slice(&width.to_le_bytes());
        f.extend_from_slice(&x.to_le_bytes());
        f.extend_from_slice(&y.to_le_bytes());
        f
    }

    fn points(p: &[(u16, u16)]) -> Vec<u8> {
        let mut f = vec![2, p.len() as u8];
        for (x, y) in p {
            f.extend_from_slice(&x.to_le_bytes());
            f.extend_from_slice(&y.to_le_bytes());
        }
        f
    }

    #[test]
    fn draws_undoes_and_clears() {
        let mut c = Canvas::new(200, 100);
        assert!(c.apply(&start(0xFFFF2E2E, 50, 0, 32767)));
        assert!(c.apply(&points(&[(65535, 32767)])));
        c.apply(&[3]);
        // A full-width red line through the middle: opaque red in the middle row.
        let mid = c.px[(50 * 200 + 100) as usize];
        assert_eq!(mid >> 24, 255, "alpha");
        assert_eq!((mid >> 16) & 0xFF, 0xFF, "red");
        assert_eq!(c.px[(2 * 200 + 100) as usize], 0, "top row untouched");
        assert!(c.dirty.is_some());
        // Points after the stroke ended are ignored.
        assert!(!c.apply(&points(&[(0, 0)])));
        assert!(c.apply(&[4]));
        assert!(c.px.iter().all(|&p| p == 0), "undo removed it");
        c.apply(&start(0xFFFFFFFF, 10, 100, 100));
        assert!(c.apply(&[5]));
        assert!(c.px.iter().all(|&p| p == 0) && c.strokes.is_empty());
    }

    #[test]
    fn ignores_garbage() {
        let mut c = Canvas::new(10, 10);
        for f in [&[][..], &[1, 2, 3][..], &[2, 9, 1][..], &[9][..], &[6][..]] {
            assert!(!c.apply(f));
        }
        assert!(c.strokes.is_empty());
    }
}

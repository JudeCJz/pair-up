//! Screen view: captures the primary monitor (DXGI Desktop Duplication), converts it to NV12
//! and encodes H.264 with Media Foundation (hardware encoder first, software fallback).
//! Only changed frames are encoded, so a still desktop costs almost nothing.
//!
//! Stream (PC → phone), one sealed frame per message: [type u8][payload]
//!   1 CONFIG  w u16, h u16           (encoded size)
//!   2 FRAME   flags u8 (1 = keyframe), cursor x u16, cursor y u16 (0..65535, 0xFFFF = hidden), H.264 Annex-B
//!   3 CURSOR  x u16, y u16           (pointer moved, screen unchanged)
//! Phone → PC frames: [1] = send a keyframe, [2] = one FRAME arrived.
//! First phone frame: quality u8 (0 = full resolution, 1 = half), fps u8, monitor u8, acks u8.
//!
//! Flow control (acks = 1): a slow link would queue seconds of video in socket buffers. The PC
//! compares how long answers take with the best this link has done; when they fall behind it
//! skips frames (the capture slot keeps only the newest) and lowers the bitrate until it recovers.
//!
//! Quality switch (Sharp / Smooth): the phone closes this stream and opens a new one. Windows
//! allows only ONE desktop duplication per monitor per process, so the old session must let go
//! of it at once: the reader thread flags the closed socket and the loop ends within one frame
//! (before 1.4.3 a still desktop sent nothing, so the old session never noticed and the new one
//! failed with E_INVALIDARG until the screen changed: the phone sat on "Connecting"). A new
//! session also waits up to 2 s for the previous one to release the duplication.

use crate::stream::Secure;
#[cfg(test)]
use std::io::Write;
use std::collections::VecDeque;
use std::mem::ManuallyDrop;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};
use windows::core::{Interface, Result as WinResult};
use windows::Win32::Foundation::{HMODULE, RECT};
use windows::Win32::Graphics::Direct3D::*;
use windows::Win32::Graphics::Direct3D11::*;
use windows::Win32::Graphics::Dxgi::Common::*;
use windows::Win32::Graphics::Dxgi::*;
use windows::Win32::Media::MediaFoundation::*;
use windows::Win32::System::Com::{CoInitializeEx, CoTaskMemFree, COINIT_MULTITHREADED};
use windows::Win32::System::Variant::VARIANT;

/// Desktop rectangle (left, top, right, bottom) of the monitor the newest screen-view stream shows.
/// ABS_MOVE, TOUCH and DRAW coordinates (0..65535) are over this monitor; None = the primary.
static VIEW_RECT: Mutex<Option<(i32, i32, i32, i32)>> = Mutex::new(None);

/// The monitor phone coordinates refer to: the one being streamed, else the primary.
pub fn view_rect() -> (i32, i32, i32, i32) {
    if let Some(r) = VIEW_RECT.lock().ok().and_then(|g| *g) {
        return r;
    }
    use windows_sys::Win32::UI::WindowsAndMessaging::{GetSystemMetrics, SM_CXSCREEN, SM_CYSCREEN};
    let (w, h) = unsafe { (GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN)) };
    (0, 0, w, h)
}

/// Clears [VIEW_RECT] when the stream that set it ends (a newer stream may have replaced it).
struct ViewRectGuard((i32, i32, i32, i32));
impl Drop for ViewRectGuard {
    fn drop(&mut self) {
        if let Ok(mut g) = VIEW_RECT.lock() {
            if *g == Some(self.0) {
                *g = None;
            }
        }
    }
}

const MSG_CONFIG: u8 = 1;
const MSG_FRAME: u8 = 2;
const MSG_CURSOR: u8 = 3;

pub fn serve(mut s: Secure) -> std::io::Result<()> {
    let req = s.recv()?;
    let half = req.first() == Some(&1);
    let fps = req.get(1).copied().unwrap_or(30).clamp(10, 60) as u32;
    let display_idx = req.get(2).copied().unwrap_or(0);
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let _ = MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);
    }
    let result = run(&mut s, half, fps, display_idx, req.get(3) == Some(&1));
    unsafe {
        let _ = MFShutdown();
    }
    crate::trim_memory_soon();
    result
}

fn send_msg(s: &mut Secure, ty: u8, payload: &[&[u8]]) -> std::io::Result<()> {
    let len: usize = payload.iter().map(|p| p.len()).sum();
    let mut buf = Vec::with_capacity(1 + len);
    buf.push(ty);
    for p in payload {
        buf.extend_from_slice(p);
    }
    s.send(&buf)
}

/// What is on its way to the phone, measured from its [2] answers.
struct Flow {
    on: bool,
    sent: VecDeque<Instant>,
    /// Best answer time of this link; creeps up slowly so a changed route is noticed.
    best: Option<Duration>,
}

impl Flow {
    /// Extra delay we accept before holding frames back.
    const SLACK: Duration = Duration::from_millis(35);
    const MAX_IN_FLIGHT: usize = 30;

    fn new(on: bool) -> Flow {
        Flow { on, sent: VecDeque::new(), best: None }
    }

    fn sent(&mut self, now: Instant) {
        if self.on {
            self.sent.push_back(now);
        }
    }

    fn answered(&mut self, now: Instant) {
        if let Some(t) = self.sent.pop_front() {
            let took = now.saturating_duration_since(t);
            self.best = Some(match self.best {
                Some(b) if took > b => b + (took - b) / 400,
                _ => took,
            });
        }
    }

    fn may_send(&mut self, now: Instant) -> bool {
        if !self.on || self.sent.len() < 2 {
            return true;
        }
        let oldest = now.saturating_duration_since(self.sent[0]);
        if oldest > Duration::from_secs(4) {
            self.sent.clear(); // answers got lost: never freeze the picture for good
            return true;
        }
        let limit = self.best.unwrap_or(Duration::from_millis(150)) + Self::SLACK;
        self.sent.len() < Self::MAX_IN_FLIGHT && oldest <= limit
    }
}

/// Bitrate that follows the link: down fast when frames had to wait, back up slowly.
struct Rate {
    cur: u32,
    max: u32,
    since: Instant,
    held: u32,
    calm: u32,
}

impl Rate {
    const MIN: u32 = 700_000;

    fn new(max: u32) -> Rate {
        Rate { cur: max, max, since: Instant::now(), held: 0, calm: 0 }
    }

    /// Call once per frame sent; Some(new bitrate) when it should change.
    fn frame(&mut self, was_held: bool, now: Instant) -> Option<u32> {
        self.held += was_held as u32;
        if now.saturating_duration_since(self.since) < Duration::from_secs(1) {
            return None;
        }
        self.since = now;
        let held = std::mem::take(&mut self.held);
        let next = if held >= 4 {
            self.calm = 0;
            (self.cur / 4 * 3).max(Self::MIN)
        } else if held == 0 {
            self.calm += 1;
            if self.calm < 4 {
                return None;
            }
            self.calm = 2;
            (self.cur / 8 * 9).min(self.max)
        } else {
            self.calm = 0;
            return None;
        };
        (next != self.cur).then(|| {
            self.cur = next;
            next
        })
    }
}

struct SlotState {
    flow: Flow,
    frame: Option<Vec<u8>>,
    recycle: Option<Vec<u8>>,
    cursor: (u16, u16),
    cursor_dirty: bool,
    done: bool,
}

struct SharedSlot {
    state: Mutex<SlotState>,
    cv: Condvar,
}

fn run(s: &mut Secure, half: bool, fps: u32, display_idx: u8, acks: bool) -> std::io::Result<()> {
    let err = |e: windows::core::Error| std::io::Error::other(e.message());
    let want_key = Arc::new(AtomicBool::new(true));
    let closed = Arc::new(AtomicBool::new(false));
    let shared = Arc::new(SharedSlot {
        state: Mutex::new(SlotState {
            flow: Flow::new(acks),
            frame: None,
            recycle: None,
            cursor: (u16::MAX, u16::MAX),
            cursor_dirty: false,
            done: false,
        }),
        cv: Condvar::new(),
    });
    // Wakes the reader (blocked in recv on its clone) however this function ends.
    let _wake = Shutdown(s.try_clone()?);
    {
        // Reader thread: keyframe requests from the phone. When the phone closes the stream
        // (quality switch, leaving the screen view) it raises `closed`, so the loop below lets go
        // of the duplication and the encoder right away, even if the desktop is still.
        let mut r = s.try_clone()?;
        let flag = want_key.clone();
        let gone = closed.clone();
        let shared_r = shared.clone();
        std::thread::spawn(move || {
            while let Ok(f) = r.recv() {
                if f.first() == Some(&1) {
                    flag.store(true, Ordering::Relaxed);
                    shared_r.cv.notify_one();
                } else if f.first() == Some(&2) {
                    shared_r.state.lock().unwrap().flow.answered(Instant::now());
                    shared_r.cv.notify_one();
                }
            }
            gone.store(true, Ordering::Relaxed);
            shared_r.cv.notify_all();
        });
    }

    let mut cap = Capture::new_waiting(half, display_idx, Duration::from_secs(2), &closed).map_err(err)?;
    if closed.load(Ordering::Relaxed) {
        return Ok(());
    }
    // Phone taps, touches and drawings now land on this monitor.
    let r = (cap.rect.left, cap.rect.top, cap.rect.right, cap.rect.bottom);
    if let Ok(mut g) = VIEW_RECT.lock() {
        *g = Some(r);
    }
    let _view = ViewRectGuard(r);
    let (w, h) = (cap.out_w, cap.out_h);
    // ~0.12 bits per pixel per frame: crisp text without flooding the Wi-Fi.
    let bitrate = ((w * h * fps) as f64 * 0.12).clamp(1.5e6, 12e6) as u32;
    let mut enc = Encoder::new(w, h, fps, bitrate).map_err(err)?;
    let mut rate = Rate::new(bitrate);
    send_msg(s, MSG_CONFIG, &[&(w as u16).to_le_bytes(), &(h as u16).to_le_bytes()])?;

    let frame_time = Duration::from_nanos(1_000_000_000 / fps as u64);
    let nv12_len = (w * h * 3 / 2) as usize;
    {
        let mut st = shared.state.lock().unwrap();
        st.recycle = Some(vec![0u8; nv12_len]);
    }

    // Decouple DXGI capture + BGRA->NV12 from MFT encoding + network send via a 1-slot
    // latest-frame-wins channel so encoder/network backpressure never stalls capture or cursor.
    let cap_closed = closed.clone();
    let cap_shared = shared.clone();
    let cap_handle = std::thread::spawn(move || -> std::io::Result<()> {
        let mut next_deadline = Instant::now();
        let mut prod_buf = vec![0u8; nv12_len];
        let mut last_cursor = (u16::MAX, u16::MAX);
        let res: std::io::Result<()> = (|| {
            loop {
                if cap_closed.load(Ordering::Relaxed) {
                    return Ok(());
                }
                let now = Instant::now();
                if let Some(rest) = next_deadline.checked_duration_since(now) {
                    std::thread::sleep(rest);
                }
                let after_sleep = Instant::now();
                if after_sleep > next_deadline + frame_time * 2 {
                    next_deadline = after_sleep + frame_time;
                } else {
                    next_deadline += frame_time;
                }
                if cap_closed.load(Ordering::Relaxed) {
                    return Ok(());
                }
                let got = cap.next(&mut prod_buf, 100).map_err(err)?;
                let cursor = cap.cursor();
                if got {
                    let mut st = cap_shared.state.lock().unwrap();
                    st.cursor = cursor;
                    st.cursor_dirty = false;
                    let prev = st.frame.replace(prod_buf);
                    prod_buf = prev
                        .or_else(|| st.recycle.take())
                        .unwrap_or_else(|| vec![0u8; nv12_len]);
                    cap_shared.cv.notify_one();
                    last_cursor = cursor;
                } else if cursor != last_cursor {
                    let mut st = cap_shared.state.lock().unwrap();
                    st.cursor = cursor;
                    st.cursor_dirty = true;
                    cap_shared.cv.notify_one();
                    last_cursor = cursor;
                }
            }
        })();
        {
            let mut st = cap_shared.state.lock().unwrap();
            st.done = true;
            cap_shared.cv.notify_all();
        }
        res
    });

    let mut have_image = false;
    let mut last_nv12: Option<Vec<u8>> = None;
    let mut ts: i64 = 0;
    let mut last_sent_cursor = (u16::MAX, u16::MAX);
    let send_res: std::io::Result<()> = (|| {
        loop {
            let mut held = false;
            let (new_frame, cursor, cursor_dirty) = {
                let mut st = shared.state.lock().unwrap();
                loop {
                    if closed.load(Ordering::Relaxed) {
                        return Ok(()); // the phone is gone: free the duplication for its next stream
                    }
                    let key_pending = want_key.load(Ordering::Relaxed) && have_image;
                    let video = st.frame.is_some() || key_pending;
                    let room = st.flow.may_send(Instant::now());
                    if (video && room) || st.cursor_dirty {
                        break;
                    }
                    if video && !st.done {
                        // The link is behind: keep only the newest picture until it catches up.
                        held = true;
                        st = shared.cv.wait_timeout(st, Duration::from_millis(50)).unwrap().0;
                        continue;
                    }
                    if st.done {
                        return Ok(());
                    }
                    st = shared.cv.wait(st).unwrap();
                }
                let f = if st.flow.may_send(Instant::now()) { st.frame.take() } else { None };
                let c = st.cursor;
                let cd = st.cursor_dirty;
                st.cursor_dirty = false;
                (f, c, cd)
            };

            // Only the pointer moved: a wanted keyframe stays wanted.
            let video = new_frame.is_some() || !cursor_dirty;
            let key = video && want_key.swap(false, Ordering::Relaxed);
            if let Some(buf) = new_frame {
                have_image = true;
                if let Some(b) = rate.frame(held, Instant::now()) {
                    enc.set_bitrate(b);
                }
                ts += 10_000_000 / fps as i64;
                for (data, is_key) in enc.encode(&buf, ts, key).map_err(err)? {
                    shared.state.lock().unwrap().flow.sent(Instant::now());
                    send_msg(s, MSG_FRAME, &[&[is_key as u8], &cursor.0.to_le_bytes(), &cursor.1.to_le_bytes(), &data])?;
                }
                last_sent_cursor = cursor;
                if let Some(old) = last_nv12.replace(buf) {
                    let mut st = shared.state.lock().unwrap();
                    if st.recycle.is_none() {
                        st.recycle = Some(old);
                    }
                }
            } else if key && have_image {
                if let Some(buf) = last_nv12.as_ref() {
                    ts += 10_000_000 / fps as i64;
                    for (data, is_key) in enc.encode(buf, ts, true).map_err(err)? {
                        shared.state.lock().unwrap().flow.sent(Instant::now());
                        send_msg(s, MSG_FRAME, &[&[is_key as u8], &cursor.0.to_le_bytes(), &cursor.1.to_le_bytes(), &data])?;
                    }
                    last_sent_cursor = cursor;
                }
            } else if cursor_dirty && cursor != last_sent_cursor {
                send_msg(s, MSG_CURSOR, &[&cursor.0.to_le_bytes(), &cursor.1.to_le_bytes()])?;
                last_sent_cursor = cursor;
            }
        }
    })();

    closed.store(true, Ordering::Relaxed);
    shared.cv.notify_all();
    let cap_res = cap_handle.join().unwrap_or(Ok(()));
    send_res.and(cap_res)
}

/// Shuts the connection down when dropped (wakes a reader thread blocked in `recv`).
struct Shutdown(Secure);

impl Drop for Shutdown {
    fn drop(&mut self) {
        self.0.shutdown();
    }
}

// ---------------- capture ----------------

struct Capture {
    device: ID3D11Device,
    ctx: ID3D11DeviceContext,
    output: IDXGIOutput1,
    dup: Option<IDXGIOutputDuplication>,
    /// Full-size GPU copy with a mip chain, used for the half-resolution mode.
    mip: Option<(ID3D11Texture2D, ID3D11ShaderResourceView)>,
    staging: ID3D11Texture2D,
    src_w: u32,
    src_h: u32,
    out_w: u32,
    out_h: u32,
    half: bool,
    cursor: (u16, u16),
    cursor_visible: bool,
    /// Desktop coordinates of the captured monitor.
    rect: RECT,
}

/// Errors DuplicateOutput gives while another duplication of the monitor is still alive (seen:
/// E_INVALIDARG in the same process) or the desktop is briefly unavailable.
fn dup_busy(e: &windows::core::Error) -> bool {
    let c = e.code();
    c == windows::Win32::Foundation::E_INVALIDARG
        || c == windows::Win32::Foundation::E_ACCESSDENIED
        || c == DXGI_ERROR_NOT_CURRENTLY_AVAILABLE
        || c == DXGI_ERROR_UNSUPPORTED
        || c == DXGI_ERROR_SESSION_DISCONNECTED
}

/// Metadata for an attached DXGI display output.
pub struct DisplayInfo {
    pub index: u8,
    pub name: String,
    pub width: i32,
    pub height: i32,
    pub left: i32,
    pub top: i32,
    pub primary: bool,
}

/// Enumerates all attached DXGI outputs, placing the primary monitor (0,0) first.
fn enumerate_attached_outputs() -> WinResult<Vec<(IDXGIAdapter1, IDXGIOutput1, DXGI_OUTPUT_DESC)>> {
    unsafe {
        let factory: IDXGIFactory1 = CreateDXGIFactory1()?;
        let mut primary = Vec::new();
        let mut others = Vec::new();
        let mut i = 0;
        while let Ok(adapter) = factory.EnumAdapters1(i) {
            let mut j = 0;
            while let Ok(out) = adapter.EnumOutputs(j) {
                let desc = out.GetDesc()?;
                if desc.AttachedToDesktop.as_bool() {
                    let o1: IDXGIOutput1 = out.cast()?;
                    let r = desc.DesktopCoordinates;
                    if r.left == 0 && r.top == 0 && primary.is_empty() {
                        primary.push((adapter.clone(), o1, desc));
                    } else {
                        others.push((adapter.clone(), o1, desc));
                    }
                }
                j += 1;
            }
            i += 1;
        }
        primary.extend(others);
        if primary.is_empty() {
            return Err(windows::core::Error::new(windows::core::HRESULT(-1), "no monitor found"));
        }
        Ok(primary)
    }
}

/// Returns all attached displays in the same index order accepted by `serve`.
pub fn list_displays() -> Vec<DisplayInfo> {
    let Ok(outputs) = enumerate_attached_outputs() else {
        return Vec::new();
    };
    outputs
        .into_iter()
        .enumerate()
        .map(|(idx, (_adapter, _out, desc))| {
            let r = desc.DesktopCoordinates;
            let len = desc.DeviceName.iter().position(|&c| c == 0).unwrap_or(desc.DeviceName.len());
            let name = String::from_utf16_lossy(&desc.DeviceName[..len]);
            DisplayInfo {
                index: idx as u8,
                name,
                width: r.right - r.left,
                height: r.bottom - r.top,
                left: r.left,
                top: r.top,
                primary: r.left == 0 && r.top == 0,
            }
        })
        .collect()
}

/// Serializes `list_displays()` as a JSON array.
pub fn list_displays_json() -> String {
    let displays = list_displays();
    let items: Vec<String> = displays
        .iter()
        .map(|d| {
            format!(
                r#"{{"index":{},"name":{},"width":{},"height":{},"left":{},"top":{},"primary":{}}}"#,
                d.index,
                crate::server::json_str(&d.name),
                d.width,
                d.height,
                d.left,
                d.top,
                d.primary,
            )
        })
        .collect();
    format!("[{}]", items.join(","))
}

/// Selects the adapter/output for `display_idx` (`0` = primary, falling back to primary if out of range).
fn select_output(display_idx: u8) -> WinResult<(IDXGIAdapter1, IDXGIOutput1, RECT)> {
    let mut outputs = enumerate_attached_outputs()?;
    let idx = if (display_idx as usize) < outputs.len() { display_idx as usize } else { 0 };
    let (adapter, o1, desc) = outputs.swap_remove(idx);
    Ok((adapter, o1, desc.DesktopCoordinates))
}

impl Capture {
    /// Like `new`, but if the duplication is still held by a session that is ending (only one per
    /// monitor per process), keeps trying for up to `wait` (or until `cancel` is raised).
    fn new_waiting(half: bool, display_idx: u8, wait: Duration, cancel: &AtomicBool) -> WinResult<Capture> {
        let start = Instant::now();
        loop {
            match Capture::new(half, display_idx) {
                Ok(c) => return Ok(c),
                Err(e) if start.elapsed() < wait && !cancel.load(Ordering::Relaxed) && dup_busy(&e) => {
                    std::thread::sleep(Duration::from_millis(40));
                }
                Err(e) => return Err(e),
            }
        }
    }

    fn new(half: bool, display_idx: u8) -> WinResult<Capture> {
        unsafe {
            let (adapter, output, rect) = select_output(display_idx)?;
            let mut device = None;
            let mut ctx = None;
            D3D11CreateDevice(
                &adapter,
                D3D_DRIVER_TYPE_UNKNOWN,
                HMODULE::default(),
                D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                None,
                D3D11_SDK_VERSION,
                Some(&mut device),
                None,
                Some(&mut ctx),
            )?;
            let device = device.unwrap();
            let ctx = ctx.unwrap();
            let dup = output.DuplicateOutput(&device)?;
            let d = dup.GetDesc();
            let (src_w, src_h) = (d.ModeDesc.Width, d.ModeDesc.Height);
            // Very large screens (4K) are always halved: the phone can't show more detail.
            let half = half || src_w > 2560;
            let (out_w, out_h) = if half { (src_w / 2 & !1, src_h / 2 & !1) } else { (src_w & !1, src_h & !1) };
            let mip = if half {
                let desc = D3D11_TEXTURE2D_DESC {
                    Width: src_w,
                    Height: src_h,
                    MipLevels: 2,
                    ArraySize: 1,
                    Format: DXGI_FORMAT_B8G8R8A8_UNORM,
                    SampleDesc: DXGI_SAMPLE_DESC { Count: 1, Quality: 0 },
                    Usage: D3D11_USAGE_DEFAULT,
                    BindFlags: (D3D11_BIND_RENDER_TARGET.0 | D3D11_BIND_SHADER_RESOURCE.0) as u32,
                    CPUAccessFlags: 0,
                    MiscFlags: D3D11_RESOURCE_MISC_GENERATE_MIPS.0 as u32,
                };
                let mut tex = None;
                device.CreateTexture2D(&desc, None, Some(&mut tex))?;
                let tex = tex.unwrap();
                let mut srv = None;
                device.CreateShaderResourceView(&tex, None, Some(&mut srv))?;
                Some((tex, srv.unwrap()))
            } else {
                None
            };
            let sdesc = D3D11_TEXTURE2D_DESC {
                Width: if half { src_w / 2 } else { src_w },
                Height: if half { src_h / 2 } else { src_h },
                MipLevels: 1,
                ArraySize: 1,
                Format: DXGI_FORMAT_B8G8R8A8_UNORM,
                SampleDesc: DXGI_SAMPLE_DESC { Count: 1, Quality: 0 },
                Usage: D3D11_USAGE_STAGING,
                BindFlags: 0,
                CPUAccessFlags: D3D11_CPU_ACCESS_READ.0 as u32,
                MiscFlags: 0,
            };
            let mut staging = None;
            device.CreateTexture2D(&sdesc, None, Some(&mut staging))?;
            Ok(Capture {
                device,
                ctx,
                output,
                dup: Some(dup),
                mip,
                staging: staging.unwrap(),
                src_w,
                src_h,
                out_w,
                out_h,
                half,
                cursor: (u16::MAX, u16::MAX),
                cursor_visible: false,
                rect,
            })
        }
    }

    fn cursor(&self) -> (u16, u16) {
        if self.cursor_visible { self.cursor } else { (u16::MAX, u16::MAX) }
    }

    /// Waits up to `timeout_ms` for a new desktop image; writes it into `nv12` and returns true.
    fn next(&mut self, nv12: &mut [u8], timeout_ms: u32) -> WinResult<bool> {
        unsafe {
            if self.dup.is_none() {
                // Lost after a desktop switch (UAC prompt, lock screen, resolution change). Retry.
                match self.output.DuplicateOutput(&self.device) {
                    Ok(d) => self.dup = Some(d),
                    Err(_) => {
                        std::thread::sleep(Duration::from_millis(200));
                        return Ok(false);
                    }
                }
            }
            let dup = self.dup.as_ref().unwrap();
            let mut info = DXGI_OUTDUPL_FRAME_INFO::default();
            let mut res = None;
            match dup.AcquireNextFrame(timeout_ms, &mut info, &mut res) {
                Ok(()) => {}
                Err(e) if e.code() == DXGI_ERROR_WAIT_TIMEOUT => return Ok(false),
                Err(e) if e.code() == DXGI_ERROR_ACCESS_LOST => {
                    self.dup = None;
                    return Ok(false);
                }
                Err(e) => return Err(e),
            }
            if info.LastMouseUpdateTime != 0 {
                self.cursor_visible = info.PointerPosition.Visible.as_bool();
                let p = info.PointerPosition.Position;
                let nx = (p.x.max(0) as u64 * 65535 / self.src_w.max(1) as u64).min(65534) as u16;
                let ny = (p.y.max(0) as u64 * 65535 / self.src_h.max(1) as u64).min(65534) as u16;
                self.cursor = (nx, ny);
            }
            let changed = info.AccumulatedFrames > 0 && res.is_some();
            if changed {
                let tex: ID3D11Texture2D = res.unwrap().cast()?;
                if let Some((mip, srv)) = &self.mip {
                    self.ctx.CopySubresourceRegion(mip, 0, 0, 0, 0, &tex, 0, None);
                    self.ctx.GenerateMips(srv);
                    self.ctx.CopySubresourceRegion(&self.staging, 0, 0, 0, 0, mip, 1, None);
                } else {
                    self.ctx.CopyResource(&self.staging, &tex);
                }
            }
            let _ = dup.ReleaseFrame();
            if !changed {
                return Ok(false);
            }
            let mut m = D3D11_MAPPED_SUBRESOURCE::default();
            self.ctx.Map(&self.staging, 0, D3D11_MAP_READ, 0, Some(&mut m))?;
            let pitch = m.RowPitch as usize;
            let src = std::slice::from_raw_parts(m.pData as *const u8, pitch * self.out_h as usize);
            bgra_to_nv12(src, pitch, self.out_w as usize, self.out_h as usize, nv12);
            self.ctx.Unmap(&self.staging, 0);
            let _ = self.half;
            Ok(true)
        }
    }
}

/// Full-resolution screenshot of the primary monitor as PNG (for "Screenshot to phone").
/// Err = why it isn't possible, in words for the user.
///
/// Two ways, because each fails where the other works: desktop duplication (also sees full-screen
/// games, but only one may run per app, so a live screen view blocks it, and it breaks for a
/// moment on display changes) and a plain GDI copy (needs nothing, any number at once).
pub fn screenshot_png() -> Result<Vec<u8>, String> {
    static ONE: Mutex<()> = Mutex::new(());
    let _one = ONE.lock().unwrap_or_else(|e| e.into_inner());
    unsafe {
        use windows_sys::Win32::System::Power::{SetThreadExecutionState, ES_DISPLAY_REQUIRED};
        SetThreadExecutionState(ES_DISPLAY_REQUIRED); // a display about to sleep stays on
    }
    let ways: [fn() -> Option<Shot>; 2] = [shot_duplication, shot_gdi];
    for round in 0..3 {
        if round > 0 {
            std::thread::sleep(Duration::from_millis(400));
        }
        // An all-black picture is suspicious (display asleep): try the other way first.
        for way in ways {
            if let Some((w, h, rgb)) = way().filter(|s| s.2.iter().any(|&b| b != 0)) {
                return encode_png(w, h, &rgb).map_err(|e| format!("Couldn't save the picture ({e})"));
            }
        }
    }
    Err(if crate::lockclient::locked() {
        "The PC is locked. Unlock it first."
    } else {
        "The PC's screen is off, or shows an admin prompt or protected content."
    }
    .into())
}

/// Width, height, tightly packed RGB.
type Shot = (u32, u32, Vec<u8>);

fn shot_duplication() -> Option<Shot> {
    let mut cap = Capture::new_waiting(false, 0, Duration::from_millis(500), &AtomicBool::new(false)).ok()?;
    // A fresh duplication hands over the current desktop with its first frame.
    (0..5).find_map(|_| cap.grab_rgb(200).ok().flatten())
}

fn shot_gdi() -> Option<Shot> {
    use windows_sys::Win32::Graphics::Gdi::*;
    use windows_sys::Win32::UI::WindowsAndMessaging::{GetSystemMetrics, SM_CXSCREEN, SM_CYSCREEN};
    unsafe {
        let (w, h) = (GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN));
        if w <= 0 || h <= 0 {
            return None;
        }
        let screen = GetDC(std::ptr::null_mut());
        if screen.is_null() {
            return None;
        }
        let mem = CreateCompatibleDC(screen);
        let mut bi: BITMAPINFO = std::mem::zeroed();
        bi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
        bi.bmiHeader.biWidth = w;
        bi.bmiHeader.biHeight = -h; // top-down
        bi.bmiHeader.biPlanes = 1;
        bi.bmiHeader.biBitCount = 32;
        bi.bmiHeader.biCompression = BI_RGB;
        let mut bits = std::ptr::null_mut();
        let dib = CreateDIBSection(mem, &bi, DIB_RGB_COLORS, &mut bits, std::ptr::null_mut(), 0);
        let mut out = None;
        if !dib.is_null() && !bits.is_null() {
            let old = SelectObject(mem, dib as _);
            if BitBlt(mem, 0, 0, w, h, screen, 0, 0, SRCCOPY | CAPTUREBLT) != 0 {
                GdiFlush();
                let px = std::slice::from_raw_parts(bits as *const u8, w as usize * h as usize * 4);
                let mut rgb = Vec::with_capacity(px.len() / 4 * 3);
                for p in px.chunks_exact(4) {
                    rgb.extend_from_slice(&[p[2], p[1], p[0]]);
                }
                out = Some((w as u32, h as u32, rgb));
            }
            SelectObject(mem, old);
            DeleteObject(dib as _);
        }
        DeleteDC(mem);
        ReleaseDC(std::ptr::null_mut(), screen);
        out
    }
}

fn encode_png(w: u32, h: u32, rgb: &[u8]) -> Result<Vec<u8>, png::EncodingError> {
    let mut out = Vec::new();
    let mut enc = png::Encoder::new(&mut out, w, h);
    enc.set_color(png::ColorType::Rgb);
    enc.set_depth(png::BitDepth::Eight);
    enc.set_compression(png::Compression::Fast);
    let mut wr = enc.write_header()?;
    wr.write_image_data(rgb)?;
    wr.finish()?;
    Ok(out)
}

impl Capture {
    /// Like `next`, but returns tightly packed RGB (for PNG) instead of NV12.
    fn grab_rgb(&mut self, timeout_ms: u32) -> WinResult<Option<Shot>> {
        unsafe {
            if self.dup.is_none() {
                self.dup = Some(self.output.DuplicateOutput(&self.device)?);
            }
            let dup = self.dup.as_ref().unwrap();
            let mut info = DXGI_OUTDUPL_FRAME_INFO::default();
            let mut res = None;
            match dup.AcquireNextFrame(timeout_ms, &mut info, &mut res) {
                Ok(()) => {}
                Err(e) if e.code() == DXGI_ERROR_WAIT_TIMEOUT => return Ok(None),
                Err(e) => return Err(e),
            }
            let mut full: Option<ID3D11Texture2D> = None;
            let ok = info.AccumulatedFrames > 0 && res.is_some();
            if ok {
                let tex: ID3D11Texture2D = res.unwrap().cast()?;
                let mut desc = D3D11_TEXTURE2D_DESC::default();
                self.staging.GetDesc(&mut desc);
                // The screen view's buffer is half size on very large screens; this one never is.
                (desc.Width, desc.Height) = (self.src_w, self.src_h);
                self.device.CreateTexture2D(&desc, None, Some(&mut full))?;
                self.ctx.CopyResource(full.as_ref().unwrap(), &tex);
            }
            let _ = dup.ReleaseFrame();
            let Some(full) = full else { return Ok(None) };
            let mut m = D3D11_MAPPED_SUBRESOURCE::default();
            self.ctx.Map(&full, 0, D3D11_MAP_READ, 0, Some(&mut m))?;
            let (w, h, pitch) = (self.src_w as usize, self.src_h as usize, m.RowPitch as usize);
            let src = std::slice::from_raw_parts(m.pData as *const u8, pitch * h);
            let mut rgb = Vec::with_capacity(w * h * 3);
            for y in 0..h {
                for px in src[y * pitch..y * pitch + w * 4].chunks_exact(4) {
                    rgb.extend_from_slice(&[px[2], px[1], px[0]]);
                }
            }
            self.ctx.Unmap(&full, 0);
            Ok(Some((w as u32, h as u32, rgb)))
        }
    }
}

/// BT.601 limited-range conversion (what H.264 decoders expect by default).
pub fn bgra_to_nv12(src: &[u8], pitch: usize, w: usize, h: usize, out: &mut [u8]) {
    let (y_plane, uv_plane) = out.split_at_mut(w * h);
    let row_bytes = w * 4;
    let pairs = h / 2;
    for py in 0..pairs {
        let y0_idx = py * 2;
        let r0 = &src[y0_idx * pitch..y0_idx * pitch + row_bytes];
        let r1 = &src[(y0_idx + 1) * pitch..(y0_idx + 1) * pitch + row_bytes];
        let (y_top_rem, y_bot_rem) = y_plane.split_at_mut((y0_idx + 1) * w);
        let y0_dst = &mut y_top_rem[y0_idx * w..y0_idx * w + w];
        let y1_dst = &mut y_bot_rem[..w];
        let uv_dst = &mut uv_plane[py * w..py * w + w];

        for ((((p0, p1), yd0), yd1), uvd) in r0
            .chunks_exact(8)
            .zip(r1.chunks_exact(8))
            .zip(y0_dst.chunks_exact_mut(2))
            .zip(y1_dst.chunks_exact_mut(2))
            .zip(uv_dst.chunks_exact_mut(2))
        {
            let (b00, g00, r00) = (p0[0] as i32, p0[1] as i32, p0[2] as i32);
            let (b01, g01, r01) = (p0[4] as i32, p0[5] as i32, p0[6] as i32);
            let (b10, g10, r10) = (p1[0] as i32, p1[1] as i32, p1[2] as i32);
            let (b11, g11, r11) = (p1[4] as i32, p1[5] as i32, p1[6] as i32);

            yd0[0] = (((66 * r00 + 129 * g00 + 25 * b00 + 128) >> 8) + 16) as u8;
            yd0[1] = (((66 * r01 + 129 * g01 + 25 * b01 + 128) >> 8) + 16) as u8;
            yd1[0] = (((66 * r10 + 129 * g10 + 25 * b10 + 128) >> 8) + 16) as u8;
            yd1[1] = (((66 * r11 + 129 * g11 + 25 * b11 + 128) >> 8) + 16) as u8;

            let b = (b00 + b01 + b10 + b11) >> 2;
            let g = (g00 + g01 + g10 + g11) >> 2;
            let r = (r00 + r01 + r10 + r11) >> 2;
            uvd[0] = (((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128) as u8;
            uvd[1] = (((112 * r - 94 * g - 18 * b + 128) >> 8) + 128) as u8;
        }
    }
}

// ---------------- encoder ----------------

struct Encoder {
    mft: IMFTransform,
    events: Option<IMFMediaEventGenerator>,
    codec: Option<ICodecAPI>,
    provides_samples: bool,
    out_size: u32,
    duration: i64,
    /// Async (hardware) encoders tell us when they want input.
    need_input: u32,
    /// Frames in a row that did not come back before the wait ended.
    late: u32,
}

fn mt_video(subtype: &windows::core::GUID, w: u32, h: u32, fps: u32) -> WinResult<IMFMediaType> {
    unsafe {
        let t = MFCreateMediaType()?;
        t.SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video)?;
        t.SetGUID(&MF_MT_SUBTYPE, subtype)?;
        t.SetUINT64(&MF_MT_FRAME_SIZE, ((w as u64) << 32) | h as u64)?;
        t.SetUINT64(&MF_MT_FRAME_RATE, ((fps as u64) << 32) | 1)?;
        t.SetUINT64(&MF_MT_PIXEL_ASPECT_RATIO, (1u64 << 32) | 1)?;
        t.SetUINT32(&MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive.0 as u32)?;
        Ok(t)
    }
}

impl Encoder {
    fn new(w: u32, h: u32, fps: u32, bitrate: u32) -> WinResult<Encoder> {
        let mut last_err = None;
        for flags in [MFT_ENUM_FLAG_HARDWARE | MFT_ENUM_FLAG_SORTANDFILTER, MFT_ENUM_FLAG_SYNCMFT | MFT_ENUM_FLAG_SORTANDFILTER] {
            for act in enum_encoders(flags)? {
                match Self::try_one(&act, w, h, fps, bitrate) {
                    Ok(e) => return Ok(e),
                    Err(e) => last_err = Some(e),
                }
            }
        }
        Err(last_err.unwrap_or_else(|| windows::core::Error::new(windows::core::HRESULT(-1), "no H.264 encoder")))
    }

    fn try_one(act: &IMFActivate, w: u32, h: u32, fps: u32, bitrate: u32) -> WinResult<Encoder> {
        unsafe {
            let mft: IMFTransform = act.ActivateObject()?;
            let mut events = None;
            if let Ok(attrs) = mft.GetAttributes() {
                if attrs.GetUINT32(&MF_TRANSFORM_ASYNC).unwrap_or(0) == 1 {
                    attrs.SetUINT32(&MF_TRANSFORM_ASYNC_UNLOCK, 1)?;
                    events = Some(mft.cast::<IMFMediaEventGenerator>()?);
                }
            }
            let codec: Option<ICodecAPI> = mft.cast().ok();
            if let Some(c) = &codec {
                let _ = c.SetValue(&CODECAPI_AVLowLatencyMode, &VARIANT::from(true));
                let _ = c.SetValue(&CODECAPI_AVEncCommonRateControlMode, &VARIANT::from(eAVEncCommonRateControlMode_CBR.0 as u32));
                let _ = c.SetValue(&CODECAPI_AVEncMPVGOPSize, &VARIANT::from(fps * 4));
                let _ = c.SetValue(&CODECAPI_AVEncMPVDefaultBPictureCount, &VARIANT::from(0u32));
            }
            let out = mt_video(&MFVideoFormat_H264, w, h, fps)?;
            out.SetUINT32(&MF_MT_AVG_BITRATE, bitrate)?;
            out.SetUINT32(&MF_MT_MPEG2_PROFILE, eAVEncH264VProfile_Base.0 as u32)?;
            mft.SetOutputType(0, &out, 0)?;
            let inp = mt_video(&MFVideoFormat_NV12, w, h, fps)?;
            mft.SetInputType(0, &inp, 0)?;
            let info = mft.GetOutputStreamInfo(0)?;
            mft.ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0)?;
            mft.ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0)?;
            Ok(Encoder {
                mft,
                events,
                codec,
                provides_samples: info.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES.0 as u32 != 0,
                out_size: info.cbSize.max(w * h),
                duration: 10_000_000 / fps as i64,
                need_input: 0,
                late: 0,
            })
        }
    }

    /// Changes the bitrate while running (encoders that can't simply keep the old one).
    fn set_bitrate(&self, bitrate: u32) {
        if let Some(c) = &self.codec {
            unsafe {
                let _ = c.SetValue(&CODECAPI_AVEncCommonMeanBitRate, &VARIANT::from(bitrate));
            }
        }
    }

    fn encode(&mut self, nv12: &[u8], ts: i64, key: bool) -> WinResult<Vec<(Vec<u8>, bool)>> {
        unsafe {
            if key {
                if let Some(c) = &self.codec {
                    let _ = c.SetValue(&CODECAPI_AVEncVideoForceKeyFrame, &VARIANT::from(1u32));
                }
            }
            let buf = MFCreateMemoryBuffer(nv12.len() as u32)?;
            let mut p = std::ptr::null_mut();
            buf.Lock(&mut p, None, None)?;
            std::ptr::copy_nonoverlapping(nv12.as_ptr(), p, nv12.len());
            buf.Unlock()?;
            buf.SetCurrentLength(nv12.len() as u32)?;
            let sample = MFCreateSample()?;
            sample.AddBuffer(&buf)?;
            sample.SetSampleTime(ts)?;
            sample.SetSampleDuration(self.duration)?;

            let mut out = Vec::new();
            match self.events.clone() {
                None => {
                    self.mft.ProcessInput(0, &sample, 0)?;
                    while let Some(o) = self.pull()? {
                        out.push(o);
                    }
                }
                Some(ev) => {
                    // Wait until the encoder asks for input, collecting any output on the way.
                    while self.need_input == 0 {
                        self.handle_event(&ev, 0, &mut out)?;
                    }
                    self.need_input -= 1;
                    self.mft.ProcessInput(0, &sample, 0)?;
                    // Encoders may ask for the next frame before handing this one back. Leaving
                    // then would show every frame one frame late, and the last change on a still
                    // desktop not at all, so wait for it. An encoder that never delivers without
                    // more input is recognised after a few tries and not waited for again.
                    let until = Instant::now() + Duration::from_millis(30);
                    while out.is_empty() && (self.need_input == 0 || (self.late < 3 && Instant::now() < until)) {
                        if self.need_input == 0 {
                            self.handle_event(&ev, 0, &mut out)?;
                        } else if !self.handle_event(&ev, MF_EVENT_FLAG_NO_WAIT.0, &mut out)? {
                            std::thread::sleep(Duration::from_micros(500));
                        }
                    }
                    if out.is_empty() {
                        self.late = self.late.saturating_add(1);
                    } else if self.late < 3 {
                        self.late = 0;
                    }
                    while self.handle_event(&ev, MF_EVENT_FLAG_NO_WAIT.0, &mut out)? {}
                }
            }
            Ok(out)
        }
    }

    /// Returns false when no event was waiting (only with NO_WAIT).
    fn handle_event(&mut self, ev: &IMFMediaEventGenerator, flags: u32, out: &mut Vec<(Vec<u8>, bool)>) -> WinResult<bool> {
        unsafe {
            let e = match ev.GetEvent(MEDIA_EVENT_GENERATOR_GET_EVENT_FLAGS(flags)) {
                Ok(e) => e,
                Err(e) if e.code() == MF_E_NO_EVENTS_AVAILABLE => return Ok(false),
                Err(e) => return Err(e),
            };
            let ty = e.GetType()?;
            if ty == METransformNeedInput.0 as u32 {
                self.need_input += 1;
            } else if ty == METransformHaveOutput.0 as u32 {
                if let Some(o) = self.pull()? {
                    out.push(o);
                }
            }
            Ok(true)
        }
    }

    fn pull(&mut self) -> WinResult<Option<(Vec<u8>, bool)>> {
        unsafe {
            let sample = if self.provides_samples {
                None
            } else {
                let s = MFCreateSample()?;
                s.AddBuffer(&MFCreateMemoryBuffer(self.out_size)?)?;
                Some(s)
            };
            let mut db = [MFT_OUTPUT_DATA_BUFFER {
                dwStreamID: 0,
                pSample: ManuallyDrop::new(sample),
                dwStatus: 0,
                pEvents: ManuallyDrop::new(None),
            }];
            let mut status = 0u32;
            let r = self.mft.ProcessOutput(0, &mut db, &mut status);
            let sample = ManuallyDrop::into_inner(std::ptr::read(&db[0].pSample));
            drop(ManuallyDrop::into_inner(std::ptr::read(&db[0].pEvents)));
            match r {
                Ok(()) => {}
                Err(e) if e.code() == MF_E_TRANSFORM_NEED_MORE_INPUT => return Ok(None),
                Err(e) if e.code() == MF_E_TRANSFORM_STREAM_CHANGE => {
                    let t = self.mft.GetOutputAvailableType(0, 0)?;
                    self.mft.SetOutputType(0, &t, 0)?;
                    return Ok(None);
                }
                Err(e) => return Err(e),
            }
            let Some(sample) = sample else { return Ok(None) };
            let key = sample.GetUINT32(&MFSampleExtension_CleanPoint).unwrap_or(0) != 0;
            let buf = sample.ConvertToContiguousBuffer()?;
            let mut p = std::ptr::null_mut();
            let mut len = 0u32;
            buf.Lock(&mut p, None, Some(&mut len))?;
            let data = std::slice::from_raw_parts(p, len as usize).to_vec();
            buf.Unlock()?;
            Ok(Some((data, key)))
        }
    }
}

fn enum_encoders(flags: MFT_ENUM_FLAG) -> WinResult<Vec<IMFActivate>> {
    unsafe {
        let out_type = MFT_REGISTER_TYPE_INFO { guidMajorType: MFMediaType_Video, guidSubtype: MFVideoFormat_H264 };
        let mut arr: *mut Option<IMFActivate> = std::ptr::null_mut();
        let mut n = 0u32;
        MFTEnumEx(MFT_CATEGORY_VIDEO_ENCODER, flags, None, Some(&out_type), &mut arr, &mut n)?;
        let mut v = Vec::new();
        if !arr.is_null() {
            for i in 0..n as usize {
                if let Some(a) = std::ptr::read(arr.add(i)) {
                    v.push(a);
                }
            }
            CoTaskMemFree(Some(arr as _));
        }
        Ok(v)
    }
}

/// Self-test used by `cargo test`: encodes a few frames of the real screen to a file.
#[cfg(test)]
pub fn record_test(path: &str, frames: usize, half: bool) -> std::io::Result<(u32, u32, usize)> {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let _ = MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);
    }
    let err = |e: windows::core::Error| std::io::Error::other(e.message());
    let mut cap = Capture::new(half, 0).map_err(err)?;
    let (w, h) = (cap.out_w, cap.out_h);
    let mut enc = Encoder::new(w, h, 30, 6_000_000).map_err(err)?;
    let mut nv12 = vec![0u8; (w * h * 3 / 2) as usize];
    let mut file = std::fs::File::create(path)?;
    let mut keys = 0;
    let mut got_any = false;
    for i in 0..frames {
        let got = cap.next(&mut nv12, 100).map_err(err)?;
        got_any |= got;
        if !got_any {
            continue;
        }
        for (data, key) in enc.encode(&nv12, (i as i64 + 1) * 333_333, i == 0).map_err(err)? {
            keys += key as usize;
            file.write_all(&data)?;
        }
    }
    Ok((w, h, keys))
}

#[cfg(test)]
mod tests {
    #[test]
    fn slow_link_holds_frames_back() {
        use std::time::{Duration, Instant};
        let ms = Duration::from_millis;
        let t = Instant::now();
        let mut f = super::Flow::new(true);
        // A steady 64 ms link at 60 fps is never held back.
        for i in 0..100u64 {
            let now = t + ms(i * 16);
            if i >= 4 {
                f.answered(now);
            }
            assert!(f.may_send(now), "frame {i}");
            f.sent(now);
        }
        // Answers stop coming: no more than the slack is queued up.
        assert!(!f.may_send(t + ms(1690)));
        // Phones without answers (older app) are never held back.
        let mut old = super::Flow::new(false);
        for _ in 0..200 {
            old.sent(t);
        }
        assert!(old.may_send(t + ms(1000)));

        let mut r = super::Rate::new(8_000_000);
        let t = Instant::now();
        let mut last = 8_000_000;
        for s in 1..=20 {
            for k in 0..5 {
                last = r.frame(true, t + ms(s * 1100 + k)).unwrap_or(last);
            }
        }
        assert_eq!(last, super::Rate::MIN, "goes down");
        for s in 21..=200 {
            last = r.frame(false, t + ms(s * 1100)).unwrap_or(last);
        }
        assert_eq!(last, 8_000_000, "and back up");
    }

    /// The encoder hands back every frame right away (no frame waits for the next one).
    #[test]
    fn encoder_has_no_frame_delay() {
        use windows::Win32::Media::MediaFoundation::*;
        unsafe {
            let _ = super::CoInitializeEx(None, super::COINIT_MULTITHREADED);
            let _ = MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);
        }
        let (w, h) = (1280u32, 720u32);
        let mut enc = super::Encoder::new(w, h, 60, 5_000_000).unwrap();
        let mut buf = vec![128u8; (w * h * 3 / 2) as usize];
        let (mut n, mut worst) = (0, std::time::Duration::ZERO);
        for i in 0..60i64 {
            buf[(i as usize * 9970) % (w * h) as usize..][..5000].fill(i as u8 * 4);
            let t = std::time::Instant::now();
            n += enc.encode(&buf, (i + 1) * 166_666, i == 0).unwrap().len();
            if i > 5 {
                worst = worst.max(t.elapsed());
            }
        }
        println!("{n} of 60 frames back at once, async={}, worst {worst:?}", enc.events.is_some());
        enc.set_bitrate(1_000_000);
        assert!(enc.encode(&buf, 62 * 166_666, true).is_ok());
        assert!(n >= 57);
    }

    /// Screen tests share the one duplication a process may hold: run them one at a time.
    static SCREEN: std::sync::Mutex<()> = std::sync::Mutex::new(());

    #[test]
    fn encodes_screen() {
        let _one = SCREEN.lock().unwrap_or_else(|e| e.into_inner());
        let t = std::time::Instant::now();
        // Temp folder, not a hard-coded path: the test must run on any machine.
        let dir = std::env::temp_dir();
        let (w, h, keys) = super::record_test(&dir.join("pcremote_screen_full.h264").to_string_lossy(), 30, false).unwrap();
        println!("full: {w}x{h} keyframes={keys} in {:?}", t.elapsed());
        let (w, h, keys) = super::record_test(&dir.join("pcremote_screen_half.h264").to_string_lossy(), 30, true).unwrap();
        println!("half: {w}x{h} keyframes={keys}");
        assert!(keys >= 1);
    }
    /// A new screen session must get the monitor as soon as the previous one lets go of it
    /// (quality switch), instead of failing while it is still held.
    #[test]
    fn second_session_waits_for_the_first() {
        let _one = SCREEN.lock().unwrap_or_else(|e| e.into_inner());
        use std::sync::atomic::AtomicBool;
        use std::time::{Duration, Instant};
        let first = super::Capture::new(false, 0).unwrap();
        // While the first is alive a plain second duplication fails (one per monitor per process).
        assert!(super::Capture::new(true, 0).is_err());
        let holder = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(300));
            drop(first);
        });
        let t = Instant::now();
        let second = super::Capture::new_waiting(true, 0, Duration::from_secs(2), &AtomicBool::new(false));
        holder.join().unwrap();
        println!("second session after {:?}", t.elapsed());
        assert!(second.is_ok());
        assert!(t.elapsed() < Duration::from_millis(1500));
        drop(second);
        // Cancelled (phone already gone): gives up at once.
        let busy = super::Capture::new(false, 0).unwrap();
        let t = Instant::now();
        assert!(super::Capture::new_waiting(false, 0, Duration::from_secs(2), &AtomicBool::new(true)).is_err());
        assert!(t.elapsed() < Duration::from_millis(500));
        drop(busy);
    }
    /// How often each way misses, and that the two together never do.
    #[test]
    #[ignore]
    fn screenshot_never_misses() {
        let _one = SCREEN.lock().unwrap_or_else(|e| e.into_inner());
        let (mut dup, mut gdi, mut all) = (0, 0, 0);
        for _ in 0..40 {
            dup += super::shot_duplication().is_none() as u32;
            gdi += super::shot_gdi().is_none() as u32;
            all += super::screenshot_png().is_err() as u32;
        }
        println!("missed of 40: duplication {dup}, gdi {gdi}, screenshot {all}");
        assert_eq!(all, 0);
    }
    /// A screenshot works while a live screen view holds the only duplication.
    #[test]
    fn screenshot_during_screen_view() {
        let _one = SCREEN.lock().unwrap_or_else(|e| e.into_inner());
        // (Alone it may miss: a still desktop sometimes hands over no first picture.)
        let live = super::Capture::new_waiting(false, 0, std::time::Duration::from_secs(2), &std::sync::atomic::AtomicBool::new(false)).unwrap();
        assert!(super::shot_duplication().is_none(), "blocked by the live view");
        let t = std::time::Instant::now();
        let png = super::screenshot_png().unwrap();
        println!("screenshot during live view: {} KB in {:?}", png.len() / 1024, t.elapsed());
        assert_eq!(&png[1..4], b"PNG");
        drop(live);
    }
    #[test]
    fn media_info_works() {
        unsafe { let _ = windows::Win32::System::Com::CoInitializeEx(None, windows::Win32::System::Com::COINIT_MULTITHREADED); }
        let i = crate::media::info();
        println!("volume={} muted={} playing={} title={:?} artist={:?}", i.volume, i.muted, i.playing, i.title, i.artist);
    }
}

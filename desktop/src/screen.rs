//! Screen view: captures the primary monitor (DXGI Desktop Duplication), converts it to NV12
//! and encodes H.264 with Media Foundation (hardware encoder first, software fallback).
//! Only changed frames are encoded, so a still desktop costs almost nothing.
//!
//! Stream (PC → phone), one sealed frame per message: [type u8][payload]
//!   1 CONFIG  w u16, h u16           (encoded size)
//!   2 FRAME   flags u8 (1 = keyframe), cursor x u16, cursor y u16 (0..65535, 0xFFFF = hidden), H.264 Annex-B
//!   3 CURSOR  x u16, y u16           (pointer moved, screen unchanged)
//!   4 ALIVE                          (1.7: nothing new for a second; the phone reconnects without)
//! Phone → PC frames: [1] = send a keyframe, [2] = one FRAME arrived.
//! First phone frame: quality u8 (0 = up to full resolution, 1 = up to 540p), fps u8, monitor u8,
//! acks u8 (1 = the phone sends [2]). A new CONFIG can come at any time: the picture's size
//! follows the link (see pace.rs); the frame after it is a keyframe.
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
use crate::pace::Pace;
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
const MSG_ALIVE: u8 = 4;
const MSG_LOCKED: u8 = 5;

/// Picture size for a height, in the screen's shape. Never larger than the screen.
fn fit(src_w: u32, src_h: u32, height: u32) -> (u32, u32) {
    let h = height.min(src_h);
    let w = (src_w as u64 * h as u64 / src_h.max(1) as u64) as u32;
    (w.max(2) & !1, h.max(2) & !1)
}

pub fn serve(mut s: Secure) -> std::io::Result<()> {
    let req = s.recv()?;
    let half = req.first() == Some(&1);
    let fps = req.get(1).copied().unwrap_or(30).clamp(10, 60) as u32;
    let display_idx = req.get(2).copied().unwrap_or(0);
    let want_hevc = req.get(4) == Some(&1);
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let _ = MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);
    }
    let result = run(&mut s, half, fps, display_idx, req.get(3) == Some(&1), want_hevc);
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

/// One captured picture (NV12).
struct Picture {
    w: u32,
    h: u32,
    px: Vec<u8>,
}

struct SlotState {
    pace: Pace,
    frame: Option<Picture>,
    recycle: Option<Vec<u8>>,
    cursor: (u16, u16),
    cursor_dirty: bool,
    locked: bool,
    src_size: (u32, u32),
    adapter_luid: Option<u64>,
    done: bool,
}

struct SharedSlot {
    state: Mutex<SlotState>,
    cv: Condvar,
}

fn run(s: &mut Secure, half: bool, fps: u32, display_idx: u8, acks: bool, want_hevc: bool) -> std::io::Result<()> {
    let err = |e: windows::core::Error| std::io::Error::other(e.message());
    let want_key = Arc::new(AtomicBool::new(true));
    let closed = Arc::new(AtomicBool::new(false));
    let initial_locked = crate::lockclient::locked();
    let shared = Arc::new(SharedSlot {
        state: Mutex::new(SlotState {
            pace: Pace::new(acks, half, s.is_relay(), Instant::now()),
            frame: None,
            recycle: None,
            cursor: (u16::MAX, u16::MAX),
            cursor_dirty: false,
            locked: initial_locked,
            src_size: (1920, 1080),
            adapter_luid: None,
            done: false,
        }),
        cv: Condvar::new(),
    });
    // Video queued in the socket is delay nobody can take back.
    s.small_send_buffer();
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
                    shared_r.state.lock().unwrap().pace.answered(Instant::now());
                    shared_r.cv.notify_one();
                }
            }
            gone.store(true, Ordering::Relaxed);
            shared_r.cv.notify_all();
        });
    }

    let initial_cap = if initial_locked {
        None
    } else {
        match Capture::new_waiting(display_idx, Duration::from_secs(2), &closed) {
            Ok(c) => Some(c),
            Err(_) if crate::lockclient::locked() => None,
            Err(e) => return Err(err(e)),
        }
    };
    if closed.load(Ordering::Relaxed) {
        return Ok(());
    }
    let initial_size = initial_cap.as_ref().map(|c| (c.src_w, c.src_h)).unwrap_or((1920, 1080));
    if let Some(c) = initial_cap.as_ref() {
        let r = (c.rect.left, c.rect.top, c.rect.right, c.rect.bottom);
        if let Ok(mut g) = VIEW_RECT.lock() {
            *g = Some(r);
        }
    }
    let _view = ViewRectGuard(initial_cap.as_ref().map(|c| (c.rect.left, c.rect.top, c.rect.right, c.rect.bottom)).unwrap_or((0, 0, 0, 0)));
    {
        let mut st = shared.state.lock().unwrap();
        st.src_size = initial_size;
        st.adapter_luid = initial_cap.as_ref().and_then(|c| c.adapter_luid);
        st.locked = initial_cap.is_none();
    }
    // What the capture thread should deliver: size and frame rate, changed as the link changes.
    let first = shared.state.lock().unwrap().pace.level();
    let want = Arc::new(Mutex::new((fit(initial_size.0, initial_size.1, first.height), first.fps.min(fps))));

    // Decouple DXGI capture + BGRA->NV12 from MFT encoding + network send via a 1-slot
    // latest-frame-wins channel so encoder/network backpressure never stalls capture or cursor.
    let cap_closed = closed.clone();
    let cap_shared = shared.clone();
    let cap_want = want.clone();
    let cap_handle = std::thread::spawn(move || -> std::io::Result<()> {
        let mut cap = initial_cap;
        let mut next_deadline = Instant::now();
        let mut px: Vec<u8> = Vec::new();
        let mut last_cursor = (u16::MAX, u16::MAX);
        let mut last_size = (0, 0);
        let res: std::io::Result<()> = (|| {
            loop {
                if cap_closed.load(Ordering::Relaxed) {
                    return Ok(());
                }
                if crate::lockclient::locked() {
                    if cap.take().is_some() {
                        let mut st = cap_shared.state.lock().unwrap();
                        st.locked = true;
                        cap_shared.cv.notify_one();
                    }
                    std::thread::sleep(Duration::from_millis(250));
                    continue;
                }
                if cap.is_none() {
                    match Capture::new_waiting(display_idx, Duration::from_secs(2), &cap_closed) {
                        Ok(c) => {
                            let r = (c.rect.left, c.rect.top, c.rect.right, c.rect.bottom);
                            if let Ok(mut g) = VIEW_RECT.lock() {
                                *g = Some(r);
                            }
                            let mut st = cap_shared.state.lock().unwrap();
                            st.src_size = (c.src_w, c.src_h);
                            st.adapter_luid = c.adapter_luid;
                            st.locked = false;
                            cap_shared.cv.notify_one();
                            last_size = (0, 0);
                            cap = Some(c);
                        }
                        Err(_) if crate::lockclient::locked() => {
                            std::thread::sleep(Duration::from_millis(250));
                            continue;
                        }
                        Err(e) => return Err(err(e)),
                    }
                }
                let now = Instant::now();
                if let Some(rest) = next_deadline.checked_duration_since(now) {
                    std::thread::sleep(rest);
                }
                let (size, fps) = *cap_want.lock().unwrap();
                let frame_time = Duration::from_nanos(1_000_000_000 / fps as u64);
                let after_sleep = Instant::now();
                if after_sleep > next_deadline + frame_time * 2 {
                    next_deadline = after_sleep + frame_time;
                } else {
                    next_deadline += frame_time;
                }
                if cap_closed.load(Ordering::Relaxed) {
                    return Ok(());
                }
                // A new size needs a picture even when the desktop is still.
                let got = match cap.as_mut().unwrap().next(size, &mut px, if size == last_size { 100 } else { 0 }, size != last_size) {
                    Ok(g) => g,
                    Err(_) if crate::lockclient::locked() => {
                        cap = None;
                        let mut st = cap_shared.state.lock().unwrap();
                        st.locked = true;
                        cap_shared.cv.notify_one();
                        std::thread::sleep(Duration::from_millis(250));
                        continue;
                    }
                    Err(e)
                        if matches!(
                            e.code(),
                            DXGI_ERROR_ACCESS_LOST
                                | DXGI_ERROR_MODE_CHANGE_IN_PROGRESS
                                | DXGI_ERROR_NOT_CURRENTLY_AVAILABLE
                                | DXGI_ERROR_SESSION_DISCONNECTED
                        ) =>
                    {
                        // Fullscreen transitions / resolution changes: drop and re-acquire duplicator.
                        cap = None;
                        std::thread::sleep(Duration::from_millis(150));
                        continue;
                    }
                    Err(e) => return Err(err(e)),
                };
                let cursor = cap.as_ref().unwrap().cursor();
                if got {
                    last_size = size;
                    let mut st = cap_shared.state.lock().unwrap();
                    st.cursor = cursor;
                    st.cursor_dirty = false;
                    let prev = st.frame.replace(Picture { w: size.0, h: size.1, px: std::mem::take(&mut px) });
                    px = prev.map(|p| p.px).or_else(|| st.recycle.take()).unwrap_or_default();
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

    let mut enc: Option<Encoder> = None;
    let mut last: Option<Picture> = None;
    let mut last_sent_cursor = (u16::MAX, u16::MAX);
    let mut last_locked = false;
    let mut last_msg = Instant::now();
    // Seconds between pictures really sent, smoothed: the encoder shares its bitrate out over the
    // frame rate it was promised, so fewer pictures may each be bigger.
    let mut gap = 1.0 / first.fps as f32;
    let mut last_picture = Instant::now();
    let send_res: std::io::Result<()> = (|| {
        loop {
            let (new_frame, key_pending, cursor, cursor_dirty, locked, level, rate, prefer_luid) = {
                let mut st = shared.state.lock().unwrap();
                loop {
                    if closed.load(Ordering::Relaxed) {
                        return Ok(()); // the phone is gone: free the duplication for its next stream
                    }
                    let now = Instant::now();
                    if st.pace.dead(now) {
                        return Err(std::io::Error::new(std::io::ErrorKind::TimedOut, "the phone stopped answering"));
                    }
                    let key = want_key.load(Ordering::Relaxed) && last.is_some();
                    let video = st.frame.is_some() || key;
                    let room = st.pace.may_send(now);
                    if st.pace.tick(video && !room, now) {
                        let l = st.pace.level();
                        *want.lock().unwrap() = (fit(st.src_size.0, st.src_size.1, l.height), l.fps.min(fps));
                    }
                    if (video && room) || st.cursor_dirty || st.locked != last_locked {
                        break;
                    }
                    if st.done && st.frame.is_none() {
                        return Ok(());
                    }
                    if now.duration_since(last_msg) > Duration::from_secs(1) && !video {
                        break; // still desktop: say that we are here
                    }
                    let wait = if video { 10 } else { 250 };
                    st = shared.cv.wait_timeout(st, Duration::from_millis(wait)).unwrap().0;
                }
                let room = st.pace.may_send(Instant::now());
                let f = if room { st.frame.take() } else { None };
                let key = room && last.is_some() && want_key.load(Ordering::Relaxed);
                let out = (f, key, st.cursor, st.cursor_dirty, st.locked, st.pace.level(), st.pace.rate(), st.adapter_luid);
                st.cursor_dirty = false;
                out
            };
            if locked != last_locked {
                send_msg(s, MSG_LOCKED, &[&[locked as u8]])?;
                last_locked = locked;
                last_msg = Instant::now();
            }
            let fresh = new_frame.is_some();
            if let Some(f) = new_frame {
                if let Some(old) = last.replace(f) {
                    let mut st = shared.state.lock().unwrap();
                    if st.recycle.is_none() {
                        st.recycle = Some(old.px);
                    }
                }
            }
            if let Some(pic) = last.as_ref().filter(|_| fresh || key_pending) {
                let now = Instant::now();
                gap += (now.duration_since(last_picture).as_secs_f32().min(0.5) - gap) * 0.1;
                last_picture = now;
                let want_fps = level.fps.min(fps);
                let mut key = want_key.swap(false, Ordering::Relaxed);
                if enc.as_ref().is_none_or(|e| (e.w, e.h, e.fps) != (pic.w, pic.h, want_fps)) {
                    let same_size = enc.as_ref().is_some_and(|e| (e.w, e.h) == (pic.w, pic.h));
                    enc = None; // some GPUs allow only a few encoders at once
                    let new_enc = Encoder::new_with_options(pic.w, pic.h, want_fps, rate, prefer_luid, want_hevc).map_err(err)?;
                    let codec_byte = new_enc.codec_kind as u8;
                    enc = Some(new_enc);
                    key = true;
                    if !same_size {
                        if codec_byte == Codec::Hevc as u8 {
                            send_msg(s, MSG_CONFIG, &[&(pic.w as u16).to_le_bytes(), &(pic.h as u16).to_le_bytes(), &[codec_byte]])?;
                        } else {
                            send_msg(s, MSG_CONFIG, &[&(pic.w as u16).to_le_bytes(), &(pic.h as u16).to_le_bytes()])?;
                        }
                    }
                }
                let e = enc.as_mut().unwrap();
                e.set_bitrate((rate as f32 * (gap * want_fps as f32).clamp(1.0, 2.5)) as u32);
                for (data, is_key) in e.encode(&pic.px, key).map_err(err)? {
                    shared.state.lock().unwrap().pace.sent(data.len(), Instant::now());
                    send_msg(s, MSG_FRAME, &[&[is_key as u8], &cursor.0.to_le_bytes(), &cursor.1.to_le_bytes(), &data])?;
                }
                last_sent_cursor = cursor;
                last_msg = Instant::now();
            } else if cursor_dirty && cursor != last_sent_cursor {
                send_msg(s, MSG_CURSOR, &[&cursor.0.to_le_bytes(), &cursor.1.to_le_bytes()])?;
                last_sent_cursor = cursor;
                last_msg = Instant::now();
            } else if last_msg.elapsed() > Duration::from_secs(1) {
                send_msg(s, MSG_ALIVE, &[])?;
                last_msg = Instant::now();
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
    /// GPU copy of the desktop with half and quarter size versions, made only when needed.
    mips: (ID3D11Texture2D, ID3D11ShaderResourceView),
    /// The copy holds a picture.
    filled: bool,
    /// CPU-readable copies, one per mip level.
    staging: [Option<ID3D11Texture2D>; 3],
    scaled: Vec<u8>,
    src_w: u32,
    src_h: u32,
    cursor: (u16, u16),
    cursor_visible: bool,
    /// Desktop coordinates of the captured monitor.
    rect: RECT,
    /// LUID of the DXGI adapter that owns this monitor, used to prefer a matching GPU encoder.
    adapter_luid: Option<u64>,
    /// Debug builds: made-up moving pictures instead of the desktop (tests/badnet.py), so a
    /// test never has to draw on the user's screen.
    pattern: Option<u32>,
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
    fn new_waiting(display_idx: u8, wait: Duration, cancel: &AtomicBool) -> WinResult<Capture> {
        let start = Instant::now();
        loop {
            match Capture::new(display_idx) {
                Ok(c) => return Ok(c),
                Err(e) if start.elapsed() < wait && !cancel.load(Ordering::Relaxed) && dup_busy(&e) => {
                    std::thread::sleep(Duration::from_millis(40));
                }
                Err(e) => return Err(e),
            }
        }
    }

    fn new(display_idx: u8) -> WinResult<Capture> {
        unsafe {
            let (adapter, output, rect) = select_output(display_idx)?;
            let adapter_luid = adapter.GetDesc1().ok().map(|d| {
                ((d.AdapterLuid.HighPart as u32 as u64) << 32) | (d.AdapterLuid.LowPart as u64)
            });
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
            let desc = D3D11_TEXTURE2D_DESC {
                Width: src_w,
                Height: src_h,
                MipLevels: 3,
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
            let pattern = (cfg!(debug_assertions) && std::env::var_os("PAIRUP_TEST_PATTERN").is_some()).then_some(0);
            Ok(Capture {
                device,
                ctx,
                output,
                dup: Some(dup),
                mips: (tex, srv.unwrap()),
                filled: false,
                staging: [None, None, None],
                scaled: Vec::new(),
                src_w,
                src_h,
                cursor: (u16::MAX, u16::MAX),
                cursor_visible: false,
                rect,
                adapter_luid,
                pattern,
            })
        }
    }

    fn cursor(&self) -> (u16, u16) {
        if self.cursor_visible { self.cursor } else { (u16::MAX, u16::MAX) }
    }

    /// Waits up to `timeout_ms` for a new desktop image and writes it, `size` large, into `nv12`.
    /// With `again` the last image is written when there is no new one.
    fn next(&mut self, size: (u32, u32), nv12: &mut Vec<u8>, timeout_ms: u32, again: bool) -> WinResult<bool> {
        if let Some(n) = self.pattern {
            self.pattern = Some(n + 1);
            test_pattern(size, n, &mut self.scaled);
            nv12.resize((size.0 * size.1 * 3 / 2) as usize, 0);
            bgra_to_nv12(&self.scaled, size.0 as usize * 4, size.0 as usize, size.1 as usize, nv12);
            return Ok(true);
        }
        if self.fetch(timeout_ms)? || (again && self.filled) {
            self.read(size, nv12)?;
            return Ok(true);
        }
        Ok(false)
    }

    /// Copies a new desktop image to our texture. False when there was none.
    fn fetch(&mut self, timeout_ms: u32) -> WinResult<bool> {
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
                Err(e)
                    if matches!(
                        e.code(),
                        DXGI_ERROR_ACCESS_LOST
                            | DXGI_ERROR_MODE_CHANGE_IN_PROGRESS
                            | DXGI_ERROR_NOT_CURRENTLY_AVAILABLE
                    ) =>
                {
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
                let mut d = D3D11_TEXTURE2D_DESC::default();
                tex.GetDesc(&mut d);
                if (d.Width, d.Height) != (self.src_w, self.src_h) {
                    let _ = dup.ReleaseFrame();
                    // The screen's resolution changed: start over (the phone reconnects at once).
                    return Err(DXGI_ERROR_MODE_CHANGE_IN_PROGRESS.into());
                }
                self.ctx.CopySubresourceRegion(&self.mips.0, 0, 0, 0, 0, &tex, 0, None);
                self.filled = true;
            }
            let _ = dup.ReleaseFrame();
            Ok(changed)
        }
    }

    /// Our texture, `w` x `h`, as NV12: the GPU halves it, the rest is scaled here.
    fn read(&mut self, (w, h): (u32, u32), nv12: &mut Vec<u8>) -> WinResult<()> {
        let level = (0..3u32).rev().find(|m| self.src_w >> m >= w && self.src_h >> m >= h).unwrap_or(0);
        let (mw, mh) = (self.src_w >> level, self.src_h >> level);
        nv12.resize((w * h * 3 / 2) as usize, 0);
        unsafe {
            if self.staging[level as usize].is_none() {
                let desc = D3D11_TEXTURE2D_DESC {
                    Width: mw,
                    Height: mh,
                    MipLevels: 1,
                    ArraySize: 1,
                    Format: DXGI_FORMAT_B8G8R8A8_UNORM,
                    SampleDesc: DXGI_SAMPLE_DESC { Count: 1, Quality: 0 },
                    Usage: D3D11_USAGE_STAGING,
                    BindFlags: 0,
                    CPUAccessFlags: D3D11_CPU_ACCESS_READ.0 as u32,
                    MiscFlags: 0,
                };
                self.staging = [None, None, None]; // one at a time is enough
                self.device.CreateTexture2D(&desc, None, Some(&mut self.staging[level as usize]))?;
            }
            let staging = self.staging[level as usize].as_ref().unwrap();
            if level > 0 {
                self.ctx.GenerateMips(&self.mips.1);
            }
            self.ctx.CopySubresourceRegion(staging, 0, 0, 0, 0, &self.mips.0, level, None);
            let mut m = D3D11_MAPPED_SUBRESOURCE::default();
            self.ctx.Map(staging, 0, D3D11_MAP_READ, 0, Some(&mut m))?;
            let pitch = m.RowPitch as usize;
            let src = std::slice::from_raw_parts(m.pData as *const u8, pitch * mh as usize);
            if (mw & !1, mh & !1) == (w, h) {
                bgra_to_nv12(src, pitch, w as usize, h as usize, nv12);
            } else {
                scale_bgra(src, pitch, mw as usize, mh as usize, w as usize, h as usize, &mut self.scaled);
                bgra_to_nv12(&self.scaled, w as usize * 4, w as usize, h as usize, nv12);
            }
            self.ctx.Unmap(staging, 0);
        }
        Ok(())
    }
}

/// Bilinear scaling (used for factors between 1 and 2, where it stays clean).
pub fn scale_bgra(src: &[u8], pitch: usize, sw: usize, sh: usize, w: usize, h: usize, out: &mut Vec<u8>) {
    out.resize(w * h * 4, 0);
    let step = |s: usize, d: usize, i: usize| {
        let p = ((i * 2 + 1) * s * 128 / d).saturating_sub(128).min((s - 1) * 256);
        (p >> 8, (p & 255) as u32)
    };
    let cols: Vec<(usize, usize, u32)> = (0..w).map(|x| step(sw, w, x)).map(|(a, f)| (a * 4, (a + 1).min(sw - 1) * 4, f)).collect();
    for (y, row) in out.chunks_exact_mut(w * 4).enumerate() {
        let (a, fy) = step(sh, h, y);
        let r0 = &src[a * pitch..][..sw * 4];
        let r1 = &src[(a + 1).min(sh - 1) * pitch..][..sw * 4];
        for (px, &(x0, x1, fx)) in row.chunks_exact_mut(4).zip(&cols) {
            for k in 0..3 {
                let top = r0[x0 + k] as u32 * (256 - fx) + r0[x1 + k] as u32 * fx;
                let bottom = r1[x0 + k] as u32 * (256 - fx) + r1[x1 + k] as u32 * fx;
                px[k] = ((top * (256 - fy) + bottom * fy) >> 16) as u8;
            }
        }
    }
}

/// Something like a scrolling page with a moving picture on it.
fn test_pattern((w, h): (u32, u32), n: u32, out: &mut Vec<u8>) {
    out.resize((w * h * 4) as usize, 0);
    for (i, px) in out.chunks_exact_mut(4).enumerate() {
        // In 1920x1080 space, so every size shows the same thing.
        let (x, y) = (i as u32 % w * 1920 / w, i as u32 / w * 1080 / h);
        let line = y + n * 3;
        let text = x > 100 && x < 1000 && line % 24 < 12 && (x / 7 * 7919 ^ line / 24 * 104729) % 5 < 3;
        let (bx, by) = ((n * 9) % 1500, 300 + (n * 5) % 400);
        let v = if x > bx && x < bx + 400 && y > by && y < by + 300 {
            [(x - bx) as u8, (y - by) as u8, (n * 4) as u8]
        } else if text {
            [20, 20, 20]
        } else {
            [240, 240, 240]
        };
        px[..3].copy_from_slice(&v);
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
    shot_duplication_for(0)
}

fn shot_duplication_for(index: usize) -> Option<Shot> {
    let mut cap = Capture::new_waiting(index as u8, Duration::from_millis(500), &AtomicBool::new(false)).ok()?;
    // A fresh duplication hands over the current desktop with its first frame.
    (0..5).find_map(|_| cap.grab_rgb(200).ok().flatten())
}

fn shot_gdi_rect(left: i32, top: i32, w: i32, h: i32) -> Option<Shot> {
    use windows_sys::Win32::Graphics::Gdi::*;
    unsafe {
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
            if BitBlt(mem, 0, 0, w, h, screen, left, top, SRCCOPY | CAPTUREBLT) != 0 {
                // Draw the real mouse cursor onto the preview capture.
                use windows_sys::Win32::UI::WindowsAndMessaging::{
                    DrawIconEx, GetCursorInfo, GetIconInfo, CURSORINFO, CURSOR_SHOWING, DI_NORMAL, ICONINFO,
                };
                let mut ci: CURSORINFO = std::mem::zeroed();
                ci.cbSize = std::mem::size_of::<CURSORINFO>() as u32;
                if GetCursorInfo(&mut ci) != 0 && (ci.flags & CURSOR_SHOWING) != 0 && !ci.hCursor.is_null() {
                    let mut ii: ICONINFO = std::mem::zeroed();
                    let (hx, hy) = if GetIconInfo(ci.hCursor, &mut ii) != 0 {
                        if !ii.hbmMask.is_null() { DeleteObject(ii.hbmMask as _); }
                        if !ii.hbmColor.is_null() { DeleteObject(ii.hbmColor as _); }
                        (ii.xHotspot as i32, ii.yHotspot as i32)
                    } else {
                        (0, 0)
                    };
                    let cx = ci.ptScreenPos.x - left - hx;
                    let cy = ci.ptScreenPos.y - top - hy;
                    let _ = DrawIconEx(mem, cx, cy, ci.hCursor, 0, 0, 0, std::ptr::null_mut(), DI_NORMAL);
                }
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

fn shot_gdi() -> Option<Shot> {
    use windows_sys::Win32::UI::WindowsAndMessaging::{GetSystemMetrics, SM_CXSCREEN, SM_CYSCREEN};
    unsafe { shot_gdi_rect(0, 0, GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN)) }
}

/// The screen, 480 wide, as JPEG: some 25 KB instead of a megabyte (stream kind 31).
pub fn preview_jpeg() -> Option<Vec<u8>> {
    preview_jpeg_for(None)
}

/// Per-monitor preview JPEG (480 wide). Falls back to primary when `display_index` is None.
pub fn preview_jpeg_for(display_index: Option<usize>) -> Option<Vec<u8>> {
    use windows::Win32::Graphics::Imaging::*;
    use windows::Win32::System::Com::StructuredStorage::{CreateStreamOnHGlobal, GetHGlobalFromStream};
    use windows::Win32::System::Com::{CoCreateInstance, CLSCTX_INPROC_SERVER};
    let (sw, sh, rgb) = if let Some(idx) = display_index {
        let info = list_displays().into_iter().find(|d| d.index as usize == idx);
        let gdi = info.and_then(|d| shot_gdi_rect(d.left, d.top, d.width, d.height));
        gdi.filter(|s| s.2.iter().any(|&b| b != 0))
            .or_else(|| shot_duplication_for(idx))?
    } else {
        shot_gdi().filter(|s| s.2.iter().any(|&b| b != 0)).or_else(|| shot_duplication_for(0))?
    };
    let (w, h) = (480usize, (480 * sh / sw.max(1)).max(2) as usize & !1);
    // Averages whole blocks: small text stays recognisable.
    let mut px = Vec::with_capacity(w * h * 3);
    for y in 0..h {
        let (y0, y1) = (y * sh as usize / h, ((y + 1) * sh as usize / h).max(y * sh as usize / h + 1));
        for x in 0..w {
            let (x0, x1) = (x * sw as usize / w, ((x + 1) * sw as usize / w).max(x * sw as usize / w + 1));
            let (mut sum, n) = ([0u32; 3], ((y1 - y0) * (x1 - x0)) as u32);
            for r in y0..y1 {
                for p in rgb[(r * sw as usize + x0) * 3..(r * sw as usize + x1) * 3].chunks_exact(3) {
                    for k in 0..3 {
                        sum[k] += p[k] as u32;
                    }
                }
            }
            px.extend_from_slice(&[(sum[2] / n) as u8, (sum[1] / n) as u8, (sum[0] / n) as u8]);
        }
    }
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let f: IWICImagingFactory = CoCreateInstance(&CLSID_WICImagingFactory, None, CLSCTX_INPROC_SERVER).ok()?;
        let out = CreateStreamOnHGlobal(windows::Win32::Foundation::HGLOBAL::default(), true).ok()?;
        let enc = f.CreateEncoder(&GUID_ContainerFormatJpeg, std::ptr::null()).ok()?;
        enc.Initialize(&out, WICBitmapEncoderNoCache).ok()?;
        let mut frame = None;
        enc.CreateNewFrame(&mut frame, std::ptr::null_mut()).ok()?;
        let frame = frame?;
        frame.Initialize(None).ok()?;
        frame.SetSize(w as u32, h as u32).ok()?;
        let mut fmt = GUID_WICPixelFormat24bppBGR;
        frame.SetPixelFormat(&mut fmt).ok()?;
        frame.WritePixels(h as u32, w as u32 * 3, &px).ok()?;
        frame.Commit().ok()?;
        enc.Commit().ok()?;
        let mut st = windows::Win32::System::Com::STATSTG::default();
        out.Stat(&mut st, windows::Win32::System::Com::STATFLAG_NONAME).ok()?;
        let g = GetHGlobalFromStream(&out).ok()?;
        let p = windows::Win32::System::Memory::GlobalLock(g) as *const u8;
        if p.is_null() {
            return None;
        }
        let v = std::slice::from_raw_parts(p, st.cbSize as usize).to_vec();
        let _ = windows::Win32::System::Memory::GlobalUnlock(g);
        Some(v)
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
                Err(e)
                    if matches!(
                        e.code(),
                        DXGI_ERROR_ACCESS_LOST | DXGI_ERROR_MODE_CHANGE_IN_PROGRESS
                    ) =>
                {
                    self.dup = None;
                    return Ok(None);
                }
                Err(e) => return Err(e),
            }
            let mut full: Option<ID3D11Texture2D> = None;
            let ok = info.AccumulatedFrames > 0 && res.is_some();
            if ok {
                let tex: ID3D11Texture2D = res.unwrap().cast()?;
                let mut desc = D3D11_TEXTURE2D_DESC::default();
                self.mips.0.GetDesc(&mut desc);
                (desc.MipLevels, desc.Usage) = (1, D3D11_USAGE_STAGING);
                (desc.BindFlags, desc.CPUAccessFlags, desc.MiscFlags) = (0, D3D11_CPU_ACCESS_READ.0 as u32, 0);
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

/// Official Media Foundation `MFT_ENUM_ADAPTER_LUID` attribute GUID.
const MFT_ENUM_ADAPTER_LUID_GUID: windows::core::GUID =
    windows::core::GUID::from_u128(0x1d39518c_e220_4da8_a07f_ba172552d6b1);
/// HEVC video subtype (`'HEVC'` FOURCC) for hardware-only H.265 encoding.
const MF_VIDEO_FORMAT_HEVC: windows::core::GUID =
    windows::core::GUID::from_u128(0x43564548_0000_0010_8000_00aa00389b71);
const HEVC_PROFILE_MAIN: u32 = 1; // eAVEncH265VProfile_Main_420_8

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
enum Codec {
    H264 = 0,
    Hevc = 1,
}

struct Encoder {
    mft: IMFTransform,
    events: Option<IMFMediaEventGenerator>,
    codec: Option<ICodecAPI>,
    codec_kind: Codec,
    provides_samples: bool,
    out_size: u32,
    duration: i64,
    w: u32,
    h: u32,
    fps: u32,
    bitrate: u32,
    ts: i64,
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
    #[cfg(test)]
    fn new(w: u32, h: u32, fps: u32, bitrate: u32) -> WinResult<Encoder> {
        Self::new_with_options(w, h, fps, bitrate, None, false)
    }

    /// Picks a video encoder, preferring hardware encoders on `prefer_luid` (matching the DXGI
    /// capture GPU). When `want_hevc` is true, tries hardware HEVC first and falls back to H.264.
    fn new_with_options(
        w: u32,
        h: u32,
        fps: u32,
        bitrate: u32,
        prefer_luid: Option<u64>,
        want_hevc: bool,
    ) -> WinResult<Encoder> {
        let mut last_err = None;
        if want_hevc {
            let mut hw_hevc = enum_encoders_for(&MF_VIDEO_FORMAT_HEVC, MFT_ENUM_FLAG_HARDWARE | MFT_ENUM_FLAG_SORTANDFILTER)?;
            sort_by_adapter_luid(&mut hw_hevc, prefer_luid);
            for act in hw_hevc {
                match Self::try_one(&act, w, h, fps, bitrate, Codec::Hevc) {
                    Ok(e) => return Ok(e),
                    Err(e) => last_err = Some(e),
                }
            }
        }
        for flags in [MFT_ENUM_FLAG_HARDWARE | MFT_ENUM_FLAG_SORTANDFILTER, MFT_ENUM_FLAG_SYNCMFT | MFT_ENUM_FLAG_SORTANDFILTER] {
            let mut encs = enum_encoders_for(&MFVideoFormat_H264, flags)?;
            if flags.contains(MFT_ENUM_FLAG_HARDWARE) {
                sort_by_adapter_luid(&mut encs, prefer_luid);
            }
            for act in encs {
                match Self::try_one(&act, w, h, fps, bitrate, Codec::H264) {
                    Ok(e) => return Ok(e),
                    Err(e) => last_err = Some(e),
                }
            }
        }
        Err(last_err.unwrap_or_else(|| windows::core::Error::new(windows::core::HRESULT(-1), "no H.264 encoder")))
    }

    fn try_one(act: &IMFActivate, w: u32, h: u32, fps: u32, bitrate: u32, kind: Codec) -> WinResult<Encoder> {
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
                // Full pictures only when asked for: nothing is lost on the way (TCP).
                let _ = c.SetValue(&CODECAPI_AVEncMPVGOPSize, &VARIANT::from(fps * 300));
                // At most a third of a second of data in one go, so a full picture doesn't clog the link.
                let _ = c.SetValue(&CODECAPI_AVEncCommonBufferSize, &VARIANT::from(bitrate / 8 / 3));
                let _ = c.SetValue(&CODECAPI_AVEncMPVDefaultBPictureCount, &VARIANT::from(0u32));
            }
            let (subtype, profile) = match kind {
                Codec::H264 => (&MFVideoFormat_H264, eAVEncH264VProfile_Base.0 as u32),
                Codec::Hevc => (&MF_VIDEO_FORMAT_HEVC, HEVC_PROFILE_MAIN),
            };
            let out = mt_video(subtype, w, h, fps)?;
            out.SetUINT32(&MF_MT_AVG_BITRATE, bitrate)?;
            out.SetUINT32(&MF_MT_MPEG2_PROFILE, profile)?;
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
                codec_kind: kind,
                provides_samples: info.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES.0 as u32 != 0,
                out_size: info.cbSize.max(w * h),
                duration: 10_000_000 / fps as i64,
                w,
                h,
                fps,
                bitrate,
                ts: 0,
                need_input: 0,
                late: 0,
            })
        }
    }

    /// Changes the bitrate while running (encoders that can't simply keep the old one).
    fn set_bitrate(&mut self, bitrate: u32) {
        if bitrate.abs_diff(self.bitrate) < self.bitrate / 16 {
            return;
        }
        self.bitrate = bitrate;
        if let Some(c) = &self.codec {
            unsafe {
                let _ = c.SetValue(&CODECAPI_AVEncCommonMeanBitRate, &VARIANT::from(bitrate));
            }
        }
    }

    fn encode(&mut self, nv12: &[u8], key: bool) -> WinResult<Vec<(Vec<u8>, bool)>> {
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
            self.ts += self.duration;
            sample.SetSampleTime(self.ts)?;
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

fn sort_by_adapter_luid(encs: &mut [IMFActivate], prefer_luid: Option<u64>) {
    let Some(target) = prefer_luid else { return };
    encs.sort_by_key(|act| {
        let luid = unsafe { act.GetUINT64(&MFT_ENUM_ADAPTER_LUID_GUID).ok() };
        if luid == Some(target) { 0u8 } else { 1u8 }
    });
}

fn enum_encoders_for(subtype: &windows::core::GUID, flags: MFT_ENUM_FLAG) -> WinResult<Vec<IMFActivate>> {
    unsafe {
        let out_type = MFT_REGISTER_TYPE_INFO { guidMajorType: MFMediaType_Video, guidSubtype: *subtype };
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
pub fn record_test(path: &str, frames: usize, height: u32) -> std::io::Result<(u32, u32, usize)> {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let _ = MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);
    }
    let err = |e: windows::core::Error| std::io::Error::other(e.message());
    let mut cap = Capture::new_waiting(0, Duration::from_secs(2), &AtomicBool::new(false)).map_err(err)?;
    let (w, h) = fit(cap.src_w, cap.src_h, height);
    let mut enc = Encoder::new(w, h, 30, 6_000_000).map_err(err)?;
    let mut nv12 = Vec::new();
    let mut file = std::fs::File::create(path)?;
    let (mut keys, mut any) = (0, false);
    for i in 0..frames {
        any |= cap.next((w, h), &mut nv12, 100, true).map_err(err)?;
        if !any {
            continue;
        }
        for (data, key) in enc.encode(&nv12, i == 0).map_err(err)? {
            keys += key as usize;
            file.write_all(&data)?;
        }
    }
    Ok((w, h, keys))
}

#[cfg(test)]
mod tests {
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
            n += enc.encode(&buf, i == 0).unwrap().len();
            if i > 5 {
                worst = worst.max(t.elapsed());
            }
        }
        println!("{n} of 60 frames back at once, async={}, worst {worst:?}", enc.events.is_some());
        enc.set_bitrate(1_000_000);
        assert!(enc.encode(&buf, true).is_ok());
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
        for height in [1080, 720, 540, 360, 270] {
            let (w, h, keys) = super::record_test(&dir.join(format!("pairup_screen_{height}.h264")).to_string_lossy(), 12, height).unwrap();
            println!("{w}x{h} keyframes={keys} after {:?}", t.elapsed());
            assert!(keys >= 1);
        }
        let keys = 1;
        assert!(keys >= 1);
    }
    /// A new screen session must get the monitor as soon as the previous one lets go of it
    /// (quality switch), instead of failing while it is still held.
    #[test]
    fn second_session_waits_for_the_first() {
        let _one = SCREEN.lock().unwrap_or_else(|e| e.into_inner());
        use std::sync::atomic::AtomicBool;
        use std::time::{Duration, Instant};
        let first = super::Capture::new(0).unwrap();
        // While the first is alive a plain second duplication fails (one per monitor per process).
        assert!(super::Capture::new(0).is_err());
        let holder = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(300));
            drop(first);
        });
        let t = Instant::now();
        let second = super::Capture::new_waiting(0, Duration::from_secs(2), &AtomicBool::new(false));
        holder.join().unwrap();
        println!("second session after {:?}", t.elapsed());
        assert!(second.is_ok());
        assert!(t.elapsed() < Duration::from_millis(1500));
        drop(second);
        // Cancelled (phone already gone): gives up at once.
        let busy = super::Capture::new(0).unwrap();
        let t = Instant::now();
        assert!(super::Capture::new_waiting(0, Duration::from_secs(2), &AtomicBool::new(true)).is_err());
        assert!(t.elapsed() < Duration::from_millis(500));
        drop(busy);
    }
    #[test]
    fn preview_is_small() {
        let j = super::preview_jpeg().unwrap();
        println!("preview {} KB", j.len() / 1024);
        assert!(j.starts_with(&[0xFF, 0xD8]) && j.len() < 90_000);
    }

    #[test]
    fn scaling_keeps_flat_colors_and_edges() {
        let (sw, sh) = (30, 20);
        let src: Vec<u8> = (0..sw * sh).flat_map(|i| if i % sw < 15 { [10u8, 20, 30, 0] } else { [200, 210, 220, 0] }).collect();
        let mut out = Vec::new();
        super::scale_bgra(&src, sw * 4, sw, sh, 20, 14, &mut out);
        assert_eq!(out.len(), 20 * 14 * 4);
        assert_eq!(&out[..3], &[10, 20, 30]);
        assert_eq!(&out[out.len() - 4..out.len() - 1], &[200, 210, 220]);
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
        let live = super::Capture::new_waiting(0, std::time::Duration::from_secs(2), &std::sync::atomic::AtomicBool::new(false)).unwrap();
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

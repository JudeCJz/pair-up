//! Laptop camera photo: grabs one frame from the first webcam with Media Foundation, saves a
//! PNG in Pictures\PC Remote on this PC, and returns the PNG so the phone can save it too.
//!
//! The capture runs on its own short-lived thread with a deadline: a camera driver that never
//! delivers a frame must not hang the TCP stream thread forever.

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};
use windows::core::{Interface, GUID, HRESULT};
use windows::Win32::Foundation::E_ACCESSDENIED;
use windows::Win32::Media::MediaFoundation::*;
use windows::Win32::System::Com::{CoInitializeEx, CoTaskMemFree, CoUninitialize, COINIT_MULTITHREADED};

/// One photo at a time. A capture that is stuck past its deadline keeps this set, so later
/// requests get "busy" at once instead of piling up more stuck threads.
static BUSY: AtomicBool = AtomicBool::new(false);

/// Longest native frame we pick (keeps the PNG a few MB at most).
const MAX_W: u32 = 1920;
const MAX_H: u32 = 1080;

const MSG_BLOCKED: &str = "Windows is blocking the camera. On the PC open Settings > Privacy & security > Camera \
                           and turn on \"Camera access\" and \"Let desktop apps access your camera\".";
const MSG_IN_USE: &str = "The PC's camera is being used by another app. Close it and try again.";
const MSG_NONE: &str = "No camera found on the PC. If your laptop has a camera switch/shutter or Fn camera key, turn it on and try again.";

/// Takes a photo within `deadline`. Ok = PNG bytes (also saved on the PC); Err = a short message
/// for the phone to show.
pub fn capture_png_timeout(deadline: Duration) -> Result<Vec<u8>, String> {
    if BUSY.swap(true, Ordering::AcqRel) {
        return Err("The PC's camera is busy with another photo. Try again in a moment.".into());
    }
    let (tx, rx) = std::sync::mpsc::channel();
    let spawned = std::thread::Builder::new().name("camera".into()).spawn(move || {
        let r = capture_png();
        BUSY.store(false, Ordering::Release);
        let _ = tx.send(r);
    });
    if spawned.is_err() {
        BUSY.store(false, Ordering::Release);
        return Err("The PC couldn't start the camera.".into());
    }
    match rx.recv_timeout(deadline) {
        Ok(r) => r,
        Err(_) => Err("The PC's camera didn't respond. Check that it isn't switched off or covered, then try again.".into()),
    }
}

/// Captures one photo, saves it under `%USERPROFILE%\Pictures\PC Remote`, and returns the PNG.
/// Blocks; call [capture_png_timeout] from the network code.
fn capture_png() -> Result<Vec<u8>, String> {
    // COM and Media Foundation are set up and torn down on this (camera-only) thread.
    let com = unsafe { CoInitializeEx(None, COINIT_MULTITHREADED) }.is_ok();
    let res = match unsafe { MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET) } {
        Ok(()) => {
            let r = capture_inner();
            unsafe {
                let _ = MFShutdown();
            }
            r
        }
        Err(e) => Err(format!("Media Foundation is not available on the PC ({}).", hr_text(e.code()))),
    };
    if com {
        unsafe { CoUninitialize() };
    }
    let png = res?;
    // Save the PC copy before sending, so it is on this laptop even if the phone link drops.
    let _ = save_pc(&png);
    Ok(png)
}

fn hr_text(hr: HRESULT) -> String {
    format!("0x{:08X}", hr.0 as u32)
}

/// Turns a Media Foundation failure into something the user can act on.
fn friendly(e: windows::core::Error, what: &str) -> String {
    let hr = e.code();
    if hr == E_ACCESSDENIED {
        MSG_BLOCKED.into()
    } else if hr == MF_E_HW_MFT_FAILED_START_STREAMING || hr == MF_E_VIDEO_RECORDING_DEVICE_PREEMPTED {
        MSG_IN_USE.into()
    } else if hr == MF_E_VIDEO_RECORDING_DEVICE_INVALIDATED {
        "The PC's camera was disconnected.".into()
    } else {
        format!("The PC couldn't {what} ({}).", hr_text(hr))
    }
}

/// Media source that is shut down (camera light off, device released) when dropped.
struct Source(IMFMediaSource);
impl Drop for Source {
    fn drop(&mut self) {
        unsafe {
            let _ = self.0.Shutdown();
        }
    }
}

fn first_camera() -> Result<IMFActivate, String> {
    unsafe {
        let mut attrs: Option<IMFAttributes> = None;
        MFCreateAttributes(&mut attrs, 1).map_err(|e| friendly(e, "list cameras"))?;
        let attrs = attrs.ok_or_else(|| MSG_NONE.to_string())?;
        attrs
            .SetGUID(&MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, &MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID)
            .map_err(|e| friendly(e, "list cameras"))?;
        let mut list: *mut Option<IMFActivate> = std::ptr::null_mut();
        let mut count: u32 = 0;
        MFEnumDeviceSources(&attrs, &mut list, &mut count).map_err(|e| friendly(e, "list cameras"))?;
        if list.is_null() {
            return Err(MSG_NONE.into());
        }
        // Take ownership of every entry so each one is released, then free the array itself.
        let all: Vec<Option<IMFActivate>> = (0..count as usize).map(|i| std::ptr::read(list.add(i))).collect();
        CoTaskMemFree(Some(list as _));
        all.into_iter().flatten().next().ok_or_else(|| MSG_NONE.to_string())
    }
}

/// Native type with the largest frame that fits MAX_W x MAX_H (cameras often default to 640x480).
fn best_native_type(reader: &IMFSourceReader, stream: u32) -> Option<IMFMediaType> {
    let mut best: Option<(u64, IMFMediaType)> = None;
    for i in 0..200 {
        let Ok(mt) = (unsafe { reader.GetNativeMediaType(stream, i) }) else { break };
        let Ok(size) = (unsafe { mt.GetUINT64(&MF_MT_FRAME_SIZE) }) else { continue };
        let (w, h) = ((size >> 32) as u32, size as u32);
        if w == 0 || h == 0 || w > MAX_W || h > MAX_H {
            continue;
        }
        let area = w as u64 * h as u64;
        if best.as_ref().map_or(true, |(a, _)| area > *a) {
            best = Some((area, mt));
        }
    }
    best.map(|(_, mt)| mt)
}

/// Raw frame copied out of the camera buffer: rows top-down, `pitch` bytes apart.
struct Raw {
    data: Vec<u8>,
    pitch: usize,
    /// Rows in the buffer (NV12 buffers can be padded below the picture, e.g. 1088 for 1080).
    rows: usize,
}

fn copy_frame(sample: &IMFSample, subtype: &GUID, w: usize, h: usize, stride_attr: Option<i32>) -> Option<Raw> {
    unsafe {
        let buffer = sample.ConvertToContiguousBuffer().ok()?;
        // 2D buffers report the real pitch and where the top row is; prefer them.
        if let Ok(b2) = buffer.cast::<IMF2DBuffer>() {
            let mut scan0: *mut u8 = std::ptr::null_mut();
            let mut pitch: i32 = 0;
            if b2.Lock2D(&mut scan0, &mut pitch).is_ok() {
                let total = b2.GetContiguousLength().unwrap_or(0) as usize;
                let out = copy_2d(scan0, pitch, total, subtype, w, h);
                let _ = b2.Unlock2D();
                if out.is_some() {
                    return out;
                }
            }
        }
        let mut ptr: *mut u8 = std::ptr::null_mut();
        let mut cur: u32 = 0;
        buffer.Lock(&mut ptr, None, Some(&mut cur)).ok()?;
        let out = if ptr.is_null() || cur == 0 {
            None
        } else {
            copy_1d(std::slice::from_raw_parts(ptr, cur as usize), subtype, w, h, stride_attr)
        };
        let _ = buffer.Unlock();
        out
    }
}

fn min_pitch(subtype: &GUID, w: usize) -> usize {
    if *subtype == MFVideoFormat_RGB32 {
        w * 4
    } else if *subtype == MFVideoFormat_YUY2 {
        w * 2
    } else {
        w
    }
}

/// Rows the buffer holds: the picture, plus the half-height UV plane for NV12.
fn plane_rows(subtype: &GUID, h: usize, pitch: usize, total: usize) -> usize {
    if *subtype == MFVideoFormat_NV12 {
        // Padded height from the buffer size (Y rows + Y rows / 2), never less than the picture.
        let padded = if pitch > 0 { total / pitch * 2 / 3 } else { 0 };
        let y_rows = padded.max(h);
        y_rows + y_rows / 2
    } else {
        h
    }
}

unsafe fn copy_2d(scan0: *mut u8, pitch: i32, total: usize, subtype: &GUID, w: usize, h: usize) -> Option<Raw> {
    if scan0.is_null() || pitch == 0 {
        return None;
    }
    let p = pitch.unsigned_abs() as usize;
    if p < min_pitch(subtype, w) {
        return None;
    }
    if *subtype == MFVideoFormat_NV12 {
        // Planar data with a negative pitch is not a thing cameras produce; use the 1D path.
        if pitch < 0 || total < p * (h + h / 2) {
            return None;
        }
        let rows = plane_rows(subtype, h, p, total);
        let len = (p * rows).min(total);
        let data = std::slice::from_raw_parts(scan0, len).to_vec();
        return Some(Raw { data, pitch: p, rows: len / p });
    }
    // Packed formats: copy row by row in display order (scan0 is always the top row).
    let mut data = Vec::with_capacity(p * h);
    for y in 0..h {
        let row = scan0.offset(y as isize * pitch as isize);
        data.extend_from_slice(std::slice::from_raw_parts(row, p));
    }
    Some(Raw { data, pitch: p, rows: h })
}

fn copy_1d(data: &[u8], subtype: &GUID, w: usize, h: usize, stride_attr: Option<i32>) -> Option<Raw> {
    let min = min_pitch(subtype, w);
    let stride = stride_attr.filter(|s| s.unsigned_abs() as usize >= min).unwrap_or(min as i32);
    let p = stride.unsigned_abs() as usize;
    if *subtype == MFVideoFormat_NV12 {
        let rows = plane_rows(subtype, h, p, data.len());
        let len = (p * rows).min(data.len());
        if len < p * (h + h / 2) {
            return None;
        }
        return Some(Raw { data: data[..len].to_vec(), pitch: p, rows: len / p });
    }
    if data.len() < p * h {
        return None;
    }
    let mut out = Vec::with_capacity(p * h);
    for y in 0..h {
        // Negative stride = bottom-up: the top row is the last one in memory.
        let sy = if stride < 0 { h - 1 - y } else { y };
        out.extend_from_slice(&data[sy * p..sy * p + p]);
    }
    Some(Raw { data: out, pitch: p, rows: h })
}

fn capture_inner() -> Result<Vec<u8>, String> {
    unsafe {
        let activate = first_camera()?;
        let source: IMFMediaSource = activate.ActivateObject().map_err(|e| friendly(e, "open the camera"))?;
        let source = Source(source);

        let mut ra: Option<IMFAttributes> = None;
        MFCreateAttributes(&mut ra, 1).map_err(|e| friendly(e, "open the camera"))?;
        let ra = ra.ok_or_else(|| "The PC couldn't open the camera.".to_string())?;
        // Lets the reader convert YUV / MJPG to RGB32 for us.
        let _ = ra.SetUINT32(&MF_SOURCE_READER_ENABLE_VIDEO_PROCESSING, 1);
        let reader: IMFSourceReader =
            MFCreateSourceReaderFromMediaSource(&source.0, &ra).map_err(|e| friendly(e, "open the camera"))?;
        let stream = MF_SOURCE_READER_FIRST_VIDEO_STREAM.0 as u32;

        // Use the camera's sharpest mode (up to 1080p), then ask for RGB32 at that size.
        let mut frame_size: Option<u64> = None;
        if let Some(native) = best_native_type(&reader, stream) {
            if reader.SetCurrentMediaType(stream, None, &native).is_ok() {
                frame_size = native.GetUINT64(&MF_MT_FRAME_SIZE).ok();
            }
        }
        let mut subtype = GUID::zeroed();
        let mut last_err: Option<windows::core::Error> = None;
        for sub in [MFVideoFormat_RGB32, MFVideoFormat_NV12, MFVideoFormat_YUY2] {
            let Ok(mt) = MFCreateMediaType() else { continue };
            if mt.SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video).is_err() || mt.SetGUID(&MF_MT_SUBTYPE, &sub).is_err() {
                continue;
            }
            if let Some(fs) = frame_size {
                let _ = mt.SetUINT64(&MF_MT_FRAME_SIZE, fs);
            }
            match reader.SetCurrentMediaType(stream, None, &mt) {
                Ok(()) => {
                    subtype = sub;
                    break;
                }
                Err(e) => last_err = Some(e),
            }
        }
        if subtype == GUID::zeroed() {
            return Err(match last_err {
                Some(e) if e.code() == E_ACCESSDENIED => MSG_BLOCKED.into(),
                _ => "This camera doesn't provide a picture format the PC can use.".into(),
            });
        }

        let mtype = reader.GetCurrentMediaType(stream).map_err(|e| friendly(e, "read the camera format"))?;
        let size = mtype.GetUINT64(&MF_MT_FRAME_SIZE).map_err(|e| friendly(e, "read the camera format"))?;
        let width = (size >> 32) as usize;
        let height = (size & 0xFFFF_FFFF) as usize;
        if width == 0 || height == 0 || width > 8192 || height > 8192 {
            return Err("The camera reported an unexpected picture size.".into());
        }
        let stride_attr = mtype.GetUINT32(&MF_MT_DEFAULT_STRIDE).map(|v| v as i32).ok();

        // Keep reading for about a second so auto exposure / white balance settle (the first
        // frames of most webcams are dark or green). Only the last frame is converted.
        let mut last: Option<Raw> = None;
        let mut first_at: Option<Instant> = None;
        let mut good = 0;
        for _ in 0..90 {
            let mut flags: u32 = 0;
            let mut sample: Option<IMFSample> = None;
            if let Err(e) = reader.ReadSample(stream, 0, None, Some(&mut flags), None, Some(&mut sample)) {
                if last.is_none() {
                    return Err(friendly(e, "read from the camera"));
                }
                break;
            }
            if flags & MF_SOURCE_READERF_ENDOFSTREAM.0 as u32 != 0 || flags & MF_SOURCE_READERF_ERROR.0 as u32 != 0 {
                break;
            }
            let Some(sample) = sample else { continue };
            if let Some(raw) = copy_frame(&sample, &subtype, width, height, stride_attr) {
                last = Some(raw);
                good += 1;
                let t = *first_at.get_or_insert_with(Instant::now);
                if good >= 20 || t.elapsed() >= Duration::from_millis(900) {
                    break;
                }
            }
        }
        drop(reader);
        drop(source); // camera off before the (slow-ish) PNG encode
        let _ = activate.ShutdownObject();
        let raw = last.ok_or_else(|| "The camera didn't return a picture.".to_string())?;
        let rgb = if subtype == MFVideoFormat_RGB32 {
            rgb32_to_rgb(&raw.data, width, height, raw.pitch)
        } else if subtype == MFVideoFormat_NV12 {
            nv12_to_rgb(&raw.data, width, height, raw.pitch, raw.rows)
        } else {
            yuy2_to_rgb(&raw.data, width, height, raw.pitch)
        }
        .ok_or_else(|| "The camera picture couldn't be converted.".to_string())?;
        encode_png(&rgb, width as u32, height as u32)
    }
}

fn encode_png(rgb: &[u8], w: u32, h: u32) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    {
        let mut enc = png::Encoder::new(&mut out, w, h);
        enc.set_color(png::ColorType::Rgb);
        enc.set_depth(png::BitDepth::Eight);
        enc.set_compression(png::Compression::Fast);
        let mut wr = enc.write_header().map_err(|e| e.to_string())?;
        wr.write_image_data(rgb).map_err(|e| e.to_string())?;
    }
    Ok(out)
}

/// RGB32 in Media Foundation is BGRX. Rows are already top-down here.
fn rgb32_to_rgb(data: &[u8], w: usize, h: usize, pitch: usize) -> Option<Vec<u8>> {
    if pitch < w * 4 || data.len() < pitch * (h - 1) + w * 4 {
        return None;
    }
    let mut out = vec![0u8; w * h * 3];
    for y in 0..h {
        let row = &data[y * pitch..y * pitch + w * 4];
        let dst = &mut out[y * w * 3..(y + 1) * w * 3];
        for x in 0..w {
            dst[x * 3] = row[x * 4 + 2];
            dst[x * 3 + 1] = row[x * 4 + 1];
            dst[x * 3 + 2] = row[x * 4];
        }
    }
    Some(out)
}

/// BT.601 studio range (what webcams send) to full-range RGB.
fn yuv(y: u8, u: u8, v: u8) -> [u8; 3] {
    let c = (y as i32 - 16).max(0) * 298;
    let d = u as i32 - 128;
    let e = v as i32 - 128;
    let r = (c + 409 * e + 128) >> 8;
    let g = (c - 100 * d - 208 * e + 128) >> 8;
    let b = (c + 516 * d + 128) >> 8;
    [r.clamp(0, 255) as u8, g.clamp(0, 255) as u8, b.clamp(0, 255) as u8]
}

/// NV12: `rows` rows of Y (picture + padding, the first `h` are the picture) then interleaved UV.
fn nv12_to_rgb(data: &[u8], w: usize, h: usize, pitch: usize, rows: usize) -> Option<Vec<u8>> {
    // rows = y_rows * 3 / 2, so the UV plane starts after y_rows rows.
    let y_rows = (rows * 2 / 3).max(h);
    let uv_start = y_rows * pitch;
    if w % 2 != 0 || h % 2 != 0 || pitch < w || data.len() < uv_start + pitch * (h / 2 - 1) + w {
        return None;
    }
    let mut out = vec![0u8; w * h * 3];
    for y in 0..h {
        let uv_row = uv_start + (y / 2) * pitch;
        for x in 0..w {
            let uv = uv_row + (x / 2) * 2;
            let px = yuv(data[y * pitch + x], data[uv], data[uv + 1]);
            out[(y * w + x) * 3..(y * w + x) * 3 + 3].copy_from_slice(&px);
        }
    }
    Some(out)
}

/// YUY2: packed 4:2:2 (Y0 U Y1 V), top-down.
fn yuy2_to_rgb(data: &[u8], w: usize, h: usize, pitch: usize) -> Option<Vec<u8>> {
    if w % 2 != 0 || pitch < w * 2 || data.len() < pitch * (h - 1) + w * 2 {
        return None;
    }
    let mut out = vec![0u8; w * h * 3];
    for y in 0..h {
        let row = &data[y * pitch..y * pitch + w * 2];
        for pair in 0..w / 2 {
            let s = &row[pair * 4..pair * 4 + 4];
            for (k, yy) in [s[0], s[2]].into_iter().enumerate() {
                let d = (y * w + pair * 2 + k) * 3;
                out[d..d + 3].copy_from_slice(&yuv(yy, s[1], s[3]));
            }
        }
    }
    Some(out)
}

fn picture_dir() -> Option<PathBuf> {
    let home = std::env::var_os("USERPROFILE")?;
    Some(PathBuf::from(home).join("Pictures").join("PC Remote"))
}

/// Local "YYYY-MM-DD HH.MM.SS" (the PC's clock, so it matches File Explorer).
fn stamp() -> String {
    let mut t: windows_sys::Win32::Foundation::SYSTEMTIME = unsafe { std::mem::zeroed() };
    unsafe { windows_sys::Win32::System::SystemInformation::GetLocalTime(&mut t) };
    format!("{:04}-{:02}-{:02} {:02}.{:02}.{:02}", t.wYear, t.wMonth, t.wDay, t.wHour, t.wMinute, t.wSecond)
}

fn save_pc(png: &[u8]) -> std::io::Result<PathBuf> {
    let dir = picture_dir().ok_or_else(|| std::io::Error::other("no Pictures folder"))?;
    std::fs::create_dir_all(&dir)?;
    let base = format!("PC Remote Photo {}", stamp());
    // Two photos in the same second get " (2)" instead of overwriting the first.
    let path = std::iter::once(dir.join(format!("{base}.png")))
        .chain((2..100).map(|i| dir.join(format!("{base} ({i}).png"))))
        .find(|p| !p.exists())
        .unwrap_or_else(|| dir.join(format!("{base}.png")));
    std::fs::write(&path, png)?;
    Ok(path)
}

#[cfg(test)]
mod tests {
    #[test]
    fn stamp_is_well_formed() {
        let s = super::stamp();
        assert_eq!(s.len(), 19, "{s}");
        assert_eq!(&s[4..5], "-");
        assert_eq!(&s[10..11], " ");
    }

    #[test]
    fn rgb32_conversion() {
        // 2x2 BGRX top-down: red, green / blue, white.
        let rgb32 = [0u8, 0, 255, 0, 0, 255, 0, 0, 255, 0, 0, 0, 255, 255, 255, 0];
        let rgb = super::rgb32_to_rgb(&rgb32, 2, 2, 8).unwrap();
        assert_eq!(rgb, [255, 0, 0, 0, 255, 0, 0, 0, 255, 255, 255, 255]);
        // Bottom-up 1D buffer (negative stride) comes out in display order.
        let mut flip = rgb32[8..16].to_vec();
        flip.extend_from_slice(&rgb32[0..8]);
        let raw = super::copy_1d(&flip, &windows::Win32::Media::MediaFoundation::MFVideoFormat_RGB32, 2, 2, Some(-8)).unwrap();
        assert_eq!(super::rgb32_to_rgb(&raw.data, 2, 2, raw.pitch).unwrap(), rgb);
    }

    #[test]
    fn nv12_padded_buffer() {
        use windows::Win32::Media::MediaFoundation::MFVideoFormat_NV12;
        // 2x2 picture in a buffer padded to 4 Y rows, pitch 4: Y plane 16 bytes, UV 8 bytes.
        let mut buf = vec![0u8; 4 * 4 + 4 * 2];
        for y in 0..2 {
            for x in 0..2 {
                buf[y * 4 + x] = 235; // white luma
            }
        }
        buf[16] = 128; // U
        buf[17] = 128; // V
        let raw = super::copy_1d(&buf, &MFVideoFormat_NV12, 2, 2, Some(4)).unwrap();
        assert_eq!(raw.rows, 6);
        let rgb = super::nv12_to_rgb(&raw.data, 2, 2, raw.pitch, raw.rows).unwrap();
        assert!(rgb.iter().all(|&c| c == 255), "{rgb:?}");
    }

    #[test]
    fn yuv_black_and_white() {
        assert_eq!(super::yuv(16, 128, 128), [0, 0, 0]);
        assert_eq!(super::yuv(235, 128, 128), [255, 255, 255]);
    }
}

//! Laptop camera photo: grabs one frame from the first webcam with Media Foundation, saves a
//! PNG in Pictures\PC Remote on this PC, and returns the PNG so the phone can save it too.

use std::io;
use std::path::PathBuf;
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};
use windows::core::GUID;
use windows::Win32::Media::MediaFoundation::*;
use windows::Win32::System::Com::{CoInitializeEx, CoTaskMemFree, COINIT_MULTITHREADED};

static CAMERA: Mutex<()> = Mutex::new(());

fn werr(e: windows::core::Error) -> io::Error {
    io::Error::other(e.message())
}

/// Captures one photo, saves it under `%USERPROFILE%\Pictures\PC Remote`, and returns the PNG.
pub fn capture_png() -> io::Result<Vec<u8>> {
    let _guard = CAMERA.lock().unwrap_or_else(|e| e.into_inner());
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET).map_err(werr)?;
    }
    let res = capture_inner();
    unsafe {
        let _ = MFShutdown();
    }
    let png = res?;
    // Save the PC copy before sending, so it is on this laptop even if the phone link drops.
    let _ = save_pc(&png);
    Ok(png)
}

fn capture_inner() -> io::Result<Vec<u8>> {
    unsafe {
        let mut attrs_opt: Option<IMFAttributes> = None;
        MFCreateAttributes(&mut attrs_opt, 1).map_err(werr)?;
        let attrs = attrs_opt.ok_or_else(|| io::Error::other("camera attributes"))?;
        attrs
            .SetGUID(
                &MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE,
                &MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID,
            )
            .map_err(werr)?;

        let mut sources: *mut Option<IMFActivate> = std::ptr::null_mut();
        let mut count: u32 = 0;
        MFEnumDeviceSources(&attrs, &mut sources, &mut count).map_err(werr)?;
        if count == 0 || sources.is_null() {
            return Err(io::Error::other("No camera found on the PC"));
        }
        let list = std::slice::from_raw_parts(sources, count as usize);
        let activate = list
            .iter()
            .find_map(|s| s.clone())
            .ok_or_else(|| io::Error::other("No camera found on the PC"))?;
        let source: IMFMediaSource = activate.ActivateObject().map_err(werr)?;
        CoTaskMemFree(Some(sources as _));

        let mut ra_opt: Option<IMFAttributes> = None;
        MFCreateAttributes(&mut ra_opt, 1).map_err(werr)?;
        let ra = ra_opt.ok_or_else(|| io::Error::other("reader attributes"))?;
        let _ = ra.SetUINT32(&MF_SOURCE_READER_ENABLE_VIDEO_PROCESSING, 1);
        let reader: IMFSourceReader = MFCreateSourceReaderFromMediaSource(&source, &ra).map_err(werr)?;
        let stream = MF_SOURCE_READER_FIRST_VIDEO_STREAM.0 as u32;

        // Ask for RGB32 first (converted by the video processor), then NV12, then YUY2.
        let mut subtype = GUID::zeroed();
        let mut picked = false;
        for sub in [MFVideoFormat_RGB32, MFVideoFormat_NV12, MFVideoFormat_YUY2] {
            let Ok(mt) = MFCreateMediaType() else { continue };
            let ok = mt.SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video).is_ok()
                && mt.SetGUID(&MF_MT_SUBTYPE, &sub).is_ok()
                && reader.SetCurrentMediaType(stream, None, &mt).is_ok();
            if ok {
                subtype = sub;
                picked = true;
                break;
            }
        }
        if !picked {
            return Err(io::Error::other("This camera doesn't provide a usable video format"));
        }

        let mtype = reader.GetCurrentMediaType(stream).map_err(werr)?;
        let size = mtype.GetUINT64(&MF_MT_FRAME_SIZE).map_err(werr)?;
        let width = (size >> 32) as usize;
        let height = (size & 0xFFFF_FFFF) as usize;
        if width == 0 || height == 0 || width > 8192 || height > 8192 {
            return Err(io::Error::other("Unexpected camera frame size"));
        }
        let stride_attr = mtype.GetUINT32(&MF_MT_DEFAULT_STRIDE).map(|v| v as i32).ok();

        let mut rgb: Option<Vec<u8>> = None;
        // A few warm-up frames let exposure settle and avoid the dark first frame.
        for _ in 0..10 {
            let mut actual: u32 = 0;
            let mut flags: u32 = 0;
            let mut sample: Option<IMFSample> = None;
            if reader
                .ReadSample(stream, 0, Some(&mut actual), Some(&mut flags), None, Some(&mut sample))
                .is_err()
            {
                break;
            }
            if flags & MF_SOURCE_READERF_ENDOFSTREAM.0 as u32 != 0 {
                break;
            }
            let Some(sample) = sample else { continue };
            let Ok(buffer) = sample.ConvertToContiguousBuffer() else { continue };
            let mut ptr: *mut u8 = std::ptr::null_mut();
            let mut cur: u32 = 0;
            if buffer.Lock(&mut ptr, None, Some(&mut cur)).is_err() {
                continue;
            }
            let data = if ptr.is_null() || cur == 0 {
                &[][..]
            } else {
                std::slice::from_raw_parts(ptr, cur as usize)
            };
            let converted = if subtype == MFVideoFormat_RGB32 {
                rgb32_to_rgb(data, width, height, stride_attr)
            } else if subtype == MFVideoFormat_NV12 {
                nv12_to_rgb(data, width, height, stride_attr)
            } else {
                yuy2_to_rgb(data, width, height, stride_attr)
            };
            let _ = buffer.Unlock();
            if let Some(px) = converted {
                rgb = Some(px);
            }
        }
        let rgb = rgb.ok_or_else(|| io::Error::other("The camera didn't return a frame"))?;
        let mut out = Vec::new();
        {
            let mut enc = png::Encoder::new(&mut out, width as u32, height as u32);
            enc.set_color(png::ColorType::Rgb);
            enc.set_depth(png::BitDepth::Eight);
            enc.set_compression(png::Compression::Fast);
            let mut wr = enc.write_header().map_err(io::Error::other)?;
            wr.write_image_data(&rgb).map_err(io::Error::other)?;
        }
        Ok(out)
    }
}

/// RGB32 in Media Foundation is BGRA/BGRX. Positive stride = top-down, negative = bottom-up.
fn rgb32_to_rgb(data: &[u8], w: usize, h: usize, stride_attr: Option<i32>) -> Option<Vec<u8>> {
    let stride = stride_attr.unwrap_or((w * 4) as i32);
    if stride == 0 {
        return None;
    }
    let top_down = stride > 0;
    let pitch = stride.unsigned_abs() as usize;
    if pitch < w * 4 || data.len() < pitch * h {
        return None;
    }
    let mut out = vec![0u8; w * h * 3];
    for y in 0..h {
        let sy = if top_down { y } else { h - 1 - y };
        let row = &data[sy * pitch..sy * pitch + w * 4];
        let dst = &mut out[y * w * 3..(y + 1) * w * 3];
        for x in 0..w {
            let s = x * 4;
            let d = x * 3;
            dst[d] = row[s + 2];
            dst[d + 1] = row[s + 1];
            dst[d + 2] = row[s];
        }
    }
    Some(out)
}

fn clamp_u8(v: f32) -> u8 {
    v.clamp(0.0, 255.0) as u8
}

/// NV12: Y plane then interleaved UV, always top-down.
fn nv12_to_rgb(data: &[u8], w: usize, h: usize, stride_attr: Option<i32>) -> Option<Vec<u8>> {
    let y_pitch = stride_attr.map(|s| s.unsigned_abs() as usize).filter(|&s| s >= w).unwrap_or(w);
    let uv_pitch = y_pitch;
    let uv_start = y_pitch * h;
    let need = uv_start + uv_pitch * (h / 2);
    if data.len() < need || w % 2 != 0 || h % 2 != 0 {
        return None;
    }
    let mut out = vec![0u8; w * h * 3];
    for y in 0..h {
        for x in 0..w {
            let yy = data[y * y_pitch + x] as f32;
            let uv_row = uv_start + (y / 2) * uv_pitch;
            let uv_col = (x / 2) * 2;
            let u = data[uv_row + uv_col] as f32 - 128.0;
            let v = data[uv_row + uv_col + 1] as f32 - 128.0;
            let r = yy + 1.402 * v;
            let g = yy - 0.344136 * u - 0.714136 * v;
            let b = yy + 1.772 * u;
            let d = (y * w + x) * 3;
            out[d] = clamp_u8(r);
            out[d + 1] = clamp_u8(g);
            out[d + 2] = clamp_u8(b);
        }
    }
    Some(out)
}

/// YUY2: packed 4:2:2 (Y0 U Y1 V), top-down.
fn yuy2_to_rgb(data: &[u8], w: usize, h: usize, stride_attr: Option<i32>) -> Option<Vec<u8>> {
    let pitch = stride_attr.map(|s| s.unsigned_abs() as usize).filter(|&s| s >= w * 2).unwrap_or(w * 2);
    if data.len() < pitch * h || w % 2 != 0 {
        return None;
    }
    let mut out = vec![0u8; w * h * 3];
    for y in 0..h {
        let row = &data[y * pitch..y * pitch + w * 2];
        for pair in 0..w / 2 {
            let s = pair * 4;
            let y0 = row[s] as f32;
            let u = row[s + 1] as f32 - 128.0;
            let y1 = row[s + 2] as f32;
            let v = row[s + 3] as f32 - 128.0;
            for (k, yy) in [y0, y1].into_iter().enumerate() {
                let x = pair * 2 + k;
                let d = (y * w + x) * 3;
                out[d] = clamp_u8(yy + 1.402 * v);
                out[d + 1] = clamp_u8(yy - 0.344136 * u - 0.714136 * v);
                out[d + 2] = clamp_u8(yy + 1.772 * u);
            }
        }
    }
    Some(out)
}

fn picture_dir() -> Option<PathBuf> {
    let home = std::env::var_os("USERPROFILE")?;
    Some(PathBuf::from(home).join("Pictures").join("PC Remote"))
}

/// UTC "YYYY-MM-DD HH.MM.SS" from the Unix clock (no extra date crate).
fn stamp() -> String {
    let secs = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0) as i64;
    let days = secs.div_euclid(86_400);
    let rem = secs.rem_euclid(86_400);
    let (y, m, d) = civil_from_days(days);
    format!("{y:04}-{m:02}-{d:02} {:02}.{:02}.{:02}Z", rem / 3600, (rem % 3600) / 60, rem % 60)
}

fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (if m <= 2 { y + 1 } else { y }, m as u32, d as u32)
}

fn save_pc(png: &[u8]) -> io::Result<PathBuf> {
    let dir = picture_dir().ok_or_else(|| io::Error::other("no Pictures folder"))?;
    std::fs::create_dir_all(&dir)?;
    let path = dir.join(format!("PC Remote Photo {}.png", stamp()));
    std::fs::write(&path, png)?;
    Ok(path)
}

#[cfg(test)]
mod tests {
    #[test]
    fn stamp_is_well_formed() {
        let s = super::stamp();
        assert_eq!(s.len(), 23, "{s}");
        assert!(s.ends_with('Z'));
    }

    #[test]
    fn image_conversions_work() {
        // 2x2 RGB32 top-down: red, green / blue, white.
        let rgb32 = [0u8, 0, 255, 0, 0, 255, 0, 0, 255, 0, 0, 0, 255, 255, 255, 0];
        let rgb = super::rgb32_to_rgb(&rgb32, 2, 2, Some(8)).unwrap();
        assert_eq!(&rgb[0..6], &[255, 0, 0, 0, 255, 0]);
        assert_eq!(&rgb[6..12], &[0, 0, 255, 255, 255, 255]);
        // Bottom-up puts the last row first in memory.
        let mut flip = Vec::new();
        flip.extend_from_slice(&rgb32[8..16]);
        flip.extend_from_slice(&rgb32[0..8]);
        let rgb2 = super::rgb32_to_rgb(&flip, 2, 2, Some(-8)).unwrap();
        assert_eq!(rgb, rgb2);
    }
}

//! Phone as webcam (PROJECT stream, mode 4): the phone's camera pictures become a real Windows
//! camera, "Pair Up Phone Camera", that Zoom, Teams, browsers and OBS can pick.
//!
//! Windows 11 only (MFCreateVirtualCamera). The picture source is PairUpCam.dll (desktop/vcam,
//! embedded here): the Windows camera service loads it, so it must sit in Program Files and be
//! registered for the whole PC. That needs administrator rights, which Pair Up has once lock
//! screen control is set up; it then happens by itself on the first use.
//!
//! The camera exists only while the phone is sending. Pictures go to the DLL through shared
//! memory (vcam/src/share.rs) as 1280x720 NV12, letterboxed.

#[path = "../vcam/src/share.rs"]
mod share;

use crate::projector::letterbox;
use crate::stream::Secure;
use share::{FRAME, H, W};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use windows::core::{Interface, GUID, HRESULT, PCWSTR};
use windows::Win32::Graphics::Imaging::*;
use windows::Win32::Media::MediaFoundation::*;
use windows_sys::Win32::System::LibraryLoader::{GetProcAddress, LoadLibraryExW, LOAD_LIBRARY_SEARCH_SYSTEM32};
use windows_sys::Win32::System::Registry::*;

static DLL: &[u8] = include_bytes!("../assets/PairUpCam.dll");
const DLL_NAME: &str = "PairUpCam.dll";
const NAME: &str = "Pair Up Phone Camera";

static RUNNING: AtomicBool = AtomicBool::new(false);
struct Guard;
impl Drop for Guard {
    fn drop(&mut self) {
        RUNNING.store(false, Ordering::Release);
    }
}

fn w(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(Some(0)).collect()
}

fn dll_path() -> Option<PathBuf> {
    crate::unlock::installed_exe().map(|e| e.with_file_name(DLL_NAME))
}

fn class_key() -> String {
    format!("Software\\Classes\\CLSID\\{}", share::CLSID_TEXT)
}

fn registered_path() -> Option<String> {
    let mut buf = [0u16; 512];
    let mut size = (buf.len() * 2) as u32;
    let rc = unsafe {
        RegGetValueW(
            HKEY_LOCAL_MACHINE,
            w(&format!("{}\\InprocServer32", class_key())).as_ptr(),
            std::ptr::null(),
            RRF_RT_REG_SZ,
            std::ptr::null_mut(),
            buf.as_mut_ptr() as *mut _,
            &mut size,
        )
    };
    let n = buf.iter().position(|&c| c == 0).unwrap_or(0);
    (rc == 0).then(|| String::from_utf16_lossy(&buf[..n]))
}

/// Puts the DLL in Program Files and registers it, when that isn't done yet or is outdated.
fn ensure_installed() -> Result<(), String> {
    let path = dll_path().ok_or("Program Files not found")?;
    let text = path.display().to_string();
    let current = std::fs::read(&path).is_ok_and(|b| b == DLL);
    if current && registered_path().is_some_and(|p| p.eq_ignore_ascii_case(&text)) {
        return Ok(());
    }
    if !crate::tray::is_admin() {
        return Err("Pair Up must run as administrator once for this: on the PC, right-click its tray icon, \
                    Settings, \"Set up lock screen control\"."
            .into());
    }
    if !current {
        let _ = std::fs::create_dir_all(path.parent().unwrap());
        if path.exists() && std::fs::write(&path, DLL).is_err() {
            // The camera service still has the old one loaded. A loaded DLL can be renamed.
            let old = path.with_extension(format!("{:x}.old", crate::config::random_u64()));
            let _ = std::fs::rename(&path, &old);
        }
        std::fs::write(&path, DLL).map_err(|e| format!("Couldn't install the camera on the PC ({e})"))?;
        clean_old();
    }
    let set = |key: &str, name: Option<&str>, value: &str| unsafe {
        let (k, n, v) = (w(key), name.map(w), w(value));
        RegSetKeyValueW(
            HKEY_LOCAL_MACHINE,
            k.as_ptr(),
            n.as_ref().map_or(std::ptr::null(), |n| n.as_ptr()),
            REG_SZ,
            v.as_ptr() as *const _,
            (v.len() * 2) as u32,
        ) == 0
    };
    let server = format!("{}\\InprocServer32", class_key());
    if set(&class_key(), None, NAME) && set(&server, None, &text) && set(&server, Some("ThreadingModel"), "Both") {
        Ok(())
    } else {
        Err("Couldn't register the camera on the PC".into())
    }
}

/// Deletes replaced DLLs that nothing uses any more.
fn clean_old() {
    let Some(dir) = dll_path().and_then(|p| p.parent().map(|d| d.to_path_buf())) else { return };
    for e in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let n = e.file_name().to_string_lossy().to_string();
        if n.starts_with("PairUpCam.") && n.ends_with(".old") {
            let _ = std::fs::remove_file(e.path());
        }
    }
}

/// With lock screen control removed, the camera goes too (called elevated).
pub fn uninstall() {
    unsafe { RegDeleteTreeW(HKEY_LOCAL_MACHINE, w(&class_key()).as_ptr()) };
    if let Some(p) = dll_path() {
        let _ = std::fs::remove_file(p);
    }
    clean_old();
}

type CreateFn = unsafe extern "system" fn(
    MFVirtualCameraType,
    MFVirtualCameraLifetime,
    MFVirtualCameraAccess,
    PCWSTR,
    PCWSTR,
    *const GUID,
    u32,
    *mut *mut core::ffi::c_void,
) -> HRESULT;

/// Looked up at run time: on Windows 10 the function doesn't exist, and a normal import would
/// keep Pair Up from starting at all.
fn create_fn() -> Option<CreateFn> {
    unsafe {
        let m = LoadLibraryExW(w("mfsensorgroup.dll").as_ptr(), std::ptr::null_mut(), LOAD_LIBRARY_SEARCH_SYSTEM32);
        if m.is_null() {
            return None;
        }
        GetProcAddress(m, c"MFCreateVirtualCamera".as_ptr() as *const u8).map(|f| std::mem::transmute::<_, CreateFn>(f))
    }
}

struct Camera(IMFVirtualCamera);

impl Camera {
    fn start() -> Result<Camera, String> {
        let create = create_fn().ok_or("The phone webcam needs Windows 11 on the PC")?;
        let (name, clsid) = (w(NAME), w(share::CLSID_TEXT));
        unsafe {
            let mut p = std::ptr::null_mut();
            create(
                MFVirtualCameraType_SoftwareCameraSource,
                MFVirtualCameraLifetime_Session,
                MFVirtualCameraAccess_CurrentUser,
                PCWSTR(name.as_ptr()),
                PCWSTR(clsid.as_ptr()),
                std::ptr::null(),
                0,
                &mut p,
            )
            .ok()
            .map_err(|e| format!("Windows didn't create the camera ({})", e.message()))?;
            let cam = Camera(IMFVirtualCamera::from_raw(p));
            cam.0.Start(None).map_err(|e| {
                if e.code().0 as u32 == 0x8007_0005 {
                    "Camera access is off on the PC: Windows Settings, Privacy, Camera, \"Let desktop apps access your camera\".".to_string()
                } else {
                    format!("Windows didn't start the camera ({})", e.message())
                }
            })?;
            Ok(cam)
        }
    }
}

impl Drop for Camera {
    fn drop(&mut self) {
        unsafe {
            let _ = self.0.Remove();
            let _ = self.0.Shutdown();
        }
    }
}

/// JPEG -> letterboxed 1280x720 BGRA in `canvas` (black bars are already there, kept clean when
/// the picture's shape changes).
fn draw(factory: &IWICImagingFactory, jpeg: &[u8], canvas: &mut [u8], shape: &mut (u32, u32), mirror: bool) -> windows::core::Result<()> {
    unsafe {
        let stream = factory.CreateStream()?;
        stream.InitializeFromMemory(jpeg)?;
        let dec = factory.CreateDecoderFromStream(&stream, std::ptr::null(), WICDecodeMetadataCacheOnDemand)?;
        let src = dec.GetFrame(0)?;
        let (mut iw, mut ih) = (0, 0);
        src.GetSize(&mut iw, &mut ih)?;
        if iw == 0 || ih == 0 || iw > 8192 || ih > 8192 {
            return Err(windows::Win32::Foundation::E_INVALIDARG.into());
        }
        if *shape != (iw, ih) {
            canvas.fill(0);
            *shape = (iw, ih);
        }
        let (x, y, dw, dh) = letterbox(iw, ih, W as i32, H as i32);
        let scaler = factory.CreateBitmapScaler()?;
        scaler.Initialize(&src, dw as u32, dh as u32, WICBitmapInterpolationModeLinear)?;
        let conv = factory.CreateFormatConverter()?;
        conv.Initialize(&scaler, &GUID_WICPixelFormat32bppPBGRA, WICBitmapDitherTypeNone, None::<&IWICPalette>, 0.0, WICBitmapPaletteTypeCustom)?;
        let start = (y as usize * W + x as usize) * 4;
        let end = start + (dh as usize - 1) * W * 4 + dw as usize * 4;
        conv.CopyPixels(std::ptr::null(), W as u32 * 4, &mut canvas[start..end])?;
        if mirror {
            for row in canvas.chunks_exact_mut(W * 4) {
                let (px, _) = row.as_chunks_mut::<4>();
                px.reverse();
            }
        }
        Ok(())
    }
}

fn refuse(s: &mut Secure, why: &str) -> std::io::Result<()> {
    let mut out = vec![0];
    out.extend_from_slice(why.as_bytes());
    s.send(&out)?;
    // The phone may already be sending pictures. Closing with those unread resets the connection
    // and throws the reason away before the phone reads it: wait until it hangs up.
    s.set_read_timeout(Some(std::time::Duration::from_secs(2)));
    while s.recv().is_ok() {}
    Ok(())
}

/// The rest of a PROJECT stream after its first frame said "webcam". Every picture is answered
/// with one credit `[1]`; `[0] + reason` ends it.
pub fn serve(mut s: Secure, factory: &IWICImagingFactory) -> std::io::Result<()> {
    if RUNNING.swap(true, Ordering::AcqRel) {
        return refuse(&mut s, "Another phone is the webcam right now");
    }
    let _guard = Guard;
    if let Err(e) = ensure_installed() {
        return refuse(&mut s, &e);
    }
    let Some(mut out) = share::Writer::create() else {
        return refuse(&mut s, "Couldn't start the webcam on the PC");
    };
    if !out.global {
        return refuse(&mut s, "Pair Up must run as administrator for the webcam (right-click the tray icon → Restart as administrator, or set up lock screen control)");
    }
    let mut canvas = vec![0u8; W * H * 4];
    // Black until the first picture, so an app that is already waiting sees a working camera.
    out.write(|b| crate::screen::bgra_to_nv12(&canvas, W * 4, W, H, b));
    unsafe {
        let _ = MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);
    }
    let result = match Camera::start() {
        Err(e) => refuse(&mut s, &e),
        Ok(_camera) => {
            let (mut shape, mut mirror) = ((0, 0), false);
            // The phone sends all the time; long silence means it is gone.
            s.set_read_timeout(Some(std::time::Duration::from_secs(20)));
            while let Ok(msg) = s.recv() {
                match msg.first() {
                    Some(1) => {
                        if draw(factory, &msg[1..], &mut canvas, &mut shape, mirror).is_ok() {
                            out.write(|b| crate::screen::bgra_to_nv12(&canvas, W * 4, W, H, b));
                        }
                        if s.send(&[1]).is_err() {
                            break;
                        }
                    }
                    Some(2) => mirror = msg.get(1) == Some(&1),
                    _ => {}
                }
            }
            Ok(())
        }
    };
    unsafe {
        let _ = MFShutdown();
    }
    result
}

const _: () = assert!(FRAME == W * H * 3 / 2);

#[cfg(test)]
mod tests {
    use super::*;
    use windows::Win32::System::Com::*;

    #[test]
    fn jpeg_to_camera_picture() {
        unsafe {
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            let factory: IWICImagingFactory = CoCreateInstance(&CLSID_WICImagingFactory, None, CLSCTX_INPROC_SERVER).unwrap();
            // A white portrait picture (WIC reads PNG through the same path as JPEG).
            let mut png = Vec::new();
            {
                let mut e = png::Encoder::new(&mut png, 90, 160);
                e.set_color(png::ColorType::Rgb);
                e.write_header().unwrap().write_image_data(&vec![255u8; 90 * 160 * 3]).unwrap();
            }
            let mut canvas = vec![7u8; W * H * 4];
            let mut shape = (0, 0);
            draw(&factory, &png, &mut canvas, &mut shape, true).unwrap();
            let mut nv12 = vec![0u8; FRAME];
            crate::screen::bgra_to_nv12(&canvas, W * 4, W, H, &mut nv12);
            let y = |x: usize, y: usize| nv12[y * W + x];
            assert_eq!(y(0, 360), 16, "black bar at the side");
            assert!(y(W / 2, 360) >= 234, "white middle");
            assert!(y(W / 2, 0) >= 234 && y(W / 2, H - 1) >= 234, "full height");
            assert!(draw(&factory, b"junk", &mut canvas, &mut shape, false).is_err());
        }
    }

    #[test]
    fn windows_has_virtual_cameras() {
        println!("MFCreateVirtualCamera: {}", create_fn().is_some());
        assert_eq!(&DLL[..2], b"MZ");
    }
}

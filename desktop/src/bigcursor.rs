//! A bigger mouse pointer while the phone steers it through the air, where the eye loses it easily.
//!
//! Uses the size setting of Windows (Settings > Accessibility > Mouse pointer) without storing it.
//! The size before is kept in a small file, so even after a crash the next start puts it back.

use std::path::PathBuf;
use std::sync::Mutex;

/// Not in the Windows headers: what the slider in Settings calls, size 32 to 256 as the pointer.
const SPI_SETCURSORSIZE: u32 = 0x2029;

static BEFORE: Mutex<Option<u32>> = Mutex::new(None);

fn note() -> PathBuf {
    let base = std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or_else(|| ".".into());
    base.join("PairUp").join("cursor-size.txt")
}

/// The size the user chose in Windows.
fn chosen() -> u32 {
    use windows_sys::Win32::System::Registry::*;
    let w = |s: &str| s.encode_utf16().chain([0]).collect::<Vec<u16>>();
    let (mut v, mut n) = (0u32, 4u32);
    let rc = unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            w("Control Panel\\Cursors").as_ptr(),
            w("CursorBaseSize").as_ptr(),
            RRF_RT_REG_DWORD,
            std::ptr::null_mut(),
            &mut v as *mut u32 as *mut _,
            &mut n,
        )
    };
    if rc == 0 && (32..=256).contains(&v) { v } else { 32 }
}

fn apply(size: u32) -> bool {
    if crate::input::test_log(|| format!("cursor {size}")) {
        return true;
    }
    use windows_sys::Win32::UI::WindowsAndMessaging::SystemParametersInfoW;
    unsafe { SystemParametersInfoW(SPI_SETCURSORSIZE, 0, size as usize as *mut _, 0) != 0 }
}

fn bigger(size: u32) -> u32 {
    (size + size / 2).min(256)
}

pub fn set(big: bool) {
    let mut before = BEFORE.lock().unwrap_or_else(|e| e.into_inner());
    if big == before.is_some() {
        return;
    }
    if big {
        let size = chosen();
        let _ = std::fs::write(note(), size.to_string());
        if apply(bigger(size)) {
            *before = Some(size);
        }
    } else if let Some(size) = before.take() {
        apply(size);
        let _ = std::fs::remove_file(note());
    }
}

/// At the start: the last run ended while the pointer was big.
pub fn repair() {
    if let Some(size) = std::fs::read_to_string(note()).ok().and_then(|s| s.trim().parse::<u32>().ok()) {
        apply(size.clamp(32, 256));
        let _ = std::fs::remove_file(note());
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn a_little_bigger() {
        assert_eq!((super::bigger(32), super::bigger(48), super::bigger(250)), (48, 72, 256));
        assert!((32..=256).contains(&super::chosen()));
    }

    /// Setting the size it already has changes nothing on the screen, but shows the call works.
    #[test]
    fn windows_takes_the_call() {
        assert!(super::apply(super::chosen()));
    }
}

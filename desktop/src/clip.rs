//! Windows clipboard text, read/written on request and watched for history.

use std::collections::VecDeque;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Mutex, OnceLock};
use windows_sys::Win32::Foundation::{GlobalFree, HANDLE};
use windows_sys::Win32::System::DataExchange::*;
use windows_sys::Win32::System::Memory::*;

const CF_UNICODETEXT: u32 = 13;
const MAX_HISTORY: usize = 25;
const MAX_ITEM_BYTES: usize = 64 * 1024;

static HISTORY: OnceLock<Mutex<VecDeque<String>>> = OnceLock::new();
static LAST_SEQ: AtomicU32 = AtomicU32::new(0);
static WRITING: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

fn history_lock() -> &'static Mutex<VecDeque<String>> {
    HISTORY.get_or_init(|| Mutex::new(VecDeque::with_capacity(MAX_HISTORY)))
}

fn record(text: &str) {
    if text.is_empty() {
        return;
    }
    let clipped = if text.len() > MAX_ITEM_BYTES {
        let mut end = MAX_ITEM_BYTES;
        while end > 0 && !text.is_char_boundary(end) {
            end -= 1;
        }
        text[..end].to_string()
    } else {
        text.to_string()
    };
    let mut h = history_lock().lock().unwrap();
    h.retain(|x| x != &clipped);
    h.push_front(clipped);
    while h.len() > MAX_HISTORY {
        h.pop_back();
    }
}

/// Checks if the Windows clipboard sequence changed and records the latest text.
pub fn poll_now() {
    if WRITING.load(Ordering::Acquire) {
        return;
    }
    let seq = unsafe { GetClipboardSequenceNumber() };
    if seq != 0 && seq != LAST_SEQ.swap(seq, Ordering::AcqRel) {
        if let Some(t) = get() {
            if !WRITING.load(Ordering::Acquire) {
                record(&t);
            }
        }
    }
}

/// Starts a lightweight background watcher that records copied text into history.
pub fn start_watcher() {
    let _ = std::thread::Builder::new().name("clip-watch".into()).spawn(|| {
        poll_now();
        loop {
            std::thread::sleep(std::time::Duration::from_millis(800));
            poll_now();
        }
    });
}

/// Encodes history as `[count u16, (len u32, utf8 bytes)...]`.
pub fn history_encoded() -> Vec<u8> {
    poll_now();
    let h = history_lock().lock().unwrap();
    let count = h.len().min(u16::MAX as usize);
    let mut out = Vec::with_capacity(2 + count * 32);
    out.extend_from_slice(&(count as u16).to_le_bytes());
    for item in h.iter().take(count) {
        let b = item.as_bytes();
        out.extend_from_slice(&(b.len() as u32).to_le_bytes());
        out.extend_from_slice(b);
    }
    out
}

/// The clipboard can be busy for a moment (another app has it open); retry briefly.
fn open() -> bool {
    let hwnd = crate::ui_hwnd() as _;
    for _ in 0..20 {
        if unsafe { OpenClipboard(hwnd) } != 0 {
            return true;
        }
        std::thread::sleep(std::time::Duration::from_millis(25));
    }
    false
}

pub fn get() -> Option<String> {
    if !open() {
        return None;
    }
    let out = unsafe {
        let h = GetClipboardData(CF_UNICODETEXT);
        if h.is_null() {
            None
        } else {
            let p = GlobalLock(h as _) as *const u16;
            if p.is_null() {
                None
            } else {
                let max_u16 = GlobalSize(h as _) / 2;
                let mut n = 0;
                while n < max_u16 && *p.add(n) != 0 {
                    n += 1;
                }
                let s = String::from_utf16_lossy(std::slice::from_raw_parts(p, n));
                GlobalUnlock(h as _);
                Some(s)
            }
        }
    };
    unsafe { CloseClipboard() };
    out
}

pub fn set(text: &str) {
    record(text);
    write_raw(text);
}

/// Writes sensitive text (such as a one-time code) to the clipboard without keeping it in history.
pub fn set_secret(text: &str) {
    write_raw(text);
}

fn write_raw(text: &str) {
    let wide: Vec<u16> = text.encode_utf16().chain(std::iter::once(0)).collect();
    if !open() {
        return;
    }
    WRITING.store(true, Ordering::Release);
    unsafe {
        EmptyClipboard();
        let h = GlobalAlloc(GMEM_MOVEABLE, wide.len() * 2);
        if !h.is_null() {
            let p = GlobalLock(h) as *mut u16;
            if !p.is_null() {
                std::ptr::copy_nonoverlapping(wide.as_ptr(), p, wide.len());
                GlobalUnlock(h);
                if SetClipboardData(CF_UNICODETEXT, h as HANDLE).is_null() {
                    GlobalFree(h);
                }
            } else {
                GlobalFree(h);
            }
        }
        CloseClipboard();
    }
    LAST_SEQ.store(unsafe { GetClipboardSequenceNumber() }, Ordering::Release);
    WRITING.store(false, Ordering::Release);
}

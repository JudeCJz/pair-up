//! The newest webcam picture, passed from PC Remote (writer) to the camera DLL inside the Windows
//! camera service (reader) through shared memory. This file is compiled into both.
//!
//! Layout: 64-byte header `magic u64, seq u64, tick u64`, then two NV12 pictures. The writer
//! fills the slot not in use, then raises `seq`; `seq % 2` is the slot to read.
#![allow(dead_code)]

use core::ffi::c_void;
use std::sync::atomic::{AtomicU64, Ordering};

pub const W: usize = 1280;
pub const H: usize = 720;
pub const FRAME: usize = W * H * 3 / 2;
const HEADER: usize = 64;
const TOTAL: usize = HEADER + FRAME * 2;
const MAGIC: u64 = 0x3130_4D41_4352_4350; // "PCRCAM01"
/// COM class of the camera source in PCRemoteCam.dll.
pub const CLSID: u128 = 0x5d1f6b0e_7c42_4c1b_9a55_2e6f0c8d7a31;
pub const CLSID_TEXT: &str = "{5D1F6B0E-7C42-4C1B-9A55-2E6F0C8D7A31}";

const NAMES: [&str; 2] = ["Global\\PCRemoteWebcam", "Local\\PCRemoteWebcam"];
/// Full access for the system and administrators; the camera service may only read.
const SDDL: &str = "D:P(A;;GA;;;SY)(A;;GA;;;BA)(A;;GA;;;OW)(A;;GR;;;LS)";

const PAGE_READWRITE: u32 = 4;
const FILE_MAP_WRITE: u32 = 2;
const FILE_MAP_READ: u32 = 4;
const ERROR_ALREADY_EXISTS: u32 = 183;

#[repr(C)]
struct SecurityAttributes {
    len: u32,
    descriptor: *mut c_void,
    inherit: i32,
}

#[link(name = "kernel32")]
unsafe extern "system" {
    fn CreateFileMappingW(file: *mut c_void, sa: *const SecurityAttributes, protect: u32, hi: u32, lo: u32, name: *const u16) -> *mut c_void;
    fn OpenFileMappingW(access: u32, inherit: i32, name: *const u16) -> *mut c_void;
    fn MapViewOfFile(h: *mut c_void, access: u32, hi: u32, lo: u32, bytes: usize) -> *mut c_void;
    fn UnmapViewOfFile(p: *const c_void) -> i32;
    fn CloseHandle(h: *mut c_void) -> i32;
    fn GetLastError() -> u32;
    fn GetTickCount64() -> u64;
    fn LocalFree(p: *mut c_void) -> *mut c_void;
}

#[link(name = "advapi32")]
unsafe extern "system" {
    fn ConvertStringSecurityDescriptorToSecurityDescriptorW(s: *const u16, rev: u32, out: *mut *mut c_void, size: *mut u32) -> i32;
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(Some(0)).collect()
}

struct Map {
    handle: *mut c_void,
    base: *mut u8,
}

// The mapping isn't tied to a thread.
unsafe impl Send for Map {}

impl Drop for Map {
    fn drop(&mut self) {
        unsafe {
            UnmapViewOfFile(self.base as *const _);
            CloseHandle(self.handle);
        }
    }
}

impl Map {
    fn view(handle: *mut c_void, access: u32) -> Option<Map> {
        if handle.is_null() {
            return None;
        }
        let base = unsafe { MapViewOfFile(handle, access, 0, 0, TOTAL) } as *mut u8;
        if base.is_null() {
            unsafe { CloseHandle(handle) };
            return None;
        }
        Some(Map { handle, base })
    }

    fn word(&self, i: usize) -> &AtomicU64 {
        unsafe { &*(self.base as *const AtomicU64).add(i) }
    }

    fn slot(&self, seq: u64) -> *mut u8 {
        unsafe { self.base.add(HEADER + (seq % 2) as usize * FRAME) }
    }
}

pub struct Writer {
    map: Map,
    /// Visible to other sessions, so the camera service can reach it (needs administrator).
    pub global: bool,
}

impl Writer {
    pub fn create() -> Option<Writer> {
        let mut sd: *mut c_void = core::ptr::null_mut();
        if unsafe { ConvertStringSecurityDescriptorToSecurityDescriptorW(wide(SDDL).as_ptr(), 1, &mut sd, core::ptr::null_mut()) } == 0 {
            return None;
        }
        let sa = SecurityAttributes { len: core::mem::size_of::<SecurityAttributes>() as u32, descriptor: sd, inherit: 0 };
        let mut out = None;
        for (i, name) in NAMES.iter().enumerate() {
            let (h, err) = unsafe {
                let h = CreateFileMappingW(-1isize as *mut c_void, &sa, PAGE_READWRITE, 0, TOTAL as u32, wide(name).as_ptr());
                (h, GetLastError())
            };
            // Somebody else's memory under our name (or a second webcam): don't write into it.
            if !h.is_null() && err == ERROR_ALREADY_EXISTS {
                unsafe { CloseHandle(h) };
                break;
            }
            if let Some(map) = Map::view(h, FILE_MAP_WRITE | FILE_MAP_READ) {
                out = Some(Writer { map, global: i == 0 });
                break;
            }
        }
        unsafe { LocalFree(sd) };
        if let Some(w) = &out {
            w.map.word(0).store(MAGIC, Ordering::Release);
        }
        out
    }

    /// Lets `fill` write the next NV12 picture, then makes it the current one.
    pub fn write(&mut self, fill: impl FnOnce(&mut [u8])) {
        let next = self.map.word(1).load(Ordering::Relaxed) + 1;
        fill(unsafe { core::slice::from_raw_parts_mut(self.map.slot(next), FRAME) });
        self.map.word(2).store(unsafe { GetTickCount64() }, Ordering::Relaxed);
        self.map.word(1).store(next, Ordering::Release);
    }
}

pub struct Reader(Map);

impl Reader {
    pub fn open() -> Option<Reader> {
        NAMES.iter().find_map(|n| {
            let m = Map::view(unsafe { OpenFileMappingW(FILE_MAP_READ, 0, wide(n).as_ptr()) }, FILE_MAP_READ)?;
            (m.word(0).load(Ordering::Acquire) == MAGIC).then_some(Reader(m))
        })
    }

    /// Number of the newest picture (0 = none yet).
    pub fn seq(&self) -> u64 {
        self.0.word(1).load(Ordering::Acquire)
    }

    /// Milliseconds since the last picture.
    pub fn age(&self) -> u64 {
        unsafe { GetTickCount64() }.saturating_sub(self.0.word(2).load(Ordering::Relaxed))
    }

    /// Copies the newest picture and returns its number.
    pub fn read(&self, out: &mut [u8]) -> u64 {
        loop {
            let s = self.seq();
            unsafe { core::ptr::copy_nonoverlapping(self.0.slot(s), out.as_mut_ptr(), out.len().min(FRAME)) };
            // Two newer pictures while copying: the writer was in our slot. Take the newer one.
            if self.seq() < s + 2 {
                return s;
            }
        }
    }
}

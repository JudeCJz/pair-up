//! Shared constants and fixed-size binary messages between `PairUpCredProv.dll`
//! (loaded inside LogonUI on the Winlogon desktop) and the `PairUpUnlock` service
//! named-pipe server (`\\.\pipe\PairUpCredProv`).

pub const CLSID_TEXT: &str = "{9D4F7A21-6E8B-4C3A-B2D1-7A9C3E5F1B04}";
pub const PROVIDER_NAME: &str = "Pair Up Fingerprint Unlock";
pub const PIPE_NAME: &str = r"\\.\pipe\PairUpCredProv";

pub const CP_MAGIC: u32 = 0x5055_4350; // "PUCP"

/// Request kinds from Credential Provider -> PairUpUnlock service.
pub const REQ_STATUS: u8 = 1;
pub const REQ_START_CHALLENGE: u8 = 2;
pub const REQ_POLL_CHALLENGE: u8 = 3;
pub const REQ_CANCEL_CHALLENGE: u8 = 4;

/// Reply status codes from PairUpUnlock service -> Credential Provider.
pub const ST_READY: u8 = 0;
pub const ST_WAITING: u8 = 1;
pub const ST_VERIFIED: u8 = 2;
pub const ST_CANCELLED: u8 = 3;
pub const ST_FAILED: u8 = 4;
pub const ST_NOT_ENROLLED: u8 = 5;
pub const ST_NOT_RUNNING: u8 = 6;

pub const MAX_TEXT_BYTES: usize = 256;

#[repr(C)]
#[derive(Clone, Copy)]
pub struct CpRequest {
    pub magic: u32,
    pub kind: u8,
    pub _pad: [u8; 3],
    pub session_id: u64,
}

impl CpRequest {
    pub fn new(kind: u8, session_id: u64) -> Self {
        Self { magic: CP_MAGIC, kind, _pad: [0; 3], session_id }
    }

    pub fn to_bytes(&self) -> [u8; std::mem::size_of::<Self>()] {
        let mut out = [0u8; std::mem::size_of::<Self>()];
        unsafe {
            std::ptr::copy_nonoverlapping(self as *const Self as *const u8, out.as_mut_ptr(), out.len());
        }
        out
    }

    pub fn from_bytes(b: &[u8]) -> Option<Self> {
        if b.len() != std::mem::size_of::<Self>() {
            return None;
        }
        let mut r = Self::new(0, 0);
        unsafe {
            std::ptr::copy_nonoverlapping(b.as_ptr(), &mut r as *mut Self as *mut u8, b.len());
        }
        (r.magic == CP_MAGIC).then_some(r)
    }
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct CpReply {
    pub magic: u32,
    pub status: u8,
    pub _pad: [u8; 3],
    pub session_id: u64,
    pub user_len: u16,
    pub secret_len: u16,
    pub user: [u8; MAX_TEXT_BYTES],
    pub secret: [u8; MAX_TEXT_BYTES],
}

impl CpReply {
    pub fn empty(status: u8) -> Self {
        Self {
            magic: CP_MAGIC,
            status,
            _pad: [0; 3],
            session_id: 0,
            user_len: 0,
            secret_len: 0,
            user: [0; MAX_TEXT_BYTES],
            secret: [0; MAX_TEXT_BYTES],
        }
    }

    pub fn wipe_secret(&mut self) {
        for b in &mut self.secret {
            unsafe { std::ptr::write_volatile(b, 0) };
        }
        self.secret_len = 0;
        std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
    }

    pub fn to_bytes(&self) -> [u8; std::mem::size_of::<Self>()] {
        let mut out = [0u8; std::mem::size_of::<Self>()];
        unsafe {
            std::ptr::copy_nonoverlapping(self as *const Self as *const u8, out.as_mut_ptr(), out.len());
        }
        out
    }

    pub fn from_bytes(b: &[u8]) -> Option<Self> {
        if b.len() != std::mem::size_of::<Self>() {
            return None;
        }
        let mut r = Self::empty(ST_FAILED);
        unsafe {
            std::ptr::copy_nonoverlapping(b.as_ptr(), &mut r as *mut Self as *mut u8, b.len());
        }
        (r.magic == CP_MAGIC && r.user_len as usize <= MAX_TEXT_BYTES && r.secret_len as usize <= MAX_TEXT_BYTES).then_some(r)
    }
}

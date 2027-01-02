//! Host-side support for the Windows Credential Provider DLL (`PairUpCredProv.dll`):
//! - Registers/unregisters the COM class under HKLM Credential Providers.
//! - Runs the `\\.\pipe\PairUpCredProv` named-pipe server inside `PairUpUnlock` / server
//!   process so the lock-screen tile can start and poll one-time biometric challenges.

#[path = "../credprov/src/proto.rs"]
pub mod proto;

use crate::unlock_key::{self, ChallengeState};
use std::path::PathBuf;
use windows_sys::Win32::Foundation::{CloseHandle, HANDLE, INVALID_HANDLE_VALUE};
use windows_sys::Win32::Security::Authorization::{
    ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1,
};
use windows_sys::Win32::Security::{PSECURITY_DESCRIPTOR, SECURITY_ATTRIBUTES};
use windows_sys::Win32::Storage::FileSystem::{FlushFileBuffers, ReadFile, WriteFile, PIPE_ACCESS_DUPLEX};
use windows_sys::Win32::System::Pipes::{
    ConnectNamedPipe, CreateNamedPipeW, DisconnectNamedPipe, PIPE_READMODE_MESSAGE, PIPE_TYPE_MESSAGE,
    PIPE_WAIT,
};
use windows_sys::Win32::System::Registry::{
    RegDeleteTreeW, RegSetKeyValueW, HKEY_LOCAL_MACHINE, REG_SZ,
};

const DLL_NAME: &str = "PairUpCredProv.dll";
/// SYSTEM: full access. LogonUI / Administrators: read/write data (no extra pipe instances).
const PIPE_SDDL: &str = "D:(A;;GA;;;SY)(A;;GA;;;BA)(A;;0x12018b;;;IU)";

fn w(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

pub fn dll_path() -> Option<PathBuf> {
    crate::unlock::installed_exe().map(|e| e.with_file_name(DLL_NAME))
}

fn clsid_key() -> String {
    format!("SOFTWARE\\Classes\\CLSID\\{}", proto::CLSID_TEXT)
}

fn provider_key() -> String {
    format!(
        "SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Authentication\\Credential Providers\\{}",
        proto::CLSID_TEXT
    )
}

/// Registers `PairUpCredProv.dll` in HKLM (must be run elevated).
pub fn register(dll: &std::path::Path) -> bool {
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
    let inproc = format!("{}\\InprocServer32", clsid_key());
    let text = dll.display().to_string();
    set(&clsid_key(), None, proto::PROVIDER_NAME)
        && set(&inproc, None, &text)
        && set(&inproc, Some("ThreadingModel"), "Apartment")
        && set(&provider_key(), None, proto::PROVIDER_NAME)
}

/// Removes `PairUpCredProv.dll` registration from HKLM (must be run elevated).
pub fn unregister() {
    unsafe {
        RegDeleteTreeW(HKEY_LOCAL_MACHINE, w(&provider_key()).as_ptr());
        RegDeleteTreeW(HKEY_LOCAL_MACHINE, w(&clsid_key()).as_ptr());
    }
}

fn create_pipe_instance() -> HANDLE {
    unsafe {
        let mut sd: PSECURITY_DESCRIPTOR = std::ptr::null_mut();
        if ConvertStringSecurityDescriptorToSecurityDescriptorW(
            w(PIPE_SDDL).as_ptr(),
            SDDL_REVISION_1,
            &mut sd,
            std::ptr::null_mut(),
        ) == 0
        {
            return INVALID_HANDLE_VALUE;
        }
        let sa = SECURITY_ATTRIBUTES {
            nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: sd,
            bInheritHandle: 0,
        };
        let h = CreateNamedPipeW(
            w(proto::PIPE_NAME).as_ptr(),
            PIPE_ACCESS_DUPLEX,
            PIPE_TYPE_MESSAGE | PIPE_READMODE_MESSAGE | PIPE_WAIT,
            4,
            std::mem::size_of::<proto::CpReply>() as u32,
            std::mem::size_of::<proto::CpRequest>() as u32,
            0,
            &sa,
        );
        windows_sys::Win32::Foundation::LocalFree(sd);
        h
    }
}

/// Handles one Credential Provider pipe request and returns its reply.
fn handle_request(
    req: &proto::CpRequest,
    dispatch_challenge: &(dyn Fn(u64, u64, [u8; unlock_key::CHALLENGE_NONCE_LEN]) -> bool + Send + Sync),
) -> proto::CpReply {
    match req.kind {
        proto::REQ_STATUS => {
            if unlock_key::primary_enrolled_token().is_some() && crate::unlock::post_boot_ready() {
                proto::CpReply::empty(proto::ST_READY)
            } else {
                proto::CpReply::empty(proto::ST_NOT_ENROLLED)
            }
        }
        proto::REQ_START_CHALLENGE => {
            let Some(token) = unlock_key::primary_enrolled_token() else {
                return proto::CpReply::empty(proto::ST_NOT_ENROLLED);
            };
            if crate::unlock::rate_limited(token) {
                return proto::CpReply::empty(proto::ST_FAILED);
            }
            let ch = unlock_key::create_challenge(token);
            if !dispatch_challenge(token, ch.session_id, ch.nonce) {
                return proto::CpReply::empty(proto::ST_FAILED);
            }
            let mut reply = proto::CpReply::empty(proto::ST_WAITING);
            reply.session_id = ch.session_id;
            reply
        }
        proto::REQ_POLL_CHALLENGE => {
            let st = match unlock_key::challenge_state(req.session_id) {
                ChallengeState::Waiting => proto::ST_WAITING,
                ChallengeState::Verified => proto::ST_VERIFIED,
                ChallengeState::Cancelled => proto::ST_CANCELLED,
                ChallengeState::Failed => proto::ST_FAILED,
            };
            let mut reply = proto::CpReply::empty(st);
            reply.session_id = req.session_id;
            reply
        }
        proto::REQ_CANCEL_CHALLENGE => proto::CpReply::empty(proto::ST_CANCELLED),
        _ => proto::CpReply::empty(proto::ST_FAILED),
    }
}

/// Runs the `\\.\pipe\PairUpCredProv` server loop on a background thread.
pub fn spawn_pipe_server(
    dispatch_challenge: impl Fn(u64, u64, [u8; unlock_key::CHALLENGE_NONCE_LEN]) -> bool + Send + Sync + 'static,
) {
    let _ = std::thread::Builder::new()
        .name("credprov-pipe".into())
        .spawn(move || loop {
            let h = create_pipe_instance();
            if h == INVALID_HANDLE_VALUE {
                std::thread::sleep(std::time::Duration::from_millis(500));
                continue;
            }
            let connected = unsafe { ConnectNamedPipe(h, std::ptr::null_mut()) } != 0;
            if connected {
                let mut rx = [0u8; std::mem::size_of::<proto::CpRequest>()];
                let mut read = 0u32;
                let ok = unsafe { ReadFile(h, rx.as_mut_ptr(), rx.len() as u32, &mut read, std::ptr::null_mut()) } != 0;
                if ok && read as usize == rx.len() {
                    let reply = proto::CpRequest::from_bytes(&rx)
                        .map(|r| handle_request(&r, &dispatch_challenge))
                        .unwrap_or_else(|| proto::CpReply::empty(proto::ST_FAILED));
                    let tx = reply.to_bytes();
                    let mut written = 0u32;
                    unsafe {
                        WriteFile(h, tx.as_ptr(), tx.len() as u32, &mut written, std::ptr::null_mut());
                        FlushFileBuffers(h);
                    }
                }
            }
            unsafe {
                DisconnectNamedPipe(h);
                CloseHandle(h);
            }
        });
}

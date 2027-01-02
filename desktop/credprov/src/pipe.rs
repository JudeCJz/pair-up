//! Named-pipe client used by `PairUpCredProv.dll` inside LogonUI.

use crate::proto::{CpReply, CpRequest, PIPE_NAME, ST_FAILED, ST_NOT_RUNNING};
use windows_sys::Win32::Foundation::{CloseHandle, GENERIC_READ, GENERIC_WRITE, HANDLE, INVALID_HANDLE_VALUE};
use windows_sys::Win32::Storage::FileSystem::{
    CreateFileW, ReadFile, WriteFile, OPEN_EXISTING, SECURITY_IDENTIFICATION, SECURITY_SQOS_PRESENT,
};
use windows_sys::Win32::System::Pipes::WaitNamedPipeW;

struct Pipe(HANDLE);
impl Drop for Pipe {
    fn drop(&mut self) {
        unsafe { CloseHandle(self.0) };
    }
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

pub fn call(req: &CpRequest) -> CpReply {
    let name = wide(PIPE_NAME);
    let mut h = INVALID_HANDLE_VALUE;
    for _ in 0..2 {
        let flags = SECURITY_SQOS_PRESENT | SECURITY_IDENTIFICATION;
        h = unsafe {
            CreateFileW(
                name.as_ptr(),
                GENERIC_READ | GENERIC_WRITE,
                0,
                std::ptr::null(),
                OPEN_EXISTING,
                flags,
                std::ptr::null_mut(),
            )
        };
        if h != INVALID_HANDLE_VALUE {
            break;
        }
        unsafe { WaitNamedPipeW(name.as_ptr(), 500) };
    }
    if h == INVALID_HANDLE_VALUE {
        return CpReply::empty(ST_NOT_RUNNING);
    }
    let pipe = Pipe(h);
    let tx = req.to_bytes();
    let mut written = 0u32;
    let ok = unsafe { WriteFile(pipe.0, tx.as_ptr(), tx.len() as u32, &mut written, std::ptr::null_mut()) };
    if ok == 0 || written as usize != tx.len() {
        return CpReply::empty(ST_FAILED);
    }
    let mut rx = [0u8; std::mem::size_of::<CpReply>()];
    let mut read = 0u32;
    let ok = unsafe { ReadFile(pipe.0, rx.as_mut_ptr(), rx.len() as u32, &mut read, std::ptr::null_mut()) };
    if ok == 0 || read as usize != rx.len() {
        return CpReply::empty(ST_FAILED);
    }
    CpReply::from_bytes(&rx).unwrap_or_else(|| CpReply::empty(ST_FAILED))
}

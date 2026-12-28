//! Windows DPAPI helpers for encrypting local secrets (device keys, API bearer token).
//! User secrets use `CRYPTPROTECT_UI_FORBIDDEN`; read-only pre-sign-in public/session keys
//! use `CRYPTPROTECT_UI_FORBIDDEN | CRYPTPROTECT_LOCAL_MACHINE` so the isolated sign-in
//! receiver can verify paired devices before a user logs in.

use windows_sys::Win32::Foundation::LocalFree;
use windows_sys::Win32::Security::Cryptography::{
    CryptProtectData, CryptUnprotectData, CRYPTPROTECT_LOCAL_MACHINE, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
};

pub const PREFIX_USER: &str = "dpapi:";
pub const PREFIX_MACHINE: &str = "dpapi_m:";

pub fn protect(plain: &[u8], local_machine: bool) -> Option<Vec<u8>> {
    if plain.is_empty() {
        return Some(Vec::new());
    }
    let mut input = CRYPT_INTEGER_BLOB {
        cbData: plain.len() as u32,
        pbData: plain.as_ptr() as *mut u8,
    };
    let mut output = CRYPT_INTEGER_BLOB {
        cbData: 0,
        pbData: std::ptr::null_mut(),
    };
    let mut flags = CRYPTPROTECT_UI_FORBIDDEN;
    if local_machine {
        flags |= CRYPTPROTECT_LOCAL_MACHINE;
    }
    let ok = unsafe {
        CryptProtectData(
            &mut input,
            std::ptr::null(),
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            flags,
            &mut output,
        )
    };
    if ok == 0 || output.pbData.is_null() {
        return None;
    }
    let bytes = unsafe { std::slice::from_raw_parts(output.pbData, output.cbData as usize) }.to_vec();
    unsafe { LocalFree(output.pbData as _) };
    Some(bytes)
}

pub fn unprotect(cipher: &[u8]) -> Option<Vec<u8>> {
    if cipher.is_empty() {
        return None;
    }
    let mut input = CRYPT_INTEGER_BLOB {
        cbData: cipher.len() as u32,
        pbData: cipher.as_ptr() as *mut u8,
    };
    let mut output = CRYPT_INTEGER_BLOB {
        cbData: 0,
        pbData: std::ptr::null_mut(),
    };
    let ok = unsafe {
        CryptUnprotectData(
            &mut input,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut output,
        )
    };
    if ok == 0 || output.pbData.is_null() {
        return None;
    }
    let bytes = unsafe { std::slice::from_raw_parts(output.pbData, output.cbData as usize) }.to_vec();
    unsafe {
        crate::unlock::wipe(std::slice::from_raw_parts_mut(output.pbData, output.cbData as usize));
        LocalFree(output.pbData as _);
    }
    Some(bytes)
}

pub fn protect_hex(plain: &[u8], local_machine: bool) -> Option<String> {
    let blob = protect(plain, local_machine)?;
    let prefix = if local_machine { PREFIX_MACHINE } else { PREFIX_USER };
    Some(format!("{prefix}{}", crate::crypto::hex(&blob)))
}

pub fn unprotect_hex(encoded: &str) -> Option<Vec<u8>> {
    let hex_part = encoded
        .strip_prefix(PREFIX_USER)
        .or_else(|| encoded.strip_prefix(PREFIX_MACHINE))?;
    let blob = decode_hex(hex_part)?;
    unprotect(&blob)
}

fn decode_hex(s: &str) -> Option<Vec<u8>> {
    let b = s.as_bytes();
    if b.len() % 2 != 0 {
        return None;
    }
    let mut out = Vec::with_capacity(b.len() / 2);
    for pair in b.chunks_exact(2) {
        let hi = (pair[0] as char).to_digit(16)? as u8;
        let lo = (pair[1] as char).to_digit(16)? as u8;
        out.push((hi << 4) | lo);
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dpapi_roundtrip_user_and_machine() {
        let secret = b"0123456789abcdef0123456789abcdef";
        let enc_user = protect_hex(secret, false).expect("DPAPI user protect");
        assert!(enc_user.starts_with(PREFIX_USER));
        assert_eq!(unprotect_hex(&enc_user).as_deref(), Some(secret.as_slice()));

        let enc_machine = protect_hex(secret, true).expect("DPAPI machine protect");
        assert!(enc_machine.starts_with(PREFIX_MACHINE));
        assert_eq!(unprotect_hex(&enc_machine).as_deref(), Some(secret.as_slice()));
    }
}

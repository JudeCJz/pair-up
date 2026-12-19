//! Settings and paired phones, stored as plain text in %APPDATA%\PCRemote\config.txt.
//! Each phone line holds its id and its 256-bit encryption key (the file is only readable by
//! this Windows user).

use std::path::PathBuf;
use windows_sys::Win32::Security::Cryptography::{BCryptGenRandom, BCRYPT_USE_SYSTEM_PREFERRED_RNG};

#[derive(Clone)]
pub struct Device {
    /// Public device id (sent in every packet header).
    pub token: u64,
    /// AES-256 key agreed at pairing.
    pub key: [u8; 32],
    pub name: String,
}

pub struct Config {
    pub pin: String,
    pub power_allowed: bool,
    /// Phones may list and download files from this PC.
    pub files_allowed: bool,
    /// Phones may take a photo with this PC's camera (v1.4).
    pub camera_allowed: bool,
    pub devices: Vec<Device>,
    /// True only the very first time the app runs (used for the welcome message).
    pub first_run: bool,
}

pub fn random_bytes(buf: &mut [u8]) {
    unsafe {
        BCryptGenRandom(std::ptr::null_mut(), buf.as_mut_ptr(), buf.len() as u32, BCRYPT_USE_SYSTEM_PREFERRED_RNG);
    }
}

pub fn random_u64() -> u64 {
    let mut b = [0u8; 8];
    loop {
        random_bytes(&mut b);
        let v = u64::from_le_bytes(b);
        if v != 0 {
            return v;
        }
    }
}

pub fn new_pin() -> String {
    format!("{:04}", random_u64() % 10_000)
}

/// One-time code for QR pairing: 16 characters, no look-alikes.
pub fn new_qr_code() -> String {
    const A: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    let mut b = [0u8; 16];
    random_bytes(&mut b);
    b.iter().map(|x| A[(*x as usize) % A.len()] as char).collect()
}

fn path() -> PathBuf {
    let base = std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or_else(|| PathBuf::from("."));
    base.join("PCRemote").join("config.txt")
}

impl Config {
    pub fn load() -> Config {
        let mut cfg = Config {
            pin: String::new(),
            power_allowed: true,
            files_allowed: true,
            camera_allowed: true,
            devices: Vec::new(),
            first_run: false,
        };
        match std::fs::read_to_string(path()) {
            Ok(text) => {
                for line in text.lines() {
                    let Some((k, v)) = line.split_once('=') else { continue };
                    match k.trim() {
                        "pin" if v.len() == 4 && v.bytes().all(|c| c.is_ascii_digit()) => cfg.pin = v.to_string(),
                        "power" => cfg.power_allowed = v.trim() == "1",
                        "files" => cfg.files_allowed = v.trim() == "1",
                        "camera" => cfg.camera_allowed = v.trim() == "1",
                        // device=<id hex>|<key hex>|<name>. Lines from v1 (no key) are dropped:
                        // those phones simply pair again.
                        "device" => {
                            let mut parts = v.splitn(3, '|');
                            let (Some(id), Some(key), Some(name)) = (parts.next(), parts.next(), parts.next()) else { continue };
                            if let (Ok(token), Some(key)) = (u64::from_str_radix(id, 16), crate::crypto::unhex32(key)) {
                                cfg.devices.push(Device { token, key, name: name.to_string() });
                            }
                        }
                        _ => {}
                    }
                }
            }
            Err(_) => cfg.first_run = true,
        }
        if cfg.pin.is_empty() {
            cfg.pin = new_pin();
            cfg.save();
        }
        cfg
    }

    pub fn save(&self) {
        let mut out = format!(
            "pin={}\npower={}\nfiles={}\ncamera={}\n",
            self.pin,
            self.power_allowed as u8,
            self.files_allowed as u8,
            self.camera_allowed as u8
        );
        for d in &self.devices {
            let name: String = d.name.chars().filter(|c| !c.is_control() && *c != '|').collect();
            out.push_str(&format!("device={:016x}|{}|{}\n", d.token, crate::crypto::hex(&d.key), name));
        }
        let p = path();
        if let Some(dir) = p.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        let _ = std::fs::write(p, out);
    }

    pub fn device(&self, token: u64) -> Option<&Device> {
        self.devices.iter().find(|d| d.token == token)
    }
}

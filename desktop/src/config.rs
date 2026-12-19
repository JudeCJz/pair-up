//! Settings and paired phones, stored as plain text in %APPDATA%\PCRemote\config.txt.

use std::path::PathBuf;
use windows_sys::Win32::Security::Cryptography::{BCryptGenRandom, BCRYPT_USE_SYSTEM_PREFERRED_RNG};

#[derive(Clone)]
pub struct Device {
    pub token: u64,
    pub name: String,
}

pub struct Config {
    pub pin: String,
    pub power_allowed: bool,
    pub devices: Vec<Device>,
    /// True only the very first time the app runs (used for the welcome message).
    pub first_run: bool,
}

pub fn random_bytes(buf: &mut [u8]) {
    unsafe {
        BCryptGenRandom(
            std::ptr::null_mut(),
            buf.as_mut_ptr(),
            buf.len() as u32,
            BCRYPT_USE_SYSTEM_PREFERRED_RNG,
        );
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

fn path() -> PathBuf {
    let base = std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or_else(|| PathBuf::from("."));
    base.join("PCRemote").join("config.txt")
}

impl Config {
    pub fn load() -> Config {
        let mut cfg = Config { pin: String::new(), power_allowed: true, devices: Vec::new(), first_run: false };
        match std::fs::read_to_string(path()) {
            Ok(text) => {
                for line in text.lines() {
                    let Some((k, v)) = line.split_once('=') else { continue };
                    match k.trim() {
                        "pin" if v.len() == 4 && v.bytes().all(|c| c.is_ascii_digit()) => cfg.pin = v.to_string(),
                        "power" => cfg.power_allowed = v.trim() == "1",
                        "device" => {
                            if let Some((tok, name)) = v.split_once('|') {
                                if let Ok(token) = u64::from_str_radix(tok, 16) {
                                    cfg.devices.push(Device { token, name: name.to_string() });
                                }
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
        let mut out = format!("pin={}\npower={}\n", self.pin, if self.power_allowed { 1 } else { 0 });
        for d in &self.devices {
            let name: String = d.name.chars().filter(|c| !c.is_control()).collect();
            out.push_str(&format!("device={:016x}|{}\n", d.token, name));
        }
        let p = path();
        if let Some(dir) = p.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        let _ = std::fs::write(p, out);
    }

    pub fn device_name(&self, token: u64) -> Option<&str> {
        self.devices.iter().find(|d| d.token == token).map(|d| d.name.as_str())
    }
}

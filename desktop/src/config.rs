//! Settings and paired phones, stored as plain text in %APPDATA%\PairUp\config.txt.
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
    /// Phones may listen through the microphone and talk through the speakers (v1.8).
    pub mic_allowed: bool,
    /// What AI tools may do in the chat through MCP: 0 nothing, 1 read, 2 read and send (v1.10).
    pub ai_mode: u8,
    /// Allow control over the internet via the WebSocket relay.
    pub relay_enabled: bool,
    /// Unique 16-char room ID for this PC on the relay.
    pub relay_id: String,
    /// Relay base URL (wss://...).
    pub relay_url: String,
    /// Phone notifications may be shown on this PC.
    pub notify_allowed: bool,
    /// Install new versions from GitHub by itself while no phone is connected.
    pub auto_update: bool,
    pub devices: Vec<Device>,
    /// True only the very first time the app runs (used for the welcome message).
    pub first_run: bool,
    /// Page of the first-start setup that is open; 0 = done (setup.rs).
    pub setup: u8,
    /// Desktop UI color theme preset (0..=4), matching Android's AppThemes.
    pub theme: u8,
    /// Optional custom display name for the paired phone shown in the Hero Card.
    pub phone_name: String,
    pub phone_os: String,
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

/// Normalizes a relay URL: trims whitespace and trailing slashes, and converts
/// `https://` -> `wss://` and `http://` -> `ws://`.
pub fn normalize_relay_url(url: &str) -> String {
    let u = url.trim().trim_end_matches('/');
    if u.len() >= 8 && u[..8].eq_ignore_ascii_case("https://") {
        format!("wss://{}", &u[8..])
    } else if u.len() >= 7 && u[..7].eq_ignore_ascii_case("http://") {
        format!("ws://{}", &u[7..])
    } else {
        u.to_string()
    }
}

/// A copied relay address: one line, a secure address, nothing behind the host name.
pub fn relay_address(copied: &str) -> Option<String> {
    let u = normalize_relay_url(copied);
    let host = u.strip_prefix("wss://")?;
    (host.ends_with(".workers.dev") && host.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '.')).then(|| u.clone())
}

pub fn normalize_device_name(name: &str) -> String {
    name.trim().to_ascii_lowercase()
}

/// %APPDATA%\PairUp, where the settings, the chat and the local API's address live.
pub fn dir() -> PathBuf {
    let base = std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or_else(|| PathBuf::from("."));
    base.join("PairUp")
}

fn path() -> PathBuf {
    dir().join("config.txt")
}

impl Config {
    fn empty() -> Config {
        Config {
            pin: String::new(),
            power_allowed: true,
            files_allowed: true,
            camera_allowed: true,
            mic_allowed: true,
            ai_mode: 0,
            relay_enabled: false,
            relay_id: String::new(),
            relay_url: String::new(),
            notify_allowed: true,
            auto_update: true,
            devices: Vec::new(),
            first_run: false,
            setup: 0,
            theme: 0,
            phone_name: String::new(),
            phone_os: String::new(),
        }
    }

    /// Parses config.txt. Unknown or malformed lines are skipped.
    pub fn parse(text: &str) -> Config {
        let mut cfg = Config::empty();
        for line in text.lines() {
            let Some((k, v)) = line.split_once('=') else { continue };
            match k.trim() {
                "pin" if v.len() == 4 && v.bytes().all(|c| c.is_ascii_digit()) => cfg.pin = v.to_string(),
                "power" => cfg.power_allowed = v.trim() == "1",
                "files" => cfg.files_allowed = v.trim() == "1",
                "camera" => cfg.camera_allowed = v.trim() == "1",
                "mic" => cfg.mic_allowed = v.trim() == "1",
                "ai" => cfg.ai_mode = v.trim().parse::<u8>().unwrap_or(0).min(2),
                "notify" => cfg.notify_allowed = v.trim() == "1",
                "setup" => cfg.setup = v.trim().parse().unwrap_or(0),
                "theme" => cfg.theme = v.trim().parse::<u8>().unwrap_or(0).min(4),
                "phone_name" => cfg.phone_name = v.trim().to_string(),
                "phone_os" => cfg.phone_os = v.trim().to_string(),
                "autoupdate" => cfg.auto_update = v.trim() == "1",
                "relay" => cfg.relay_enabled = v.trim() == "1",
                "relay_id" => cfg.relay_id = v.trim().to_string(),
                "relay_url" => cfg.relay_url = normalize_relay_url(v),
                // device=<id hex>|<dpapi:hex or legacy key hex>|<name>.
                "device" => {
                    let mut parts = v.splitn(3, '|');
                    let (Some(id), Some(key_field), Some(name)) = (parts.next(), parts.next(), parts.next()) else { continue };
                    let Ok(token) = u64::from_str_radix(id, 16) else { continue };
                    let key_opt: Option<[u8; 32]> = if key_field.starts_with(crate::dpapi::PREFIX_USER)
                        || key_field.starts_with(crate::dpapi::PREFIX_MACHINE)
                    {
                        crate::dpapi::unprotect_hex(key_field).and_then(|mut b| {
                            let arr: Option<[u8; 32]> = b.as_slice().try_into().ok();
                            crate::unlock::wipe(&mut b);
                            arr
                        })
                    } else {
                        crate::crypto::unhex32(key_field)
                    };
                    if let Some(key) = key_opt {
                        cfg.devices.push(Device { token, key, name: name.to_string() });
                    }
                }
                _ => {}
            }
        }
        cfg.dedup_devices();
        cfg
    }

    /// Keeps only the latest entry per normalized (trimmed, case-insensitive) device name.
    pub fn dedup_devices(&mut self) -> bool {
        let before = self.devices.len();
        let mut seen = std::collections::HashSet::new();
        let mut kept = Vec::with_capacity(self.devices.len());
        for d in self.devices.drain(..).rev() {
            let key = normalize_device_name(&d.name);
            if seen.insert(key) {
                kept.push(d);
            }
        }
        kept.reverse();
        self.devices = kept;
        self.devices.len() != before
    }

    pub fn load() -> Config {
        let mut had_plaintext = false;
        let mut had_dups = false;
        let mut cfg = match std::fs::read_to_string(path()) {
            Ok(text) => {
                had_plaintext = text.lines().any(|l| {
                    l.strip_prefix("device=")
                        .and_then(|v| v.split('|').nth(1))
                        .is_some_and(|k| !k.starts_with(crate::dpapi::PREFIX_USER) && !k.starts_with(crate::dpapi::PREFIX_MACHINE))
                });
                let line_devices = text.lines().filter(|l| l.starts_with("device=")).count();
                let parsed = Config::parse(&text);
                had_dups = parsed.devices.len() < line_devices;
                parsed
            }
            Err(_) => Config { first_run: true, setup: 1, ..Config::empty() },
        };
        let mut dirty = had_plaintext || had_dups;
        if cfg.relay_id.is_empty() {
            cfg.relay_id = new_qr_code();
            dirty = true;
        }
        if cfg.pin.is_empty() {
            cfg.pin = new_pin();
            dirty = true;
        }
        if dirty {
            cfg.save();
        }
        cfg
    }

    /// Sign-in screen receiver: reads machine-DPAPI-protected pre-sign-in keys (or legacy
    /// user config) across profiles without exposing user secrets. Power actions only if
    /// every user allows them; files, camera, and mic are always off.
    pub fn load_signin(profiles_dir: &std::path::Path) -> Config {
        let mut cfg = Config { files_allowed: false, camera_allowed: false, mic_allowed: false, ..Config::empty() };
        let mut found = false;
        if let Ok(rd) = std::fs::read_dir(profiles_dir) {
            for e in rd.flatten() {
                let dir = e.path().join("AppData").join("Roaming").join("PairUp");
                let p = dir.join("config.txt");
                if let Ok(text) = std::fs::read_to_string(&p) {
                    let one = Config::parse(&text);
                    found = true;
                    cfg.power_allowed &= one.power_allowed;
                    for d in one.devices {
                        if cfg.device(d.token).is_none() {
                            cfg.devices.push(d);
                        }
                    }
                }
                let sp = dir.join("signin_keys.txt");
                if let Ok(stext) = std::fs::read_to_string(&sp) {
                    let one = Config::parse(&stext);
                    found = true;
                    for d in one.devices {
                        if cfg.device(d.token).is_none() {
                            cfg.devices.push(d);
                        }
                    }
                }
            }
        }
        if !found {
            cfg.power_allowed = false;
        }
        cfg.dedup_devices();
        cfg
    }

    pub fn save(&self) {
        let mut out = format!(
            "pin={}\npower={}\nfiles={}\ncamera={}\nmic={}\nai={}\nrelay={}\nrelay_id={}\nrelay_url={}\nnotify={}\nautoupdate={}\nsetup={}\ntheme={}\nphone_name={}\nphone_os={}\n",
            self.pin,
            self.power_allowed as u8,
            self.files_allowed as u8,
            self.camera_allowed as u8,
            self.mic_allowed as u8,
            self.ai_mode,
            self.relay_enabled as u8,
            self.relay_id,
            self.relay_url,
            self.notify_allowed as u8,
            self.auto_update as u8,
            self.setup,
            self.theme,
            self.phone_name.replace(['\r', '\n'], ""),
            self.phone_os.replace(['\r', '\n'], ""),
        );
        let mut signin_out = String::new();
        for d in &self.devices {
            let name: String = d.name.chars().filter(|c| !c.is_control() && *c != '|').collect();
            let enc_user = crate::dpapi::protect_hex(&d.key, false)
                .unwrap_or_else(|| crate::crypto::hex(&d.key));
            out.push_str(&format!("device={:016x}|{}|{}\n", d.token, enc_user, name));
            if let Some(enc_machine) = crate::dpapi::protect_hex(&d.key, true) {
                signin_out.push_str(&format!("device={:016x}|{}|{}\n", d.token, enc_machine, name));
            }
        }
        let p = path();
        if let Some(dir) = p.parent() {
            let _ = std::fs::create_dir_all(dir);
            let _ = std::fs::write(dir.join("signin_keys.txt"), signin_out);
        }
        let _ = std::fs::write(p, out);
    }

    pub fn device(&self, token: u64) -> Option<&Device> {
        self.devices.iter().find(|d| d.token == token)
    }
}

#[cfg(test)]
mod tests {
    use super::Config;

    const KEY: &str = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

    #[test]
    fn parse_reads_settings_and_devices() {
        let c = Config::parse(&format!("pin=1234\npower=0\nfiles=1\ncamera=0\ndevice=00000000000000ff|{KEY}|Pixel\ndevice=bad\n"));
        assert_eq!(c.pin, "1234");
        assert!(!c.power_allowed && c.files_allowed && !c.camera_allowed);
        assert_eq!(c.devices.len(), 1);
        assert_eq!(c.devices[0].token, 0xff);
        assert_eq!(c.devices[0].name, "Pixel");
    }

    #[test]
    fn signin_merges_profiles_and_never_pairs() {
        let root = std::env::temp_dir().join(format!("pairup-signin-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        for (user, body) in [
            ("alice", format!("pin=1111\npower=1\ndevice=0000000000000001|{KEY}|A\n")),
            ("bob", format!("pin=2222\npower=0\ndevice=0000000000000002|{KEY}|B\ndevice=0000000000000001|{KEY}|A again\n")),
        ] {
            let dir = root.join(user).join("AppData").join("Roaming").join("PairUp");
            std::fs::create_dir_all(&dir).unwrap();
            std::fs::write(dir.join("config.txt"), body).unwrap();
        }
        std::fs::create_dir_all(root.join("carol")).unwrap(); // no Pair Up
        let c = Config::load_signin(&root);
        assert!(c.pin.is_empty(), "the sign-in receiver must have no pairing PIN");
        assert_eq!(c.devices.len(), 2);
        assert!(!c.power_allowed, "bob turned power controls off");
        assert!(!c.files_allowed && !c.camera_allowed && !c.mic_allowed);
        let none = Config::load_signin(&root.join("missing"));
        assert!(none.devices.is_empty() && !none.power_allowed);
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn copied_relay_address() {
        assert_eq!(super::relay_address(" https://pairup-relay.me.workers.dev/\r\n").as_deref(), Some("wss://pairup-relay.me.workers.dev"));
        for no in ["", "hello", "https://example.com", "http://a.workers.dev", "https://a.workers.dev/x", "https://a b.workers.dev", "https://a.workers.dev\npin=1\n.workers.dev"] {
            assert_eq!(super::relay_address(no), None, "{no}");
        }
    }

    #[test]
    fn relay_url_normalization() {
        assert_eq!(super::normalize_relay_url("https://relay.example.workers.dev/"), "wss://relay.example.workers.dev");
        assert_eq!(super::normalize_relay_url("http://localhost:8787///"), "ws://localhost:8787");
        assert_eq!(super::normalize_relay_url("  wss://relay.example.com/  "), "wss://relay.example.com");
        let c = Config::parse("pin=1234\nrelay_url=HTTPS://my-worker.workers.dev/\n");
        assert_eq!(c.relay_url, "wss://my-worker.workers.dev");
    }

    #[test]
    fn dedups_devices_by_normalized_name() {
        let c = Config::parse(&format!(
            "device=0000000000000001|{KEY}|Pixel 8\ndevice=0000000000000002|{KEY}|iPhone\ndevice=0000000000000003|{KEY}|  pixel 8 \n"
        ));
        assert_eq!(c.devices.len(), 2);
        assert_eq!(c.devices[0].token, 2);
        assert_eq!(c.devices[1].token, 3);
        assert_eq!(c.devices[1].name, "  pixel 8 ");
    }
}

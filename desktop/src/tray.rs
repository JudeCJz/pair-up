//! System-tray icon, menu and dialogs, written directly against Win32 (no GUI framework).

use crate::{config, server, Shared, NOTIFY_DISPLAY_OFF};
use std::cell::RefCell;
use std::sync::{Arc, Mutex};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::System::Registry::*;
use windows_sys::Win32::System::Threading::CreateMutexW;
use windows_sys::Win32::UI::HiDpi::{SetProcessDpiAwarenessContext, DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2};
use windows_sys::Win32::UI::Shell::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

const WM_TRAY: u32 = WM_APP + 1;
const WM_NOTIFY_BASE: u32 = WM_APP + 10;
const WM_SHOW_UI: u32 = WM_APP + 50;

const ID_STATUS: usize = 1;
const ID_PAIR: usize = 2;
const ID_GAMEPAD: usize = 3;
pub const ID_AUTOSTART: usize = 4;
pub const ID_POWER: usize = 5;
const ID_NEW_PIN: usize = 6;
const ID_FORGET: usize = 7;
const ID_QUIT: usize = 8;
const ID_FIREWALL: usize = 9;
const ID_ADMIN: usize = 10;
const ID_SEND_FILE: usize = 11;
const ID_OPEN_RECEIVED: usize = 12;
const ID_QR: usize = 13;
pub const ID_FILES_ALLOWED: usize = 14;
pub const ID_LOCKSCREEN: usize = 16;
pub const ID_LOCKSCREEN_REMOVE: usize = 17;
pub const ID_RELAY: usize = 18;
pub const ID_NOTIFY: usize = 19;
const ID_AUTO_UPDATE: usize = 20;
const ID_UPDATE_NOW: usize = 21;
pub const ID_MIC: usize = 22;
const ID_SETUP: usize = 23;
const ID_OPEN_CHAT: usize = 24;
const ID_AI_OFF: usize = 25;
const ID_AI_READ: usize = 26;
const ID_AI_SEND: usize = 27;
const ID_AI_COPY: usize = 28;

pub const CMD_FIREWALL: usize = ID_FIREWALL;
pub const CMD_LOCKSCREEN: usize = ID_LOCKSCREEN;
pub const CMD_LOCKSCREEN_REMOVE: usize = ID_LOCKSCREEN_REMOVE;
pub const CMD_SEND_FILE: usize = ID_SEND_FILE;

pub fn post_command(hwnd: usize, cmd: usize) {
    unsafe {
        PostMessageW(hwnd as HWND, WM_COMMAND, cmd, 0);
    }
}

pub fn open_hub(_hwnd: HWND, hash: &str) {
    let tab = match hash {
        "#pair" => crate::ui::Tab::Pair,
        "#settings" => crate::ui::Tab::Settings,
        _ => crate::ui::Tab::Chat,
    };
    crate::ui::show(tab);
}

pub const RUN_KEY: &str = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
/// Where Task Manager's Startup tab records "Disabled" for Run entries.
pub const APPROVED_KEY: &str = "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run";
pub const RUN_VALUE: &str = "PairUp";
/// Started by Windows at sign-in (Run key) or by the lock screen service right after sign-in.
/// Both can happen; the later copy exits quietly instead of saying "already running".
pub const ARG_AUTOSTART: &str = "--autostart";
/// Explorer "Send to Pair Up" passes selected file paths after this flag.
pub const ARG_SEND: &str = "--send";
const COPYDATA_SEND: usize = 0x5055_5345; // "PUSE"
const WM_COPYDATA: u32 = 0x004A;
const VIGEM_URL: &str = "https://github.com/nefarius/ViGEmBus/releases/latest";

#[repr(C)]
struct CopyData {
    dw_data: usize,
    cb_data: u32,
    lp_data: *mut core::ffi::c_void,
}

/// Forwards file paths to an already-running Pair Up tray window via WM_COPYDATA.
pub fn send_to_running(paths: &[String]) -> bool {
    let payload = paths.join("\n");
    if payload.is_empty() {
        return false;
    }
    unsafe {
        let hwnd = FindWindowW(w("PairUpTray").as_ptr(), std::ptr::null());
        if hwnd.is_null() {
            return false;
        }
        let mut cd = CopyData {
            dw_data: COPYDATA_SEND,
            cb_data: payload.len() as u32,
            lp_data: payload.as_ptr() as *mut _,
        };
        SendMessageW(hwnd, WM_COPYDATA, 0, &mut cd as *mut CopyData as LPARAM) != 0
    }
}

/// Finds a 4-8 digit one-time verification code in a phone notification when the text
/// looks like a login/OTP message. Returns the digits only (e.g. "123-456" -> "123456").
fn extract_otp(title: &str, text: &str) -> Option<String> {
    let combined = format!("{title} {text}");
    let lower = combined.to_ascii_lowercase();
    const KEYWORDS: &[&str] = &[
        "otp", "code", "verif", "passcode", "2fa", "one-time", "one time",
        "security", "login", "sign-in", "sign in", "pin",
    ];
    if !KEYWORDS.iter().any(|k| lower.contains(k)) {
        return None;
    }
    // Check hyphenated 6-digit codes first (e.g. 123-456), then plain 4-8 digit tokens.
    let bytes = combined.as_bytes();
    let mut i = 0;
    while i + 7 <= bytes.len() {
        let before_ok = i == 0 || !bytes[i - 1].is_ascii_alphanumeric();
        let after_ok = i + 7 == bytes.len() || !bytes[i + 7].is_ascii_alphanumeric();
        if before_ok
            && after_ok
            && bytes[i + 3] == b'-'
            && bytes[i..i + 3].iter().all(u8::is_ascii_digit)
            && bytes[i + 4..i + 7].iter().all(u8::is_ascii_digit)
        {
            return Some(format!(
                "{}{}",
                &combined[i..i + 3],
                &combined[i + 4..i + 7]
            ));
        }
        i += 1;
    }
    let mut start = None;
    for (idx, b) in bytes.iter().enumerate().chain(std::iter::once((bytes.len(), &b' '))) {
        if b.is_ascii_digit() {
            start.get_or_insert(idx);
        } else if let Some(s) = start.take() {
            let len = idx - s;
            let before_ok = s == 0 || !bytes[s - 1].is_ascii_alphabetic();
            let after_ok = idx == bytes.len() || !bytes[idx].is_ascii_alphabetic();
            if (4..=8).contains(&len) && before_ok && after_ok {
                return Some(combined[s..idx].to_string());
            }
        }
    }
    None
}

struct Ui {
    shared: Arc<Mutex<Shared>>,
    icon_idle: HICON,
    icon_connected: HICON,
    icon_error: HICON,
    taskbar_created: u32,
    shown_error: bool,
    /// The last notification was "file received": clicking it opens the folder.
    balloon_opens_folder: bool,
    /// The last notification came from the phone: clicking copies `balloon_otp` if present.
    balloon_from_phone: bool,
    /// One-time code extracted from the latest phone notification, copied on click.
    balloon_otp: Option<String>,
}

thread_local! {
    static UI: RefCell<Option<Ui>> = const { RefCell::new(None) };
}

fn w(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

fn copy_w(dst: &mut [u16], s: &str) {
    let mut n = 0;
    for (d, c) in dst.iter_mut().zip(s.encode_utf16()) {
        *d = c;
        n += 1;
    }
    let end = n.min(dst.len() - 1);
    dst[end] = 0;
}

pub fn post(hwnd: usize, what: u32) {
    unsafe {
        PostMessageW(hwnd as HWND, WM_NOTIFY_BASE + what, 0, 0);
    }
}

/// Closes Pair Up from any thread (an update is about to replace it).
pub fn quit() {
    unsafe {
        PostMessageW(crate::ui_hwnd() as HWND, WM_CLOSE, 0, 0);
    }
}

fn message(hwnd: HWND, title: &str, text: &str, flags: u32) -> i32 {
    unsafe { MessageBoxW(hwnd, w(text).as_ptr(), w(title).as_ptr(), flags | MB_SETFOREGROUND) }
}

const INSTANCE_MUTEX: &str = "Local\\PairUpDesktopCompanion";

/// Another copy (normal or administrator) is running in this session.
pub fn already_running() -> bool {
    use windows_sys::Win32::System::Threading::{OpenMutexW, SYNCHRONIZATION_SYNCHRONIZE};
    unsafe {
        let h = OpenMutexW(SYNCHRONIZATION_SYNCHRONIZE, 0, w(INSTANCE_MUTEX).as_ptr());
        if h.is_null() {
            return GetLastError() == ERROR_ACCESS_DENIED; // exists, owned by an admin copy
        }
        CloseHandle(h);
        true
    }
}

/// Returns false (after telling the user) when another copy is already running.
/// After "Restart as administrator" the old copy is still closing, so wait for it briefly.
pub fn single_instance() -> bool {
    // Started elevated by the service: the normal copy that asked for it may still be closing.
    let restarting = std::env::args().any(|a| a == "--after-restart" || a == crate::unlock::ARG_FROM_SERVICE);
    unsafe {
        for _ in 0..50 {
            let h = CreateMutexW(std::ptr::null(), 1, w(INSTANCE_MUTEX).as_ptr());
            let err = GetLastError();
            // ACCESS_DENIED: an administrator copy owns it (a normal-rights copy can't open it).
            if !h.is_null() && err != ERROR_ALREADY_EXISTS {
                return true;
            }
            if !h.is_null() {
                CloseHandle(h);
            } else if err != ERROR_ACCESS_DENIED {
                return true; // couldn't create it for another reason: don't block starting
            }
            if !restarting {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(100));
        }
        if std::env::args().any(|a| a == ARG_AUTOSTART || a == crate::unlock::ARG_FROM_SERVICE) {
            return false;
        }
        let existing = FindWindowW(w("PairUpTray").as_ptr(), std::ptr::null());
        if !existing.is_null() {
            let mut pid = 0u32;
            GetWindowThreadProcessId(existing, &mut pid);
            if pid != 0 {
                AllowSetForegroundWindow(pid);
            }
            PostMessageW(existing, WM_SHOW_UI, 0, 0);
            return false;
        }
        message(
            std::ptr::null_mut(),
            "Pair Up",
            "Pair Up is already running.\n\nLook for its icon in the system tray, next to the clock. \
             You may need to click the ^ arrow to see it.",
            MB_ICONINFORMATION,
        );
    }
    false
}

// ---------- start with Windows ----------

/// Task Manager > Startup apps stores 12 bytes per entry; an odd first byte (1 or 3) means the
/// user disabled it there, and Windows then skips the Run entry.
pub fn approved_bytes_say_disabled(b: &[u8]) -> bool {
    b.first().is_some_and(|x| x & 1 == 1)
}

fn disabled_in_task_manager() -> bool {
    let mut buf = [0u8; 16];
    let mut size = buf.len() as u32;
    let rc = unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            w(APPROVED_KEY).as_ptr(),
            w(RUN_VALUE).as_ptr(),
            RRF_RT_REG_BINARY,
            std::ptr::null_mut(),
            buf.as_mut_ptr() as *mut _,
            &mut size,
        )
    };
    rc == ERROR_SUCCESS && approved_bytes_say_disabled(&buf[..(size as usize).min(buf.len())])
}

/// True when Pair Up will really start with Windows: the Run entry exists and Task Manager
/// hasn't disabled it.
pub fn autostart_enabled() -> bool {
    let mut size = 0u32;
    let present = unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            w(RUN_KEY).as_ptr(),
            w(RUN_VALUE).as_ptr(),
            RRF_RT_REG_SZ,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            &mut size,
        ) == ERROR_SUCCESS
    };
    present && !disabled_in_task_manager()
}

/// Run-key command for this exe: always quoted (most install paths have spaces).
pub fn run_command(exe: &std::path::Path) -> String {
    format!("\"{}\" {ARG_AUTOSTART}", exe.display())
}

/// This process is the Program Files copy of the lock screen service (started elevated by it).
pub fn running_from_service_copy() -> bool {
    let (Ok(me), Some(copy)) = (std::env::current_exe(), crate::unlock::installed_exe()) else { return false };
    std::fs::canonicalize(&me).ok().zip(std::fs::canonicalize(&copy).ok()).is_some_and(|(a, b)| a == b)
}

/// The exe "Start with Windows" should run: this one, except when this is the Program Files copy
/// (it is deleted with lock screen control), then the user's own copy.
pub fn autostart_exe() -> Option<std::path::PathBuf> {
    let me = std::env::current_exe().ok()?;
    if !running_from_service_copy() {
        return Some(me);
    }
    let mut buf = [0u16; 1024];
    let mut size = (buf.len() * 2) as u32;
    let rc = unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            w(RUN_KEY).as_ptr(),
            w(RUN_VALUE).as_ptr(),
            RRF_RT_REG_SZ,
            std::ptr::null_mut(),
            buf.as_mut_ptr() as *mut _,
            &mut size,
        )
    };
    if rc == ERROR_SUCCESS {
        let n = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
        if let Some(p) = crate::unlock::run_command_exe(&String::from_utf16_lossy(&buf[..n])) {
            if p != me {
                return Some(p);
            }
        }
    }
    let local = std::path::PathBuf::from(std::env::var_os("LOCALAPPDATA")?).join("Programs").join("PairUp").join("PairUp.exe");
    local.is_file().then_some(local)
}

pub fn set_autostart(on: bool) {
    unsafe {
        if on {
            let Some(exe) = autostart_exe() else { return };
            let cmd = w(&run_command(&exe));
            // Clear a "Disabled" mark from Task Manager, or turning it on here would do nothing.
            RegDeleteKeyValueW(HKEY_CURRENT_USER, w(APPROVED_KEY).as_ptr(), w(RUN_VALUE).as_ptr());
            RegSetKeyValueW(
                HKEY_CURRENT_USER,
                w(RUN_KEY).as_ptr(),
                w(RUN_VALUE).as_ptr(),
                REG_SZ,
                cmd.as_ptr() as *const _,
                (cmd.len() * 2) as u32,
            );
        } else {
            RegDeleteKeyValueW(HKEY_CURRENT_USER, w(RUN_KEY).as_ptr(), w(RUN_VALUE).as_ptr());
        }
    }
}

// ---------- icon drawn in code (no resource files) ----------

/// The app icon (blue badge), for other windows such as the picture viewer.
pub fn app_icon(size: i32) -> HICON {
    make_icon(size, (0x25, 0x63, 0xEB))
}

/// Rounded-square badge with a white phone outline, anti-aliased with signed distances.
fn make_icon(size: i32, bg: (u8, u8, u8)) -> HICON {
    fn rbox(px: f32, py: f32, hx: f32, hy: f32, r: f32) -> f32 {
        let qx = px.abs() - hx + r;
        let qy = py.abs() - hy + r;
        let ox = qx.max(0.0);
        let oy = qy.max(0.0);
        (ox * ox + oy * oy).sqrt() + qx.max(qy).min(0.0) - r
    }
    let cov = |d: f32| (0.5 - d).clamp(0.0, 1.0);
    let s = size as f32;
    let mut pixels = vec![0u8; (size * size * 4) as usize];
    for y in 0..size {
        for x in 0..size {
            let px = x as f32 + 0.5 - s / 2.0;
            let py = y as f32 + 0.5 - s / 2.0;
            let badge = cov(rbox(px, py, s * 0.5 - 0.5, s * 0.5 - 0.5, s * 0.24));
            let phone = rbox(px, py, s * 0.2, s * 0.33, s * 0.07);
            let ring = cov(phone.abs() - s * 0.045);
            let dot = cov(((px).powi(2) + (py - s * 0.2).powi(2)).sqrt() - s * 0.05);
            let white = ring.max(dot);
            let mix = |c: u8| (c as f32 * (1.0 - white) + 255.0 * white) as u8;
            let i = ((y * size + x) * 4) as usize;
            pixels[i] = mix(bg.2);
            pixels[i + 1] = mix(bg.1);
            pixels[i + 2] = mix(bg.0);
            pixels[i + 3] = (badge * 255.0) as u8;
        }
    }
    unsafe {
        let mut bmi: BITMAPINFO = std::mem::zeroed();
        bmi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
        bmi.bmiHeader.biWidth = size;
        bmi.bmiHeader.biHeight = -size; // top-down
        bmi.bmiHeader.biPlanes = 1;
        bmi.bmiHeader.biBitCount = 32;
        bmi.bmiHeader.biCompression = BI_RGB;
        let mut bits: *mut core::ffi::c_void = std::ptr::null_mut();
        let color = CreateDIBSection(std::ptr::null_mut(), &bmi, DIB_RGB_COLORS, &mut bits, std::ptr::null_mut(), 0);
        std::ptr::copy_nonoverlapping(pixels.as_ptr(), bits as *mut u8, pixels.len());
        let mask_bits = vec![0u8; ((size + 15) / 16 * 2 * size) as usize];
        let mask = CreateBitmap(size, size, 1, 1, mask_bits.as_ptr() as *const _);
        let info = ICONINFO { fIcon: 1, xHotspot: 0, yHotspot: 0, hbmMask: mask, hbmColor: color };
        let icon = CreateIconIndirect(&info);
        DeleteObject(color as _);
        DeleteObject(mask as _);
        icon
    }
}

/// One network adapter that is up, with its IPv4 addresses (address, prefix length).
struct Adapter {
    name: String,
    desc: String,
    if_type: u32,
    mac: Option<[u8; 6]>,
    gateway: bool,
    ips: Vec<(std::net::Ipv4Addr, u8)>,
}

fn wide(p: *const u16) -> String {
    if p.is_null() {
        return String::new();
    }
    unsafe {
        let mut n = 0;
        while *p.add(n) != 0 {
            n += 1;
        }
        String::from_utf16_lossy(std::slice::from_raw_parts(p, n))
    }
}

/// Every adapter that is up. Works without internet and with VPNs, unlike asking the OS for
/// its default route.
fn adapters() -> Vec<Adapter> {
    use windows_sys::Win32::NetworkManagement::IpHelper::*;
    use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};
    let mut out = Vec::new();
    unsafe {
        let mut size: u32 = 16 * 1024;
        let mut buf: Vec<u64> = vec![0; (size as usize) / 8];
        let flags = GAA_FLAG_INCLUDE_GATEWAYS | GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
        let mut rc = GetAdaptersAddresses(AF_INET as u32, flags, std::ptr::null(), buf.as_mut_ptr() as *mut _, &mut size);
        if rc == ERROR_BUFFER_OVERFLOW {
            buf = vec![0; (size as usize) / 8 + 1];
            rc = GetAdaptersAddresses(AF_INET as u32, flags, std::ptr::null(), buf.as_mut_ptr() as *mut _, &mut size);
        }
        if rc != 0 {
            return out;
        }
        let mut a = buf.as_ptr() as *const IP_ADAPTER_ADDRESSES_LH;
        while !a.is_null() {
            let ad = &*a;
            // 1 = IfOperStatusUp
            if ad.OperStatus == 1 {
                let mut ips = Vec::new();
                let mut u = ad.FirstUnicastAddress;
                while !u.is_null() {
                    let sa = (*u).Address.lpSockaddr as *const SOCKADDR_IN;
                    if !sa.is_null() {
                        let ip = std::net::Ipv4Addr::from(u32::from_be((*sa).sin_addr.S_un.S_addr));
                        ips.push((ip, (*u).OnLinkPrefixLength));
                    }
                    u = (*u).Next;
                }
                let mac = (ad.PhysicalAddressLength == 6).then(|| {
                    let mut m = [0u8; 6];
                    m.copy_from_slice(&ad.PhysicalAddress[..6]);
                    m
                });
                out.push(Adapter {
                    name: wide(ad.FriendlyName),
                    desc: wide(ad.Description),
                    if_type: ad.IfType,
                    mac,
                    gateway: !ad.FirstGatewayAddress.is_null(),
                    ips,
                });
            }
            a = ad.Next;
        }
    }
    out
}

/// Android USB tethering shows up as an RNDIS or NCM network adapter on Windows.
pub fn is_usb_tether(desc: &str) -> bool {
    let d = desc.to_ascii_lowercase();
    d.contains("remote ndis") || d.contains("rndis") || d.contains("ncm")
}

/// Private IPv4 addresses of every connected adapter, e.g. "192.168.1.20 (Wi-Fi)" or
/// "192.168.42.10 (Ethernet 3, USB cable)". The first word must stay the bare address
/// (the QR code takes it from there).
pub fn local_ips() -> Vec<String> {
    let mut out = Vec::new();
    for ad in adapters() {
        let usb = if is_usb_tether(&ad.desc) { ", USB cable" } else { "" };
        for (ip, _) in &ad.ips {
            if ip.is_private() {
                out.push(format!("{ip} ({}{usb})", ad.name));
            }
        }
    }
    out
}

/// Subnets of the phone USB tethering adapters, to label phones connected by cable.
pub fn usb_subnets() -> Vec<(std::net::Ipv4Addr, u8)> {
    adapters().into_iter().filter(|a| is_usb_tether(&a.desc)).flat_map(|a| a.ips).collect()
}

pub fn in_subnets(ip: std::net::Ipv4Addr, nets: &[(std::net::Ipv4Addr, u8)]) -> bool {
    nets.iter().any(|&(net, len)| {
        let len = len.min(32) as u32;
        let mask = if len == 0 { 0 } else { u32::MAX << (32 - len) };
        u32::from(ip) & mask == u32::from(net) & mask
    })
}

/// LAN MAC address of the best connected physical adapter (for Wake-on-LAN).
/// Prefers adapters with a private IPv4 address, a default gateway, Ethernet/Wi-Fi type and
/// a globally unique (non-virtual) MAC. None if there is no usable adapter.
pub fn primary_mac() -> Option<[u8; 6]> {
    let mut best: Option<([u8; 6], i32)> = None;
    for ad in adapters() {
        let Some(mac) = ad.mac else { continue };
        // Skip empty and multicast MACs, and the phone's tether link (it can't carry WOL).
        if mac == [0; 6] || mac[0] & 1 != 0 || is_usb_tether(&ad.desc) {
            continue;
        }
        let mut score = 0i32;
        // 6 = Ethernet, 71 = IEEE 802.11
        if ad.if_type == 6 || ad.if_type == 71 {
            score += 2;
        }
        if ad.gateway {
            score += 2;
        }
        if ad.ips.iter().any(|(ip, _)| ip.is_private()) {
            score += 2;
        }
        // Bit 1 of the first octet is set on locally administered (virtual) MACs.
        if mac[0] & 2 == 0 {
            score += 1;
        }
        if best.is_none_or(|(_, s)| score > s) {
            best = Some((mac, score));
        }
    }
    best.map(|(m, _)| m)
}

pub fn mac_text(mac: [u8; 6]) -> String {
    mac.iter().map(|b| format!("{b:02X}")).collect::<Vec<_>>().join(":")
}

pub fn open_received() {
    let dir = crate::files::download_dir();
    let _ = std::fs::create_dir_all(&dir);
    unsafe {
        ShellExecuteW(
            std::ptr::null_mut(),
            w("open").as_ptr(),
            w(&dir.display().to_string()).as_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            SW_SHOWNORMAL,
        );
    }
}

/// Standard Windows "Open" dialog, several files allowed.
pub fn pick_files(hwnd: HWND) -> Vec<std::path::PathBuf> {
    use windows_sys::Win32::UI::Controls::Dialogs::*;
    let mut buf = vec![0u16; 32 * 1024];
    let filter = w("All files\0*.*\0");
    let title = w("Send files to the phone");
    let mut ofn: OPENFILENAMEW = unsafe { std::mem::zeroed() };
    ofn.lStructSize = std::mem::size_of::<OPENFILENAMEW>() as u32;
    ofn.hwndOwner = hwnd;
    ofn.lpstrFilter = filter.as_ptr();
    ofn.lpstrFile = buf.as_mut_ptr();
    ofn.nMaxFile = buf.len() as u32;
    ofn.lpstrTitle = title.as_ptr();
    ofn.Flags = OFN_ALLOWMULTISELECT | OFN_EXPLORER | OFN_FILEMUSTEXIST | OFN_PATHMUSTEXIST;
    if unsafe { GetOpenFileNameW(&mut ofn) } == 0 {
        return Vec::new();
    }
    // One file: "C:\dir\file.txt\0\0". Several: "C:\dir\0a.txt\0b.txt\0\0".
    let parts: Vec<String> = buf
        .split(|&c| c == 0)
        .take_while(|s| !s.is_empty())
        .map(String::from_utf16_lossy)
        .collect();
    match parts.len() {
        0 => Vec::new(),
        1 => vec![std::path::PathBuf::from(&parts[0])],
        _ => parts[1..].iter().map(|f| std::path::Path::new(&parts[0]).join(f)).collect(),
    }
}

pub fn is_admin() -> bool {
    unsafe { IsUserAnAdmin() != 0 }
}

/// Adds the firewall rules (asks for admin once). Same rules as install.ps1: every profile,
/// including Public (a phone's USB tether is an "Unidentified network"), but only from the
/// local subnet. Also removes Windows-made rules for this exe: pressing Cancel on the Windows
/// firewall prompt leaves a Block rule behind, and Block beats Allow.
fn fix_firewall(hwnd: HWND) {
    if allow_phone(hwnd) {
        message(
            hwnd,
            "Pair Up",
            "Firewall rule added. The phone can now reach this PC on your local network.",
            MB_ICONINFORMATION,
        );
    }
}

/// The part without words. True when Windows let it run.
pub fn allow_phone(hwnd: HWND) -> bool {
    // The user's own copy (not the Program Files one, which has its own PairUpUnlock rules).
    let Some(exe) = autostart_exe().or_else(|| std::env::current_exe().ok()) else { return false };
    let script = format!(
        "$exe = '{0}'; \
         Get-NetFirewallRule -DisplayName 'Pair Up*' -ErrorAction SilentlyContinue | Remove-NetFirewallRule; \
         Get-NetFirewallApplicationFilter | Where-Object {{ $_.Program -eq $exe }} | Get-NetFirewallRule | \
         Where-Object {{ $_.Direction -eq 'Inbound' }} | Remove-NetFirewallRule; \
         foreach ($p in 'UDP','TCP') {{ New-NetFirewallRule -DisplayName \"Pair Up ($p)\" -Direction Inbound \
         -Program $exe -Protocol $p -LocalPort 47800 -RemoteAddress LocalSubnet -Profile Any -Action Allow | Out-Null }}",
        exe.display().to_string().replace('\'', "''")
    );
    let utf16: Vec<u8> = script.encode_utf16().flat_map(|c| c.to_le_bytes()).collect();
    let params = format!("-NoProfile -EncodedCommand {}", base64(&utf16));
    let ok = unsafe {
        ShellExecuteW(hwnd, w("runas").as_ptr(), w("powershell.exe").as_ptr(), w(&params).as_ptr(), std::ptr::null(), SW_HIDE)
            as isize
    } > 32;
    if ok {
        crate::setup::asked();
    }
    ok
}

/// Carries out a menu command for the setup window.
pub fn command(cmd: usize) {
    on_command(crate::ui_hwnd() as HWND, cmd);
}

static CLOSING: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Pair Up is about to end or restart.
pub fn closing() -> bool {
    CLOSING.load(std::sync::atomic::Ordering::Relaxed)
}

fn base64(data: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut s = String::with_capacity(data.len() * 4 / 3 + 4);
    for c in data.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        s.push(T[(n >> 18) as usize & 63] as char);
        s.push(T[(n >> 12) as usize & 63] as char);
        s.push(if c.len() > 1 { T[(n >> 6) as usize & 63] as char } else { '=' });
        s.push(if c.len() > 2 { T[n as usize & 63] as char } else { '=' });
    }
    s
}

/// Relaunches elevated so the phone can also control admin windows (Task Manager, UAC prompts).
fn restart_as_admin(hwnd: HWND) {
    let Ok(exe) = std::env::current_exe() else { return };
    let ok = unsafe {
        ShellExecuteW(
            hwnd,
            w("runas").as_ptr(),
            w(&exe.display().to_string()).as_ptr(),
            w("--after-restart").as_ptr(),
            std::ptr::null(),
            SW_SHOWNORMAL,
        ) as isize
    } > 32;
    if ok {
        unsafe {
            DestroyWindow(hwnd);
        }
    }
}

/// Runs this exe elevated with `arg` and waits for it. Some(exit code), or None if the user
/// said No to Windows' permission prompt.
fn run_elevated(hwnd: HWND, arg: &str) -> Option<u32> {
    use windows_sys::Win32::System::Threading::{GetExitCodeProcess, WaitForSingleObject};
    let exe = std::env::current_exe().ok()?;
    let file = w(&exe.display().to_string());
    let verb = w("runas");
    let params = w(arg);
    unsafe {
        let mut info: SHELLEXECUTEINFOW = std::mem::zeroed();
        info.cbSize = std::mem::size_of::<SHELLEXECUTEINFOW>() as u32;
        info.fMask = SEE_MASK_NOCLOSEPROCESS | SEE_MASK_NOASYNC;
        info.hwnd = hwnd;
        info.lpVerb = verb.as_ptr();
        info.lpFile = file.as_ptr();
        info.lpParameters = params.as_ptr();
        info.nShow = SW_HIDE;
        if ShellExecuteExW(&mut info) == 0 || info.hProcess.is_null() {
            return None;
        }
        WaitForSingleObject(info.hProcess, 60_000);
        let mut code = 1u32;
        GetExitCodeProcess(info.hProcess, &mut code);
        CloseHandle(info.hProcess);
        Some(code)
    }
}

fn setup_lockscreen(hwnd: HWND) {
    let text = "Lock screen control lets your paired phones use the touchpad, mouse buttons and keyboard \
                on the Windows lock screen and sign-in screen.\n\n\
                Pair Up then always runs as administrator, without asking each time, so the phone can also \
                control admin windows (Task Manager, installers, some games).\n\n\
                How it works: a small Windows service (PairUpUnlock) is installed in Program Files. It does \
                nothing while you're signed in and the PC is unlocked, and it only ever sends input to the lock \
                and sign-in screens.\n\n\
                Set it up now? Windows will ask for permission.";
    if message(hwnd, "Pair Up: lock screen control", text, MB_YESNO | MB_ICONQUESTION) != IDYES {
        return;
    }
    let Some(code) = run_elevated(hwnd, crate::unlock::ARG_INSTALL) else { return };
    let (msg, icon) = match code {
        crate::unlock::EXIT_OK => (
            if is_admin() {
                "Lock screen control is ready. Lock the PC (Windows key + L) and use the phone's touchpad or keyboard. \
                 After a restart it works on the sign-in screen too, and Pair Up runs as administrator."
            } else {
                "Lock screen control is ready. Lock the PC (Windows key + L) and use the phone's touchpad or keyboard. \
                 Pair Up will now restart as administrator so features like the webcam work immediately."
            }
            .to_string(),
            MB_ICONINFORMATION,
        ),
        crate::unlock::EXIT_COPY => ("Couldn't copy Pair Up into Program Files. Try again.".to_string(), MB_ICONWARNING),
        crate::unlock::EXIT_NO_ADMIN => ("Setting this up needs administrator rights.".to_string(), MB_ICONWARNING),
        c => (format!("Couldn't set up the lock screen service (code {c})."), MB_ICONWARNING),
    };
    message(hwnd, "Pair Up", &msg, icon);
    if code == crate::unlock::EXIT_OK && !is_admin() {
        restart_as_admin(hwnd);
    }
}

fn remove_lockscreen(hwnd: HWND) {
    let text = "Remove lock screen control?\n\nPhones will no longer work on the lock screen. Windows will ask for permission.";
    if message(hwnd, "Pair Up", text, MB_YESNO | MB_ICONQUESTION | MB_DEFBUTTON2) != IDYES {
        return;
    }
    match run_elevated(hwnd, crate::unlock::ARG_REMOVE) {
        Some(crate::unlock::EXIT_OK) => {
            message(hwnd, "Pair Up", "Lock screen control was removed.", MB_ICONINFORMATION);
        }
        Some(c) => {
            message(hwnd, "Pair Up", &format!("Couldn't remove the lock screen service (code {c})."), MB_ICONWARNING);
        }
        None => {}
    }
}

// ---------- tray icon ----------

fn nid(hwnd: HWND) -> NOTIFYICONDATAW {
    let mut n: NOTIFYICONDATAW = unsafe { std::mem::zeroed() };
    n.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
    n.hWnd = hwnd;
    n.uID = 1;
    n
}

fn tray_update(hwnd: HWND, add: bool) {
    // Collect everything inside the borrow; show any dialog only after the borrow ends,
    // because MessageBox pumps messages and re-enters wndproc.
    let first_error = UI.with(|cell| {
        let mut guard = cell.borrow_mut();
        let ui = guard.as_mut()?;
        let (icon, tip, balloons, notes, error) = {
            let mut sh = ui.shared.lock().unwrap();
            let (icon, tip) = if sh.error.is_some() {
                (ui.icon_error, "Pair Up: not working (click for details)".to_string())
            } else if sh.connected.is_empty() {
                (ui.icon_idle, format!("Pair Up: waiting for phone\nPIN {}", sh.cfg.pin))
            } else {
                let tip = match crate::voice::status() {
                    Some(v) => format!("Pair Up: {v}"),
                    None => format!("Pair Up: connected to {}", sh.connected.join(", ")),
                };
                (ui.icon_connected, tip)
            };
            (icon, tip, std::mem::take(&mut sh.balloons), std::mem::take(&mut sh.phone_notes), sh.error.clone())
        };
        let mut n = nid(hwnd);
        n.uFlags = NIF_ICON | NIF_TIP | NIF_MESSAGE;
        n.uCallbackMessage = WM_TRAY;
        n.hIcon = icon;
        copy_w(&mut n.szTip, &tip);
        unsafe {
            Shell_NotifyIconW(if add { NIM_ADD } else { NIM_MODIFY }, &n);
        }
        let all = balloons.into_iter().map(|b| (b, false)).chain(notes.into_iter().map(|b| (b, true)));
        for ((title, text), phone) in all {
            let otp = if phone { extract_otp(&title, &text) } else { None };
            let shown_text = match &otp {
                Some(code) if text.is_empty() => format!("Click to copy code: {code}"),
                Some(code) => format!("{text}\nClick to copy code: {code}"),
                None => text,
            };
            ui.balloon_opens_folder = !phone && title.starts_with("Received");
            ui.balloon_from_phone = phone;
            ui.balloon_otp = otp;
            let mut b = nid(hwnd);
            b.uFlags = NIF_INFO;
            b.dwInfoFlags = NIIF_INFO;
            copy_w(&mut b.szInfoTitle, &title);
            copy_w(&mut b.szInfo, &shown_text);
            unsafe {
                Shell_NotifyIconW(NIM_MODIFY, &b);
            }
        }
        if error.is_some() && !ui.shown_error {
            ui.shown_error = true;
            error
        } else {
            None
        }
    });
    if let Some(e) = first_error {
        message(hwnd, "Pair Up", &e, MB_ICONWARNING);
    }
}

fn shared() -> Arc<Mutex<Shared>> {
    UI.with(|ui| ui.borrow().as_ref().unwrap().shared.clone())
}

fn show_pairing(hwnd: HWND) {
    let (pin, error, connected) = {
        let sh = shared();
        let sh = sh.lock().unwrap();
        (sh.cfg.pin.clone(), sh.error.clone(), sh.connected.clone())
    };
    if let Some(e) = error {
        message(hwnd, "Pair Up", &e, MB_ICONWARNING);
        return;
    }
    let pc = std::env::var("COMPUTERNAME").unwrap_or_default();
    let spaced: String = pin.chars().map(|c| format!("{c} ")).collect();
    let status = if connected.is_empty() {
        "No phone connected right now.".to_string()
    } else {
        format!("Connected: {}", connected.join(", "))
    };
    let ips = local_ips();
    let mac = primary_mac().map(mac_text).unwrap_or_else(|| "not found".to_string());
    let manual = match ips.len() {
        0 => "This PC isn't connected to a network right now.".to_string(),
        1 => format!("Phone can't find this PC? Tap \"Enter PC address manually\" and type: {}", ips[0]),
        _ => format!("Phone can't find this PC? Tap \"Enter PC address manually\" and type the address of the network the phone is on:\n   {}", ips.join("\n   ")),
    };
    let text = format!(
        "Pairing PIN:   {spaced}\n\n\
         To connect a phone:\n\
         1.  Connect the phone to the same Wi-Fi as this PC.\n\
         2.  Open Pair Up on the phone and tap \"{pc}\".\n\
         3.  Enter the PIN above. You only need to do this once.\n\n\
         {manual}\n\n\
         No Wi-Fi? Connect the phone with a USB cable and turn on USB tethering on the phone \
         (Settings > Network > Hotspot & tethering). It shows up above as \"USB cable\".\n\n\
         Wake-on-LAN MAC:   {mac}\n\
         (The phone can wake this PC only if Wake-on-LAN is enabled in Windows and the BIOS.)\n\n\
         Still not working? Right-click this tray icon and choose \"Fix firewall…\". If your Wi-Fi is set to \
         Public, you can also change it to Private: Settings > Network & internet > Wi-Fi > your network.\n\n\
         {status}"
    );
    message(hwnd, "Pair Up: pair a phone", &text, MB_ICONINFORMATION);
}

fn show_menu(hwnd: HWND) {
    let (connected, error) = {
        let sh = shared();
        let sh = sh.lock().unwrap();
        (sh.connected.clone(), sh.error.is_some())
    };
    unsafe {
        let m = CreatePopupMenu();
        let add = |menu: HMENU, flags: u32, id: usize, text: &str| {
            AppendMenuW(menu, flags, id, w(text).as_ptr());
        };
        let status = if error {
            "Not working".to_string()
        } else if connected.is_empty() {
            "Waiting for phone…".to_string()
        } else {
            format!("Connected: {}", connected.join(", "))
        };
        add(m, MF_STRING | MF_GRAYED, ID_STATUS, &status);
        if let Some(v) = crate::voice::status() {
            add(m, MF_STRING | MF_GRAYED, ID_STATUS, &v);
        }
        add(m, MF_SEPARATOR, 0, "");
        if error {
            add(m, MF_STRING, ID_PAIR, "Show problem…");
        } else {
            add(m, MF_STRING, ID_OPEN_CHAT, "Open PairUp Hub");
            add(m, MF_STRING, ID_QR, "Pair Phone (QR)…");
        }
        add(m, MF_STRING, ID_SEND_FILE, "Send a file to phone…");
        add(m, MF_STRING, ID_OPEN_RECEIVED, "Open received folder");
        add(m, MF_STRING, ID_SETUP, "Settings & Permissions…");
        add(m, MF_SEPARATOR, 0, "");
        add(m, MF_STRING, ID_QUIT, "Quit");
        SetMenuDefaultItem(m, ID_OPEN_CHAT as u32, 0);

        let mut pt = POINT { x: 0, y: 0 };
        GetCursorPos(&mut pt);
        SetForegroundWindow(hwnd);
        let cmd = TrackPopupMenu(m, TPM_RIGHTBUTTON | TPM_RETURNCMD | TPM_NONOTIFY, pt.x, pt.y, 0, hwnd, std::ptr::null());
        PostMessageW(hwnd, WM_NULL, 0, 0);
        DestroyMenu(m);
        on_command(hwnd, cmd as usize);
    }
}

fn on_command(hwnd: HWND, cmd: usize) {
    let sh = shared();
    match cmd {
        ID_PAIR => show_pairing(hwnd),
        ID_GAMEPAD => {
            let text = "The gamepad needs the free ViGEmBus driver on this PC.\n\n\
                        Open the download page now? Under \"Assets\", download the file that starts with \
                        \"ViGEmBus_\" and ends in \".exe\", then run it. The gamepad starts working \
                        without restarting Pair Up.";
            if message(hwnd, "Pair Up: gamepad driver", text, MB_YESNO | MB_ICONQUESTION) == IDYES {
                unsafe {
                    ShellExecuteW(hwnd, w("open").as_ptr(), w(VIGEM_URL).as_ptr(), std::ptr::null(), std::ptr::null(), SW_SHOWNORMAL);
                }
            }
        }
        ID_OPEN_CHAT => open_hub(hwnd, ""),
        ID_SETUP => open_hub(hwnd, "#settings"),
        ID_QR => open_hub(hwnd, "#pair"),
        ID_AI_OFF | ID_AI_READ | ID_AI_SEND => {
            let mut s = sh.lock().unwrap();
            s.cfg.ai_mode = (cmd - ID_AI_OFF) as u8;
            s.cfg.save();
        }
        ID_AI_COPY => {
            let exe = std::env::current_exe().map(|p| p.display().to_string()).unwrap_or_else(|_| "PairUp.exe".into());
            crate::clip::set(&format!("claude mcp add pairup -- \"{exe}\" --mcp"));
            let text = format!(
                "The command for Claude Code is copied. Paste it into a terminal once.\n\n\
                 Other tools that run MCP servers: command  {exe}  with the argument  --mcp  (stdio).\n\
                 Tools that use HTTP: the address and token are in %APPDATA%\\PairUp\\api.txt (POST /mcp, Authorization: Bearer <token>).\n\n\
                 AI tools can do nothing until you choose Read or Send under Settings > AI chat access."
            );
            message(hwnd, "Pair Up: AI tools", &text, MB_ICONINFORMATION);
        }
        ID_FIREWALL => fix_firewall(hwnd),
        ID_FILES_ALLOWED => {
            let mut s = sh.lock().unwrap();
            s.cfg.files_allowed = !s.cfg.files_allowed;
            s.cfg.save();
        }
        ID_MIC => {
            let mut s = sh.lock().unwrap();
            s.cfg.mic_allowed = !s.cfg.mic_allowed; // a running one ends within half a second
            s.cfg.save();
        }
        ID_NOTIFY => {
            let mut s = sh.lock().unwrap();
            s.cfg.notify_allowed = !s.cfg.notify_allowed;
            s.cfg.save();
        }
        ID_AUTO_UPDATE => {
            let mut s = sh.lock().unwrap();
            s.cfg.auto_update = !s.cfg.auto_update;
            s.cfg.save();
        }
        ID_UPDATE_NOW => crate::update::check_now(sh.clone()),
        ID_RELAY => {
            let (next, url) = {
                let mut s = sh.lock().unwrap();
                s.cfg.relay_enabled = !s.cfg.relay_enabled;
                s.cfg.relay_url = config::normalize_relay_url(&s.cfg.relay_url);
                s.cfg.save();
                (s.cfg.relay_enabled, s.cfg.relay_url.clone())
            };
            let copied = crate::clip::get().and_then(|t| config::relay_address(&t)).filter(|c| *c != url);
            let taken = next
                && copied.as_ref().is_some_and(|c| {
                    message(hwnd, "Pair Up: Internet control", &format!("Use the address you copied as your relay?\n\n{c}"), MB_ICONQUESTION | MB_YESNO) == IDYES
                });
            let (url, rid) = {
                let mut s = sh.lock().unwrap();
                if let (true, Some(c)) = (taken, copied) {
                    s.cfg.relay_url = c;
                    s.cfg.save();
                }
                (s.cfg.relay_url.clone(), s.cfg.relay_id.clone())
            };
            if next && url.is_empty() {
                message(
                    hwnd,
                    "Pair Up: Internet control",
                    "To use Pair Up away from home you need your own free relay. The guide is on the project page under \
                     \"Use it over the internet\".\n\nWhen you have its address (https://...workers.dev), copy it, then choose \
                     \"Allow internet control\" here again.",
                    MB_ICONINFORMATION,
                );
                // Without an address there is nothing to allow yet.
                let mut s = sh.lock().unwrap();
                s.cfg.relay_enabled = false;
                s.cfg.save();
            } else if next {
                message(
                    hwnd,
                    "Pair Up: Internet control",
                    &format!("Internet control is enabled.\n\nRoom ID: {rid}\nRelay URL: {url}"),
                    MB_ICONINFORMATION,
                );
            }
        }
        ID_LOCKSCREEN => setup_lockscreen(hwnd),
        ID_LOCKSCREEN_REMOVE => remove_lockscreen(hwnd),
        ID_OPEN_RECEIVED => open_received(),
        ID_SEND_FILE => {
            let picked = pick_files(hwnd);
            if !picked.is_empty() {
                let n = picked.len();
                sh.lock().unwrap().outbox.extend(picked);
                message(
                    hwnd,
                    "Pair Up",
                    &format!(
                        "{n} file(s) ready. Open Pair Up on the phone: they download automatically into the \
                         phone's Downloads folder."
                    ),
                    MB_ICONINFORMATION,
                );
            }
        }
        ID_ADMIN => {
            let text = "Windows ignores input from apps that aren't administrators in admin windows: \
                        Task Manager, \"Do you want to allow changes?\" prompts and some games.\n\n\
                        Restart Pair Up as administrator now? Windows will ask for permission.\n\n\
                        To always run as administrator without being asked, choose \"Set up lock screen \
                        control…\" (or \"Update…\") in this menu once.";
            if message(hwnd, "Pair Up", text, MB_YESNO | MB_ICONQUESTION) == IDYES {
                restart_as_admin(hwnd);
                return;
            }
        }
        ID_AUTOSTART => set_autostart(!autostart_enabled()),
        ID_POWER => {
            let mut s = sh.lock().unwrap();
            s.cfg.power_allowed = !s.cfg.power_allowed;
            s.cfg.save();
        }
        ID_NEW_PIN => {
            let pin = {
                let mut s = sh.lock().unwrap();
                s.cfg.pin = config::new_pin();
                s.cfg.save();
                s.cfg.pin.clone()
            };
            message(
                hwnd,
                "Pair Up",
                &format!("New PIN: {pin}\n\nPhones that are already paired stay connected."),
                MB_ICONINFORMATION,
            );
        }
        ID_FORGET => {
            let text = "Forget all paired phones?\n\nThey will be disconnected and will need the PIN to connect again.";
            if message(hwnd, "Pair Up", text, MB_YESNO | MB_ICONWARNING | MB_DEFBUTTON2) == IDYES {
                let mut s = sh.lock().unwrap();
                s.cfg.devices.clear();
                s.cfg.save();
                s.revoke_all = true;
            }
        }
        ID_QUIT => unsafe {
            DestroyWindow(hwnd);
        },
        _ => {}
    }
    tray_update(hwnd, false);
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    let taskbar_created = UI.with(|ui| ui.borrow().as_ref().map(|u| u.taskbar_created).unwrap_or(0));
    match msg {
        WM_TRAY => {
            match lp as u32 {
                WM_LBUTTONUP | WM_RBUTTONUP | WM_CONTEXTMENU => show_menu(hwnd),
                // NIN_BALLOONUSERCLICK: clicking one of our notifications.
                0x0405 => {
                    let (from_phone, otp, folder) = UI.with(|u| {
                        u.borrow()
                            .as_ref()
                            .map(|u| (u.balloon_from_phone, u.balloon_otp.clone(), u.balloon_opens_folder))
                            .unwrap_or((false, None, false))
                    });
                    if from_phone {
                        if let Some(code) = otp {
                            crate::clip::set_secret(&code);
                            shared().lock().unwrap().balloons.push(("Copied code".into(), code));
                            tray_update(hwnd, false);
                        }
                        return 0;
                    }
                    if folder { open_received() } else { show_pairing(hwnd) }
                }
                _ => {}
            }
            0
        }
        WM_COPYDATA => unsafe {
            let cd = lp as *const CopyData;
            if !cd.is_null() && (*cd).dw_data == COPYDATA_SEND && !(*cd).lp_data.is_null() && (*cd).cb_data > 0 {
                let bytes = std::slice::from_raw_parts((*cd).lp_data as *const u8, (*cd).cb_data as usize);
                if let Ok(text) = std::str::from_utf8(bytes) {
                    let files: Vec<std::path::PathBuf> = text
                        .lines()
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .map(std::path::PathBuf::from)
                        .filter(|p| p.is_file())
                        .collect();
                    if !files.is_empty() {
                        let count = files.len();
                        let sh = shared();
                        let mut s = sh.lock().unwrap();
                        s.outbox.extend(files);
                        let msg = if count == 1 {
                            "1 file ready to send to your phone.".to_string()
                        } else {
                            format!("{count} files ready to send to your phone.")
                        };
                        s.balloons.push(("Send to phone".into(), msg));
                        drop(s);
                        tray_update(hwnd, false);
                        return 1;
                    }
                }
            }
            0
        },
        m if m == WM_NOTIFY_BASE + NOTIFY_DISPLAY_OFF => unsafe {
            DefWindowProcW(hwnd, WM_SYSCOMMAND, SC_MONITORPOWER as usize, 2)
        },
        m if m >= WM_NOTIFY_BASE && m < WM_NOTIFY_BASE + 8 => {
            tray_update(hwnd, false);
            0
        }
        m if m == taskbar_created && m != 0 => {
            // Explorer restarted: our icon vanished, add it again.
            tray_update(hwnd, true);
            0
        }
        WM_SHOW_UI => {
            crate::ui::show(crate::ui::Tab::Chat);
            0
        }
        WM_COMMAND => {
            on_command(hwnd, wp & 0xFFFF);
            0
        }
        WM_DESTROY => {
            let n = nid(hwnd);
            unsafe {
                Shell_NotifyIconW(NIM_DELETE, &n);
                CLOSING.store(true, std::sync::atomic::Ordering::Relaxed);
                crate::ui::quit();
                PostQuitMessage(0);
            }
            // Guarantee process exit even if eframe's hidden viewport doesn't wake to process Close.
            std::thread::spawn(|| {
                std::thread::sleep(std::time::Duration::from_millis(400));
                std::process::exit(0);
            });
            0
        }
        _ => unsafe { DefWindowProcW(hwnd, msg, wp, lp) },
    }
}

pub fn run(shared: Arc<Mutex<Shared>>, on_hwnd: impl FnOnce(usize)) {
    unsafe {
        SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
        let inst = GetModuleHandleW(std::ptr::null());
        let class = w("PairUpTray");
        let wc = WNDCLASSW {
            style: 0,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: inst,
            hIcon: std::ptr::null_mut(),
            hCursor: std::ptr::null_mut(),
            hbrBackground: std::ptr::null_mut(),
            lpszMenuName: std::ptr::null(),
            lpszClassName: class.as_ptr(),
        };
        RegisterClassW(&wc);
        let size = GetSystemMetrics(SM_CXSMICON).max(16);
        UI.with(|ui| {
            *ui.borrow_mut() = Some(Ui {
                shared: shared.clone(),
                icon_idle: make_icon(size, (0x25, 0x63, 0xEB)),
                icon_connected: make_icon(size, (0x16, 0xA3, 0x4A)),
                icon_error: make_icon(size, (0xDC, 0x26, 0x26)),
                taskbar_created: RegisterWindowMessageW(w("TaskbarCreated").as_ptr()),
                shown_error: false,
                balloon_opens_folder: false,
                balloon_from_phone: false,
                balloon_otp: None,
            })
        });
        let hwnd = CreateWindowExW(
            0,
            class.as_ptr(),
            w("Pair Up").as_ptr(),
            0,
            0,
            0,
            0,
            0,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            inst,
            std::ptr::null(),
        );
        on_hwnd(hwnd as usize);
        // Elevated, Windows blocks messages from Explorer (lower integrity) unless allowed: the
        // icon's clicks and "TaskbarCreated" (Explorer restarted / started after us).
        let tc = UI.with(|ui| ui.borrow().as_ref().map(|u| u.taskbar_created).unwrap_or(0));
        for m in [WM_TRAY, tc] {
            if m != 0 {
                ChangeWindowMessageFilterEx(hwnd, m, MSGFLT_ALLOW, std::ptr::null_mut());
            }
        }
        tray_update(hwnd, true);

        let net = shared.clone();
        std::thread::Builder::new()
            .name("net".into())
            .spawn(move || server::run(net))
            .expect("spawn network thread");
        let streams = shared.clone();
        let _ = std::thread::Builder::new().name("streams".into()).spawn(move || crate::stream::run(streams));
        crate::update::start(shared.clone());
        // First start, or it was open when Pair Up restarted (never pop open on --autostart).
        let autostart = std::env::args().any(|a| a == ARG_AUTOSTART);
        if !autostart && crate::proto::test_port().is_none() && shared.lock().unwrap().cfg.setup != crate::setup::DONE {
            open_hub(hwnd, "#pair");
        }

        let mut msg: MSG = std::mem::zeroed();
        while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
    crate::bigcursor::set(false);
}

#[cfg(test)]
mod tests {
    // Machines without any network adapter must pass too: only the format is checked.
    #[test]
    fn lists_private_ips() {
        let ips = super::local_ips();
        println!("{ips:?}");
        for s in &ips {
            let ip: std::net::Ipv4Addr = s.split_whitespace().next().unwrap().parse().unwrap();
            assert!(ip.is_private(), "{s}");
        }
    }
    #[test]
    fn base64_matches() {
        assert_eq!(super::base64(b"hello"), "aGVsbG8=");
    }
    #[test]
    fn mac_format_and_find() {
        assert_eq!(super::mac_text([0xAA, 0xBB, 0xCC, 0x01, 0x02, 0x03]), "AA:BB:CC:01:02:03");
        // None is fine (no NIC); if one is found it must be a usable unicast MAC.
        if let Some(mac) = super::primary_mac() {
            println!("mac={}", super::mac_text(mac));
            assert!(mac != [0; 6] && mac[0] & 1 == 0);
        }
    }
    #[test]
    fn usb_tether_detection() {
        assert!(super::is_usb_tether("Remote NDIS based Internet Sharing Device"));
        assert!(super::is_usb_tether("UsbNcm Host Device"));
        assert!(!super::is_usb_tether("Intel(R) Wi-Fi 6 AX201 160MHz"));
        let nets = [(std::net::Ipv4Addr::new(192, 168, 42, 1), 24)];
        assert!(super::in_subnets(std::net::Ipv4Addr::new(192, 168, 42, 129), &nets));
        assert!(!super::in_subnets(std::net::Ipv4Addr::new(192, 168, 43, 1), &nets));
        assert!(super::in_subnets(std::net::Ipv4Addr::new(8, 8, 8, 8), &[(std::net::Ipv4Addr::new(1, 2, 3, 4), 0)]));
    }
    #[test]
    fn autostart_helpers() {
        assert_eq!(super::run_command(std::path::Path::new(r"C:\Program Files\Pair Up\PairUp.exe")), r#""C:\Program Files\Pair Up\PairUp.exe" --autostart"#);
        assert!(super::approved_bytes_say_disabled(&[3, 0, 0, 0]));
        assert!(!super::approved_bytes_say_disabled(&[2, 0, 0, 0]));
        assert!(!super::approved_bytes_say_disabled(&[]));
    }
}

//! Volume mixer stream (kind 28, v1.4.26): per-app volume and mute, master volume and mute, and
//! the default playback device, like the Windows volume mixer.
//!
//! Requests (one per frame) and replies:
//!   [0]                  list -> [0] master u8 (0..100), master mute u8,
//!                        app count u16, per app: pid u32, volume u8 (0..100), mute u8, name (u16 len + UTF-8)
//!                        (pid 0 = Windows system sounds; one row per process, all its sessions),
//!                        device count u8, per device: default u8, id (u16 len + UTF-8), name (u16 len + UTF-8)
//!   [1] pid u32 vol u8   app volume          -> [0] ok / [1] failed
//!   [2] pid u32 mute u8  app mute            -> [0] / [1]
//!   [3] vol u8           master volume       -> [0] / [1]
//!   [4] mute u8          master mute         -> [0] / [1]
//!   [5] id (UTF-8)       default playback device (console, multimedia and communications) -> [0] / [1]
//!   anything else        -> [1]

use crate::stream::Secure;
use std::collections::HashMap;
use windows::core::{Interface, GUID, IUnknown, HRESULT, PCWSTR, PWSTR};
use windows::Win32::Devices::FunctionDiscovery::PKEY_Device_FriendlyName;
use windows::Win32::Media::Audio::Endpoints::IAudioEndpointVolume;
use windows::Win32::Media::Audio::*;
use windows::Win32::System::Com::StructuredStorage::PropVariantToStringAlloc;
use windows::Win32::System::Com::*;

#[derive(Debug, Clone, PartialEq)]
pub struct App {
    pub pid: u32,
    pub volume: u8,
    pub muted: bool,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Device {
    pub default: bool,
    pub id: String,
    pub name: String,
}

fn enumerator() -> Option<IMMDeviceEnumerator> {
    unsafe { CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL).ok() }
}

fn default_device(en: &IMMDeviceEnumerator) -> Option<IMMDevice> {
    unsafe { en.GetDefaultAudioEndpoint(eRender, eConsole).ok() }
}

fn pwstr_take(p: PWSTR) -> String {
    if p.is_null() {
        return String::new();
    }
    let s = unsafe { p.to_string().unwrap_or_default() };
    unsafe { CoTaskMemFree(Some(p.as_ptr() as *const _)) };
    s
}

/// Every audio session on the default playback device: (pid, session volume control).
fn sessions(en: &IMMDeviceEnumerator) -> Vec<(u32, ISimpleAudioVolume)> {
    let mut out = Vec::new();
    unsafe {
        let Some(dev) = default_device(en) else { return out };
        let Ok(mgr) = dev.Activate::<IAudioSessionManager2>(CLSCTX_ALL, None) else { return out };
        let Ok(list) = mgr.GetSessionEnumerator() else { return out };
        let n = list.GetCount().unwrap_or(0);
        for i in 0..n {
            let Ok(ctl) = list.GetSession(i) else { continue };
            if ctl.GetState().is_ok_and(|s| s == AudioSessionStateExpired) {
                continue;
            }
            let Ok(ctl2) = ctl.cast::<IAudioSessionControl2>() else { continue };
            let pid = if ctl2.IsSystemSoundsSession() == HRESULT(0) { 0 } else { ctl2.GetProcessId().unwrap_or(0) };
            if let Ok(vol) = ctl.cast::<ISimpleAudioVolume>() {
                out.push((pid, vol));
            }
        }
    }
    out
}

fn master(en: &IMMDeviceEnumerator) -> Option<IAudioEndpointVolume> {
    unsafe { default_device(en)?.Activate(CLSCTX_ALL, None).ok() }
}

pub fn apps(en: &IMMDeviceEnumerator) -> Vec<App> {
    let names: HashMap<u32, String> = crate::tasks::snapshot().into_iter().collect();
    let mut out: Vec<App> = Vec::new();
    for (pid, vol) in sessions(en) {
        if out.iter().any(|a| a.pid == pid) {
            continue; // one row per app; changes apply to all its sessions
        }
        let (v, m) = unsafe { (vol.GetMasterVolume().unwrap_or(1.0), vol.GetMute().map(|b| b.as_bool()).unwrap_or(false)) };
        let name = if pid == 0 {
            "System sounds".to_string()
        } else {
            match names.get(&pid) {
                Some(n) => crate::tasks::display_name(n),
                None => continue, // the process already ended
            }
        };
        out.push(App { pid, volume: (v * 100.0).round().clamp(0.0, 100.0) as u8, muted: m, name });
    }
    // System sounds last, the rest by name.
    out.sort_by(|a, b| (a.pid == 0).cmp(&(b.pid == 0)).then(a.name.to_lowercase().cmp(&b.name.to_lowercase())));
    out
}

pub fn devices(en: &IMMDeviceEnumerator) -> Vec<Device> {
    let mut out = Vec::new();
    unsafe {
        let default_id = default_device(en).and_then(|d| d.GetId().ok()).map(pwstr_take).unwrap_or_default();
        let Ok(col) = en.EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE) else { return out };
        let n = col.GetCount().unwrap_or(0);
        for i in 0..n.min(32) {
            let Ok(dev) = col.Item(i) else { continue };
            let Ok(id) = dev.GetId().map(pwstr_take) else { continue };
            let name = dev
                .OpenPropertyStore(STGM_READ)
                .ok()
                .and_then(|ps| ps.GetValue(&PKEY_Device_FriendlyName).ok())
                .and_then(|pv| PropVariantToStringAlloc(&pv).ok())
                .map(pwstr_take)
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| "Speakers".into());
            out.push(Device { default: id == default_id, id, name });
        }
    }
    out
}

fn put_str(out: &mut Vec<u8>, s: &str) {
    let mut n = s.len().min(600);
    while !s.is_char_boundary(n) {
        n -= 1;
    }
    out.extend_from_slice(&(n as u16).to_le_bytes());
    out.extend_from_slice(&s.as_bytes()[..n]);
}

pub fn encode(master_vol: u8, master_mute: bool, apps: &[App], devices: &[Device]) -> Vec<u8> {
    let mut out = vec![0u8, master_vol, master_mute as u8];
    out.extend_from_slice(&(apps.len().min(u16::MAX as usize) as u16).to_le_bytes());
    for a in apps {
        out.extend_from_slice(&a.pid.to_le_bytes());
        out.push(a.volume.min(100));
        out.push(a.muted as u8);
        put_str(&mut out, &a.name);
    }
    out.push(devices.len().min(255) as u8);
    for d in devices.iter().take(255) {
        out.push(d.default as u8);
        put_str(&mut out, &d.id);
        put_str(&mut out, &d.name);
    }
    out
}

fn list(en: &IMMDeviceEnumerator) -> Vec<u8> {
    let (v, m) = master(en)
        .and_then(|e| unsafe {
            Some(((e.GetMasterVolumeLevelScalar().ok()? * 100.0).round() as u8, e.GetMute().ok()?.as_bool()))
        })
        .unwrap_or((0, false));
    encode(v, m, &apps(en), &devices(en))
}

fn set_app(en: &IMMDeviceEnumerator, pid: u32, f: impl Fn(&ISimpleAudioVolume) -> bool) -> bool {
    let mut any = false;
    for (p, vol) in sessions(en) {
        if p == pid {
            any |= f(&vol);
        }
    }
    any
}

/// Undocumented but stable since Windows 7 (used by the Windows sound settings, SoundSwitch,
/// EarTrumpet): IPolicyConfig::SetDefaultEndpoint, called through its vtable.
fn set_default_device(id: &str) -> bool {
    const CLSID_POLICY_CONFIG: GUID = GUID::from_u128(0x870af99c_171d_4f9e_af0d_e63df40c2bc9);
    const IID_POLICY_CONFIG: GUID = GUID::from_u128(0xf8679f50_850a_41cf_9c72_430f290290c8);
    /// IUnknown (3) + GetMixFormat .. SetPropertyValue (10) come before it.
    const SET_DEFAULT_ENDPOINT: usize = 13;
    let wide: Vec<u16> = id.encode_utf16().chain(Some(0)).collect();
    unsafe {
        let Ok(unk) = CoCreateInstance::<_, IUnknown>(&CLSID_POLICY_CONFIG, None, CLSCTX_ALL) else { return false };
        let mut raw: *mut core::ffi::c_void = std::ptr::null_mut();
        if unk.query(&IID_POLICY_CONFIG, &mut raw).is_err() || raw.is_null() {
            return false;
        }
        let policy = IUnknown::from_raw(raw); // released when dropped
        let vtbl = *(policy.as_raw() as *const *const usize);
        type SetDefault = unsafe extern "system" fn(*mut core::ffi::c_void, PCWSTR, ERole) -> HRESULT;
        let f: SetDefault = std::mem::transmute(*vtbl.add(SET_DEFAULT_ENDPOINT));
        let mut ok = true;
        for role in [eConsole, eMultimedia, eCommunications] {
            ok &= f(policy.as_raw(), PCWSTR(wide.as_ptr()), role).is_ok();
        }
        ok
    }
}

fn handle(en: &IMMDeviceEnumerator, req: &[u8]) -> Vec<u8> {
    let ok = |b: bool| vec![if b { 0 } else { 1 }];
    let pid = || req.get(1..5).map(|b| u32::from_le_bytes(b.try_into().unwrap()));
    match req.first() {
        Some(0) => list(en),
        Some(1) => match (pid(), req.get(5)) {
            (Some(p), Some(&v)) => ok(set_app(en, p, |s| unsafe {
                let r = s.SetMasterVolume(v.min(100) as f32 / 100.0, std::ptr::null()).is_ok();
                if v > 0 {
                    let _ = s.SetMute(false, std::ptr::null());
                }
                r
            })),
            _ => ok(false),
        },
        Some(2) => match (pid(), req.get(5)) {
            (Some(p), Some(&m)) => ok(set_app(en, p, |s| unsafe { s.SetMute(m != 0, std::ptr::null()).is_ok() })),
            _ => ok(false),
        },
        Some(3) => match (master(en), req.get(1)) {
            (Some(e), Some(&v)) => ok(unsafe {
                let r = e.SetMasterVolumeLevelScalar(v.min(100) as f32 / 100.0, std::ptr::null()).is_ok();
                if v > 0 {
                    let _ = e.SetMute(false, std::ptr::null());
                }
                r
            }),
            _ => ok(false),
        },
        Some(4) => match (master(en), req.get(1)) {
            (Some(e), Some(&m)) => ok(unsafe { e.SetMute(m != 0, std::ptr::null()).is_ok() }),
            _ => ok(false),
        },
        Some(5) => {
            let id = String::from_utf8_lossy(&req[1..]).to_string();
            // Only a device that is really there (the id comes from our own list).
            ok(devices(en).iter().any(|d| d.id == id) && set_default_device(&id))
        }
        _ => ok(false),
    }
}

pub fn serve(mut s: Secure) -> std::io::Result<()> {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
    }
    loop {
        let req = s.recv()?;
        // A fresh enumerator per request: the default device may have changed meanwhile.
        let reply = match enumerator() {
            Some(en) => handle(&en, &req),
            None => vec![1],
        };
        s.send(&reply)?;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_mixer() {
        let apps = vec![App { pid: 7, volume: 55, muted: true, name: "Spotify".into() }];
        let devs = vec![Device { default: true, id: "{x}".into(), name: "Speakers".into() }];
        let b = encode(40, false, &apps, &devs);
        assert_eq!(&b[..3], &[0, 40, 0]);
        assert_eq!(u16::from_le_bytes([b[3], b[4]]), 1);
        assert_eq!(u32::from_le_bytes(b[5..9].try_into().unwrap()), 7);
        assert_eq!(&b[9..11], &[55, 1]);
        assert_eq!(u16::from_le_bytes([b[11], b[12]]), 7);
        assert_eq!(&b[13..20], b"Spotify");
        assert_eq!(b[20], 1); // device count
        assert_eq!(b[21], 1); // default
    }
}

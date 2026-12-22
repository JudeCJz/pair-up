//! Start menu apps with their icons (stream kind 30): exactly what Windows lists under "All apps",
//! classic programs and Store apps alike.
//!
//! Requests on one open stream, one answer each:
//!   `[0]`                      -> `[0] count u16`, per app `name, id` (u16 len + UTF-8 each)
//!   `[1, size u8, n u8, n x id]`   icons -> `[0] n u8`, per id `len u32, PNG` (len 0 = none)
//!   `[2, id]`                  open it -> `[0]` / `[1]`
//!   `[3, size u8, n u8, n x hwnd u64]`  icons of open windows' programs, answered like 1
//! `[0xFF]` = turned off in the tray.

use crate::stream::Secure;
use windows::core::{Interface, HSTRING};
use windows::Win32::System::Com::{CoInitializeEx, CoTaskMemFree, CoUninitialize, COINIT_APARTMENTTHREADED};
use windows::Win32::UI::Shell::*;

struct App {
    name: String,
    id: String,
}

fn text(item: &IShellItem, form: SIGDN) -> Option<String> {
    unsafe {
        let p = item.GetDisplayName(form).ok()?;
        let s = p.to_string().ok();
        CoTaskMemFree(Some(p.0 as _));
        s
    }
}

fn list() -> Vec<App> {
    let mut v: Vec<App> = Vec::new();
    unsafe {
        let Ok(folder) = SHCreateItemFromParsingName::<_, _, IShellItem>(&HSTRING::from("shell:AppsFolder"), None) else { return v };
        let Ok(items) = folder.BindToHandler::<_, IEnumShellItems>(None, &BHID_EnumItems) else { return v };
        loop {
            let mut one = [None];
            let mut n = 0u32;
            if items.Next(&mut one, Some(&mut n)).is_err() || n == 0 {
                break;
            }
            let Some(it) = one[0].take() else { break };
            if let (Some(name), Some(id)) = (text(&it, SIGDN_NORMALDISPLAY), text(&it, SIGDN_PARENTRELATIVEPARSING)) {
                if !name.trim().is_empty() && !id.is_empty() {
                    v.push(App { name, id });
                }
            }
        }
    }
    v.sort_by_cached_key(|a| a.name.to_lowercase());
    v.truncate(2000);
    v
}

/// The icon Windows shows for a shell item, as PNG.
fn icon(parsing_name: &str, size: i32) -> Option<Vec<u8>> {
    unsafe {
        let item: IShellItem = SHCreateItemFromParsingName(&HSTRING::from(parsing_name), None).ok()?;
        let f: IShellItemImageFactory = item.cast().ok()?;
        let bmp = f.GetImage(windows::Win32::Foundation::SIZE { cx: size, cy: size }, SIIGBF_ICONONLY | SIIGBF_RESIZETOFIT).ok()?;
        crate::files::hbitmap_png(bmp.0 as _)
    }
}

fn put(out: &mut Vec<u8>, s: &str) {
    out.extend_from_slice(&(s.len().min(u16::MAX as usize) as u16).to_le_bytes());
    out.extend_from_slice(&s.as_bytes()[..s.len().min(u16::MAX as usize)]);
}

/// Opens through the running Explorer, so the app gets the user's normal rights even when
/// PC Remote runs as administrator.
fn open(id: &str) -> bool {
    // Only what the list offers: nothing else reaches Explorer's command line.
    list().iter().any(|a| a.id == id) && std::process::Command::new("explorer.exe").arg(format!("shell:AppsFolder\\{id}")).spawn().is_ok()
}

pub fn serve(mut s: Secure, allowed: bool) -> std::io::Result<()> {
    let com = unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) }.is_ok();
    let r = (|| loop {
        let req = s.recv()?;
        if !allowed {
            return s.send(&[0xFF]);
        }
        let mut r = crate::proto::Reader::new(&req);
        let mut out = vec![0u8];
        match r.u8() {
            Some(0) => {
                let v = list();
                out.extend_from_slice(&(v.len() as u16).to_le_bytes());
                for a in &v {
                    put(&mut out, &a.name);
                    put(&mut out, &a.id);
                }
            }
            Some(k @ (1 | 3)) => {
                let size = r.u8().unwrap_or(48).clamp(16, 128) as i32;
                let n = r.u8().unwrap_or(0).min(48);
                out.push(n);
                for _ in 0..n {
                    let what = if k == 1 {
                        r.u16().and_then(|l| r.take(l as usize)).map(|b| format!("shell:AppsFolder\\{}", String::from_utf8_lossy(b)))
                    } else {
                        r.u64().and_then(crate::winlist::program_of)
                    };
                    let png = what.and_then(|w| icon(&w, size)).unwrap_or_default();
                    out.extend_from_slice(&(png.len() as u32).to_le_bytes());
                    out.extend_from_slice(&png);
                }
            }
            Some(2) => {
                if !open(&String::from_utf8_lossy(r.rest())) {
                    out[0] = 1;
                }
            }
            _ => out[0] = 1,
        }
        s.send(&out)?;
    })();
    if com {
        unsafe { CoUninitialize() };
    }
    r
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lists_apps_with_icons() {
        unsafe {
            let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
        }
        let t = std::time::Instant::now();
        let v = list();
        println!("{} apps in {:?}: {:?}", v.len(), t.elapsed(), v.iter().take(8).map(|a| &a.name).collect::<Vec<_>>());
        assert!(v.len() > 5);
        let t = std::time::Instant::now();
        let got = v.iter().take(30).filter(|a| icon(&format!("shell:AppsFolder\\{}", a.id), 64).is_some_and(|p| p.starts_with(b"\x89PNG"))).count();
        println!("{got} of 30 icons in {:?}", t.elapsed());
        assert!(got * 10 >= v.len().min(30) * 8);
        assert!(!open("..\\evil"));
    }
}

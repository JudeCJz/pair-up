//! File transfer and browsing.
//! - phone → PC lands in Downloads\Pair Up
//! - PC → phone files wait in a queue (tray "Send a file to the phone…") until the phone picks them up
//! - the phone can list folders and download files (can be turned off in the tray menu)

use crate::stream::Secure;
use crate::{notify_ui, Shared, NOTIFY_REFRESH};
use std::fs::File;
use std::io::{BufWriter, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::UNIX_EPOCH;

const CHUNK: usize = 256 * 1024;

fn known_folder(id: &windows::core::GUID) -> Option<PathBuf> {
    use windows::Win32::UI::Shell::{SHGetKnownFolderPath, KF_FLAG_DEFAULT};
    unsafe {
        let p = SHGetKnownFolderPath(id, KF_FLAG_DEFAULT, None).ok()?;
        let s = p.to_string().ok();
        windows::Win32::System::Com::CoTaskMemFree(Some(p.0 as _));
        s.map(PathBuf::from)
    }
}

pub fn download_dir() -> PathBuf {
    use windows::Win32::UI::Shell::FOLDERID_Downloads;
    known_folder(&FOLDERID_Downloads)
        .unwrap_or_else(|| PathBuf::from(std::env::var("USERPROFILE").unwrap_or_default()).join("Downloads"))
        .join("Pair Up")
}

/// Keeps only a plain file name: no folders, no characters Windows rejects.
pub fn safe_name(raw: &str) -> String {
    let base = raw.rsplit(['/', '\\']).next().unwrap_or("");
    let cleaned: String = base
        .chars()
        .map(|c| if c.is_control() || "<>:\"|?*".contains(c) { '_' } else { c })
        .collect();
    let cleaned = cleaned.trim().trim_end_matches('.').to_string();
    if cleaned.is_empty() { "file".into() } else { cleaned }
}

/// photo.jpg → photo (2).jpg if it already exists.
pub fn unique(dir: &Path, name: &str) -> PathBuf {
    let p = dir.join(name);
    if !p.exists() {
        return p;
    }
    let (stem, ext) = match name.rsplit_once('.') {
        Some((s, e)) if !s.is_empty() => (s.to_string(), format!(".{e}")),
        _ => (name.to_string(), String::new()),
    };
    (2..).map(|i| dir.join(format!("{stem} ({i}){ext}"))).find(|p| !p.exists()).unwrap()
}

fn u16_str(out: &mut Vec<u8>, s: &str) {
    let b: Vec<u8> = s.as_bytes().iter().copied().take(u16::MAX as usize).collect();
    out.extend_from_slice(&(b.len() as u16).to_le_bytes());
    out.extend_from_slice(&b);
}

/// Upload. Frame 1: name_len u16, name, size u64[, dest_len u16, dest_dir]. Then data frames. Reply: [0] = saved.
pub fn receive(mut s: Secure, shared: &Arc<Mutex<Shared>>, from: &str, files_allowed: bool) -> std::io::Result<()> {
    let head = s.recv()?;
    let mut r = crate::proto::Reader::new(&head);
    let n = r.u16().unwrap_or(0) as usize;
    let name = safe_name(&String::from_utf8_lossy(r.take(n).unwrap_or(b"file")));
    let size = r.u64().unwrap_or(0);
    let dest_len = r.u16().unwrap_or(0) as usize;
    let custom_dest = if dest_len > 0 {
        if !files_allowed {
            let _ = s.send(&[0xFF]);
            return Ok(());
        }
        let raw = String::from_utf8_lossy(r.take(dest_len).unwrap_or(&[])).to_string();
        let p = PathBuf::from(&raw);
        if p.is_dir() {
            Some(p)
        } else {
            let _ = s.send(&[1]);
            return Ok(());
        }
    } else {
        None
    };

    let dir = custom_dest.clone().unwrap_or_else(download_dir);
    std::fs::create_dir_all(&dir)?;
    let path = unique(&dir, &name);
    let part = path.with_extension("part-pairup");
    let result = (|| -> std::io::Result<()> {
        let mut out = BufWriter::with_capacity(1 << 20, File::create(&part)?);
        let mut got = 0u64;
        while got < size {
            let chunk = s.recv()?;
            if chunk.is_empty() {
                return Err(std::io::Error::other("empty chunk"));
            }
            got += chunk.len() as u64;
            out.write_all(&chunk)?;
        }
        out.flush()
    })();
    if result.is_err() {
        let _ = std::fs::remove_file(&part);
        return result;
    }
    std::fs::rename(&part, &path)?;
    s.send(&[0])?;

    let where_saved = custom_dest
        .as_ref()
        .map(|p| p.display().to_string())
        .unwrap_or_else(|| "Downloads\\Pair Up".to_string());
    announce(shared, from, &path, &where_saved);
    Ok(())
}

/// The "Received from ..." notification.
pub fn announce(shared: &Arc<Mutex<Shared>>, from: &str, path: &Path, where_saved: &str) {
    let mut sh = shared.lock().unwrap();
    sh.last_received = Some(path.to_path_buf());
    sh.balloons.push((
        format!("Received from {from}"),
        format!("{} saved in {where_saved}. Click to open the folder.", path.file_name().unwrap_or_default().to_string_lossy()),
    ));
    drop(sh);
    notify_ui(NOTIFY_REFRESH);
}

fn send_chunks(s: &mut Secure, path: &Path) -> std::io::Result<()> {
    let mut f = File::open(path)?;
    let mut buf = vec![0u8; CHUNK];
    loop {
        let n = f.read(&mut buf)?;
        if n == 0 {
            return Ok(());
        }
        s.send(&buf[..n])?;
    }
}

/// Download queue. Frame: count u16. Per file: frame [name_len u16, name, size u64] then data frames.
pub fn send_pending(mut s: Secure, shared: &Arc<Mutex<Shared>>) -> std::io::Result<()> {
    let files: Vec<PathBuf> = std::mem::take(&mut shared.lock().unwrap().outbox);
    let files: Vec<(PathBuf, u64)> = files
        .into_iter()
        .filter_map(|p| std::fs::metadata(&p).ok().filter(|m| m.is_file()).map(|m| (p, m.len())))
        .collect();
    s.send(&(files.len() as u16).to_le_bytes())?;
    for (path, size) in &files {
        let mut head = Vec::new();
        u16_str(&mut head, &path.file_name().unwrap_or_default().to_string_lossy());
        head.extend_from_slice(&size.to_le_bytes());
        s.send(&head)?;
        send_chunks(&mut s, path)?;
    }
    if !files.is_empty() {
        notify_ui(NOTIFY_REFRESH);
    }
    Ok(())
}

/// Browse: one file. Frame [0, size u64] then data frames, or [1] if it can't be read.
pub fn send_file(mut s: Secure, path: &str) -> std::io::Result<()> {
    let p = Path::new(path);
    match std::fs::metadata(p) {
        Ok(m) if m.is_file() => {
            let mut head = vec![0u8];
            head.extend_from_slice(&m.len().to_le_bytes());
            s.send(&head)?;
            send_chunks(&mut s, p)
        }
        _ => s.send(&[1]),
    }
}

/// Browse: a folder (or the start page when `path` is empty).
fn drive_space(root: &str) -> (u64, u64) {
    let mut wide: Vec<u16> = root.encode_utf16().collect();
    wide.push(0);
    let mut free_avail: u64 = 0;
    let mut total: u64 = 0;
    let mut total_free: u64 = 0;
    let ok = unsafe {
        windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW(
            wide.as_ptr(),
            &mut free_avail,
            &mut total,
            &mut total_free,
        )
    };
    if ok != 0 { (total, free_avail) } else { (0, 0) }
}

/// Folder or not, size (drives: total), modified (unix s; drives: free), name, full path.
pub type Entry = (bool, u64, u64, String, String);

/// The start page: the user's folders and the drives.
pub fn start_folders() -> Vec<Entry> {
    use windows::Win32::UI::Shell::*;
    let mut entries = Vec::new();
    for (label, id) in [
        ("Desktop", FOLDERID_Desktop),
        ("Documents", FOLDERID_Documents),
        ("Downloads", FOLDERID_Downloads),
        ("Pictures", FOLDERID_Pictures),
        ("Videos", FOLDERID_Videos),
        ("Music", FOLDERID_Music),
    ] {
        if let Some(p) = known_folder(&id) {
            entries.push((true, 0, 0, label.to_string(), p.display().to_string()));
        }
    }
    let mask = unsafe { windows_sys::Win32::Storage::FileSystem::GetLogicalDrives() };
    for i in 0..26 {
        if mask & (1 << i) != 0 {
            let d = format!("{}:\\", (b'A' + i as u8) as char);
            let (total, free) = drive_space(&d);
            entries.push((true, total, free, format!("Drive {}", &d[..2]), d));
        }
    }
    entries
}

/// None for hidden system clutter (desktop.ini, $Recycle.Bin, ...).
pub fn listed(e: &std::fs::DirEntry, m: &std::fs::Metadata) -> Option<Entry> {
    let name = e.file_name().to_string_lossy().to_string();
    if name.starts_with('$') || name.eq_ignore_ascii_case("desktop.ini") || name.eq_ignore_ascii_case("thumbs.db") {
        return None;
    }
    let modified = m.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0);
    Some((m.is_dir(), if m.is_dir() { 0 } else { m.len() }, modified, name, e.path().display().to_string()))
}

/// Reply: [0] count u32, entries { dir u8, size u64, modified u64 (unix s), name, full path } or [1] on error.
pub fn list(path: &str) -> Vec<u8> {
    if path.is_empty() {
        return encode(start_folders());
    }
    let Ok(rd) = std::fs::read_dir(path) else { return vec![1] };
    let mut entries: Vec<Entry> = rd.flatten().take(5000).filter_map(|e| listed(&e, &e.metadata().ok()?)).collect();
    entries.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.3.to_lowercase().cmp(&b.3.to_lowercase())));
    encode(entries)
}

pub fn encode(entries: Vec<Entry>) -> Vec<u8> {
    let mut out = vec![0u8];
    out.extend_from_slice(&(entries.len() as u32).to_le_bytes());
    for (dir, size, modified, name, full) in entries {
        out.push(dir as u8);
        out.extend_from_slice(&size.to_le_bytes());
        out.extend_from_slice(&modified.to_le_bytes());
        u16_str(&mut out, &name);
        u16_str(&mut out, &full);
    }
    out
}

/// Largest single READ request (the phone's media player asks for small ranges anyway).
const MAX_READ: usize = 1 << 20;

/// v1.4.2, stream kind 14 READ: random access to one file, so the phone can play videos and
/// show pictures without downloading them. Reply [1] can't open, or [0, size u64, modified u64];
/// then per request [offset u64, len u32] one frame with up to `len` bytes (empty = past the end).
pub fn serve_read(mut s: Secure, path: &str) -> std::io::Result<()> {
    use std::io::{Seek, SeekFrom};
    let p = Path::new(path);
    let opened = std::fs::metadata(p).ok().filter(|m| m.is_file()).and_then(|m| File::open(p).ok().map(|f| (m, f)));
    let Some((meta, mut f)) = opened else { return s.send(&[1]) };
    let modified = meta.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0);
    let mut head = vec![0u8];
    head.extend_from_slice(&meta.len().to_le_bytes());
    head.extend_from_slice(&modified.to_le_bytes());
    s.send(&head)?;
    let mut buf = Vec::new();
    loop {
        let req = match s.recv() {
            Ok(r) => r,
            Err(_) => return Ok(()), // the phone closed it
        };
        if req.len() < 12 {
            return Ok(());
        }
        let offset = u64::from_le_bytes(req[0..8].try_into().unwrap());
        let len = (u32::from_le_bytes(req[8..12].try_into().unwrap()) as usize).clamp(1, MAX_READ);
        buf.resize(len, 0);
        let mut got = 0;
        if f.seek(SeekFrom::Start(offset)).is_ok() {
            while got < len {
                match f.read(&mut buf[got..]) {
                    Ok(0) => break,
                    Ok(n) => got += n,
                    Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
                    Err(e) => return Err(e),
                }
            }
        }
        s.send(&buf[..got])?;
    }
}

/// v1.4.2, stream kind 15 THUMB: per request [size u16, path] -> [0] + PNG, or [1] none.
/// Uses Windows' own thumbnails (pictures, videos, PDFs, anything Explorer can preview).
pub fn serve_thumbs(mut s: Secure) -> std::io::Result<()> {
    use windows::Win32::System::Com::{CoInitializeEx, CoUninitialize, COINIT_APARTMENTTHREADED};
    let com = unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) }.is_ok();
    let r = (|| loop {
        let req = match s.recv() {
            Ok(r) => r,
            Err(_) => return Ok(()),
        };
        if req.len() < 3 {
            return Ok(());
        }
        let size = u16::from_le_bytes([req[0], req[1]]).clamp(16, 512) as i32;
        let path = String::from_utf8_lossy(&req[2..]).to_string();
        match thumbnail_png(&path, size) {
            Some(png) => {
                let mut out = Vec::with_capacity(1 + png.len());
                out.push(0);
                out.extend_from_slice(&png);
                s.send(&out)?
            }
            None => s.send(&[1])?,
        }
    })();
    if com {
        unsafe { CoUninitialize() };
    }
    r
}

/// Windows' thumbnail of `path` (no generic file icons), at most `size` px, as PNG.
pub fn thumbnail_png(path: &str, size: i32) -> Option<Vec<u8>> {
    use windows::core::HSTRING;
    use windows::Win32::Foundation::SIZE;
    use windows::Win32::UI::Shell::{IShellItemImageFactory, SHCreateItemFromParsingName, SIIGBF_RESIZETOFIT, SIIGBF_THUMBNAILONLY};
    use windows_sys::Win32::Graphics::Gdi::*;
    if !Path::new(path).is_file() {
        return None;
    }
    let is_video = Path::new(path)
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| matches!(e.to_ascii_lowercase().as_str(), "mp4" | "m4v" | "mkv" | "webm" | "mov" | "avi" | "wmv" | "ts"))
        .unwrap_or(false);
    unsafe {
        let factory: IShellItemImageFactory = SHCreateItemFromParsingName(&HSTRING::from(path), None).ok()?;
        let hbmp = factory
            .GetImage(SIZE { cx: size, cy: size }, SIIGBF_THUMBNAILONLY)
            .or_else(|_| {
                if is_video {
                    factory.GetImage(SIZE { cx: size, cy: size }, SIIGBF_RESIZETOFIT)
                } else {
                    Err(windows::core::Error::from_thread())
                }
            })
            .ok()?;
        hbitmap_png(hbmp.0 as HBITMAP)
    }
}

/// A bitmap from the shell as PNG; frees it.
///
/// # Safety
/// `hbmp` must be a bitmap handle this call may take over.
pub unsafe fn hbitmap_png(hbmp: windows_sys::Win32::Graphics::Gdi::HBITMAP) -> Option<Vec<u8>> {
    use windows_sys::Win32::Graphics::Gdi::*;
    unsafe {
        let mut bm: BITMAP = std::mem::zeroed();
        let ok = GetObjectW(hbmp as HGDIOBJ, std::mem::size_of::<BITMAP>() as i32, &mut bm as *mut _ as *mut _) != 0;
        let (w, h) = (bm.bmWidth, bm.bmHeight.abs());
        if !ok || w <= 0 || h <= 0 || w > 2048 || h > 2048 {
            DeleteObject(hbmp as HGDIOBJ);
            return None;
        }
        let mut bi: BITMAPINFO = std::mem::zeroed();
        bi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
        bi.bmiHeader.biWidth = w;
        bi.bmiHeader.biHeight = -h; // top-down
        bi.bmiHeader.biPlanes = 1;
        bi.bmiHeader.biBitCount = 32;
        bi.bmiHeader.biCompression = BI_RGB;
        let mut px = vec![0u8; (w * h * 4) as usize];
        let dc = GetDC(std::ptr::null_mut());
        let rows = GetDIBits(dc, hbmp, 0, h as u32, px.as_mut_ptr() as *mut _, &mut bi, DIB_RGB_COLORS);
        ReleaseDC(std::ptr::null_mut(), dc);
        DeleteObject(hbmp as HGDIOBJ);
        if rows == 0 {
            return None;
        }
        Some(bgra_to_png(&mut px, w as u32, h as u32))
    }
}

/// Premultiplied BGRA (alpha all 0 = opaque bitmap) -> straight RGBA PNG.
fn bgra_to_png(px: &mut [u8], w: u32, h: u32) -> Vec<u8> {
    let opaque = px.chunks_exact(4).all(|p| p[3] == 0);
    for p in px.chunks_exact_mut(4) {
        p.swap(0, 2);
        if opaque {
            p[3] = 255;
        } else if p[3] > 0 && p[3] < 255 {
            let a = p[3] as u32;
            for c in &mut p[..3] {
                *c = ((*c as u32 * 255 + a / 2) / a).min(255) as u8;
            }
        }
    }
    let mut out = Vec::new();
    {
        let mut enc = png::Encoder::new(&mut out, w, h);
        enc.set_color(png::ColorType::Rgba);
        enc.set_depth(png::BitDepth::Eight);
        if let Ok(mut wr) = enc.write_header() {
            let _ = wr.write_image_data(px);
        }
    }
    out
}

/// Opens [path] in Windows File Explorer (folders directly, files selected in their folder).
pub fn open_in_explorer(path: &str) -> bool {
    if path.is_empty() {
        return false;
    }
    let p = std::path::Path::new(path);
    if !p.exists() {
        return false;
    }
    if p.is_dir() {
        std::process::Command::new("explorer.exe").arg(p).spawn().is_ok()
    } else {
        use std::os::windows::process::CommandExt;
        std::process::Command::new("explorer.exe")
            .raw_arg(format!("/select,\"{}\"", path.replace('"', "")))
            .spawn()
            .is_ok()
    }
}

/// Invokes Windows ShellExecuteW with the "open" verb.
fn shell_open(target: &str, args: Option<&str>, dir: Option<&str>) -> bool {
    let wide_target: Vec<u16> = target.encode_utf16().chain(Some(0)).collect();
    let wide_args: Option<Vec<u16>> = args
        .filter(|a| !a.is_empty())
        .map(|a| a.encode_utf16().chain(Some(0)).collect());
    let wide_dir: Option<Vec<u16>> = dir
        .filter(|d| !d.is_empty())
        .map(|d| d.encode_utf16().chain(Some(0)).collect());
    let open: Vec<u16> = "open".encode_utf16().chain(Some(0)).collect();
    unsafe {
        let rc = windows_sys::Win32::UI::Shell::ShellExecuteW(
            std::ptr::null_mut(),
            open.as_ptr(),
            wide_target.as_ptr(),
            wide_args.as_ref().map_or(std::ptr::null(), |v| v.as_ptr()),
            wide_dir.as_ref().map_or(std::ptr::null(), |v| v.as_ptr()),
            windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL,
        );
        rc as isize > 32
    }
}

/// Opens or runs [path] on the PC using Windows' default handler (ShellExecuteW).
pub fn launch_on_pc(path: &str) -> bool {
    if path.is_empty() {
        return false;
    }
    let p = std::path::Path::new(path);
    if !p.exists() {
        return false;
    }
    let dir_str = p.parent().map(|d| d.to_string_lossy().into_owned()).unwrap_or_default();
    shell_open(path, None, Some(&dir_str))
}

/// Opens an `http://` or `https://` URL in the PC's default browser.
pub fn open_url(url: &str) -> Result<(), String> {
    let trimmed = url.trim();
    let lower = trimmed.to_ascii_lowercase();
    if !(lower.starts_with("http://") || lower.starts_with("https://")) {
        return Err("URL must start with http:// or https://".into());
    }
    if shell_open(trimmed, None, None) {
        Ok(())
    } else {
        Err("Failed to open URL".into())
    }
}

/// Spawns a shell command on the PC via `cmd /C`.
pub fn run_cmd(cmd: &str) -> Result<(), String> {
    let trimmed = cmd.trim();
    if trimmed.is_empty() {
        return Err("Command is empty".into());
    }
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x08000000;
    std::process::Command::new("cmd")
        .raw_arg(format!("/C {trimmed}"))
        .creation_flags(CREATE_NO_WINDOW)
        .spawn()
        .map(|_| ())
        .map_err(|e| e.to_string())
}

fn collect_lnk_apps(dir: &Path, depth: usize, seen: &mut std::collections::HashSet<String>, out: &mut Vec<(String, String)>) {
    if depth > 4 {
        return;
    }
    let Ok(entries) = std::fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let p = entry.path();
        if p.is_dir() {
            collect_lnk_apps(&p, depth + 1, seen, out);
        } else if p.extension().and_then(|e| e.to_str()).is_some_and(|e| e.eq_ignore_ascii_case("lnk")) {
            let Some(stem) = p.file_stem().and_then(|s| s.to_str()) else { continue };
            let name = stem.trim().to_string();
            if name.is_empty() {
                continue;
            }
            if seen.insert(name.to_ascii_lowercase()) {
                out.push((name, p.to_string_lossy().into_owned()));
            }
        }
    }
}

/// Scans Start Menu Programs folders (depth <= 4) for `.lnk` shortcuts, returning up to 120
/// sorted, deduplicated entries as JSON `[{"name":"...","path":"..."}]`.
pub fn list_apps() -> String {
    let mut apps = Vec::new();
    let mut seen = std::collections::HashSet::new();
    for env_key in ["ProgramData", "APPDATA"] {
        if let Ok(base) = std::env::var(env_key) {
            let root = std::path::PathBuf::from(base)
                .join("Microsoft")
                .join("Windows")
                .join("Start Menu")
                .join("Programs");
            collect_lnk_apps(&root, 0, &mut seen, &mut apps);
        }
    }
    apps.sort_by(|a, b| a.0.to_ascii_lowercase().cmp(&b.0.to_ascii_lowercase()));
    apps.truncate(120);
    let items: Vec<String> = apps
        .iter()
        .map(|(name, path)| {
            format!(
                r#"{{"name":{},"path":{}}}"#,
                crate::server::json_str(name),
                crate::server::json_str(path),
            )
        })
        .collect();
    format!("[{}]", items.join(","))
}

/// Launches an application or shortcut with optional arguments via `ShellExecuteW`.
pub fn launch_app(path: &str, args: &str) -> Result<(), String> {
    let path = path.trim();
    if path.is_empty() {
        return Err("Path is empty".into());
    }
    let dir_str = Path::new(path)
        .parent()
        .map(|d| d.to_string_lossy().into_owned())
        .unwrap_or_default();
    let args_opt = if args.trim().is_empty() { None } else { Some(args) };
    if shell_open(path, args_opt, Some(&dir_str)) {
        Ok(())
    } else {
        Err("Failed to launch application".into())
    }
}

/// Switches Windows display projection mode or opens display settings.
pub fn set_display_mode(mode: &str) -> Result<(), String> {
    let flag = match mode.trim() {
        "clone" => "/clone",
        "extend" => "/extend",
        "internal" => "/internal",
        "external" => "/external",
        "settings" => {
            return if shell_open("ms-settings:display", None, None) {
                Ok(())
            } else {
                Err("Failed to open display settings".into())
            };
        }
        other => return Err(format!("Unknown display mode: {other}")),
    };
    if shell_open(r"C:\Windows\System32\DisplaySwitch.exe", Some(flag), None) {
        Ok(())
    } else {
        std::process::Command::new("DisplaySwitch.exe")
            .arg(flag)
            .spawn()
            .map(|_| ())
            .map_err(|e| e.to_string())
    }
}

/// Renames `old_path` to `new_name` in the same parent folder.
pub fn rename_entry(old_path: &str, new_name: &str) -> bool {
    if old_path.is_empty() || new_name.trim().is_empty() {
        return false;
    }
    let clean = safe_name(new_name);
    let src = Path::new(old_path);
    let Some(parent) = src.parent() else { return false };
    let dst = parent.join(clean);
    if src == dst || dst.exists() {
        return false;
    }
    std::fs::rename(src, dst).is_ok()
}

/// Deletes a file or folder (`remove_dir_all`) at `path`.
pub fn delete_entry(path: &str) -> bool {
    if path.is_empty() {
        return false;
    }
    let p = Path::new(path);
    if p.is_dir() {
        std::fs::remove_dir_all(p).is_ok()
    } else if p.exists() {
        std::fs::remove_file(p).is_ok()
    } else {
        false
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn png_conversion() {
        // One opaque-style pixel (alpha 0 everywhere = opaque bitmap) and its PNG decodes.
        let mut px = vec![10, 20, 30, 0, 40, 50, 60, 0];
        let png = super::bgra_to_png(&mut px, 2, 1);
        assert_eq!(&png[1..4], b"PNG");
        assert_eq!(px, vec![30, 20, 10, 255, 60, 50, 40, 255]);
        // Half-transparent premultiplied pixel is un-premultiplied.
        let mut px = vec![50, 50, 50, 128, 0, 0, 0, 255];
        super::bgra_to_png(&mut px, 2, 1);
        assert_eq!(px[0], 100);
        assert_eq!(px[3], 128);
    }

    #[test]
    fn real_picture_has_a_thumbnail() {
        use windows::Win32::System::Com::{CoInitializeEx, COINIT_APARTMENTTHREADED};
        let img = r"C:\Windows\Web\Wallpaper\Windows\img0.jpg";
        if !std::path::Path::new(img).is_file() {
            return; // not every Windows has it
        }
        let _ = unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) };
        let png = super::thumbnail_png(img, 128).expect("thumbnail");
        assert_eq!(&png[1..4], b"PNG");
    }

    #[test]
    fn missing_file_has_no_thumbnail() {
        assert!(super::thumbnail_png(r"C:\definitely\not\here.jpg", 128).is_none());
    }
}

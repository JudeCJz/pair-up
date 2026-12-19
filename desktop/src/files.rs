//! File transfer and browsing.
//! - phone → PC lands in Downloads\PC Remote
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
        .join("PC Remote")
}

/// Keeps only a plain file name: no folders, no characters Windows rejects.
fn safe_name(raw: &str) -> String {
    let base = raw.rsplit(['/', '\\']).next().unwrap_or("");
    let cleaned: String = base
        .chars()
        .map(|c| if c.is_control() || "<>:\"|?*".contains(c) { '_' } else { c })
        .collect();
    let cleaned = cleaned.trim().trim_end_matches('.').to_string();
    if cleaned.is_empty() { "file".into() } else { cleaned }
}

/// photo.jpg → photo (2).jpg if it already exists.
fn unique(dir: &Path, name: &str) -> PathBuf {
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

/// Upload. Frame 1: name_len u16, name, size u64. Then data frames. Reply: [0] = saved.
pub fn receive(mut s: Secure, shared: &Arc<Mutex<Shared>>, from: &str) -> std::io::Result<()> {
    let head = s.recv()?;
    let mut r = crate::proto::Reader::new(&head);
    let n = r.u16().unwrap_or(0) as usize;
    let name = safe_name(&String::from_utf8_lossy(r.take(n).unwrap_or(b"file")));
    let size = r.u64().unwrap_or(0);

    let dir = download_dir();
    std::fs::create_dir_all(&dir)?;
    let path = unique(&dir, &name);
    let part = path.with_extension("part-pcremote");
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

    let mut sh = shared.lock().unwrap();
    sh.last_received = Some(path.clone());
    sh.balloons.push((
        format!("Received from {from}"),
        format!("{} saved in Downloads\\PC Remote. Click to open the folder.", path.file_name().unwrap().to_string_lossy()),
    ));
    drop(sh);
    notify_ui(NOTIFY_REFRESH);
    Ok(())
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
/// Reply: [0] count u32, entries { dir u8, size u64, modified u64 (unix s), name, full path } or [1] on error.
pub fn list(path: &str) -> Vec<u8> {
    let mut entries: Vec<(bool, u64, u64, String, String)> = Vec::new();
    if path.is_empty() {
        use windows::Win32::UI::Shell::*;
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
                entries.push((true, 0, 0, format!("Drive {}", &d[..2]), d));
            }
        }
    } else {
        let Ok(rd) = std::fs::read_dir(path) else { return vec![1] };
        for e in rd.flatten().take(5000) {
            let Ok(m) = e.metadata() else { continue };
            let name = e.file_name().to_string_lossy().to_string();
            // Skip hidden system clutter (desktop.ini, $Recycle.Bin, …).
            if name.starts_with('$') || name.eq_ignore_ascii_case("desktop.ini") || name.eq_ignore_ascii_case("thumbs.db") {
                continue;
            }
            let modified = m.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0);
            entries.push((m.is_dir(), if m.is_dir() { 0 } else { m.len() }, modified, name, e.path().display().to_string()));
        }
        entries.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.3.to_lowercase().cmp(&b.3.to_lowercase())));
    }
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

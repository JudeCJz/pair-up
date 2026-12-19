//! File transfer: phone → PC lands in Downloads\PC Remote; PC → phone files wait in a queue
//! (tray "Send a file to the phone…") until the phone app picks them up.

use crate::{notify_ui, Shared, NOTIFY_REFRESH};
use std::fs::File;
use std::io::{BufWriter, Read, Write};
use std::net::TcpStream;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

pub fn download_dir() -> PathBuf {
    use windows::Win32::UI::Shell::{FOLDERID_Downloads, SHGetKnownFolderPath, KF_FLAG_DEFAULT};
    let base = unsafe {
        SHGetKnownFolderPath(&FOLDERID_Downloads, KF_FLAG_DEFAULT, None)
            .ok()
            .and_then(|p| {
                let s = p.to_string().ok();
                windows::Win32::System::Com::CoTaskMemFree(Some(p.0 as _));
                s
            })
    }
    .map(PathBuf::from)
    .unwrap_or_else(|| PathBuf::from(std::env::var("USERPROFILE").unwrap_or_default()).join("Downloads"));
    base.join("PC Remote")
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

/// Upload: name_len u16, name, size u64, bytes. Reply: 0 = ok.
pub fn receive(mut s: TcpStream, shared: &Arc<Mutex<Shared>>, from: &str) -> std::io::Result<()> {
    let mut b2 = [0u8; 2];
    s.read_exact(&mut b2)?;
    let mut name = vec![0u8; u16::from_le_bytes(b2) as usize];
    s.read_exact(&mut name)?;
    let mut b8 = [0u8; 8];
    s.read_exact(&mut b8)?;
    let size = u64::from_le_bytes(b8);

    let dir = download_dir();
    std::fs::create_dir_all(&dir)?;
    let name = safe_name(&String::from_utf8_lossy(&name));
    let path = unique(&dir, &name);
    let part = path.with_extension("part-pcremote");
    let result = (|| -> std::io::Result<()> {
        let mut out = BufWriter::with_capacity(1 << 20, File::create(&part)?);
        let copied = std::io::copy(&mut (&mut s).take(size), &mut out)?;
        out.flush()?;
        if copied != size {
            return Err(std::io::Error::other("connection closed early"));
        }
        Ok(())
    })();
    if result.is_err() {
        let _ = std::fs::remove_file(&part);
        return result;
    }
    std::fs::rename(&part, &path)?;
    s.write_all(&[0])?;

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

/// Download: count u16, then per file: name_len u16, name, size u64, bytes.
pub fn send_pending(mut s: TcpStream, shared: &Arc<Mutex<Shared>>) -> std::io::Result<()> {
    let files: Vec<PathBuf> = std::mem::take(&mut shared.lock().unwrap().outbox);
    let files: Vec<(PathBuf, u64)> = files
        .into_iter()
        .filter_map(|p| std::fs::metadata(&p).ok().filter(|m| m.is_file()).map(|m| (p, m.len())))
        .collect();
    s.write_all(&(files.len() as u16).to_le_bytes())?;
    for (path, size) in &files {
        let name = path.file_name().unwrap_or_default().to_string_lossy().to_string();
        s.write_all(&(name.len() as u16).to_le_bytes())?;
        s.write_all(name.as_bytes())?;
        s.write_all(&size.to_le_bytes())?;
        std::io::copy(&mut File::open(path)?, &mut s)?;
    }
    s.flush()?;
    if !files.is_empty() {
        notify_ui(NOTIFY_REFRESH);
    }
    Ok(())
}

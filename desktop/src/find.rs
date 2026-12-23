//! File search in a folder and everything below it (stream kind 37, v1.9), like the search box of
//! the Explorer: every word must be in the name, or the name fits a pattern with * and ?.
//!
//! Request: `folder length u16, folder ("" = the user's folders, then all drives), words`. Answers
//! while it looks: `0` and entries as in a folder listing (none = still at it), at the end
//! `1, more u8` (1 = there are more than [MAX]). The phone closes the stream to stop.

use crate::files::{encode, listed, start_folders, Entry};
use crate::stream::Secure;
use std::collections::VecDeque;
use std::os::windows::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::sync::{mpsc, Condvar, Mutex};
use std::time::{Duration, Instant};

const MAX: usize = 1000;
/// Links to other folders: following them would find things twice, or never end.
const REPARSE_POINT: u32 = 0x400;

pub struct Query {
    words: Vec<String>,
}

impl Query {
    pub fn new(s: &str) -> Query {
        Query { words: s.to_lowercase().split_whitespace().map(str::to_string).collect() }
    }

    pub fn fits(&self, name: &str) -> bool {
        let name = name.to_lowercase();
        self.words.iter().all(|w| {
            if w.contains(['*', '?']) { glob(&w.chars().collect::<Vec<_>>(), &name.chars().collect::<Vec<_>>()) } else { name.contains(w.as_str()) }
        })
    }
}

fn glob(p: &[char], n: &[char]) -> bool {
    let (mut i, mut j, mut star) = (0, 0, None);
    while j < n.len() {
        if i < p.len() && p[i] == '*' {
            star = Some((i, j));
            i += 1;
        } else if i < p.len() && (p[i] == '?' || p[i] == n[j]) {
            (i, j) = (i + 1, j + 1);
        } else if let Some((si, sj)) = star {
            star = Some((si, sj + 1));
            (i, j) = (si + 1, sj + 1);
        } else {
            return false;
        }
    }
    p[i..].iter().all(|c| *c == '*')
}

/// Folders that are big and seldom what someone looks for: after all others.
const LATE: [&str; 8] = ["windows", "program files", "program files (x86)", "programdata", "appdata", "node_modules", ".git", "$recycle.bin"];

fn late(name: &std::ffi::OsStr) -> bool {
    LATE.iter().any(|l| name.eq_ignore_ascii_case(l))
}

#[derive(Default)]
struct Jobs {
    /// First in, first out: nearest folders first, on all drives at once.
    near: VecDeque<PathBuf>,
    /// Last in, first out: keeps the list short in the big ones.
    late: Vec<PathBuf>,
    /// Folders being read, which may bring new ones.
    busy: usize,
    stop: bool,
}

/// Looks in all `roots` at the same time, nearest folders first, big system folders last. `found`
/// gets every hit and is called with None now and then; it returns false to stop.
pub fn walk(roots: Vec<PathBuf>, q: &Query, mut found: impl FnMut(Option<Entry>) -> bool) {
    use windows_sys::Win32::System::Threading::{GetCurrentThread, SetThreadPriority, THREAD_PRIORITY_BELOW_NORMAL};
    let threads = std::thread::available_parallelism().map_or(2, |n| n.get() / 2).clamp(2, 6);
    let jobs = Mutex::new(Jobs { near: roots.iter().cloned().collect(), ..Jobs::default() });
    let wake = Condvar::new();
    let (tx, rx) = mpsc::sync_channel::<Entry>(256);
    let (jobs, wake, roots) = (&jobs, &wake, &roots);
    std::thread::scope(|scope| {
        for _ in 0..threads {
            let tx = tx.clone();
            scope.spawn(move || {
                // A game or video on the PC goes first.
                unsafe { SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_BELOW_NORMAL) };
                loop {
                    let dir = {
                        let mut j = jobs.lock().unwrap();
                        loop {
                            if j.stop {
                                return;
                            }
                            if let Some(d) = j.near.pop_front().or_else(|| j.late.pop()) {
                                j.busy += 1;
                                break d;
                            }
                            if j.busy == 0 {
                                return;
                            }
                            j = wake.wait(j).unwrap();
                        }
                    };
                    let (mut near, mut last) = (Vec::new(), Vec::new());
                    let mut gone = false;
                    for e in std::fs::read_dir(&dir).into_iter().flatten().flatten() {
                        let Ok(m) = e.metadata() else { continue };
                        let name = e.file_name();
                        if m.is_dir() && m.file_attributes() & REPARSE_POINT == 0 {
                            let p = e.path();
                            // A root inside another one is searched once.
                            if !roots.contains(&p) {
                                if late(&name) { last.push(p) } else { near.push(p) }
                            }
                        }
                        if q.fits(&name.to_string_lossy()) {
                            if let Some(entry) = listed(&e, &m) {
                                if tx.send(entry).is_err() {
                                    gone = true;
                                    break;
                                }
                            }
                        }
                    }
                    let mut j = jobs.lock().unwrap();
                    j.busy -= 1;
                    j.stop |= gone;
                    // What lies in a late folder is late too.
                    let all_late = dir.iter().any(late) && !roots.iter().any(|r| *r == dir);
                    j.late.append(&mut last);
                    if all_late { j.late.append(&mut near) } else { j.near.extend(near) }
                    drop(j);
                    wake.notify_all();
                }
            });
        }
        drop(tx);
        loop {
            let hit = match rx.recv_timeout(Duration::from_millis(50)) {
                Ok(e) => Some(e),
                Err(mpsc::RecvTimeoutError::Timeout) => None,
                Err(mpsc::RecvTimeoutError::Disconnected) => break,
            };
            if !found(hit) {
                jobs.lock().unwrap().stop = true;
                wake.notify_all();
                break;
            }
        }
        drop(rx); // lets a thread that waits to hand over a hit go
    });
}

pub fn serve(mut s: Secure) -> std::io::Result<()> {
    let r = s.recv()?;
    let n = r.get(..2).map_or(0, |b| u16::from_le_bytes([b[0], b[1]]) as usize);
    let (Some(dir), Some(words)) = (r.get(2..2 + n), r.get(2 + n..)) else { return s.send(&[1, 0]) };
    let (dir, q) = (String::from_utf8_lossy(dir).to_string(), Query::new(&String::from_utf8_lossy(words)));
    if q.words.is_empty() {
        return s.send(&[1, 0]);
    }
    let roots = if dir.is_empty() { start_folders().into_iter().map(|e| PathBuf::from(e.4)).collect() } else { vec![Path::new(&dir).to_path_buf()] };
    let (mut batch, mut count, mut sent, mut result) = (Vec::new(), 0, Instant::now(), Ok(()));
    let mut more = false;
    walk(roots, &q, |hit| {
        if let Some(e) = hit {
            if count == MAX {
                more = true;
                return false;
            }
            count += 1;
            batch.push(e);
        }
        // The first hits at once, then in handfuls. An empty answer notices a phone that left.
        let pause = Duration::from_millis(if batch.is_empty() { 1000 } else if count < 20 { 60 } else { 250 });
        if sent.elapsed() > pause || batch.len() >= 100 {
            result = s.send(&encode(std::mem::take(&mut batch)));
            sent = Instant::now();
        }
        result.is_ok()
    });
    result?;
    if !batch.is_empty() {
        s.send(&encode(batch))?;
    }
    s.send(&[1, more as u8])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn big_system_folders_come_last() {
        let root = std::env::temp_dir().join(format!("pairup-late-{}", std::process::id()));
        for d in ["Windows/a/b", "z/y/x/w"] {
            std::fs::create_dir_all(root.join(d)).unwrap();
        }
        for i in 0..200 {
            std::fs::create_dir_all(root.join(format!("Windows/a/d{i}"))).unwrap();
            std::fs::write(root.join(format!("Windows/a/d{i}/hit.txt")), "x").unwrap();
        }
        std::fs::write(root.join("z/y/x/w/hit.txt"), "x").unwrap();
        let mut at = Vec::new();
        walk(vec![root.clone()], &Query::new("hit"), |e| {
            at.extend(e.map(|e| e.4.contains(r"\z\y")));
            true
        });
        assert_eq!(at.len(), 201);
        assert!(at.iter().position(|z| *z).unwrap() < 60);
        std::fs::remove_dir_all(root).unwrap();
    }

    /// `cargo test --release whole_pc -- --ignored --nocapture`
    #[test]
    #[ignore]
    fn whole_pc() {
        let t = Instant::now();
        let (mut n, mut first) = (0, None);
        let roots = start_folders().into_iter().map(|e| PathBuf::from(e.4)).collect();
        walk(roots, &Query::new(&std::env::var("FIND").unwrap_or("cargo.toml".into())), |e| {
            if e.is_some() {
                n += 1;
                first.get_or_insert(t.elapsed());
            }
            true
        });
        println!("{n} found, first after {first:?}, all after {:?}", t.elapsed());
    }

    #[test]
    fn words_and_patterns() {
        let f = |q: &str, n: &str| Query::new(q).fits(n);
        assert!(f("report 2026", "2026 Yearly REPORT.docx"));
        assert!(!f("report 2025", "2026 Yearly report.docx"));
        assert!(f("*.pdf", "a.b.PDF") && !f("*.pdf", "a.pdfx") && f("img_??.jpg", "IMG_07.jpg") && !f("img_??.jpg", "img_7.jpg"));
        assert!(f("*a*b*", "xxaxxb") && !f("*a*b", "xbxa"));
    }

    #[test]
    fn looks_below_nearest_first_and_stops() {
        let root = std::env::temp_dir().join(format!("pairup-find-{}", std::process::id()));
        std::fs::create_dir_all(root.join("a/b/notes")).unwrap();
        for f in ["a/b/notes/notes deep.txt", "a/notes.txt", "Notes top.txt", "other.txt"] {
            std::fs::write(root.join(f), "x").unwrap();
        }
        let mut names = Vec::new();
        walk(vec![root.clone()], &Query::new("notes"), |e| {
            names.extend(e.map(|e| e.3));
            true
        });
        // Several threads: only roughly nearest first.
        names.sort();
        assert_eq!(names, ["Notes top.txt", "notes", "notes deep.txt", "notes.txt"]);
        let mut n = 0;
        walk(vec![root.clone()], &Query::new("notes"), |e| {
            n += e.is_some() as u32;
            n < 2
        });
        assert_eq!(n, 2);
        // A folder searched already is not searched again as part of its drive.
        let mut n = 0;
        walk(vec![root.join("a"), root.clone()], &Query::new("notes"), |e| {
            n += e.is_some() as u32;
            true
        });
        assert_eq!(n, 4);
        std::fs::remove_dir_all(root).unwrap();
    }
}

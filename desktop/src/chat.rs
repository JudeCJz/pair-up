//! Chat between the phone, this PC and AI tools (v1.10): stream kinds 38 (messages) and 39 (media).
//!
//! The PC holds the history: `%APPDATA%\PairUp\chat\log.jsonl` (one JSON line per message or
//! deletion) and `chat\files\` for pictures, videos, sound and other files. The phone asks for
//! everything after the last message it has and then gets new ones as they happen. The local web
//! page (web.rs) and the MCP server (mcp.rs) use the same store, so all three see one conversation.
//!
//! Kind 38, phone first: `[1, since u64]`. PC answers every message after `since` as `[1] + JSON`,
//! `[7] + JSON list of deleted ids`, `[8]` (caught up), and then pushes on: `[1] + JSON` (a message),
//! `[3, id u64]` (deleted), `[2, client id u64, id u64]` (the PC took a message of the phone's),
//! `[6]` (keepalive, both ways). Phone: `[3, client id u64, text]` send, `[5, id u64]` delete.
//!
//! Kind 39, one job per stream. Phone: `[1] + JSON {name, mime, size, dur, caption}` upload; PC
//! `[0]` (go on) or `[1] + why`; the phone sends `size` bytes in frames, each answered `[2]`, an
//! empty frame cancels; PC ends with `[3, id u64]`. Or `[2, id u64, offset u64]` download: PC
//! `[0, size u64]` then data (each frame answered `[2]` by the phone) from `offset`, or `[1]`.

use crate::json::J;
use crate::proto::Reader;
use crate::stream::Secure;
use crate::{notify_ui, Shared, NOTIFY_REFRESH};
use std::collections::VecDeque;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// Largest file one message can carry.
pub const MAX_FILE: u64 = 1 << 30;
const MAX_TEXT: usize = 8000;
const HISTORY_FOR_PHONE: usize = 5000;

#[derive(Clone, Debug)]
pub struct Msg {
    pub id: u64,
    /// Unix milliseconds.
    pub ts: u64,
    /// "phone", "pc" or "ai".
    pub from: String,
    /// Name to show (the phone's name, the PC's name, the AI tool's name).
    pub who: String,
    /// "text", "image", "video", "audio" or "file".
    pub kind: String,
    pub text: String,
    /// Where the attachment is kept inside `chat\files` (never sent out).
    pub file: String,
    pub name: String,
    pub mime: String,
    pub size: u64,
    /// Length of sound or video in milliseconds, 0 when unknown.
    pub dur: u64,
}

impl Msg {
    pub fn to_json(&self) -> J {
        let mut o = J::obj().with("id", self.id).with("ts", self.ts).with("from", self.from.as_str()).with("who", self.who.as_str())
            .with("kind", self.kind.as_str()).with("text", self.text.as_str());
        if !self.file.is_empty() {
            o = o.with("name", self.name.as_str()).with("mime", self.mime.as_str()).with("size", self.size).with("dur", self.dur);
        }
        o
    }

    fn to_log(&self) -> J {
        let mut o = self.to_json();
        if !self.file.is_empty() {
            o = o.with("file", self.file.as_str());
        }
        o
    }

    fn from_log(j: &J) -> Option<Msg> {
        Some(Msg {
            id: j.n("id")?,
            ts: j.n("ts").unwrap_or(0),
            from: j.s("from")?.to_string(),
            who: j.s("who").unwrap_or("").to_string(),
            kind: j.s("kind").unwrap_or("text").to_string(),
            text: j.s("text").unwrap_or("").to_string(),
            file: j.s("file").unwrap_or("").to_string(),
            name: j.s("name").unwrap_or("").to_string(),
            mime: j.s("mime").unwrap_or("").to_string(),
            size: j.n("size").unwrap_or(0),
            dur: j.n("dur").unwrap_or(0),
        })
    }
}

struct Hub {
    msgs: Vec<Msg>,
    deleted: Vec<u64>,
    next: u64,
    loaded: bool,
}

static HUB: Mutex<Hub> = Mutex::new(Hub { msgs: Vec::new(), deleted: Vec::new(), next: 1, loaded: false });
static CV: Condvar = Condvar::new();
/// (phone, client id, message id) of the last texts taken from phones.
static RECENT: Mutex<VecDeque<(String, u64, u64)>> = Mutex::new(VecDeque::new());
static PHONES: AtomicUsize = AtomicUsize::new(0);

pub fn dir() -> PathBuf {
    std::env::var_os("PAIRUP_CHAT_DIR").map(PathBuf::from).unwrap_or_else(|| crate::config::dir().join("chat"))
}

pub fn files_dir() -> PathBuf {
    dir().join("files")
}

fn hub() -> MutexGuard<'static, Hub> {
    let mut h = HUB.lock().unwrap_or_else(|e| e.into_inner());
    if !h.loaded {
        h.loaded = true;
        if let Ok(text) = std::fs::read_to_string(dir().join("log.jsonl")) {
            for line in text.lines() {
                let Some(j) = J::parse(line) else { continue };
                if let Some(id) = j.n("del") {
                    h.msgs.retain(|m| m.id != id);
                    h.deleted.push(id);
                } else if let Some(m) = Msg::from_log(&j) {
                    h.next = h.next.max(m.id + 1);
                    h.msgs.push(m);
                }
            }
        }
    }
    h
}

/// Wakes everything waiting for news.
pub fn poke() {
    let _g = HUB.lock().unwrap_or_else(|e| e.into_inner());
    CV.notify_all();
}

fn log_line(j: &J) {
    let d = dir();
    let _ = std::fs::create_dir_all(&d);
    if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(d.join("log.jsonl")) {
        let _ = writeln!(f, "{j}");
    }
}

pub fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

/// An attachment already in `chat\files`.
pub struct Attach {
    pub stored: String,
    pub name: String,
    pub mime: String,
    pub size: u64,
    pub dur: u64,
}

pub fn add(from: &str, who: &str, kind: &str, text: &str, a: Option<Attach>) -> Msg {
    let text: String = text.chars().take(MAX_TEXT).collect();
    let who: String = who.chars().filter(|c| !c.is_control()).take(40).collect();
    let mut h = hub();
    let mut m = Msg {
        id: h.next,
        ts: now_ms(),
        from: from.to_string(),
        who,
        kind: kind.to_string(),
        text,
        file: String::new(),
        name: String::new(),
        mime: String::new(),
        size: 0,
        dur: 0,
    };
    if let Some(a) = a {
        m.file = a.stored;
        m.name = a.name;
        m.mime = a.mime;
        m.size = a.size;
        m.dur = a.dur;
    }
    h.next += 1;
    log_line(&m.to_log());
    h.msgs.push(m.clone());
    CV.notify_all();
    m
}

/// Removes a message and its file. `allow` decides by who sent it.
pub fn delete(id: u64, allow: impl Fn(&Msg) -> bool) -> bool {
    let mut h = hub();
    let Some(i) = h.msgs.iter().position(|m| m.id == id) else { return false };
    if !allow(&h.msgs[i]) {
        return false;
    }
    let m = h.msgs.remove(i);
    if !m.file.is_empty() {
        let _ = std::fs::remove_file(files_dir().join(&m.file));
    }
    h.deleted.push(id);
    log_line(&J::obj().with("del", id));
    CV.notify_all();
    true
}

pub fn get(id: u64) -> Option<Msg> {
    hub().msgs.iter().find(|m| m.id == id).cloned()
}

pub fn file_path(m: &Msg) -> Option<PathBuf> {
    (!m.file.is_empty()).then(|| files_dir().join(&m.file))
}

pub fn last_id() -> u64 {
    hub().msgs.last().map(|m| m.id).unwrap_or(0)
}

pub fn count() -> usize {
    hub().msgs.len()
}

pub fn deleted_count() -> usize {
    hub().deleted.len()
}

pub fn deleted_ids() -> Vec<u64> {
    hub().deleted.clone()
}

/// The newest `limit` messages (after = 0), or the first `limit` after `after`.
pub fn list(after: u64, limit: usize) -> Vec<Msg> {
    let h = hub();
    if after == 0 {
        let from = h.msgs.len().saturating_sub(limit);
        h.msgs[from..].to_vec()
    } else {
        h.msgs.iter().filter(|m| m.id > after).take(limit).cloned().collect()
    }
}

/// Waits until a message with an id above `after` that `want` accepts exists, or `dcount` deletions
/// are exceeded, or the time is up. Returns whether something is there.
pub fn wait(after: u64, dcount: usize, timeout: Duration, want: impl Fn(&Msg) -> bool) -> bool {
    let end = Instant::now() + timeout;
    let mut h = hub();
    loop {
        if h.msgs.iter().rev().take_while(|m| m.id > after).any(&want) || h.deleted.len() > dcount {
            return true;
        }
        let left = end.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return false;
        }
        h = CV.wait_timeout(h, left).unwrap_or_else(|e| e.into_inner()).0;
    }
}

/// Is a phone looking at the chat right now?
pub fn phone_live() -> bool {
    PHONES.load(Ordering::Relaxed) > 0
}

// ---- attachments -------------------------------------------------------------------------------

pub fn kind_of(name: &str, mime: &str) -> &'static str {
    let ext = ext_of(name);
    let e = ext.as_str();
    if (mime.starts_with("image/") && e != "svg") || matches!(e, "png" | "jpg" | "jpeg" | "gif" | "webp" | "bmp" | "heic" | "avif") {
        "image"
    } else if mime.starts_with("video/") || matches!(e, "mp4" | "webm" | "mkv" | "mov" | "3gp" | "avi" | "m4v") {
        "video"
    } else if mime.starts_with("audio/") || matches!(e, "mp3" | "wav" | "ogg" | "oga" | "m4a" | "aac" | "opus" | "flac" | "amr" | "3ga") {
        "audio"
    } else {
        "file"
    }
}

fn ext_of(name: &str) -> String {
    name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default()
}

/// The type a browser is told: only formats that cannot run code are shown inline, everything
/// else is a download. The second value is whether it may be shown in the page.
pub fn served_type(m: &Msg) -> (&'static str, bool) {
    match ext_of(&m.name).as_str() {
        "png" => ("image/png", true),
        "jpg" | "jpeg" => ("image/jpeg", true),
        "gif" => ("image/gif", true),
        "webp" => ("image/webp", true),
        "bmp" => ("image/bmp", true),
        "mp4" | "m4v" => ("video/mp4", true),
        "webm" => ("video/webm", true),
        "mov" => ("video/quicktime", true),
        "3gp" => ("video/3gpp", true),
        "mp3" => ("audio/mpeg", true),
        "wav" => ("audio/wav", true),
        "ogg" | "oga" | "opus" => ("audio/ogg", true),
        "m4a" => ("audio/mp4", true),
        "aac" => ("audio/aac", true),
        "flac" => ("audio/flac", true),
        _ => ("application/octet-stream", false),
    }
}

/// A free spot for a file that is still arriving.
pub fn new_part() -> std::io::Result<PathBuf> {
    let d = files_dir();
    std::fs::create_dir_all(&d)?;
    Ok(d.join(format!("{:016x}.part", crate::config::random_u64())))
}

/// Turns a finished part into a message. `kind` forces the type ("file" sends a picture as it is).
pub fn finish_part(part: &Path, from: &str, who: &str, name: &str, mime: &str, caption: &str, dur: u64, kind: Option<&str>) -> std::io::Result<Msg> {
    let size = std::fs::metadata(part)?.len();
    let clean = crate::files::safe_name(name);
    let stored = format!("{:016x}_{}", crate::config::random_u64(), clean);
    std::fs::rename(part, files_dir().join(&stored))?;
    let kind = kind.unwrap_or_else(|| kind_of(&clean, mime));
    Ok(add(from, who, kind, caption, Some(Attach { stored, name: clean, mime: mime.chars().take(80).collect(), size, dur })))
}

/// Copies a file of this PC into the chat.
pub fn add_local_file(from: &str, who: &str, src: &Path, caption: &str, kind: Option<&str>) -> std::io::Result<Msg> {
    let part = new_part()?;
    if let Err(e) = std::fs::copy(src, &part) {
        let _ = std::fs::remove_file(&part);
        return Err(e);
    }
    let name = src.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_else(|| "file".into());
    finish_part(&part, from, who, &name, "", caption, 0, kind)
}

/// Speaks `text` with the PC's own voice into a WAV file in the chat (nothing is played).
pub fn speech(text: &str, who: &str, caption: &str) -> Result<Msg, String> {
    use std::os::windows::process::CommandExt;
    let part = new_part().map_err(|e| e.to_string())?;
    let script = "Add-Type -AssemblyName System.Speech; $s = New-Object System.Speech.Synthesis.SpeechSynthesizer; \
                  $s.SetOutputToWaveFile($env:PU_OUT); $s.Speak($env:PU_TEXT); $s.Dispose()";
    let mut child = std::process::Command::new("powershell.exe")
        .args(["-NoProfile", "-NonInteractive", "-Command", script])
        .env("PU_TEXT", text)
        .env("PU_OUT", &part)
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .creation_flags(0x0800_0000) // no window
        .spawn()
        .map_err(|e| format!("Can't start the speech engine: {e}"))?;
    let end = Instant::now() + Duration::from_secs(60);
    loop {
        match child.try_wait() {
            Ok(Some(st)) if st.success() => break,
            Ok(Some(_)) | Err(_) => {
                let _ = std::fs::remove_file(&part);
                return Err("The PC's speech engine failed.".into());
            }
            Ok(None) if Instant::now() > end => {
                let _ = child.kill();
                let _ = std::fs::remove_file(&part);
                return Err("The PC's speech engine took too long.".into());
            }
            Ok(None) => std::thread::sleep(Duration::from_millis(50)),
        }
    }
    let dur = wav_ms(&part);
    let size = std::fs::metadata(&part).map(|m| m.len()).unwrap_or(0);
    if size < 100 {
        let _ = std::fs::remove_file(&part);
        return Err("The speech engine made no sound (no voice installed?).".into());
    }
    let m = finish_part(&part, "ai", who, "voice.wav", "audio/wav", caption, dur, None).map_err(|e| e.to_string())?;
    Ok(m)
}

fn wav_ms(p: &Path) -> u64 {
    let Ok(b) = std::fs::read(p) else { return 0 };
    if b.len() < 44 {
        return 0;
    }
    let rate = u32::from_le_bytes(b[28..32].try_into().unwrap()) as u64;
    if rate == 0 {
        return 0;
    }
    (b.len() as u64 - 44) * 1000 / rate
}

pub fn pc_name() -> String {
    std::env::var("COMPUTERNAME").unwrap_or_else(|_| "PC".into())
}

pub fn iso(ts_ms: u64) -> String {
    let secs = (ts_ms / 1000) as i64;
    let days = secs.div_euclid(86400);
    let rem = secs.rem_euclid(86400);
    // Civil date from days since 1970 (Howard Hinnant's algorithm).
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if m <= 2 { y + 1 } else { y };
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}Z", rem / 3600, rem % 3600 / 60, rem % 60)
}

/// Web addresses in a text, for AI tools that want them listed.
pub fn links(text: &str) -> Vec<String> {
    text.split_whitespace()
        .filter_map(|w| {
            let at = w.find("https://").or_else(|| w.find("http://"))?;
            Some(w[at..].trim_end_matches(['.', ',', ')', ']', '>', '"', '\'', ';', '!', '?']).to_string())
        })
        .collect()
}

pub fn tell_pc(shared: &Arc<Mutex<Shared>>, title: &str, text: &str) {
    shared.lock().unwrap().balloons.push((title.to_string(), text.chars().take(120).collect()));
    notify_ui(NOTIFY_REFRESH);
}

fn announce_phone_message(shared: &Arc<Mutex<Shared>>, m: &Msg) {
    static LAST: Mutex<Option<Instant>> = Mutex::new(None);
    {
        let mut l = LAST.lock().unwrap();
        if l.is_some_and(|t| t.elapsed() < Duration::from_secs(2)) {
            return;
        }
        *l = Some(Instant::now());
    }
    let body = match m.kind.as_str() {
        "text" => m.text.clone(),
        k => format!("[{k}] {}", if m.text.is_empty() { &m.name } else { &m.text }),
    };
    tell_pc(shared, &format!("Message from {}", m.who), &body);
}

// ---- stream kind 38 ----------------------------------------------------------------------------

struct Online;
impl Online {
    fn enter() -> Online {
        PHONES.fetch_add(1, Ordering::Relaxed);
        Online
    }
}
impl Drop for Online {
    fn drop(&mut self) {
        PHONES.fetch_sub(1, Ordering::Relaxed);
    }
}

fn frame(tag: u8, rest: &[u8]) -> Vec<u8> {
    let mut v = Vec::with_capacity(1 + rest.len());
    v.push(tag);
    v.extend_from_slice(rest);
    v
}

pub fn serve(mut s: Secure, shared: &Arc<Mutex<Shared>>, name: &str) -> std::io::Result<()> {
    let first = s.recv()?;
    let mut r = Reader::new(&first);
    if r.u8() != Some(1) {
        return Ok(());
    }
    let Some(since) = r.u64() else { return Ok(()) };
    let _online = Online::enter();

    let mut sent_id = since;
    let all = {
        let h = hub();
        let mut v: Vec<Msg> = h.msgs.iter().filter(|m| m.id > since).cloned().collect();
        if v.len() > HISTORY_FOR_PHONE {
            v.drain(..v.len() - HISTORY_FOR_PHONE);
        }
        v
    };
    for m in &all {
        s.send(&frame(1, m.to_json().to_string().as_bytes()))?;
        sent_id = m.id;
    }
    // A phone that is current has nothing in `all`: ids it holds stay.
    let mut dsent = {
        let dels = deleted_ids();
        let list = J::Arr(dels.iter().map(|d| J::from(*d)).collect());
        s.send(&frame(7, list.to_string().as_bytes()))?;
        dels.len()
    };
    s.send(&[8])?;

    let acks: Arc<Mutex<VecDeque<Vec<u8>>>> = Arc::new(Mutex::new(VecDeque::new()));
    let done = Arc::new(AtomicBool::new(false));
    let mut rx = s.try_clone()?;
    let (acks2, done2, shared2, who) = (acks.clone(), done.clone(), shared.clone(), name.to_string());
    std::thread::Builder::new().name("chat-in".into()).spawn(move || {
        while let Ok(m) = rx.recv() {
            let mut r = Reader::new(&m);
            match r.u8() {
                Some(3) => {
                    let (Some(cid), text) = (r.u64(), String::from_utf8_lossy(r.rest()).to_string()) else { continue };
                    if text.trim().is_empty() {
                        continue;
                    }
                    // A resend after a lost answer: the same client id from the same phone is the same message.
                    let (id, fresh) = {
                        let mut r = RECENT.lock().unwrap();
                        if let Some((_, _, id)) = r.iter().find(|(w, c, _)| *w == who && *c == cid) {
                            (*id, None)
                        } else {
                            let m = add("phone", &who, "text", &text, None);
                            r.push_back((who.clone(), cid, m.id));
                            if r.len() > 256 {
                                r.pop_front();
                            }
                            (m.id, Some(m))
                        }
                    };
                    if let Some(m) = fresh {
                        announce_phone_message(&shared2, &m);
                    }
                    let mut a = vec![2u8];
                    a.extend_from_slice(&cid.to_le_bytes());
                    a.extend_from_slice(&id.to_le_bytes());
                    acks2.lock().unwrap().push_back(a);
                    poke();
                }
                Some(5) => {
                    if let Some(id) = r.u64() {
                        delete(id, |_| true);
                    }
                }
                _ => {}
            }
        }
        done2.store(true, Ordering::Release);
        poke();
    })?;

    let result = (|| -> std::io::Result<()> {
        loop {
            let (news, dels) = {
                let mut h = hub();
                loop {
                    let news: Vec<Msg> = h.msgs.iter().rev().take_while(|m| m.id > sent_id).cloned().collect::<Vec<_>>().into_iter().rev().collect();
                    let dels = h.deleted[dsent.min(h.deleted.len())..].to_vec();
                    if !news.is_empty() || !dels.is_empty() || !acks.lock().unwrap().is_empty() || done.load(Ordering::Acquire) {
                        break (news, dels);
                    }
                    let (g, t) = CV.wait_timeout(h, Duration::from_secs(15)).unwrap_or_else(|e| e.into_inner());
                    h = g;
                    if t.timed_out() {
                        break (Vec::new(), Vec::new());
                    }
                }
            };
            if done.load(Ordering::Acquire) {
                return Ok(());
            }
            let mut sent_any = false;
            let pending: Vec<Vec<u8>> = acks.lock().unwrap().drain(..).collect();
            for a in pending {
                s.send(&a)?;
                sent_any = true;
            }
            for m in &news {
                s.send(&frame(1, m.to_json().to_string().as_bytes()))?;
                sent_id = m.id;
                sent_any = true;
            }
            for d in &dels {
                s.send(&frame(3, &d.to_le_bytes()))?;
                dsent += 1;
                sent_any = true;
            }
            if !sent_any {
                s.send(&[6])?;
            }
        }
    })();
    s.shutdown();
    result
}

// ---- stream kind 39 ----------------------------------------------------------------------------

fn refuse(s: &mut Secure, why: &str) -> std::io::Result<()> {
    s.send(&frame(1, why.as_bytes()))
}

pub fn media(mut s: Secure, shared: &Arc<Mutex<Shared>>, name: &str) -> std::io::Result<()> {
    let req = s.recv()?;
    match req.first() {
        Some(1) => upload(s, shared, name, &req[1..]),
        Some(2) => {
            let mut r = Reader::new(&req[1..]);
            let (Some(id), Some(offset)) = (r.u64(), r.u64()) else { return Ok(()) };
            let Some(m) = get(id) else { return s.send(&[1]) };
            let Some(path) = file_path(&m) else { return s.send(&[1]) };
            let Ok(f) = std::fs::File::open(&path) else { return s.send(&[1]) };
            let size = f.metadata().map(|x| x.len()).unwrap_or(0);
            let offset = offset.min(size);
            s.send(&frame(0, &size.to_le_bytes()))?;
            crate::transfer::pump(&mut s, f, offset, size - offset)
        }
        _ => Ok(()),
    }
}

fn upload(mut s: Secure, shared: &Arc<Mutex<Shared>>, from: &str, json: &[u8]) -> std::io::Result<()> {
    let Some(j) = J::parse(&String::from_utf8_lossy(json)) else { return Ok(()) };
    let size = j.n("size").unwrap_or(0);
    let name = j.s("name").unwrap_or("file").to_string();
    if size == 0 || size > MAX_FILE {
        return refuse(&mut s, "That file is empty or too big (1 GB at most).");
    }
    let part = match new_part() {
        Ok(p) => p,
        Err(e) => return refuse(&mut s, &format!("The PC can't store it: {e}")),
    };
    let mut out = match std::fs::File::create(&part) {
        Ok(f) => f,
        Err(e) => return refuse(&mut s, &format!("The PC can't store it: {e}")),
    };
    s.send(&[0])?;
    s.set_read_timeout(Some(Duration::from_secs(45)));
    let mut have = 0u64;
    while have < size {
        let chunk = match s.recv() {
            Ok(c) => c,
            Err(e) => {
                drop(out);
                let _ = std::fs::remove_file(&part);
                return Err(e);
            }
        };
        if chunk.is_empty() || have + chunk.len() as u64 > size {
            drop(out);
            let _ = std::fs::remove_file(&part);
            return Ok(());
        }
        if let Err(e) = out.write_all(&chunk) {
            drop(out);
            let _ = std::fs::remove_file(&part);
            return refuse(&mut s, &format!("The PC couldn't save it: {e}"));
        }
        have += chunk.len() as u64;
        s.send(&[2])?;
    }
    drop(out);
    let m = finish_part(&part, "phone", from, &name, j.s("mime").unwrap_or(""), j.s("caption").unwrap_or(""), j.n("dur").unwrap_or(0), None)?;
    s.send(&frame(3, &m.id.to_le_bytes()))?;
    announce_phone_message(shared, &m);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn iso_dates() {
        assert_eq!(iso(0), "1970-01-01T00:00:00Z");
        assert_eq!(iso(1_766_620_800_000), "2025-12-25T00:00:00Z");
    }

    #[test]
    fn kinds() {
        assert_eq!(kind_of("a.PNG", ""), "image");
        assert_eq!(kind_of("clip", "video/mp4"), "video");
        assert_eq!(kind_of("v.m4a", ""), "audio");
        assert_eq!(kind_of("x.html", "text/html"), "file");
    }

    #[test]
    fn link_list() {
        assert_eq!(links("see https://a.b/c, and (http://d.e)."), vec!["https://a.b/c", "http://d.e"]);
    }
}

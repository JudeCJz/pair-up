//! Automatic updates from GitHub releases.
//!
//! A check costs one small HTTPS request, 1 minute after start and then every 6 hours.
//!
//! An update is installed only when every step holds: the version is newer, the asset is
//! `PairUp.exe` under [REPO], its SHA-256 matches the digest GitHub publishes, the new exe
//! starts (`--update-test`), and no phone is connected. Then the new exe runs with
//! [ARG_APPLY]: it waits for this one to close, replaces the user's copy (and the lock screen
//! service copy when it has the rights), and starts Pair Up again.

use crate::{notify_ui, Shared, NOTIFY_REFRESH};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use windows_sys::Win32::Networking::WinHttp::*;

const REPO: &str = "JudeCJz/pair-up";
const ASSET: &str = "PairUp.exe";
pub const ARG_APPLY: &str = "--apply-update";
pub const ARG_TEST: &str = "--update-test";
const STAGED: &str = "PairUp-update.exe";
const MAX_JSON: usize = 1 << 20;
const MAX_EXE: usize = 64 << 20;
const HEALTHY_AFTER: Duration = Duration::from_secs(120);
const MAX_FAILED_STARTS: u32 = 3;
const STATE_FILE: &str = "update-state.txt";

static BUSY: AtomicBool = AtomicBool::new(false);

#[derive(Debug, Default, PartialEq)]
struct State {
    bad: Option<String>,
    pending: Option<String>,
    from: Option<String>,
    tries: u32,
}

impl State {
    fn parse(text: &str) -> State {
        let mut s = State::default();
        for line in text.lines() {
            let Some((k, v)) = line.split_once('=') else { continue };
            let v = v.trim();
            if v.is_empty() {
                continue;
            }
            match k.trim() {
                "bad" => s.bad = Some(v.to_string()),
                "pending" => s.pending = Some(v.to_string()),
                "from" => s.from = Some(v.to_string()),
                "tries" => s.tries = v.parse().unwrap_or(0),
                _ => {}
            }
        }
        s
    }

    fn format(&self) -> String {
        let mut out = String::new();
        if let Some(b) = &self.bad {
            out.push_str(&format!("bad={b}\n"));
        }
        if let Some(p) = &self.pending {
            out.push_str(&format!("pending={p}\n"));
        }
        if let Some(f) = &self.from {
            out.push_str(&format!("from={f}\n"));
        }
        if self.tries > 0 {
            out.push_str(&format!("tries={}\n", self.tries));
        }
        out
    }

    fn load() -> State {
        let p = state_path();
        std::fs::read_to_string(p).map(|t| State::parse(&t)).unwrap_or_default()
    }

    fn save(&self) {
        let p = state_path();
        if let Some(dir) = p.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        let text = self.format();
        if text.is_empty() {
            let _ = std::fs::remove_file(p);
        } else {
            let _ = std::fs::write(p, text);
        }
    }
}

fn state_path() -> PathBuf {
    crate::config::dir().join(STATE_FILE)
}

fn old_exe(target: &Path) -> PathBuf {
    target.with_extension("exe.old")
}

fn bad_exe(target: &Path) -> PathBuf {
    target.with_extension("exe.bad")
}

#[derive(Debug, PartialEq)]
struct Release {
    version: String,
    url: String,
    sha256: String,
}

fn w(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(Some(0)).collect()
}

struct Http(*mut core::ffi::c_void);
impl Drop for Http {
    fn drop(&mut self) {
        unsafe { WinHttpCloseHandle(self.0) };
    }
}

/// HTTPS GET (redirects stay HTTPS). None on any error or when longer than `max`.
fn get(url: &str, max: usize) -> Option<Vec<u8>> {
    let (host, path) = url.strip_prefix("https://")?.split_once('/')?;
    let open = |h: *mut core::ffi::c_void| (!h.is_null()).then_some(Http(h));
    unsafe {
        let ses = open(WinHttpOpen(
            w(concat!("PairUp/", env!("CARGO_PKG_VERSION"))).as_ptr(),
            WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
            std::ptr::null(),
            std::ptr::null(),
            0,
        ))?;
        WinHttpSetTimeouts(ses.0, 10_000, 10_000, 15_000, 30_000);
        let con = open(WinHttpConnect(ses.0, w(host).as_ptr(), 443, 0))?;
        let req = open(WinHttpOpenRequest(
            con.0,
            w("GET").as_ptr(),
            w(&format!("/{path}")).as_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            std::ptr::null(),
            WINHTTP_FLAG_SECURE,
        ))?;
        if WinHttpSendRequest(req.0, std::ptr::null(), 0, std::ptr::null(), 0, 0, 0) == 0
            || WinHttpReceiveResponse(req.0, std::ptr::null_mut()) == 0
        {
            return None;
        }
        let (mut status, mut n) = (0u32, 4u32);
        WinHttpQueryHeaders(
            req.0,
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            std::ptr::null(),
            &mut status as *mut u32 as *mut _,
            &mut n,
            std::ptr::null_mut(),
        );
        if status != 200 {
            return None;
        }
        let mut out = Vec::new();
        let mut buf = vec![0u8; 64 * 1024];
        loop {
            let mut got = 0u32;
            if WinHttpReadData(req.0, buf.as_mut_ptr() as *mut _, buf.len() as u32, &mut got) == 0 {
                return None;
            }
            if got == 0 {
                return Some(out);
            }
            out.extend_from_slice(&buf[..got as usize]);
            if out.len() > max {
                return None;
            }
        }
    }
}

fn parse(json: &str) -> Option<Release> {
    let root = crate::json::J::parse(json)?;
    let version = root.s("tag_name")?.trim_start_matches('v').to_string();
    let asset = root.get("assets")?.arr()?.iter().find(|a| a.s("name") == Some(ASSET))?;
    let url = asset.s("browser_download_url")?.to_string();
    let sha256 = asset.s("digest")?.strip_prefix("sha256:")?.to_lowercase();
    let ours = url.starts_with(&format!("https://github.com/{REPO}/releases/download/"))
        && url.ends_with(&format!("/{ASSET}"));
    (ours && sha256.len() == 64 && sha256.bytes().all(|b| b.is_ascii_hexdigit()))
        .then_some(Release { version, url, sha256 })
}

fn newer(a: &str, than: &str) -> bool {
    let nums = |s: &str| s.split('.').map(|p| p.parse::<u32>().ok()).collect::<Option<Vec<_>>>();
    matches!((nums(a), nums(than)), (Some(a), Some(b)) if a > b)
}

fn sha256_hex(data: &[u8]) -> String {
    use sha2::Digest;
    sha2::Sha256::digest(data).iter().map(|b| format!("{b:02x}")).collect()
}

/// Where the new exe waits: next to the service copy when we run elevated (only administrators
/// can write there, so nobody can swap it before it runs), else next to the user's copy.
fn staging() -> Option<PathBuf> {
    let base = if crate::tray::is_admin() && crate::unlock::service_installed() {
        crate::unlock::installed_exe()?
    } else {
        user_exe()?
    };
    Some(base.with_file_name(STAGED))
}

/// The user's own copy. Only a file named like ours is ever replaced (not a dev build).
fn user_exe() -> Option<PathBuf> {
    crate::tray::autostart_exe().filter(|p| p.file_name().is_some_and(|n| n.eq_ignore_ascii_case(ASSET)))
}

fn balloon(shared: &Arc<Mutex<Shared>>, title: &str, text: &str) {
    shared.lock().unwrap().balloons.push((title.into(), text.into()));
    notify_ui(NOTIFY_REFRESH);
}

/// Checks and installs. `manual` = asked for in the tray menu: says what happened.
fn run(shared: &Arc<Mutex<Shared>>, manual: bool) {
    let say = |t: &str| {
        if manual {
            balloon(shared, "Pair Up update", t);
        }
    };
    let json = get(&format!("https://api.github.com/repos/{REPO}/releases/latest"), MAX_JSON);
    let Some(rel) = json.and_then(|j| parse(&String::from_utf8_lossy(&j))) else {
        return say("Couldn't check for updates. Try again later.");
    };
    // Share the release version with connected phones so they can verify and update too
    // (even when this PC is already on the latest version).
    shared.lock().unwrap().update_hint = Some(rel.version.clone());
    if !newer(&rel.version, env!("CARGO_PKG_VERSION")) {
        return say(concat!("You have the newest version (", env!("CARGO_PKG_VERSION"), ")."));
    }
    if !manual && State::load().bad.as_deref() == Some(rel.version.as_str()) {
        return;
    }
    let (Some(staged), Some(target)) = (staging(), user_exe()) else {
        return say("This copy wasn't installed the usual way, so it can't update itself.");
    };
    say(&format!("Downloading version {}…", rel.version));
    let Some(exe) = get(&rel.url, MAX_EXE).filter(|d| sha256_hex(d) == rel.sha256) else {
        return say("The download failed or was damaged. Nothing was changed.");
    };
    if std::fs::write(&staged, &exe).is_err() {
        return say("Couldn't save the update.");
    }
    drop(exe);
    let starts = std::process::Command::new(&staged).arg(ARG_TEST).status().is_ok_and(|s| s.success());
    if !starts {
        let _ = std::fs::remove_file(&staged);
        return say("The new version doesn't start on this PC. Nothing was changed.");
    }
    // Never cut off a phone that is controlling this PC, or a terminal it left running.
    loop {
        let (busy, on) = {
            let sh = shared.lock().unwrap();
            (!sh.connected.is_empty() || crate::term::active(), sh.cfg.auto_update)
        };
        if manual || (on && !busy) {
            break;
        }
        if !on {
            let _ = std::fs::remove_file(&staged);
            return;
        }
        std::thread::sleep(Duration::from_secs(30));
    }
    let mut state = State::load();
    state.pending = Some(rel.version.clone());
    state.from = Some(env!("CARGO_PKG_VERSION").to_string());
    state.tries = 0;
    state.save();
    if std::process::Command::new(&staged).arg(ARG_APPLY).arg(&target).spawn().is_ok() {
        crate::tray::quit();
    } else {
        state.pending = None;
        state.from = None;
        state.tries = 0;
        state.save();
    }
}

/// Checks if the current version was just updated and rolls back to `PairUp.exe.old`
/// if it crashed too many times before proving healthy.
fn check_health_or_rollback(shared: &Arc<Mutex<Shared>>) -> bool {
    let cur = env!("CARGO_PKG_VERSION");
    let mut state = State::load();
    if state.pending.as_deref() != Some(cur) {
        return true;
    }
    let Some(target) = user_exe() else { return true };
    let old = old_exe(&target);
    state.tries = state.tries.saturating_add(1);
    state.save();
    if state.tries > MAX_FAILED_STARTS && old.is_file() {
        let bad = bad_exe(&target);
        let _ = std::fs::remove_file(&bad);
        // Windows lets a running process rename its own exe so the old copy can take its place.
        if std::fs::rename(&target, &bad).is_ok() && std::fs::rename(&old, &target).is_ok() {
            state.bad = Some(cur.to_string());
            state.pending = None;
            state.from = None;
            state.tries = 0;
            state.save();
            let _ = std::process::Command::new(&target).arg(crate::tray::ARG_AUTOSTART).spawn();
            crate::tray::quit();
            return false;
        }
        // Couldn't swap back: leave state untouched and keep running.
        let _ = std::fs::rename(&bad, &target);
        return true;
    }
    let sh = shared.clone();
    let _ = std::thread::Builder::new().name("update-watch".into()).spawn(move || {
        std::thread::sleep(HEALTHY_AFTER);
        let mut s = State::load();
        if s.pending.as_deref() == Some(cur) {
            let from = s.from.take();
            s.pending = None;
            s.tries = 0;
            s.save();
            if let Some(t) = user_exe() {
                let _ = std::fs::remove_file(old_exe(&t));
                let _ = std::fs::remove_file(bad_exe(&t));
            }
            if let Some(from) = from.as_deref() {
                balloon(&sh, "Pair Up updated", &format!("Updated from {from} to {cur}."));
            }
        }
    });
    true
}

fn run_once(shared: &Arc<Mutex<Shared>>, manual: bool) {
    if !BUSY.swap(true, Ordering::AcqRel) {
        run(shared, manual);
        BUSY.store(false, Ordering::Release);
    }
}

pub fn check_now(shared: Arc<Mutex<Shared>>) {
    let _ = std::thread::Builder::new().name("update-now".into()).spawn(move || run_once(&shared, true));
}

pub fn start(shared: Arc<Mutex<Shared>>) {
    if !check_health_or_rollback(&shared) {
        return;
    }
    let _ = std::thread::Builder::new().name("update".into()).spawn(move || {
        std::thread::sleep(Duration::from_secs(60));
        if let Some(p) = staging() {
            let _ = std::fs::remove_file(p); // left over from the update that started us
        }
        loop {
            if shared.lock().unwrap().cfg.auto_update {
                run_once(&shared, false);
            }
            std::thread::sleep(Duration::from_secs(6 * 3600));
        }
    });
}

/// [ARG_APPLY] mode: this is the new exe, running from its staging place.
pub fn apply(target: &Path) -> u32 {
    for _ in 0..100 {
        if !crate::tray::already_running() {
            break;
        }
        std::thread::sleep(Duration::from_millis(100));
    }
    let Ok(me) = std::env::current_exe() else { return 1 };
    let named = target.file_name().is_some_and(|n| n.eq_ignore_ascii_case(ASSET));
    let copied = named && replace(&me, target);
    if copied && crate::unlock::service_installed() && crate::tray::is_admin() {
        crate::unlock::install(); // also restarts the service with the new version
    }
    // Start again as a standard unprivileged user process.
    let _ = std::process::Command::new(target).arg(crate::tray::ARG_AUTOSTART).spawn();
    !copied as u32
}

/// Copies next to the target first, backs up the old exe, then swaps: a crash never leaves
/// half an exe behind, and `PairUp.exe.old` stays available for rollback until the new version
/// proves healthy.
fn replace(from: &Path, to: &Path) -> bool {
    let tmp = to.with_extension("new");
    let old = old_exe(to);
    for _ in 0..30 {
        if std::fs::copy(from, &tmp).is_ok() {
            if to.is_file() {
                let _ = std::fs::remove_file(&old);
                let _ = std::fs::rename(to, &old);
            }
            if std::fs::rename(&tmp, to).is_ok() {
                return true;
            }
            // Restore old exe if rename of the new one failed.
            if old.is_file() && !to.exists() {
                let _ = std::fs::rename(&old, to);
            }
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    let _ = std::fs::remove_file(&tmp);
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    fn json(url_repo: &str, digest: &str) -> String {
        format!(
            r#"{{"tag_name":"v1.5.0","assets":[{{"name":"PairUp.apk","digest":"sha256:{a}","browser_download_url":"https://x/PairUp.apk"}},{{"name":"PairUp.exe","size":1,"digest":"{digest}","browser_download_url":"https://github.com/{url_repo}/releases/download/v1.5.0/PairUp.exe"}}],"body":"\"name\":\"PairUp.exe\""}}"#,
            a = "a".repeat(64)
        )
    }

    #[test]
    fn reads_a_release() {
        let good = format!("sha256:{}", "b".repeat(64));
        let r = parse(&json(REPO, &good)).unwrap();
        assert_eq!((r.version.as_str(), r.sha256), ("1.5.0", "b".repeat(64)));
        assert!(parse(&json("evil/repo", &good)).is_none(), "other repos are refused");
        assert!(parse(&json(REPO, "")).is_none(), "no checksum, no update");
        assert!(parse("{}").is_none());
    }

    #[test]
    fn versions() {
        assert!(newer("1.5.0", "1.4.26"));
        assert!(newer("1.4.27", "1.4.26"));
        assert!(!newer("1.4.9", "1.4.26"));
        assert!(!newer("1.4.26", "1.4.26"));
        assert!(!newer("junk", "1.4.26"));
    }

    #[test]
    fn replaces_a_file() {
        let d = std::env::temp_dir().join(format!("pairup-upd-{}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        let (a, b) = (d.join("a.exe"), d.join(ASSET));
        std::fs::write(&a, b"new").unwrap();
        std::fs::write(&b, b"old").unwrap();
        assert!(replace(&a, &b));
        assert_eq!(std::fs::read(&b).unwrap(), b"new");
        assert_eq!(std::fs::read(old_exe(&b)).unwrap(), b"old");
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn state_round_trips() {
        let s = State {
            bad: Some("1.5.0".into()),
            pending: Some("1.5.1".into()),
            from: Some("1.4.9".into()),
            tries: 2,
        };
        assert_eq!(State::parse(&s.format()), s);
        assert_eq!(State::parse(""), State::default());
    }

    #[test]
    fn reads_pretty_reordered_release_json() {
        let good = "b".repeat(64);
        let j = format!(
            r#"{{
              "body": "\"name\":\"PairUp.exe\" fake",
              "assets": [
                {{
                  "browser_download_url": "https://github.com/{REPO}/releases/download/v2.2.0/PairUp.exe",
                  "digest": "sha256:{good}",
                  "name": "PairUp.exe"
                }}
              ],
              "tag_name": "v2.2.0"
            }}"#
        );
        let r = parse(&j).unwrap();
        assert_eq!((r.version.as_str(), r.sha256), ("2.2.0", good));
    }

    /// Needs internet: real HTTPS with a redirect and a real 404.
    #[test]
    #[ignore]
    fn downloads() {
        assert!(get("https://api.github.com/zen", 4096).is_some());
        let r = get("https://github.com/JudeCJz/dynamic-edge/releases/latest", 4 << 20);
        assert!(r.is_some_and(|b| b.len() > 1000));
        assert!(get("https://api.github.com/repos/JudeCJz/does-not-exist-x/releases/latest", 4096).is_none());
    }
}

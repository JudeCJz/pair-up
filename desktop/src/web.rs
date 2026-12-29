//! The PC's side of the chat (v1.10): a tiny web server that listens on this PC only (127.0.0.1).
//!
//! - `/` is the chat window (assets/chat.html). The tray opens it in the browser.
//! - `/api/...` is what that page uses: messages, sending, files, deleting.
//! - `/mcp` is the MCP endpoint for AI tools (mcp.rs).
//!
//! Nothing else may use it: every request needs the token from `%APPDATA%\PairUp\api.txt` (as a
//! bearer token, or as the cookie the page gets when the tray opens it), the Host header must be
//! this PC's loopback address (stops DNS rebinding), and page requests that change something must
//! carry a header a foreign web page can't add. Files are served with types that can't run code.

use crate::chat;
use crate::json::J;
use crate::Shared;
use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

const PAGE: &str = include_str!("../assets/chat.html");
const FIRST_PORT: u16 = 47801;

fn api_file() -> PathBuf {
    std::env::var_os("PAIRUP_API_FILE").map(PathBuf::from).unwrap_or_else(|| crate::config::dir().join("api.txt"))
}

/// Port and token of the running app, from api.txt (DPAPI-protected or legacy plaintext).
pub fn api_info() -> Option<(u16, String)> {
    let t = std::fs::read_to_string(api_file()).ok()?;
    let mut port = None;
    let mut token = None;
    for l in t.lines() {
        match l.split_once('=') {
            Some(("port", v)) => port = v.trim().parse().ok(),
            Some(("token", v)) => {
                let raw = v.trim();
                if raw.starts_with(crate::dpapi::PREFIX_USER) {
                    if let Some(mut plain) = crate::dpapi::unprotect_hex(raw) {
                        if let Ok(s) = std::str::from_utf8(&plain) {
                            if s.len() >= 32 {
                                token = Some(s.to_string());
                            }
                        }
                        crate::unlock::wipe(&mut plain);
                    }
                } else if raw.len() >= 32 {
                    token = Some(raw.to_string());
                }
            }
            _ => {}
        }
    }
    Some((port?, token?))
}

/// Address that opens the chat window in a browser (sets the cookie, then shows the chat).
pub fn chat_url() -> Option<String> {
    api_info().map(|(p, t)| format!("http://127.0.0.1:{p}/?t={t}"))
}

pub fn start(shared: Arc<Mutex<Shared>>) {
    let token = api_info().map(|x| x.1).unwrap_or_else(|| {
        let mut b = [0u8; 24];
        crate::config::random_bytes(&mut b);
        crate::crypto::hex(&b)
    });
    let first: u16 = std::env::var("PAIRUP_WEB_PORT").ok().and_then(|p| p.parse().ok()).unwrap_or(FIRST_PORT);
    let Some((listener, port)) = (first..first.saturating_add(10)).find_map(|p| TcpListener::bind(("127.0.0.1", p)).ok().map(|l| (l, p))) else { return };
    let f = api_file();
    if let Some(d) = f.parent() {
        let _ = std::fs::create_dir_all(d);
    }
    let stored_token = crate::dpapi::protect_hex(token.as_bytes(), false).unwrap_or_else(|| token.clone());
    let _ = std::fs::write(&f, format!("port={port}\ntoken={stored_token}\n"));
    let _ = std::thread::Builder::new().name("web".into()).spawn(move || {
        for c in listener.incoming().flatten() {
            let (sh, tk) = (shared.clone(), token.clone());
            let _ = std::thread::Builder::new().name("web-conn".into()).spawn(move || {
                let _ = serve(c, &sh, port, &tk);
            });
        }
    });
}

struct Req {
    method: String,
    path: String,
    query: HashMap<String, String>,
    headers: HashMap<String, String>,
    /// Body bytes that arrived together with the head.
    early: Vec<u8>,
}

impl Req {
    fn h(&self, k: &str) -> &str {
        self.headers.get(k).map(String::as_str).unwrap_or("")
    }
    fn q(&self, k: &str) -> &str {
        self.query.get(k).map(String::as_str).unwrap_or("")
    }
    fn len(&self) -> u64 {
        self.h("content-length").parse().unwrap_or(0)
    }
}

fn unescape(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'%' if i + 2 < b.len() => {
                if let (Some(h), Some(l)) = ((b[i + 1] as char).to_digit(16), (b[i + 2] as char).to_digit(16)) {
                    out.push((h * 16 + l) as u8);
                    i += 3;
                    continue;
                }
                out.push(b'%');
                i += 1;
            }
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            c => {
                out.push(c);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).to_string()
}

fn read_head(c: &mut TcpStream) -> Option<Req> {
    let mut buf = Vec::new();
    let mut tmp = [0u8; 4096];
    let end = loop {
        if let Some(p) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break p;
        }
        if buf.len() > 32 * 1024 {
            return None;
        }
        let n = c.read(&mut tmp).ok()?;
        if n == 0 {
            return None;
        }
        buf.extend_from_slice(&tmp[..n]);
    };
    let head = String::from_utf8_lossy(&buf[..end]).to_string();
    let early = buf[end + 4..].to_vec();
    let mut lines = head.lines();
    let mut first = lines.next()?.split_whitespace();
    let (method, target) = (first.next()?.to_string(), first.next()?.to_string());
    let (path, qs) = target.split_once('?').unwrap_or((&target, ""));
    let query = qs.split('&').filter_map(|kv| kv.split_once('=')).map(|(k, v)| (unescape(k), unescape(v))).collect();
    let headers = lines.filter_map(|l| l.split_once(':')).map(|(k, v)| (k.trim().to_ascii_lowercase(), v.trim().to_string())).collect();
    Some(Req { method, path: unescape(path), query, headers, early })
}

fn respond(c: &mut TcpStream, status: &str, ctype: &str, extra: &str, body: &[u8]) -> std::io::Result<()> {
    let head = format!(
        "HTTP/1.1 {status}\r\nContent-Type: {ctype}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n{extra}\r\n",
        body.len()
    );
    c.write_all(head.as_bytes())?;
    c.write_all(body)
}

fn json(c: &mut TcpStream, status: &str, j: &J) -> std::io::Result<()> {
    respond(c, status, "application/json; charset=utf-8", "", j.to_string().as_bytes())
}

fn fail(c: &mut TcpStream, status: &str, why: &str) -> std::io::Result<()> {
    json(c, status, &J::obj().with("error", why))
}

fn same(a: &str, b: &str) -> bool {
    a.len() == b.len() && a.bytes().zip(b.bytes()).fold(0u8, |d, (x, y)| d | (x ^ y)) == 0
}

fn cookie<'a>(h: &'a str, name: &str) -> Option<&'a str> {
    h.split(';').filter_map(|p| p.trim().split_once('=')).find(|(k, _)| *k == name).map(|(_, v)| v)
}

/// Reads up to `max` bytes of body.
fn body(c: &mut TcpStream, r: &Req, max: u64) -> Option<Vec<u8>> {
    let n = r.len();
    if n > max {
        return None;
    }
    let mut b = r.early.clone();
    b.truncate(n as usize);
    let mut tmp = [0u8; 16 * 1024];
    while (b.len() as u64) < n {
        let k = c.read(&mut tmp).ok()?;
        if k == 0 {
            return None;
        }
        b.extend_from_slice(&tmp[..k.min(n as usize - b.len())]);
    }
    Some(b)
}

fn serve(mut c: TcpStream, shared: &Arc<Mutex<Shared>>, port: u16, token: &str) -> std::io::Result<()> {
    c.set_read_timeout(Some(Duration::from_secs(30)))?;
    let Some(r) = read_head(&mut c) else { return Ok(()) };

    // Only this PC's own address as the host name: a web page can't point its own name at us.
    let host = r.h("host").to_ascii_lowercase();
    if host != format!("127.0.0.1:{port}") && host != format!("localhost:{port}") {
        return fail(&mut c, "403 Forbidden", "wrong host");
    }
    let bearer = r.h("authorization").strip_prefix("Bearer ").map(str::trim).filter(|t| same(t, token)).is_some();
    let by_cookie = cookie(r.h("cookie"), "pu").is_some_and(|t| same(t, token));

    // The tray's link: sets the cookie and shows the page.
    if r.method == "GET" && r.path == "/" && !r.q("t").is_empty() {
        if !same(r.q("t"), token) {
            return fail(&mut c, "401 Unauthorized", "bad token");
        }
        let extra = format!("Set-Cookie: pu={token}; Path=/; HttpOnly; SameSite=Strict\r\nLocation: /\r\n");
        return respond(&mut c, "302 Found", "text/plain", &extra, b"");
    }
    if !bearer && !by_cookie {
        let page = "Open the chat from the Pair Up tray menu (Open chat).";
        return respond(&mut c, "401 Unauthorized", "text/plain; charset=utf-8", "", page.as_bytes());
    }
    // A page of ours sets this header; another site can't without the browser asking us first.
    if !bearer && r.method != "GET" {
        let origin = r.h("origin");
        if r.h("x-pu").is_empty() || (!origin.is_empty() && origin.to_ascii_lowercase() != format!("http://{host}")) {
            return fail(&mut c, "403 Forbidden", "not from the chat page");
        }
    }

    match (r.method.as_str(), r.path.as_str()) {
        ("GET", "/") => {
            let csp = "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' data:; \
                       media-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\nX-Frame-Options: DENY\r\n";
            respond(&mut c, "200 OK", "text/html; charset=utf-8", csp, PAGE.as_bytes())
        }
        ("POST", "/mcp") if bearer => {
            let Some(b) = body(&mut c, &r, 8 << 20) else { return fail(&mut c, "413 Payload Too Large", "too big") };
            match crate::mcp::handle(shared, &String::from_utf8_lossy(&b)) {
                Some(a) => respond(&mut c, "200 OK", "application/json", "", a.as_bytes()),
                None => respond(&mut c, "202 Accepted", "text/plain", "", b""),
            }
        }
        ("POST", "/mcp") => fail(&mut c, "401 Unauthorized", "MCP needs the bearer token"),
        ("GET", "/api/state") => json(&mut c, "200 OK", &state(shared)),
        ("GET", "/api/hub/status") => json(&mut c, "200 OK", &hub_status(shared)),
        ("GET", "/api/hub/qr") => json(&mut c, "200 OK", &hub_qr(shared)),
        ("POST", "/api/hub/setting") => {
            let Some(b) = body(&mut c, &r, 8192) else { return fail(&mut c, "413 Payload Too Large", "too big") };
            let Some(j) = J::parse(&String::from_utf8_lossy(&b)) else { return fail(&mut c, "400 Bad Request", "bad json") };
            apply_hub_setting(shared, &j);
            json(&mut c, "200 OK", &hub_status(shared))
        }
        ("POST", "/api/hub/action") => {
            let Some(b) = body(&mut c, &r, 4096) else { return fail(&mut c, "413 Payload Too Large", "too big") };
            let Some(j) = J::parse(&String::from_utf8_lossy(&b)) else { return fail(&mut c, "400 Bad Request", "bad json") };
            let res = run_hub_action(shared, j.s("action").unwrap_or(""));
            json(&mut c, "200 OK", &res)
        }
        ("GET", "/api/poll") => {
            let after: u64 = r.q("after").parse().unwrap_or(0);
            let dc: usize = r.q("dc").parse().unwrap_or(0);
            let limit: usize = r.q("limit").parse().unwrap_or(200).clamp(1, 1000);
            let wait: u64 = r.q("wait").parse().unwrap_or(0).min(25);
            if wait > 0 {
                chat::wait(after, dc, Duration::from_secs(wait), |_| true);
            }
            let msgs = chat::list(after, limit);
            let mut st = state(shared);
            if let J::Obj(o) = &mut st {
                o.push(("messages".into(), J::Arr(msgs.iter().map(|m| m.to_json()).collect())));
                o.push(("deleted".into(), J::Arr(chat::deleted_ids().into_iter().map(J::from).collect())));
            }
            json(&mut c, "200 OK", &st)
        }
        ("POST", "/api/send") => {
            let Some(b) = body(&mut c, &r, 1 << 20) else { return fail(&mut c, "413 Payload Too Large", "too big") };
            let text = J::parse(&String::from_utf8_lossy(&b)).and_then(|j| j.s("text").map(str::to_string)).unwrap_or_default();
            if text.trim().is_empty() {
                return fail(&mut c, "400 Bad Request", "empty");
            }
            let m = chat::add("pc", &chat::pc_name(), "text", &text, None);
            json(&mut c, "200 OK", &m.to_json())
        }
        ("POST", "/api/upload") => upload(&mut c, &r),
        ("POST", "/api/delete") => {
            let Some(b) = body(&mut c, &r, 4096) else { return fail(&mut c, "413 Payload Too Large", "too big") };
            let id = J::parse(&String::from_utf8_lossy(&b)).and_then(|j| j.n("id")).unwrap_or(0);
            let ok = chat::delete(id, |_| true);
            json(&mut c, "200 OK", &J::obj().with("deleted", ok))
        }
        ("GET", p) if p.starts_with("/api/file/") => file(&mut c, &r, p.trim_start_matches("/api/file/").parse().unwrap_or(0)),
        _ => fail(&mut c, "404 Not Found", "not found"),
    }
}

fn state(shared: &Arc<Mutex<Shared>>) -> J {
    let (names, ai) = {
        let s = shared.lock().unwrap();
        (s.connected.clone(), s.cfg.ai_mode)
    };
    J::obj()
        .with("pc", chat::pc_name())
        .with("phone_connected", !names.is_empty())
        .with("phone_name", names.first().cloned().unwrap_or_default())
        .with("phone_chat_open", chat::phone_live())
        .with("ai", ai as u64)
        .with("last", chat::last_id())
        .with("dc", chat::deleted_count())
}

fn hub_status(shared: &Arc<Mutex<Shared>>) -> J {
    let autostart = crate::tray::autostart_enabled();
    let lock_installed = crate::unlock::service_installed();
    let lock_current = lock_installed && crate::unlock::copy_is_current();
    let firewall_ok = crate::setup::is_reachable();
    let ips = crate::tray::local_ips();
    let s = shared.lock().unwrap();
    let mut seen_names = std::collections::HashSet::new();
    let mut devices: Vec<J> = Vec::new();
    for d in s.cfg.devices.iter().rev() {
        let norm = crate::config::normalize_device_name(&d.name);
        if seen_names.insert(norm) {
            devices.push(J::obj().with("token", d.token.to_string()).with("name", d.name.clone()));
        }
    }
    devices.reverse();
    J::obj()
        .with("pc", chat::pc_name())
        .with("version", env!("CARGO_PKG_VERSION"))
        .with("connected", J::Arr(s.connected.iter().map(|n| J::from(n.as_str())).collect()))
        .with("devices", J::Arr(devices))
        .with("gamepad_ok", s.gamepad_ok)
        .with("error", s.error.clone().unwrap_or_default())
        .with("pin", s.cfg.pin.clone())
        .with("files_allowed", s.cfg.files_allowed)
        .with("power_allowed", s.cfg.power_allowed)
        .with("mic_allowed", s.cfg.mic_allowed)
        .with("notify_allowed", s.cfg.notify_allowed)
        .with("auto_update", s.cfg.auto_update)
        .with("relay_enabled", s.cfg.relay_enabled)
        .with("relay_id", s.cfg.relay_id.clone())
        .with("relay_url", s.cfg.relay_url.clone())
        .with("ai_mode", s.cfg.ai_mode as u64)
        .with("setup_done", s.cfg.setup == crate::setup::DONE)
        .with("autostart", autostart)
        .with("lockscreen_installed", lock_installed)
        .with("lockscreen_current", lock_current)
        .with("firewall_ok", firewall_ok)
        .with("ips", J::Arr(ips.iter().map(|ip| J::from(ip.as_str())).collect()))
}

fn hub_qr(shared: &Arc<Mutex<Shared>>) -> J {
    let url = crate::qr::new_link(shared);
    let svg = crate::qr::svg_for(&url).unwrap_or_default();
    let (pin, paired) = {
        let s = shared.lock().unwrap();
        (s.cfg.pin.clone(), s.qr_paired)
    };
    J::obj()
        .with("url", url)
        .with("svg", svg)
        .with("pin", pin)
        .with("paired", paired)
}

fn apply_hub_setting(shared: &Arc<Mutex<Shared>>, j: &J) {
    let bool_val = || match j.get("value") {
        Some(J::Bool(b)) => Some(*b),
        _ => None,
    };
    let key = j.s("key").unwrap_or("");
    if key == "autostart" {
        if let Some(v) = bool_val() {
            crate::tray::set_autostart(v);
        }
        crate::notify_ui(crate::NOTIFY_REFRESH);
        return;
    }
    {
        let mut s = shared.lock().unwrap();
        match key {
            "files_allowed" => if let Some(v) = bool_val() { s.cfg.files_allowed = v; },
            "power_allowed" => if let Some(v) = bool_val() { s.cfg.power_allowed = v; },
            "mic_allowed" => if let Some(v) = bool_val() { s.cfg.mic_allowed = v; },
            "notify_allowed" => if let Some(v) = bool_val() { s.cfg.notify_allowed = v; },
            "auto_update" => if let Some(v) = bool_val() { s.cfg.auto_update = v; },
            "relay_enabled" => if let Some(v) = bool_val() {
                if v && s.cfg.relay_url.is_empty() {
                    s.cfg.relay_enabled = false;
                } else {
                    s.cfg.relay_enabled = v;
                }
            },
            "relay_url" => if let Some(u) = j.s("value") {
                let norm = crate::config::normalize_relay_url(u);
                s.cfg.relay_url = norm.clone();
                if norm.is_empty() {
                    s.cfg.relay_enabled = false;
                }
            },
            "ai_mode" => if let Some(m) = j.n("value") {
                s.cfg.ai_mode = (m as u8).min(2);
            },
            "setup_done" => if let Some(v) = bool_val() {
                s.cfg.setup = if v { crate::setup::DONE } else { 1 };
            },
            _ => return,
        }
        s.cfg.save();
    }
    crate::notify_ui(crate::NOTIFY_REFRESH);
}

fn run_hub_action(shared: &Arc<Mutex<Shared>>, action: &str) -> J {
    match action {
        "new_pin" => {
            let mut s = shared.lock().unwrap();
            s.cfg.pin = crate::config::new_pin();
            s.cfg.save();
            let pin = s.cfg.pin.clone();
            drop(s);
            crate::notify_ui(crate::NOTIFY_REFRESH);
            J::obj().with("ok", true).with("pin", pin)
        }
        "forget_phones" => {
            {
                let mut s = shared.lock().unwrap();
                s.cfg.devices.clear();
                s.cfg.save();
                s.revoke_all = true;
            }
            crate::notify_ui(crate::NOTIFY_REFRESH);
            J::obj().with("ok", true)
        }
        "firewall" => {
            let hwnd = crate::ui_hwnd();
            if hwnd != 0 {
                crate::tray::post_command(hwnd, crate::tray::CMD_FIREWALL);
            }
            J::obj().with("ok", true)
        }
        "lockscreen_install" => {
            let hwnd = crate::ui_hwnd();
            if hwnd != 0 {
                crate::tray::post_command(hwnd, crate::tray::CMD_LOCKSCREEN);
            }
            J::obj().with("ok", true)
        }
        "lockscreen_remove" => {
            let hwnd = crate::ui_hwnd();
            if hwnd != 0 {
                crate::tray::post_command(hwnd, crate::tray::CMD_LOCKSCREEN_REMOVE);
            }
            J::obj().with("ok", true)
        }
        "check_update" => {
            crate::update::check_now(shared.clone());
            J::obj().with("ok", true)
        }
        "open_received" => {
            crate::tray::open_received();
            J::obj().with("ok", true)
        }
        "send_file" => {
            let hwnd = crate::ui_hwnd();
            if hwnd != 0 {
                crate::tray::post_command(hwnd, crate::tray::CMD_SEND_FILE);
            }
            J::obj().with("ok", true)
        }
        "copy_mcp" => {
            let exe = std::env::current_exe().map(|p| p.display().to_string()).unwrap_or_else(|_| "PairUp.exe".into());
            let cmd = format!("claude mcp add pairup -- \"{exe}\" --mcp");
            crate::clip::set(&cmd);
            J::obj().with("ok", true).with("command", cmd)
        }
        _ => J::obj().with("ok", false).with("error", "unknown action"),
    }
}

fn upload(c: &mut TcpStream, r: &Req) -> std::io::Result<()> {
    let size = r.len();
    if size == 0 || size > chat::MAX_FILE {
        return fail(c, "413 Payload Too Large", "empty or over 1 GB");
    }
    let part = chat::new_part()?;
    let mut out = std::fs::File::create(&part)?;
    let mut have = (r.early.len() as u64).min(size);
    out.write_all(&r.early[..have as usize])?;
    let mut tmp = vec![0u8; 256 * 1024];
    while have < size {
        let want = tmp.len().min((size - have) as usize);
        let n = match c.read(&mut tmp[..want]) {
            Ok(0) | Err(_) => {
                drop(out);
                let _ = std::fs::remove_file(&part);
                return Ok(());
            }
            Ok(n) => n,
        };
        out.write_all(&tmp[..n])?;
        have += n as u64;
    }
    drop(out);
    let name = if r.q("name").is_empty() { "file" } else { r.q("name") };
    let m = chat::finish_part(&part, "pc", &chat::pc_name(), name, r.h("content-type"), r.q("caption"), r.q("dur").parse().unwrap_or(0), None)?;
    json(c, "200 OK", &m.to_json())
}

fn file(c: &mut TcpStream, r: &Req, id: u64) -> std::io::Result<()> {
    let Some(m) = chat::get(id) else { return fail(c, "404 Not Found", "no such message") };
    let Some(path) = chat::file_path(&m) else { return fail(c, "404 Not Found", "no file") };
    let Ok(mut f) = std::fs::File::open(&path) else { return fail(c, "404 Not Found", "file gone") };
    let size = f.metadata()?.len();
    let (ctype, inline) = chat::served_type(&m);
    // bytes=a-b, bytes=a-, bytes=-n
    let (mut a, mut b, mut partial) = (0u64, size.saturating_sub(1), false);
    if let Some(spec) = r.h("range").strip_prefix("bytes=") {
        if let Some((x, y)) = spec.split_once('-') {
            match (x.parse::<u64>(), y.parse::<u64>()) {
                (Ok(x), Ok(y)) => (a, b, partial) = (x, y.min(size.saturating_sub(1)), true),
                (Ok(x), Err(_)) => (a, partial) = (x, true),
                (Err(_), Ok(n)) => (a, partial) = (size.saturating_sub(n), true),
                _ => {}
            }
        }
    }
    if size == 0 || a > b || a >= size {
        return respond(c, "416 Range Not Satisfiable", "text/plain", &format!("Content-Range: bytes */{size}\r\n"), b"");
    }
    let len = b - a + 1;
    let disp = if inline { "inline".to_string() } else { format!("attachment; filename=\"{}\"", m.name.replace(['"', '\\', '\r', '\n'], "_")) };
    let head = format!(
        "HTTP/1.1 {}\r\nContent-Type: {ctype}\r\nContent-Length: {len}\r\nAccept-Ranges: bytes\r\n{}Content-Disposition: {disp}\r\n\
         Content-Security-Policy: sandbox; default-src 'none'\r\nX-Content-Type-Options: nosniff\r\nCache-Control: private, max-age=3600\r\nConnection: close\r\n\r\n",
        if partial { "206 Partial Content" } else { "200 OK" },
        if partial { format!("Content-Range: bytes {a}-{b}/{size}\r\n") } else { String::new() },
    );
    c.write_all(head.as_bytes())?;
    use std::io::{Seek, SeekFrom};
    f.seek(SeekFrom::Start(a))?;
    let mut left = len;
    let mut buf = vec![0u8; 256 * 1024];
    while left > 0 {
        let want = buf.len().min(left as usize);
        let n = f.read(&mut buf[..want])?;
        if n == 0 {
            break;
        }
        c.write_all(&buf[..n])?;
        left -= n as u64;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unescapes() {
        assert_eq!(unescape("a%20b+c%2F"), "a b c/");
        assert_eq!(unescape("100%"), "100%");
        assert_eq!(unescape("%zz"), "%zz");
    }

    #[test]
    fn compares_without_early_exit() {
        assert!(same("abc", "abc"));
        assert!(!same("abc", "abd"));
        assert!(!same("abc", "ab"));
    }

    #[test]
    fn finds_cookie() {
        assert_eq!(cookie("a=1; pu=xyz; b=2", "pu"), Some("xyz"));
        assert_eq!(cookie("a=1", "pu"), None);
    }
}

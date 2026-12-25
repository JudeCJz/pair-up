//! File transfers that survive a lost connection (v1.8), stream kinds 32 to 34.
//!
//! - GET (32): the phone says how much of the file it already has and gets the rest.
//! - PUT (33): the PC says how much of the upload it already has and gets the rest.
//! - OUTBOX (34): the files queued with "Send a file to phone…"; the phone fetches them with GET.
//!
//! Every data frame is answered with `[2]`. The sender keeps only as much unanswered as the link
//! needs ([Flow]), so a slow link never collects seconds of data in front of the phone's input,
//! and nothing piles up in the relay's memory.

use crate::proto::Reader;
use crate::stream::Secure;
use crate::{notify_ui, Shared, NOTIFY_REFRESH};
use std::collections::{HashMap, VecDeque};
use std::fs::File;
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant, UNIX_EPOCH};

const CHUNK: usize = 128 * 1024;
const MIN_WINDOW: f64 = 256.0 * 1024.0;
const MAX_WINDOW: f64 = 16.0 * 1024.0 * 1024.0;
/// A link that answers nothing for this long is gone; the phone starts again where it stopped.
const SILENCE: Duration = Duration::from_secs(45);
const PART_EXT: &str = "part-pairup";

/// How much may be on its way: twice what the link moves in one round trip, from the fastest rate
/// seen lately and the shortest round trip. More would only wait in a queue somewhere.
pub struct Flow {
    /// (bytes, when sent, `acked` at that time), oldest first.
    waiting: VecDeque<(usize, Instant, u64)>,
    in_flight: usize,
    acked: u64,
    min_rtt: f64,
    rates: VecDeque<(Instant, f64)>,
    window: f64,
}

impl Flow {
    pub fn new() -> Flow {
        Flow { waiting: VecDeque::new(), in_flight: 0, acked: 0, min_rtt: f64::MAX, rates: VecDeque::new(), window: 2.0 * MIN_WINDOW }
    }

    fn room(&self) -> bool {
        self.in_flight == 0 || (self.in_flight as f64) < self.window
    }

    fn sent(&mut self, bytes: usize, now: Instant) {
        self.waiting.push_back((bytes, now, self.acked));
        self.in_flight += bytes;
    }

    /// The oldest frame arrived.
    fn arrived(&mut self, now: Instant) {
        let Some((bytes, at, acked_then)) = self.waiting.pop_front() else { return };
        self.in_flight -= bytes;
        self.acked += bytes as u64;
        let took = now.duration_since(at).as_secs_f64().max(0.0005);
        self.min_rtt = self.min_rtt.min(took);
        self.rates.push_back((now, (self.acked - acked_then) as f64 / took));
        while self.rates.front().is_some_and(|r| now.duration_since(r.0) > Duration::from_secs(4)) {
            self.rates.pop_front();
        }
        let best = self.rates.iter().fold(0.0, |m: f64, r| m.max(r.1));
        self.window = (2.0 * best * self.min_rtt).clamp(MIN_WINDOW, MAX_WINDOW);
    }
}

fn u16_str(r: &mut Reader) -> Option<String> {
    let n = r.u16()? as usize;
    Some(String::from_utf8_lossy(r.take(n)?).to_string())
}

/// GET. Phone: `offset u64, size u64, modified u64, path` (size and modified = the file it started
/// with, 0 at first). PC: `[0, size u64, modified u64, start u64]` then data from `start` (0 again
/// when the file changed), `[1]` can't read, `[0xFF]` browsing turned off.
pub fn get(mut s: Secure, shared: &Arc<Mutex<Shared>>, files_allowed: bool) -> std::io::Result<()> {
    let req = s.recv()?;
    let mut r = Reader::new(&req);
    let (Some(offset), Some(size_then), Some(modified_then)) = (r.u64(), r.u64(), r.u64()) else { return Ok(()) };
    let path = PathBuf::from(String::from_utf8_lossy(r.rest()).to_string());
    if !files_allowed && !shared.lock().unwrap().outbox.contains(&path) {
        return s.send(&[0xFF]);
    }
    let opened = std::fs::metadata(&path).ok().filter(|m| m.is_file()).and_then(|m| File::open(&path).ok().map(|f| (m, f)));
    let Some((meta, mut f)) = opened else { return s.send(&[1]) };
    let size = meta.len();
    let modified = meta.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0);
    let same = size == size_then && modified == modified_then && offset <= size;
    let start = if same { offset } else { 0 };
    f.seek(SeekFrom::Start(start))?;
    let mut head = vec![0u8];
    for v in [size, modified, start] {
        head.extend_from_slice(&v.to_le_bytes());
    }
    s.send(&head)?;
    pump(&mut s, f, start, size - start)
}

/// Sends `len` bytes of `f` from `start` as data frames, paced by the phone's `[2]` answers, then
/// closes the stream once everything arrived.
pub fn pump(s: &mut Secure, mut f: File, start: u64, len: u64) -> std::io::Result<()> {
    f.seek(SeekFrom::Start(start))?;
    let state = Arc::new((Mutex::new((Flow::new(), false)), Condvar::new()));
    let mut answers = s.try_clone()?;
    let st = state.clone();
    let reader = std::thread::Builder::new().name("get-acks".into()).spawn(move || {
        while let Ok(m) = answers.recv() {
            if m.first() != Some(&2) {
                break;
            }
            st.0.lock().unwrap().0.arrived(Instant::now());
            st.1.notify_all();
        }
        st.0.lock().unwrap().1 = true;
        st.1.notify_all();
    })?;
    // Waits until `ok`. False: the phone is gone.
    let wait = |ok: fn(&Flow) -> bool| -> bool {
        let g = state.0.lock().unwrap();
        let (g, t) = state.1.wait_timeout_while(g, SILENCE, |x| !x.1 && !ok(&x.0)).unwrap();
        !t.timed_out() && !g.1
    };
    let r = (|| -> std::io::Result<()> {
        let mut src = f.take(len);
        let mut buf = vec![0u8; CHUNK];
        loop {
            let n = src.read(&mut buf)?;
            if n == 0 {
                break;
            }
            if !wait(Flow::room) {
                return Ok(());
            }
            state.0.lock().unwrap().0.sent(n, Instant::now());
            s.send(&buf[..n])?;
        }
        // Closing earlier could throw away what is still on its way.
        wait(|f| f.in_flight == 0);
        Ok(())
    })();
    s.shutdown();
    let _ = reader.join();
    r
}

type Owner = Arc<Mutex<u32>>;
/// Which stream writes an upload now. After a reconnect the old one may still be blocked in
/// `recv`; it must not write any more once a newer one took over.
static OWNERS: Mutex<Option<HashMap<u64, Owner>>> = Mutex::new(None);
/// Uploads finished lately: a phone that lost the "saved" answer asks again.
static FINISHED: Mutex<VecDeque<u64>> = Mutex::new(VecDeque::new());

fn part_path(dir: &Path, id: u64) -> PathBuf {
    dir.join(format!("Pair Up {id:016x}.{PART_EXT}"))
}

/// Deletes leftovers of uploads nobody came back for.
fn sweep(dir: &Path) {
    let Ok(rd) = std::fs::read_dir(dir) else { return };
    for e in rd.flatten() {
        let p = e.path();
        if p.extension().is_some_and(|x| x == PART_EXT) {
            let age = e.metadata().and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok());
            if age.is_some_and(|a| a > Duration::from_secs(24 * 3600)) {
                let _ = std::fs::remove_file(p);
            }
        }
    }
}

/// PUT. Phone: `id u64 (random, the same when it comes back), size u64, name, folder` (strings: u16
/// length + UTF-8; folder "" = Downloads\Pair Up). PC: `[0, have u64]`, `[1]` + why it can't,
/// `[0xFF]` turned off. Then data from `have`, each frame answered with `[2]`, and `[3]` once saved.
/// An empty frame = cancelled: the PC throws the part away.
pub fn put(mut s: Secure, shared: &Arc<Mutex<Shared>>, from: &str, files_allowed: bool) -> std::io::Result<()> {
    fn no(s: &mut Secure, why: &str) -> std::io::Result<()> {
        let mut m = vec![1u8];
        m.extend_from_slice(why.as_bytes());
        s.send(&m)
    }
    let req = s.recv()?;
    let mut r = Reader::new(&req);
    let (Some(id), Some(size), Some(name), Some(dest)) = (r.u64(), r.u64(), u16_str(&mut r), u16_str(&mut r)) else { return Ok(()) };
    let head = |have: u64| {
        let mut h = vec![0u8];
        h.extend_from_slice(&have.to_le_bytes());
        h
    };
    if FINISHED.lock().unwrap().contains(&id) {
        s.send(&head(size))?;
        return s.send(&[3]);
    }
    if !dest.is_empty() && !files_allowed {
        return s.send(&[0xFF]);
    }
    let dir = if dest.is_empty() { crate::files::download_dir() } else { PathBuf::from(&dest) };
    if dest.is_empty() {
        let _ = std::fs::create_dir_all(&dir);
    }
    if !dir.is_dir() {
        return no(&mut s, "That folder isn't there any more");
    }
    sweep(&dir);
    let owner = OWNERS.lock().unwrap().get_or_insert_with(HashMap::new).entry(id).or_default().clone();
    let part = part_path(&dir, id);
    // Taking over waits for a write of the old stream that is just happening.
    let (me, opened) = {
        let mut o = owner.lock().unwrap();
        *o += 1;
        let f = std::fs::OpenOptions::new().create(true).append(true).open(&part).and_then(|f| {
            let have = f.metadata()?.len();
            if have > size {
                f.set_len(0)?;
                return Ok((f, 0));
            }
            Ok((f, have))
        });
        (*o, f)
    };
    let (mut out, mut have) = match opened {
        Ok(x) => x,
        Err(e) => return no(&mut s, &format!("Can't save there: {e}")),
    };
    s.send(&head(have))?;
    s.set_read_timeout(Some(SILENCE));
    while have < size {
        let chunk = s.recv()?;
        let o = owner.lock().unwrap();
        if *o != me {
            return Ok(());
        }
        if chunk.is_empty() || have + chunk.len() as u64 > size {
            drop(out);
            let _ = std::fs::remove_file(&part);
            return Ok(());
        }
        if let Err(e) = out.write_all(&chunk) {
            // Disk full or drive gone: coming back wouldn't help.
            drop(out);
            let _ = std::fs::remove_file(&part);
            return no(&mut s, &format!("The PC couldn't save it: {e}"));
        }
        have += chunk.len() as u64;
        drop(o);
        s.send(&[2])?;
    }
    let path = {
        let o = owner.lock().unwrap();
        if *o != me {
            return Ok(());
        }
        drop(out);
        let path = crate::files::unique(&dir, &crate::files::safe_name(&name));
        std::fs::rename(&part, &path)?;
        let mut fin = FINISHED.lock().unwrap();
        fin.push_back(id);
        if fin.len() > 256 {
            fin.pop_front();
        }
        path
    };
    if let Some(m) = OWNERS.lock().unwrap().as_mut() {
        m.remove(&id);
    }
    let _ = s.send(&[3]);
    crate::files::announce(shared, from, &path, if dest.is_empty() { "Downloads\\Pair Up" } else { &dest });
    Ok(())
}

/// OUTBOX. `[0]` -> `[0, count u16, count x (size u64, path)]`; `[1] + path` (it arrived) -> `[0]`.
pub fn outbox(mut s: Secure, shared: &Arc<Mutex<Shared>>) -> std::io::Result<()> {
    loop {
        let Ok(req) = s.recv() else { return Ok(()) };
        match req.first() {
            Some(0) => {
                let files = {
                    let mut sh = shared.lock().unwrap();
                    sh.outbox.retain(|p| p.is_file());
                    sh.outbox.clone()
                };
                let mut out = vec![0u8];
                out.extend_from_slice(&(files.len() as u16).to_le_bytes());
                for p in &files {
                    let size = std::fs::metadata(p).map(|m| m.len()).unwrap_or(0);
                    let b = p.display().to_string();
                    out.extend_from_slice(&size.to_le_bytes());
                    out.extend_from_slice(&(b.len() as u16).to_le_bytes());
                    out.extend_from_slice(b.as_bytes());
                }
                s.send(&out)?;
            }
            Some(1) => {
                let path = PathBuf::from(String::from_utf8_lossy(&req[1..]).to_string());
                {
                    let mut sh = shared.lock().unwrap();
                    if let Some(i) = sh.outbox.iter().position(|p| *p == path) {
                        sh.outbox.remove(i);
                    }
                }
                notify_ui(NOTIFY_REFRESH);
                s.send(&[0])?;
            }
            _ => return Ok(()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A link of `rate` bytes/s and `rtt`, sending as fast as the window allows. Returns
    /// (bytes per second reached, longest time a frame spent on its way).
    fn run(rate: f64, rtt: f64) -> (f64, f64) {
        let t0 = Instant::now();
        let at = |s: f64| t0 + Duration::from_secs_f64(s);
        let mut f = Flow::new();
        let mut arrivals: VecDeque<(f64, f64)> = VecDeque::new(); // (sent, answered)
        let (mut now, mut line_free, mut done, mut worst) = (0.0f64, 0.0f64, 0usize, 0.0f64);
        while now < 30.0 {
            while f.room() {
                f.sent(CHUNK, at(now));
                line_free = line_free.max(now) + CHUNK as f64 / rate;
                arrivals.push_back((now, line_free + rtt));
            }
            let (sent, t) = arrivals.pop_front().unwrap();
            now = t;
            if now > 8.0 {
                worst = worst.max(now - sent);
            }
            f.arrived(at(now));
            done += CHUNK;
        }
        (done as f64 / now, worst)
    }

    #[test]
    fn fills_the_link_without_a_long_queue() {
        for (rate, rtt) in [(1.2e6, 0.08), (100e6, 0.004), (8e6, 0.25), (0.1e6, 0.1)] {
            let (got, worst) = run(rate, rtt);
            let frame = CHUNK as f64 / rate;
            println!("{rate} B/s, {rtt} s: {got:.0} B/s, worst {worst:.2} s");
            assert!(got > rate * 0.85, "{got} of {rate}");
            assert!(worst < 2.0 * (rtt + frame) + 2.0 * frame + 0.05, "{worst}");
        }
    }
}

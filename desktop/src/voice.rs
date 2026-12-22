//! Microphone and speaker for the phone (v1.8): hear the room through this PC's microphone
//! (stream kind 35) and talk through its speakers (kind 36).
//!
//! Voice is 16 kHz mono s16le, 256 kbit/s, which any connection carries without a codec. Windows
//! converts from and to the devices' own formats.
//!
//! Whoever is at the PC is told: a notification when it starts, the tray icon's text while it
//! runs, and a switch in the tray settings that also ends it at once.

use crate::stream::Secure;
use crate::{notify_ui, Shared, NOTIFY_REFRESH};
use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use windows::Win32::Media::Audio::*;
use windows::Win32::System::Com::*;

pub const RATE: u32 = 16_000;

/// Phones using it now, and when the last one stopped.
struct Active {
    mic: Vec<String>,
    speaker: Vec<String>,
    mic_ended: Option<Instant>,
}
static ACTIVE: Mutex<Active> = Mutex::new(Active { mic: Vec::new(), speaker: Vec::new(), mic_ended: None });

/// For the tray icon's text: "Microphone on (Pixel)".
pub fn status() -> Option<String> {
    let a = ACTIVE.lock().unwrap();
    if let Some(n) = a.mic.first() {
        return Some(format!("Microphone on ({n})"));
    }
    a.speaker.first().map(|n| format!("Speaking: {n}"))
}

/// Counts a phone in while it lives.
struct Using {
    mic: bool,
    name: String,
}

impl Using {
    fn start(mic: bool, name: &str, shared: &Arc<Mutex<Shared>>) -> Using {
        let tell = {
            let mut a = ACTIVE.lock().unwrap();
            let list = if mic { &mut a.mic } else { &mut a.speaker };
            let first = list.is_empty();
            list.push(name.to_string());
            // A dropped connection comes back within seconds: no second notification for that.
            mic && first && a.mic_ended.is_none_or(|t| t.elapsed() > Duration::from_secs(30))
        };
        if tell {
            shared.lock().unwrap().balloons.push((
                "The microphone is on".into(),
                format!("{name} is listening through this PC. Turn it off in the tray menu under Settings."),
            ));
        }
        notify_ui(NOTIFY_REFRESH);
        Using { mic, name: name.to_string() }
    }
}

impl Drop for Using {
    fn drop(&mut self) {
        {
            let mut a = ACTIVE.lock().unwrap();
            let list = if self.mic { &mut a.mic } else { &mut a.speaker };
            if let Some(i) = list.iter().position(|n| *n == self.name) {
                list.remove(i);
            }
            if self.mic {
                a.mic_ended = Some(Instant::now());
            }
        }
        notify_ui(NOTIFY_REFRESH);
    }
}

/// Automatic tests: nothing recorded leaves the PC and nothing is heard.
fn testing() -> bool {
    cfg!(debug_assertions) && std::env::var_os("PCREMOTE_TEST_PATTERN").is_some()
}

fn allowed(shared: &Arc<Mutex<Shared>>) -> bool {
    shared.lock().unwrap().cfg.mic_allowed
}

fn com() {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
    }
}

/// Opens the default device for calls with our format.
fn open(flow: EDataFlow) -> windows::core::Result<IAudioClient> {
    unsafe {
        let en: IMMDeviceEnumerator = CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
        // The PC's normal speakers for the voice, the microphone Windows uses by default.
        let dev = en.GetDefaultAudioEndpoint(flow, eConsole)?;
        let client: IAudioClient = dev.Activate(CLSCTX_ALL, None)?;
        let fmt = WAVEFORMATEX {
            wFormatTag: 1, // PCM
            nChannels: 1,
            nSamplesPerSec: RATE,
            nAvgBytesPerSec: RATE * 2,
            nBlockAlign: 2,
            wBitsPerSample: 16,
            cbSize: 0,
        };
        let flags = AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY;
        client.Initialize(AUDCLNT_SHAREMODE_SHARED, flags, 1_000_000, 0, &fmt, None)?; // 100 ms
        Ok(client)
    }
}

fn refuse(s: &mut Secure, why: &str) -> std::io::Result<()> {
    let mut m = vec![1u8];
    m.extend_from_slice(why.as_bytes());
    s.send(&m)
}

enum Fail {
    Device,
    Socket(std::io::Error),
}
impl From<windows::core::Error> for Fail {
    fn from(_: windows::core::Error) -> Self {
        Fail::Device
    }
}

/// MIC. PC: `[0, rate u32]`, then `[2] + PCM`, each answered with `[2]`; `[1]` + why not; `[0xFF]`
/// turned off (also later).
pub fn mic(mut s: Secure, shared: &Arc<Mutex<Shared>>, name: &str) -> std::io::Result<()> {
    if !allowed(shared) {
        return s.send(&[0xFF]);
    }
    com();
    let first = match open(eCapture) {
        Ok(c) => c,
        Err(e) => {
            return refuse(&mut s, match e.code().0 as u32 {
                0x8007_0490 => "This PC has no microphone, or it is turned off",
                0x8007_0005 => "Windows blocks the microphone: Settings, Privacy, Microphone, let desktop apps use it",
                _ => "The PC's microphone can't be opened",
            })
        }
    };
    let _using = Using::start(true, name, shared);
    let mut head = vec![0u8];
    head.extend_from_slice(&RATE.to_le_bytes());
    s.send(&head)?;
    let answers = crate::stream::Unanswered::listen(&s)?;
    let mut client = Some(first);
    loop {
        let r = match client.take().map(Ok).unwrap_or_else(|| open(eCapture)) {
            Ok(c) => capture(&mut s, &c, shared, &answers),
            Err(_) => Err(Fail::Device),
        };
        match r {
            // Another microphone was plugged in, or this one went away: try again. The empty
            // frame notices a phone that left meanwhile.
            Err(Fail::Device) => {
                std::thread::sleep(Duration::from_millis(500));
                answers.sent();
                s.send(&[2])?;
                if !allowed(shared) {
                    return s.send(&[0xFF]);
                }
            }
            Err(Fail::Socket(e)) => return Err(e),
            Ok(()) => return s.send(&[0xFF]),
        }
    }
}

/// Until the switch is turned off (Ok), the phone leaves, or the device changes.
fn capture(s: &mut Secure, client: &IAudioClient, shared: &Arc<Mutex<Shared>>, answers: &crate::stream::Unanswered) -> Result<(), Fail> {
    unsafe {
        let cap: IAudioCaptureClient = client.GetService()?;
        client.Start()?;
        let mut out: Vec<u8> = Vec::with_capacity(4096);
        let mut checked = Instant::now();
        let mut tone = 0u32;
        loop {
            std::thread::sleep(Duration::from_millis(15));
            out.clear();
            out.push(2);
            while cap.GetNextPacketSize()? > 0 {
                let mut data = std::ptr::null_mut();
                let (mut frames, mut flags) = (0u32, 0u32);
                cap.GetBuffer(&mut data, &mut frames, &mut flags, None, None)?;
                let n = frames as usize * 2;
                if testing() {
                    for _ in 0..frames {
                        let v = ((tone as f32 * 440.0 * std::f32::consts::TAU / RATE as f32).sin() * 8000.0) as i16;
                        out.extend_from_slice(&v.to_le_bytes());
                        tone += 1;
                    }
                } else if flags & AUDCLNT_BUFFERFLAGS_SILENT.0 as u32 != 0 || data.is_null() {
                    out.resize(out.len() + n, 0);
                } else {
                    out.extend_from_slice(std::slice::from_raw_parts(data, n));
                }
                cap.ReleaseBuffer(frames)?;
            }
            // Behind by a second: skip sound instead of playing it later and later.
            if out.len() > 1 && s.backlog() < 32 * 1024 && !answers.late() {
                answers.sent();
                s.send(&out).map_err(Fail::Socket)?;
            }
            if checked.elapsed() > Duration::from_millis(500) {
                checked = Instant::now();
                if !allowed(shared) {
                    let _ = client.Stop();
                    return Ok(());
                }
            }
        }
    }
}

/// What came from the phone and waits to be played. Starts with a small cushion against uneven
/// arrival and never holds more than a moment, so the voice stays live.
struct Jitter {
    q: VecDeque<i16>,
    playing: bool,
}

impl Jitter {
    const START: usize = RATE as usize * 80 / 1000;
    const MOST: usize = RATE as usize * 400 / 1000;

    fn push(&mut self, pcm: &[u8]) {
        self.q.extend(pcm.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])));
        if self.q.len() > Self::MOST {
            self.q.drain(..self.q.len() - Self::START);
        }
    }

    /// Up to `n` samples to play now.
    fn take(&mut self, n: usize) -> Vec<i16> {
        if !self.playing && self.q.len() < Self::START {
            return Vec::new();
        }
        self.playing = !self.q.is_empty();
        self.q.drain(..n.min(self.q.len())).collect()
    }
}

/// SPEAK. PC: `[0]` ready, `[1]` + why not, `[0xFF]` turned off (also later). Phone: `[2] + PCM`.
pub fn speak(mut s: Secure, shared: &Arc<Mutex<Shared>>, name: &str) -> std::io::Result<()> {
    if !allowed(shared) {
        return s.send(&[0xFF]);
    }
    com();
    let mut client = match open(eRender) {
        Ok(c) => Some(c),
        Err(_) => return refuse(&mut s, "This PC has no speakers, or they can't be opened"),
    };
    let _using = Using::start(false, name, shared);
    s.send(&[0])?;
    let state = Arc::new(Mutex::new((Jitter { q: VecDeque::new(), playing: false }, false)));
    // The phone sends all the time while it talks: silence means it is gone.
    s.set_read_timeout(Some(Duration::from_secs(10)));
    let mut rx = s.try_clone()?;
    let st = state.clone();
    std::thread::Builder::new().name("speak-rx".into()).spawn(move || {
        while let Ok(m) = rx.recv() {
            if m.first() == Some(&2) {
                st.lock().unwrap().0.push(&m[1..]);
            }
        }
        st.lock().unwrap().1 = true;
    })?;
    loop {
        if state.lock().unwrap().1 {
            return Ok(());
        }
        if !allowed(shared) {
            let r = s.send(&[0xFF]);
            s.shutdown();
            return r;
        }
        let r = match client.take().map(Ok).unwrap_or_else(|| open(eRender)) {
            Ok(c) => play(&c, &state, shared),
            Err(e) => Err(e),
        };
        if r.is_err() {
            std::thread::sleep(Duration::from_millis(300)); // headphones plugged in: next device
        }
    }
}

/// Until the phone leaves or the switch is turned off (Ok), or the device changes (Err).
fn play(client: &IAudioClient, state: &Mutex<(Jitter, bool)>, shared: &Arc<Mutex<Shared>>) -> windows::core::Result<()> {
    unsafe {
        let ren: IAudioRenderClient = client.GetService()?;
        let size = client.GetBufferSize()?;
        // Windows takes sound in 10 ms steps; 40 ms ahead never runs dry.
        let ahead = (RATE * 40 / 1000).min(size);
        client.Start()?;
        let mut checked = Instant::now();
        loop {
            std::thread::sleep(Duration::from_millis(8));
            let free = ahead.saturating_sub(client.GetCurrentPadding()?);
            let (pcm, gone) = {
                let mut st = state.lock().unwrap();
                (st.0.take(free as usize), st.1)
            };
            if !pcm.is_empty() {
                let dst = ren.GetBuffer(pcm.len() as u32)? as *mut i16;
                for (i, v) in pcm.iter().enumerate() {
                    dst.add(i).write_unaligned(if testing() { 0 } else { *v });
                }
                ren.ReleaseBuffer(pcm.len() as u32, 0)?;
            } else if gone {
                std::thread::sleep(Duration::from_millis(60)); // the last word plays out
                let _ = client.Stop();
                return Ok(());
            }
            if checked.elapsed() > Duration::from_millis(500) {
                checked = Instant::now();
                if !allowed(shared) {
                    let _ = client.Stop();
                    return Ok(());
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn voice_waits_for_a_cushion_and_never_falls_behind() {
        let mut j = Jitter { q: VecDeque::new(), playing: false };
        let ms20 = vec![0u8; RATE as usize / 50 * 2];
        j.push(&ms20);
        assert!(j.take(160).is_empty(), "too early");
        for _ in 0..4 {
            j.push(&ms20);
        }
        assert_eq!(j.take(160).len(), 160);
        for _ in 0..100 {
            j.push(&ms20); // two seconds at once after a dropout
        }
        assert!(j.q.len() <= Jitter::MOST);
        while !j.take(1000).is_empty() {}
        j.push(&ms20);
        assert!(j.take(160).is_empty(), "a new cushion after running dry");
    }
}

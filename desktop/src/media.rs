//! What's playing (any app that shows in the Windows media overlay: Spotify, browsers, VLC…)
//! and the PC's master volume.

use windows::Media::Control::{
    GlobalSystemMediaTransportControlsSessionManager as Manager,
    GlobalSystemMediaTransportControlsSessionPlaybackStatus as Status,
};
use windows::Storage::Streams::DataReader;
use windows::Win32::Media::Audio::Endpoints::IAudioEndpointVolume;
use windows::Win32::Media::Audio::*;
use windows::Win32::System::Com::*;

#[derive(Clone, Debug, Default)]
pub struct PcMedia {
    pub playing: bool,
    pub title: String,
    pub artist: String,
    pub app: String,
    pub pos_ms: u64,
    pub dur_ms: u64,
    pub art: Option<Vec<u8>>,
}

pub struct Info {
    pub volume: u8,
    pub muted: bool,
    pub playing: bool,
    pub title: String,
    pub artist: String,
}

fn format_app_name(raw: &str) -> String {
    let base = raw
        .split('!')
        .next()
        .unwrap_or(raw)
        .rsplit('\\')
        .next()
        .unwrap_or(raw);
    let lower = base.to_ascii_lowercase();
    if lower.contains("spotify") {
        return "Spotify".to_string();
    }
    if lower.contains("chrome") {
        return "Chrome".to_string();
    }
    if lower.contains("msedge") || lower.contains("edge") {
        return "Edge".to_string();
    }
    if lower.contains("firefox") {
        return "Firefox".to_string();
    }
    if lower.contains("vlc") {
        return "VLC".to_string();
    }
    if lower.contains("applemusic") || lower.contains("itunes") {
        return "Apple Music".to_string();
    }
    let clean = base
        .strip_suffix(".exe")
        .or_else(|| base.strip_suffix(".EXE"))
        .unwrap_or(base)
        .split('_')
        .next()
        .unwrap_or(base)
        .split('.')
        .next()
        .unwrap_or(base);
    let mut chars = clean.chars();
    match chars.next() {
        Some(first) => format!("{}{}", first.to_uppercase(), chars.as_str()),
        None => String::new(),
    }
}

fn get_manager() -> Option<Manager> {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
    }
    MANAGER.with(|m| {
        let mut m = m.borrow_mut();
        if m.is_none() {
            *m = Manager::RequestAsync().ok().and_then(|op| op.join().ok());
        }
        m.clone()
    })
}

pub fn pc_media(cached_art_key: Option<&str>) -> Option<PcMedia> {
    let session = get_manager()?.GetCurrentSession().ok()?;
    let props = session.TryGetMediaPropertiesAsync().ok()?.join().ok()?;
    let title = props.Title().map(|s| s.to_string_lossy()).unwrap_or_default();
    let artist = props.Artist().map(|s| s.to_string_lossy()).unwrap_or_default();
    if title.is_empty() && artist.is_empty() {
        return None;
    }
    let app = session
        .SourceAppUserModelId()
        .map(|s| format_app_name(&s.to_string_lossy()))
        .unwrap_or_default();
    let playing = session
        .GetPlaybackInfo()
        .and_then(|p| p.PlaybackStatus())
        .is_ok_and(|st| st == Status::Playing);
    let (pos_ms, dur_ms) = session
        .GetTimelineProperties()
        .map(|tl| {
            let pos = tl.Position().map(|t| (t.duration / 10_000).max(0) as u64).unwrap_or(0);
            let dur = tl.EndTime().map(|t| (t.duration / 10_000).max(0) as u64).unwrap_or(0);
            (pos.min(dur.max(pos)), dur)
        })
        .unwrap_or((0, 0));

    let art_key = format!("{title}|{artist}");
    let art = if cached_art_key == Some(art_key.as_str()) {
        None
    } else {
        props.Thumbnail().ok().and_then(|thumb_ref| {
            let stream = thumb_ref.OpenReadAsync().ok()?.join().ok()?;
            let size = stream.Size().ok()?.min(2 * 1024 * 1024) as u32;
            if size == 0 {
                return None;
            }
            let input = stream.GetInputStreamAt(0).ok()?;
            let reader = DataReader::CreateDataReader(&input).ok()?;
            let loaded = reader.LoadAsync(size).ok()?.join().ok()?;
            let mut buf = vec![0u8; loaded as usize];
            reader.ReadBytes(&mut buf).ok()?;
            Some(buf)
        })
    };

    Some(PcMedia {
        playing,
        title,
        artist,
        app,
        pos_ms,
        dur_ms,
        art,
    })
}

pub fn control(cmd: u8) {
    if let Some(session) = get_manager().and_then(|m| m.GetCurrentSession().ok()) {
        match cmd {
            0 => {
                let _ = session.TryTogglePlayPauseAsync().and_then(|op| op.join());
            }
            1 => {
                let _ = session.TrySkipNextAsync().and_then(|op| op.join());
            }
            2 => {
                let _ = session.TrySkipPreviousAsync().and_then(|op| op.join());
            }
            _ => {}
        }
    }
}

pub fn seek(pos_ms: u64) {
    if let Some(session) = get_manager().and_then(|m| m.GetCurrentSession().ok()) {
        let ticks = (pos_ms as i64).saturating_mul(10_000);
        let _ = session.TryChangePlaybackPositionAsync(ticks).and_then(|op| op.join());
    }
}

fn endpoint() -> Option<IAudioEndpointVolume> {
    unsafe {
        let en: IMMDeviceEnumerator = CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL).ok()?;
        let dev = en.GetDefaultAudioEndpoint(eRender, eConsole).ok()?;
        dev.Activate(CLSCTX_ALL, None).ok()
    }
}

thread_local! {
    static MANAGER: std::cell::RefCell<Option<Manager>> = const { std::cell::RefCell::new(None) };
}

pub fn info() -> Info {
    let (volume, muted) = endpoint()
        .and_then(|e| unsafe {
            let v = e.GetMasterVolumeLevelScalar().ok()?;
            let m = e.GetMute().ok()?.as_bool();
            Some(((v * 100.0).round() as u8, m))
        })
        .unwrap_or((0, false));
    let mut out = Info { volume, muted, playing: false, title: String::new(), artist: String::new() };
    let mgr = MANAGER.with(|m| {
        let mut m = m.borrow_mut();
        if m.is_none() {
            *m = Manager::RequestAsync().ok().and_then(|op| op.join().ok());
        }
        m.clone()
    });
    if let Some(session) = mgr.and_then(|m| m.GetCurrentSession().ok()) {
        if let Ok(props) = session.TryGetMediaPropertiesAsync().and_then(|op| op.join()) {
            out.title = props.Title().map(|s| s.to_string_lossy()).unwrap_or_default();
            out.artist = props.Artist().map(|s| s.to_string_lossy()).unwrap_or_default();
        }
        if let Ok(pb) = session.GetPlaybackInfo().and_then(|p| p.PlaybackStatus()) {
            out.playing = pb == Status::Playing;
        }
    }
    out
}

pub fn set_volume(percent: u8) {
    if let Some(e) = endpoint() {
        unsafe {
            let _ = e.SetMasterVolumeLevelScalar(percent.min(100) as f32 / 100.0, std::ptr::null());
            if percent > 0 {
                let _ = e.SetMute(false, std::ptr::null());
            }
        }
    }
}

pub fn set_muted(muted: bool) {
    if let Some(e) = endpoint() {
        unsafe {
            let _ = e.SetMute(muted, std::ptr::null());
        }
    }
}

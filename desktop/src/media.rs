//! What's playing (any app that shows in the Windows media overlay: Spotify, browsers, VLC…)
//! and the PC's master volume.

use windows::Media::Control::{
    GlobalSystemMediaTransportControlsSessionManager as Manager,
    GlobalSystemMediaTransportControlsSessionPlaybackStatus as Status,
};
use windows::Win32::Media::Audio::Endpoints::IAudioEndpointVolume;
use windows::Win32::Media::Audio::*;
use windows::Win32::System::Com::*;

pub struct Info {
    pub volume: u8,
    pub muted: bool,
    pub playing: bool,
    pub title: String,
    pub artist: String,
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

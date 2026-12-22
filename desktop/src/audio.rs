//! "Phone as speaker": captures what the PC is playing (WASAPI loopback) and streams it as
//! 16-bit stereo PCM. About 1.5 Mbit/s at 48 kHz, which is nothing on Wi-Fi, and needs no codec.
//!
//! Stream: one sealed frame per message: [type u8][payload]
//!   1 FORMAT  rate u32, channels u8 (always 2), answers u8 (1 = the phone answers every PCM
//!             frame with [2], v1.8)   (sent again if the output device changes)
//!   2 PCM     interleaved s16le

use crate::stream::Secure;
use std::time::Duration;
use windows::Win32::Media::Audio::*;
use windows::Win32::System::Com::*;

pub fn serve(mut s: Secure) -> std::io::Result<()> {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
    }
    // Phones before 1.8 never answer; they are recognized by that.
    let answers = crate::stream::Unanswered::listen(&s)?;
    loop {
        match capture(&mut s, &answers) {
            // Device changed (headphones plugged in, default output switched): start again.
            Err(Fail::Device) => std::thread::sleep(Duration::from_millis(300)),
            Err(Fail::Socket(e)) => return Err(e),
            Ok(()) => return Ok(()),
        }
    }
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

fn send(s: &mut Secure, ty: u8, payload: &[u8]) -> Result<(), Fail> {
    let mut buf = Vec::with_capacity(1 + payload.len());
    buf.push(ty);
    buf.extend_from_slice(payload);
    s.send(&buf).map_err(Fail::Socket)
}

fn capture(s: &mut Secure, answers: &crate::stream::Unanswered) -> Result<(), Fail> {
    unsafe {
        let en: IMMDeviceEnumerator = CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
        let dev = en.GetDefaultAudioEndpoint(eRender, eConsole)?;
        let client: IAudioClient = dev.Activate(CLSCTX_ALL, None)?;
        let fmt = client.GetMixFormat()?;
        let f = std::ptr::read_unaligned(fmt);
        let channels = f.nChannels as usize;
        let rate = f.nSamplesPerSec;
        let bits = f.wBitsPerSample;
        // WAVE_FORMAT_IEEE_FLOAT = 3; WAVE_FORMAT_EXTENSIBLE (0xFFFE) keeps the real type in the
        // first 4 bytes of its SubFormat GUID, at byte offset 24.
        let is_float = match f.wFormatTag {
            3 => true,
            0xFFFE => std::ptr::read_unaligned((fmt as *const u8).add(24) as *const u32) == 3,
            _ => false,
        };
        client.Initialize(AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK, 200_000, 0, fmt, None)?;
        CoTaskMemFree(Some(fmt as _));
        let cap: IAudioCaptureClient = client.GetService()?;
        client.Start()?;

        let mut header = rate.to_le_bytes().to_vec();
        header.extend_from_slice(&[2, 1]);
        send(s, 1, &header)?;

        let bytes_per_sample = (bits / 8) as usize;
        let frame_bytes = bytes_per_sample * channels;
        let mut out: Vec<u8> = Vec::with_capacity(8192);
        loop {
            std::thread::sleep(Duration::from_millis(10));
            out.clear();
            while cap.GetNextPacketSize()? > 0 {
                let mut data = std::ptr::null_mut();
                let mut frames = 0u32;
                let mut flags = 0u32;
                cap.GetBuffer(&mut data, &mut frames, &mut flags, None, None)?;
                let n = frames as usize;
                if flags & AUDCLNT_BUFFERFLAGS_SILENT.0 as u32 != 0 || data.is_null() {
                    out.resize(out.len() + n * 4, 0);
                } else {
                    let raw = std::slice::from_raw_parts(data, n * frame_bytes);
                    for fr in raw.chunks_exact(frame_bytes) {
                        for ch in 0..2 {
                            let c = ch.min(channels - 1); // mono → both sides
                            let b = &fr[c * bytes_per_sample..];
                            let v: i16 = match (is_float, bits) {
                                (true, 32) => {
                                    let x = f32::from_le_bytes([b[0], b[1], b[2], b[3]]);
                                    (x.clamp(-1.0, 1.0) * 32767.0) as i16
                                }
                                (false, 16) => i16::from_le_bytes([b[0], b[1]]),
                                (false, 24) => i16::from_le_bytes([b[1], b[2]]),
                                (false, 32) => i16::from_le_bytes([b[2], b[3]]),
                                _ => 0,
                            };
                            out.extend_from_slice(&v.to_le_bytes());
                        }
                    }
                }
                cap.ReleaseBuffer(frames)?;
            }
            // Behind by a quarter second (slow internet link): skip sound instead of playing it
            // later and later.
            if !out.is_empty() && s.backlog() < 48 * 1024 && !answers.late() {
                answers.sent();
                send(s, 2, &out)?;
            }
        }
    }
}

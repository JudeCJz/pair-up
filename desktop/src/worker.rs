//! Answers that can take a while (now playing asks the media app, the volume the sound service, the
//! GPU its driver). On a thread of their own: on the network thread they held up the pointer.

use crate::proto;
use std::sync::mpsc::{sync_channel, SyncSender, TrySendError};

pub enum Job {
    /// MEDIA_INFO or STATS, answered through `done`.
    Ask(u8, Box<dyn FnOnce(u8, Vec<u8>) + Send>),
    Volume(u8),
    BigCursor(bool),
}

pub struct Worker(SyncSender<Job>);

impl Worker {
    pub fn start() -> Worker {
        let (tx, rx) = sync_channel::<Job>(16);
        let _ = std::thread::Builder::new().name("answers".into()).spawn(move || {
            unsafe {
                let _ = windows::Win32::System::Com::CoInitializeEx(None, windows::Win32::System::Com::COINIT_MULTITHREADED);
            }
            let mut stats = crate::stats::Stats::new();
            while let Ok(job) = rx.recv() {
                match job {
                    Job::Ask(proto::STATS, done) => done(proto::STATS_REPLY, stats.sample().encode()),
                    Job::Ask(_, done) => done(proto::MEDIA_INFO_REPLY, media()),
                    Job::Volume(v) => crate::media::set_volume(v),
                    Job::BigCursor(on) => crate::bigcursor::set(on),
                }
            }
        });
        Worker(tx)
    }

    /// Never waits. A question too many is dropped: the phone asks again by itself.
    pub fn give(&self, job: Job) {
        if let Err(TrySendError::Full(job @ Job::BigCursor(_))) = self.0.try_send(job) {
            let tx = self.0.clone();
            let _ = std::thread::Builder::new().spawn(move || tx.send(job));
        }
    }
}

fn media() -> Vec<u8> {
    let i = crate::media::info();
    let mut out = vec![i.volume, i.muted as u8, i.playing as u8];
    for s in [&i.title, &i.artist] {
        let b: Vec<u8> = s.as_bytes().iter().copied().take(200).collect();
        let b = String::from_utf8_lossy(&b).into_owned();
        out.extend_from_slice(&(b.len() as u16).to_le_bytes());
        out.extend_from_slice(b.as_bytes());
    }
    out
}

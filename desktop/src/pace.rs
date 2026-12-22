//! Keeps the screen view smooth on any link: decides when the next picture may go out, at which
//! bitrate, and at which size and frame rate.
//!
//! The phone answers every picture as it arrives. How long that takes, compared with the best
//! this link has done lately, shows how much is queued somewhere on the way (routers, buffers on
//! the phone's mobile network). Queued video is delay for the picture and for the user's input,
//! so the PC keeps the queue short: it skips pictures, lowers the bitrate to what really gets
//! through, and picks a size and frame rate that still look right at that bitrate. When the link
//! has room again everything goes back up, more carefully.

use std::collections::VecDeque;
use std::time::{Duration, Instant};

#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Level {
    /// Picture height (the width follows the screen's shape).
    pub height: u32,
    pub fps: u32,
    /// Bitrate this level needs to look right.
    need: u32,
}

const fn lv(height: u32, fps: u32, need: u32) -> Level {
    Level { height, fps, need }
}

const SHARP: &[Level] =
    &[lv(1440, 60, 6_500_000), lv(1080, 60, 4_600_000), lv(1080, 30, 3_000_000), lv(720, 30, 1_500_000), lv(540, 30, 750_000), lv(360, 20, 300_000), lv(270, 12, 0)];
const SMOOTH: &[Level] = &[lv(540, 60, 1_900_000), lv(540, 30, 750_000), lv(360, 20, 300_000), lv(270, 12, 0)];

const MIN_RATE: u32 = 90_000;
const MAX_RATE: u32 = 12_000_000;
const MAX_IN_FLIGHT: usize = 40;

fn ms(d: Duration) -> f32 {
    d.as_secs_f32() * 1000.0
}

pub struct Pace {
    /// The phone answers pictures (1.5.0 and later). Without answers nothing is adapted.
    acks: bool,
    levels: &'static [Level],
    level: usize,
    rate: u32,
    max: u32,

    sent: VecDeque<(Instant, u32)>,
    in_flight: u32,
    /// Shortest answer time of the last 5-10 s, in two halves so old ones expire.
    best: [f32; 2],
    best_since: Instant,
    /// Smoothed answer time and how much it varies, ms.
    avg: f32,
    var: f32,
    arrived: VecDeque<(Instant, u32)>,

    checked: Instant,
    /// Time spent with a picture ready but held back, since the last check.
    held: Duration,
    held_since: Option<Instant>,
    lowered: Instant,
    /// Rate at which the link last filled up: growth slows down near it for a while.
    ceiling: u32,
    calm_since: Option<Instant>,
    up_since: Option<Instant>,
}

impl Pace {
    /// `smooth` = never above 540p (the user's choice); `far` = through the internet relay.
    pub fn new(acks: bool, smooth: bool, far: bool, now: Instant) -> Pace {
        let levels = if smooth { SMOOTH } else { SHARP };
        // Starting low and growing looks better than starting with a frozen picture.
        let rate = match (acks, far, smooth) {
            (_, true, _) => 1_000_000,
            (_, _, true) => 3_000_000,
            _ => 7_000_000,
        };
        let max = if smooth { 4_000_000 } else { MAX_RATE };
        let level = levels.iter().position(|l| l.need <= rate).unwrap_or(levels.len() - 1);
        Pace {
            acks,
            levels,
            level,
            rate,
            max,
            sent: VecDeque::new(),
            in_flight: 0,
            best: [f32::MAX; 2],
            best_since: now,
            avg: 0.0,
            var: 0.0,
            arrived: VecDeque::new(),
            checked: now,
            held: Duration::ZERO,
            held_since: None,
            lowered: now,
            ceiling: 0,
            calm_since: None,
            up_since: None,
        }
    }

    pub fn level(&self) -> Level {
        self.levels[self.level]
    }

    pub fn rate(&self) -> u32 {
        self.rate
    }

    pub fn sent(&mut self, bytes: usize, now: Instant) {
        if self.acks {
            self.sent.push_back((now, bytes as u32));
            self.in_flight += bytes as u32;
        }
    }

    pub fn answered(&mut self, now: Instant) {
        let Some((at, bytes)) = self.sent.pop_front() else { return };
        self.in_flight -= bytes;
        let real = ms(now.saturating_duration_since(at));
        // A dropout says nothing about the speed before and after it: forget the old
        // measurements, and don't let its seconds dominate the average.
        if self.arrived.back().is_some_and(|a| now.saturating_duration_since(a.0) > Duration::from_millis(900)) {
            self.arrived.clear();
        }
        let took = real.min(self.base() + 500.0);
        if now.saturating_duration_since(self.best_since) > Duration::from_secs(5) {
            self.best = [self.best[1], f32::MAX];
            self.best_since = now;
        }
        self.best[1] = self.best[1].min(took);
        if self.avg == 0.0 {
            self.avg = took;
            self.var = took / 4.0;
        }
        self.var += ((took - self.avg).abs() - self.var) * 0.12;
        self.avg += (took - self.avg) * 0.2;
        self.arrived.push_back((now, bytes));
        while self.arrived.front().is_some_and(|a| now.saturating_duration_since(a.0) > Duration::from_millis(1500)) {
            self.arrived.pop_front();
        }
    }

    fn base(&self) -> f32 {
        let b = self.best[0].min(self.best[1]);
        if b == f32::MAX { 200.0 } else { b }
    }

    /// Extra answer time that is normal on this link: mobile networks vary a lot without being full.
    fn slack(&self) -> f32 {
        (40.0 + self.var * 2.5).clamp(60.0, 220.0)
    }

    /// Bits per second that got through lately (0 = not known yet).
    fn through(&self, now: Instant) -> u32 {
        if self.arrived.len() < 4 {
            return 0;
        }
        let span = now.saturating_duration_since(self.arrived[0].0).as_secs_f32().max(0.2);
        // The first one marks the start of the span.
        let bytes: u32 = self.arrived.iter().skip(1).map(|a| a.1).sum();
        (bytes as f32 * 8.0 / span) as u32
    }

    /// The link takes another picture now.
    pub fn may_send(&self, now: Instant) -> bool {
        let Some(first) = self.sent.front() else { return true };
        if !self.acks {
            return true;
        }
        let room = (self.base() + self.slack()) / 1000.0;
        self.sent.len() < MAX_IN_FLIGHT
            && ms(now.saturating_duration_since(first.0)) <= room * 1000.0
            && (self.in_flight as f32) * 8.0 < self.rate as f32 * room * 1.5
    }

    /// Nothing came back for so long that the connection must be dead.
    pub fn dead(&self, now: Instant) -> bool {
        self.sent.front().is_some_and(|f| now.saturating_duration_since(f.0) > Duration::from_secs(12))
    }

    /// Call often with whether a picture is waiting for room. True when rate or level changed.
    pub fn tick(&mut self, waiting: bool, now: Instant) -> bool {
        match (waiting, self.held_since) {
            (true, None) => self.held_since = Some(now),
            (false, Some(t)) => {
                self.held += now.saturating_duration_since(t);
                self.held_since = None;
            }
            _ => {}
        }
        let since = now.saturating_duration_since(self.checked);
        if !self.acks || since < Duration::from_millis(250) {
            return false;
        }
        self.checked = now;
        let mut held = std::mem::take(&mut self.held);
        if let Some(t) = self.held_since.replace(now) {
            held += now.saturating_duration_since(t);
        }
        if !waiting {
            self.held_since = None;
        }
        // Held back for a quarter of the time, or answers clearly late: the link is full.
        // Jitter alone delays answers too, by its own average: only clearly more counts.
        let late = self.avg - self.base() > 40.0 + self.var * 3.5;
        let blocked = held.as_secs_f32() > since.as_secs_f32() * 0.4;
        let full = blocked || (late && !self.sent.is_empty());
        let old = (self.rate, self.level);
        if full {
            self.calm_since = None;
            // One step per round trip: the effect of the last one must be visible first.
            let gap = Duration::from_millis((self.base() * 1.3).clamp(250.0, 900.0) as u64);
            // While nothing arrives at all, lowering once is enough.
            let silent = self.arrived.back().is_none_or(|a| a.0 < self.lowered);
            if now.saturating_duration_since(self.lowered) >= gap && (!silent || self.ceiling == 0) {
                self.lowered = now;
                let through = self.through(now);
                let mut next = self.rate as f32 * 0.82;
                // What got through is the link's limit only when more was waiting to go.
                if through > 0 && blocked && late {
                    next = next.min(through as f32 * 0.85);
                }
                self.ceiling = through.max(1);
                self.rate = (next.max(self.rate as f32 * 0.35) as u32).max(MIN_RATE);
            }
        } else {
            let calm = *self.calm_since.get_or_insert(now);
            if now.saturating_duration_since(calm) > Duration::from_millis(900) {
                let recent = self.ceiling > 0 && now.saturating_duration_since(self.lowered) < Duration::from_secs(8);
                let near = recent && self.rate as f32 > self.ceiling as f32 * 0.85;
                self.rate = ((self.rate as f32 * if near { 1.012 } else { 1.07 }) as u32 + 1000).min(self.max);
            }
        }
        self.pick_level(now);
        old != (self.rate, self.level)
    }

    fn pick_level(&mut self, now: Instant) {
        // Down at once: a size too big for the bitrate is a slide show.
        while self.level + 1 < self.levels.len() && (self.rate as f32) < self.levels[self.level].need as f32 * 0.85 {
            self.level += 1;
            self.up_since = None;
        }
        // Up only after the rate has stayed clearly high enough: every change costs a full picture.
        if self.level > 0 && self.rate as f32 >= self.levels[self.level - 1].need as f32 * 1.2 {
            if now.saturating_duration_since(*self.up_since.get_or_insert(now)) > Duration::from_millis(2500) {
                self.level -= 1;
                self.up_since = None;
            }
        } else {
            self.up_since = None;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Plays `secs` seconds of a changing screen over a link of `kbps(t)`, `rtt` ms with jitter.
    /// Returns (pictures per second, worst queue ms after the first 4 s, final height).
    fn play(smooth: bool, secs: u32, rtt: u32, jitter: u32, kbps: impl Fn(f32) -> f32) -> (f32, f32, u32) {
        let t0 = Instant::now();
        let mut p = Pace::new(true, smooth, true, t0);
        let mut answers: VecDeque<(u32, u32)> = VecDeque::new(); // (due ms, -)
        let (mut busy, mut n, mut worst, mut next, mut rnd) = (0f32, 0, 0f32, 0f32, 1u32);
        for now_ms in 0..secs * 1000 {
            let now = t0 + Duration::from_millis(now_ms as u64);
            while answers.front().is_some_and(|a| a.0 <= now_ms) {
                answers.pop_front();
                p.answered(now);
            }
            let l = p.level();
            let ready = now_ms as f32 >= next;
            if ready && p.may_send(now) {
                p.tick(false, now);
                next = now_ms as f32 + 1000.0 / l.fps as f32;
                let bytes = p.rate() / 8 / l.fps;
                busy = busy.max(now_ms as f32) + bytes as f32 * 8.0 / kbps(now_ms as f32 / 1000.0);
                rnd = rnd.wrapping_mul(1103515245).wrapping_add(12345);
                let due = busy as u32 + rtt + (rnd >> 16) % (jitter + 1);
                let due = due.max(answers.back().map_or(0, |a| a.0));
                answers.push_back((due, 0));
                p.sent(bytes as usize, now);
                n += 1;
                if now_ms > 4000 {
                    worst = worst.max(busy - now_ms as f32);
                }
            } else {
                p.tick(ready, now);
            }
        }
        (n as f32 / secs as f32, worst, p.level().height)
    }

    #[test]
    fn fits_every_link() {
        let (fps, queue, h) = play(false, 40, 100, 20, |_| 15_000.0);
        println!("15 Mbit/s: {fps:.0} fps, queue {queue:.0} ms, {h}p");
        assert!(fps > 25.0 && h >= 1080);
        let (fps, queue, h) = play(false, 40, 120, 120, |_| 8_000.0);
        println!("jittery 8 Mbit/s: {fps:.0} fps, queue {queue:.0} ms, {h}p");
        assert!(fps > 20.0 && h >= 720 && queue < 400.0);
        let (fps, queue, h) = play(false, 40, 160, 40, |_| 1_500.0);
        println!("1.5 Mbit/s: {fps:.0} fps, queue {queue:.0} ms, {h}p");
        assert!(fps > 18.0 && (360..=720).contains(&h) && queue < 500.0);
        let (fps, queue, h) = play(false, 40, 250, 80, |_| 300.0);
        println!("300 kbit/s: {fps:.0} fps, queue {queue:.0} ms, {h}p");
        assert!(fps > 7.0 && h <= 360 && queue < 900.0);
        // Drops for 15 s in the middle, then comes back.
        let (fps, _, h) = play(false, 70, 120, 30, |t| if t > 15.0 && t < 30.0 { 500.0 } else { 8_000.0 });
        println!("drop and recovery: {fps:.0} fps, {h}p at the end");
        assert!(h >= 720);
        let (_, _, h) = play(true, 40, 50, 10, |_| 50_000.0);
        assert_eq!(h, 540, "smooth never goes above 540p");
    }

    #[test]
    fn old_phones_are_never_held_back() {
        let t = Instant::now();
        let mut p = Pace::new(false, false, false, t);
        for _ in 0..500 {
            p.sent(100_000, t);
        }
        assert!(p.may_send(t + Duration::from_secs(9)) && !p.dead(t + Duration::from_secs(60)));
        assert!(!p.tick(true, t + Duration::from_secs(9)));
    }
}

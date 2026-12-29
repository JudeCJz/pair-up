//! Shared reliable input engine (Protocol v3 datagram 0x16 / 0x17).
//!
//! Cumulative pointer/scroll totals + numbered discrete events (clicks, keys, text, combos),
//! repeated until confirmed by the receiver's `0x17 INPUT_ACK`.

use crate::proto::Reader;
use std::collections::VecDeque;

const FRESH: u8 = 1;
const ASK: u8 = 2;

#[derive(Clone, Copy, Default, PartialEq, Eq, Debug)]
pub struct Totals {
    pub mx: i32,
    pub my: i32,
    pub sv: i32,
    pub sh: i32,
    pub abs_n: u32,
    pub ax: u16,
    pub ay: u16,
}

impl Totals {
    pub fn write_to(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&(self.mx as u32).to_le_bytes());
        out.extend_from_slice(&(self.my as u32).to_le_bytes());
        out.extend_from_slice(&(self.sv as u32).to_le_bytes());
        out.extend_from_slice(&(self.sh as u32).to_le_bytes());
        out.extend_from_slice(&self.abs_n.to_le_bytes());
        out.extend_from_slice(&self.ax.to_le_bytes());
        out.extend_from_slice(&self.ay.to_le_bytes());
    }

    pub fn read_from(r: &mut Reader) -> Option<Self> {
        let mut i = || r.u32().map(|v| v as i32);
        let (mx, my, sv, sh) = (i()?, i()?, i()?, i()?);
        Some(Self {
            mx,
            my,
            sv,
            sh,
            abs_n: r.u32()?,
            ax: r.u16()?,
            ay: r.u16()?,
        })
    }
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Step {
    Move(i32, i32),
    Scroll(i32, i32),
    Abs(u16, u16),
    Event(u8, Vec<u8>),
}

fn after(a: u32, b: u32) -> bool {
    (a.wrapping_sub(b) as i32) > 0
}

#[derive(Default)]
pub struct Ordered {
    epoch: Option<u32>,
    done: Totals,
    last: Option<u32>,
    seq: u32,
}

impl Ordered {
    fn go(&mut self, t: Totals, out: &mut Vec<Step>) {
        let (dx, dy) = (t.mx.wrapping_sub(self.done.mx), t.my.wrapping_sub(self.done.my));
        if (dx, dy) != (0, 0) {
            out.push(Step::Move(dx, dy));
        }
        if after(t.abs_n, self.done.abs_n) {
            out.push(Step::Abs(t.ax, t.ay));
        }
        let (v, h) = (t.sv.wrapping_sub(self.done.sv), t.sh.wrapping_sub(self.done.sh));
        if (v, h) != (0, 0) {
            out.push(Step::Scroll(v, h));
        }
        self.done = t;
    }

    pub fn accept(&mut self, seq: u32, p: &[u8]) -> Option<(Vec<Step>, Option<[u8; 8]>)> {
        let mut r = Reader::new(p);
        let (epoch, flags, now) = (r.u32()?, r.u8()?, Totals::read_from(&mut r)?);
        let mut events = Vec::new();
        for _ in 0..r.u8()? {
            let (no, at, ty, len) = (r.u32()?, Totals::read_from(&mut r)?, r.u8()?, r.u16()?);
            events.push((no, at, ty, r.take(len as usize)?.to_vec()));
        }
        let fresh = self.epoch != Some(epoch);
        if !fresh && !after(seq, self.seq) {
            return None;
        }
        self.seq = seq;
        if fresh {
            self.epoch = Some(epoch);
            self.done = if flags & FRESH != 0 { Totals::default() } else { now };
            self.last = None;
        }
        let mut out = Vec::new();
        let mut had_new = false;
        for (no, at, ty, data) in events {
            if self.last.is_some_and(|l| !after(no, l)) {
                continue;
            }
            self.go(at, &mut out);
            out.push(Step::Event(ty, data));
            self.last = Some(no);
            had_new = true;
        }
        if had_new || after(now.abs_n, self.done.abs_n) || self.last.is_none() || self.last == Some(0) {
            self.go(now, &mut out);
        }
        let ack = (flags & ASK != 0).then(|| {
            let mut b = [0u8; 8];
            b[..4].copy_from_slice(&epoch.to_le_bytes());
            b[4..].copy_from_slice(&self.last.unwrap_or(0).to_le_bytes());
            b
        });
        Some((out, ack))
    }
}

/// Sender-side input queue shared with Android via UniFFI.
#[derive(uniffi::Object)]
pub struct InputQueue {
    inner: std::sync::Mutex<QueueState>,
}

struct QueueState {
    epoch: u32,
    next_no: u32,
    acked_no: u32,
    totals: Totals,
    pending: VecDeque<(u32, Totals, u8, Vec<u8>)>,
}

#[uniffi::export]
impl InputQueue {
    #[uniffi::constructor]
    pub fn new(epoch: u32) -> Self {
        Self {
            inner: std::sync::Mutex::new(QueueState {
                epoch,
                next_no: 1,
                acked_no: 0,
                totals: Totals::default(),
                pending: VecDeque::new(),
            }),
        }
    }

    pub fn add_move(&self, dx: i32, dy: i32) {
        let mut g = self.inner.lock().unwrap();
        g.totals.mx = g.totals.mx.wrapping_add(dx);
        g.totals.my = g.totals.my.wrapping_add(dy);
    }

    pub fn add_scroll(&self, dv: i32, dh: i32) {
        let mut g = self.inner.lock().unwrap();
        g.totals.sv = g.totals.sv.wrapping_add(dv);
        g.totals.sh = g.totals.sh.wrapping_add(dh);
    }

    pub fn set_abs(&self, x: u16, y: u16) {
        let mut g = self.inner.lock().unwrap();
        g.totals.abs_n = g.totals.abs_n.wrapping_add(1);
        g.totals.ax = x;
        g.totals.ay = y;
    }

    pub fn push_event(&self, ty: u8, data: Vec<u8>) {
        let mut g = self.inner.lock().unwrap();
        let no = g.next_no;
        g.next_no = g.next_no.wrapping_add(1).max(1);
        let t = g.totals;
        g.pending.push_back((no, t, ty, data));
    }

    pub fn ack(&self, epoch: u32, last_no: u32) {
        let mut g = self.inner.lock().unwrap();
        if g.epoch != epoch {
            return;
        }
        if after(last_no, g.acked_no) {
            g.acked_no = last_no;
        }
        while let Some((no, _, _, _)) = g.pending.front() {
            if !after(*no, g.acked_no) {
                g.pending.pop_front();
            } else {
                break;
            }
        }
    }

    pub fn build_packet(&self, ask_ack: bool) -> Vec<u8> {
        let g = self.inner.lock().unwrap();
        let mut out = Vec::with_capacity(64);
        out.extend_from_slice(&g.epoch.to_le_bytes());
        let mut flags = if g.acked_no == 0 { FRESH } else { 0 };
        if ask_ack || !g.pending.is_empty() {
            flags |= ASK;
        }
        out.push(flags);
        g.totals.write_to(&mut out);
        let count = g.pending.len().min(255) as u8;
        out.push(count);
        for (no, at, ty, data) in g.pending.iter().take(count as usize) {
            out.extend_from_slice(&no.to_le_bytes());
            at.write_to(&mut out);
            out.push(*ty);
            out.extend_from_slice(&(data.len() as u16).to_le_bytes());
            out.extend_from_slice(data);
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ordered_recovers_lost_packets_and_acks() {
        let q = InputQueue::new(42);
        q.add_move(10, 20);
        q.push_event(0x20, vec![1, 1]); // left down
        let _lost = q.build_packet(true);

        q.add_move(5, -3);
        let pkt2 = q.build_packet(true);

        let mut rx = Ordered::default();
        let (steps, ack) = rx.accept(2, &pkt2).expect("accepts pkt2");
        assert!(steps.contains(&Step::Move(10, 20)));
        assert!(steps.contains(&Step::Event(0x20, vec![1, 1])));
        assert!(steps.contains(&Step::Move(5, -3)));
        let ack = ack.expect("ack requested");
        assert_eq!(u32::from_le_bytes(ack[..4].try_into().unwrap()), 42);
        assert_eq!(u32::from_le_bytes(ack[4..].try_into().unwrap()), 1);

        q.ack(42, 1);
        let pkt3 = q.build_packet(false);
        let (steps3, _) = rx.accept(3, &pkt3).expect("accepts pkt3");
        assert!(steps3.is_empty());
    }
}

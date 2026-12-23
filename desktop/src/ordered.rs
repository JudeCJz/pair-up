//! Input that survives a bad link (UDP type 0x16, v1.9).
//!
//! The phone never says "move by 5", it says "since we started I moved 1205 in all": whatever got
//! lost is made good by the next packet. Clicks, keys and text are numbered and sent again in every
//! packet until this PC confirms them, each with the pointer totals at the moment it happened, so
//! they are applied once, in order, and at the right spot. Packets may arrive twice, late or by two
//! ways at once (Wi-Fi and the internet) without harm.
//!
//! Payload: `epoch u32, flags u8 (1 = nothing confirmed yet in this epoch, 2 = answer please),
//! totals, n u8, n x (number u32, totals, type u8, len u16, data)`; totals = `move x, move y,
//! scroll v, scroll h (i32, wrapping), absolute count u32, x u16, y u16`. Type and data of an event
//! are those of BUTTON, KEY, TEXT and COMBO. Answer (0x17): `epoch u32, last event number u32`.

use crate::proto::Reader;

const FRESH: u8 = 1;
const ASK: u8 = 2;

#[derive(Clone, Copy, Default, PartialEq, Debug)]
struct Totals {
    mx: i32,
    my: i32,
    sv: i32,
    sh: i32,
    abs_n: u32,
    ax: u16,
    ay: u16,
}

fn totals(r: &mut Reader) -> Option<Totals> {
    let mut i = || r.u32().map(|v| v as i32);
    let (mx, my, sv, sh) = (i()?, i()?, i()?, i()?);
    Some(Totals { mx, my, sv, sh, abs_n: r.u32()?, ax: r.u16()?, ay: r.u16()? })
}

#[derive(PartialEq, Debug)]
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
    /// Newest event applied.
    last: Option<u32>,
    /// Newest packet whose totals were applied.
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

    /// What to do now, and the answer if one is wanted. None = broken or outdated packet.
    pub fn accept(&mut self, seq: u32, p: &[u8]) -> Option<(Vec<Step>, Option<[u8; 8]>)> {
        let mut r = Reader::new(p);
        let (epoch, flags, now) = (r.u32()?, r.u8()?, totals(&mut r)?);
        let mut events = Vec::new();
        for _ in 0..r.u8()? {
            let (no, at, ty, len) = (r.u32()?, totals(&mut r)?, r.u8()?, r.u16()?);
            events.push((no, at, ty, r.take(len as usize)?));
        }
        match self.epoch {
            Some(e) if e == epoch => {}
            Some(e) if !after(epoch, e) => return None,
            _ => {
                self.epoch = Some(epoch);
                self.seq = seq.wrapping_sub(1);
                // This PC joins in the middle (it was restarted, the phone was away): what was
                // moved before is over and must not come as one jump.
                self.done = if flags & FRESH != 0 { Totals::default() } else { events.first().map_or(now, |e| e.1) };
            }
        }
        let mut out = Vec::new();
        let answer = flags & ASK != 0 || !events.is_empty();
        for (no, at, ty, data) in events {
            if self.last.is_none_or(|l| after(no, l)) {
                self.go(at, &mut out);
                out.push(Step::Event(ty, data.to_vec()));
                self.last = Some(no);
            }
        }
        if after(seq, self.seq) {
            self.seq = seq;
            self.go(now, &mut out);
        }
        let ack = answer.then(|| {
            let mut a = [0u8; 8];
            a[..4].copy_from_slice(&epoch.to_le_bytes());
            a[4..].copy_from_slice(&self.last.unwrap_or(0).to_le_bytes());
            a
        });
        Some((out, ack))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t(mx: i32) -> Totals {
        Totals { mx, ..Default::default() }
    }

    fn put(b: &mut Vec<u8>, t: Totals) {
        for v in [t.mx, t.my, t.sv, t.sh, t.abs_n as i32] {
            b.extend(v.to_le_bytes());
        }
        b.extend(t.ax.to_le_bytes());
        b.extend(t.ay.to_le_bytes());
    }

    fn packet(epoch: u32, flags: u8, now: Totals, ev: &[(u32, Totals, u8)]) -> Vec<u8> {
        let mut b = epoch.to_le_bytes().to_vec();
        b.push(flags);
        put(&mut b, now);
        b.push(ev.len() as u8);
        for (no, at, key) in ev {
            b.extend(no.to_le_bytes());
            put(&mut b, *at);
            b.extend([0x20, 1, 0, *key]);
        }
        b
    }

    fn ev(k: u8) -> Step {
        Step::Event(0x20, vec![k])
    }

    #[test]
    fn lost_moves_are_made_good_and_clicks_land_where_they_were_made() {
        let mut o = Ordered::default();
        assert_eq!(o.accept(1, &packet(9, 1, t(10), &[])).unwrap(), (vec![Step::Move(10, 0)], None));
        // Packet 2 (moved to 30, key 1 at 25) is lost; 3 repeats the key.
        let p2 = packet(9, 1, t(30), &[(100, t(25), 1)]);
        let p3 = packet(9, 1, t(40), &[(100, t(25), 1), (101, t(40), 2)]);
        let (s, ack) = o.accept(3, &p3).unwrap();
        assert_eq!(s, [Step::Move(15, 0), ev(1), Step::Move(15, 0), ev(2)]);
        assert_eq!(ack.unwrap()[4..], 101u32.to_le_bytes());
        // Late, and the same one twice: nothing happens again, but both are answered.
        assert_eq!(o.accept(2, &p2).unwrap().0, []);
        let (s, ack) = o.accept(3, &p3).unwrap();
        assert!(s.is_empty() && ack.is_some());
    }

    #[test]
    fn a_restart_never_jumps() {
        let mut o = Ordered::default();
        let (s, _) = o.accept(5, &packet(9, 0, t(5000), &[(7, t(4990), 1)])).unwrap();
        assert_eq!(s, [ev(1), Step::Move(10, 0)]);
        // The phone starts counting again; an old packet of before is ignored, events go on.
        assert_eq!(o.accept(6, &packet(10, 1, t(3), &[(7, t(0), 1)])).unwrap().0, [Step::Move(3, 0)]);
        assert!(o.accept(7, &packet(9, 0, t(9000), &[])).is_none());
    }

    #[test]
    fn totals_wrap_and_absolute_goes_once() {
        let mut o = Ordered::default();
        o.accept(1, &packet(1, 0, t(i32::MAX), &[]));
        assert_eq!(o.accept(2, &packet(1, 0, t(i32::MIN), &[])).unwrap().0, [Step::Move(1, 0)]);
        let a = Totals { mx: i32::MIN, abs_n: 1, ax: 7, ay: 8, ..Default::default() };
        assert_eq!(o.accept(3, &packet(1, 0, a, &[])).unwrap().0, [Step::Abs(7, 8)]);
        assert_eq!(o.accept(4, &packet(1, 0, a, &[])).unwrap().0, []);
    }

    #[test]
    fn broken_packets_do_nothing() {
        let mut o = Ordered::default();
        let p = packet(1, 1, t(5), &[(1, t(5), 1)]);
        for n in 0..p.len() {
            assert!(o.accept(1, &p[..n]).is_none(), "{n}");
        }
        assert!(o.accept(1, &p).is_some());
    }
}

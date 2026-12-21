//! Input events sent from the tray app to the lock screen helper while Windows is locked.
//! A batch is a sequence of `tag u8 + fields` (little-endian). Decoding stops at the first
//! malformed event, so a bad batch can never be misread as different input.

use crate::proto::Reader;

#[derive(Clone, Debug, PartialEq)]
pub enum Ev {
    /// Relative mouse move.
    Move(i16, i16),
    /// Pointer over the primary screen, 0..65535 both ways.
    Abs(u16, u16),
    /// Mouse button 1-5, down (true) or up.
    Button(u8, bool),
    /// Wheel: vertical, horizontal (120 = one notch).
    Scroll(i16, i16),
    /// Virtual key down (true) or up.
    Key(u16, bool),
    /// Virtual key press and release.
    Tap(u16),
    /// Text typed as Unicode, `\n` = Enter.
    Text(String),
    /// Keys pressed in order and released in reverse.
    Combo(Vec<u16>),
}

const MAX_TEXT: usize = 4000;
const MAX_COMBO: usize = 8;

pub fn encode(evs: &[Ev]) -> Vec<u8> {
    let mut out = Vec::new();
    for ev in evs {
        match ev {
            Ev::Move(x, y) => {
                out.push(1);
                out.extend_from_slice(&x.to_le_bytes());
                out.extend_from_slice(&y.to_le_bytes());
            }
            Ev::Abs(x, y) => {
                out.push(2);
                out.extend_from_slice(&x.to_le_bytes());
                out.extend_from_slice(&y.to_le_bytes());
            }
            Ev::Button(b, down) => out.extend_from_slice(&[3, *b, *down as u8]),
            Ev::Scroll(v, h) => {
                out.push(4);
                out.extend_from_slice(&v.to_le_bytes());
                out.extend_from_slice(&h.to_le_bytes());
            }
            Ev::Key(vk, down) => {
                out.push(5);
                out.extend_from_slice(&vk.to_le_bytes());
                out.push(*down as u8);
            }
            Ev::Tap(vk) => {
                out.push(6);
                out.extend_from_slice(&vk.to_le_bytes());
            }
            Ev::Text(s) => {
                let mut end = s.len().min(MAX_TEXT);
                while !s.is_char_boundary(end) {
                    end -= 1;
                }
                out.push(7);
                out.extend_from_slice(&(end as u16).to_le_bytes());
                out.extend_from_slice(&s.as_bytes()[..end]);
            }
            Ev::Combo(vks) => {
                let n = vks.len().min(MAX_COMBO);
                out.push(8);
                out.push(n as u8);
                for vk in &vks[..n] {
                    out.extend_from_slice(&vk.to_le_bytes());
                }
            }
        }
    }
    out
}

pub fn decode(b: &[u8]) -> Vec<Ev> {
    let mut r = Reader::new(b);
    let mut out = Vec::new();
    while let Some(tag) = r.u8() {
        let ev = match tag {
            1 => r.i16().zip(r.i16()).map(|(x, y)| Ev::Move(x, y)),
            2 => r.u16().zip(r.u16()).map(|(x, y)| Ev::Abs(x, y)),
            3 => r.u8().zip(r.u8()).map(|(b, d)| Ev::Button(b, d != 0)),
            4 => r.i16().zip(r.i16()).map(|(v, h)| Ev::Scroll(v, h)),
            5 => r.u16().zip(r.u8()).map(|(vk, d)| Ev::Key(vk, d != 0)),
            6 => r.u16().map(Ev::Tap),
            7 => r
                .u16()
                .and_then(|n| r.take((n as usize).min(MAX_TEXT)))
                .and_then(|t| std::str::from_utf8(t).ok())
                .map(|t| Ev::Text(t.to_string())),
            8 => r.u8().and_then(|n| {
                let n = (n as usize).min(MAX_COMBO);
                let vks: Vec<u16> = (0..n).filter_map(|_| r.u16()).collect();
                (vks.len() == n).then_some(Ev::Combo(vks))
            }),
            _ => None,
        };
        match ev {
            Some(e) => out.push(e),
            None => break,
        }
    }
    out
}

/// Injects one event with SendInput (helper process only; the tray never calls this).
pub fn apply(ev: &Ev) {
    use crate::input;
    match ev {
        Ev::Move(x, y) => input::mouse_move(*x, *y),
        Ev::Abs(x, y) => input::move_to(*x, *y),
        Ev::Button(b, d) => input::mouse_button(*b, *d),
        Ev::Scroll(v, h) => input::scroll(*v, *h),
        Ev::Key(vk, d) => input::key_event(*vk, *d),
        Ev::Tap(vk) => input::key_tap(*vk),
        Ev::Text(t) => input::text(t),
        Ev::Combo(v) => input::combo(v),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip() {
        let evs = vec![
            Ev::Move(-5, 300),
            Ev::Abs(0, 65535),
            Ev::Button(1, true),
            Ev::Button(1, false),
            Ev::Scroll(-120, 120),
            Ev::Key(0x41, true),
            Ev::Key(0x41, false),
            Ev::Tap(0x0D),
            Ev::Text("1234 pässwörd\n".into()),
            Ev::Combo(vec![0x11, 0x41]),
        ];
        assert_eq!(decode(&encode(&evs)), evs);
    }

    #[test]
    fn stops_at_garbage() {
        // Unknown tag in the middle: everything after it is dropped.
        let mut b = encode(&[Ev::Tap(0x20)]);
        b.push(0xEE);
        b.extend_from_slice(&encode(&[Ev::Tap(0x0D)]));
        assert_eq!(decode(&b), vec![Ev::Tap(0x20)]);
        // Truncated event at the end.
        let mut b = encode(&[Ev::Tap(0x20)]);
        b.extend_from_slice(&[1, 0x05, 0x00]);
        assert_eq!(decode(&b), vec![Ev::Tap(0x20)]);
        assert_eq!(decode(&[99, 1, 2, 3]), vec![]);
        assert_eq!(decode(&[]), vec![]);
        // Text that claims more bytes than there are.
        assert_eq!(decode(&[7, 10, 0, b'a']), vec![]);
        // Invalid UTF-8 text is dropped, not guessed.
        assert_eq!(decode(&[7, 1, 0, 0xFF]), vec![]);
    }

    #[test]
    fn caps_long_input() {
        let long = "é".repeat(3000); // 6000 bytes
        let d = decode(&encode(&[Ev::Text(long)]));
        let Ev::Text(t) = &d[0] else { panic!() };
        assert!(t.len() <= MAX_TEXT && t.chars().all(|c| c == 'é'));
        let d = decode(&encode(&[Ev::Combo(vec![1; 20])]));
        assert_eq!(d, vec![Ev::Combo(vec![1; MAX_COMBO])]);
    }
}

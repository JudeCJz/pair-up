//! Real multi-touch on the PC (Windows touch injection), for screen view's Touch mode:
//! pinch-zoom, two-finger scroll and swipes work in apps as on a touchscreen laptop.
//!
//! Each TOUCH packet carries the full list of fingers currently down. Comparing with the
//! previous list gives DOWN (new), UPDATE (still down) and UP (gone), so a lost packet is
//! corrected by the next one, and silence releases everything.

use std::collections::HashMap;
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::{POINT, RECT};
use windows_sys::Win32::UI::Input::Pointer::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

pub struct Touch {
    ready: bool,
    tried: bool,
    active: HashMap<u8, (i32, i32)>,
    last: Instant,
}

fn contact(id: u8, x: i32, y: i32, flags: u32) -> POINTER_TOUCH_INFO {
    let mut t: POINTER_TOUCH_INFO = unsafe { std::mem::zeroed() };
    t.pointerInfo.pointerType = PT_TOUCH;
    t.pointerInfo.pointerId = id as u32;
    t.pointerInfo.pointerFlags = flags;
    t.pointerInfo.ptPixelLocation = POINT { x, y };
    t.touchFlags = 0;
    t.touchMask = TOUCH_MASK_CONTACTAREA | TOUCH_MASK_ORIENTATION | TOUCH_MASK_PRESSURE;
    t.rcContact = RECT { left: x - 4, top: y - 4, right: x + 4, bottom: y + 4 };
    t.orientation = 90;
    t.pressure = 32000;
    t
}

impl Touch {
    pub fn new() -> Touch {
        Touch { ready: false, tried: false, active: HashMap::new(), last: Instant::now() }
    }

    /// `points`: (finger id, x 0..65535, y 0..65535) over the screen-view monitor.
    pub fn apply(&mut self, points: &[(u8, u16, u16)]) {
        if crate::input::test_log(|| format!("touch {points:?}")) {
            return;
        }
        if !self.tried {
            self.tried = true;
            self.ready = unsafe { InitializeTouchInjection(10, TOUCH_FEEDBACK_DEFAULT) } != 0;
        }
        if !self.ready {
            return;
        }
        self.last = Instant::now();
        // Over the screen-view monitor (touch injection takes desktop pixels).
        let (ml, mt, mr, mb) = crate::screen::view_rect();
        let (w, h) = ((mr - ml) as i64, (mb - mt) as i64);
        let mut frame = Vec::new();
        let mut next = HashMap::new();
        for &(id, nx, ny) in points.iter().take(10) {
            let x = ml + (nx as i64 * (w - 1) / 65535) as i32;
            let y = mt + (ny as i64 * (h - 1) / 65535) as i32;
            let flags = if self.active.contains_key(&id) {
                POINTER_FLAG_UPDATE | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT
            } else {
                POINTER_FLAG_DOWN | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT
            };
            frame.push(contact(id, x, y, flags));
            next.insert(id, (x, y));
        }
        for (&id, &(x, y)) in &self.active {
            if !next.contains_key(&id) {
                frame.push(contact(id, x, y, POINTER_FLAG_UP));
            }
        }
        self.active = next;
        if !frame.is_empty() {
            unsafe {
                InjectTouchInput(frame.len() as u32, frame.as_ptr());
            }
        }
    }

    /// Lifts every finger if the phone went quiet (lost packets, app closed mid-touch).
    pub fn watchdog(&mut self) {
        if !self.active.is_empty() && self.last.elapsed() > Duration::from_millis(600) {
            self.apply(&[]);
        }
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn touch_injection_available() {
        let mut t = super::Touch::new();
        t.apply(&[]); // initialises, injects nothing
        println!("touch injection ready: {}", t.ready);
        assert!(t.ready);
    }
}

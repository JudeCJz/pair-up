//! Injects mouse/keyboard input with SendInput and runs system actions.
//! While Windows is locked, mouse and keyboard events go to the lock screen service instead
//! (see lockclient.rs); SendInput from here can't reach the lock screen.

use std::mem::size_of;
use crate::lockclient::route;
use crate::lockinput::Ev;
use std::os::windows::process::CommandExt;
use windows_sys::Win32::System::Power::SetSuspendState;
use windows_sys::Win32::System::Shutdown::{ExitWindowsEx, LockWorkStation, EWX_LOGOFF, SHUTDOWN_REASON};
use windows_sys::Win32::UI::Input::KeyboardAndMouse::*;

const CREATE_NO_WINDOW: u32 = 0x0800_0000;

/// Test instances never touch the user's mouse and keyboard: what they would do goes to the file
/// PAIRUP_TEST_INPUT, one line each. True = this is a test instance, do nothing.
pub fn test_log(line: impl FnOnce() -> String) -> bool {
    if crate::proto::test_port().is_none() {
        return false;
    }
    if let Some(p) = std::env::var_os("PAIRUP_TEST_INPUT") {
        use std::io::Write;
        if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(p) {
            let _ = writeln!(f, "{}", line());
        }
    }
    true
}

fn send(inputs: &[INPUT]) {
    if inputs.is_empty() || test_log(|| format!("{} inputs", inputs.len())) {
        return;
    }
    unsafe {
        SendInput(inputs.len() as u32, inputs.as_ptr(), size_of::<INPUT>() as i32);
    }
}

fn mouse(dx: i32, dy: i32, data: i32, flags: u32) -> INPUT {
    let mut i: INPUT = unsafe { std::mem::zeroed() };
    i.r#type = INPUT_MOUSE;
    i.Anonymous.mi = MOUSEINPUT { dx, dy, mouseData: data as u32, dwFlags: flags as _, time: 0, dwExtraInfo: 0 };
    i
}

fn is_extended(vk: u16) -> bool {
    matches!(
        vk,
        0x21..=0x28   // PgUp PgDn End Home arrows
        | 0x2C..=0x2E // PrintScreen Insert Delete
        | 0x5B..=0x5D // LWin RWin Apps
        | 0x6F        // Numpad /
        | 0x90        // NumLock
        | 0xA3 | 0xA5 // RCtrl RAlt
    )
}

fn key(vk: u16, down: bool) -> INPUT {
    let mut i: INPUT = unsafe { std::mem::zeroed() };
    i.r#type = INPUT_KEYBOARD;
    let scan = unsafe { MapVirtualKeyW(vk as u32, MAPVK_VK_TO_VSC) } as u16;
    let mut flags = 0u32;
    if is_extended(vk) {
        flags |= KEYEVENTF_EXTENDEDKEY as u32;
    }
    if !down {
        flags |= KEYEVENTF_KEYUP as u32;
    }
    i.Anonymous.ki = KEYBDINPUT { wVk: vk, wScan: scan, dwFlags: flags as _, time: 0, dwExtraInfo: 0 };
    i
}

fn unicode(unit: u16, down: bool) -> INPUT {
    let mut i: INPUT = unsafe { std::mem::zeroed() };
    i.r#type = INPUT_KEYBOARD;
    let mut flags = KEYEVENTF_UNICODE as u32;
    if !down {
        flags |= KEYEVENTF_KEYUP as u32;
    }
    i.Anonymous.ki = KEYBDINPUT { wVk: 0, wScan: unit, dwFlags: flags as _, time: 0, dwExtraInfo: 0 };
    i
}

/// Maps normalized coordinates over a monitor (0..65535; monitor at mx, my, size mw x mh in desktop
/// pixels) to virtual-desktop absolute coordinates (0..65535). A single monitor that is the whole
/// virtual desktop passes straight through, so nothing is lost to double rounding.
#[allow(clippy::too_many_arguments)]
fn compute_abs_coords(nx: u16, ny: u16, mx: i32, my: i32, mw: i32, mh: i32, vx: i32, vy: i32, vw: i32, vh: i32) -> (i32, i32) {
    if mw == vw && mh == vh && mx == vx && my == vy {
        return (nx as i32, ny as i32);
    }
    let mw = mw.max(2) as i64;
    let mh = mh.max(2) as i64;
    let vw = vw.max(2) as i64;
    let vh = vh.max(2) as i64;
    let px = mx as i64 + (nx as i64 * (mw - 1) + 65535 / 2) / 65535;
    let py = my as i64 + (ny as i64 * (mh - 1) + 65535 / 2) / 65535;
    let ax = (((px - vx as i64) * 65535 + (vw - 1) / 2) / (vw - 1)) as i32;
    let ay = (((py - vy as i64) * 65535 + (vh - 1) / 2) / (vh - 1)) as i32;
    (ax, ay)
}

/// Moves the pointer to a point on the screen-view monitor (the one being streamed, else the
/// primary) given as 0..65535 in both axes.
pub fn move_to(nx: u16, ny: u16) {
    if test_log(|| format!("abs {nx} {ny}")) {
        return;
    }
    if route(|| Ev::Abs(nx, ny)) {
        return;
    }
    use windows_sys::Win32::UI::WindowsAndMessaging::*;
    unsafe {
        let (l, t, r, b) = crate::screen::view_rect();
        let (vx, vy) = (GetSystemMetrics(SM_XVIRTUALSCREEN), GetSystemMetrics(SM_YVIRTUALSCREEN));
        let (vw, vh) = (GetSystemMetrics(SM_CXVIRTUALSCREEN), GetSystemMetrics(SM_CYVIRTUALSCREEN));
        let (ax, ay) = compute_abs_coords(nx, ny, l, t, r - l, b - t, vx, vy, vw, vh);
        send(&[mouse(ax, ay, 0, (MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK) as u32)]);
    }
}

/// Any distance, in steps the lock screen's 16-bit events can carry.
pub fn mouse_move_far(dx: i32, dy: i32) {
    in_steps(dx, dy, mouse_move);
}

pub fn scroll_far(v: i32, h: i32) {
    in_steps(v, h, scroll);
}

fn in_steps(mut a: i32, mut b: i32, go: impl Fn(i16, i16)) {
    const MAX: i32 = i16::MAX as i32;
    for _ in 0..8 {
        let (x, y) = (a.clamp(-MAX, MAX), b.clamp(-MAX, MAX));
        if (x, y) == (0, 0) {
            return;
        }
        go(x as i16, y as i16);
        (a, b) = (a - x, b - y);
    }
}

pub fn mouse_move(dx: i16, dy: i16) {
    if test_log(|| format!("move {dx} {dy}")) {
        return;
    }
    if route(|| Ev::Move(dx, dy)) {
        return;
    }
    send(&[mouse(dx as i32, dy as i32, 0, MOUSEEVENTF_MOVE as u32)]);
}

/// 1 left, 2 right, 3 middle, 4 back (X1), 5 forward (X2).
pub fn mouse_button(button: u8, down: bool) {
    if test_log(|| format!("button {button} {}", down as u8)) {
        return;
    }
    if route(|| Ev::Button(button, down)) {
        return;
    }
    let (flags, data) = match (button, down) {
        (1, true) => (MOUSEEVENTF_LEFTDOWN, 0),
        (1, false) => (MOUSEEVENTF_LEFTUP, 0),
        (2, true) => (MOUSEEVENTF_RIGHTDOWN, 0),
        (2, false) => (MOUSEEVENTF_RIGHTUP, 0),
        (3, true) => (MOUSEEVENTF_MIDDLEDOWN, 0),
        (3, false) => (MOUSEEVENTF_MIDDLEUP, 0),
        (4, true) => (MOUSEEVENTF_XDOWN, 1),
        (4, false) => (MOUSEEVENTF_XUP, 1),
        (5, true) => (MOUSEEVENTF_XDOWN, 2),
        (5, false) => (MOUSEEVENTF_XUP, 2),
        _ => return,
    };
    send(&[mouse(0, 0, data, flags as u32)]);
}

pub fn scroll(v: i16, h: i16) {
    if test_log(|| format!("scroll {v} {h}")) {
        return;
    }
    if route(|| Ev::Scroll(v, h)) {
        return;
    }
    let mut ev = Vec::with_capacity(2);
    if v != 0 {
        ev.push(mouse(0, 0, v as i32, MOUSEEVENTF_WHEEL as u32));
    }
    if h != 0 {
        ev.push(mouse(0, 0, h as i32, MOUSEEVENTF_HWHEEL as u32));
    }
    send(&ev);
}

pub fn key_event(vk: u16, down: bool) {
    if test_log(|| format!("key {vk} {}", down as u8)) {
        return;
    }
    if route(|| Ev::Key(vk, down)) {
        return;
    }
    send(&[key(vk, down)]);
}

pub fn key_tap(vk: u16) {
    if test_log(|| format!("tap {vk}")) {
        return;
    }
    if route(|| Ev::Tap(vk)) {
        return;
    }
    send(&[key(vk, true), key(vk, false)]);
}

pub fn combo(vks: &[u16]) {
    if test_log(|| format!("combo {vks:?}")) {
        return;
    }
    if route(|| Ev::Combo(vks.to_vec())) {
        return;
    }
    let mut ev: Vec<INPUT> = vks.iter().map(|&v| key(v, true)).collect();
    ev.extend(vks.iter().rev().map(|&v| key(v, false)));
    send(&ev);
}

pub fn text(s: &str) {
    if test_log(|| format!("text {s}")) {
        return;
    }
    if route(|| Ev::Text(s.to_string())) {
        return;
    }
    let mut ev = Vec::with_capacity(s.len() * 2);
    for ch in s.chars() {
        match ch {
            '\n' => {
                ev.push(key(0x0D, true));
                ev.push(key(0x0D, false));
            }
            '\r' => {}
            '\t' => {
                ev.push(key(0x09, true));
                ev.push(key(0x09, false));
            }
            _ => {
                let mut buf = [0u16; 2];
                for &unit in ch.encode_utf16(&mut buf).iter() {
                    ev.push(unicode(unit, true));
                    ev.push(unicode(unit, false));
                }
            }
        }
    }
    send(&ev);
}

fn run(program: &str, args: &[&str]) {
    let _ = std::process::Command::new(program).args(args).creation_flags(CREATE_NO_WINDOW).spawn();
}

/// Returns true if the action is "display off", which must run on the UI thread.
pub fn system(action: u8, power_allowed: bool) -> bool {
    match action {
        1 => unsafe {
            LockWorkStation();
        },
        5 => run("shutdown", &["/a"]),
        7 => return true,
        2 | 3 | 4 | 6 if !power_allowed => {}
        2 => unsafe {
            SetSuspendState(0, 0, 0);
        },
        3 => run("shutdown", &["/s", "/t", "20", "/c", "Pair Up: shutting down in 20 seconds."]),
        4 => run("shutdown", &["/r", "/t", "20", "/c", "Pair Up: restarting in 20 seconds."]),
        6 => unsafe {
            ExitWindowsEx(EWX_LOGOFF, 0 as SHUTDOWN_REASON);
        },
        _ => {}
    }
    false
}

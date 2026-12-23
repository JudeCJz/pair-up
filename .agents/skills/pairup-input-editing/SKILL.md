---
name: pairup-input-editing
description: Pair Up Android app - gamepad (fixed layout), keyboard modifier keys (tap, chord, long-press lock), the PC button (connection color and power controls). Use when changing any of them.
---

# Pair Up: gamepad and keyboard modifiers

## Gamepad
`ui/screens/GamepadScreen.kt`: fixed layout (`defaultSpot`), also used by the screen view's overlay. The layout editor and
its profiles were removed in 1.8 on the user's wish; don't bring them back.

## Keyboard modifiers (Ctrl, Shift, Win, Alt)
File: `ui/screens/KeyboardScreen.kt`, class `Modifiers`.
- Short tap = normal key tap (Win alone opens Start).
- Hold while pressing other keys = chord; never locks.
- Long press (`LONG_PRESS_MS` = 450 ms) with no other key = locked down, lit red, haptic at the
  moment it locks. Stays down until tapped again; keys pressed meanwhile combine with it.
- Unlocking a Win/Alt that was never used sends `VK_NONE` first so Start / menu bar don't open.
- Only modifiers latch. Other keys tap or auto-repeat; Caps Lock toggles.
- `releaseAll()` runs on dispose, stop and disconnect so nothing stays stuck on the PC.

## PC button and Disconnect
Files: `ui/Components.kt` (`StatusDot`, `linkColor`, `statusText`), `ui/AppRoot.kt`
(`PcButton`, `ConnectionSheet`, `ConnectionBanner`, `FollowPcAddress`), `net/Connection.kt`.
- Colour: red to green by `Connection.strength` while online, orange and pulsing while connecting, grey (`NoLink`)
  when nothing is connected.
- One power button carries the color. Tap it -> sheet (also `Go.Connection` and `Go.PowerBar`) with the `PowerBar` and
  Disconnect. It stays open during the restart / shutdown countdown, which has the Cancel button.
- In the sheet: Disconnect (red outline) calls `conn.disconnect()`, which sets
  `userDisconnected` and sends BYE. While set, `FollowPcAddress` does not reconnect, the status
  reads "Disconnected", and a slim banner offers Connect. Any `conn.start(...)` (Connect button,
  reopening the app) clears it.

## Power bar (in the PC button's sheet)
Files: `ui/PowerRow.kt` (`PowerBar`), `data/Prefs.kt` (`powerOrder`, `powerHidden`), Settings > Power bar.
- Keys: lock, screen_off, sleep, sign_out, restart, shutdown. Order is normalized (unknown keys
  dropped, missing ones appended), so new actions show up after updates.
- Settings rows: long-press and drag to reorder, eye button to hide/show, Reset restores both.
- With everything hidden, the bar shows a hint pointing back to Settings.

## Verify
`cd android; .\gradlew.bat :app:compileDebugKotlin`, then on a phone: long-press Shift (locks, letters
uppercase), tap Win (Start opens), hold Ctrl + tap C (copies, Ctrl not locked).

## Touchpad and air mouse (v1.9)
- `ui/screens/TouchpadScreen.kt`: `Pad` (gestures, glide, 3 dp dead zone so a tap doesn't move the pointer), `AirMouseSensor` with
  the gyro math in `ui/AirMotion.kt`, both shared with the Air pointer widget and the laser.
- The bigger pointer in air mode is a temporary Windows setting: `bigcursor.rs` must always put the old size back, also after a crash.

## v1.4.26 additions (phone + PC)
- **Several PCs**: `Prefs.pcs` (JSON `pcList`, MAC per PC) next to `Prefs.pc` (the one in use, which
  every feature reads). `savePc` upserts into the list (same token, or same name on re-pair);
  `switchPc(token)`, `forgetPc(token)` (forgetting the current one moves to the next). Device sheet
  "Your PCs": current = link dot, others green/red from a 2.5 s `Discovery.scan`.
- **Rumble**: PC `gamepad.rs` asks ViGEm for X360 notifications (crate feature
  `unstable_xtarget_notification`), `Server::push_rumble` sends UDP `0x32 RUMBLE [large, small]` on
  change and repeats non-zero every 1.5 s. Phone `net/Rumble.kt` vibrates max 2 s per packet
  (amplitude or pulses), setting "Game rumble vibrates the phone", permission VIBRATE.
- **Windows & apps**: PC `winlist.rs` (stream 27, list / focus / minimize / maximize / close).
  Phone `tasks/WindowsScreen.kt` via `tasks/RequestClient.kt`; apps tab uses streams 24/25.
- **Volume mixer**: PC `mixer.rs` (stream 28; WASAPI sessions, IPolicyConfig vtable slot 13 for
  the default device). Phone `tasks/MixerScreen.kt`; sliders resend the final value on release.
- **Multi-monitor**: `screen.rs` `VIEW_RECT` = monitor of the newest screen stream (cleared by its
  guard); `input::move_to`, `touch.rs` and `draw.rs` map 0..65535 onto it. Phone Screen view dock
  button cycles monitors (`display` state, one `DrawClient` per monitor).
- PC RAM: tray ~19 MB working set, service ~14 MB. Phone: PC photo / screenshot previews decode at
  most ~2.1 MP; thumbnail cache cap 16 MB, PDF page cache 24 MB (both freed when their screen closes).

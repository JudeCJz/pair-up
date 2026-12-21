---
name: pcremote-input-editing
description: PC Remote Android app - gamepad layout editor (move/resize pieces, profiles) and keyboard modifier keys (tap, chord, long-press lock). Use when changing either.
---

# PC Remote: gamepad layout editor and keyboard modifiers

## Gamepad layout editor
File: `android/app/src/main/kotlin/com/pcremote/app/ui/screens/GamepadScreen.kt`
Storage: `data/GamepadProfiles.kt` (SharedPreferences `gamepad_profiles`, one JSON string).

Architecture
- Each `Piece` (LT, LB, RB, RT, sticks, D-pad, A/B/X/Y, View/Xbox/Menu) has a `PieceSpot(x, y, size)`:
  centre as fractions of the pad area, height as a fraction of the area height. Only moved pieces
  are saved; the rest use `defaultSpot(p, aspect)`.
- `clampSpot` keeps size within `sizeRange` and the whole piece inside the area. It is applied on
  every render, so saved values from another screen shape still fit.
- Edit mode puts one full-screen gesture layer above the pieces (pieces never get touches while
  editing) and below `EditBar` (toolbar always works). The sender loop sends a neutral pad while editing.

Gesture rules
- Tap a piece: select it (slider + Reset in the bar). Tap empty space: deselect.
- Drag (> 3 dp): move. Pinch: resize. Pinch target = piece under the first finger, else the piece
  between the fingers, else under either finger, else the selected one.
- Pinch and slider scale from the spot captured at gesture start (`pinchStartSpot`, `sizeBase`),
  never from the clamped current spot, otherwise pieces near an edge creep inward.
- Saves: end of every changed gesture, slider release, Done, profile change, and on stop/dispose
  while editing (`LifecycleStartEffect`).

## Keyboard modifiers (Ctrl, Shift, Win, Alt)
File: `ui/screens/KeyboardScreen.kt`, class `Modifiers`.
- Short tap = normal key tap (Win alone opens Start).
- Hold while pressing other keys = chord; never locks.
- Long press (`LONG_PRESS_MS` = 450 ms) with no other key = locked down, lit red, haptic at the
  moment it locks. Stays down until tapped again; keys pressed meanwhile combine with it.
- Unlocking a Win/Alt that was never used sends `VK_NONE` first so Start / menu bar don't open.
- Only modifiers latch. Other keys tap or auto-repeat; Caps Lock toggles.
- `releaseAll()` runs on dispose, stop and disconnect so nothing stays stuck on the PC.

## Connection dot and Disconnect
Files: `ui/Components.kt` (`StatusDot`, `linkColor`, `statusText`), `ui/AppRoot.kt`
(`ConnectionChip`, `ConnectionSheet`, `ConnectionBanner`, `FollowPcAddress`), `net/Connection.kt`.
- Colour: green = Online with round trip <= `STRONG_RTT_MS` (80 ms); orange = Online but slower, or
  connecting; red = Lost, Needs pairing, or disconnected by the user. Soft radial glow; pulses while connecting.
- Tap the dot -> sheet: Disconnect (red outline) calls `conn.disconnect()`, which sets
  `userDisconnected` and sends BYE. While set, `FollowPcAddress` does not reconnect, the status
  reads "Disconnected", and a slim banner offers Connect. Any `conn.start(...)` (Connect button,
  reopening the app) clears it.

## Power bar (top header power button)
Files: `ui/PowerRow.kt` (`PowerBar`), `data/Prefs.kt` (`powerOrder`, `powerHidden`), Settings > Power bar.
- Keys: lock, screen_off, sleep, sign_out, restart, shutdown. Order is normalized (unknown keys
  dropped, missing ones appended), so new actions show up after updates.
- Settings rows: long-press and drag to reorder, eye button to hide/show, Reset restores both.
- With everything hidden, the bar shows a hint pointing back to Settings.

## Verify
`cd android; .\gradlew.bat :app:compileDebugKotlin`, then on a phone: pinch a piece at the
screen edge bigger and smaller (it returns to where it was), long-press Shift (locks, letters
uppercase), tap Win (Start opens), hold Ctrl + tap C (copies, Ctrl not locked).

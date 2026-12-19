# PC Remote

Control a Windows PC from an Android phone over Wi-Fi: touchpad, keyboard, Xbox gamepad,
media, slides, browser and power controls, plus your own button layouts.

No ads, no account, no tracking. Everything stays on your local network.

| Part | Folder | Size |
|---|---|---|
| Android app (Kotlin, Jetpack Compose) | `android/` | about 3 MB APK |
| Windows tray companion (Rust, plain Win32) | `desktop/` | about 0.3 MB exe, about 3 MB RAM, 0% CPU when idle |

## Install

**PC:** run `desktop/install.ps1`, or download `PCRemote.exe` from Releases and run it.
A blue phone icon appears in the tray. Click it to see the pairing PIN.
If Windows asks about the firewall, allow it.

**Phone:** download `PCRemote.apk` from the latest Release on the phone and install it
(allow "install unknown apps" for your browser when asked).

**Pair:** open the app, tap your PC, enter the PIN. You only do this once.

## Features

| Tab | What it does |
|---|---|
| Touchpad | Move, tap to click, two-finger tap to right-click, two-finger scroll, tap then hold to drag, scroll strip, left/middle/right buttons |
| Keyboard | Live typing (corrections included), Ctrl/Alt/Shift/Win (tap = next key, tap twice = hold), special keys with auto-repeat, F1-F12, about 27 labelled Windows shortcuts |
| Gamepad | Full-screen Xbox 360 controller: two analog sticks (double-tap and hold to click), D-pad, ABXY, bumpers, triggers, View/Xbox/Menu, optional tilt steering. Needs the free [ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) driver on the PC |
| Controls | Media (play/pause, tracks, volume), Slides (start, next/prev, black screen, phone volume keys turn slides), Browser (back, tabs, zoom), Power (lock, screen off, sleep, sign out, restart, shut down, with confirmation and cancel) |
| Layouts | Your own pads of buttons: key shortcuts, typed text or mouse clicks, 2-4 per row. Examples included |

## Reliability

- Key and button presses are acknowledged and resent if lost. Duplicates and out-of-order
  resends are ignored, so a key is never typed twice and never stuck down.
- If the phone goes quiet for 5 seconds, the PC releases every key, button and stick it was holding.
- The phone connects only while the app is open, so nothing drains the battery in the background.
- Pairing uses a 4-digit PIN once and then a random 64-bit token. 5 wrong PINs lock pairing for a minute.
  Power actions can be switched off in the tray menu.

## Build

```powershell
# PC
cd desktop; cargo build --release          # target\release\PCRemote.exe

# Phone (JDK 17+, Android SDK 36)
cd android; .\gradlew.bat assembleRelease  # app\build\outputs\apk\release\app-release.apk
```

Protocol details: [PROTOCOL.md](PROTOCOL.md).

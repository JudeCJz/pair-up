<img src="docs/icon.png" width="128" alt="PC Remote icon" align="right">

# PC Remote

Control a Windows PC from an Android phone over Wi-Fi: touchpad, keyboard, Xbox gamepad,
media, slides, browser and power controls, plus your own button layouts.

No ads, no account, no tracking. Everything stays on your local network.

| Part | Folder | Size |
|---|---|---|
| Android app (Kotlin, Jetpack Compose) | `android/` | about 3 MB APK |
| Windows tray companion (Rust, plain Win32) | `desktop/` | about 0.3 MB exe, about 3 MB RAM, 0% CPU when idle |

## Download

The latest builds are in this repo's [`release/`](release) folder:

- **Phone:** [`release/PCRemote.apk`](release/PCRemote.apk). Open it on the phone (signed in to GitHub), tap the download icon, and install.
- **PC:** [`release/PCRemote.exe`](release/PCRemote.exe).

The same files are attached to every [GitHub Release](../../releases).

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
| Touchpad | Move, tap to click, two-finger tap to right-click, two-finger scroll, tap then touch again to drag, scroll strip, left/middle/right buttons, **air mouse** (point the phone like a TV remote) |
| Keyboard | Live typing (corrections included), Ctrl/Alt/Shift/Win (tap = next key, double-tap = hold), special keys with auto-repeat, F1-F12, 27 labelled Windows shortcuts |
| Screen | **The PC screen live on the phone** (hardware H.264, Sharp or Smooth). Tap = click, hold = right-click, drag = drag, pinch = zoom, two fingers = scroll, built-in typing bar |
| Controls | Media (what's playing, a real volume slider, play/pause, tracks), Slides (next/prev, black screen, phone volume keys turn slides, start in PowerPoint or Google Slides), Browser (back, tabs, zoom), Power (lock, screen off, sleep, sign out, restart, shut down, with confirmation and cancel) |
| More | **Gamepad** (Xbox 360 controller, needs the free [ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) driver), **Phone as speaker** (PC sound plays on the phone, also with the screen off), **Files** (phone to PC and PC to phone, plus Share → PC Remote from any app), **Clipboard** (both ways), **My layouts** (your own button pads) |

The PC side uses about 3 MB of RAM and 0% CPU when idle. While the screen is shown it uses about 10% of one CPU core, because the video is encoded on the GPU.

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

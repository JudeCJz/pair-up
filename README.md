<img src="docs/icon.png" width="128" alt="PC Remote icon" align="right">

# PC Remote

Control a Windows PC from an Android phone over Wi-Fi or a USB cable: touchpad, keyboard,
live screen, Xbox gamepad, slides, files, task manager and power controls, also on the lock screen
and on the sign-in screen right after the PC starts.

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
You can also click the tray icon and pick **Pair with QR code.**, then scan the code with the
phone's camera. A QR code works once and expires after 10 minutes.

The app and the tray companion must be from the same release: v1.3.0 changed pairing and
encryption, so v1.3.0 cannot talk to v1.2.1 or older. After updating, pair each phone once more.

## Features

| Tab | What it does |
|---|---|
| Touchpad | Move, tap to click, two-finger tap to right-click, two-finger scroll, tap then touch again to drag, scroll strip, left/middle/right buttons, **air mouse** (point the phone like a TV remote), power row (lock, screen off, sleep, sign out, restart, shut down, with confirmation and cancel) |
| Keyboard | Live typing (corrections included), Ctrl/Alt/Shift/Win (tap = next key, double-tap = hold), special keys with auto-repeat, F1-F12, 27 labelled Windows shortcuts |
| Screen | **The PC screen live on the phone** (hardware H.264, Sharp or Smooth; a glowing **HD** badge at Sharp). The cursor moves with your finger like a touchpad (it never jumps to the finger): tap = click, hold = right-click, drag = drag. Touch mode sends real multi-touch. Pinch = zoom, two fingers = scroll, typing bar, **screenshot to the phone** (Pictures/PC Remote) |
| More | **Files** (send phone to PC, PC to phone, **browse the PC and download**, Share → PC Remote from any app), **Gamepad** (Xbox 360 controller, needs the free [ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) driver, up to 4 phones as P1-P4; drag and resize every button, stick, trigger and bumper on its own and keep **named layout profiles**), **Slides** (next/prev, black screen, phone volume keys turn slides, start PowerPoint or Google Slides), **Phone as speaker** (PC sound on the phone, boost up to 400% with a soft limiter), **Clipboard** (both ways), **Macros**, **PC camera photo**, **Task manager** (CPU/RAM per app, end tasks), **Show on PC** (phone screen, camera or a photo in a window on the PC), **PC status** |

Two home screen widgets in the JNToolz style: **PC sound** (phone as speaker on/off) and
**PC actions** (1 to 8 buttons, each any action or macro). Long-press PC actions (Reconfigure) to
pick its buttons, background (solid, glass or none) and labels.

**Lock screen and sign-in screen:** in the PC tray menu choose **Set up lock screen control…** once
(Windows asks for admin). The touchpad and keyboard then also work on the Windows lock screen, and
**Unlock PC** on the phone presses Enter, types the PIN or password saved in the app's Settings and
presses Enter again. It works on the sign-in screen right after the PC starts too: the phone connects
by itself (keep the app open), and as soon as you sign in PC Remote starts in the background without
waiting for Windows' startup delay. On the sign-in screen only the touchpad, keyboard, Unlock and power
work; phones can't pair, browse files, use the camera or see the screen there.
The app uses a pure black JNToolz-style theme with Nothing's fonts and one red accent.

The PC side uses about 3 MB of RAM and 0% CPU when idle. While the screen is shown it uses about 10% of one CPU core, because the video is encoded on the GPU.

## Reliability

- Key and button presses are acknowledged and resent if lost. Duplicates and out-of-order
  resends are ignored, so a key is never typed twice and never stuck down.
- If the phone goes quiet for 5 seconds, the PC releases every key, button and stick it was holding.
- The phone connects only while the app is open, so nothing drains the battery in the background.
  While open it keeps retrying, so it reconnects by itself when the PC comes back or restarts.
- **Encrypted:** pairing (PIN or QR) does a P-256 ECDH key exchange, so the key never crosses the
  network. Everything after that (keys, mouse, screen, sound, files, clipboard, PC status) is sealed
  with AES-256-GCM and cannot be read or altered in transit.
- Pairing uses the 4-digit PIN (or a one-time QR code) once and then a random 64-bit device id.
  5 wrong tries lock pairing for a minute. A phone can be forgotten in the tray menu.
- PC file browsing can be switched off in the tray menu.
- Power actions can be switched off in the tray menu.

## Build

```powershell
# PC
cd desktop; cargo build --release          # target\release\PCRemote.exe

# Phone (JDK 17+, Android SDK 36)
cd android; .\gradlew.bat assembleRelease  # app\build\outputs\apk\release\app-release.apk
```

Protocol details: [PROTOCOL.md](PROTOCOL.md).

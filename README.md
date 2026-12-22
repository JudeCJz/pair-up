<img src="docs/icon.png" width="128" alt="PC Remote icon" align="right">

# PC Remote

Control a Windows PC from an Android phone over Wi-Fi, a USB cable or the internet (through your own relay): touchpad, keyboard,
live screen, Xbox gamepad, slides, files, task manager and power controls, also on the lock screen
and on the sign-in screen right after the PC starts.

No ads, no account, no tracking. Everything is end-to-end encrypted between your phone and your PC.

| Part | Folder | Size |
|---|---|---|
| Android app (Kotlin, Jetpack Compose) | `android/` | about 3 MB APK |
| Windows tray companion (Rust, plain Win32) | `desktop/` | about 0.3 MB exe, about 3 MB RAM, 0% CPU when idle |

## Download

The latest builds are in this repo's [`release/`](release) folder:

- **Phone:** [`release/PCRemote.apk`](release/PCRemote.apk). Open it on the phone, tap the download icon, and install.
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

**Updates:** from 1.5.0 on, both apps look for new versions here. The phone asks before installing; the PC updates itself
while no phone is connected (tray menu > Settings > Update automatically).

## Features

| Tab | What it does |
|---|---|
| Touchpad | Move, tap to click, two-finger tap to right-click, two-finger scroll, tap then touch again to drag, scroll strip, left/middle/right buttons, **air mouse** (point the phone like a TV remote), power row (lock, screen off, sleep, sign out, restart, shut down, with confirmation and cancel) |
| Keyboard | A **full PC QWERTY keyboard** with an Fn layer (F1-F12, Home/End/PgUp/PgDn, Ins/Del, PrtSc, media and volume keys). Hold a key and it repeats; Ctrl/Alt/Shift/Win: tap = normal tap, hold with another key = shortcut, long-press = stays held until tapped again. 27 labelled Windows shortcuts |
| Screen | **The PC screen live on the phone** (hardware H.264, Sharp or Smooth, switching in well under a second). The cursor moves with your finger like a touchpad (it never jumps to the finger): tap = click, hold = right-click, drag = drag. Touch mode sends real multi-touch. Pinch = zoom, two fingers = scroll. The controls are a small dot you can drag anywhere; tap it to open them. **Draw** over the PC screen from the phone (6 colours, 3 sizes, undo, clear). **Search** opens any Start menu app (with its icon) or switches to an open window, and a full **PC keyboard** with F keys fits under the picture. With several monitors, the dock's monitor button switches between them mid-stream, and taps, touch and drawings land on the monitor you see |
| Search | The magnifier at the top finds tools, settings, macros, the PC's apps and windows and saved files, typos included |
| Mic & voice | Hear the room at the PC through its microphone, and talk through its speakers |
| More | **Files** (send phone to PC, PC to phone, Share → PC Remote from any app, and **browse the PC**: thumbnails, tap a picture, video, song, PDF or text file to open it over Wi-Fi without downloading, long-press to download a file or a **whole folder**), **Gamepad** (Xbox 360 controller, needs the free [ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) driver, up to 4 phones as P1-P4; drag and resize every button, stick, trigger and bumper on its own and keep **named layout profiles**; a game's **rumble vibrates the phone**), **Slides** (next/prev, black screen, phone volume keys turn slides, start PowerPoint or Google Slides), **Phone as speaker** (PC sound on the phone, boost up to 400% with a soft limiter), **Clipboard** (both ways), **Macros** (each with its own icon: any emoji or letters), **PC camera photo**, **Task manager** (CPU/RAM per app, end tasks), **Windows & apps** (switch to, minimize, maximize or close any open window; Show desktop, Task view; open Start menu apps), **Volume mixer** (volume and mute per app, master volume, pick the playback device), **Terminal** (PowerShell or cmd on the PC: several at once, they keep running when you leave, saved commands, and one tap shows the same terminal on the PC), **Laser pointer** (on the Slides page: move the phone in the air to point with a big see-through circle; size, color and transparency adjustable), **Webcam** (the phone becomes a camera for Zoom, Teams, OBS and browsers; Windows 11, needs lock screen control set up once), **Notifications to PC** (this phone's notifications pop up on the PC), **Several PCs** (pair more than one and switch from the connection dot, each with its own reachability dot), **Show on PC** (phone screen, camera or a photo in a window on the PC), **PC status** |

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

With lock screen control set up, PC Remote also **always runs as administrator** without asking each
time, so the phone can control admin windows too (Task Manager, installers, some games). Windows
ignores input from normal apps in those windows.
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
- PC file browsing can be switched off in the tray menu, and so can listening through the PC's microphone and
  speaking through its speakers. The PC shows a notification when its microphone is turned on.
- Power actions can be switched off in the tray menu.

## Build

```powershell
# PC
cd desktop; cargo build --release          # target\release\PCRemote.exe

# Phone (JDK 17+, Android SDK 36)
cd android; .\gradlew.bat assembleRelease  # app\build\outputs\apk\release\app-release.apk
```

Protocol details: [PROTOCOL.md](PROTOCOL.md).

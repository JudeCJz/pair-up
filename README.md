<img src="docs/icon.png" width="128" alt="Pair Up icon" align="right">

# Pair Up

Control a Windows PC from an Android phone over Wi-Fi, a USB cable or the internet (through your own relay): touchpad, keyboard,
live screen, Xbox gamepad, slides, files, task manager and power controls, also on the lock screen
and on the sign-in screen right after the PC starts.

**Try it in your browser:** [judecjz.github.io/pair-up](https://judecjz.github.io/pair-up/)

No ads, no account, no tracking. Everything is end-to-end encrypted between your phone and your PC.

| Part | Folder | Size |
|---|---|---|
| Android app (Kotlin, Jetpack Compose) | `android/` | about 2 MB APK |
| Windows tray companion (Rust, plain Win32) | `desktop/` | about 1.4 MB exe, about 20 MB RAM, 0% CPU when idle |

## Download

The latest builds are in this repo's [`release/`](release) folder:

- **Phone:** [`release/PairUp.apk`](release/PairUp.apk). Open it on the phone, tap the download icon, and install.
- **PC:** [`release/PairUp.exe`](release/PairUp.exe).

The same files are attached to every [GitHub Release](../../releases).

## Set it up at home (Wi-Fi)

Start with whichever is at hand; each app shows how to get the other one.

1. **PC:** download [`PairUp.exe`](release/PairUp.exe) and run it. Windows may say it doesn't know the app:
   choose *More info*, then *Run anyway*. The setup opens: press **Allow**, so your phone can reach the PC.
2. **Phone:** scan the setup's first code with the phone's camera, or open [`PairUp.apk`](release/PairUp.apk) on the phone, and
   install it (allow your browser to install apps when Android asks). Android 8 or newer.
3. **Pair:** scan the second code. Or open the app, tap your PC and type the PIN next to the code. You only do this once.

The last page has the options: what the phone may do, the lock screen, and control over the internet. All of it is optional and
also in the menu of the icon next to the clock, where **Settings** > **Open setup...** brings the setup back.

Phone and PC must be in the same network. A USB cable with USB tethering turned on works too.

## Use it over the internet

Away from home, phone and PC meet at a small relay that you run yourself, for free, at Cloudflare. It only passes on
encrypted data it can't read. When both routers allow it, input goes straight from phone to PC and the relay is only the way back.

1. **Make your relay.** Click the button, sign in to Cloudflare (a free account is enough) and confirm. It copies the
   [`relay/`](relay) folder of this project into your account.

   [![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/JudeCJz/pair-up/tree/main/relay)

   Or with [Node.js](https://nodejs.org), from a copy of this repo: `cd relay`, then `npx wrangler deploy`.
2. **Copy its address.** Cloudflare shows it at the end: `https://pairup-relay.<your name>.workers.dev`.
3. **Tell the PC.** Click the icon next to the clock > **Settings** > **Allow internet control**. It asks whether to use the
   address you copied: choose Yes.
4. **Tell the phone.** Open the app once while it is on the same Wi-Fi as the PC. It gets the address from the PC by itself.

That's all: from now on the app finds the way by itself, at home and away. Keep the address to yourself. Strangers can't
control anything with it, but they could use up your free quota.

**Updates:** both apps look for new versions here. The phone asks before installing; the PC updates itself
while no phone is connected (Settings > Update automatically). Use the same version on both.

## Features

| Tab | What it does |
|---|---|
| Touchpad | Move, tap to click, two-finger tap to right-click, two-finger scroll that glides on, pinch to zoom, tap then touch again to drag, three fingers for all windows, the desktop and switching apps, four for virtual desktops, scroll strip, left/middle/right buttons, **air mouse** (point the phone like a TV remote; the PC's pointer grows meanwhile), power row (lock, screen off, sleep, sign out, restart, shut down, with confirmation and cancel) |
| Keyboard | A **full PC QWERTY keyboard** with an Fn layer (F1-F12, Home/End/PgUp/PgDn, Ins/Del, PrtSc, media and volume keys). Hold a key and it repeats; Ctrl/Alt/Shift/Win: tap = normal tap, hold with another key = shortcut, long-press = stays held until tapped again. 27 labelled Windows shortcuts |
| Screen | **The PC screen live on the phone** (hardware H.264, Sharp or Smooth, switching in well under a second). The cursor moves with your finger like a touchpad (it never jumps to the finger): tap = click, two-finger tap = right-click, hold and move = drag. Touch mode sends real multi-touch. Pinch = zoom, two fingers = scroll. The controls are a small dot you can drag anywhere; tap it to open them. **Draw** over the PC screen from the phone (6 colours, 3 sizes, undo, clear). **Search** opens any Start menu app (with its icon) or switches to an open window, and a full **PC keyboard** with F keys fits under the picture. With several monitors, the dock's monitor button switches between them mid-stream, and taps, touch and drawings land on the monitor you see |
| Search | The magnifier finds tools, settings, macros, the PC's apps and windows and saved files, typos included. When nothing in the app matches, it goes on in the PC's files and folders by itself. From the Files tab it starts there: the open folder and below, then the whole PC |
| Mic & voice | Hear the room at the PC through its microphone, and talk through its speakers |
| Chat | Messages, links, pictures, videos, voice messages and files between the phone and the PC (the PC side opens in a browser from the tray menu). AI tools in a terminal can join through MCP: `PairUp.exe --mcp`, switched on under Settings > AI chat access (off until you choose). See `.agents/skills/pairup-chat/SKILL.md` |
| More | **Files** (send phone to PC, PC to phone, Share → Pair Up from any app, and **browse the PC**: thumbnails, tap a picture, video, song, PDF or text file to open it over Wi-Fi without downloading, long-press to download a file or a **whole folder**), **Gamepad** (Xbox 360 controller, needs the free [ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) driver, up to 4 phones as P1-P4; a game's **rumble vibrates the phone**), **Slides** (next/prev, black screen, a laser circle you point through the air, phone volume keys turn slides, start PowerPoint or Google Slides), **Phone as speaker** (PC sound on the phone, boost up to 400% with a soft limiter), **Clipboard** (both ways), **Macros** (each with its own icon), **PC camera photo**, **Task manager** (CPU/RAM per app, end tasks), **Windows & apps** (switch to, minimize, maximize or close any open window; Show desktop, Task view; open Start menu apps), **Volume mixer** (volume and mute per app, master volume, pick the playback device), **Terminal** (PowerShell or cmd on the PC: several at once, they keep running when you leave, saved commands, and one tap shows the same terminal on the PC), **Laser pointer** (on the Slides page: move the phone in the air to point with a big see-through circle; size, color and transparency adjustable), **Webcam** (the phone becomes a camera for Zoom, Teams, OBS and browsers; Windows 11, needs lock screen control set up once), **Notifications to PC** (this phone's notifications pop up on the PC), **Several PCs** (pair more than one and switch from the connection dot, each with its own reachability dot), **Show on PC** (phone screen, camera or a photo in a window on the PC), **PC status** |

**Your own tabs:** Settings > Main tabs (or hold the bar at the bottom) chooses which pages are in the bar, up to six with
More, and in what order. Everything else is in More, as tiles or as a list.

**Home screen widgets:** **PC sound** (phone as speaker on/off), **Air pointer** (opens a pad: hold it and move the phone to
steer the pointer), **PC touchpad**, **PC keyboard**, **PC screen** and **PC files** (open the app right there; a folder's menu
has *Add to home screen*), and **PC actions** (1 to 8 buttons, each any action or macro; long-press it and choose
Reconfigure for its buttons, background and labels).

**Lock screen and sign-in screen:** in the PC tray menu choose **Set up lock screen control…** once
(Windows asks for admin). The touchpad and keyboard then also work on the Windows lock screen, and
**Unlock PC** on the phone presses Enter, types the PIN or password saved in the app's Settings and
presses Enter again. It works on the sign-in screen right after the PC starts too: the phone connects
by itself (keep the app open), and as soon as you sign in Pair Up starts in the background without
waiting for Windows' startup delay. On the sign-in screen only the touchpad, keyboard, Unlock and power
work; phones can't pair, browse files, use the camera or see the screen there.

With lock screen control set up, Pair Up also **always runs as administrator** without asking each
time, so the phone can control admin windows too (Task Manager, installers, some games). Windows
ignores input from normal apps in those windows.
The app uses a pure black JNToolz-style theme with Nothing's fonts and one red accent.

The PC side uses about 3 MB of RAM and 0% CPU when idle. While the screen is shown it uses about 10% of one CPU core, because the video is encoded on the GPU.

## Reliability

- Movement, scrolling, clicks, keys and text survive a bad connection: what gets lost is made good by the next packet, in
  order, and a click lands where the pointer was when you tapped. Nothing is typed twice or stays stuck down.
- The phone switches between Wi-Fi, a direct internet link and the relay by itself. While one is in doubt it uses two at once.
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
cd desktop; cargo build --release          # target\release\PairUp.exe

# Phone (JDK 17+, Android SDK 36)
cd android; .\gradlew.bat assembleRelease  # app\build\outputs\apk\release\app-release.apk
```

Protocol details: [PROTOCOL.md](PROTOCOL.md).

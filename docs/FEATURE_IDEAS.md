# PC Remote feature scan: what else could be added

Research date: 2026-12-21. Baseline: PC Remote 1.4.16 (`android/` + `desktop/`).
Method: feature inventories of competitor apps, cross-device suites, remote-desktop tools,
Windows/Android platform docs, and the strings of the old Monect APK in `../Remote_PC.zip`.
Nothing here is implemented; this is a menu to pick from.

Effort tags: **S** = under a day / one layer, **M** = a few days / new stream or API,
**L** = a week or more / native driver or UI subsystem, **XL** = multi-week / signed driver.
"Core fit" means it fits the current values: local-first, no accounts, tiny desktop
footprint, clean flat UI, no emojis.

---

## 1. What PC Remote already has (do not re-propose)

Added in v1.5.0: remote terminal (F1), air laser pointer (H3), phone notifications on the PC (E1), phone as webcam
(B16), automatic updates (I11), adaptive bitrate (B2).

Shipped since this scan (v1.4.26): several saved PCs with switching, gamepad rumble on the phone,
window switcher + Start menu app launcher, per-app volume mixer + playback device switch,
macro steps Open URL / Launch app / Run command, multi-monitor switching in Screen view.

Touchpad (air mouse, scroll strip, buttons, drag), full PC keyboard with Fn layer + 27
shortcuts, Screen view (H.264, Sharp/Smooth, cursor-relative mouse, touch mode, pinch,
draw overlay with 6 colours, draggable dock), gamepad (ViGEmBus, 4 pads, custom layout
profiles), Slides, phone-as-speaker (up to 400% boost), Clipboard text both ways + PC
history (pull), Macros (Text / Key / Combo / Wait steps, icons, fingerprint lock),
PC camera photo, Task manager (list / end), Show on PC (phone screen, phone camera, photo),
Files (browse, thumbnails, stream media, send, receive, rename, delete, open, folder
download), Screenshot, Phone storage browser, Widgets (PC sound, PC actions 1-8 buttons),
23 one-tap `PcAction`s (incl. media play/next/prev, volume, mute, wake, clipboard, slides),
power (lock, screen off, sleep, sign-out, restart, shut down, cancel), lock-screen and
sign-in-screen control, always-admin, Wake-on-LAN, QR pairing, E2EE, Cloudflare relay,
themes, reorderable More page, 5 themes.

Already on the wire but unused: `MEDIA_INFO` / `MEDIA_INFO_REPLY` (volume, muted, playing,
title, artist) - `Connection.media` is filled but no screen shows it since the old Now
playing widget was removed.

PC Remote-specific gaps worth calling out: single saved PC (`Prefs.pc`), no app shortcuts,
no Quick Settings tiles, no notification listener, no text chat, no terminal, no
multi-monitor, no display controls, macros cannot run commands/apps/actions.

---

## 2. The 25 best additions (value vs effort)

| # | Feature | Seen in | Layer | Effort |
|---|---|---|---|---|
| 1 | **Now-playing media card** (title, artist, art, play/pause/next/seek) | KDE Connect, PCLink, Remote Mouse | phone UI + SMTC extras | S |
| 2 | **Voice typing into the PC** (hold-to-talk, on-device STT -> TEXT packet) | Remote Mouse, WiFi Mouse, TwinDesk | Android only | S |
| 3 | **Quick Settings tiles + long-press app shortcuts** (connect, lock, screenshot, macro) | Join, KDE Connect, Android TileService | Android only | S |
| 4 | **Macro steps expansion**: PC action, open URL, launch app, run command/script | Unified Remote Action Wizard, KDE Run Commands | phone + new stream kinds | S-M |
| 5 | **Stream performance overlay + bitrate cap / adaptive bitrate** | Moonlight, RustDesk, Parsec | phone + server frame | S-M |
| 6 | **Multi-monitor list and switch mid-stream** | RustDesk, AnyDesk, RDP | DXGI enumerate + screen start frame | M |
| 7 | **Per-app volume mixer + output device switch + mic mute** | WASAPI sessions, SoundSwitch | new stream (21) | M |
| 8 | **Monitor controls**: brightness (DDC/CI + laptop panel), contrast, refresh/resolution presets, HDR | Twinkle Tray, PowerToys, HDRTray, Unified Remote Monitor | desktop + stream | M |
| 9 | **Remote terminal / command runner** (PowerShell/CMD, saved commands, output) | RustDesk, MeshCentral, Unified Remote Command | ConPTY + stream | M |
| 10 | **App launcher and window switcher** (Start Menu apps, open windows focus/close, Steam launch) | Control My PC, Unified Remote Launcher, Rainway | desktop + phone | M |
| 11 | **Clipboard upgrade**: images, live PC clipboard watcher, sensitive pause | Phone Link, KDE Connect, Xiaomi | stream + Android | S-M |
| 12 | **Privacy mode + auto-lock**: blank the physical monitor while streaming, lock PC on disconnect | RustDesk, Parsec, TeamViewer | desktop | M |
| 13 | **Phone notifications on the PC** (tray/toast, privacy filter, per-app allow list) and optionally reply | KDE Connect, Phone Link, Pushbullet | NotificationListenerService + desktop | M-L |
| 14 | **Find phone (ring) / Find PC (beep) / PC toast messages** | KDE Connect, Phone Hub, MeshCentral | tiny | S |
| 15 | **Keyboard layouts (QWERTZ/AZERTY/...) + emoji picker + volume-key remap + left-handed mode** | Monect, Remote Mouse | Android | S-M |
| 16 | **Presentation upgrades**: timer, slide-number jump, laser pointer, blank/white | PalmDesk, Unified Remote PowerPoint, KDE | phone (+COM later) | S |
| 17 | **Gamepad extras**: PC-game rumble to phone haptics, gyro aim, gamepad-as-mouse, per-game profiles | Monect, Moonlight, Foundation | Android + ViGEm callback | M |
| 18 | **OBS remote** (scenes, start/stop record, replay buffer save, mute inputs) | obs-websocket v5 | desktop + phone card | M (personal fit: the laptop runs OBS replays) |
| 19 | **Address book**: save multiple PCs, presence, rename, auto-connect, manual IP / mDNS | KDE Connect, AirDroid, LocalSend | phone + discovery | M |
| 20 | **Session recording** of the PC screen stream to MP4 | RustDesk, AnyDesk, NoMachine | phone (MediaMuxer) | M |
| 21 | **Phone as webcam** (virtual camera device for Zoom/Teams/OBS) | Monect, Phone Link, Continuity Camera, DroidCam | new stream + virtual camera driver | L |
| 22 | **Transfer upgrades**: queue with resume, auto-backup camera roll to PC, share link, drag-drop | AirDroid, LocalSend, TeamViewer | phone + desktop | M |
| 23 | **Power extras**: power plans, hibernate, sleep/shutdown timer | powercfg, NirCmd, MeshCentral | desktop | S |
| 24 | **Wi-Fi / hotspot / radio panel** (scan, connect, hotspot on/off, BT toggle) | MeshCentral, Phone Link | desktop (WinRT) | M-L |
| 25 | **Phone as second display** (extended monitor via virtual display driver) | Samsung Second Screen, Parsec, Monect | IddCx driver | XL |

---

## 3. Full catalogue (deduplicated)

Items marked "core fit" are recommended; "optional" is useful for some people;
"later" is niche or needs a driver.

### A. Input and keyboard

- **A1 Desktop keyboard layouts** - QWERTY, QWERTZ, AZERTY, Dvorak, Colemak, etc. (Monect has 16). Sends the matching Windows VK per key. [Monect] Effort M. Core fit: laptop users abroad.
- **A2 Emoji / Unicode picker** - insert any character or symbol; `TEXT` already carries Unicode. [Monect, Remote Mouse] S. Core fit.
- **A3 Visible modifier state strip** - shows which of Ctrl/Alt/Shift/Win are latched while composing. [Remote Mouse, tanzsoft PC Remote] S. Core fit.
- **A4 Draft keyboard / keyboard buffer** - compose with prediction/IME, then send in one batch. [Remote Mouse, Control My PC] S. Optional.
- **A5 Hardware volume keys -> PC volume** while the app is open (or remap any hardware key to a PC action). [Remote Mouse, tanzsoft] S. Core fit.
- **A6 Left-handed mode** - mirrors touchpad / buttons / dock. [Remote Mouse, Remote PC, Control My PC] S. Core fit.
- **A7 Voice typing into the PC** - hold button, speak, Android `SpeechRecognizer` (prefer offline), result typed through `TEXT`. [Remote Mouse, WiFi Mouse, TwinDesk, NectarLink] S. Core fit. Needs RECORD_AUDIO.
- **A8 Trackpad tuning** - pointer speed/sensitivity, acceleration, scroll speed, natural scroll, swap mouse buttons, invert wheel, tap-to-drag on/off. [RustDesk, MeshCentral, tanzsoft] S. Core fit.
- **A9 Custom multi-finger gestures** - 3-finger swipe = Alt+Tab / show desktop / task view; 4-finger = volume/brightness; pinch = Ctrl+wheel zoom. [Remote Mouse] S-M. Core fit.
- **A10 Deck / macro pad screen** - a grid of big buttons with pages (media controls with live state, volume slider, scenes, macros, app launches, haptic tick). Live tiles show mic-mute state etc. [NectarLink Deck, Unified Remote widgets, PCLink scenes] M. Core fit: turns existing macros and actions into a usable surface.
- **A11 Numeric keypad** - dedicated numpad screen for spreadsheets/accounting. [Monect, Unified Remote] S. Optional.
- **A12 On-screen virtual mouse / joystick over the stream** - floating stick for one-thumb cursor control. [RustDesk] M. Optional.
- **A13 Stylus / drawing tablet mode** - phone as pen tablet with pressure and tilt (Android stylus events -> Windows pen injection); also a plain "pen mode" for the existing draw overlay. [Monect, Parsec, Splashtop, Moonlight] M-L. Optional, great on S-Pen / Galaxy Tab.
- **A14 Gamepad input upgrades**:
  - phone rumble/haptics driven by PC game vibration (ViGEm vibration callback) [Monect] M. Core fit.
  - gyro aim / motion assist [Monect, Moonlight] M. Optional.
  - DSU / Cemuhook controller and DirectInput controller alongside Xbox 360 [Monect] M. Optional.
  - multi-page gamepad layouts (not just one screen per profile) [Monect] M. Optional.
  - gamepad-as-mouse mode (hold Start) [Moonlight] S. Core fit.
  - per-game profile: auto-switch layout/mouse mode by foreground window [Foundation] M. Optional.
- **A15 Shortcut learning** - record a hotkey by pressing it on the PC keyboard, save as macro. [Control My PC] M. Optional.

### B. Screen view, display and display hardware

- **B1 Performance overlay** - stream fps, bitrate, capture/encode ms, phone decode/render ms, jitter, RTT (the PING/PONG already measures it), dropped frames. Toggle in the dock. [Moonlight, RustDesk, AMD Link] S. Core fit; best debugging tool.
- **B2 Bitrate cap and adaptive bitrate** - the encoder bitrate is hardcoded at `screen.rs:120` (`w*h*fps*0.12`, clamped 1.5-12 Mbps). Let the phone ask for "Auto / 2 / 4 / 8 / 12 Mbps" and step down when frames are late. [Parsec, Steam Link, RustDesk ABR] S-M. Core fit.
- **B3 Multi-monitor switching** - enumerate DXGI outputs, pick monitor on connect or mid-stream (close + reopen screen stream). [RustDesk per-peer monitor toolbar, AnyDesk, Chrome Remote Desktop] M. Core fit.
- **B4 Per-monitor brightness / contrast / input source / monitor power** - DDC/CI for external monitors, the Windows brightness API for the laptop panel; one slider per display; brightness presets ("Night", "Work", "Movie"). [Twinkle Tray, PowerToys, Unified Remote Monitor] M. Core fit.
- **B5 Display mode presets** - resolution / refresh rate / scaling presets ("1080p 240Hz" vs "4K 60"), apply with `ChangeDisplaySettingsEx`. HDR toggle via `DISPLAYCONFIG_DEVICE_INFO_SET_HDR_STATE` (Win11 24H2+). [Sunshine, HDRTray,Twinkle Tray] M. Core fit on a gaming laptop.
- **B6 Screen rotation / orientation change** from the phone. [MeshCentral] S-M. Optional.
- **B7 Privacy mode** - keep streaming to the phone while the physical monitor shows black (or a note) and local input is ignored (low-level hook). [RustDesk, Parsec, TeamViewer, AnyDesk] M. Core fit.
- **B8 Auto-lock on disconnect / on phone leaving trusted Wi-Fi** - lock the PC when the last phone disconnects. [Parsec, KDE trusted networks] S. Core fit.
- **B9 Single-window capture** - stream one app window (Windows Graphics Capture) for focused control/lower bandwidth. [Sunshine WGC, Parsec] M. Optional.
- **B10 HEVC (H.265) option** - about half the bitrate for the same quality on networks that struggle; needs Media Foundation HEVC encoder + phone decode. [Sunshine, Parsec, RustDesk] M-L. Optional.
- **B11 Text-friendly encode options** - constant-fps mode, 4:4:4 chroma, sharp text tuning. [Parsec, RustDesk, Splashtop] M. Optional.
- **B12 Cursor extras** - real cursor shape sync (not a dot), follow-remote-cursor auto-pan, zoom cursor with scale, cursor highlight/trails for demos. [RustDesk, MeshCentral] S-M. Core fit.
- **B13 Viewport modes** - 1:1 pixels with edge panning next to fit-to-width, like NoMachine. [NoMachine] S. Optional.
- **B14 Session recording** - mux the incoming H.264 stream to MP4 on the phone (MediaMuxer), with mic/audio optional. [RustDesk, AnyDesk, NoMachine] M. Core fit.
- **B15 Live PC camera view** - continuous webcam stream to the phone (today only a still "PC camera photo" exists). [RustDesk VIEW_CAMERA, ScreenConnect View] M. Optional.
- **B16 Phone as webcam for the PC** - register a virtual camera device on Windows (Media Foundation / DirectShow filter) and stream the phone camera into it for Zoom/Teams/OBS; front/rear flip, pause, torch. [Monect HD/4K virtual webcam, Phone Link connected camera, Continuity Camera, DroidCam] L. Big differentiator; needs a once-off admin install of the camera component.
- **B17 Phone as a second / extended display** - virtual display driver (IddCx, signed) that extends the Windows desktop onto a phone viewer with touch/stylus input. [Samsung Second Screen, Parsec virtual displays, Monect virtual monitors, Jump Desktop] XL. Later.
- **B18 Keep phone awake during stream** - `FLAG_KEEP_SCREEN_ON`; also keep host awake while a phone is connected. [RustDesk] S. Core fit.
- **B19 Draw overlay extras** - laser-pointer dot (glowing, auto-fades), text labels, more colours, undo history, rectangle/arrow shapes. [FixMe.IT, Monect, AnyDesk whiteboard] S-M. Core fit.

### C. Audio and media

- **C1 Now-playing media card** - album art (SMTC thumbnail), title, artist, app name, play/pause/next/prev, seek bar, shuffle/repeat. Wire format already exists for title/artist/state; add art + seek. Also home-screen "media" tile. [KDE Connect MPRIS, PCLink, Remote Mouse Media Remote] S. Core fit, top pick.
- **C2 Multiple media sessions** - pick which session the phone controls (Spotify vs browser video vs VLC). [KDE Connect active player, Remote Mouse] S-M. Core fit.
- **C3 Per-app volume mixer** - WASAPI `IAudioSessionManager2` enumerates every app making sound; slider + mute per app; also "mute browser only". [KDE Connect, EarTrumpet idea] M. Core fit.
- **C4 Default audio devices + mic mute** - switch playback device (speakers / headphones / desk DAC), switch recording device, one-tap mic mute. SoundSwitch uses Ctrl+Alt+F11 / F7 / M hotkeys; can be driven by sending those keys, or reimplemented with undocumented policy APIs (fragile). [SoundSwitch] M. Core fit.
- **C5 Phone-as-headphones fixes** - mute the PC's own speakers while streaming ("headphone mode"), audio quality/jitter setting, optional Opus encode for weak links (now 48 kHz PCM ~1.5 Mbit/s), keep-alive/silence frames. [NoMachine, Sunshine] S-M. Core fit.
- **C6 Audio sleep timer** - stop phone-as-speaker after N minutes. S. Optional.
- **C7 Soundboard** - short clips played on the PC from phone buttons. [PCLink] M. Optional.
- **C8 Phone as microphone for the PC** - live phone mic into a virtual audio device for PC calls/voice chat (virtual audio driver, not just streaming the phone's mic to PC speakers). [Splashtop mic passthrough, Monect remote mic, NoMachine, NectarLink] L-XL. Later; needs a signed kernel audio driver or a third-party cable like VB-CABLE.
- **C9 Push-to-talk mic mute** - global quick button for the PC microphone. [SoundSwitch, KDE Connect] S-M. Core fit.

### D. Files, clipboard, sharing

- **D1 Clipboard images** - sync images both ways (`CF_DIB`/PNG), not only text. [Phone Link, Xiaomi HyperConnect] M. Core fit.
- **D2 Live PC clipboard watcher** - `AddClipboardFormatListener` (`WM_CLIPBOARDUPDATE`) pushes new PC copies straight into the phone's clipboard history (today the phone only pulls a list). Add a "pause sync" switch and honour sensitive content. [KDE Connect, Windows clipboard history] S-M. Core fit.
- **D3 Manual push/pull clipboard + auto-sync direction** - already has buttons; add auto-sync toggle (on copy on phone -> send; on PC copy -> notify phone). [GSConnect] S. Core fit.
- **D4 Share-sheet text/URL to PC** - `ShareActivity` handles files; extend to text and links ("Open on PC" opens the URL in the PC browser, "Send text" puts it on the PC clipboard). [KDE Connect Share, GSConnect URI handlers] S. Core fit.
- **D5 Explorer context menu "Send to phone"** - right-click a file in Windows -> Send to phone (registry shell verb or MSIX sparse package calling `PCRemote.exe --send`). [GSConnect, Join] M. Core fit.
- **D6 Transfer queue** - concurrent transfers, progress/speed/ETA, pause-resume-cancel, retry, history list on both sides. [TeamViewer, LocalSend, Intel Unison] M. Core fit.
- **D7 Drop target on the tray/PC window** - drag files onto the tray icon or a small drop window to push them to the phone **or** the phone serves a LAN link (QR) for browser download. [LocalSend] M. Optional.
- **D8 File browser power features** - multi-select on the PC side (download, delete, move), new folder, copy/move, PC-wide search, breadcrumb jumps. [Unified Remote File Manager, O+ Connect] M. Core fit.
- **D9 Remote text editor** - open a PC text/config file, edit, save without downloading. [DWService Text editor, ScreenConnect Backstage] M. Optional.
- **D10 Log tail** - follow a log file live on the phone. [DWService Log watch] S-M. Optional.
- **D11 Set PC wallpaper / show image on PC** from phone. [Join] S. Optional.
- **D12 Auto-backup camera roll** - one-way background sync of new phone photos/videos to a PC folder over Wi-Fi (now the phone->PC direction is manual only). [AirDroid, Phone Link Recent photos] M. Core fit.
- **D13 Scan to PC** - document scanner to PDF and barcode/QR scanner straight into a PC text field (ML Kit on-device). [Mobile Mouse, WiFi Mouse, ML Kit] M. Optional.
- **D14 Drive usage detail already exists** (kind 7 shows bars). Nothing to add.

### E. Notifications, phone status, presence

- **E1 Mirror phone notifications to the PC** - `NotificationListenerService` on Android, toast or small tray list on Windows; app icon, title, body, time; per-app allow/block list; "hide content on lock" privacy option. [KDE Connect, Phone Link, Pushbullet, AirDroid] M-L. Core fit.
- **E2 Reply from the PC** - carry the notification's RemoteInput actions so messages can be answered in the tray reply box; mark-read/archive actions. [KDE Connect] L (needs a PC UI). Optional.
- **E3 PC notifications on the phone** - Windows `UserNotificationListener` -> phone notification stream (with importance filter). [KDE Connect] M. Optional.
- **E4 Incoming call alert on PC + auto-pause PC media** when the phone rings. [KDE Connect] M. Optional.
- **E5 Phone battery + signal in the tray/status row**, low-battery warning on the PC. [KDE Connect, Phone Hub] S. Core fit.
- **E6 Find phone** - ring at full volume even when silenced from the PC tray; stop when dismissed. **Find PC** - beep/flash the PC from the phone. [KDE Connect, Phone Hub] S. Core fit.
- **E7 PC toast from phone** - "Dinner is ready" pops on the PC. [MeshCentral toast/notify] S. Core fit.
- **E8 Phone DND / silence / media control from the PC**. [Phone Link] M. Optional.
- **E9 Persistent phone notification with connection status and quick actions** (Disconnect, Send clipboard, Open app). [KDE Connect, NectarLink] S. Core fit.
- **E10 SMS / call relay on the PC** - read/send SMS, caller ID. Android restricts this to the default SMS/dialer role (Play policy); sideload-only realistically. [KDE Connect, Phone Link, Pushbullet] L. Later.

### F. PC tools and system management

- **F1 Remote terminal** - ConPTY-backed PowerShell/CMD stream (send line/keystrokes, receive output), command history, saved commands, optional admin shell. [RustDesk terminal, MeshCentral, DWService Shell, Unified Remote Command] M. Core fit.
- **F2 Macro: run command/script** - add `Command` (shell command line, optional wait/timeout/background) as a macro step; plus a one-tap "Run command" action. This unlocks KDE-style "Run Commands" and ScreenConnect-style toolboxes. [KDE Run Commands, ScreenConnect Toolbox, Unified Remote Action Wizard] S-M. Core fit, top pick.
- **F3 Macro: any PcAction / Open URL / Launch app / Play sound** - macros today only contain Text/Key/Combo/Wait. New steps: "PC action" (lock, sleep, screenshot, clipboard, macro chaining), "Open URL in default browser", "Launch program/file", "Wait for window". [Unified Remote Action Wizard, PCLink scenes] S. Core fit, top pick.
- **F4 App launcher** - enumerate Start Menu shortcuts (and UWP apps), send list to phone, search, launch; recents/favourites pinned as buttons. [Control My PC window launcher, Unified Remote Launcher, Rainway] M. Core fit, top pick.
- **F5 Window switcher** - list open top-level windows with icons/titles; focus, minimize/maximize, close; "Show desktop", Task view, Alt+Tab, snap layouts (Win+Z). [Unified Remote, Remote Mouse app switcher] M. Core fit.
- **F6 Power tools** - switch power plans (`powercfg /setactive`), hibernate, battery health report (`powercfg /batteryreport`), a shutdown/restart countdown timer ("shut down in 30 min"), cancel. Screen-off, lock, sleep and cancel already exist. [powercfg, NirCmd hibernate, MeshCentral] S-M. Core fit.
- **F7 Maintenance drawer** - safe-eject USB drives (`CM_Request_Device_EjectW`, shows veto reason), empty Recycle Bin (confirmed), CD tray, start screensaver. [MeshCentral, NirCmd] S-M. Optional.
- **F8 Hardware monitor** - temperatures for CPU/GPU (GPU temp already), fan RPM, package power, battery cycle count; via LibreHardwareMonitor WMI if installed or own WMI/SuperIO (temps usually need admin). [PCLink, MeshCentral] M. Optional.
- **F9 Services / startup apps / scheduled tasks** - read-only lists with guarded start/stop/run. [MeshCentral, ScreenConnect, Zoho] L. Optional.
- **F10 Installed programs** list + uninstall (confirmed). [MeshCentral] M. Optional.
- **F11 Network panel** - Wi-Fi scan with signal, connect/disconnect, hotspot on/off and SSID/password, Bluetooth radio toggle; all WinRT/WLAN API. [Windows TetheringManager, Radio API, MeshCentral scanwifi] M-L. Optional.
- **F12 Event log tail** - last System/Application errors, BSOD minidump info. [ScreenConnect] M. Optional.
- **F13 Disk cleanup** - temp files size + clean, WinSxS hint, restore point create. [PC tools] M. Optional.
- **F14 WSL panel** - list distros + state, run saved `wsl -d <distro> -- <cmd>`, terminate distro / `wsl --shutdown`. [WSL docs, NectarLink] M. Optional for dev use.
- **F15 OBS remote (obs-websocket v5)** - scene buttons, Start/Stop recording, Start/Stop streaming, Save replay buffer ("clip that"), mute mic/desktop/game audio, live status (recording, stream, replay active). [obs-websocket] M. Core fit for a streaming laptop. Needs OBS 28+ WebSocket server enabled with password; store host/port/password in prefs.
- **F16 PowerToys hotkeys** - always-on-top (Win+Ctrl+T), color picker (Win+Shift+C), text extractor (Win+Shift+T), command palette (Win+Alt+Space) as optional buttons if PowerToys is installed. [PowerToys] S. Optional.
- **F17 Game library launcher** - scan Steam (libraryfolders.vdf + appmanifest) / Epic / GOG for installed games with cover art; launch via `steam://rungameid/<id>`; join server `steam://connect/ip:port`. [Rainway, Monect games tab, AMD Link] M. Optional.
- **F18 Shell commands to services** - msedge/chrome tab opener? Already covered by Open URL. Skip.

### G. Security and access control

- **G1 Per-phone feature scopes** - in the tray for each paired phone: allow/deny Input, Screen, Files, Clipboard, Camera, Power, Macros, Commands. [RustDesk granular permissions, AnyDesk profiles] M. Core fit if more than one phone.
- **G2 View-only toggle** - pause input injection while still streaming (and show it on the phone). [RustDesk, VNC view-only] S. Core fit.
- **G3 Approve connection on the PC** - optional tray prompt "Phone X wants to connect" (first time or always). [RustDesk approve mode, AnyDesk accept window] S-M. Optional.
- **G4 Biometric re-confirm for dangerous actions** - fingerprint before shutdown, delete, end task, running a shell command. [Android BiometricPrompt] S. Core fit.
- **G5 Connection indicator** - tray tooltip/icon state plus optional small on-screen "phone connected" frame; phone shows which PC and for how long. [AnyDesk screen frame, MeshCentral privacy bar] S. Core fit.
- **G6 Session log** - CSV/JSON of connections and power actions in `%APPDATA%\PCRemote`. [RustDesk, MeshCentral] S. Optional.
- **G7 Panic stop on the PC** - tray menu + optional hotkey "Disconnect all phones / pause remote control". [tanzsoft kill switch] S. Core fit.
- **G8 Auto-disconnect after N minutes idle / when phone leaves a chosen Wi-Fi**. [RustDesk, KDE trusted networks] S-M. Optional.

### H. Presentation / Slides

- **H1 Presentation timer** - counts up/down with a 5-minute warning and a time-up alert; keeps running with screen off. [PalmDesk, KDE Connect, Unified Remote] S. Core fit.
- **H2 Slide navigation extras** - jump to slide number, first/last slide, toggle fullscreen, white screen in addition to black. PowerPoint honours typed digits + Enter in slideshow. [Unified Remote PowerPoint Advanced, KDE] S. Core fit.
- **H3 Laser pointer** - a glowing dot that follows the finger/gyro, drawn by the existing draw overlay or a fake cursor. [KDE presenter, PalmDesk, Remote PC] S-M. Core fit.
- **H4 Volume keys while phone locked** during a Slides session (today: only while the Slides page is open). [KDE] S. Core fit.
- **H5 Live slide preview + speaker notes** - read the current slide and notes from PowerPoint via COM (`PowerPoint.Application`), show them on the phone. [presenter-view idea] L. Optional, Windows PowerPoint only.

### I. Connectivity, platform integration, polish

- **I1 Multi-PC address book** - save several PCs (name, host, relay id, key, MAC), show online/offline, one-tap switch, auto-connect to last used; pair flow for each. Currently `Prefs.pc` holds one. [KDE Connect, AirDroid, O+ Connect] M. Core fit if more than one PC.
- **I2 Manual IP / mDNS discovery** - connect by typing an IP or `host:47800` when broadcast is blocked; mDNS/`_pcremote._tcp` advertisement; QR code containing `ip1,ip2` already exists. [LocalSend manual IP, RustDesk LAN discovery] S. Core fit.
- **I3 Quick Settings tiles** - "PC Remote" status/connect tile and a configurable "run macro/action" tile (`TileService`). [Join, KDE Connect Android 14] S. Core fit.
- **I4 Launcher shortcuts** - long-press the app icon: Connect, Lock PC, Screenshot to phone, Clipboard, Deck. Static + dynamic shortcuts. [Android shortcuts, Join] S. Core fit.
- **I5 Share target for text/links** (see D4) and "send clipboard" from the share sheet. S. Core fit.
- **I6 Persistent status notification with quick actions** (see E9). S. Core fit.
- **I7 Wear OS tile** - connect / lock / status on a smartwatch. [Unified Remote Wear, Remote Mouse Watch] M. Optional.
- **I8 Automation intents / Tasker API** - documented broadcast intents like `com.pcremote.app.action.RUN` with a macro/action id so Tasker/Macrodroid/Automate can fire actions; optional inbound webhooks. [Join Tasker API, Unified Remote] S-M. Optional.
- **I9 NFC tags** - write an NFC tag to run a macro ("desk" = lock, "bedroom" = sleep); tag UID -> action mapping. [Unified Remote NFC, KDE] S-M. Optional.
- **I10 Bluetooth HID fallback** - phone acts as a BT keyboard/mouse/gamepad without the PC app (no screen/files/power). [Mobile Mouse, tanzsoft PC Remote] M. Optional.
- **I11 Auto-update check** - desktop tray checks GitHub `latest` release at startup (throttled), shows "Update available" in tray + optional phone banner; "Update" downloads to temp and swaps via the existing installer. [RustDesk auto-update, MeshCentral] M. Core fit; known rough edge.
- **I12 Diagnostics export** - "Copy diagnostics" from Settings (version, last error, connection type, relay on/off) for bug reports. S. Core fit.
- **I13 Changelog / What's new** dialog after update. S. Core fit.

### J. Things that conflict with the product and should probably be skipped

- AI assistant, image generation, 3D avatar, AI text tools (Monect Moni, WiFi Mouse): accounts, cloud, cost, bloat. Skip.
- Layout store, public profiles, device groups, account sync, SSO/LDAP, billing/invoicing, session queues, multi-tenant dashboards (Monect, AnyDesk, TeamViewer, Supremo, Parsec Teams): enterprise/cloud features, opposite of "no account".
- Ads or paid tiers: the app's pitch is no ads.
- ROM / game console library, emulator integration (Monect Games tab): heavy, copyright-adjacent.
- Intel AMT, RemoteApp, RDP Gateway, virtual desktop sessions, SSO: out of scope for a phone-to-one-PC LAN tool.
- USB device redirection from Android (USB/IP) and iOS-style app streaming: very large, platform-limited.
- IR blaster / smart-home hub (AnyMote, Unified Remote IR): separate product.
- Extended virtual monitor (B17) and phone-as-mic (C8): only if drivers are acceptable; keep them on the "someday" list.
- SMS/call relay (E10): Play policy requires default SMS/dialer roles; only realistic as a sideload feature and low value for one user.

---

## 4. Architecture notes (what each kind of feature touches)

- **New stream kinds**: TCP stream kinds 1-20 are used (`proto.rs` `STREAM_*`); start new ones at 21.
  The Cloudflare relay already tunnels arbitrary kinds through virtual channels, so new streams
  work over the internet with no relay change.
- **PONG caps are saturated**: the `caps` byte uses all 8 bits (gamepad, power, files waiting,
  file browse, camera, tasks, lock control, sign-in). Add capability flags by appending a
  `caps2 u16` after the existing PONG payload (older phones ignore trailing bytes) or add a
  `CAPS2` request packet. Do not reuse bits.
- **Free UDP sealed types**: 0x55-0x5F and 0x60-0xEF are unused (used: 0x05-0x09, 0x0B-0x0C,
  0x10-0x14, 0x20-0x22, 0x30-0x31, 0x40-0x42, 0x50-0x54). Pick a clean new range, e.g. 0x60+
  for commands (media controls, display, mixer, terminal, launch).
- **Unused wire today**: `MEDIA_INFO_REPLY` already sends title/artist/playing/volume/muted;
  reuse it for the now-playing card and add fields by appending (readers are bounds-checked).
- **Screen stream**: first phone frame is currently `quality u8, fps u8`; append optional
  bytes for monitor index and bitrate cap (older/newer sides ignore extra bytes only if
  coded defensively; the server `Reader` is bounds-checked, the phone side needs the same).
- **Macros**: `MacroStep` is a sealed interface with 4 kinds and JSON serialization in
  `data/Macros.kt`; adding step kinds is a small, contained change. The desktop executes
  macro steps through the existing `KEY`/`COMBO`/`TEXT`/`WAIT` packets; new step kinds
  need one command packet + a reply.
- **Prefs**: one PC in `pcremote` SharedPreferences; the address book needs a JSON list
  migration plus ConnectScreen changes. Desktop config is `%APPDATA%\PCRemote\config.txt`.
- **Desktop side libraries**: the `windows` crate is already a dependency (WinRT SMTC,
  WASAPI, etc. are available). Per-app volume: `IAudioSessionManager2`. Clipboard watch:
  `AddClipboardFormatListener`. DDC/CI: `GetPhysicalMonitorsFromHMONITOR` +
  `SetMonitorBrightness`/`GetMonitorCapabilities`, or `dxva2` low-level. OBS: any
  WebSocket client; `tungstenite` is already used by `relay.rs`.
- **Android side permissions to add over time**: `RECORD_AUDIO` (voice typing, phone mic),
  `BIND_NOTIFICATION_LISTENER_SERVICE` (E1), `POST_NOTIFICATIONS` (exists),
  `FOREGROUND_SERVICE_CONNECTED_DEVICE` or similar for persistent service, `QUERY_ALL_PACKAGES`
  not needed. App shortcuts + tiles are manifest-only, no permission.
- **Phone-as-webcam / mic / second screen** all need a signed Windows component installed
  once with admin, the same pattern as the existing `PCRemoteUnlock` Program Files copy and
  the tray's "Set up lock screen control..." flow.

---

## 5. Suggested build order

**Wave 1 - quick wins (all S or small M, no drivers):**
C1 now-playing card, A7 voice typing, I3/I4 tiles + shortcuts, F2/F3 macro steps, B1/B2 perf
overlay + bitrate, D1/D2 clipboard images + live watcher, E6/E7 find phone/PC + PC toasts,
H1-H3 presentation timer/jump/laser, F6 power plans/hibernate/timer, A5/A6/A8 volume keys +
left-handed + trackpad tuning, B18 keep awake.

**Wave 2 - the PC toolbox (M):**
B3 multi-monitor, C3/C4 mixer + audio devices, B4/B5 monitor controls, F1 remote terminal,
F4/F5 app launcher + window switcher, B7/B8 privacy mode + auto-lock, I1 address book + I2
manual IP, D6/D12 transfer queue + camera-roll backup, F15 OBS remote, B14 recording, A14
gamepad rumble/gyro/gamepad-as-mouse, A10 Deck screen.

**Wave 3 - deep integration (M-L):**
E1 phone notifications on PC (+ E3 PC toasts on phone), B16 phone-as-webcam, F8 hardware
monitor, F11 network panel, D13 scan-to-PC, F9/F10 services + programs, B10 HEVC, B9
single-window capture, G1 per-phone scopes, F14 WSL panel, F17 game library, E10 SMS later.

**Wave 4 - ambitious (L-XL, drivers):**
B17 second display, C8 phone-as-mic, H5 live slide notes, I10 BT HID fallback.

---

## 6. Sources (main ones)

Direct competitors: monect.com (and its support pages: Layout, Controller, Script), Monect
PC Remote on the Play Store and App Store, unifiedremote.com/features and /remotes/all,
remotemouse.net / remotemouse.app guides, wifimouse.necta.us, mobilemouse.com, pclink.app,
airdroid.com (Personal, Cast, Remote Support), tanzsoft PC Remote on Google Play,
Play Store listings for Remote PC (kv3c273), Control My PC, PalmDesk, Phone PC Remote;
deskflow.org, symless.com/synergy, inputdirector.com, sharemouse.com; TwinDesk, NectarLink,
Helm (recent GitHub/landing projects).

Cross-device suites: userbase.kde.org/KDEConnect, GSConnect features wiki, KDE Connect
Android changelogs, Microsoft Phone Link support pages, support.apple.com Continuity pages
(108046, 120421, 102546, 105117, 121541), support.google.com Phone Hub / Quick Share /
Instant Tethering, Intel Unison reviews, Samsung Flow / Multi Control / Second Screen,
Xiaomi HyperConnect abilities, O+ Connect, Pushbullet, Join (joaoapps.com), AirDroid,
LocalSend, PairDrop, Warpinator, Sefirah.

Remote desktop / streaming: rustdesk.com docs and self-host configuration, anydesk.com
features and support, teamviewer.com remote features, splashtop.com feature matrix,
Chrome Remote Desktop docs, Microsoft Learn Windows App / RDP comparison, parsec.app
support feature matrix and privacy/virtual display articles, moonlight-stream docs,
lizardbyte Sunshine configuration, AlkaidLab Foundation features, Steam Remote Play,
AMD Link, Jump Desktop, NoMachine KB, PCoIP docs, ScreenConnect Backstage, Zoho Assist,
FixMe.IT, Supremo, DWService, Apache Guacamole, MeshCentral management features,
UltraVNC/TightVNC/TigerVNC comparisons.

Platform / tools: Microsoft Learn (SMTC, WASAPI session volume, UserNotificationListener,
display settings APIs, powercfg, WLAN API, Radio/tethering WinRT, Clipboard format
listener, CM_Request_Device_EjectW, SHEmptyRecycleBinW, IVirtualDesktopManager, snip
protocol), SoundSwitch, Twinkle Tray, PowerToys, HDRTray, LibreHardwareMonitor,
obs-websocket, NirCmd, WSL basic commands, Steam browser protocol, Xbox Game Bar SDK,
Android developers (TileService, shortcuts, NotificationListenerService, SpeechRecognizer,
TextToSpeech, SensorManager, MediaProjection, BluetoothHidDevice, BiometricPrompt,
AccessibilityService, ML Kit Document Scanner / Barcode, ConsumerIrManager, WifiP2pManager,
Nearby Connections).

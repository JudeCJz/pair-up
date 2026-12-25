# Pair Up: handoff notes for Claude / any coding agent

Read this before touching the repo. Started by the OpenCode session that took over from Claude
on 2026-12-19 and shipped v1.3.0; updated by Claude on 2026-12-20 for v1.3.1 (widget rework),
v1.4.0 and v1.4.1.

## What this is

Clean rework of the user's old Monect Pair Up app (the decompiled source sits in
`../Remote_PC.zip`, do not ship it). Two halves in one repo, GitHub `JudeCJz/pair-up`:

| Part | Folder | Stack | Output |
|---|---|---|---|
| Phone app | `android/` | Kotlin + Jetpack Compose, minSdk 26, target/compile 36, JDK 17, R8 shrinking on | `android/app/build/outputs/apk/release/app-release.apk` (~1.5 MB) |
| Windows tray companion | `desktop/` | Rust, plain Win32, no GUI framework | `desktop/target/release/PairUp.exe` (~0.6 MB) |

User preferences: minimal, low-resource, clean; JNToolz card style (pure black background, dark
cards with thin borders, one red accent, Nothing's fonts); no emojis; flat UI; user does phone
testing themselves, the agent builds and publishes.

## Current state (after v1.4.1)

- **Published:** v1.4.2 (2026-12-20), tag `v1.4.2`, assets `PairUp.apk` then `PairUp.exe`.
  v1.4.2 (see "Changes in 1.4.2" below) came straight after 1.4.1 the same day.
  v1.4.0 (2026-12-20, commit fbce38d), v1.3.1, v1.3.0 (the v2 security release) before it.
  `release/` holds the same two files and is tracked in git.
- **Version numbers:** `android/app/build.gradle.kts` `versionCode = 142`, `versionName = "1.4.2"`;
  `desktop/Cargo.toml` `version = "1.4.2"`. Bump both every release.
- **v2 security:** pairing is P-256 ECDH, everything afterwards is AES-256-GCM. 1.3.x and 1.4.x
  phones and PCs talk to each other; 1.2.1 and older cannot.
- **Tests:** 35 Rust unit tests in the desktop crate (`cd desktop; cargo test --release`), all pass
  on 1.4.1. The Android side compiles and lints clean but has never been run on a phone by an agent.
  The user tests on the phone.

## Changes in 1.10.0 (2026-12-25, built, not released)

- **Chat** between phone, PC and AI tools: kinds 38 (messages) and 39 (media), `desktop/src/chat.rs` (store, hub, both streams),
  `android/.../chat/ChatClient.kt` and `ChatScreen.kt` (More > Chat). Text, links, pictures, videos, voice messages (m4a from the
  phone), any file up to 1 GB. The PC keeps the history in `%APPDATA%\PairUp\chat`, the phone a copy (`filesDir/chat.json`) and
  downloaded files in `cache/pc-open/chat`. No push when the app is closed: the chat runs while its screen is open.
- **PC chat window**: `desktop/src/web.rs` (loopback only, token + Host check, files served with types that cannot run code) and
  `desktop/assets/chat.html`. Tray: "Open chat with phone...".
- **MCP for AI terminals**: `desktop/src/mcp.rs`, `PairUp.exe --mcp` (stdio) or `POST /mcp`. Off by default; tray > Settings > AI chat
  access (Off, Read, Read and send). Rate limit 20 sends a minute, files only with the files switch on, settings folder never sent,
  PC notification when an AI writes. Skill `pairup-chat` is installed for Claude Code, Codex, opencode, Gemini/agy (`~/.*/skills`) and
  in `.agents/skills/` of this repo.
- **Terminal**: live typing (every key goes to the PC at once: `/` menus of AI tools, Tab completion, arrows) with a Live/Line switch in
  the bar, more keys (Shift+Tab, Home, End, PgUp, PgDn, Del, Ctrl+A/E/R/L), longer history (8000 lines on the phone, 512 KB replay on the PC).
- **Undo** (`ui/Undo.kt`, `UndoHost` in MainActivity): closing a terminal or deleting a chat message hides it at once and shows Undo for
  7 s; the real close happens when the time is up, also if the screen is gone by then.
- **Main tabs**: Clipboard as a tab is the page (send / fetch buttons and the PC's history under them); Screenshot as a tab is the
  Pictures/Pair Up gallery with the screenshot button in its bar.
- **Removed from the phone app only**: notification forwarding (the notification listener and its permission). The PC side still
  understands packet 0x60.

## Changes in 1.9.0 (2026-12-23)

- **Input** (`ordered.rs`, `InputQueue.kt`): UDP 0x16 carries totals and numbered events, nothing gets lost or out of order.
  Input runs on its own threads on both sides; media, stats and volume moved to `worker.rs`.
- **Ways to the PC** (`Connection.kt`, `direct.rs`, `DirectLink.kt`, `Stun.kt`): local, direct (hole punching), relay on standby.
  Streams follow the way (`Streams.leaveLan`, `comeHome`).
- **Trackpad gestures, glide, tap that doesn't move the pointer** (`TouchpadScreen.kt`), bigger pointer in air mode
  (`bigcursor.rs`), laser circle remembers its place, screen view: hold = drag, two-finger tap = right click.
- **Main tabs** (`MainTabs.kt`): any page can be a tab (`Prefs.mainTabs`), the rest is in More. Every page has its own `PageBar`.
- **Search** goes on in the PC's files (`find.rs`, kind 37) when nothing in the app matches, and sits in the floating bar when there is one. More: tiles or list.
- **Widgets**: Air pointer, touchpad, keyboard, screen, files or one folder (`AirWidget.kt`, `PageWidgets.kt`).
- **Renamed to Pair Up**: new Android id `com.pairup.app`, new exe, service, config folder and QR scheme. No migration code.
- **First setup** on both sides, same Wi-Fi only (`desktop/src/setup.rs`, `ConnectScreen.kt`); internet is an option on its last page.
- **One PC button** in the top bar: its color is the connection, its sheet has Disconnect and the power controls.
- The tray takes the relay address from the clipboard. README: setup for others, own relay.
- `tests/input.py` checks input on bad links. `tests/e2e.py <exe> <relay> [check ...]` runs single checks.

## Changes in 1.8.0 (2026-12-22)

- **Transfers** (`transfer.rs`, `net/FileStreams.kt`, `data/Transfers.kt`, `TransferService.kt`): queue in the background, go
  on where they stopped after a lost connection, speed / size / time left on the card and in the notification, Cancel. Kinds 32-34;
  older PCs fall back to 3, 4, 8. Flow control keeps input quick during downloads (B11: the relay buffered whole files).
- **Mic & voice** (`voice.rs`, `VoiceService.kt`, `VoiceScreen.kt`): hear the PC's microphone, talk through its speakers.
  Kinds 35, 36. Tray: notification, icon text, Settings > "Allow microphone and speaking" (`mic=` in config.txt).
- **Search everything** (`SearchScreen.kt`, `AppNav`, `data/Fuzzy.kt`): magnifier in the top bar. New tools need words in
  `features()`, new settings a line in `settingsHits()`.
- **More page**: square tiles, hold and drag (`ui/Reorder.kt`). Search bars at the bottom in portrait (`ui/SearchBar.kt`).
- **File pages** share `files/FileCells.kt` and one list / grid setting. Click sound on press, without its 61 ms of silence.
- **Removed:** gamepad layout editor and profiles. Dot is grey without a connection. Screen view keyboard is full width.

## Changes in 1.7.0 (2026-12-22)

- **Screen view adapts to the link** (`desktop/src/pace.rs`): size (270p to full), frame rate and bitrate follow what gets
  through; short queue, so input stays quick. Full pictures only on request. PC says ALIVE every second, the phone
  reconnects after 7 s of silence. Dock: automatic quality or saving data (up to 540p).
- Display tab preview is a 30 KB JPEG (kind 31) instead of a full screenshot. Relay reconnects sooner on both sides.
- `desktop/tests/badnet.py`: screen view on simulated bad links. `PAIRUP_TEST_PATTERN` = made-up pictures, tests never
  draw on the user's screen.

## Changes in 1.6.0 (2026-12-22)

- **Terminal sessions live on the PC** (`term.rs`): several at once, kept when the phone leaves, output replayed on
  return (`Terminal.kt`, `TerminalScreen.kt` tabs), and `--term-view` shows one in a console window on the PC.
- **Start menu apps with icons** (`apps.rs`, kind 30; `PcApps.kt`): search in the screen view (dock > Search) together with
  the open windows, and on the Windows & apps page.
- **PC keyboard in the screen view** (`ScreenKeyboard` in `KeyboardScreen.kt`): F keys, QWERTY, arrows under the picture.
- **Connection dot** glides from red to green with `Connection.strength` (answer time, jitter, missing answers).
- Media card is one line while nothing plays.

## Changes in 1.5.0 (2026-12-22)

- **Terminal** (`desktop/src/term.rs` ConPTY, `TermScreen.kt` VT parser with unit tests, `TerminalScreen.kt`).
- **Laser pointer** (`laser.rs`, `LaserPointer.kt` on the Slides page): gyroscope aiming, UDP `0x15`.
- **Notifications to PC** (`notify/`): NotificationListenerService, UDP `0x60`, LAN or relay, app closed too.
- **Webcam** (`webcam.rs`, `desktop/vcam/`): Windows 11 virtual camera. `assets/PairUpCam.dll` is embedded in the exe;
  rebuild it with `build-cam.ps1` after touching `vcam/`. Needs the elevated copy (lock screen control) once to register.
- **Updates** (`update.rs`, `data/Updater.kt`): both read the latest release of this repo (public since 1.5.0). Each release
  needs `PairUp.apk` and `PairUp.exe`.
- **Latency:** decoded pictures are shown at once (not with the next frame), encoder never holds a frame back, video flow
  control + adaptive bitrate, relay loop waits on sockets instead of polling, Wi-Fi low-latency lock while connected.
- **Relay fixes:** streams the PC ends are now closed for the phone, bulk data is held back instead of queued in memory,
  input overtakes it, sound skips instead of lagging, webcam / casting / terminal survive the app going to the background.
- **Test everything:** `desktop/tests/e2e.py` drives a separate debug instance over LAN and a real relay (52 checks).

## Changes in 1.4.8 (2026-12-21)

- **Keyboard** (`KeyboardScreen.kt`): all numpad keys removed; Ins/Menu/Del and PrtSc/ScrLk/Pause moved
  into one System row; row weights and the Shift/Backspace/Caps/Ctrl/Win/Alt/Space/Enter widths
  retuned so no key label is cut off (font 15/11.5/10 sp by label length, clip instead of ellipsis).
- **Gamepad editor** (`GamepadScreen.kt`): corner resize handle removed (1-finger drag only moves,
  and the selected piece wins overlaps); start-anchored dragging in fixed parent coordinates
  (`dragStartSpot + delta`), no more teleport from accumulated pan; resize is the EditBar slider or a
  2-finger start-anchored pinch (`startSize * curSpan / startSpan`); new per-piece `Reset` button.
- **Files** (`FileBrowserScreen.kt` + `desktop/src/files.rs`): the start page drive list now shows a
  used/free bar with percentage for each drive (`GetDiskFreeSpaceExW`, total in `size`, free in `modified`).

## Features (1.4.1)

- Tabs: **Touchpad** (air mouse, power row), **Keyboard** (full PC QWERTY + Fn layer, 1.4.2),
  **Screen** (live H.264; mouse mode moves the cursor relative to the finger, never jumps to it; Touch
  mode is absolute multi-touch; floating dock + Draw mode, 1.4.2), **More**.
- More: Files (send / receive / browse the PC, one card), Screenshot, widgets, Gamepad, Slides (moved
  from the removed Controls tab; volume keys turn slides only while the Slides page is open), Phone as
  speaker (boost 100-400 %, software gain + limiter in `SpeakerService.Booster`), Clipboard, Macros,
  PC camera photo, Task manager, Show on PC.
- **Removed in 1.4.1:** Controls tab (Media, Browser, Power sections; power stays on the touchpad row
  and the PC actions widget), My layouts (`LayoutsScreen.kt`, `data/Layouts.kt`), and the Power,
  Clipboard, PC status, Screenshot/One action and Now playing widgets.
- **Widgets:** only **PC sound** (`SpeakerWidget`, the reference look the user likes: one `#202121`
  card, one big white icon, red card when on; do not change it) and **PC actions** (1-8 buttons, any
  action or macro, `WidgetConfigActivity`: buttons, background Solid/Glass/None, labels).
- **Gamepad:** every piece (LT, LB, RB, RT, both sticks, D-pad, A/B/X/Y, View, Xbox, Menu) can be
  dragged and resized on its own; named profiles (new, copy, rename, delete, switch, remembered) in
  SharedPreferences `gamepad_profiles` (`data/GamepadProfiles.kt`), positions as fractions of the pad.
- Wake-on-LAN (MAC in PONG), fingerprint app lock, USB tethering link, encryption end to end, QR pairing.
- **Lock screen control** (tray: "Set up lock screen control…", admin once): SYSTEM service
  `PairUpUnlock` in Program Files; touchpad / keyboard on the lock screen; one-tap Unlock types
  Enter, the saved PIN/password, Enter. **1.4.1:** also on the sign-in screen after a restart (the
  service runs a restricted `--signin-receiver` while nobody is signed in, with the phones every
  Windows user paired; no pairing/files/camera/screen there; caps bit 128 tells the phone), and it
  starts the user's Pair Up right at sign-in (`--autostart`). Users of 1.4.0 must click
  "Update lock screen control…" once so the service copy and its firewall rule are refreshed.
  **1.4.2:** the tray app always runs as administrator: the service starts the Program Files copy with
  the user's linked token (no UAC prompt); a normal-rights start asks it over the pipe (`'L'`) and
  exits. The Run key keeps pointing at the user's copy (never at Program Files). `install.ps1` also
  refreshes the service copy when the service exists.
  Details in `PROTOCOL.md` and the top of `desktop/src/unlock.rs`.

## Changes in 1.4.2

- **Keyboard tab** (`KeyboardScreen.kt`): the "Type here" field is gone; a full PC QWERTY keyboard (15
  units per row) with an Fn layer (Esc, F1-F12, PrtSc/ScrLk/Pause/Menu, Ins/Home/PgUp/Del/End/PgDn,
  media and volume keys). Press = key down, release = key up, auto-repeat 450 ms then 55 ms. Modifiers:
  (1.4.25: tap = normal tap, long-press = locked until tapped, hold + key = chord.) Caps state is the phone's guess. The 27 shortcuts sit above
  (portrait) or beside (landscape) the keyboard.
- **Screen view**: the toolbar is a draggable dot (`ui/screens/screenview/Dock.kt`, position in prefs
  `screen_view_dock`) that snaps to the left/right edge and expands into a vertical column. **Draw mode**
  draws over the PC screen through stream kind 13 (`net/DrawClient.kt` -> `desktop/src/draw.rs`, a
  click-through layered window); the phone keeps its own copy of the strokes until Undo/Clear. The HD
  badge was removed.
- **Sharp/Smooth switch fixed** (`desktop/src/screen.rs`): Windows allows one desktop duplication per
  monitor per process; the old session now stops within a frame of the phone closing the stream and
  `Capture::new_waiting` retries for up to 2 s. Phone side: one session object per start, no shared flags.
- **Macro icons**: any emoji or 1-2 characters per macro (`MacroIcon.clean`, optional `"icon"` JSON key),
  shown in the app and on the PC actions widget (a TextView in `widget_slot.xml`, no bitmaps).
- **PC files**: tap a file to view or play it without downloading (stream kind 14 READ + a loopback HTTP
  server with Range support for VideoView), thumbnails via Windows' own thumbnails (kind 15 THUMB),
  long-press to download a file or a whole folder.
- **Unlock** waits 1.2 s after the first Enter (0.7 s lost characters) and types the secret in one batch.
- **Always administrator** with lock screen control set up (see PROTOCOL.md).
- **New launcher icon**: dot-matrix monitor with a red pointer dot (`docs/make_icon.py` writes the vectors
  and `docs/icon.png`), with a monochrome layer for themed icons.

## Build

```powershell
# PC
cd desktop; .\build-release.ps1   # for a release: keeps your user folder out of the exe (-Cam: camera DLL too). Else: cargo build --release
# Phone
cd android; .\gradlew.bat assembleRelease --console=plain
```

Both were verified building clean for v1.4.1 (only two old Compose deprecation warnings in KeyboardScreen.kt).

## Release checklist

1. Bump `versionCode` / `versionName` in `android/app/build.gradle.kts` and `version` in `desktop/Cargo.toml`.
2. Build both (commands above).
3. Copy artifacts into `release/`:
   - `android/app/build/outputs/apk/release/app-release.apk` -> `release/PairUp.apk`
   - `desktop/target/release/PairUp.exe` -> `release/PairUp.exe`
4. Update `README.md` and `PROTOCOL.md` if behaviour changed.
5. Commit and push `main`.
6. `gh release create vX.Y.Z -R JudeCJz/pair-up --title "Pair Up X.Y.Z" --notes "..."` and upload
   **APK first, then the exe** (user's rule).
7. Run `desktop/install.ps1` on the laptop (the user wants the new PC side installed every release) (copies exe to
   `%LOCALAPPDATA%\Programs\PairUp`, recreates firewall rules for UDP+TCP 47800, starts it). The
   user does the phone install and pairing test.

Check: `gh release view vX.Y.Z -R JudeCJz/pair-up --json assets` (asset names `PairUp.apk`, `PairUp.exe`,
APK uploaded first).

## Gotchas

- The release APK is signed with the **debug key** (see comment in `build.gradle.kts`). Same key
  every build, so in-place upgrades work, but it is not a Play Store key.
- The APK is large-ish for its feature set only because of Compose and Nothing fonts; R8 is on.
- Desktop config lives at `%APPDATA%\PairUp\config.txt`: PIN, toggles, and per-phone id + key.
  "Forget all paired phones" and "Change PIN" are in the tray menu. Old v1 phones show as
  unknown ids and get UNAUTHORIZED (pair again).
- TCP stream frames are bound to direction and kind via AAD `[direction, kind]`; do not reuse a
  frame across streams.
- `PROTOCOL.md` was rewritten for v2 on 2026-12-19 from the actual code (desktop/src/proto.rs,
  crypto.rs, server.rs, stream.rs, files.rs, stats.rs). Keep it in sync with `proto.rs`.
- Code comments/source occasionally contain non-ASCII arrows that mess up PowerShell output; read
  files with the Read tool when exact bytes matter.
- Scratch builds can be large: `desktop/target` and `android/build` are gitignored.

## What is left / known rough edges

1. **On-device testing** was not done by the agent (no phone or emulator attached). Most worth a check
   on the phone: gamepad piece dragging and the default layout on 16:9 / tablet screens, Screen view
   relative mouse, speaker boost loudness, and lock / sign-in screen control after a restart.
2. **No automated phone-side tests** in the repo.
3. The Keyboard tab's Caps Lock dot can't read the PC's real Caps Lock state.
4. `docs/` only has the icon generator (`make_icon.py`) and `icon.png`.

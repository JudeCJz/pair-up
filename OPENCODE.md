# PC Remote: handoff notes for Claude / any coding agent

Read this before touching the repo. Started by the OpenCode session that took over from Claude
on 2026-12-19 and shipped v1.3.0; updated by Claude on 2026-12-20 for v1.3.1 (widget rework),
v1.4.0 and v1.4.1.

## What this is

Clean rework of the user's old Monect PC Remote app (the decompiled source sits in
`../Remote_PC.zip`, do not ship it). Two halves in one repo, GitHub `JudeCJz/pc-remote`:

| Part | Folder | Stack | Output |
|---|---|---|---|
| Phone app | `android/` | Kotlin + Jetpack Compose, minSdk 26, target/compile 36, JDK 17, R8 shrinking on | `android/app/build/outputs/apk/release/app-release.apk` (~1.5 MB) |
| Windows tray companion | `desktop/` | Rust, plain Win32, no GUI framework | `desktop/target/release/PCRemote.exe` (~0.6 MB) |

User preferences: minimal, low-resource, clean; JNToolz card style (pure black background, dark
cards with thin borders, one red accent, Nothing's fonts); no emojis; flat UI; user does phone
testing themselves, the agent builds and publishes.

## Current state (after v1.4.1)

- **Published:** v1.4.1 (2026-12-20), tag `v1.4.1`, assets `PCRemote.apk` then `PCRemote.exe`.
  v1.4.0 (2026-12-20, commit fbce38d), v1.3.1, v1.3.0 (the v2 security release) before it.
  `release/` holds the same two files and is tracked in git.
- **Version numbers:** `android/app/build.gradle.kts` `versionCode = 141`, `versionName = "1.4.1"`;
  `desktop/Cargo.toml` `version = "1.4.1"`. Bump both every release.
- **v2 security:** pairing is P-256 ECDH, everything afterwards is AES-256-GCM. 1.3.x and 1.4.x
  phones and PCs talk to each other; 1.2.1 and older cannot.
- **Tests:** 35 Rust unit tests in the desktop crate (`cd desktop; cargo test --release`), all pass
  on 1.4.1. The Android side compiles and lints clean but has never been run on a phone by an agent.
  The user tests on the phone.

## Features (1.4.1)

- Tabs: **Touchpad** (air mouse, power row), **Keyboard**, **Screen** (live H.264; mouse mode moves
  the cursor relative to the finger, never jumps to it; Touch mode is absolute multi-touch; glowing
  red HD badge at Sharp), **More**.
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
  `PCRemoteUnlock` in Program Files; touchpad / keyboard on the lock screen; one-tap Unlock types
  Enter, the saved PIN/password, Enter. **1.4.1:** also on the sign-in screen after a restart (the
  service runs a restricted `--signin-receiver` while nobody is signed in, with the phones every
  Windows user paired; no pairing/files/camera/screen there; caps bit 128 tells the phone), and it
  starts the user's PC Remote right at sign-in (`--autostart`). Users of 1.4.0 must click
  "Update lock screen control…" once so the service copy and its firewall rule are refreshed.
  Details in `PROTOCOL.md` and the top of `desktop/src/unlock.rs`.

## Build

```powershell
# PC
cd desktop; cargo build --release --manifest-path Cargo.toml   # or: cargo build --release
# Phone
cd android; .\gradlew.bat assembleRelease --console=plain
```

Both were verified building clean for v1.4.1 (only two old Compose deprecation warnings in KeyboardScreen.kt).

## Release checklist

1. Bump `versionCode` / `versionName` in `android/app/build.gradle.kts` and `version` in `desktop/Cargo.toml`.
2. Build both (commands above).
3. Copy artifacts into `release/`:
   - `android/app/build/outputs/apk/release/app-release.apk` -> `release/PCRemote.apk`
   - `desktop/target/release/PCRemote.exe` -> `release/PCRemote.exe`
4. Update `README.md` and `PROTOCOL.md` if behaviour changed.
5. Commit and push `main`.
6. `gh release create vX.Y.Z -R JudeCJz/pc-remote --title "PC Remote X.Y.Z" --notes "..."` and upload
   **APK first, then the exe** (user's rule).
7. Run `desktop/install.ps1` on the laptop (the user wants the new PC side installed every release) (copies exe to
   `%LOCALAPPDATA%\Programs\PCRemote`, recreates firewall rules for UDP+TCP 47800, starts it). The
   user does the phone install and pairing test.

Check: `gh release view vX.Y.Z -R JudeCJz/pc-remote --json assets` (asset names `PCRemote.apk`, `PCRemote.exe`,
APK uploaded first).

## Gotchas

- The release APK is signed with the **debug key** (see comment in `build.gradle.kts`). Same key
  every build, so in-place upgrades work, but it is not a Play Store key.
- The APK is large-ish for its feature set only because of Compose and Nothing fonts; R8 is on.
- Desktop config lives at `%APPDATA%\PCRemote\config.txt`: PIN, toggles, and per-phone id + key.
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
2. In Screen view Touch mode, touching the toolbar also sends a touch to the PC (as in 1.4.0).
3. **No automated phone-side tests** in the repo.
4. `docs/` only has the icon generator (`make_icon.py`) and `icon.png`.

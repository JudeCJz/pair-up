# PC Remote: handoff notes for Claude / any coding agent

Read this before touching the repo. It is written by the session that took over from Claude
after it hit its usage limit on 2026-12-19 and finished the v1.3.0 release.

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

## Current state (after v1.3.0)

- **Published:** v1.3.0 (2026-12-19), tag `v1.3.0`, assets `PCRemote.apk` then `PCRemote.exe`.
  `release/` holds the same two files and is tracked in git.
- **Version numbers:** `android/app/build.gradle.kts` `versionCode = 130`, `versionName = "1.3.0"`;
  `desktop/Cargo.toml` `version = "1.3.0"`. Bump both every release (Claude's 1.1.0-1.2.1 releases
  forgot this; they all still said 1.0.0).
- **v2 security cutover:** pairing is P-256 ECDH, everything afterwards is AES-256-GCM. v1.3.0
  cannot talk to 1.2.1 or older. The laptop still had the old receiver installed when v1.3.0 was
  published; run `desktop/install.ps1` to replace it. Every phone must pair once more.
- **Tests:** the only checked-in tests are 6 Rust unit tests in the desktop crate (`cd desktop;
  cargo test --release`): crypto ECDH/AEAD round-trip and tamper check, tray base64, private IP
  listing, touch injection availability, media-info read, screen encode. All 6 pass on v1.3.0.
  Claude's 24-check "plays the phone's role" script was in its scratchpad and was never added to
  the repo. The Android side compiles but has not been run on a real phone as of the v1.3.0 publish.

## Features in v1.3.0

- Tabs: Touchpad (incl. air mouse), Keyboard, Screen (live H.264, touch mode, screenshot), Controls
  (Media, Slides, Browser, Power), More (Gamepad, Speaker, Files, Clipboard, PC status, My layouts).
- Encryption end to end on UDP packets and TCP streams.
- QR pairing from the tray ("Pair with QR code.", single use, 10 min).
- PC stats: CPU, RAM, battery, NVIDIA GPU load/temp (nvml.dll), uptime.
- Screenshot to phone (Pictures/PC Remote), PC folder browser + file download (tray toggle
  "Allow phones to browse and download files").
- Up to 4 phones as gamepads (P1-P4, player number in PONG), editable gamepad layout with Reset.
- Home widgets: Power, Speaker, Clipboard, PC stats (dot-matrix font).
- JNToolz AMOLED theme, light/dark picker removed.

## Build

```powershell
# PC
cd desktop; cargo build --release --manifest-path Cargo.toml   # or: cargo build --release
# Phone
cd android; .\gradlew.bat assembleRelease --console=plain
```

Both were verified building clean for v1.3.0 (only Compose deprecation warnings in GamepadScreen.kt).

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
7. Only if the user asks: run `desktop/install.ps1` on the laptop (copies exe to
   `%LOCALAPPDATA%\Programs\PCRemote`, recreates firewall rules for UDP+TCP 47800, starts it). The
   user does the phone install and pairing test.

Shortcut: `gh release view v1.2.1 -R JudeCJz/pc-remote --json assets` shows asset names match
`PCRemote.apk` / `PCRemote.exe`.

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

1. **On-device testing of v1.3.0** was not done by the agent: pairing (PIN + QR), screen view,
   speaker, file browser, screenshot, widgets, 4-controller slots.
2. **More screen** is wired up but rough; stats line is plain (Claude's note).
3. **Laptop receiver** still needs `desktop/install.ps1` run to move from v1.2.x to v1.3.0.
4. **No automated phone-side tests** in the repo; consider promoting the crypto round-trip script
   into `desktop/tests/` or a small Python peer test.
5. **Widget ideas** the user asked about twice (not built): Now playing (song + play/pause/next),
   Presenter (big prev/next), one-tap Screenshot tile, Quick shortcut (single custom layout
   button as a tile), PC online dot with Wake/Lock, volume slider, Mini touchpad launcher.
6. Widgets: `AndroidManifest.xml` declares four receivers; live refresh happens by watching the
   speaker state and incoming PC stats (`widget/Widgets.kt`, `widget/WidgetActivities.kt`).
7. `docs/` only has the icon generator (`make_icon.py`) and `icon.png`.

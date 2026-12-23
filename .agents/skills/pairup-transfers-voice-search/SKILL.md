---
name: pairup-transfers-voice-search
description: Pair Up - background file transfers with resume and flow control, microphone and voice, search everything, More page tiles. Use when changing any of these or adding a tool, setting or stream.
---

# Pair Up: transfers, voice, search

## Transfers
- `Transfers` (queue, state) -> `FileStreams` (one file, retries, resume) -> stream kinds 32 / 33 (`desktop/src/transfer.rs`).
- `TransferService` only keeps the process alive and shows the notification; work never depends on a screen.
- Every bulk stream needs end-to-end answers: the relay buffers without limit, and input would wait behind it.
  `Flow` (Rust) and `SendWindow` (Kotlin) must stay the same.
- Network errors are retried for 15 minutes without progress; `PhoneFileError`, `PcError`, `CantOpen` fail at once.

## Mic & voice
- `VoiceService` has one `Line` per direction; each reconnects by itself. 16 kHz mono PCM, no codec.
- The PC must always tell that its microphone is on (notification, tray text) and the tray switch must end it at once.
- Test runs (`PAIRUP_TEST_PATTERN`) send a made-up tone and play silence.

## Search and the More page
- New tool: key in `Prefs.MORE_ITEMS_DEFAULT` / `MORE_ITEM_LABELS`, icon in `moreIcon`, short name in `TILE_NAMES`, page in
  `PageContent` (`ui/MainTabs.kt`; also `FULL_PAGES` when it has its own title row), words in `SearchScreen.features()`.
  See the skill `pairup-tabs-widgets`. New setting: a line in `settingsHits()`.
- Navigate from anywhere with `AppNav.open(Go...)`.
- The search has layers, no switch: tools, settings, macros, windows, apps, saved files; then the PC's files (`Streams.find` ->
  `desktop/src/find.rs`). The files are searched by themselves when nothing matches literally (`Fuzzy.SIMILAR` hits don't count),
  otherwise by the last row. Opened from the PC's files (`AppNav.search(folder)`): that folder first, then the whole PC, then the app.
- `find.rs` looks on all drives at once with a few low-priority threads, `LATE` folders (Windows, AppData, node_modules, ...) last.
  Time it with `FIND=name cargo test whole_pc -- --ignored --nocapture`.
- Search fields: `WithSearchBar` + `SearchBar` (bottom in portrait, top in landscape).

## Verify
`cargo test`, `tests/e2e.py` (70 checks, LAN + relay), `gradlew :app:testDebugUnitTest :app:assembleRelease`.

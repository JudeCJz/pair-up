---
name: pairup-first-setup
description: Pair Up first-start setup on the PC and on the phone (getting the other app, firewall, pairing, options). Use when changing the setup, pairing or permissions.
---

# Pair Up: first setup

Rule: the easy way is the same Wi-Fi, in as few steps as possible. Internet control is an option, never a step.
Both orders must work: PC first or phone first.

## PC (`desktop/src/setup.rs`)
- Pages: allow (firewall) -> get the phone app (QR to the APK of the latest release) -> pair (one-time QR + PIN) -> ready (options).
- Shown when there is no config yet, and from the tray menu (Settings > Open setup). Never in test runs (`proto::test_port`).
- `setup=` in config.txt is the open page, 0 = done. It survives the restart as administrator after lock screen control.
- A phone that pairs on any page, by code or by PIN, leads to the last page. A code is renewed after 9 minutes.
- Options run the tray's own commands (`tray::command`), so questions and checks exist once. Never call them with `STATE` borrowed.
- `unlock::phone_allowed` asks netsh for the rule in a background thread.
- `cargo test setup_pages` draws every page to `%TEMP%\pairup-setup-*.bmp`: look at them after a change.

## Phone (`ui/screens/ConnectScreen.kt`)
- Without a saved PC: "Get Pair Up on your PC" (address, share the link), skipped as soon as a PC answers; then the list of PCs,
  PIN, or the QR code with the phone's camera (`QrPairing.kt`).

## Verify
On a phone without a saved PC: both orders, PIN and QR, phone not on Wi-Fi (shows the Wi-Fi card).

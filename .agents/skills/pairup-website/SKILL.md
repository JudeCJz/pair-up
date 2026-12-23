---
name: pairup-website
description: The Pair Up showcase website (docs/index.html, GitHub Pages). Use when changing the site, its demo, its texts or its setup steps, or when a release changes what the site says.
---

# Pair Up website

- Live: https://judecjz.github.io/pair-up/ . GitHub Pages serves the `docs/` folder of `main`: pushing to `main` publishes.
- One file, no build step, no libraries, no outside requests: `docs/index.html`, plus `docs/click.wav` and `docs/icon.png`.
- Everything in `docs/` is public. Never put the relay address, an email or a real PC name there.

## Design

- Obsidian Red from `ui/Theme.kt`, as CSS variables at the top. Raised keys (`.key`): light shadow top left, dark shadow bottom right. Pressed: inset.
- Flat sections split by lines, no cards inside cards. Lucide icons as SVG symbols named `i-<name>`: ids of page parts must never start with `i-`. No emojis.

## Demo

- The phone drives a made-up PC: touchpad (drag, tap), air mouse (hold, the pointer grows), keyboard into Notes, slides with a laser that remembers its place.
- `click.wav` is the app's own tap sound (`res/raw/click.wav`). It plays on press with a slightly different pitch each time, only after a touch by the visitor. The button at the top mutes it and the choice is kept.

## Check before pushing

1. `python -m http.server 47811 --bind 127.0.0.1` in `docs/` (opened as a file the sound does not load).
2. 1280 and 375 px wide: no sideways scrolling, demo works, console empty.
3. The download buttons use `releases/latest/download/PairUp.apk` and `PairUp.exe`: keep those names in every release.
4. The setup steps match README.md and the tray menu; the features match the released version.

# Pair Up wire protocol (v2, app + receiver 1.3.0 and later; 1.4.0 additions marked v1.4)

One UDP socket and one TCP listener, port **47800**, little-endian. Version byte is **2**.
v2 is not compatible with v1 (1.2.1 and older): v1 had no encryption and used version byte 1.

## Crypto

- Pairing: phone and PC each make a one-time P-256 (secp256r1) key pair and swap public keys
  (uncompressed SEC1 point, 65 bytes, `0x04 || X(32) || Y(32)`).
- Shared key: `SHA-256(ECDH shared secret x || "pairup v2")` (32 bytes, AES-256).
- Every message after the key exchange is AES-256-GCM: `nonce(12, random) || ciphertext || tag(16)`.
- Tampered or misplaced messages fail authentication and are dropped.

Source of truth: `desktop/src/crypto.rs`, `desktop/src/proto.rs`, `android/.../net/Crypto.kt`.

## UDP packets

### Open packets (no key): `"PR" 2 type payload`

| type | dir | payload |
|---|---|---|
| `0x01` DISCOVER | phone to broadcast | none |
| `0x02` DISCOVER_REPLY | PC to phone | PC name (UTF-8) |
| `0x0B` PAIR_HELLO | phone to PC | phone one-time public key (65 bytes) |
| `0x0C` PAIR_HELLO_REPLY | PC to phone | PC one-time public key (65 bytes) |
| `0x03` PAIR | phone to PC | phone public key (65) then `seal(aad = 4-byte header, plain)` |
| `0x04` PAIR_REPLY | PC to phone | status u8, or (on OK) `seal(aad = 5-byte header + status, new id u64 + PC name)` |
| `0x08` UNAUTHORIZED | PC to phone | device id u64; this phone was forgotten on the PC, pair again |

PAIR plaintext: `kind u8` (0 = PIN, 1 = QR one-time code), `len u8`, `secret` (ASCII), `old id u64`
(0 if none; that paired entry is replaced, matched by id not name), `phone name` (rest, control
chars stripped, max 40).

PAIR_REPLY status: 0 OK, 1 wrong PIN/code, 2 locked out (60 s after 5 wrong tries), 3 expired
(no matching PAIR_HELLO; PC keeps up to 32 pending hellos and clears them past that). Error
replies are unsealed `header + status`.

QR codes are 16 characters from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`, single use, valid 10 minutes.
QR link: `pairup://pair?h=<ip,ip>&n=<pc name>&c=<code>`.

### Sealed packets: `"PR" 2 0xE0 id u64 | seal(...)`

12-byte header (`"PR" 2 0xE0 + device id`), then AES-GCM sealed plaintext:
`type u8, seq u32, payload`. AAD is the 12-byte header. Unknown id or bad tag: PC answers open
UNAUTHORIZED and drops any session for that id.

Paired phones are stored in `%APPDATA%\PairUp\config.txt` (plain text, readable only by the
Windows user): device id, 256-bit key, phone name.

**Reliable** types (marked R) are ACKed by the PC (`0x07`, same seq). Phone resends up to 3
times; the PC ignores duplicate seqs. Everything else is latest-state-wins.

| type | R | payload | meaning |
|---|---|---|---|
| `0x05` PING | | t u32, flags u8 (v1.9) | sent every 1 s, more often while a way to the PC is in doubt; PC answers PONG. Flags: 1 = the phone reads the feature byte of PONG, 2 = it steers the pointer through the air: the PC shows a bigger pointer until this stops |
| `0x06` PONG | | t u32, caps u8, player u8, mac[6] | caps bit0 gamepad ready, bit1 power allowed, bit2 files waiting on PC, bit3 file browsing allowed, bit4 (16) camera photos allowed (v1.4), bit5 (32) ending tasks allowed (same switch as power, v1.4), bit6 (64) lock screen control installed (v1.4), bit7 (128) answered by the sign-in screen receiver: the PC just started and nobody is signed in, only touchpad / keyboard / Unlock / power work (v1.4.1). player 1-4 = gamepad slot, 0 = none, 5 = all four slots taken. mac (v1.4) = the PC's LAN MAC for Wake-on-LAN, all zero if unknown; older phones ignore it |
| `0x07` ACK | | none | PC to phone; the seq field of the sealed header is the seq being acknowledged |
| `0x09` BYE | R | none | phone disconnects; PC releases everything held |
| `0x10` MOVE | | dx i16, dy i16 | relative mouse move |
| `0x11` BUTTON | R | button u8 (1 L, 2 R, 3 M, 4 back, 5 forward), action u8 (0 up, 1 down, 2 click) | per button, older seq ignored |
| `0x12` SCROLL | | v i16, h i16 | wheel units (120 = one notch) |
| `0x13` ABS_MOVE | | x u16, y u16 | pointer over streamed primary screen, 0..65535 |
| `0x14` TOUCH | | n u8, n x (id u8, x u16, y u16) | fingers down, injected as Windows touch; n = 0 lifts all; repeated every 150 ms while resting, PC lifts all after 0.6 s silence |
| `0x16` INPUT | | see "Input that survives a bad link" | v1.9. Replaces MOVE, SCROLL, ABS_MOVE, BUTTON, KEY, TEXT and COMBO when PONG says feature 1 |
| `0x17` INPUT_ACK | | epoch u32, number u32 | v1.9, PC to phone: every event up to this number was applied |
| `0x18` DIRECT | | the phone's addresses | v1.9, through the relay only, when PONG says feature 2: asks for a direct way, see "Ways to the PC" |
| `0x19` DIRECT_REPLY | | the PC's addresses | v1.9 |
| `0x15` LASER | | show u8, x u16, y u16, size u16, color u32 ARGB, style u8 | v1.5. Laser pointer: a click-through circle over the monitor of the window in front. x, y 0..65535 over it, size = diameter in 1/1000 of its height, style 0 filled / 1 ring. Latest wins; hides after 0.7 s without packets |
| `0x20` KEY | R | vk u16, action u8 (0 up, 1 down, 2 tap) | Windows virtual-key; older seq per key ignored |
| `0x21` TEXT | R | UTF-8 | typed as Unicode, `\n` = Enter |
| `0x22` COMBO | R | n u8, n x vk u16 | press in order, release in reverse |
| `0x30` GAMEPAD | | buttons u16 (XInput bits), lt u8, rt u8, lx, ly, rx, ry i16 | full state, older seqs dropped; up to 4 pads |
| `0x31` GAMEPAD_OFF | R | none | unplug this phone's virtual pad |
| `0x32` RUMBLE | | large u8, small u8 | v1.4.26, PC to phone: the force feedback a game sets on this phone's virtual pad (0..255 per motor). Sent on change; non-zero values are repeated every 1.5 s. The phone vibrates for at most 2 s per packet, so it stops by itself if the link drops |
| `0x40` SYSTEM | R | action u8 | 1 lock, 2 sleep, 3 shut down (20 s), 4 restart (20 s), 5 cancel shutdown, 6 sign out, 7 display off |
| `0x43` UNLOCK_ENROLL | R | pubkey[65] (SEC1 uncompressed P-256), label (UTF-8, max 40) | NectarLink-style fingerprint unlock (replaces legacy `0x41`/`0x42`). Phone enrolls its hardware-backed EC P-256 public key; local-IP only |
| `0x44` UNLOCK_ENROLL_REPLY | | status u8 | PC to phone: 0 OK, 1 not local, 2 failed |
| `0x45` UNLOCK_CHALLENGE | | session_id u64, expires_ms u32, nonce[32] | PC to phone when the Windows lock-screen `Pair Up Fingerprint` tile is clicked |
| `0x46` UNLOCK_RESPONSE | | session_id u64, status u8 (0 signed, 1 cancelled, 2 failed), sig_len u8, sig[DER] | Phone signs `"pairup-unlock-v1" || session_id_le || nonce` with `SHA256withECDSA` using a StrongBox/TEE key gated by `BIOMETRIC_STRONG` + `CryptoObject` |
| `0x47` UNLOCK_REMOVE | R | none | Removes the phone's enrolled unlock key on the PC |
| `0x50` MEDIA_INFO | | none | PC answers `0x51`: volume u8, muted u8, playing u8, title (u16 len + UTF-8), artist (same) |
| `0x52` SET_VOLUME | | percent u8 | master volume, latest wins |
| `0x53` STATS | | none | PC answers `0x54` STATS_REPLY |
| `0x54` STATS_REPLY | | cpu u8 %, ram used u32 MB, ram total u32 MB, battery u8 (255 = none), charging u8, gpu u8 % (255 = unknown), gpu temp u8 (255 = unknown), uptime u32 minutes | sampled only when asked; GPU via nvml.dll |
| `0x60` NOTIFY | R | app, title, text (each u16 len + UTF-8) | v1.5. A phone notification, shown as a Windows notification unless "Show phone notifications" is off in the tray |

### Input that survives a bad link (v1.9, `ordered.rs`, `InputQueue.kt`)

INPUT payload: `epoch u32, flags u8 (1 = nothing confirmed yet in this epoch, 2 = answer please), totals, n u8,
n x (number u32, totals, type u8, len u16, data)`. Totals: `move x, move y, scroll v, scroll h (i32, wrapping),
absolute count u32, x u16, y u16`: everything since the epoch began, so a lost packet is made good by the next one.
Clicks, keys and text are numbered and in every packet until the PC confirms them, each with the totals at that moment.
The PC applies them once, in order and at the right spot, whichever way and however often they arrive.

### Ways to the PC (v1.9, `Connection.kt`, `direct.rs`, `DirectLink.kt`)

The phone keeps up to three ways and uses the best that answers: the local network, a direct internet link, the relay.
While a way is in doubt it sends on two at once. The relay stays connected on standby for 30 s after it was last needed.
For the direct link both sides ask `stun.cloudflare.com` for their address, swap addresses through the relay (sealed) and
send to each other at the same time. If the routers don't let it through, the relay is used. A PC that has used a direct
link ignores all open packets (discovery, pairing) from public addresses.

PONG to a phone that sets flag 1 always has the relay fields, and ends with a feature byte: 1 INPUT, 2 DIRECT.

## TCP streams (same port 47800)

Hello (12 bytes): `"PR" 2 kind u8 id u64`, then `seal(aad = those 12 bytes, "hello")`.
Unknown id or bad hello: closed at once.

After that every message in both directions is one frame:
`len u32 | seal(aad = [direction u8, kind u8], data)` where direction 0 = phone to PC,
1 = PC to phone. Max sealed frame 8 MB. A frame cannot be reflected back to its sender.

| kind | name | exchange |
|---|---|---|
| 1 | Screen | phone sends quality u8 (0 full, 1 half) + fps u8 (+ optional monitor index u8, 0 = primary, from kind 21; + optional acks u8, v1.5) in one frame. PC sends frames: 1 CONFIG (w u16, h u16), 2 FRAME (flags u8 bit0 keyframe, cursor x u16, y u16, H.264 Annex-B), 3 CURSOR (x u16, y u16), 4 ALIVE (v1.7, after a second without anything else). A new CONFIG may come at any time: the size follows the link. Phone may send a frame starting with byte `1` = keyframe please. v1.5: with acks = 1 the phone answers every FRAME with `[2]` as it arrives; the PC skips frames and lowers the bitrate when those answers fall behind, so a slow link never builds up delay |
| 2 | Audio | PC sends 1 FORMAT (rate u32, channels u8 = 2, v1.8: answers u8 = 1 asks the phone to answer every PCM frame with `[2]`) in one frame, then 2 PCM (s16le stereo) per frame |
| 3 | Upload | phone frame: name_len u16, name UTF-8, size u64; then data frames. PC replies `[0]`. Saved to Downloads\Pair Up, name sanitised, never overwrites |
| 4 | Download | PC frame: count u16. Per queued file: frame `name_len u16, name, size u64`, then data frames |
| 5 | Clipboard get | PC sends one frame: clipboard text UTF-8 |
| 6 | Clipboard set | phone sends one frame: text UTF-8; PC replies `[0]` |
| 7 | Folder list | phone sends folder path UTF-8 (empty string = start page: user folders + drives). PC replies `[0] count u32` then per entry `dir u8, size u64, modified u64 (unix s), name (u16 len + UTF-8), full path (u16 len + UTF-8)`; `[1]` = cannot open; `[0xFF]` = browsing turned off |
| 8 | File get | phone sends path UTF-8. PC replies frame `[0] size u64`, then data frames; `[1]` = cannot read; `[0xFF]` = browsing turned off |
| 9 | Screenshot | PC replies frame: size u64 (PNG), then PNG bytes in frames of up to 256 KB; empty frame if capture failed, then (v1.5) one frame with the reason, UTF-8 |
| 10 | Photo (v1.4) | Laptop camera. Phone sends nothing. PC replies one frame: exactly 8 bytes = PNG size u64, then PNG bytes in frames of up to 256 KB; `[0xFF]` = turned off in the tray; `[0x01]` + UTF-8 message = error (no camera, blocked in Windows privacy settings, in use by another app, no picture within 20 s). An error reply is never 8 bytes long. The PC also saves the PNG as `%USERPROFILE%\Pictures\Pair Up\Pair Up Photo YYYY-MM-DD HH.MM.SS.png` (PC local time) and shows a notification |
| 11 | Tasks (v1.4) | Task manager, one open stream, one reply per request frame. `[0]` list -> `[0] count u16`, then per process `pid u32, cpu_tenths u16` (share of the whole machine x10, 125 = 12.5 %), `mem_mb u32` (working set), `app u8` (1 = has a visible top-level window), `name` (u16 len + UTF-8, exe name without `.exe`), `title` (u16 len + UTF-8, first window title or empty). Sorted by CPU, then memory. CPU is measured between this list and the previous one (the first list on a stream waits 400 ms for a second reading). Processes the PC can't open are listed with 0 CPU / 0 MB. `[1] pid u32` end task -> `[0]` ok, `[1]` failed or protected, `[0xFF]` power controls off. Any other request -> `[1]` |
| 12 | Project (v1.4) | Phone to PC pictures. Phone first frame: `mode u8` (1 phone screen, 2 phone camera, 3 one photo) + UTF-8 title. Then `[1]` + JPEG (upright, <= 1920 px long side) per picture, and `[2, 1]` / `[2, 0]` = mirror left-right on / off. PC shows the newest picture in a window titled `Pair Up: <title>` (letterboxed on black, double-click = full screen, Esc leaves full screen, F11 toggles). PC sends `[1]` (credit) for every picture once it is drawn or replaced by a newer one; the phone keeps at most 2 pictures in flight. When the user closes the window the PC sends `[0]` and closes the stream. If the phone ends the stream, a live view (mode 1, 2) closes. **Mode 4 (v1.5) = webcam:** no window; the pictures feed the Windows 11 virtual camera "Pair Up Phone Camera" (see webcam.rs); `[0]` + UTF-8 reason = can't. A single photo (mode 3) stays on screen until the user closes it. `[0]` right after the hello = can't show pictures now (more than 4 windows open, or no image decoder) |
| 13 | Draw (v1.4.2) | PC replies `[1]` ready or `[0]` can't. Phone sends `[1, color u32 ARGB, width u16 (1/1000 of the screen height), x u16, y u16]` start stroke, `[2, n u8, n x (x u16, y u16)]` points (n <= 64), `[3]` end stroke, `[4]` undo, `[5]` clear, `[6]` keepalive (every 10 s). x, y are 0..65535 over the screen-view monitor (see below). The PC shows the strokes in a click-through, always-on-top transparent layer (so they also appear in the screen view); closing the stream, or 45 s without any frame, removes it. At most 2 at once |
| 14 | Read (v1.4.2) | Random access to one file, to play videos / show pictures without downloading. Phone sends the path; PC replies `[1]` can't open or `[0, size u64, modified u64]`; then per request `[offset u64, len u32]` (len up to 1 MiB) one frame with the bytes (shorter at the end, empty past it) |
| 15 | Thumbnails (v1.4.2) | Per request phone sends `[size u16, path UTF-8]`; PC replies `[0]` + PNG (Windows' own thumbnail, at most size px) or `[1]` none. One stream serves many requests |
| 16 | Open in Explorer | Phone sends `path UTF-8`; PC opens folder (or selects file) in Windows Explorer and replies `[0]` ok or `[1]` failed |
| 17 | Open / Run on PC | Phone sends `path UTF-8`; PC opens or runs the file with Windows' default handler and replies `[0]` ok or `[1]` failed |
| 18 | Clipboard history | PC replies `[count u16, (len u32, utf8)...]` of recent copied text items |
| 19 | Rename entry | Phone sends `[old_len u16, old_path, new_len u16, new_name]`; PC renames and replies `[0]` ok or `[1]` failed |
| 20 | Delete entry | Phone sends `path UTF-8`; PC deletes file/folder and replies `[0]` ok or `[1]` failed |
| 21 | Displays | PC replies one frame: JSON array `[{"index","name","width","height","left","top","primary"}]` of attached monitors (the index is what kind 1 takes) |
| 22 | Open URL | Phone sends an `http(s)://` URL; PC opens it in the default browser. Reply `[0]` ok or `[1]` + UTF-8 error |
| 23 | Run command | Phone sends a command line; PC runs `cmd /C` it without a window. Reply as kind 22 |
| 24 | List apps | PC replies JSON `[{"name","path"}]`: Start menu shortcuts (all users + this user), up to 120, sorted |
| 25 | Launch app | Phone sends JSON `{"path","args"}`; PC opens it with ShellExecute. Reply as kind 22 |
| 26 | Display mode | Phone sends `clone`, `extend`, `internal` or `external` (DisplaySwitch). Reply as kind 22 |
| 27 | Windows (v1.4.26) | One open stream, one reply per request. `[0]` list -> `[0] count u16`, per window (Z order, like Alt+Tab): `id u64` (HWND), `flags u8` (bit0 minimized, bit1 maximized, bit2 foreground), `title`, `app` (u16 len + UTF-8; exe name without `.exe`). `[1, id u64, action u8]` 0 focus, 1 minimize, 2 maximize / restore, 3 close (WM_CLOSE, like the X button) -> `[0]` ok or `[1]`. Only visible, unowned, uncloaked, titled windows that aren't Pair Up's own can be acted on |
| 28 | Mixer (v1.4.26) | One open stream. `[0]` list -> `[0] master u8 (0..100), master mute u8, app count u16`, per app `pid u32, volume u8, mute u8, name` (pid 0 = system sounds; one row per process), then `device count u8`, per playback device `default u8, id, name` (strings u16 len + UTF-8). `[1, pid u32, vol u8]` app volume, `[2, pid u32, mute u8]` app mute, `[3, vol u8]` master, `[4, mute u8]` master mute, `[5] + device id UTF-8` default playback device (all three roles, via IPolicyConfig) -> `[0]` ok or `[1]` |
| 29 | Terminal (v1.5, sessions v1.6) | Shells live on the PC and outlive the stream. First phone frame: `[10]` list -> `[0] count u8`, per session `id u32, shell u8 (0 PowerShell, 1 cmd), on_pc u8, age_min u32, last line`; `[13, id u32]` end; `[14, id u32]` show in a window on the PC (each `[0]` / `[1]`, repeatable). `[11, shell, cols u16, rows u16]` new or `[12, id u32, cols u16, rows u16]` open -> `[0, id u32]` or `[1]` + UTF-8 error, then attached: phone sends `[1]` + keyboard input (Enter = CR, Ctrl+C = 0x03) and `[2, cols, rows]` its size; PC sends `[1]` + output with VT sequences, `[3, cols, rows]` the console's size from here on, `[4]` end of the replayed output, `[2]` the shell ended. The screen used last decides the size. `[0xFF]` = turned off. 1.5.0 phones start with `[shell, cols, rows]`: that shell ends with the stream |
| 30 | Start menu apps (v1.6) | One open stream. `[0]` -> `[0] count u16`, per app `name, id` (u16 len + UTF-8); `[1, size u8, n u8, n x id]` icons -> `[0] n u8`, per id `len u32, PNG`; `[2]` + id opens it (through Explorer, so with the user's normal rights) -> `[0]` / `[1]`; `[3, size u8, n u8, n x HWND u64]` icons of windows' programs, answered like 1. `[0xFF]` = turned off |
| 31 | Preview (v1.7) | PC sends one frame: the primary screen as JPEG, 480 px wide (empty = not possible) |
| 32 | Get, resumable (v1.8) | Phone: `offset u64, size u64, modified u64, path` (size and modified = the file it started with, 0 at first). PC: `[0, size u64, modified u64, start u64]`, then data from `start` (0 again if the file changed); `[1]` can't read; `[0xFF]` turned off. Files queued for the phone can always be read. The phone answers every data frame with `[2]`; see flow control below |
| 33 | Put, resumable (v1.8) | Phone: `id u64 (random, the same when it comes back), size u64, name, folder` (u16 len + UTF-8; folder "" = Downloads\Pair Up). PC: `[0, have u64]`, `[1]` + why not, `[0xFF]` turned off. Phone sends the rest from `have`; PC answers every frame with `[2]` and, once saved, `[3]`. Empty frame = cancelled, the PC deletes its part. Parts nobody came back for are deleted after a day |
| 34 | Queue for the phone (v1.8) | `[0]` -> `[0, count u16, count x (size u64, path)]`; `[1] + path` = it arrived -> `[0]`. The phone fetches the files with kind 32 |
| 35 | Microphone (v1.8) | PC: `[0, rate u32]` (16000), then `[2] + s16le mono`, each answered with `[2]`; `[1]` + why not; `[0xFF]` turned off in the tray, also while running. The PC shows a notification |
| 36 | Speak (v1.8) | PC: `[0]` ready, `[1]` + why not, `[0xFF]` turned off. Phone: `[2] + s16le mono 16 kHz`, all the time while it talks (10 s of silence end it) |

| 37 | Find (v1.9) | Phone: `folder length u16, folder` ("" = the user's folders, then all drives) and the words. PC, while it looks: `[0]` + entries as in kind 7 (none = still looking); at the end `[1, more u8]` (1 = over 1000). All words must be in the name, `*` and `?` are patterns. Nearest folders first, links to other folders are not followed. Closing the stream stops it |
| 38 | Chat (v1.10) | One open stream while the phone's chat screen is open. Phone first: `[1, since u64]`. PC: every message after `since` as `[1]` + JSON `{id, ts, from, who, kind, text, name?, mime?, size?, dur?}` (`from` = phone, pc or ai; `kind` = text, image, video, audio, file; `ts` and `dur` in ms), then `[7]` + JSON array of all deleted ids, then `[8]` (caught up). After that the PC pushes `[1]` + JSON (new message), `[3, id u64]` (deleted), `[2, client id u64, id u64]` (the PC took the phone's text), `[6]` (keepalive after 15 s of nothing; the phone should treat 45 s of silence as a lost link). Phone: `[3, client id u64, UTF-8 text]` send (a repeat of the same client id from the same phone is the same message), `[5, id u64]` delete. The PC keeps everything in `%APPDATA%\PairUp\chat` |
| 39 | Chat media (v1.10) | One job per stream. Upload, phone: `[1]` + JSON `{name, mime, size, dur, caption}`; PC `[0]` or `[1]` + why not (max 1 GB); the phone sends `size` bytes in frames of up to 128 KB, at most 4 unanswered, each answered `[2]`; an empty frame cancels; PC ends with `[3, id u64]` and the message appears on kind 38. Download, phone: `[2, id u64, offset u64]`; PC `[0, size u64]` then data from `offset`, each frame answered `[2]` by the phone (same pacing as kind 32), or `[1]` |

**Flow control (v1.8).** The relay accepts any amount and hands it on at the receiver's speed, so without it a file
sits there in front of the phone's input (up to 20 s, bug B11). Kinds 32 and 33: the sender keeps at most twice
(fastest rate of the last 4 s x shortest round trip) unanswered, 256 KB to 16 MB (`transfer.rs` Flow, `SendWindow.kt`).
Sound (35, and 2 when FORMAT ends with an extra `1`): sound is left out while an answer is over a second late.

Kinds 7, 8, 14, 15, 16, 17, 19, 20 and 37 are refused with `[0xFF]` unless "Allow phones to browse and download files" is on
in the tray menu, and kinds 22-25 answer `[1] Disabled on PC` (24: `[]`) without it; 29 answers `[0xFF]`.

**Screen-view monitor (v1.4.26):** ABS_MOVE, TOUCH and Draw coordinates (0..65535) are over the monitor the newest
Screen stream shows; when no stream runs, over the primary monitor. Kind 10 is refused with `[0xFF]` unless "Allow phones to take camera photos" is on (default on).
Ending tasks (kind 11, `[1]`) needs "Allow power controls"; listing always works. Never ended: pid 0 and 4, csrss,
wininit, winlogon, lsass, smss, services, svchost, fontdrvhost, dwm, MsMpEng, System, Registry, PairUpUnlock and
Pair Up itself.

## Lock screen control (v1.4)

Windows runs the lock screen on the secure Winlogon desktop, where normal programs (even elevated ones)
can't send input. The tray item "Set up lock screen control..." (needs admin once) installs:

- `C:\Program Files\PairUp\PairUpUnlock.exe` (a copy of PairUp.exe; only admins can replace it) and the
  service `PairUpUnlock` (LocalSystem, automatic start, `--unlock-service`).
- While the console session is locked, the service keeps one helper (`--lock-helper`) running as SYSTEM on
  `winsta0\winlogon` in that session; it is started on lock (session-change events, plus a 2 s poll) and
  stopped on unlock. Its input arrives on its stdin (an anonymous pipe only the service holds).
- The tray app talks to the service over `\\.\pipe\PairUpLockScreen` (message mode). The pipe allows SYSTEM
  and interactive users only (no remote clients, users can't add server instances), the service only accepts
  clients from the console session, and the tray checks that the pipe's server process is the service.
  Messages: `'I'` + input events, `'U'` + secret (answered with one status byte, as UNLOCK_REPLY),
  `'L'` (v1.4.2) start the tray app as administrator in the console session (one status byte: 0 started,
  1 this user isn't an administrator, 3 failed; at most one start every 3 s).

While the session is locked (WTS session flags say locked AND the tray can no longer open the "Default"
input desktop) the PC sends MOVE, ABS_MOVE, BUTTON, SCROLL, KEY, TEXT and COMBO to the helper instead of
injecting them itself (also the automatic release of held keys/buttons). Otherwise nothing changes.
Touch (0x14) and gamepads are not affected.

Input event encoding (`'I'` messages, `desktop/src/lockinput.rs`), any number per message:
`1 dx i16 dy i16` move, `2 x u16 y u16` absolute, `3 button u8 down u8`, `4 v i16 h i16` scroll,
`5 vk u16 down u8` key, `6 vk u16` key tap, `7 len u16 UTF-8` text, `8 n u8 n x vk u16` combo.
Decoding stops at the first malformed event.

UNLOCK types (v1.4.2): Enter (lifts the lock curtain), ~1.2 s wait (0.7 s was too short: the first
characters were lost while the curtain slid away), the whole secret as Unicode in one batch, then Enter
only if the PC is still locked (a PIN unlocks by itself after its last digit, and that Enter must never
reach the desktop). Before each step it checks the PC is still locked.

Safety: before EVERY batch the helper checks that its session is locked and that the input desktop is
"Winlogon", and switches to it; otherwise the input is dropped. So it can never type into the user's
desktop, an elevated window or a UAC prompt. The PIN / password is stored only on the phone, travels
inside the sealed UDP packet, and is wiped from PC memory after typing.

### Sign-in screen after a restart (v1.4.1)

Right after the PC starts nobody is signed in, so the tray app isn't running yet. While the console session
has no signed-in user, the service keeps a sign-in receiver (`--signin-receiver`) running as SYSTEM on
`winsta0\winlogon` in that session, and it answers on UDP 47800 itself:

- It knows the phones every Windows user of this PC paired (each profile's
  `AppData\Roaming\PairUp\config.txt`, read only). Phones reconnect to it on their own, with the same keys.
- PONG caps are `CAP_UNLOCK | CAP_SIGNIN` (+ `CAP_POWER` if every user allows power controls), player 0.
- It handles only PING, BYE, MOVE, BUTTON, SCROLL, KEY, TEXT, COMBO, UNLOCK and SYSTEM 2-5 (sleep, shut
  down, restart, cancel). No pairing (PAIR_HELLO is ignored, PAIR gets PAIR_LOCKED), no TCP streams, no
  files, camera, screen, stats, media or gamepad.
- Input is injected only while nobody is signed in to its session, that session is the console, and the
  input desktop is "Winlogon" (checked every 300 ms and before every typed character).
- Its firewall rule is `PairUpUnlock sign-in screen (UDP)` for the Program Files copy (added by the setup).

When someone signs in, the service stops the receiver (closing its stdin frees the port) and starts that
user's Pair Up right away as that user (`--autostart`, if "Start with Windows" is on and not disabled in
Task Manager) instead of waiting for Windows' delayed startup apps. The Run entry also passes `--autostart`;
whichever copy starts second exits quietly. The tray retries binding the port for up to 20 s.

### Always administrator (v1.4.2)

With lock screen control set up, the tray app always runs elevated without a UAC prompt, so phones can
also control admin windows:

- At sign-in the service starts the **Program Files copy** (`PairUpUnlock.exe --from-service
  --autostart`) with the user's linked (full) token, when that copy is byte-identical to the user's
  "Start with Windows" exe. Otherwise, or for a standard (non-admin) user, it starts the user's own copy
  normally, as before.
- A normal-rights start of a copy byte-identical to the Program Files one (Start menu, Run key,
  installer) that finds no running instance sends `'L'` and exits once the service answers 0.
- Only the Program Files copy is ever started elevated: it can only be replaced by an administrator.
  The service copy has its own firewall rules `PairUpUnlock (UDP)` and `PairUpUnlock (TCP)`.
- Updating (`--lockscreen-install`, also run by `install.ps1` when the service exists) ends any process
  running from the Program Files copy before replacing it.

## Safety rules on the PC

- No packets from a phone for 5 s: every key, mouse button it holds is released and its gamepad unplugged.
- No gamepad state for 1 s: the pad returns to neutral.
- 5 wrong pairing attempts: pairing locked for 60 s.
- Pairing hello flood guard: at most 32 pending hellos.
- Power actions need "Allow power controls" in the tray menu.
- Windows blocks injected input in admin windows unless Pair Up runs as administrator, and on the lock screen
  unless lock screen control is set up (see above).

## Network notes

- UDP and TCP listen on 0.0.0.0:47800, so DISCOVER is answered on every interface, including a phone's USB
  tethering link (v1.4 USB cable mode: the phone broadcasts DISCOVER on every up IPv4 interface and prefers a PC
  that answers on the tether link). Nothing else changes on the wire.
- Firewall rules (install.ps1 and the tray's "Fix firewall..."): inbound UDP + TCP 47800 for PairUp.exe, every
  profile including Public (a USB tether is an "Unidentified network") but only from `LocalSubnet`. Windows-made
  Block rules for the exe are removed first (Block beats Allow).

## Local web server and MCP (v1.10, desktop only, not part of the phone protocol)

`web.rs` listens on `127.0.0.1` only (port 47801, the next free one up to 47810, written with a token to
`%APPDATA%\PairUp\api.txt`). `/` is the chat window the tray opens; `/api/...` is what that page uses; `POST /mcp` is
MCP (JSON-RPC 2.0, protocol 2025-06-18) for AI tools. Every request needs the token (bearer, or the page's cookie), the
Host header must be `127.0.0.1:<port>` or `localhost:<port>`, and page requests that change something need `X-PU: 1`.
`PairUp.exe --mcp` is a stdio bridge to the same endpoint. What AI tools may do is the tray setting "AI chat access"
(`ai=` in config.txt: 0 off, 1 read, 2 read and send). Tools: `chat_status`, `chat_read`, `chat_wait`,
`chat_get_attachment`, `chat_send_text`, `chat_send_file`, `chat_send_speech`, `chat_delete`. See the `pairup-chat` skill.


---

# Pair Up wire protocol v3 (app + receiver 2.0.0, QUIC over `quinn` / `pairup-core`)

Protocol v3 upgrades transport, cryptography, and real-time media while preserving feature parity with v2.

## Transport & Crypto

- **Single QUIC connection** (`quinn`, ALPN `pairup-v3`, RFC 9221 Unreliable Datagrams enabled, BBR congestion control) running over `MultiPathSocket`, which transparently races LAN/USB UDP, STUN direct hole-punching, and the Cloudflare WSS relay (2-byte slot multiplexing using synthetic ULA `fd00:5052::<slot>`).
- **QUIC Connection Migration**: seamlessly migrates across Wi-Fi, 5G/relay, and USB tethering without dropping streams or input.
- **TLS 1.3 Mutual Raw Public Keys (Ed25519)**: replaces static ECDH-derived AES-256-GCM + random nonces with per-session Perfect Forward Secrecy (TLS 1.3 ECDHE) and counter-based nonces. Initial pairing uses PIN/QR trust establishment with a **5-attempt / 60 s lockout** (`PairingGate`).

## Secret Storage & Windows Privilege Boundary

- **Desktop**: Paired device keys in `%APPDATA%\PairUp\config.txt` and the local bearer token in `%APPDATA%\PairUp\api.txt` are encrypted via **Windows DPAPI** (`CryptProtectData` with `CRYPTPROTECT_UI_FORBIDDEN`; pre-sign-in public/session keys use `CRYPTPROTECT_LOCAL_MACHINE`).
- **Android**: Paired device keys (`Prefs.kt`) and Windows unlock secrets (`UnlockStore.kt`) are encrypted with **Android Keystore** AES-256-GCM.
- **Zero-Network `SYSTEM` Broker**: `PairUp.exe` runs unprivileged as a standard user. `PairUpUnlock` (`LocalSystem`) opens zero network sockets and accepts only fixed-size (`164`-byte) `PipeRequest` structs (`PIPE_MAGIC = 0x50554C4B`) over `\\.\pipe\PairUpLockScreen` (ACL: `SYSTEM` + interactive console user). `--signin-receiver` runs with a restricted low-privilege token and forwards validated input/unlock intents over the pipe.

## Datagram vs. Stream Mapping

### QUIC Unreliable Datagrams
- `0x01` `DG_PING` / `0x02` `DG_PONG`
- `0x16` `DG_INPUT` / `0x17` `DG_INPUT_ACK` (shared `pairup_core::ordered` cumulative + numbered discrete events)
- `0x30` `DG_GAMEPAD`, `0x31` `DG_GAMEPAD_OFF`, `0x32` `DG_RUMBLE`
- `0x0A` `DG_AUDIO_SPEAKER` (Opus 20 ms stereo, 64–96 kbps, FEC + PLC)
- `0x0B` `DG_AUDIO_MIC` (Opus 20 ms mono, 24–32 kbps, FEC + PLC)
- `0x0C` `DG_VIDEO_FRAG` (`[frame_id(4B LE) | frag_idx(1B) | frag_count(1B) | flags(1B: bit0=keyframe) | H.264 Annex-B slice...]`)
- `0x0D` `DG_VIDEO_PLI` (`[lost_frame_id(4B LE)]`, triggers immediate IDR keyframe)
- `0x40` `DG_SYSTEM`, `0x41` `DG_UNLOCK`, `0x42` `DG_UNLOCK_REPLY`

### QUIC Bidirectional / Unidirectional Streams
- File transfers (`32` / `33` / `34`), file browser & HTTP Range reads (`7` / `8` / `14` / `15`), ConPTY terminal (`29`), chat (`38` / `39`), and PC management commands use QUIC native flow control and stream priorities (replacing custom `SendWindow` / `Flow` BDP windowing).

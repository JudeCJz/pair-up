# PC Remote wire protocol (v2, app + receiver 1.3.0 and later)

One UDP socket and one TCP listener, port **47800**, little-endian. Version byte is **2**.
v2 is not compatible with v1 (1.2.1 and older): v1 had no encryption and used version byte 1.

## Crypto

- Pairing: phone and PC each make a one-time P-256 (secp256r1) key pair and swap public keys
  (uncompressed SEC1 point, 65 bytes, `0x04 || X(32) || Y(32)`).
- Shared key: `SHA-256(ECDH shared secret x || "pcremote v2")` (32 bytes, AES-256).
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
QR link: `pcremote://pair?h=<ip,ip>&n=<pc name>&c=<code>`.

### Sealed packets: `"PR" 2 0xE0 id u64 | seal(...)`

12-byte header (`"PR" 2 0xE0 + device id`), then AES-GCM sealed plaintext:
`type u8, seq u32, payload`. AAD is the 12-byte header. Unknown id or bad tag: PC answers open
UNAUTHORIZED and drops any session for that id.

Paired phones are stored in `%APPDATA%\PCRemote\config.txt` (plain text, readable only by the
Windows user): device id, 256-bit key, phone name.

**Reliable** types (marked R) are ACKed by the PC (`0x07`, same seq). Phone resends up to 3
times; the PC ignores duplicate seqs. Everything else is latest-state-wins.

| type | R | payload | meaning |
|---|---|---|---|
| `0x05` PING | | t u32 | sent every 1 s; PC answers PONG |
| `0x06` PONG | | t u32, caps u8, player u8 | caps bit0 gamepad ready, bit1 power allowed, bit2 files waiting on PC, bit3 file browsing allowed. player 1-4 = gamepad slot, 0 = none, 5 = all four slots taken |
| `0x07` ACK | | none | PC to phone; the seq field of the sealed header is the seq being acknowledged |
| `0x09` BYE | R | none | phone disconnects; PC releases everything held |
| `0x10` MOVE | | dx i16, dy i16 | relative mouse move |
| `0x11` BUTTON | R | button u8 (1 L, 2 R, 3 M, 4 back, 5 forward), action u8 (0 up, 1 down, 2 click) | per button, older seq ignored |
| `0x12` SCROLL | | v i16, h i16 | wheel units (120 = one notch) |
| `0x13` ABS_MOVE | | x u16, y u16 | pointer over streamed primary screen, 0..65535 |
| `0x14` TOUCH | | n u8, n x (id u8, x u16, y u16) | fingers down, injected as Windows touch; n = 0 lifts all; repeated every 150 ms while resting, PC lifts all after 0.6 s silence |
| `0x20` KEY | R | vk u16, action u8 (0 up, 1 down, 2 tap) | Windows virtual-key; older seq per key ignored |
| `0x21` TEXT | R | UTF-8 | typed as Unicode, `\n` = Enter |
| `0x22` COMBO | R | n u8, n x vk u16 | press in order, release in reverse |
| `0x30` GAMEPAD | | buttons u16 (XInput bits), lt u8, rt u8, lx, ly, rx, ry i16 | full state, older seqs dropped; up to 4 pads |
| `0x31` GAMEPAD_OFF | R | none | unplug this phone's virtual pad |
| `0x40` SYSTEM | R | action u8 | 1 lock, 2 sleep, 3 shut down (20 s), 4 restart (20 s), 5 cancel shutdown, 6 sign out, 7 display off |
| `0x50` MEDIA_INFO | | none | PC answers `0x51`: volume u8, muted u8, playing u8, title (u16 len + UTF-8), artist (same) |
| `0x52` SET_VOLUME | | percent u8 | master volume, latest wins |
| `0x53` STATS | | none | PC answers `0x54` STATS_REPLY |
| `0x54` STATS_REPLY | | cpu u8 %, ram used u32 MB, ram total u32 MB, battery u8 (255 = none), charging u8, gpu u8 % (255 = unknown), gpu temp u8 (255 = unknown), uptime u32 minutes | sampled only when asked; GPU via nvml.dll |

## TCP streams (same port 47800)

Hello (12 bytes): `"PR" 2 kind u8 id u64`, then `seal(aad = those 12 bytes, "hello")`.
Unknown id or bad hello: closed at once.

After that every message in both directions is one frame:
`len u32 | seal(aad = [direction u8, kind u8], data)` where direction 0 = phone to PC,
1 = PC to phone. Max sealed frame 8 MB. A frame cannot be reflected back to its sender.

| kind | name | exchange |
|---|---|---|
| 1 | Screen | phone sends quality u8 (0 full, 1 half) + fps u8 in one frame. PC sends frames: 1 CONFIG (w u16, h u16), 2 FRAME (flags u8 bit0 keyframe, cursor x u16, y u16, H.264 Annex-B), 3 CURSOR (x u16, y u16). Phone may send a frame starting with byte `1` = keyframe please |
| 2 | Audio | PC sends 1 FORMAT (rate u32, channels u8 = 2) in one frame, then 2 PCM (s16le stereo) per frame |
| 3 | Upload | phone frame: name_len u16, name UTF-8, size u64; then data frames. PC replies `[0]`. Saved to Downloads\PC Remote, name sanitised, never overwrites |
| 4 | Download | PC frame: count u16. Per queued file: frame `name_len u16, name, size u64`, then data frames |
| 5 | Clipboard get | PC sends one frame: clipboard text UTF-8 |
| 6 | Clipboard set | phone sends one frame: text UTF-8; PC replies `[0]` |
| 7 | Folder list | phone sends folder path UTF-8 (empty string = start page: user folders + drives). PC replies `[0] count u32` then per entry `dir u8, size u64, modified u64 (unix s), name (u16 len + UTF-8), full path (u16 len + UTF-8)`; `[1]` = cannot open; `[0xFF]` = browsing turned off |
| 8 | File get | phone sends path UTF-8. PC replies frame `[0] size u64`, then data frames; `[1]` = cannot read; `[0xFF]` = browsing turned off |
| 9 | Screenshot | PC replies frame: size u64 (PNG), then PNG bytes in frames of up to 256 KB; empty frame if capture failed |

Kinds 7 and 8 are refused with `[0xFF]` unless "Allow phones to browse and download files" is on
in the tray menu.

## Safety rules on the PC

- No packets from a phone for 5 s: every key, mouse button it holds is released and its gamepad unplugged.
- No gamepad state for 1 s: the pad returns to neutral.
- 5 wrong pairing attempts: pairing locked for 60 s.
- Pairing hello flood guard: at most 32 pending hellos.
- Power actions need "Allow power controls" in the tray menu.
- Windows blocks injected input on the lock screen and in admin windows unless PC Remote runs as administrator.

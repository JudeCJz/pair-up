# PC Remote wire protocol (v1)

One UDP socket, port **47800**, little-endian. Every packet starts with:

| bytes | field |
|---|---|
| 0-1 | magic `"PR"` |
| 2 | version `1` |
| 3 | type |

## Open packets (no token)

| type | dir | payload |
|---|---|---|
| `0x01` DISCOVER | phone → broadcast | none |
| `0x02` DISCOVER_REPLY | PC → phone | PC name (UTF-8) |
| `0x03` PAIR | phone → PC | 4 ASCII PIN digits, previous token u64 (0 if none; that entry is replaced), phone name (UTF-8) |
| `0x04` PAIR_REPLY | PC → phone | status u8 (0 ok, 1 wrong PIN, 2 locked out 60 s), token u64 (only when ok), PC name |

## Authenticated packets

After the 4-byte header: `token u64`, `seq u32` (16 bytes total), then payload.
The token is issued at pairing and stored by both sides, so the PIN is needed only once.

**Reliable** types (marked R) are ACKed by the PC (`0x07`, same seq). The phone resends
up to 3 times until ACKed; the PC ignores duplicate seqs. Everything else is
"latest state wins" and is never resent.

| type | R | payload | meaning |
|---|---|---|---|
| `0x05` PING | | t u32 | sent every 1 s; PC answers PONG |
| `0x06` PONG | | t u32, caps u8 | caps bit0 = gamepad driver ready, bit1 = power actions allowed |
| `0x07` ACK | | none | PC → phone |
| `0x08` UNAUTHORIZED | | none | PC → phone: token unknown, pair again |
| `0x09` BYE | R | none | phone disconnects; PC releases everything held |
| `0x10` MOVE | | dx i16, dy i16 | relative mouse move |
| `0x11` BUTTON | R | button u8 (1 L, 2 R, 3 M, 4 back, 5 forward), action u8 (0 up, 1 down, 2 click) | per button, an older seq than the last applied is ignored |
| `0x12` SCROLL | | v i16, h i16 | wheel units (120 = one notch) |
| `0x20` KEY | R | vk u16, action u8 (0 up, 1 down, 2 tap) | Windows virtual-key code; older seq per key ignored |
| `0x21` TEXT | R | UTF-8 text | typed as Unicode; `\n` = Enter |
| `0x22` COMBO | R | n u8, n × vk u16 | press in order, release in reverse |
| `0x30` GAMEPAD | | buttons u16 (XInput bits), lt u8, rt u8, lx, ly, rx, ry i16 | full state; older seqs dropped |
| `0x31` GAMEPAD_OFF | R | none | unplug this phone's virtual pad |
| `0x40` SYSTEM | R | action u8 | 1 lock, 2 sleep, 3 shut down (20 s), 4 restart (20 s), 5 cancel shutdown, 6 sign out, 7 display off |

More UDP types:

| type | R | payload | meaning |
|---|---|---|---|
| `0x13` ABS_MOVE | | x u16, y u16 | pointer to a point of the streamed (primary) screen, 0..65535 |
| `0x14` TOUCH | | n u8, n × (id u8, x u16, y u16) | every finger currently down (Touch mode), injected as real Windows touch; n = 0 lifts all (sent 3×). Older seqs dropped; the PC lifts all fingers after 0.6 s of silence, so the phone repeats the state every 150 ms while fingers rest |
| `0x50` MEDIA_INFO | | none | PC answers `0x51`: volume u8, muted u8, playing u8, title (u16 len + UTF-8), artist (same) |
| `0x52` SET_VOLUME | | percent u8 | master volume, latest wins |

PONG caps bit2 (`4`) = the PC has files waiting for the phone.

## TCP streams (same port 47800)

Each connection starts with `"PR"`, version, kind u8, token u64. Unknown tokens are closed at once.

| kind | name | then |
|---|---|---|
| 1 | Screen | phone sends quality u8 (0 full, 1 half) + fps u8. PC sends `[type u8][len u32][payload]`: 1 CONFIG (w u16, h u16), 2 FRAME (flags u8 bit0 key, cursor x u16, y u16, H.264 Annex-B), 3 CURSOR (x u16, y u16). Phone may send byte `1` = keyframe please |
| 2 | Audio | PC sends 1 FORMAT (rate u32, channels u8 = 2), then 2 PCM (s16le stereo) |
| 3 | Upload | phone sends name (u16 len + UTF-8), size u64, bytes; PC replies `0`. Saved in Downloads\PC Remote, name sanitised, never overwrites |
| 4 | Download | PC sends count u16, then per file name (u16 len + UTF-8), size u64, bytes |
| 5 | Clipboard get | PC sends len u32 + UTF-8 |
| 6 | Clipboard set | phone sends len u32 + UTF-8; PC replies `0` |

## Safety rules on the PC

- No packets from a phone for 5 s → every key and mouse button it holds is released and its gamepad is unplugged.
- No gamepad state for 1 s → the pad returns to neutral (no stuck stick or trigger).
- 5 wrong PINs → pairing locked for 60 s.
- Power actions (sleep, sign out, restart, shut down) need "Allow power controls" turned on in the tray menu.
- Windows blocks injected input on the lock screen and in admin windows unless PC Remote itself runs as administrator (tray menu → "Restart as administrator").

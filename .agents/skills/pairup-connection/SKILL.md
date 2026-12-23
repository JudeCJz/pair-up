---
name: pairup-connection
description: Pair Up - loss-proof input, choosing between Wi-Fi, direct internet link and relay, streams that follow, and the tests for bad networks. Use when changing networking, input packets or the relay.
---

# Pair Up: connection and input

## Input
- `net/InputQueue.kt` (phone) and `desktop/src/ordered.rs` (PC) are two halves of one format, described in PROTOCOL.md. Movement
  is sent as totals, events are numbered and repeated until confirmed.
- Nothing slow on the input thread of either side: PC work goes to `worker.rs`.
- A phone uses the new packets only when PONG has the feature byte; older versions on either side keep working.

## Ways to the PC
- `Connection.kt` picks LAN, DIRECT or RELAY (`route`). `doubtful()` sends on two ways. `moveStreams` closes streams on a dead way
  (they reconnect by themselves) and moves picture and sound back to Wi-Fi after 3 steady seconds. Transfers finish where they are.
- `direct.rs` / `DirectLink.kt`: STUN, swap of addresses through the relay, hole punching. The PC then ignores open packets from
  public addresses: never remove that.
- Bulk data over the relay needs answers and a window (`Flow` = `SendWindow`, keep them the same), or input waits behind it.
  Do not shrink the window when answers get slower: tried for 1.9.0, and on a real line, where the round trip jitters, it fell to
  its minimum (0.2 instead of 1 MB/s) for hardly quicker input. Measure changes over the real relay, not only in a simulation:
  `E2E_MB=6 python tests/e2e.py <exe> <relay> "download, resumed"` against the last release, twice each.

## Verify
- `cargo test`; `tests/input.py <exe>` (loss, outage, relay only, both ways, direct; 30 s); `tests/e2e.py <exe> <relay> [check ...]`;
  `tests/badnet.py <exe> [case ...]` (screen view, 3 min).
- Tests need an exe with debug assertions, use their own ports and never touch the real pointer, keyboard or sound.
- The relay address is private: never write it into the repo, a log or an answer.

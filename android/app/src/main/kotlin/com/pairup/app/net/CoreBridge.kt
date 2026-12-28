package com.pairup.app.net

/**
 * Bridge to the shared Rust `pairup-core` library (QUIC, TLS 1.3 mutual Ed25519 auth,
 * reliable InputQueue, Opus audio, and PLI/NACK datagram video).
 *
 * Loads `libpairup_core.so` when packaged via `core/build-android.ps1`; falls back cleanly
 * when running on a host JVM during unit tests.
 */
object CoreBridge {
  const val PROTOCOL_VERSION = 3
  const val ALPN_V3 = "pairup-v3"

  // Protocol v3 QUIC Unreliable Datagram tags
  const val DG_PING = 0x01
  const val DG_PONG = 0x02
  const val DG_AUDIO_SPEAKER = 0x0A
  const val DG_AUDIO_MIC = 0x0B
  const val DG_VIDEO_FRAG = 0x0C
  const val DG_VIDEO_PLI = 0x0D
  const val DG_INPUT = 0x16
  const val DG_INPUT_ACK = 0x17
  const val DG_GAMEPAD = 0x30
  const val DG_GAMEPAD_OFF = 0x31
  const val DG_RUMBLE = 0x32
  const val DG_SYSTEM = 0x40
  const val DG_UNLOCK = 0x41
  const val DG_UNLOCK_REPLY = 0x42

  val nativeLoaded: Boolean = runCatching {
    System.loadLibrary("pairup_core")
    true
  }.getOrDefault(false)
}

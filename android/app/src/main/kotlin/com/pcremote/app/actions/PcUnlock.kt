package com.pcremote.app.actions

import android.content.Context
import com.pcremote.app.data.SecretStore
import com.pcremote.app.net.OneShot
import com.pcremote.app.net.Proto

/**
 * Types the saved lock-screen PIN / password on the PC (UDP UNLOCK 0x41 -> UNLOCK_REPLY 0x42).
 * OneShot resends the same seq until the PC answers; the PC caches the status per seq, so a
 * resend is never typed twice. No authentication here: callers that need the fingerprint
 * prompt go through [UnlockActivity].
 */
object PcUnlock {
  const val NOT_SET = "Set the PC's PIN or password in Settings, Lock screen"

  /** Blocking. Returns the message to show. */
  fun send(context: Context): String {
    if (!PcLink.paired()) return "Pair with a PC first"
    val secret = SecretStore.load()
      ?: return if (SecretStore.has()) "Couldn't read the saved password. Set it again in Settings." else NOT_SET
    val reply = try {
      // The PC wakes the lock screen, waits ~0.7 s, then types: allow a few seconds.
      OneShot.request(context, Proto.UNLOCK, secret, answer = Proto.UNLOCK_REPLY, timeoutMs = 5000)
    } finally {
      secret.fill(0)
    }
    if (reply == null) {
      // Online but no UNLOCK_REPLY: the PC runs a version without unlock support.
      return if (PcLink.live() != null) "The PC didn't answer. Update PC Remote on the PC." else "Can't reach the PC"
    }
    return message(reply.firstOrNull()?.toInt() ?: 3)
  }

  fun message(status: Int): String = when (status) {
    0 -> "Unlocking…"
    1 -> "PC isn't locked"
    2 -> "Set up lock screen control on the PC first (tray menu)"
    else -> "Couldn't unlock"
  }
}

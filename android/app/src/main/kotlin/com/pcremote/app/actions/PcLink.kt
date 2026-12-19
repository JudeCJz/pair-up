package com.pcremote.app.actions

import android.content.Context
import com.pcremote.app.App
import com.pcremote.app.net.Connection
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.OneShot
import com.pcremote.app.net.Proto
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sends input to the PC the best way available: through the app's live [Connection] when it is
 * online (one socket, the PC's session address stays put), else one [OneShot] per packet that
 * waits for the PC's ACK. Both draw seqs from the shared `Seq`, so mixing them is safe.
 * Every function returns true when sent (live) or acknowledged (OneShot). Blocking.
 */
internal object PcLink {
  /** The live connection if it is online right now. */
  fun live(): Connection? = runCatching { App.instance.conn }.getOrNull()?.takeIf { it.state.value is LinkState.Online }

  fun paired(): Boolean = App.instance.prefs.pc.value?.key != null

  private fun oneShot(context: Context, type: Int, payload: ByteArray): Boolean =
    OneShot.request(context, type, payload) != null

  fun tap(context: Context, vk: Int): Boolean {
    live()?.let { it.tap(vk); return true }
    val p = ByteBuffer.allocate(3).order(ByteOrder.LITTLE_ENDIAN).putShort(vk.toShort()).put(2).array()
    return oneShot(context, Proto.KEY, p)
  }

  fun combo(context: Context, vks: List<Int>): Boolean {
    val list = vks.filter { it in 1..0xFE }.take(8)
    if (list.isEmpty()) return true
    if (list.size == 1) return tap(context, list[0])
    live()?.let { it.combo(list); return true }
    val p = ByteBuffer.allocate(1 + list.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
      put(list.size.toByte()); list.forEach { putShort(it.toShort()) }
    }.array()
    return oneShot(context, Proto.COMBO, p)
  }

  fun text(context: Context, s: String): Boolean {
    if (s.isEmpty()) return true
    live()?.let { it.text(s); return true }
    // Same chunking as Connection.text: each packet well under a typical MTU.
    for (chunk in s.chunked(300)) {
      if (!oneShot(context, Proto.TEXT, chunk.toByteArray(Charsets.UTF_8))) return false
    }
    return true
  }

  fun system(context: Context, action: Int): Boolean {
    live()?.let { it.system(action); return true }
    return oneShot(context, Proto.SYSTEM, byteArrayOf(action.toByte()))
  }
}

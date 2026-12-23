package com.pairup.app.net

import android.content.Context
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * Straight to the PC over the internet, past the relay (the PC's side and the why are in
 * desktop/src/direct.rs). Both ends tell each other through the relay how they look from outside
 * and send at the same time, so both routers let it through. Many networks allow it, some don't:
 * then the relay simply stays in use and this tries again later.
 *
 * [tick] four times a second while the PC is reached over the internet; everything runs on the
 * caller's thread except receiving.
 */
class DirectLink(
  private val context: Context,
  private val sendViaRelay: (ByteArray) -> Unit,
  private val ping: () -> ByteArray?,
  private val onPacket: (ByteArray, Int) -> Unit,
) {
  @Volatile private var socket: DatagramSocket? = null
  /** Where the PC answered from. */
  @Volatile private var target: InetSocketAddress? = null
  @Volatile private var lastRx = 0L
  @Volatile private var mapped: InetSocketAddress? = null
  @Volatile private var own6: InetSocketAddress? = null
  @Volatile private var stunServer: InetSocketAddress? = null
  @Volatile private var id = ByteArray(12)
  private val found = java.util.concurrent.CopyOnWriteArrayList<InetSocketAddress>()
  private var since = 0L
  private var nextTry = 0L
  private var failed = 0
  private var ticks = 0
  private var lastPing = 0L

  /** It works right now. */
  fun alive(now: Long) = target != null && now - lastRx < 1500

  fun send(data: ByteArray) {
    target?.let { to(it, data) }
  }

  private fun to(a: InetSocketAddress, data: ByteArray) {
    runCatching { socket?.send(DatagramPacket(data, data.size, a)) }
  }

  /** Addresses of the PC, from the relay or from the PC itself. */
  fun offered(list: List<InetSocketAddress>) {
    if (socket == null) return
    for (a in list) if (found.size < 8) found.addIfAbsent(a)
  }

  /** Another network, or not needed: start over. [quiet] keeps the pause after failed tries. */
  fun reset(quiet: Boolean = false) {
    if (!quiet) { nextTry = 0; failed = 0 }
    val s = socket ?: return
    socket = null
    target = null
    s.close()
  }

  fun tick(now: Long) {
    if (target != null) {
      val silent = now - lastRx
      if (silent > 6000) {
        reset()
        nextTry = now + 2000
        return
      }
      if (now - lastPing >= (if (silent > 1200) 240 else 980)) {
        lastPing = now
        ping()?.let(::send)
      }
      return
    }
    if (socket == null) {
      if (now < nextTry) return
      since = now
      ticks = 0
      open()
    }
    if (now - since > TRY_MS) {
      failed++
      nextTry = now + (PAUSE_MS shl (failed - 1).coerceAtMost(4)).coerceAtMost(300_000)
      reset(quiet = true)
      return
    }
    if (mapped == null) stunServer?.let { to(it, Stun.request(id)) }
    if (ticks++ % 2 == 0) sendViaRelay(Stun.encode(listOfNotNull(own6, mapped)))
    if (found.isNotEmpty()) ping()?.let { p -> found.forEach { to(it, p) } }
  }

  private fun open() {
    val s = runCatching { DatagramSocket().apply { soTimeout = 1000 } }.getOrNull() ?: return
    found.clear()
    mapped = null
    own6 = null
    java.security.SecureRandom().nextBytes(id)
    socket = s
    Thread({ receive(s) }, "pairup-direct").apply { isDaemon = true }.start()
    Thread({
      own6 = own6(s.localPort)
      stunServer = runCatching { InetAddress.getAllByName(Stun.HOST).firstOrNull { it.address.size == 4 } }.getOrNull()
        ?.let { InetSocketAddress(it, Stun.PORT) }
    }, "pairup-stun").apply { isDaemon = true }.start()
  }

  /** The phone's global IPv6 address, if it has one. Connecting a UDP socket sends nothing. */
  private fun own6(port: Int): InetSocketAddress? = runCatching {
    DatagramSocket().use { t ->
      t.connect(InetSocketAddress(InetAddress.getByName("2606:4700:4700::1111"), 53))
      val a = t.localAddress
      if (a is Inet6Address && a.address[0].toInt() and 0xE0 == 0x20) InetSocketAddress(InetAddress.getByAddress(a.address), port) else null
    }
  }.getOrNull()

  private fun receive(s: DatagramSocket) {
    val buf = ByteArray(2048)
    val p = DatagramPacket(buf, buf.size)
    while (!s.isClosed) {
      try {
        p.length = buf.size
        s.receive(p)
        val from = InetSocketAddress(p.address, p.port)
        if (Stun.isStun(buf, p.length)) {
          Stun.answer(buf, p.length, id)?.let { mapped = it }
          continue
        }
        // Only a PC that proves the shared key counts, not whoever sends something here.
        val sealer = com.pairup.app.App.instance.prefs.pc.value?.key?.let(::Sealer) ?: continue
        val (type, _, _) = Proto.unseal(sealer, buf, p.length) ?: continue
        if (socket !== s) return
        if (type == Proto.PONG) {
          lastRx = SystemClock.elapsedRealtime()
          failed = 0
          if (target == null) target = from
        } else if (target == null) {
          offered(listOf(from))
        }
        onPacket(buf, p.length)
      } catch (_: SocketTimeoutException) {
      } catch (_: Exception) {
        if (s.isClosed) return
      }
    }
  }

  private companion object {
    const val TRY_MS = 5000L
    const val PAUSE_MS = 30_000L
  }
}

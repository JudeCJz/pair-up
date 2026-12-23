package com.pairup.app.net

import android.os.SystemClock
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages the phone's WebSocket connection to the Cloudflare relay when LAN is unreachable.
 * Multiplexes UDP-equivalent PR2 packets (0x00) and virtual TCP streams (0x01 / 0x02).
 */
object RelayClient {
  @Volatile private var ws: WsClient? = null
  @Volatile private var connecting = false
  @Volatile private var targetKey: String = ""
  @Volatile private var udpHandler: ((ByteArray) -> Unit)? = null
  @Volatile private var backoffMs = 0L
  @Volatile private var nextRetryAt = 0L
  @Volatile private var lastRx = 0L
  @Volatile private var lastTry = 0L
  private val connGen = AtomicInteger(0)
  private val nextChan = AtomicInteger(1)
  private val streams = ConcurrentHashMap<Int, RelayStreamChannel>()
  private val udpListeners = CopyOnWriteArrayList<(ByteArray) -> Unit>()

  val isConnected: Boolean get() = ws != null
  val isConnecting: Boolean get() = connecting

  fun resetBackoff() {
    backoffMs = 0L
    nextRetryAt = 0L
  }

  fun addUdpListener(listener: (ByteArray) -> Unit) {
    udpListeners.add(listener)
  }

  fun removeUdpListener(listener: (ByteArray) -> Unit) {
    udpListeners.remove(listener)
  }

  fun ensureConnected(
    relayUrl: String,
    relayId: String,
    onOpen: (() -> Unit)? = null,
    onUdp: ((ByteArray) -> Unit)? = null,
    standby: Boolean = false,
  ) {
    if (onUdp != null) udpHandler = onUdp
    val base = WsClient.normalizeUrl(relayUrl).trimEnd('/')
    val key = "$base/room/$relayId?role=phone"
    if (ws != null && targetKey == key) return
    if (connecting && targetKey == key) return
    val now = SystemClock.elapsedRealtime()
    if (targetKey == key && now < nextRetryAt) return
    // Only kept ready while Wi-Fi works: no reason to knock every few seconds.
    if (standby && targetKey == key && now - lastTry < 30_000) return
    lastTry = now

    val gen = connGen.incrementAndGet()
    targetKey = key
    connecting = true
    try {
      Thread({
        var client: WsClient? = null
        var gotPcData = false
        try {
          ws?.close()
          ws = null
          client = WsClient.connect(key)
          if (connGen.get() != gen || targetKey != key) {
            client.close()
            return@Thread
          }
          lastRx = SystemClock.elapsedRealtime()
          ws = client
          connecting = false
          runCatching { onOpen?.invoke() }
          while (true) {
            val msg = client.readBinary() ?: break
            lastRx = SystemClock.elapsedRealtime()
            if (msg.isEmpty()) continue
            when (msg[0].toInt() and 0xFF) {
              0x00 -> if (msg.size > 1) {
                if (!gotPcData) {
                  gotPcData = true
                  resetBackoff()
                }
                val pkt = msg.copyOfRange(1, msg.size)
                udpHandler?.invoke(pkt)
                for (l in udpListeners) runCatching { l(pkt) }
              }
              0x01 -> if (msg.size > 5) {
                if (!gotPcData) {
                  gotPcData = true
                  resetBackoff()
                }
                val chanId = ByteBuffer.wrap(msg, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
                streams[chanId]?.push(msg.copyOfRange(5, msg.size))
              }
              0x02 -> if (msg.size >= 5) {
                val chanId = ByteBuffer.wrap(msg, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
                streams.remove(chanId)?.closeLocal(byPc = true)
              }
            }
          }
        } catch (_: Exception) {
        } finally {
          if (connGen.get() == gen) {
            connecting = false
            if (ws === client || ws == null) ws = null
            streams.values.forEach { it.closeLocal() }
            streams.clear()
            // Back off if the connection failed or closed (e.g. 1001 "PC offline") without
            // receiving PC traffic, preventing a tight reconnect storm.
            if (targetKey == key && (!gotPcData || client?.lastCloseCode == 1001)) {
              backoffMs = if (backoffMs == 0L) 1000L else (backoffMs * 2).coerceAtMost(6_000L)
              nextRetryAt = SystemClock.elapsedRealtime() + backoffMs
            }
          }
          client?.close()
        }
      }, "pairup-relay").apply { isDaemon = true }.start()
    } catch (e: Throwable) {
      if (connGen.get() == gen) connecting = false
    }
  }

  /**
   * Ends a connection that brought nothing for [ms], so the next use makes a new one. Only call it
   * when an answer was due: an idle connection is silent too.
   */
  fun dropIfSilent(ms: Long) {
    val c = ws ?: return
    if (SystemClock.elapsedRealtime() - lastRx > ms) c.close() // the reading thread cleans up
  }

  /** The network it ran over is gone: don't wait for a timeout. */
  fun networkLost() {
    resetBackoff()
    lastTry = 0L
    ws?.close()
  }

  /** Connects if needed and waits for it. Not on the main thread. */
  fun await(relayUrl: String, relayId: String, timeoutMs: Long): Boolean {
    val end = SystemClock.elapsedRealtime() + timeoutMs
    while (!isConnected) {
      if (SystemClock.elapsedRealtime() > end) return false
      ensureConnected(relayUrl, relayId)
      Thread.sleep(100)
    }
    return true
  }

  fun disconnect() {
    connGen.incrementAndGet()
    targetKey = ""
    connecting = false
    resetBackoff()
    ws?.close()
    ws = null
    streams.values.forEach { it.closeLocal() }
    streams.clear()
  }

  fun sendUdp(data: ByteArray) {
    val c = ws ?: return
    val out = ByteArray(1 + data.size)
    out[0] = 0x00
    System.arraycopy(data, 0, out, 1, data.size)
    runCatching { c.sendBinary(out) }
  }

  fun openStream(hello: ByteArray): RelayStreamChannel {
    val c = ws ?: throw IOException("Relay not connected")
    val chanId = nextChan.getAndIncrement()
    val ch = RelayStreamChannel(chanId, c) { streams.remove(chanId) }
    streams[chanId] = ch
    ch.sendRaw(hello)
    return ch
  }
}

class RelayStreamChannel(
  private val chanId: Int,
  private val ws: WsClient,
  private val onRemove: () -> Unit,
) : StreamChannel {
  private val queue = LinkedBlockingQueue<ByteArray>()
  private var curBuf: ByteArray = ByteArray(0)
  private var curPos: Int = 0
  @Volatile private var closed = false
  @Volatile private var endedByPc = false
  @Volatile private var timeoutMs = 0

  fun push(frame: ByteArray) {
    if (!closed && frame.isNotEmpty()) queue.offer(frame)
  }

  /** [byPc]: the PC finished the stream (like the end of a TCP stream); else the link broke. */
  fun closeLocal(byPc: Boolean = false) {
    endedByPc = byPc
    closed = true
    queue.offer(ByteArray(0))
  }

  fun sendRaw(data: ByteArray) {
    if (closed) throw IOException("relay stream closed")
    val out = ByteArray(5 + data.size)
    out[0] = 0x01
    ByteBuffer.wrap(out, 1, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(chanId)
    System.arraycopy(data, 0, out, 5, data.size)
    ws.sendBinary(out)
  }

  override fun sendFrame(sealed: ByteArray) {
    sendRaw(sealed)
  }

  override fun recvFrame(): ByteArray {
    val item = if (timeoutMs > 0) {
      queue.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS) ?: throw java.net.SocketTimeoutException("timeout")
    } else {
      queue.take()
    }
    if (item.isEmpty() && closed) {
      queue.offer(item) // every later read ends the same way
      throw if (endedByPc) java.io.EOFException("closed by the PC") else IOException("relay stream closed")
    }
    return item
  }

  override fun setReadTimeout(ms: Int) {
    timeoutMs = ms
  }

  override fun close() {
    if (closed) return
    closed = true
    onRemove()
    queue.offer(ByteArray(0))
    val out = ByteArray(5)
    out[0] = 0x02
    ByteBuffer.wrap(out, 1, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(chanId)
    runCatching { ws.sendBinary(out) }
  }
}

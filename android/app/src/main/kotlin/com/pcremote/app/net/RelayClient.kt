package com.pcremote.app.net

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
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
  private val nextChan = AtomicInteger(1)
  private val streams = ConcurrentHashMap<Int, RelayStreamChannel>()

  val isConnected: Boolean get() = ws != null

  fun ensureConnected(relayUrl: String, relayId: String, onUdp: (ByteArray) -> Unit) {
    udpHandler = onUdp
    val key = "${relayUrl.trimEnd('/')}/room/$relayId?role=phone"
    if (ws != null && targetKey == key) return
    if (connecting && targetKey == key) return
    targetKey = key
    connecting = true
    Thread({
      try {
        ws?.close()
        ws = null
        val client = WsClient.connect(key)
        ws = client
        connecting = false
        while (true) {
          val msg = client.readBinary() ?: break
          if (msg.isEmpty()) continue
          when (msg[0].toInt() and 0xFF) {
            0x00 -> if (msg.size > 1) udpHandler?.invoke(msg.copyOfRange(1, msg.size))
            0x01 -> if (msg.size > 5) {
              val chanId = ByteBuffer.wrap(msg, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
              streams[chanId]?.push(msg.copyOfRange(5, msg.size))
            }
            0x02 -> if (msg.size >= 5) {
              val chanId = ByteBuffer.wrap(msg, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
              streams.remove(chanId)?.closeLocal()
            }
          }
        }
      } catch (_: Exception) {
      } finally {
        connecting = false
        ws = null
        streams.values.forEach { it.closeLocal() }
        streams.clear()
      }
    }, "pcremote-relay").apply { isDaemon = true }.start()
  }

  fun disconnect() {
    targetKey = ""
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
  @Volatile private var closed = false
  @Volatile private var timeoutMs = 0

  fun push(frame: ByteArray) {
    if (!closed) queue.offer(frame)
  }

  fun closeLocal() {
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

  override fun sendFrame(sealed: ByteArray) = sendRaw(sealed)

  override fun recvFrame(): ByteArray {
    val item = if (timeoutMs > 0) {
      queue.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS) ?: throw IOException("timeout")
    } else {
      queue.take()
    }
    if (item.isEmpty() && closed) throw IOException("relay stream closed")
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

package com.pcremote.app.tasks

import android.content.Context
import com.pcremote.app.net.SecureSocket
import com.pcremote.app.net.Streams
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * v1.4.26: one encrypted request/reply stream of [kind] kept open while a screen is visible (the
 * window switcher, the volume mixer). Blocking: call from Dispatchers.IO. A broken stream is
 * dropped and the next call opens a fresh one; a PC that stops answering is cut off after 8 s.
 */
class RequestClient(context: Context, private val kind: Int) : Closeable {
  /** The PC closed the stream at once: its PC Remote is older than this feature. */
  class PcTooOld : IOException("Update PC Remote on the PC to use this")

  private val appContext = context.applicationContext
  private val lock = Any()
  @Volatile private var socket: SecureSocket? = null
  @Volatile private var closed = false
  private var everAnswered = false
  private val watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "pcremote-req-wd").apply { isDaemon = true } }

  fun <T> call(request: ByteArray, parse: (ByteArray) -> T): T = synchronized(lock) {
    if (closed) throw IOException("closed")
    val s = socket ?: Streams.open(appContext, kind).also { socket = it }
    val timer = watchdog.schedule({ runCatching { s.close() } }, 8, TimeUnit.SECONDS)
    try {
      s.send(request)
      val reply = s.recv()
      everAnswered = true
      parse(reply)
    } catch (e: IOException) {
      drop(s)
      if (e is EOFException && !everAnswered) throw PcTooOld()
      throw e
    } catch (e: RuntimeException) {
      drop(s) // malformed reply: start over on a fresh stream
      throw IOException("Bad answer from the PC", e)
    } finally {
      timer.cancel(false)
    }
  }

  /** True when the reply is the 1-byte "ok" ([0]). */
  fun ok(request: ByteArray): Boolean = call(request) { it.firstOrNull()?.toInt() == 0 }

  private fun drop(s: SecureSocket) {
    runCatching { s.close() }
    if (socket === s) socket = null
  }

  /** Closes the stream (the screen went away). A later call reopens it. */
  fun disconnect() {
    val s = socket
    socket = null
    if (s != null) runCatching { watchdog.execute { runCatching { s.close() } } }.onFailure { runCatching { s.close() } }
  }

  override fun close() {
    closed = true
    disconnect()
    watchdog.shutdown()
  }

  companion object {
    /** Reads a u16-length UTF-8 string. */
    fun str(bb: ByteBuffer, r: ByteArray): String {
      val len = bb.short.toInt() and 0xFFFF
      if (len > bb.remaining()) throw BufferUnderflowException()
      val s = String(r, bb.position(), len, Charsets.UTF_8)
      bb.position(bb.position() + len)
      return s
    }
  }
}

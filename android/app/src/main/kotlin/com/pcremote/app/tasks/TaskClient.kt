package com.pcremote.app.tasks

import android.content.Context
import com.pcremote.app.net.Proto
import com.pcremote.app.net.SecureSocket
import com.pcremote.app.net.Streams
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One PC process from the task list (stream kind 11). */
data class PcTask(
  val pid: Int,
  /** Share of the whole machine x10: 125 = 12.5 %. */
  val cpuTenths: Int,
  val memMb: Long,
  /** Has a visible top-level window (an "app" in Windows Task Manager terms). */
  val app: Boolean,
  val name: String,
  val title: String,
)

enum class EndResult { OK, FAILED, CONTROLS_OFF }

/**
 * Task manager link to the PC. Keeps ONE encrypted stream open while the screen is visible and
 * sends a request per call (list / end task). Calls are blocking: use Dispatchers.IO.
 * A broken stream is dropped and the next call opens a fresh one.
 */
class TaskClient(context: Context) : Closeable {
  class ControlsOff : IOException("Turn on 'Allow power controls' in the PC tray menu")
  /** The PC closed the stream at once: it runs a PC Remote older than 1.4. */
  class PcTooOld : IOException("Update PC Remote on the PC to use the task manager")

  private val appContext = context.applicationContext
  private val lock = Any()
  @Volatile private var socket: SecureSocket? = null
  @Volatile private var closed = false
  private var everAnswered = false
  // Closes a stream whose PC stopped answering, so a call can never hang (sockets have no read timeout).
  private val watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "pcremote-tasks-wd").apply { isDaemon = true } }

  /** Full process list, sorted by CPU (PC order). */
  fun list(): List<PcTask> = call(byteArrayOf(0)) { r -> parseList(r) }

  /** Ends process [pid] on the PC. */
  fun end(pid: Int): EndResult {
    val req = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put(1).putInt(pid).array()
    return call(req) { r ->
      when (r.firstOrNull()?.toInt()?.and(0xFF)) {
        0 -> EndResult.OK
        0xFF -> EndResult.CONTROLS_OFF
        else -> EndResult.FAILED
      }
    }
  }

  private fun <T> call(request: ByteArray, parse: (ByteArray) -> T): T = synchronized(lock) {
    if (closed) throw IOException("closed")
    val s = socket ?: Streams.open(appContext, Proto.STREAM_TASKS).also { socket = it }
    val timer = watchdog.schedule({ runCatching { s.close() } }, 8, TimeUnit.SECONDS)
    try {
      s.send(request)
      val reply = s.recv()
      everAnswered = true
      parse(reply)
    } catch (e: IOException) {
      if (e is ControlsOff) throw e // a valid answer: the stream stays usable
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

  private fun drop(s: SecureSocket) {
    runCatching { s.close() }
    if (socket === s) socket = null
  }

  /** Closes the stream (the screen went away). Safe from any thread; a later call reopens it. */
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

  private fun parseList(r: ByteArray): List<PcTask> {
    if (r.isEmpty()) throw IOException("Empty answer from the PC")
    val status = r[0].toInt() and 0xFF
    if (status == 0xFF) throw ControlsOff()
    if (status != 0) throw IOException("The PC couldn't list its tasks")
    val bb = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN)
    bb.position(1)
    try {
      val n = bb.short.toInt() and 0xFFFF
      val out = ArrayList<PcTask>(n)
      repeat(n) {
        val pid = bb.int
        val cpu = bb.short.toInt() and 0xFFFF
        val mem = bb.int.toLong() and 0xFFFFFFFFL
        val app = bb.get().toInt() != 0
        val name = str(bb, r)
        val title = str(bb, r)
        out += PcTask(pid, cpu, mem, app, name.ifBlank { "PID $pid" }, title)
      }
      return out
    } catch (e: BufferUnderflowException) {
      throw IOException("Cut-off task list", e)
    }
  }

  private fun str(bb: ByteBuffer, r: ByteArray): String {
    val len = bb.short.toInt() and 0xFFFF
    if (len > bb.remaining()) throw BufferUnderflowException()
    val s = String(r, bb.position(), len, Charsets.UTF_8)
    bb.position(bb.position() + len)
    return s
  }
}

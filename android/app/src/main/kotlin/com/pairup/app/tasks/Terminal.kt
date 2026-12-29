package com.pairup.app.tasks

import android.content.Context
import com.pairup.app.net.Proto
import com.pairup.app.net.SecureSocket
import com.pairup.app.net.Streams
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import kotlinx.coroutines.flow.MutableStateFlow

/** A shell running on the PC. [last] = its last line of text, [onPc] = also open in a window there. */
data class TermSession(val id: Int, val shell: Int, val onPc: Boolean, val minutes: Int, val last: String)

/** A running terminal window on the PC that can be attached (snatched) via op 15/16. */
data class PcTerminal(val pid: Int, val kind: Int, val title: String)

/**
 * The phone's view of the PC's shells (stream kind 29). The shells live on the PC: leaving the
 * page, locking the phone or losing the link only closes this view, and [resume] opens the same
 * shell again with everything it printed meanwhile. They end with [end], `exit`, or Pair Up.
 */
object Terminal {
  enum class State { OFF, CONNECTING, RUNNING }

  val state = MutableStateFlow(State.OFF)
  /** Why nothing is shown, for the page. */
  val note = MutableStateFlow<String?>(null)
  /** Goes up when the screen changed. */
  val version = MutableStateFlow(0)
  val sessions = MutableStateFlow<List<TermSession>>(emptyList())
  /** The session shown (or shown last, to come back to). 0 = none. */
  val current = MutableStateFlow(0)

  private val lock = Any()
  private var screen = TermScreen(48, 30)
  @Volatile private var view: View? = null
  @Volatile private var size = 48 to 30

  private class View(val out: LinkedBlockingQueue<ByteArray> = LinkedBlockingQueue()) {
    @Volatile var socket: SecureSocket? = null
    @Volatile var gone = false
  }

  fun <T> read(f: (TermScreen) -> T): T = synchronized(lock) { f(screen) }

  /** Opens session [id], or a new one with [shell]. Keeps trying while the link is down. */
  /** Sessions the user just closed: gone from the tabs while the Undo bar waits, ended for real after it. */
  val hidden = kotlinx.coroutines.flow.MutableStateFlow<Set<Int>>(emptySet())

  fun open(context: Context, id: Int, shell: Int = 0) {
    detach()
    val v = View()
    view = v
    note.value = null
    if (id != current.value) {
      synchronized(lock) { screen = TermScreen(size.first, size.second) }
      version.value++
    }
    if (id != 0) current.value = id
    state.value = State.CONNECTING
    val c = context.applicationContext
    Thread({ run(c, v, id, shell) }, "pairup-term").apply { isDaemon = true }.start()
  }

  /** Attaches to an existing running terminal on the PC by [pid] (op 16). */
  fun snatchPcTerminal(context: Context, pid: Int, cols: Int = size.first, rows: Int = size.second) {
    detach()
    current.value = 0
    size = cols to rows
    val v = View()
    view = v
    note.value = null
    synchronized(lock) { screen = TermScreen(size.first, size.second) }
    version.value++
    state.value = State.CONNECTING
    val c = context.applicationContext
    Thread({ run(c, v, 0, 0, snatchPid = pid) }, "pairup-term").apply { isDaemon = true }.start()
  }

  /** Closes the view; the shell goes on. */
  fun detach() {
    val v = view ?: return
    view = null
    v.gone = true
    v.out.offer(ByteArray(0))
    Thread({ runCatching { v.socket?.close() } }, "pairup-term-close").start()
    state.value = State.OFF
  }

  fun send(text: String) {
    if (text.isNotEmpty()) view?.out?.offer(byteArrayOf(1) + text.toByteArray(Charsets.UTF_8))
  }

  /** This phone's text area. The PC answers with the size it set, which then applies. */
  fun resize(cols: Int, rows: Int) {
    if (size == cols to rows) return
    size = cols to rows
    view?.out?.offer(le(5).put(2).putShort(cols.toShort()).putShort(rows.toShort()).array())
  }

  private fun run(context: Context, v: View, wanted: Int, shell: Int, snatchPid: Int = 0) {
    var id = wanted
    var tries = 0
    while (!v.gone) {
      var answered = false
      try {
        val s = Streams.open(context, Proto.STREAM_TERM)
        v.socket = s
        if (v.gone) { s.close(); return }
        s.setReadTimeout(15_000)
        val (c, r) = size
        s.send(
          when {
            id != 0 -> le(9).put(12).putInt(id).putShort(c.toShort()).putShort(r.toShort()).array()
            snatchPid != 0 -> le(9).put(16).putInt(snatchPid).putShort(c.toShort()).putShort(r.toShort()).array()
            else -> le(6).put(11).put(shell.toByte()).putShort(c.toShort()).putShort(r.toShort()).array()
          },
        )
        val f = s.recv()
        answered = true
        when {
          f.isEmpty() || f[0].toInt() == -1 ->
            return off(v, "Turned off on the PC. In its tray menu: Settings, \"Allow files, commands and terminal\".")
          f[0].toInt() != 0 -> {
            current.compareAndSet(id, 0)
            return off(v, String(f, 1, f.size - 1, Charsets.UTF_8).ifEmpty { "The PC couldn't open it" })
          }
          f.size < 5 -> return off(v, "Update Pair Up on the PC to 1.6 to use the terminal")
        }
        id = ByteBuffer.wrap(f, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (v.gone) return
        current.value = id
        tries = 0
        if (attached(v, s)) {
          current.compareAndSet(id, 0)
          sessions.value = sessions.value.filterNot { it.id == id }
          return off(v, "The shell ended")
        }
      } catch (_: Streams.NotPaired) {
        return off(v, "Pair with a PC first")
      } catch (_: EOFException) {
        if (!answered && id == 0) return off(v, "Update Pair Up on the PC to 1.6 to use the terminal")
      } catch (_: Exception) {
      } finally {
        runCatching { v.socket?.close() }
      }
      if (v.gone) return
      // The link broke, the shell didn't: go back to it. A new one that never answered may exist
      // already, so that isn't repeated blindly.
      if (id == 0) return off(v, "Can't reach the PC")
      state.value = State.CONNECTING
      tries++
      if (tries > 30) return off(v, "Can't reach the PC. Your terminal is still open there.")
      runCatching { Thread.sleep(minOf(500L * tries, 4000L)) }
    }
  }

  /** Shows one connection. True = the shell ended, false / exception = only the connection did. */
  private fun attached(v: View, s: SecureSocket): Boolean {
    s.setReadTimeout(0)
    // Everything is sent again from the start, so begin with an empty screen, and show it only
    // once the old output is through (no flicker). Questions in old output aren't answered again.
    var fresh: TermScreen? = TermScreen(size.first, size.second)
    v.out.clear()
    val (c, r) = size
    v.out.offer(le(5).put(2).putShort(c.toShort()).putShort(r.toShort()).array())
    Thread({
      try {
        while (true) {
          val m = v.out.take()
          if (v.gone || v.socket !== s) break
          s.send(m)
        }
      } catch (_: Exception) {
      }
    }, "pairup-term-tx").apply { isDaemon = true }.start()
    while (!v.gone) {
      val f = s.recv()
      if (f.isEmpty()) continue
      if (view !== v) return false
      when (f[0].toInt()) {
        1 -> {
          val text = String(f, 1, f.size - 1, Charsets.UTF_8)
          val replay = fresh
          if (replay != null) replay.feed(text)
          else {
            val reply = synchronized(lock) { screen.feed(text); screen.replies.toString().also { screen.replies.clear() } }
            send(reply)
            version.value++
          }
        }
        3 -> if (f.size >= 5) {
          val bb = ByteBuffer.wrap(f, 1, 4).order(ByteOrder.LITTLE_ENDIAN)
          val cols = (bb.short.toInt() and 0xFFFF).coerceIn(2, 1000)
          val rows = (bb.short.toInt() and 0xFFFF).coerceIn(2, 1000)
          fresh?.resize(cols, rows) ?: synchronized(lock) { screen.resize(cols, rows) }
          version.value++
        }
        4 -> {
          fresh?.let { n -> n.replies.clear(); synchronized(lock) { screen = n } }
          fresh = null
          state.value = State.RUNNING
          version.value++
        }
        2 -> return true
      }
    }
    return false
  }

  private fun off(v: View, why: String) {
    if (view !== v) return
    view = null
    v.gone = true
    v.out.offer(ByteArray(0))
    note.value = why
    state.value = State.OFF
  }

  // ---- managing sessions: short blocking calls, off the main thread ----

  /** Updates [sessions]. False when the PC can't be reached or is too old. */
  fun refresh(context: Context): Boolean = try {
    ask(context, byteArrayOf(10)) { r ->
      if (r.size < 2 || r[0].toInt() != 0) return@ask false
      val bb = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN)
      bb.position(2)
      sessions.value = List(r[1].toInt() and 0xFF) {
        TermSession(bb.int, bb.get().toInt(), bb.get().toInt() != 0, bb.int, RequestClient.str(bb, r))
      }
      true
    }
  } catch (_: Exception) {
    false
  }

  fun end(context: Context, id: Int): Boolean = command(context, 13, id).also { refresh(context) }

  fun showOnPc(context: Context, id: Int): Boolean = command(context, 14, id).also { refresh(context) }

  /** Lists running terminal processes on the PC (op 15). */
  fun listPcTerminals(context: Context): List<PcTerminal> =
    ask(context, byteArrayOf(15)) { r ->
      if (r.isEmpty()) throw IOException("Couldn't list PC terminals")
      if (r[0].toInt() == -1) throw IOException("Terminal is turned off in Pair Up on this PC")
      if (r[0].toInt() != 0) throw IOException("Couldn't list PC terminals")
      if (r.size < 2) return@ask emptyList()
      val bb = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN)
      bb.position(2)
      val count = r[1].toInt() and 0xFF
      List(count) {
        val pid = bb.int
        val kind = bb.get().toInt() and 0xFF
        val title = RequestClient.str(bb, r)
        PcTerminal(pid, kind, title)
      }
    }

  private fun command(context: Context, op: Int, id: Int): Boolean =
    runCatching { ask(context, le(5).put(op.toByte()).putInt(id).array()) { it.firstOrNull()?.toInt() == 0 } }.getOrDefault(false)

  private fun <T> ask(context: Context, req: ByteArray, parse: (ByteArray) -> T): T =
    Streams.open(context, Proto.STREAM_TERM).use { s ->
      s.setReadTimeout(12_000)
      s.send(req)
      val r = s.recv()
      if (r.isEmpty()) throw IOException("no answer")
      parse(r)
    }

  private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
}

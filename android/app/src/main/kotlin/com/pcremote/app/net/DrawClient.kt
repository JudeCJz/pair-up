package com.pcremote.app.net

import android.content.Context
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Drawing over the PC screen (TCP stream kind 13, [Proto.STREAM_DRAW]). Everything the UI calls
 * returns at once: ops go into a small queue and ONE background thread sends them.
 *
 * Wire format (little-endian; x, y are u16 0..65535 over the PC's primary monitor):
 * - PC -> phone, first frame: `[1]` ready, `[0]` can't draw (then the stream closes).
 * - phone -> PC: `[1, color u32 ARGB, width u16, x u16, y u16]` start a stroke (width in 1/1000 of
 *   the screen height), `[2, n u8, n x (x u16, y u16)]` more points (n <= 64), `[3]` end the
 *   stroke, `[4]` undo the last stroke, `[5]` clear all, `[6]` keepalive (sent after 10 s without
 *   any other frame; the PC drops the stream and the drawings after 45 s of silence).
 *
 * The stream is opened lazily on the first stroke and kept open until [close] (the PC then
 * removes the drawings). The sender keeps a copy of what the PC should be showing; if the stream
 * breaks it reconnects once and replays that copy, so the PC ends up with the same strokes the
 * phone shows. If that fails too, it tries again at the next stroke.
 */
class DrawClient(
  private val context: Context,
  /** Short user-facing messages ("The PC can't show drawings"); called on the sender thread. */
  private val onMessage: (String) -> Unit,
) {
  private sealed interface Op {
    class Start(val color: Int, val width: Int, val x: Int, val y: Int) : Op
    class Pt(val x: Int, val y: Int) : Op
    object End : Op
    object Undo : Op
    object Clear : Op
  }

  /** One stroke as the PC should have it. Only touched on the sender thread. */
  private class Rec(val color: Int, val width: Int) {
    val xs = ArrayList<Int>()
    val ys = ArrayList<Int>()
  }

  private val lock = ReentrantLock()
  private val wake = lock.newCondition()
  private val ops = ArrayDeque<Op>()
  private var queuedPoints = 0
  private var closed = false
  private var thread: Thread? = null

  // Sender thread state.
  @Volatile private var socket: SecureSocket? = null
  private val done = ArrayList<Rec>()
  private var cur: Rec? = null
  private var refused = false
  private var broken = false
  private var lastSent = 0L

  fun start(color: Int, width: Int, x: Int, y: Int) = push(Op.Start(color, width.coerceIn(1, 1000), x.u16(), y.u16()))
  fun point(x: Int, y: Int) = push(Op.Pt(x.u16(), y.u16()))
  fun end() = push(Op.End)
  fun undo() = push(Op.Undo)
  fun clear() = push(Op.Clear)

  /** Ends the stream (the PC removes the drawings). The client can't be used afterwards. */
  fun close() {
    lock.withLock {
      closed = true
      ops.clear()
      wake.signalAll()
    }
    runCatching { socket?.close() }
  }

  private fun push(op: Op) {
    lock.withLock {
      if (closed) return
      if (op is Op.Pt) {
        if (queuedPoints >= MAX_QUEUED_POINTS) {
          // The sender is behind (slow link, reconnecting): keep the newest point instead of growing.
          if (ops.lastOrNull() is Op.Pt) ops.removeLast() else return
          queuedPoints--
        }
        queuedPoints++
      }
      ops.addLast(op)
      if (thread == null) {
        thread = Thread(::loop, "pcremote-draw").apply { isDaemon = true; start() }
      }
      wake.signalAll()
    }
  }

  private fun loop() {
    try {
      while (true) {
        val batch = ArrayList<Op>()
        lock.withLock {
          if (!closed && ops.isEmpty()) {
            val idle = if (socket != null) (KEEPALIVE_MS - (now() - lastSent)).coerceAtLeast(1) else 0L
            if (idle > 0) wake.await(idle, TimeUnit.MILLISECONDS) else wake.await()
          }
          if (closed) return
          batch.addAll(ops)
          ops.clear()
          queuedPoints = 0
        }
        if (batch.isEmpty()) {
          keepalive()
          continue
        }
        process(batch)
      }
    } catch (_: InterruptedException) {
    } finally {
      runCatching { socket?.close() }
      socket = null
    }
  }

  private fun keepalive() {
    val s = socket ?: return
    if (now() - lastSent < KEEPALIVE_MS) return
    try {
      s.send(byteArrayOf(6))
      lastSent = now()
    } catch (_: Exception) {
      dropSocket(s)
      // Nothing is lost: the next stroke reconnects and replays.
    }
  }

  /** Applies [batch] to the copy of the PC's drawing and sends it as frames. */
  private fun process(batch: List<Op>) {
    var hasStart = false
    val frames = ArrayList<ByteArray>()
    val pts = ArrayList<Int>() // pending x, y pairs, flushed as [2] frames
    fun flushPts() {
      var i = 0
      while (i < pts.size) {
        val n = minOf(64, (pts.size - i) / 2)
        val f = le(2 + n * 4).put(2).put(n.toByte())
        repeat(n) { f.putShort(pts[i].toShort()).putShort(pts[i + 1].toShort()); i += 2 }
        frames.add(f.array())
      }
      pts.clear()
    }
    for (op in batch) {
      when (op) {
        is Op.Start -> {
          flushPts()
          cur?.let { done.add(it); frames.add(byteArrayOf(3)) } // a missing End: finish the old one
          cur = Rec(op.color, op.width).also { it.xs.add(op.x); it.ys.add(op.y) }
          frames.add(startFrame(op.color, op.width, op.x, op.y))
          hasStart = true
        }
        is Op.Pt -> {
          val c = cur ?: continue
          c.xs.add(op.x); c.ys.add(op.y)
          pts.add(op.x); pts.add(op.y)
        }
        Op.End -> {
          flushPts()
          cur?.let { done.add(it); frames.add(byteArrayOf(3)) }
          cur = null
        }
        Op.Undo -> {
          flushPts()
          if (cur != null) {
            // Undo while drawing: end the stroke on the PC and take that one back.
            cur = null
            frames.add(byteArrayOf(3)); frames.add(byteArrayOf(4))
          } else if (done.isNotEmpty()) {
            done.removeAt(done.size - 1)
            frames.add(byteArrayOf(4))
          }
        }
        Op.Clear -> {
          flushPts()
          if (cur != null) frames.add(byteArrayOf(3))
          cur = null
          done.clear()
          frames.add(byteArrayOf(5))
        }
      }
    }
    flushPts()
    if (refused || frames.isEmpty()) return
    val s = socket
    if (s == null) {
      // Not connected: only worth opening for a new stroke, or to bring back strokes after a drop.
      if (broken && !hasStart) return
      if (done.isEmpty() && cur == null && !hasStart) return
      connectAndReplay()
      return
    }
    try {
      for (f in frames) s.send(f)
      lastSent = now()
    } catch (_: Exception) {
      dropSocket(s)
      connectAndReplay() // reconnect once; the replay already includes this batch
    }
  }

  /** Opens the stream, waits for ready, then sends everything the PC should show. Tries twice. */
  private fun connectAndReplay() {
    var lastError: Exception? = null
    for (attempt in 0 until 2) {
      if (isClosed()) return
      try {
        val s = open() ?: return // refused
        replay(s)
        broken = false
        return
      } catch (e: Exception) {
        lastError = e
        socket?.let { dropSocket(it) }
      }
    }
    broken = true
    if (!isClosed()) onMessage(if (lastError is Streams.NotPaired) "Pair with a PC first" else "Drawing isn't reaching the PC")
  }

  /** Null if the PC said it can't draw. */
  private fun open(): SecureSocket? {
    val s = Streams.open(context, Proto.STREAM_DRAW)
    socket = s
    if (isClosed()) { s.close(); socket = null; throw IOException("closed") }
    // SecureSocket has no read timeout: close it from a watchdog if the PC never answers.
    val watchdog = Thread({
      try { Thread.sleep(READY_TIMEOUT_MS); s.close() } catch (_: InterruptedException) {}
    }, "pcremote-draw-wd").apply { isDaemon = true; start() }
    val first = try { s.recv() } finally { watchdog.interrupt() }
    if (first.size == 1 && first[0].toInt() == 1) {
      // Watch for the PC closing the stream (45 s silence, PC Remote quit), so the next stroke
      // reconnects at once instead of losing a frame into a dead socket.
      Thread({
        try { while (true) s.recv() } catch (_: Exception) {}
        dropSocket(s)
      }, "pcremote-draw-rd").apply { isDaemon = true; start() }
      lastSent = now()
      return s
    }
    s.close()
    socket = null
    refused = true
    onMessage("The PC can't show drawings")
    return null
  }

  private fun replay(s: SecureSocket) {
    fun send(r: Rec, finished: Boolean) {
      s.send(startFrame(r.color, r.width, r.xs[0], r.ys[0]))
      var i = 1
      while (i < r.xs.size) {
        val n = minOf(64, r.xs.size - i)
        val f = le(2 + n * 4).put(2).put(n.toByte())
        repeat(n) { f.putShort(r.xs[i].toShort()).putShort(r.ys[i].toShort()); i++ }
        s.send(f.array())
      }
      if (finished) s.send(byteArrayOf(3))
    }
    for (r in done) send(r, true)
    cur?.let { send(it, false) }
    lastSent = now()
  }

  private fun dropSocket(s: SecureSocket) {
    runCatching { s.close() }
    if (socket === s) socket = null
  }

  private fun isClosed() = lock.withLock { closed }

  private fun startFrame(color: Int, width: Int, x: Int, y: Int) =
    le(11).put(1).putInt(color).putShort(width.toShort()).putShort(x.toShort()).putShort(y.toShort()).array()

  private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
  private fun now() = android.os.SystemClock.uptimeMillis()
  private fun Int.u16() = coerceIn(0, 65535)

  private companion object {
    const val MAX_QUEUED_POINTS = 4096
    const val KEEPALIVE_MS = 10_000L
    const val READY_TIMEOUT_MS = 5_000L
  }
}

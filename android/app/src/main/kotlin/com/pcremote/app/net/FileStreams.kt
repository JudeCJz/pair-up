package com.pcremote.app.net

import android.content.Context
import android.os.SystemClock
import java.io.EOFException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Lets a running transfer be cancelled from another thread, also while it waits on the network. */
class TransferControl {
  @Volatile var cancelled = false
    private set
  @Volatile private var socket: SecureSocket? = null
  @Volatile private var uploading = false

  /** The stream in use now, so [cancel] can reach it. */
  fun use(s: SecureSocket, upload: Boolean = false) {
    uploading = upload
    socket = s
    if (cancelled) {
      s.close()
      throw Streams.Stopped("cancelled")
    }
  }

  fun cancel() {
    cancelled = true
    val s = socket ?: return
    // Off the caller's thread: writing to a network that is stuck can block.
    Thread({
      if (uploading) {
        runCatching { s.send(ByteArray(0)) } // the PC throws its part away
        Thread.sleep(300)
      }
      s.close()
    }, "pcremote-cancel").start()
  }

  fun check() {
    if (cancelled) throw Streams.Stopped("cancelled")
  }
}

/** Saving or reading on the phone went wrong: trying the network again wouldn't help. */
class PhoneFileError(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Downloads and uploads that go on where they stopped after a lost connection (stream kinds 32 to 34). */
object FileStreams {
  private val ACK = byteArrayOf(2)
  /** Nothing for this long means the connection is gone. */
  private const val SILENCE_MS = 20_000
  /** Without any progress for this long the transfer fails. */
  private const val GIVE_UP_MS = 15 * 60_000L

  /** The connection (not the file, the PC's answer or the user) stopped it. */
  fun isNetwork(e: Throwable) = e is IOException && e !is Streams.NotPaired && e !is Streams.BrowsingOff &&
    e !is Streams.CantOpen && e !is Streams.PcError && e !is Streams.PcTooOld && e !is Streams.Stopped && e !is PhoneFileError

  /**
   * Repeats [attempt] through lost connections, until it is done, cancelled, fails for another
   * reason, or [progress] stands still for [GIVE_UP_MS]. [onWaiting] = no connection right now.
   */
  private fun <T> keepTrying(ctl: TransferControl, progress: () -> Long, onWaiting: () -> Unit, attempt: () -> T): T {
    var last = progress()
    var since = SystemClock.elapsedRealtime()
    var fails = 0
    while (true) {
      ctl.check()
      try {
        return attempt()
      } catch (e: Exception) {
        ctl.check()
        if (!isNetwork(e)) throw e
        val now = SystemClock.elapsedRealtime()
        if (progress() != last) {
          last = progress(); since = now; fails = 0
        }
        if (now - since > GIVE_UP_MS) throw e
        onWaiting()
        RelayClient.dropIfSilent(10_000)
        var pause = (500L shl fails.coerceAtMost(4)).coerceAtMost(5000L)
        fails++
        while (pause > 0) {
          ctl.check()
          Thread.sleep(100)
          pause -= 100
        }
      }
    }
  }

  /**
   * Downloads the PC file [path] into [out] (positioned at 0). [onHead] gets the size and may throw
   * to refuse it, [onProgress] (bytes so far, size).
   */
  fun download(
    context: Context,
    path: String,
    out: FileOutputStream,
    ctl: TransferControl,
    onHead: (Long) -> Unit = {},
    onWaiting: () -> Unit = {},
    onProgress: (Long, Long) -> Unit,
  ) {
    var got = 0L
    var size = 0L
    var modified = 0L
    var oldPc = false
    fun <T> onPhone(block: () -> T): T = try { block() } catch (e: IOException) { throw PhoneFileError("The phone couldn't save it: ${e.message}", e) }
    fun restart(at: Long) = onPhone {
      out.channel.truncate(at)
      out.channel.position(at)
      got = at
    }
    keepTrying(ctl, { got }, onWaiting) {
      if (oldPc) {
        restart(0)
        Streams.download(context, path, write = { c -> ctl.check(); onPhone { out.write(c) }; got += c.size; onProgress(got, size) }, onSize = { size = it; onHead(it) }, readTimeoutMs = 30_000) {}
        return@keepTrying
      }
      try {
        Streams.openAnywhere(context, Proto.STREAM_GET_FROM).use { s ->
          ctl.use(s)
          s.setReadTimeout(SILENCE_MS)
          val p = path.toByteArray()
          s.send(ByteBuffer.allocate(24 + p.size).order(ByteOrder.LITTLE_ENDIAN).putLong(got).putLong(size).putLong(modified).put(p).array())
          val h = try { s.recv() } catch (_: EOFException) { throw Streams.PcTooOld() }
          if (h.size == 1 && h[0] == 0xFF.toByte()) throw Streams.BrowsingOff()
          if (h.size < 25 || h[0].toInt() != 0) throw Streams.CantOpen()
          val bb = Streams.le(h, 1)
          size = bb.long
          modified = bb.long
          val start = bb.long
          onHead(size)
          if (start != got) restart(start)
          onProgress(got, size)
          while (got < size) {
            val c = s.recv()
            if (c.isEmpty()) throw IOException("connection lost")
            onPhone { out.write(c) }
            got += c.size
            s.send(ACK)
            onProgress(got, size)
          }
        }
      } catch (e: Streams.PcTooOld) {
        if (got > 0) throw IOException("connection lost") // it did know this before
        oldPc = true
        throw IOException("older PC")
      }
    }
  }

  /**
   * Uploads [size] bytes of what [open] gives (opened again after every lost connection) as [name]
   * into [folder] on the PC ("" = Downloads\PC Remote).
   */
  fun upload(
    context: Context,
    name: String,
    size: Long,
    folder: String,
    ctl: TransferControl,
    open: () -> InputStream,
    onWaiting: () -> Unit = {},
    onProgress: (Long) -> Unit,
  ) {
    val id = java.security.SecureRandom().nextLong()
    var done = 0L
    var oldPc = false
    fun <T> onPhone(block: () -> T): T = try { block() } catch (e: Exception) { throw PhoneFileError("Can't read $name on the phone", e) }
    keepTrying(ctl, { done }, onWaiting) {
      if (oldPc) {
        uploadOld(context, name, size, folder, ctl, open) { done = it; onProgress(it) }
        return@keepTrying
      }
      try {
        Streams.openAnywhere(context, Proto.STREAM_PUT).use { s ->
          ctl.use(s, upload = true)
          s.setReadTimeout(SILENCE_MS)
          val n = shorten(name)
          val f = folder.toByteArray()
          s.send(
            ByteBuffer.allocate(20 + n.size + f.size).order(ByteOrder.LITTLE_ENDIAN).putLong(id).putLong(size)
              .putShort(n.size.toShort()).put(n).putShort(f.size.toShort()).put(f).array(),
          )
          val h = try { s.recv() } catch (_: EOFException) { throw Streams.PcTooOld() }
          if (h.size == 1 && h[0] == 0xFF.toByte()) throw Streams.BrowsingOff()
          if (h.size < 9 || h[0].toInt() != 0) throw Streams.PcError(reason(h))
          val have = Streams.le(h, 1).long
          done = have
          onProgress(have)
          onPhone { open() }.use { input ->
            onPhone { skip(input, have) }
            pump(s, input, have, size, name) { done = it; onProgress(it) }
          }
        }
      } catch (e: Streams.PcTooOld) {
        if (done > 0) throw IOException("connection lost")
        oldPc = true
        throw IOException("older PC")
      }
    }
  }

  private fun reason(h: ByteArray) = String(h, minOf(1, h.size), (h.size - 1).coerceAtLeast(0), Charsets.UTF_8).ifBlank { "The PC couldn't save it" }

  /** Sends the rest of the file while another thread takes the PC's answers. */
  private fun pump(s: SecureSocket, input: InputStream, have: Long, size: Long, name: String, onDone: (Long) -> Unit) {
    val lock = ReentrantLock()
    val changed = lock.newCondition()
    val win = SendWindow()
    var saved = false
    var failed: Exception? = null
    val answers = Thread({
      try {
        while (true) {
          val r = s.recv()
          when (r.firstOrNull()?.toInt()) {
            2 -> {
              lock.withLock { win.arrived(System.nanoTime()); changed.signalAll() }
              onDone(have + win.acked)
            }
            3 -> { lock.withLock { saved = true; changed.signalAll() }; return@Thread }
            else -> throw Streams.PcError(reason(r))
          }
        }
      } catch (e: Exception) {
        lock.withLock { failed = e; changed.signalAll() }
      }
    }, "pcremote-put-acks").apply { isDaemon = true; start() }

    /** Waits for [ok]; the answers thread ends every wait when the PC goes quiet. */
    fun await(ok: () -> Boolean) = lock.withLock {
      while (!ok()) {
        failed?.let { throw it }
        changed.await()
      }
    }

    // A network that is stuck can block `send` for minutes: no answers for a while ends it.
    val watchdog = Thread({
      try {
        answers.join()
        if (lock.withLock { failed != null }) {
          RelayClient.dropIfSilent(10_000)
          s.close()
        }
      } catch (_: InterruptedException) {}
    }, "pcremote-put-wd").apply { isDaemon = true; start() }

    try {
      val buf = ByteArray(SendWindow.CHUNK)
      var sent = have
      while (sent < size) {
        await { win.room() }
        var n = 0
        val want = minOf(buf.size.toLong(), size - sent).toInt()
        while (n < want) {
          val r = try { input.read(buf, n, want - n) } catch (e: IOException) { throw PhoneFileError("Can't read $name on the phone", e) }
          if (r < 0) throw PhoneFileError("$name changed while it was being sent")
          n += r
        }
        lock.withLock { win.sent(n, System.nanoTime()) }
        s.send(buf, 0, n)
        sent += n
      }
      await { saved }
    } catch (e: Exception) {
      // The PC's own reason (disk full) comes on the other thread and says more than "broken pipe".
      val told = lock.withLock { failed }
      throw if (e !is PhoneFileError && told is Streams.PcError) told else e
    } finally {
      watchdog.interrupt()
    }
  }

  /** PCs before 1.8 (kind 3): from the start every time. */
  private fun uploadOld(context: Context, name: String, size: Long, folder: String, ctl: TransferControl, open: () -> InputStream, onDone: (Long) -> Unit) {
    Streams.openAnywhere(context, Proto.STREAM_UPLOAD).use { s ->
      ctl.use(s)
      s.setReadTimeout(60_000)
      val n = shorten(name)
      val f = folder.toByteArray()
      val head = ByteBuffer.allocate(10 + n.size + if (f.isEmpty()) 0 else 2 + f.size).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(n.size.toShort()).put(n).putLong(size)
      if (f.isNotEmpty()) head.putShort(f.size.toShort()).put(f)
      s.send(head.array())
      var sent = 0L
      open().use { input ->
        val buf = ByteArray(SendWindow.CHUNK)
        while (sent < size) {
          val n2 = input.read(buf, 0, minOf(buf.size.toLong(), size - sent).toInt())
          if (n2 < 0) throw PhoneFileError("$name changed while it was being sent")
          s.send(buf, 0, n2)
          sent += n2
          onDone(sent)
        }
      }
      val r = s.recv()
      if (r.size == 1 && r[0] == 0xFF.toByte()) throw Streams.BrowsingOff()
      if (r.firstOrNull()?.toInt() != 0) throw Streams.PcError("The PC couldn't save it")
    }
  }

  /** At most 400 bytes, cut between characters. */
  private fun shorten(name: String): ByteArray {
    var n = name
    while (n.toByteArray().size > 400) n = n.dropLast(1)
    return n.toByteArray()
  }

  private fun skip(input: InputStream, bytes: Long) {
    var left = bytes
    while (left > 0) {
      val n = input.skip(left)
      if (n > 0) left -= n
      else if (input.read() < 0) throw IOException("shorter than before") else left--
    }
  }

  /** One file queued on the PC with "Send a file to phone…". */
  class Queued(val path: String, val size: Long)

  /** The files the PC has ready for the phone, or null when it is older than 1.8. */
  fun outbox(context: Context): List<Queued>? = Streams.openAnywhere(context, Proto.STREAM_OUTBOX).use { s ->
    s.setReadTimeout(SILENCE_MS)
    s.send(byteArrayOf(0))
    val r = try { s.recv() } catch (_: EOFException) { return null }
    if (r.size < 3) return null
    val bb = Streams.le(r, 1)
    List(bb.short.toInt() and 0xFFFF) {
      val size = bb.long
      val len = bb.short.toInt() and 0xFFFF
      val at = bb.position()
      bb.position(at + len)
      Queued(String(r, at, len, Charsets.UTF_8), size)
    }
  }

  /** Tells the PC that [path] arrived. */
  fun outboxDone(context: Context, path: String) = Streams.openAnywhere(context, Proto.STREAM_OUTBOX).use { s ->
    s.setReadTimeout(SILENCE_MS)
    s.send(byteArrayOf(1) + path.toByteArray())
    s.recv()
    Unit
  }
}

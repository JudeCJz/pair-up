package com.pairup.app.net

import android.content.Context
import com.pairup.app.App
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

interface StreamChannel : Closeable {
  fun sendFrame(sealed: ByteArray)
  fun recvFrame(): ByteArray
  fun setReadTimeout(ms: Int)
}

private class TcpStreamChannel(private val socket: Socket) : StreamChannel {
  private val out = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
  private val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 128 * 1024))

  override fun sendFrame(sealed: ByteArray) {
    synchronized(out) {
      out.write(le32(sealed.size))
      out.write(sealed)
      out.flush()
    }
  }

  override fun recvFrame(): ByteArray {
    val b = ByteArray(4)
    inp.readFully(b)
    val n = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
    if (n < 0 || n > (8 shl 20)) throw IOException("bad frame size")
    val data = ByteArray(n)
    inp.readFully(data)
    return data
  }

  override fun setReadTimeout(ms: Int) {
    runCatching { socket.soTimeout = ms }
  }

  override fun close() {
    runCatching { socket.close() }
  }

  private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
}

/**
 * Encrypted stream to the PC (LAN TCP or Internet WebSocket relay). Every message is one frame:
 * len u32 | AES-GCM seal(aad = [direction, kind], data); direction 0 = phone→PC, 1 = PC→phone.
 */
class SecureSocket(private val channel: StreamChannel, private val sealer: Sealer, internal val kind: Int) : Closeable {
  internal val overRelay get() = channel is RelayStreamChannel
  private val sendAad = byteArrayOf(0, kind.toByte())
  private val recvAad = byteArrayOf(1, kind.toByte())

  fun send(data: ByteArray, off: Int = 0, len: Int = data.size - off) {
    val sealed = sealer.seal(sendAad, data, off, len)
    channel.sendFrame(sealed)
  }

  fun recv(): ByteArray {
    val data = channel.recvFrame()
    return sealer.open(recvAad, data) ?: throw IOException("frame failed authentication")
  }

  override fun close() {
    Streams.live -= this
    runCatching { channel.close() }
  }

  /** Read timeout for [recv] in ms (0 = wait forever, the default). */
  fun setReadTimeout(ms: Int) = channel.setReadTimeout(ms)
}

/** One entry of a PC folder listing. */
data class RemoteEntry(val dir: Boolean, val size: Long, val modified: Long, val name: String, val path: String)

/** One monitor/display reported by the PC. */
data class PcDisplay(val index: Int, val name: String, val width: Int, val height: Int, val left: Int, val top: Int, val primary: Boolean)

/** One launchable application reported by the PC. */
data class PcApp(val name: String, val path: String)

object Streams {
  private const val STREAM_DISPLAYS = 21
  private const val STREAM_OPEN_URL = 22
  private const val STREAM_RUN_CMD = 23
  private const val STREAM_LIST_APPS = 24
  private const val STREAM_LAUNCH_APP = 25
  private const val STREAM_DISPLAY_MODE = 26

  class NotPaired : IOException("No PC paired")
  class BrowsingOff : IOException("File browsing is turned off on the PC")

  /** Streams that are open right now. */
  internal val live: MutableSet<SecureSocket> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  /** Wi-Fi is gone: ends what still hangs on it now, so it starts again over the internet at once. */
  internal fun leaveLan() = live.filter { !it.overRelay }.forEach { it.close() }

  /** Back on the PC's network: picture and sound leave the relay. What must not be cut finishes there. */
  internal fun comeHome() = live.filter { it.overRelay && (it.kind == Proto.STREAM_SCREEN || it.kind == Proto.STREAM_AUDIO) }.forEach { it.close() }

  fun open(context: Context, kind: Int, connectTimeoutMs: Int = 3000): SecureSocket =
    connect(context, kind, connectTimeoutMs).also { live += it }

  private fun connect(context: Context, kind: Int, connectTimeoutMs: Int): SecureSocket {
    val pc = App.instance.prefs.pc.value ?: throw NotPaired()
    val key = pc.key ?: throw NotPaired()
    val sealer = Sealer(key)
    val hello = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
      .put('P'.code.toByte()).put('R'.code.toByte()).put(Proto.VERSION).put(kind.toByte())
      .putLong(pc.token).array()
    val fullHello = hello + sealer.seal(hello, "hello".toByteArray())
    if (App.instance.conn.viaInternet) {
      // It may just be coming back after a change of networks.
      if (RelayClient.isConnected || (pc.relayId.isNotEmpty() && pc.relayUrl.isNotEmpty() && RelayClient.await(pc.relayUrl, pc.relayId, 3_000))) {
        return SecureSocket(RelayClient.openStream(fullHello), sealer, kind)
      }
      throw IOException("Relay not connected")
    }
    if (!Discovery.onLocalNetwork(context) && RelayClient.isConnected) {
      return SecureSocket(RelayClient.openStream(fullHello), sealer, kind)
    }
    val s = Socket()
    return try {
      // Use Wi-Fi even when Android prefers mobile data (Wi-Fi without internet).
      Discovery.localNetwork(context)?.let { runCatching { it.bindSocket(s) } }
      s.tcpNoDelay = true
      val lanTimeout = if (RelayClient.isConnected) minOf(connectTimeoutMs, 600) else connectTimeoutMs
      s.connect(InetSocketAddress(pc.host, Proto.PORT), lanTimeout)
      s.getOutputStream().apply {
        write(fullHello)
        flush()
      }
      SecureSocket(TcpStreamChannel(s), sealer, kind)
    } catch (e: IOException) {
      runCatching { s.close() }
      if (RelayClient.isConnected) {
        SecureSocket(RelayClient.openStream(fullHello), sealer, kind)
      } else {
        throw e
      }
    }
  }

  /** [open] for work that goes on with the app closed: brings the relay connection up when it is needed. */
  fun openAnywhere(context: Context, kind: Int): SecureSocket = try {
    open(context, kind)
  } catch (e: NotPaired) {
    throw e
  } catch (e: IOException) {
    val pc = App.instance.prefs.pc.value ?: throw NotPaired()
    if (pc.relayId.isEmpty() || pc.relayUrl.isEmpty() || !RelayClient.await(pc.relayUrl, pc.relayId, 8_000)) throw e
    open(context, kind)
  }

  fun OutputStream.u16le(v: Int) = write(byteArrayOf(v.toByte(), (v shr 8).toByte()))

  fun le(b: ByteArray, off: Int = 0): ByteBuffer = ByteBuffer.wrap(b, off, b.size - off).order(ByteOrder.LITTLE_ENDIAN)

  /** Clipboard text from the PC. */
  fun getPcClipboard(context: Context): String {
    if (!App.instance.prefs.clipAcceptEnabled.value) return ""
    return open(context, Proto.STREAM_CLIP_GET).use { s ->
      String(s.recv(), Charsets.UTF_8)
    }
  }

  fun setPcClipboard(context: Context, text: String) {
    if (!App.instance.prefs.clipShareEnabled.value) return
    open(context, Proto.STREAM_CLIP_SET).use { s ->
      s.send(text.toByteArray(Charsets.UTF_8))
      s.recv() // ack
    }
  }

  /** Recent text items copied on the PC, newest first. */
  fun getPcClipboardHistory(context: Context): List<String> {
    if (!App.instance.prefs.clipAcceptEnabled.value) return emptyList()
    return open(context, Proto.STREAM_CLIP_HISTORY).use { s ->
      s.setReadTimeout(10_000)
      val r = s.recv()
      if (r.size < 2) return emptyList()
      val bb = le(r)
      val count = bb.short.toInt() and 0xFFFF
      buildList(count) {
        repeat(count) {
          if (bb.remaining() < 4) return@buildList
          val len = bb.int
          if (len < 0 || len > bb.remaining()) return@buildList
          val start = bb.position()
          bb.position(start + len)
          add(String(r, start, len, Charsets.UTF_8))
        }
      }
    }
  }

  /** A PC folder ("" = start page: user folders and drives). */
  fun list(context: Context, path: String): List<RemoteEntry> = open(context, Proto.STREAM_LIST).use { s ->
    s.setReadTimeout(60_000) // a slow network drive can take a while; never hang forever
    s.send(path.toByteArray(Charsets.UTF_8))
    val r = s.recv()
    if (r.isEmpty() || r[0].toInt() == 0xFF.toByte().toInt()) throw BrowsingOff()
    if (r[0].toInt() != 0) throw CantOpen("Can't open that folder")
    entries(r)
  }

  private fun entries(r: ByteArray): List<RemoteEntry> {
    val bb = le(r, 1)
    val n = bb.int
    return List(n) {
      val dir = bb.get().toInt() != 0
      val size = bb.long
      val modified = bb.long
      fun str(): String {
        val len = bb.short.toInt() and 0xFFFF
        val start = bb.position() // wrap(array, off, len) keeps absolute positions
        bb.position(bb.position() + len)
        return String(r, start, len, Charsets.UTF_8)
      }
      RemoteEntry(dir, size, modified, str(), str())
    }
  }

  /**
   * Files and folders called [words] in [folder] and below ("" = everywhere on the PC). [found] gets
   * them as they turn up; true at the end = there are more. Cancelling the coroutine stops the PC.
   */
  suspend fun find(context: Context, folder: String, words: String, found: (List<RemoteEntry>) -> Unit): Boolean =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
      val s = open(context, Proto.STREAM_FIND)
      // Closing the stream is what ends the waiting read below (and the search on the PC).
      val stop = launch { try { kotlinx.coroutines.awaitCancellation() } finally { s.close() } }
      try {
        s.setReadTimeout(20_000)
        val dir = folder.toByteArray(Charsets.UTF_8)
        s.send(byteArrayOf(dir.size.toByte(), (dir.size shr 8).toByte()) + dir + words.toByteArray(Charsets.UTF_8))
        while (true) {
          val r = s.recv()
          when (r.firstOrNull()?.toInt()) {
            0 -> entries(r).let { if (it.isNotEmpty()) found(it) }
            1 -> return@withContext r.size > 1 && r[1].toInt() == 1
            else -> throw BrowsingOff()
          }
        }
        @Suppress("UNREACHABLE_CODE") false
      } catch (e: IOException) {
        coroutineContext.ensureActive()
        throw e
      } finally {
        stop.cancel()
        s.close()
      }
    }

  /** Opens [path] in Windows File Explorer on the PC (folders directly, files selected). */
  fun openInExplorer(context: Context, path: String) = open(context, Proto.STREAM_EXPLORER).use { s ->
    s.setReadTimeout(10_000)
    s.send(path.toByteArray(Charsets.UTF_8))
    val r = s.recv()
    if (r.isEmpty() || r[0].toInt() == 0xFF.toByte().toInt()) throw BrowsingOff()
    if (r[0].toInt() != 0) throw CantOpen("Can't open in Explorer")
  }

  /** Opens or runs [path] on the PC with its default Windows handler. */
  fun launchOnPc(context: Context, path: String) = open(context, Proto.STREAM_LAUNCH).use { s ->
    s.setReadTimeout(10_000)
    s.send(path.toByteArray(Charsets.UTF_8))
    val r = s.recv()
    if (r.isEmpty() || r[0].toInt() == 0xFF.toByte().toInt()) throw BrowsingOff()
    if (r[0].toInt() != 0) throw CantOpen("Can't open on PC")
  }

  /** Renames [oldPath] to [newName] in its parent folder on the PC. */
  fun renamePcEntry(context: Context, oldPath: String, newName: String) = open(context, Proto.STREAM_RENAME).use { s ->
    s.setReadTimeout(10_000)
    val oldB = oldPath.toByteArray(Charsets.UTF_8)
    val newB = newName.toByteArray(Charsets.UTF_8)
    val bb = java.nio.ByteBuffer.allocate(4 + oldB.size + newB.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
      .putShort(oldB.size.toShort()).put(oldB)
      .putShort(newB.size.toShort()).put(newB)
    s.send(bb.array())
    val r = s.recv()
    if (r.isEmpty() || r[0].toInt() == 0xFF.toByte().toInt()) throw BrowsingOff()
    if (r[0].toInt() != 0) throw CantOpen("Can't rename")
  }

  /** Deletes the file or folder at [path] on the PC. */
  fun deletePcEntry(context: Context, path: String) = open(context, Proto.STREAM_DELETE).use { s ->
    s.setReadTimeout(15_000)
    s.send(path.toByteArray(Charsets.UTF_8))
    val r = s.recv()
    if (r.isEmpty() || r[0].toInt() == 0xFF.toByte().toInt()) throw BrowsingOff()
    if (r[0].toInt() != 0) throw CantOpen("Can't delete")
  }

  /**
   * Downloads one PC file (kind 32, or 8 from an older PC), handing each chunk to [write]; [progress] gets 0..1.
   * [onSize] sees the size first and may throw to refuse it (too big). [write] may throw to stop
   * early; the stream is closed either way. [readTimeoutMs] 0 = no timeout (old behaviour).
   */
  fun download(
    context: Context,
    path: String,
    write: (ByteArray) -> Unit,
    onSize: (Long) -> Unit = {},
    readTimeoutMs: Int = 0,
    progress: (Float) -> Unit,
  ) {
    val answered = open(context, Proto.STREAM_GET_FROM).use { s ->
      s.setReadTimeout(if (readTimeoutMs > 0) readTimeoutMs else 30_000)
      val p = path.toByteArray(Charsets.UTF_8)
      s.send(ByteArray(24) + p)
      val head = try { s.recv() } catch (_: java.io.EOFException) { return@use false } // PC before 1.8
      if (head.size == 1 && head[0] == 0xFF.toByte()) throw BrowsingOff()
      if (head.size < 25 || head[0].toInt() != 0) throw CantOpen()
      val size = le(head, 1).long
      onSize(size)
      var got = 0L
      while (got < size) {
        val chunk = s.recv()
        if (chunk.isEmpty()) throw IOException("connection lost")
        write(chunk)
        s.send(byteArrayOf(2))
        got += chunk.size
        progress(got.toFloat() / size)
      }
      true
    }
    if (answered) return
    open(context, Proto.STREAM_GET).use { s ->
      if (readTimeoutMs > 0) s.setReadTimeout(readTimeoutMs)
      s.send(path.toByteArray(Charsets.UTF_8))
      val head = s.recv()
      if (head.isNotEmpty() && head[0].toInt() == 0xFF.toByte().toInt()) throw BrowsingOff()
      if (head.size < 9 || head[0].toInt() != 0) throw CantOpen()
      val size = le(head, 1).long
      onSize(size)
      var got = 0L
      while (got < size) {
        val chunk = s.recv()
        if (chunk.isEmpty()) throw IOException("connection lost")
        write(chunk)
        got += chunk.size
        progress(if (size > 0) got.toFloat() / size else 1f)
      }
    }
  }

  /** The PC answered "can't open / can't read" for a file or folder. */
  class CantOpen(message: String = "Can't read that file") : IOException(message)
  /** The PC closed a new stream kind right after the hello: its Pair Up is older than this app. */
  class PcTooOld : IOException("Update Pair Up on the PC to use this")
  /** Stopped on purpose (too big, cancelled, enough bytes read). */
  class Stopped(message: String = "stopped") : IOException(message)

  /**
   * Random access to one PC file (kind 14, READ). The stream stays open for many reads; one read at
   * a time (calls are serialised). Close it when done.
   */
  class RemoteFile private constructor(private val s: SecureSocket, val path: String, val size: Long, val modified: Long) : Closeable {
    @Volatile var closed = false
      private set

    /** Up to [len] bytes at [offset]; shorter at the end of the file, empty at/after the end. */
    fun read(offset: Long, len: Int): ByteArray {
      require(len in 1..MAX_READ) { "bad read length" }
      if (offset >= size) return ByteArray(0)
      synchronized(this) {
        if (closed) throw IOException("closed")
        s.send(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(offset).putInt(len).array())
        val r = s.recv()
        if (r.size > len) throw IOException("bad read reply")
        return r
      }
    }

    override fun close() {
      closed = true
      s.close()
    }

    companion object {
      const val MAX_READ = 1 shl 20

      /** Opens [path]; throws [BrowsingOff], [CantOpen], [PcTooOld] or a network error. */
      fun open(context: Context, path: String, readTimeoutMs: Int = 20_000): RemoteFile {
        val s = Streams.open(context, Proto.STREAM_READ)
        try {
          s.setReadTimeout(readTimeoutMs)
          s.send(path.toByteArray(Charsets.UTF_8))
          val head = try { s.recv() } catch (e: java.io.EOFException) { throw PcTooOld() }
          if (head.size == 1 && head[0] == 0xFF.toByte()) throw BrowsingOff()
          if (head.size != 17 || head[0].toInt() != 0) throw CantOpen()
          val bb = le(head, 1)
          return RemoteFile(s, path, bb.long, bb.long)
        } catch (e: Exception) {
          s.close()
          throw e
        }
      }
    }
  }

  /**
   * Thumbnails (kind 15, THUMB): one stream for a whole browsing session, one request at a time.
   * Request `[size u16, path UTF-8]`, reply `[0] + PNG`, `[1]` none, or `[0xFF]` browsing off.
   */
  class ThumbStream(context: Context) : Closeable {
    private val s = Streams.open(context, Proto.STREAM_THUMB).also { it.setReadTimeout(15_000) }
    private var answered = false

    /** PNG bytes, or null when Windows has no thumbnail for it. */
    @Synchronized
    fun get(maxEdge: Int, path: String): ByteArray? {
      val p = path.toByteArray(Charsets.UTF_8)
      s.send(ByteBuffer.allocate(2 + p.size).order(ByteOrder.LITTLE_ENDIAN).putShort(maxEdge.coerceIn(16, 1024).toShort()).put(p).array())
      val r = try { s.recv() } catch (e: java.io.EOFException) { if (!answered) throw PcTooOld() else throw e }
      answered = true
      if (r.size == 1 && r[0] == 0xFF.toByte()) throw BrowsingOff()
      return if (r.size > 1 && r[0].toInt() == 0) r.copyOfRange(1, r.size) else null
    }

    override fun close() = s.close()
  }

  /** A small picture of the PC's screen (about 30 KB). Null when the PC can't make one. */
  fun preview(context: Context, displayIndex: Int = 0): ByteArray? = open(context, Proto.STREAM_PREVIEW).use { s ->
    s.setReadTimeout(10_000)
    s.send(byteArrayOf(displayIndex.coerceIn(0, 255).toByte()))
    s.recv().takeIf { it.isNotEmpty() }
  }

  /** Full-resolution PNG of the PC's main screen. */
  fun screenshot(context: Context): ByteArray = synchronized(screenshotLock) {
    // One at a time (the Display tab's preview and the button would block each other on the PC),
    // and again after a pause: the PC can't capture for a moment while its display changes.
    var last: IOException? = null
    for (wait in longArrayOf(0, 700, 1500)) {
      if (wait > 0) Thread.sleep(wait)
      try {
        return takeScreenshot(context)
      } catch (e: NotPaired) {
        throw e
      } catch (e: PcError) {
        throw e // the PC already tried everything and says why
      } catch (e: IOException) {
        last = e
      }
    }
    throw last!!
  }

  private val screenshotLock = Any()

  private fun takeScreenshot(context: Context): ByteArray = open(context, Proto.STREAM_SCREENSHOT).use { s ->
    s.setReadTimeout(20_000)
    val head = s.recv()
    if (head.size < 8) {
      val why = runCatching { String(s.recv(), Charsets.UTF_8) }.getOrNull()
      if (!why.isNullOrBlank()) throw PcError(why)
      throw IOException("The PC couldn't take a screenshot")
    }
    val size = le(head).long.toInt()
    if (size !in 1..(256 shl 20)) throw IOException("The PC sent a broken screenshot")
    val out = java.io.ByteArrayOutputStream(size)
    while (out.size() < size) out.write(s.recv())
    out.toByteArray()
  }

  // v1.4 A streams

  /** Laptop camera photos are turned off in the PC's tray menu. */
  class CameraOff : IOException("Turned off on the PC")
  /** The PC answered with its own error text (no camera, blocked by Windows privacy...). */
  class PcError(message: String) : IOException(message)

  /**
   * One photo from the laptop's camera as PNG (kind 10, PHOTO). The PC also saves it in its
   * Pictures\Pair Up. First frame: 8-byte size u64, `[0xFF]` = turned off, `[0x01] + UTF-8 message`.
   * Blocking (the camera may need a few seconds to start); gives up after 25 s.
   */
  fun pcPhoto(context: Context): ByteArray = open(context, Proto.STREAM_PHOTO).use { s ->
    // SecureSocket has no read timeout: close it from a watchdog if the PC never answers.
    val watchdog = Thread({
      try { Thread.sleep(25_000); s.close() } catch (_: InterruptedException) {}
    }, "pairup-photo-wd").apply { isDaemon = true; start() }
    try {
      val head = s.recv()
      val size = if (head.size == 8) le(head).long else -1L
      when {
        // A real size is never this big; a 7-character "[0x01] message" would decode as one.
        size in 1..(64L shl 20) -> {}
        head.size == 1 && head[0] == 0xFF.toByte() -> throw CameraOff()
        head.isNotEmpty() && head[0].toInt() == 1 ->
          throw PcError(String(head, 1, head.size - 1, Charsets.UTF_8).trim().ifEmpty { "The PC couldn't take a photo" })
        else -> throw PcError("The PC couldn't take a photo")
      }
      val out = java.io.ByteArrayOutputStream(size.toInt())
      while (out.size() < size) {
        val chunk = s.recv()
        if (chunk.isEmpty()) throw IOException("connection lost")
        out.write(chunk)
      }
      out.toByteArray()
    } finally {
      watchdog.interrupt()
    }
  }
  // /v1.4 A streams

  /** Lists the PC's connected displays. */
  fun listDisplays(context: Context): List<PcDisplay> = open(context, STREAM_DISPLAYS).use { s ->
    s.setReadTimeout(10_000)
    val r = s.recv()
    if (r.isEmpty()) return emptyList()
    val arr = org.json.JSONArray(String(r, Charsets.UTF_8))
    (0 until arr.length()).mapNotNull { i ->
      val o = arr.optJSONObject(i) ?: return@mapNotNull null
      PcDisplay(
        index = o.optInt("index", i),
        name = o.optString("name"),
        width = o.optInt("width"),
        height = o.optInt("height"),
        left = o.optInt("left"),
        top = o.optInt("top"),
        primary = o.optBoolean("primary", false),
      )
    }
  }

  /** Sets the Windows display projection mode (e.g. "extend", "clone", "internal", "external"). */
  fun setDisplayMode(context: Context, mode: String): Boolean = open(context, STREAM_DISPLAY_MODE).use { s ->
    s.setReadTimeout(10_000)
    s.send(mode.toByteArray(Charsets.UTF_8))
    val r = s.recv()
    r.isNotEmpty() && r[0].toInt() == 0
  }

  /** Opens [url] in the PC's default browser. */
  fun openUrl(context: Context, url: String): Boolean = open(context, STREAM_OPEN_URL).use { s ->
    s.setReadTimeout(10_000)
    s.send(url.toByteArray(Charsets.UTF_8))
    val r = s.recv()
    r.isNotEmpty() && r[0].toInt() == 0
  }

  /** Runs [cmd] on the PC. */
  fun runCommand(context: Context, cmd: String): Boolean = open(context, STREAM_RUN_CMD).use { s ->
    s.setReadTimeout(10_000)
    s.send(cmd.toByteArray(Charsets.UTF_8))
    val r = s.recv()
    r.isNotEmpty() && r[0].toInt() == 0
  }

  /** Lists installed/launchable apps on the PC. */
  fun listApps(context: Context): List<PcApp> = open(context, STREAM_LIST_APPS).use { s ->
    s.setReadTimeout(15_000)
    val r = s.recv()
    if (r.isEmpty()) return emptyList()
    val arr = org.json.JSONArray(String(r, Charsets.UTF_8))
    (0 until arr.length()).mapNotNull { i ->
      val o = arr.optJSONObject(i) ?: return@mapNotNull null
      val name = o.optString("name")
      val path = o.optString("path")
      if (name.isEmpty() && path.isEmpty()) null else PcApp(name, path)
    }
  }

  /** Launches [path] on the PC with optional [args]. */
  fun launchApp(context: Context, path: String, args: String = ""): Boolean = open(context, STREAM_LAUNCH_APP).use { s ->
    s.setReadTimeout(10_000)
    val payload = org.json.JSONObject().put("path", path).put("args", args).toString()
    s.send(payload.toByteArray(Charsets.UTF_8))
    val r = s.recv()
    r.isNotEmpty() && r[0].toInt() == 0
  }
}

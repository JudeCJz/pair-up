package com.pcremote.app.net

import android.content.Context
import com.pcremote.app.App
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Encrypted TCP stream to the PC. Every message is one frame:
 * len u32 | AES-GCM seal(aad = [direction, kind], data); direction 0 = phone→PC, 1 = PC→phone.
 */
class SecureSocket(private val socket: Socket, private val sealer: Sealer, private val kind: Int) : Closeable {
  private val out = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
  private val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 128 * 1024))
  private val sendAad = byteArrayOf(0, kind.toByte())
  private val recvAad = byteArrayOf(1, kind.toByte())

  fun send(data: ByteArray, off: Int = 0, len: Int = data.size - off) {
    synchronized(out) {
      val sealed = sealer.seal(sendAad, data, off, len)
      out.write(le32(sealed.size))
      out.write(sealed)
      out.flush()
    }
  }

  fun recv(): ByteArray {
    val b = ByteArray(4)
    inp.readFully(b)
    val n = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
    if (n < 0 || n > (8 shl 20)) throw IOException("bad frame size")
    val data = ByteArray(n)
    inp.readFully(data)
    return sealer.open(recvAad, data) ?: throw IOException("frame failed authentication")
  }

  override fun close() = runCatching { socket.close() }.let { }

  private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
}

/** One entry of a PC folder listing. */
data class RemoteEntry(val dir: Boolean, val size: Long, val modified: Long, val name: String, val path: String)

object Streams {
  class NotPaired : IOException("No PC paired")
  class BrowsingOff : IOException("File browsing is turned off on the PC")

  fun open(context: Context, kind: Int, connectTimeoutMs: Int = 3000): SecureSocket {
    val pc = App.instance.prefs.pc.value ?: throw NotPaired()
    val key = pc.key ?: throw NotPaired()
    val sealer = Sealer(key)
    val s = Socket()
    // Use Wi-Fi even when Android prefers mobile data (Wi-Fi without internet).
    Discovery.localNetwork(context)?.let { runCatching { it.bindSocket(s) } }
    s.tcpNoDelay = true
    s.connect(InetSocketAddress(pc.host, Proto.PORT), connectTimeoutMs)
    val hello = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
      .put('P'.code.toByte()).put('R'.code.toByte()).put(Proto.VERSION).put(kind.toByte())
      .putLong(pc.token).array()
    s.getOutputStream().apply {
      write(hello + sealer.seal(hello, "hello".toByteArray()))
      flush()
    }
    return SecureSocket(s, sealer, kind)
  }

  fun OutputStream.u16le(v: Int) = write(byteArrayOf(v.toByte(), (v shr 8).toByte()))

  fun le(b: ByteArray, off: Int = 0): ByteBuffer = ByteBuffer.wrap(b, off, b.size - off).order(ByteOrder.LITTLE_ENDIAN)

  /** Clipboard text from the PC. */
  fun getPcClipboard(context: Context): String = open(context, Proto.STREAM_CLIP_GET).use { s ->
    String(s.recv(), Charsets.UTF_8)
  }

  fun setPcClipboard(context: Context, text: String) = open(context, Proto.STREAM_CLIP_SET).use { s ->
    s.send(text.toByteArray(Charsets.UTF_8))
    s.recv() // ack
  }

  /** A PC folder ("" = start page: user folders and drives). */
  fun list(context: Context, path: String): List<RemoteEntry> = open(context, Proto.STREAM_LIST).use { s ->
    s.send(path.toByteArray(Charsets.UTF_8))
    val r = s.recv()
    if (r.isEmpty() || r[0].toInt() == 0xFF.toByte().toInt()) throw BrowsingOff()
    if (r[0].toInt() != 0) throw IOException("Can't open that folder")
    val bb = le(r, 1)
    val n = bb.int
    List(n) {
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

  /** Downloads one PC file, handing each chunk to [write]; [progress] gets 0..1. */
  fun download(context: Context, path: String, write: (ByteArray) -> Unit, progress: (Float) -> Unit) {
    open(context, Proto.STREAM_GET).use { s ->
      s.send(path.toByteArray(Charsets.UTF_8))
      val head = s.recv()
      if (head.isNotEmpty() && head[0].toInt() == 0xFF.toByte().toInt()) throw BrowsingOff()
      if (head.size < 9 || head[0].toInt() != 0) throw IOException("Can't read that file")
      val size = le(head, 1).long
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

  /** Full-resolution PNG of the PC's main screen. */
  fun screenshot(context: Context): ByteArray = open(context, Proto.STREAM_SCREENSHOT).use { s ->
    val head = s.recv()
    if (head.size < 8) throw IOException("The PC couldn't take a screenshot")
    val size = le(head).long.toInt()
    val out = java.io.ByteArrayOutputStream(size)
    while (out.size() < size) out.write(s.recv())
    out.toByteArray()
  }
}

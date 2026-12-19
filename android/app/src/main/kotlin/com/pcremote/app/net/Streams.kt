package com.pcremote.app.net

import android.content.Context
import com.pcremote.app.App
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TCP side channel to the paired PC (same port as the UDP control channel) for bulk data:
 * screen video, audio, files and clipboard. Each stream starts with "PR", version, kind, token.
 */
object Streams {
  class NotPaired : IOException("No PC paired")

  fun open(context: Context, kind: Int, connectTimeoutMs: Int = 3000): Socket {
    val pc = App.instance.prefs.pc.value ?: throw NotPaired()
    val s = Socket()
    // Use Wi-Fi even when Android prefers mobile data (Wi-Fi without internet).
    Discovery.localNetwork(context)?.let { runCatching { it.bindSocket(s) } }
    s.tcpNoDelay = true
    s.connect(InetSocketAddress(pc.host, Proto.PORT), connectTimeoutMs)
    val hello = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
      .put('P'.code.toByte()).put('R'.code.toByte()).put(Proto.VERSION).put(kind.toByte())
      .putLong(pc.token).array()
    s.getOutputStream().write(hello)
    return s
  }

  fun DataInputStream.u8() = readUnsignedByte()
  fun DataInputStream.u16le(): Int { val a = read(); val b = read(); if (b < 0) throw IOException("closed"); return a or (b shl 8) }
  fun DataInputStream.u32le(): Long = (u16le().toLong()) or (u16le().toLong() shl 16)
  fun DataInputStream.u64le(): Long = u32le() or (u32le() shl 32)

  fun OutputStream.u16le(v: Int) = write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
  fun OutputStream.u32le(v: Long) { u16le((v and 0xFFFF).toInt()); u16le(((v shr 16) and 0xFFFF).toInt()) }
  fun OutputStream.u64le(v: Long) { u32le(v and 0xFFFFFFFFL); u32le(v ushr 32) }

  fun InputStream.readFully(buf: ByteArray, len: Int) {
    var off = 0
    while (off < len) {
      val n = read(buf, off, len - off)
      if (n < 0) throw IOException("closed")
      off += n
    }
  }

  /** Clipboard text from the PC. */
  fun getPcClipboard(context: Context): String = open(context, Proto.STREAM_CLIP_GET).use { s ->
    val din = DataInputStream(s.getInputStream().buffered())
    val n = din.u32le().toInt().coerceIn(0, 1 shl 20)
    val b = ByteArray(n)
    din.readFully(b)
    String(b, Charsets.UTF_8)
  }

  fun setPcClipboard(context: Context, text: String) = open(context, Proto.STREAM_CLIP_SET).use { s ->
    val b = text.toByteArray(Charsets.UTF_8)
    val out = s.getOutputStream()
    out.u32le(b.size.toLong())
    out.write(b)
    out.flush()
    s.getInputStream().read() // ack
  }
}

package com.pcremote.app.net

import android.content.Context
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Tiny HTTP server on 127.0.0.1 so MediaPlayer / VideoView can stream a PC file without saving it.
 *
 * - Bound to the loopback address only, random port, and every URL must start with a random
 *   128-bit token (`/<token>/<name>`), so other apps on the phone can't guess it.
 * - GET and HEAD with one byte range (`Range: bytes=a-b`, `a-`, `-n`): 206 Partial Content,
 *   Content-Range, Accept-Ranges, Content-Length, Content-Type. No Range: 200 with the whole file.
 *   One request per connection (`Connection: close`); MediaPlayer opens a new one to seek.
 * - Ranges become READ requests (kind 14) on a small pool of [Streams.RemoteFile] streams; each
 *   stream serves one request at a time, so parallel player connections never mix replies.
 *
 * [first] is the already opened READ stream (gives the size); it joins the pool. [close] stops
 * everything: the listener, open connections and every READ stream.
 */
class LocalMediaServer(
  private val context: Context,
  first: Streams.RemoteFile,
  name: String,
  private val mime: String,
) : Closeable {
  private val path = first.path
  private val size = first.size
  private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
  private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
  private val clients: MutableSet<Socket> = Collections.synchronizedSet(HashSet())
  @Volatile private var closed = false

  // READ stream pool
  private val poolLock = ReentrantLock()
  private val poolChanged = poolLock.newCondition()
  private val idle = ArrayDeque<Streams.RemoteFile>().apply { add(first) }
  private val all = ArrayList<Streams.RemoteFile>().apply { add(first) }
  private var opening = 0

  /** Last error the PC side gave (for the player's error text). */
  @Volatile var lastError: IOException? = null
    private set

  val url: String = "http://127.0.0.1:${server.localPort}/$token/" +
    URLEncoder.encode(name.ifBlank { "media" }, "UTF-8").replace("+", "%20")

  init {
    Thread(::acceptLoop, "pcremote-media-http").apply { isDaemon = true; start() }
  }

  private fun acceptLoop() {
    while (!closed) {
      val c = try { server.accept() } catch (_: IOException) { break }
      if (!c.inetAddress.isLoopbackAddress || clients.size >= MAX_CLIENTS) {
        runCatching { c.close() }
        continue
      }
      clients.add(c)
      Thread({
        try { serve(c) } catch (_: Exception) {} finally {
          clients.remove(c)
          runCatching { c.close() }
        }
      }, "pcremote-media-conn").apply { isDaemon = true; start() }
    }
  }

  private fun serve(c: Socket) {
    c.soTimeout = 20_000
    c.tcpNoDelay = true
    val input = c.getInputStream()
    val out = BufferedOutputStream(c.getOutputStream(), 64 * 1024)
    val lines = readHead(input) ?: return
    val parts = lines.first().split(' ')
    if (parts.size < 3) return reply(out, 400, "Bad Request")
    val method = parts[0].uppercase(Locale.US)
    val target = parts[1]
    if (method != "GET" && method != "HEAD") return reply(out, 405, "Method Not Allowed", "Allow: GET, HEAD\r\n")
    if (!target.startsWith("/$token/")) return reply(out, 404, "Not Found")
    val range = lines.drop(1).firstOrNull { it.startsWith("range:", ignoreCase = true) }
      ?.substringAfter(':')?.trim()

    var start = 0L
    var end = size - 1
    var partial = false
    if (range != null && range.startsWith("bytes=", ignoreCase = true)) {
      val spec = range.substring(6).substringBefore(',').trim()
      val a = spec.substringBefore('-').trim()
      val b = spec.substringAfter('-', "").trim()
      val ok = when {
        a.isEmpty() && b.isNotEmpty() -> b.toLongOrNull()?.let { n -> start = (size - n).coerceAtLeast(0); end = size - 1; n > 0 } ?: false
        a.isNotEmpty() -> a.toLongOrNull()?.let { s0 ->
          start = s0
          end = if (b.isEmpty()) size - 1 else (b.toLongOrNull() ?: -1L).coerceAtMost(size - 1)
          true
        } ?: false
        else -> false
      }
      if (!ok || start >= size || end < start) {
        return reply(out, 416, "Range Not Satisfiable", "Content-Range: bytes */$size\r\n")
      }
      partial = true
    }
    val length = if (size == 0L) 0L else end - start + 1
    val head = StringBuilder()
      .append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
      .append("Content-Type: ").append(mime).append("\r\n")
      .append("Accept-Ranges: bytes\r\n")
      .append("Content-Length: ").append(length).append("\r\n")
      .apply { if (partial) append("Content-Range: bytes $start-$end/$size\r\n") }
      .append("Cache-Control: no-store\r\n")
      .append("Connection: close\r\n\r\n")
    out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
    if (method == "HEAD" || length == 0L) { out.flush(); return }

    var pos = start
    while (pos <= end && !closed) {
      val want = minOf(CHUNK.toLong(), end - pos + 1).toInt()
      val data = withReader { it.read(pos, want) }
      if (data.isEmpty()) break // file shrank on the PC
      try {
        out.write(data)
      } catch (_: SocketException) {
        return // the player closed this connection (seek or stop)
      }
      pos += data.size
    }
    out.flush()
  }

  /** Borrows a READ stream (opening up to [MAX_STREAMS]), runs [block], gives it back. */
  private fun <T> withReader(block: (Streams.RemoteFile) -> T): T {
    val r = borrow()
    var good = false
    try {
      val v = block(r)
      good = true
      return v
    } catch (e: IOException) {
      lastError = e
      throw e
    } finally {
      giveBack(r, good)
    }
  }

  private fun borrow(): Streams.RemoteFile {
    val deadline = System.currentTimeMillis() + 30_000
    poolLock.withLock {
      while (true) {
        if (closed) throw IOException("closed")
        idle.pollFirst()?.let { return it }
        if (all.size + opening < MAX_STREAMS) { opening++; break }
        val left = deadline - System.currentTimeMillis()
        if (left <= 0) throw IOException("busy")
        poolChanged.await(left, TimeUnit.MILLISECONDS)
      }
    }
    // Open outside the lock (network); count it in [all] once it exists.
    val r = try {
      Streams.RemoteFile.open(context, path)
    } catch (e: Exception) {
      poolLock.withLock { opening--; poolChanged.signalAll() }
      val io = e as? IOException ?: IOException(e)
      lastError = io
      throw io
    }
    poolLock.withLock {
      opening--
      if (closed) {
        r.close()
        throw IOException("closed")
      }
      all.add(r)
    }
    return r
  }

  private fun giveBack(r: Streams.RemoteFile, good: Boolean) {
    poolLock.withLock {
      if (good && !closed && !r.closed) {
        idle.addFirst(r)
      } else {
        // A failed or timed-out read leaves the stream out of step: never reuse it.
        all.remove(r)
        runCatching { r.close() }
      }
      poolChanged.signalAll()
    }
  }

  /** Request line + headers (up to 16 KB), or null if the client went away. */
  private fun readHead(input: InputStream): List<String>? {
    val buf = StringBuilder()
    var total = 0
    while (total < 16 * 1024) {
      val b = input.read()
      if (b < 0) return null
      total++
      buf.append(b.toChar())
      if (buf.endsWith("\r\n\r\n") || buf.endsWith("\n\n")) break
    }
    val lines = buf.lines().map { it.trimEnd('\r') }.filter { it.isNotEmpty() }
    return lines.ifEmpty { null }
  }

  private fun reply(out: BufferedOutputStream, code: Int, text: String, extra: String = "") {
    out.write("HTTP/1.1 $code $text\r\n${extra}Content-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
    out.flush()
  }

  override fun close() {
    if (closed) return
    closed = true
    runCatching { server.close() }
    synchronized(clients) { clients.toList() }.forEach { runCatching { it.close() } }
    val streams = poolLock.withLock {
      val l = all.toList()
      all.clear(); idle.clear()
      poolChanged.signalAll()
      l
    }
    // Closing a stream another thread is reading from makes that read fail, which ends it.
    streams.forEach { runCatching { it.close() } }
  }

  private companion object {
    const val CHUNK = 512 * 1024
    const val MAX_STREAMS = 3
    const val MAX_CLIENTS = 8
  }
}

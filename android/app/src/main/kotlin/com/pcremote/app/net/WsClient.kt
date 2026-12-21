package com.pcremote.app.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Minimal RFC 6455 binary WebSocket client with zero third-party dependencies. */
class WsClient(private val socket: Socket, private val inp: DataInputStream, private val out: OutputStream) {
  private val rng = SecureRandom()
  @Volatile var lastCloseCode: Int = 0
    private set

  fun sendBinary(data: ByteArray) {
    sendFrame(0x82, data)
  }

  private fun sendPong(data: ByteArray) {
    sendFrame(0x8A, data)
  }

  private fun sendFrame(opcode: Int, data: ByteArray) {
    val mask = ByteArray(4).also { rng.nextBytes(it) }
    val hdr = ByteArrayOutputStream(14)
    hdr.write(opcode)
    val len = data.size
    when {
      len < 126 -> hdr.write(0x80 or len)
      len <= 0xFFFF -> {
        hdr.write(0x80 or 126)
        hdr.write((len shr 8) and 0xFF)
        hdr.write(len and 0xFF)
      }
      else -> {
        hdr.write(0x80 or 127)
        val l = len.toLong()
        for (i in 7 downTo 0) hdr.write(((l ushr (i * 8)) and 0xFF).toInt())
      }
    }
    hdr.write(mask)
    val masked = ByteArray(len)
    for (i in 0 until len) masked[i] = (data[i].toInt() xor mask[i and 3].toInt()).toByte()
    synchronized(out) {
      out.write(hdr.toByteArray())
      out.write(masked)
      out.flush()
    }
  }

  fun readBinary(): ByteArray? {
    while (true) {
      val b0 = inp.readUnsignedByte()
      val b1 = inp.readUnsignedByte()
      val op = b0 and 0x0F
      val masked = (b1 and 0x80) != 0
      var len = (b1 and 0x7F).toLong()
      if (len == 126L) len = inp.readUnsignedShort().toLong()
      else if (len == 127L) len = inp.readLong()
      if (len < 0 || len > (16 shl 20)) throw IOException("ws frame too big")
      val mask = if (masked) ByteArray(4).also { inp.readFully(it) } else null
      val payload = ByteArray(len.toInt())
      inp.readFully(payload)
      if (mask != null) {
        for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
      }
      when (op) {
        0x08 -> {
          lastCloseCode = if (payload.size >= 2) {
            ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
          } else {
            1005
          }
          return null // close
        }
        0x09 -> sendPong(payload) // ping
        0x0A -> {} // pong
        0x01, 0x02 -> return payload
      }
    }
  }

  fun close() {
    runCatching { socket.close() }
  }

  companion object {
    fun normalizeUrl(urlStr: String): String {
      val trimmed = urlStr.trim()
      return when {
        trimmed.startsWith("https://", ignoreCase = true) -> "wss://" + trimmed.substring(8)
        trimmed.startsWith("http://", ignoreCase = true) -> "ws://" + trimmed.substring(7)
        else -> trimmed
      }
    }

    fun connect(urlStr: String, timeoutMs: Int = 6000): WsClient {
      val uri = URI(normalizeUrl(urlStr))
      val tls = uri.scheme.equals("wss", ignoreCase = true)
      val host = uri.host ?: throw IOException("bad url")
      val defaultPort = if (tls) 443 else 80
      val port = if (uri.port > 0) uri.port else defaultPort
      val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
      val hostHeader = if (port != defaultPort) "$host:$port" else host

      val raw = Socket()
      var sock: Socket = raw
      try {
        raw.tcpNoDelay = true
        raw.soTimeout = timeoutMs
        raw.connect(InetSocketAddress(host, port), timeoutMs)
        sock = if (tls) {
          val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, port, true) as SSLSocket
          ssl.soTimeout = timeoutMs
          ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
          ssl.startHandshake()
          if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
            throw IOException("TLS hostname verification failed for $host")
          }
          ssl
        } else raw

        val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val key = android.util.Base64.encodeToString(keyBytes, android.util.Base64.NO_WRAP)
        val req = "GET $path HTTP/1.1\r\n" +
          "Host: $hostHeader\r\n" +
          "Upgrade: websocket\r\n" +
          "Connection: Upgrade\r\n" +
          "Sec-WebSocket-Key: $key\r\n" +
          "Sec-WebSocket-Version: 13\r\n\r\n"
        val out = sock.getOutputStream()
        out.write(req.toByteArray(Charsets.US_ASCII))
        out.flush()

        val inp = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
        val hdr = StringBuilder()
        while (true) {
          val b = inp.read()
          if (b < 0) throw IOException("eof during ws handshake")
          hdr.append(b.toChar())
          if (hdr.endsWith("\r\n\r\n")) break
          if (hdr.length > 8192) throw IOException("ws header too large")
        }
        val statusLine = hdr.lineSequence().firstOrNull() ?: ""
        if (!statusLine.contains("101")) throw IOException("ws handshake failed: $statusLine")
        sock.soTimeout = 0
        return WsClient(sock, inp, out)
      } catch (e: Exception) {
        runCatching { sock.close() }
        runCatching { raw.close() }
        throw e
      }
    }
  }
}

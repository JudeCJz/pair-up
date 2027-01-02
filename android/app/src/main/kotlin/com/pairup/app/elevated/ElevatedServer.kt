package com.pairup.app.elevated

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sandboxed shell helper (runs as UID 2000 via `app_process`).
 *
 * Security model matching NectarLink:
 * - Binds strictly to loopback (127.0.0.1); never exposed on the network.
 * - Requires a 192-bit random hex token on every command (constant-time compare).
 * - Strict command allowlist only; never accepts arbitrary shell strings.
 */
object ElevatedServer {
  private val running = AtomicBoolean(true)
  private val workers = Executors.newCachedThreadPool()

  @JvmStatic
  fun main(args: Array<String>) {
    var port = 0
    var token = ""
    for (arg in args) {
      when {
        arg.startsWith("--port=") -> port = arg.removePrefix("--port=").toIntOrNull() ?: 0
        arg.startsWith("--token=") -> token = arg.removePrefix("--token=").trim()
      }
    }
    if (port !in 1024..65535 || token.length < 32) {
      System.err.println("ElevatedServer: invalid --port or --token")
      return
    }
    val expected = token.toByteArray(Charsets.UTF_8)
    val server = ServerSocket(port, 8, InetAddress.getLoopbackAddress())
    server.reuseAddress = true
    println("ElevatedServer ready on 127.0.0.1:$port uid=${myUid()}")

    try {
      while (running.get()) {
        val sock = try {
          server.accept()
        } catch (_: Exception) {
          break
        }
        if (!sock.inetAddress.isLoopbackAddress) {
          runCatching { sock.close() }
          continue
        }
        workers.execute { handleClient(sock, expected, server) }
      }
    } finally {
      runCatching { server.close() }
      workers.shutdownNow()
    }
  }

  private fun handleClient(sock: Socket, expectedToken: ByteArray, server: ServerSocket) {
    sock.soTimeout = 5_000
    try {
      val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
      val writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
      val line = reader.readLine()?.trim() ?: return
      val parts = line.split(' ', limit = 3)
      if (parts.size < 2) {
        reply(writer, "ERR BAD_REQ")
        return
      }
      val provided = parts[0].toByteArray(Charsets.UTF_8)
      if (!MessageDigest.isEqual(provided, expectedToken)) {
        reply(writer, "ERR AUTH")
        return
      }
      val cmd = parts[1].uppercase()
      val arg = parts.getOrNull(2)?.trim().orEmpty()
      val resp = dispatch(cmd, arg, server)
      reply(writer, resp)
    } catch (_: Exception) {
    } finally {
      runCatching { sock.close() }
    }
  }

  private fun reply(writer: BufferedWriter, msg: String) {
    writer.write(msg)
    writer.newLine()
    writer.flush()
  }

  private fun dispatch(cmd: String, arg: String, server: ServerSocket): String {
    return when (cmd) {
      "PING" -> "OK PONG ${myUid()}"
      "STOP" -> {
        running.set(false)
        runCatching { server.close() }
        "OK STOPPED"
      }
      "STATE" -> {
        val wifi = queryWifi()
        val bt = queryBluetooth()
        val loc = queryLocation()
        val hotspot = queryHotspot()
        "OK $wifi $bt $loc $hotspot"
      }
      "WIFI" -> when (arg) {
        "1" -> if (execOk("svc", "wifi", "enable") || execOk("cmd", "wifi", "set-wifi-enabled", "enabled")) "OK 1" else "ERR WIFI"
        "0" -> if (execOk("svc", "wifi", "disable") || execOk("cmd", "wifi", "set-wifi-enabled", "disabled")) "OK 0" else "ERR WIFI"
        else -> "ERR ARG"
      }
      "BT" -> when (arg) {
        "1" -> if (execOk("svc", "bluetooth", "enable") || execOk("cmd", "bluetooth_manager", "enable")) "OK 1" else "ERR BT"
        "0" -> if (execOk("svc", "bluetooth", "disable") || execOk("cmd", "bluetooth_manager", "disable")) "OK 0" else "ERR BT"
        else -> "ERR ARG"
      }
      "LOC" -> when (arg) {
        "1" -> if (execOk("settings", "put", "secure", "location_mode", "3")) "OK 1" else "ERR LOC"
        "0" -> if (execOk("settings", "put", "secure", "location_mode", "0")) "OK 0" else "ERR LOC"
        else -> "ERR ARG"
      }
      "HOTSPOT" -> when (arg) {
        "1" -> {
          val ok = execOk("cmd", "wifi", "start-tethering", "wifi") ||
            execOk("cmd", "connectivity", "start-tethering", "wifi") ||
            execOk("service", "call", "tethering", "4", "i32", "0")
          if (ok) "OK 1" else "ERR HOTSPOT"
        }
        "0" -> {
          val ok = execOk("cmd", "wifi", "stop-tethering") ||
            execOk("cmd", "connectivity", "stop-tethering", "wifi")
          if (ok) "OK 0" else "ERR HOTSPOT"
        }
        else -> "ERR ARG"
      }
      "DND" -> when (arg) {
        "1" -> if (execOk("cmd", "notification", "set_dnd", "priority") || execOk("settings", "put", "global", "zen_mode", "1")) "OK 1" else "ERR DND"
        "0" -> if (execOk("cmd", "notification", "set_dnd", "off") || execOk("settings", "put", "global", "zen_mode", "0")) "OK 0" else "ERR DND"
        else -> "ERR ARG"
      }
      "BRIGHT" -> {
        val v = arg.toIntOrNull()?.coerceIn(1, 255) ?: return "ERR ARG"
        val ok = execOk("settings", "put", "system", "screen_brightness_mode", "0") &&
          execOk("settings", "put", "system", "screen_brightness", v.toString())
        if (ok) "OK $v" else "ERR BRIGHT"
      }
      "AUTOBRIGHT" -> when (arg) {
        "1" -> if (execOk("settings", "put", "system", "screen_brightness_mode", "1")) "OK 1" else "ERR AUTOBRIGHT"
        "0" -> if (execOk("settings", "put", "system", "screen_brightness_mode", "0")) "OK 0" else "ERR AUTOBRIGHT"
        else -> "ERR ARG"
      }
      "VOL" -> {
        val p = arg.split(' ')
        val stream = p.getOrNull(0)?.toIntOrNull() ?: return "ERR ARG"
        val index = p.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 100) ?: return "ERR ARG"
        if (stream !in listOf(2, 3, 4, 5)) return "ERR ARG"
        val ok = execOk("cmd", "media_session", "volume", "--stream", stream.toString(), "--set", index.toString())
        if (ok) "OK $index" else "ERR VOL"
      }
      "KEY" -> {
        val code = arg.toIntOrNull() ?: return "ERR ARG"
        if (code !in 1..300) return "ERR ARG"
        if (execOk("input", "keyevent", code.toString())) "OK $code" else "ERR KEY"
      }
      "TYPE" -> {
        val decoded = runCatching {
          String(java.util.Base64.getDecoder().decode(arg), Charsets.UTF_8)
        }.getOrNull() ?: return "ERR ARG"
        if (decoded.isEmpty() || decoded.length > 1024) return "ERR ARG"
        // Escape % as %% first so literal % survives `input text`, then encode spaces as %s.
        val normalized = decoded.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        var ok = true
        for (i in lines.indices) {
          val line = lines[i]
          if (line.isNotEmpty()) {
            val safe = line.replace("%", "%%").replace(" ", "%s")
            // Prefer `cmd input text` (skips shell script wrapper on modern Android).
            val lineOk = execOk("cmd", "input", "text", safe) || execOk("input", "text", safe)
            ok = ok && lineOk
          }
          if (i < lines.lastIndex) {
            ok = ok && (execOk("cmd", "input", "keyevent", "66") || execOk("input", "keyevent", "66"))
          }
        }
        if (ok) "OK" else "ERR TYPE"
      }
      else -> "ERR UNKNOWN"
    }
  }

  private fun queryWifi(): Int {
    val out = execOut("settings", "get", "global", "wifi_on")?.trim()
    return if (out != null && out != "0" && out != "null") 1 else 0
  }

  private fun queryBluetooth(): Int {
    val out = execOut("settings", "get", "global", "bluetooth_on")?.trim()
    return if (out != null && out != "0" && out != "null") 1 else 0
  }

  private fun queryLocation(): Int {
    val out = execOut("settings", "get", "secure", "location_mode")?.trim()
    return if (out != null && out != "0" && out != "null") 1 else 0
  }

  private fun queryHotspot(): Int {
    val out = execOut("cmd", "wifi", "status").orEmpty()
    return if (out.contains("AP enabled", ignoreCase = true) || out.contains("SoftApState: ENABLED", ignoreCase = true)) 1 else 0
  }

  private fun myUid(): String = execOut("id", "-u")?.trim() ?: "?"

  private fun execOk(vararg cmd: String): Boolean {
    return runCatching {
      val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
      p.inputStream.bufferedReader().use { it.readText() }
      p.waitFor() == 0
    }.getOrDefault(false)
  }

  private fun execOut(vararg cmd: String): String? {
    return runCatching {
      val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
      val text = p.inputStream.bufferedReader().use { it.readText() }
      p.waitFor()
      text
    }.getOrNull()
  }
}

package com.pairup.app.elevated

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * Manages the loopback-only Elevated helper (`ElevatedServer`) running as UID 2000 (shell).
 *
 * Mirrors NectarLink's security design: random 192-bit token stored in private app prefs,
 * strict loopback TCP, allowlisted commands only.
 */
object ElevatedClient {
  private const val PREFS = "pairup_elevated"
  private const val KEY_PORT = "port"
  private const val KEY_TOKEN = "token"
  private const val DEFAULT_PORT = 39147

  data class Status(
    val running: Boolean = false,
    val uid: String = "",
    val wifi: Boolean = false,
    val bt: Boolean = false,
    val location: Boolean = false,
    val hotspot: Boolean = false,
    val lastError: String = "",
  )

  private val _status = MutableStateFlow(Status())
  val status: StateFlow<Status> = _status

  @Volatile private var port: Int = DEFAULT_PORT
  @Volatile private var token: String = ""
  @Volatile private var lastDownCheckMs: Long = 0L

  private fun ensureConfig(context: Context) {
    if (token.length >= 32) return
    val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val savedPort = sp.getInt(KEY_PORT, DEFAULT_PORT)
    var savedToken = sp.getString(KEY_TOKEN, null).orEmpty()
    if (savedToken.length < 32) {
      val bytes = ByteArray(24) // 192-bit token
      SecureRandom().nextBytes(bytes)
      savedToken = bytes.joinToString("") { "%02x".format(it) }
      sp.edit().putInt(KEY_PORT, savedPort).putString(KEY_TOKEN, savedToken).apply()
    }
    port = savedPort
    token = savedToken
  }

  /** Builds the exact shell command run as UID 2000 (via ADB Wireless Debugging, USB ADB, or Root). */
  fun launchShellCommand(context: Context): String {
    ensureConfig(context)
    val apk = context.applicationInfo.sourceDir
    return "CLASSPATH=\"$apk\" setsid app_process / ${ElevatedServer::class.java.name} --port=$port --token=$token </dev/null >/dev/null 2>&1 &"
  }

  /** Ready-to-copy `adb shell` command for starting the helper from a PC or Wireless Debugging. */
  fun adbCommand(context: Context): String = "adb shell '${launchShellCommand(context)}'"

  /** Returns true if the helper is currently reachable on loopback and accepts our token. */
  fun refresh(context: Context, force: Boolean = true): Status {
    ensureConfig(context)
    val now = System.currentTimeMillis()
    if (!force && !_status.value.running && now - lastDownCheckMs < 30_000L) {
      return _status.value
    }
    val ping = send("PING")
    if (ping == null || !ping.startsWith("OK PONG")) {
      lastDownCheckMs = now
      val s = _status.value.copy(running = false, uid = "")
      _status.value = s
      return s
    }
    lastDownCheckMs = 0L
    val uid = ping.removePrefix("OK PONG").trim()
    val state = send("STATE")
    var wifi = _status.value.wifi
    var bt = _status.value.bt
    var loc = _status.value.location
    var hs = _status.value.hotspot
    if (state != null && state.startsWith("OK ")) {
      val parts = state.removePrefix("OK ").trim().split(' ')
      if (parts.size >= 4) {
        wifi = parts[0] == "1"
        bt = parts[1] == "1"
        loc = parts[2] == "1"
        hs = parts[3] == "1"
      }
    }
    val s = Status(
      running = true,
      uid = uid,
      wifi = wifi,
      bt = bt,
      location = loc,
      hotspot = hs,
      lastError = "",
    )
    _status.value = s
    return s
  }

  /** Starts the helper via `su` (drops to shell UID 2000 first when supported, like NectarLink). */
  fun startWithRoot(context: Context): Boolean {
    ensureConfig(context)
    val cmd = launchShellCommand(context)
    val started = runCatching {
      val p = ProcessBuilder("su", "2000", "-c", cmd).redirectErrorStream(true).start()
      p.waitFor() == 0
    }.getOrDefault(false) || runCatching {
      val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
      p.waitFor() == 0
    }.getOrDefault(false)
    if (!started) {
      _status.value = _status.value.copy(lastError = "Root access denied or not available")
      return false
    }
    Thread.sleep(250)
    val st = refresh(context)
    if (!st.running) {
      _status.value = st.copy(lastError = "Helper did not start")
    }
    return st.running
  }

  fun stop(context: Context) {
    ensureConfig(context)
    send("STOP")
    _status.value = _status.value.copy(running = false, uid = "")
  }

  fun setWifi(context: Context, on: Boolean): Boolean = toggle(context, "WIFI", on)
  fun setBluetooth(context: Context, on: Boolean): Boolean = toggle(context, "BT", on)
  fun setLocation(context: Context, on: Boolean): Boolean = toggle(context, "LOC", on)
  fun setHotspot(context: Context, on: Boolean): Boolean = toggle(context, "HOTSPOT", on)
  fun setDnd(context: Context, on: Boolean): Boolean = toggle(context, "DND", on)
  fun setAutoBrightness(context: Context, on: Boolean): Boolean = toggle(context, "AUTOBRIGHT", on)

  fun setBrightness(context: Context, value0to255: Int): Boolean {
    ensureConfig(context)
    val resp = send("BRIGHT ${value0to255.coerceIn(1, 255)}")
    return resp != null && resp.startsWith("OK ")
  }

  fun setVolumeIndex(context: Context, stream: Int, index: Int): Boolean {
    ensureConfig(context)
    val resp = send("VOL $stream ${index.coerceAtLeast(0)}")
    return resp != null && resp.startsWith("OK ")
  }

  fun sendKey(context: Context, keyCode: Int): Boolean {
    ensureConfig(context)
    val resp = send("KEY ${keyCode.coerceIn(1, 300)}")
    return resp != null && resp.startsWith("OK ")
  }

  fun typeText(context: Context, text: String): Boolean {
    if (text.isEmpty()) return true
    ensureConfig(context)
    val clipped = if (text.length > 1024) text.substring(0, 1024) else text
    val b64 = java.util.Base64.getEncoder().withoutPadding().encodeToString(clipped.toByteArray(Charsets.UTF_8))
    val resp = send("TYPE $b64")
    return resp != null && resp.startsWith("OK")
  }

  private fun toggle(context: Context, name: String, on: Boolean): Boolean {
    ensureConfig(context)
    val resp = send("$name ${if (on) 1 else 0}")
    val ok = resp != null && resp.startsWith("OK ")
    if (!ok) {
      _status.value = _status.value.copy(lastError = resp ?: "Elevated helper not running")
    }
    return ok
  }

  private fun send(command: String): String? {
    if (token.length < 32) return null
    return runCatching {
      Socket().use { sock ->
        sock.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 450)
        sock.soTimeout = 1_500
        val w = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
        val r = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
        w.write("$token $command")
        w.newLine()
        w.flush()
        r.readLine()?.trim()
      }
    }.getOrNull()
  }
}

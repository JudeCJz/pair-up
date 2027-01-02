package com.pairup.app.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.pairup.app.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * App updates from GitHub releases (same repo as desktop/src/update.rs). The download must match the
 * SHA-256 GitHub publishes, and Android itself only installs it when it is signed with the same
 * key as this app and the user confirms.
 */
object Updater {
  private const val REPO = "JudeCJz/pair-up"
  private const val ASSET = "PairUp.apk"
  private const val EVERY_MS = 12 * 3600_000L
  private const val HINT_EVERY_MS = 5 * 60_000L
  private const val MAX_APK_BYTES = 128L * 1024 * 1024
  private const val ACTION_INSTALL_RESULT = "com.pairup.app.UPDATE_INSTALL_RESULT"

  private class RangeUnsatisfiableException : IOException("HTTP 416")

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  @Volatile private var lastHintCheck = 0L
  @Volatile private var installReceiverRegistered = false

  data class Release(val version: String, val url: String, val sha256: String)

  sealed interface State {
    data object Idle : State
    data object Checking : State
    /** A manual check found nothing newer, or couldn't look. */
    data class Message(val text: String) : State
    data class Available(val release: Release) : State
    data class Downloading(val release: Release, val percent: Int) : State
  }

  private val _state = MutableStateFlow<State>(State.Idle)
  val state: StateFlow<State> = _state.asStateFlow()

  fun dismiss(skip: Release? = null) {
    if (skip != null) com.pairup.app.App.instance.prefs.updateSkipped = skip.version
    _state.value = State.Idle
  }

  /** True when the active network is unmetered (e.g. Wi-Fi). */
  private fun isUnmetered(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val net = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(net) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
  }

  /** On app start: twice a day at most on unmetered networks, silent unless a newer unskipped version exists. */
  suspend fun autoCheck() {
    val app = com.pairup.app.App.instance
    val prefs = app.prefs
    if (!prefs.autoUpdate.value || System.currentTimeMillis() - prefs.updateCheckedAt < EVERY_MS || _state.value != State.Idle) return
    if (!isUnmetered(app)) return
    val r = runCatching { latest() }.getOrNull() ?: return
    prefs.updateCheckedAt = System.currentTimeMillis()
    if (newer(r.version, BuildConfig.VERSION_NAME) && r.version != prefs.updateSkipped) _state.value = State.Available(r)
  }

  /**
   * The paired PC saw [version] on GitHub. Only a hint: this phone checks GitHub itself and
   * ignores anything older, skipped, or already checked recently.
   */
  fun onHint(version: String) {
    val app = com.pairup.app.App.instance
    val prefs = app.prefs
    if (!prefs.autoUpdate.value || _state.value != State.Idle) return
    if (!newer(version, BuildConfig.VERSION_NAME) || version == prefs.updateSkipped) return
    if (!isUnmetered(app)) return
    val now = SystemClock.elapsedRealtime()
    if (lastHintCheck != 0L && now - lastHintCheck < HINT_EVERY_MS) return
    lastHintCheck = now
    scope.launch {
      val r = runCatching { latest() }.getOrNull() ?: return@launch
      prefs.updateCheckedAt = System.currentTimeMillis()
      if (newer(r.version, BuildConfig.VERSION_NAME) && r.version != prefs.updateSkipped && _state.value == State.Idle) {
        _state.value = State.Available(r)
      }
    }
  }

  suspend fun check() {
    _state.value = State.Checking
    _state.value = try {
      val r = latest()
      if (newer(r.version, BuildConfig.VERSION_NAME)) State.Available(r) else State.Message("You have the newest version")
    } catch (e: Exception) {
      State.Message("Couldn't check for updates")
    }
  }

  private fun open(url: String, rangeStart: Long = 0L): HttpURLConnection =
    (URL(url).openConnection() as HttpURLConnection).apply {
      connectTimeout = 10_000
      readTimeout = 20_000
      setRequestProperty("User-Agent", "PairUp")
      if (rangeStart > 0L) setRequestProperty("Range", "bytes=$rangeStart-")
      val code = responseCode
      if (rangeStart > 0L && code == 416) { // HTTP_RANGE_NOT_SATISFIABLE
        disconnect()
        throw RangeUnsatisfiableException()
      }
      val ok = code == HttpURLConnection.HTTP_OK || (rangeStart > 0L && code == HttpURLConnection.HTTP_PARTIAL)
      if (!ok) {
        disconnect()
        throw IOException("HTTP $code")
      }
    }

  private suspend fun latest(): Release = withContext(Dispatchers.IO) {
    val c = open("https://api.github.com/repos/$REPO/releases/latest")
    val o = try { JSONObject(c.inputStream.bufferedReader().use { it.readText() }) } finally { c.disconnect() }
    val assets = o.getJSONArray("assets")
    val a = (0 until assets.length()).map { assets.getJSONObject(it) }.first { it.getString("name") == ASSET }
    val url = a.getString("browser_download_url")
    val sha = a.optString("digest").removePrefix("sha256:").lowercase()
    if (!url.startsWith("https://github.com/$REPO/releases/download/") || sha.length != 64) throw IOException("unexpected release")
    Release(o.getString("tag_name").trimStart('v'), url, sha)
  }

  /** Downloads, verifies and hands the APK to Android's PackageInstaller. */
  suspend fun install(context: Context, r: Release) {
    val app = context.applicationContext
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !app.packageManager.canRequestPackageInstalls()) {
      val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${app.packageName}".toUri())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      runCatching { app.startActivity(settings) }
      _state.value = State.Message("Allow installing updates for Pair Up, then tap Update again.")
      return
    }
    _state.value = State.Downloading(r, 0)
    try {
      val apk = withContext(Dispatchers.IO) { download(app, r) }
      withContext(Dispatchers.IO) { commitInstall(app, apk) }
    } catch (e: Exception) {
      _state.value = State.Message("The update couldn't be downloaded. Nothing was changed.")
    }
  }

  private fun ensureInstallReceiver(app: Context) {
    if (installReceiverRegistered) return
    synchronized(this) {
      if (installReceiverRegistered) return
      val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
          when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
              @Suppress("DEPRECATION")
              val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
              } else {
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
              }
              if (confirm != null) {
                _state.value = State.Idle
                runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
              }
            }
            PackageInstaller.STATUS_SUCCESS -> _state.value = State.Idle
            else -> _state.value = State.Message("The update couldn't be installed. Nothing was changed.")
          }
        }
      }
      ContextCompat.registerReceiver(app, receiver, IntentFilter(ACTION_INSTALL_RESULT), ContextCompat.RECEIVER_NOT_EXPORTED)
      installReceiverRegistered = true
    }
  }

  private fun commitInstall(app: Context, apk: File) {
    ensureInstallReceiver(app)
    val installer = app.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
      setSize(apk.length())
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
      }
    }
    val sessionId = installer.createSession(params)
    try {
      installer.openSession(sessionId).use { session ->
        apk.inputStream().use { inp ->
          session.openWrite("pairup-update", 0, apk.length()).use { out ->
            inp.copyTo(out, 64 * 1024)
            session.fsync(out)
          }
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
          PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(
          app,
          sessionId,
          Intent(ACTION_INSTALL_RESULT).setPackage(app.packageName),
          flags,
        )
        session.commit(pi.intentSender)
      }
    } catch (e: Exception) {
      runCatching { installer.abandonSession(sessionId) }
      throw e
    }
  }

  private fun download(context: Context, r: Release): File {
    val dir = File(context.cacheDir, "pc-open").apply { mkdirs() }
    val finalFile = File(dir, "PairUp-update.apk")
    val partName = "PairUp-update-${r.sha256.take(16)}.apk.part"
    val part = File(dir, partName)
    // Remove stale partial files belonging to older releases.
    dir.listFiles()?.filter { it.name.startsWith("PairUp-update-") && it.name.endsWith(".apk.part") && it.name != partName }
      ?.forEach { it.delete() }

    val existing = if (part.isFile && part.length() in 1 until MAX_APK_BYTES) part.length() else 0L
    if (part.exists() && existing == 0L) part.delete()

    val c = try {
      open(r.url, rangeStart = existing)
    } catch (_: RangeUnsatisfiableException) {
      // Partial file may already be complete; verify first, otherwise restart from 0.
      if (existing > 0L && sha256(part) == r.sha256) {
        if (finalFile.exists()) finalFile.delete()
        if (!part.renameTo(finalFile)) {
          part.copyTo(finalFile, overwrite = true)
          part.delete()
        }
        return finalFile
      }
      part.delete()
      open(r.url, rangeStart = 0L)
    }
    try {
      val resumed = part.exists() && existing > 0L && c.responseCode == HttpURLConnection.HTTP_PARTIAL
      val startOffset = if (resumed) existing else 0L
      val bodyLen = c.contentLengthLong
      val total = if (bodyLen > 0L) startOffset + bodyLen else 0L
      if (total > MAX_APK_BYTES) {
        part.delete()
        throw IOException("APK too large")
      }
      var done = startOffset
      c.inputStream.use { inp ->
        FileOutputStream(part, resumed).use { out ->
          val buf = ByteArray(64 * 1024)
          while (true) {
            val n = inp.read(buf)
            if (n < 0) break
            done += n
            if (done > MAX_APK_BYTES) {
              part.delete()
              throw IOException("APK too large")
            }
            out.write(buf, 0, n)
            if (total > 0L) _state.value = State.Downloading(r, (done * 100 / total).toInt().coerceIn(0, 100))
          }
        }
      }
    } finally {
      c.disconnect()
    }
    if (sha256(part) != r.sha256) {
      part.delete()
      throw IOException("damaged download")
    }
    if (finalFile.exists()) finalFile.delete()
    if (!part.renameTo(finalFile)) {
      part.copyTo(finalFile, overwrite = true)
      part.delete()
    }
    return finalFile
  }

  private fun sha256(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { inp ->
      val buf = ByteArray(64 * 1024)
      while (true) {
        val n = inp.read(buf)
        if (n < 0) break
        md.update(buf, 0, n)
      }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
  }

  internal fun newer(a: String, than: String): Boolean {
    val x = a.split('.').map { it.toIntOrNull() ?: return false }
    val y = than.split('.').map { it.toIntOrNull() ?: return false }
    for (i in 0 until maxOf(x.size, y.size)) {
      val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
      if (d != 0) return d > 0
    }
    return false
  }
}

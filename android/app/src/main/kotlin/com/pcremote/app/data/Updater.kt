package com.pcremote.app.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.pcremote.app.BuildConfig
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * App updates from GitHub releases (same repo as desktop/src/update.rs). The download must match the
 * SHA-256 GitHub publishes, and Android itself only installs it when it is signed with the same
 * key as this app and the user confirms.
 */
object Updater {
  private const val REPO = "JudeCJz/pc-remote"
  private const val ASSET = "PCRemote.apk"
  private const val EVERY_MS = 12 * 3600_000L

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
    if (skip != null) com.pcremote.app.App.instance.prefs.updateSkipped = skip.version
    _state.value = State.Idle
  }

  /** On app start: twice a day at most, silent unless there is a version the user hasn't skipped. */
  suspend fun autoCheck() {
    val prefs = com.pcremote.app.App.instance.prefs
    if (!prefs.autoUpdate.value || System.currentTimeMillis() - prefs.updateCheckedAt < EVERY_MS || _state.value != State.Idle) return
    val r = runCatching { latest() }.getOrNull() ?: return
    prefs.updateCheckedAt = System.currentTimeMillis()
    if (newer(r.version, BuildConfig.VERSION_NAME) && r.version != prefs.updateSkipped) _state.value = State.Available(r)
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

  private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
    connectTimeout = 10_000
    readTimeout = 20_000
    setRequestProperty("User-Agent", "PCRemote")
    if (responseCode != 200) { disconnect(); throw IOException("HTTP $responseCode") }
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

  /** Downloads, checks and hands the APK to Android's installer. */
  suspend fun install(context: Context, r: Release) {
    _state.value = State.Downloading(r, 0)
    try {
      val apk = withContext(Dispatchers.IO) { download(context, r) }
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.pcfiles", apk)
      context.startActivity(
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
          .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
      )
      _state.value = State.Idle
    } catch (e: Exception) {
      _state.value = State.Message("The update couldn't be downloaded. Nothing was changed.")
    }
  }

  private fun download(context: Context, r: Release): File {
    val file = File(File(context.cacheDir, "pc-open").apply { mkdirs() }, "PCRemote-update.apk")
    val md = MessageDigest.getInstance("SHA-256")
    val c = open(r.url)
    try {
      val total = c.contentLengthLong
      var done = 0L
      c.inputStream.use { inp ->
        file.outputStream().use { out ->
          val buf = ByteArray(64 * 1024)
          while (true) {
            val n = inp.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
            out.write(buf, 0, n)
            done += n
            if (total > 0) _state.value = State.Downloading(r, (done * 100 / total).toInt())
          }
        }
      }
    } finally {
      c.disconnect()
    }
    if (md.digest().joinToString("") { "%02x".format(it) } != r.sha256) {
      file.delete()
      throw IOException("damaged download")
    }
    return file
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

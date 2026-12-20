package com.pcremote.app

import android.app.Application
import com.pcremote.app.data.Prefs
import com.pcremote.app.net.Connection
import com.pcremote.app.net.LinkState
import kotlinx.coroutines.launch

/** App-wide singletons: one connection, one settings store. */
class App : Application() {
  lateinit var prefs: Prefs
    private set
  lateinit var conn: Connection
    private set

  override fun onCreate() {
    super.onCreate()
    instance = this
    conn = Connection(this)
    // Load the Nothing fonts off the main thread so the first screen doesn't wait on file IO.
    Thread({ com.pcremote.app.ui.NothingFonts.warm() }, "fonts").start()
    prefs = Prefs(this)
    // Keep the PC sound widget in step with the app: red while the phone plays PC sound.
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    scope.launch { SpeakerService.state.collect { com.pcremote.app.widget.SpeakerWidget.update(this@App) } }
    // Keep all home-screen widgets hidden (transparent) when disconnected, visible when connected.
    scope.launch {
      var wasOnline: Boolean? = null
      conn.state.collect { st ->
        val online = st is LinkState.Online
        if (wasOnline != online) {
          wasOnline = online
          com.pcremote.app.widget.Widgets.updateAll(this@App)
        }
      }
    }
    // 1.4.1 dropped the Power, Clipboard, PC status, Screenshot and Now playing widgets: clear the
    // cached PC status / song they left behind (once; harmless when already gone).
    Thread({ forgetRemovedData() }, "cleanup").start()
  }

  private fun forgetRemovedData() = runCatching {
    val done = "removedDataCleared141"
    val sp = getSharedPreferences("pcremote", MODE_PRIVATE)
    if (sp.getBoolean(done, false)) return@runCatching
    for (name in listOf("stats_widget", "now_widget")) getSharedPreferences(name, MODE_PRIVATE).edit().clear().apply()
    // "My layouts" was removed too: its saved pads are no longer used.
    java.io.File(filesDir, "layouts.json").delete()
    sp.edit().putBoolean(done, true).apply()
  }

  companion object {
    lateinit var instance: App
      private set
  }
}

/** Connects to a paired PC with its encryption key (no-op for an unencrypted, old pairing). */
fun Connection.start(pc: com.pcremote.app.data.SavedPc) {
  val key = pc.key ?: return
  start(pc.host, pc.token, key)
}

package com.pairup.app

import android.app.Application
import com.pairup.app.data.Prefs
import com.pairup.app.net.Connection
import com.pairup.app.net.LinkState
import kotlinx.coroutines.launch

/** App-wide singletons: one connection, one settings store. */
class App : Application() {
  lateinit var prefs: Prefs
    private set
  lateinit var conn: Connection
    private set

  /** Screens of the app on display that use [conn]. */
  private var screens = 0

  fun screenStarted() {
    screens++
    prefs.pc.value?.let { conn.start(it) }
  }

  /** The last one ends the connection; from the air pad to the app it goes on. */
  fun screenStopped() {
    if (--screens <= 0) { screens = 0; conn.stop() }
  }

  @Volatile var pcReachable: Boolean = false

  override fun onCreate() {
    super.onCreate()
    instance = this
    conn = Connection(this)
    com.pairup.app.ui.ClickSound.init(this)
    // Load the Nothing fonts off the main thread so the first screen doesn't wait on file IO.
    Thread({ com.pairup.app.ui.NothingFonts.warm() }, "fonts").start()
    prefs = Prefs(this)
    // Keep the PC sound widget in step with the app: red while the phone plays PC sound.
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    scope.launch { SpeakerService.state.collect { com.pairup.app.widget.SpeakerWidget.update(this@App) } }
    // Keep all home-screen widgets hidden (transparent) when disconnected, visible when connected.
    // Preserve reachability across LinkState.Idle caused by MainActivity.onStop() when leaving the app.
    scope.launch {
      var wasConnected: Boolean? = null
      conn.state.collect { st ->
        val connected = when (st) {
          is LinkState.Online -> true
          is LinkState.Lost, is LinkState.Unauthorized -> false
          is LinkState.Idle, is LinkState.Connecting ->
            if (prefs.pc.value == null) false else pcReachable
        }
        pcReachable = connected
        if (wasConnected != connected) {
          wasConnected = connected
          com.pairup.app.widget.Widgets.updateAll(this@App)
        }
      }
    }
    // 1.4.1 dropped the Power, Clipboard, PC status, Screenshot and Now playing widgets: clear the
    // cached PC status / song they left behind (once; harmless when already gone).
    Thread({ forgetRemovedData() }, "cleanup").start()
  }

  private fun forgetRemovedData() = runCatching {
    val sp = getSharedPreferences("pairup", MODE_PRIVATE)
    val done = "removedDataCleared141"
    if (!sp.getBoolean(done, false)) {
      for (name in listOf("stats_widget", "now_widget")) getSharedPreferences(name, MODE_PRIVATE).edit().clear().apply()
      // "My layouts" was removed too: its saved pads are no longer used.
      java.io.File(filesDir, "layouts.json").delete()
      sp.edit().putBoolean(done, true).apply()
    }
    val doneLayouts = "gamepadLayoutsCleared180"
    if (!sp.getBoolean(doneLayouts, false)) {
      for (name in listOf("gamepad_profiles", "gamepad_layout")) getSharedPreferences(name, MODE_PRIVATE).edit().clear().apply()
      sp.edit().putBoolean(doneLayouts, true).apply()
    }
  }

  companion object {
    lateinit var instance: App
      private set
  }
}

/** Connects to a paired PC with its encryption key (no-op for an unencrypted, old pairing). */
fun Connection.start(pc: com.pairup.app.data.SavedPc) {
  val key = pc.key ?: return
  start(pc.host, pc.token, key)
}

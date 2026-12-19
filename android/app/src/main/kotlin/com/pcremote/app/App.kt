package com.pcremote.app

import android.app.Application
import com.pcremote.app.data.LayoutStore
import com.pcremote.app.data.Prefs
import com.pcremote.app.net.Connection
import kotlinx.coroutines.launch

/** App-wide singletons: one connection, one settings store, one layout store. */
class App : Application() {
  lateinit var prefs: Prefs
    private set
  lateinit var layouts: LayoutStore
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
    layouts = LayoutStore(this)
    // Keep widgets in step with the app: speaker on/off, and fresh PC stats whenever the app has them.
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    scope.launch { SpeakerService.state.collect { com.pcremote.app.widget.SpeakerWidget.update(this@App) } }
    scope.launch {
      conn.stats.collect { s ->
        if (s != null) {
          com.pcremote.app.widget.StatsWidget.save(this@App, s)
          com.pcremote.app.widget.StatsWidget.update(this@App)
        }
      }
    }
    // v1.4 W: the Now playing widget follows the media info the app's connection receives.
    scope.launch {
      conn.media.collect { m ->
        if (m != null) {
          com.pcremote.app.widget.NowPlayingWidget.save(this@App, m)
          com.pcremote.app.widget.NowPlayingWidget.update(this@App)
        }
      }
    }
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

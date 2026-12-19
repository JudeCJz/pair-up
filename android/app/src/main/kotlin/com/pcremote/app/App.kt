package com.pcremote.app

import android.app.Application
import com.pcremote.app.data.LayoutStore
import com.pcremote.app.data.Prefs
import com.pcremote.app.net.Connection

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
    prefs = Prefs(this)
    layouts = LayoutStore(this)
  }

  companion object {
    lateinit var instance: App
      private set
  }
}

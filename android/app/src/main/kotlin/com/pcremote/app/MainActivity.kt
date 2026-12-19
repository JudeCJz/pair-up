package com.pcremote.app

import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.pcremote.app.net.QrLink
import com.pcremote.app.net.QrPairing
import kotlinx.coroutines.launch
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.pcremote.app.ui.AppRoot
import com.pcremote.app.ui.PcRemoteTheme

/** Lets a screen claim the phone's volume buttons (e.g. "next slide") while it is visible. */
object VolumeKeys {
  /** Called with +1 for volume up, -1 for volume down. */
  @Volatile var handler: ((Int) -> Unit)? = null
}

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Portrait for the remote screens; the gamepad switches to landscape itself.
    // (In landscape the top and bottom bars would leave almost no room for the keys.)
    requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
    enableEdgeToEdge()
    setContent {
      val s by App.instance.prefs.settings.collectAsState()
      PcRemoteTheme(s.theme) { AppRoot() }
    }
    handleQr(intent)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    handleQr(intent)
  }

  /** Opened by scanning the PC's QR code with the camera: pair right away, no PIN. */
  private fun handleQr(intent: Intent?) {
    val link = QrLink.parse(intent?.data) ?: return
    intent?.data = null // don't pair again on rotation / recreation
    lifecycleScope.launch { QrPairing.pair(this@MainActivity, link) }
  }

  // Connect only while the app is on screen: nothing runs in the background, so no battery drain.
  override fun onStart() {
    super.onStart()
    App.instance.prefs.pc.value?.let { App.instance.conn.start(it) }
  }

  override fun onStop() {
    super.onStop()
    App.instance.conn.stop()
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    val h = VolumeKeys.handler
    val dir = when (event.keyCode) {
      KeyEvent.KEYCODE_VOLUME_UP -> 1
      KeyEvent.KEYCODE_VOLUME_DOWN -> -1
      else -> 0
    }
    if (h != null && dir != 0) {
      if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) h(dir)
      return true
    }
    return super.dispatchKeyEvent(event)
  }
}

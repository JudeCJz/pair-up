package com.pairup.app

import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.pairup.app.net.QrLink
import com.pairup.app.net.QrPairing
import kotlinx.coroutines.launch
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.pairup.app.ui.AppRoot
import com.pairup.app.ui.PairUpTheme

/** Lets a screen claim the phone's volume buttons (e.g. "next slide") while it is visible. */
object VolumeKeys {
  /** Called with +1 for volume up, -1 for volume down. */
  @Volatile var handler: ((Int) -> Unit)? = null
}

class MainActivity : ComponentActivity() {
  // v1.4 A: "Lock the app" (fingerprint / screen lock); see ui/AppLock.kt.
  private lateinit var appLock: com.pairup.app.ui.AppLockController
  private lateinit var deviceAuth: com.pairup.app.actions.DeviceAuth

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    appLock = com.pairup.app.ui.AppLockController(this, savedInstanceState) // v1.4 A
    deviceAuth = com.pairup.app.actions.DeviceAuth(this)
    // Portrait for the remote screens; the gamepad switches to landscape itself.
    // (In landscape the top and bottom bars would leave almost no room for the keys.)
    requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
    enableEdgeToEdge()
    val bestMode = if (android.os.Build.VERSION.SDK_INT >= 30) {
      display?.supportedModes?.maxByOrNull { it.refreshRate }
    } else {
      @Suppress("DEPRECATION")
      windowManager.defaultDisplay?.supportedModes?.maxByOrNull { it.refreshRate }
    }
    if (bestMode != null) {
      window.attributes = window.attributes.apply { preferredDisplayModeId = bestMode.modeId }
    }
    setContent {
      val s by App.instance.prefs.settings.collectAsState()
      // v1.4 A: while locked the app isn't composed at all (no dialogs or streams behind the
      // lock); the state holder brings its screens and tabs back after unlocking.
      val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
      PairUpTheme(s.theme) {
        if (appLock.locked) com.pairup.app.ui.AppLockScreen(onUnlock = appLock::unlock)
        else holder.SaveableStateProvider("app") {
          androidx.compose.foundation.layout.Box {
            AppRoot()
            com.pairup.app.ui.UndoHost(androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
          }
        }
      }
    }
    handleQr(intent)
  }

  // v1.4 A
  override fun onResume() {
    super.onResume()
    appLock.onResume()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    appLock.onSaveInstanceState(outState)
  }
  // /v1.4 A

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    handleQr(intent)
  }

  /** Opened by scanning the PC's QR code with the camera: pair right away, no PIN. */
  private fun handleQr(intent: Intent?) {
    com.pairup.app.tasks.ExtraScreens.handleIntent(intent) // v1.4 B: extra "open" = "tasks" opens the task manager
    val link = QrLink.parse(intent?.data) ?: return
    intent?.data = null // don't pair again on rotation / recreation
    lifecycleScope.launch { QrPairing.pair(this@MainActivity, link) }
  }

  // Connect only while the app is on screen: nothing runs in the background, so no battery drain.
  fun promptAuth(title: String, subtitle: String? = null, onResult: (com.pairup.app.actions.DeviceAuth.Result) -> Unit) {
    deviceAuth.prompt(title, subtitle, onResult)
  }

  override fun onStart() {
    super.onStart()
    appLock.onStart() // v1.4 A
    App.instance.screenStarted()
  }

  override fun onStop() {
    super.onStop()
    appLock.onStop() // v1.4 A
    App.instance.screenStopped()
  }

  // Lint's RestrictedApi here is a known false positive: androidx.core's ComponentActivity marks its
  // own override of this public Activity method as library-internal. Overriding it is fine.
  // Volume keys go to [VolumeKeys.handler] (the Slides page in the More tab) before any view sees them.
  @android.annotation.SuppressLint("RestrictedApi")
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

  override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
    val root = window.decorView
    com.pairup.app.ui.ClickSound.touch(root, ev, beforeViews = true)
    val handled = super.dispatchTouchEvent(ev)
    com.pairup.app.ui.ClickSound.touch(root, ev, beforeViews = false)
    return handled
  }
}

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
  // v1.4 A: "Lock the app" (fingerprint / screen lock); see ui/AppLock.kt.
  private lateinit var appLock: com.pcremote.app.ui.AppLockController
  private lateinit var deviceAuth: com.pcremote.app.actions.DeviceAuth
  private var tapDownX = 0f
  private var tapDownY = 0f
  private var tapDownAt = 0L
  private val tapSlopPx by lazy { android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat() }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    appLock = com.pcremote.app.ui.AppLockController(this, savedInstanceState) // v1.4 A
    deviceAuth = com.pcremote.app.actions.DeviceAuth(this)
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
      PcRemoteTheme(s.theme) {
        if (appLock.locked) com.pcremote.app.ui.AppLockScreen(onUnlock = appLock::unlock)
        else holder.SaveableStateProvider("app") { AppRoot() }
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
    com.pcremote.app.tasks.ExtraScreens.handleIntent(intent) // v1.4 B: extra "open" = "tasks" opens the task manager
    val link = QrLink.parse(intent?.data) ?: return
    intent?.data = null // don't pair again on rotation / recreation
    lifecycleScope.launch { QrPairing.pair(this@MainActivity, link) }
  }

  // Connect only while the app is on screen: nothing runs in the background, so no battery drain.
  fun promptAuth(title: String, subtitle: String? = null, onResult: (com.pcremote.app.actions.DeviceAuth.Result) -> Unit) {
    deviceAuth.prompt(title, subtitle, onResult)
  }

  override fun onStart() {
    super.onStart()
    appLock.onStart() // v1.4 A
    com.pcremote.app.notify.NotificationRelay.ensureBound(this)
    App.instance.prefs.pc.value?.let { App.instance.conn.start(it) }
  }

  override fun onStop() {
    super.onStop()
    appLock.onStop() // v1.4 A
    App.instance.conn.stop()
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
    if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
      com.pcremote.app.ui.ClickSound.beginTouch()
      tapDownX = ev.x
      tapDownY = ev.y
      tapDownAt = android.os.SystemClock.uptimeMillis()
    }
    val handled = super.dispatchTouchEvent(ev)
    if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
      if (ev.pointerCount == 1 && android.os.SystemClock.uptimeMillis() - tapDownAt < 280L) {
        val dx = ev.x - tapDownX
        val dy = ev.y - tapDownY
        if (dx * dx + dy * dy <= tapSlopPx * tapSlopPx) {
          com.pcremote.app.ui.ClickSound.play(com.pcremote.app.ui.ClickTone.TAP, fromFallback = true)
        }
      }
    }
    return handled
  }
}

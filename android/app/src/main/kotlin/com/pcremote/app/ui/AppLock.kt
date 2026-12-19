package com.pcremote.app.ui

import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.app.App
import com.pcremote.app.R
import com.pcremote.app.actions.DeviceAuth

/**
 * v1.4 A "Lock the app": MainActivity asks for the fingerprint / screen lock on a cold start and
 * when it comes back after more than 30 s in the background. While [locked], MainActivity shows
 * [AppLockScreen] instead of the app (the app's state is kept and comes back after unlocking).
 * If the phone has no screen lock (any more), it never locks: nobody gets locked out.
 *
 * Create in onCreate (it registers an activity-result launcher) and forward onStart / onResume /
 * onStop / onSaveInstanceState.
 */
class AppLockController(private val activity: ComponentActivity, saved: Bundle?) {
  var locked by mutableStateOf(false)
    private set

  private val auth = DeviceAuth(activity)
  private var stoppedAt = 0L
  /** The prompt is open (on Android 8-10 it is an activity, which stops ours). */
  private var busy = false
  private var autoPrompted = false

  init {
    locked = if (saved == null) shouldLock()
    else shouldLock() && (saved.getBoolean(K_LOCKED, false) || expired(saved.getLong(K_STOPPED, 0L)))
  }

  private fun shouldLock() = App.instance.prefs.appLock.value && DeviceAuth.available(activity)

  /** More than 30 s ago, or before a reboot (elapsed time restarted). */
  private fun expired(at: Long): Boolean {
    if (at == 0L) return false
    val now = SystemClock.elapsedRealtime()
    return now < at || now - at > AWAY_MS
  }

  fun onStart() {
    if (!busy && expired(stoppedAt) && shouldLock()) {
      locked = true
      autoPrompted = false
    }
    stoppedAt = 0L
    if (locked && !shouldLock()) locked = false // screen lock removed meanwhile: don't trap the user
  }

  /** Asks once by itself each time it locks; after a cancel the user taps Unlock. */
  fun onResume() {
    if (locked && !autoPrompted) {
      autoPrompted = true
      unlock()
    }
  }

  fun onStop() {
    if (!busy && !activity.isChangingConfigurations) stoppedAt = SystemClock.elapsedRealtime()
  }

  fun onSaveInstanceState(out: Bundle) {
    out.putBoolean(K_LOCKED, locked)
    // Before Android 9 this runs before onStop: count "now" as the moment we left.
    out.putLong(K_STOPPED, if (stoppedAt != 0L) stoppedAt else SystemClock.elapsedRealtime())
  }

  fun unlock() {
    if (busy || !locked) return
    if (!DeviceAuth.available(activity)) {
      locked = false
      Toast.makeText(activity, "This phone has no screen lock, so the app lock is off", Toast.LENGTH_LONG).show()
      return
    }
    busy = true
    auth.prompt("Unlock PC Remote", null) { r ->
      busy = false
      if (r != DeviceAuth.Result.CANCELLED) locked = false
    }
  }

  private companion object {
    const val AWAY_MS = 30_000L
    const val K_LOCKED = "appLock.locked"
    const val K_STOPPED = "appLock.stoppedAt"
  }
}

/** What shows while the app is locked: logo, one line, Unlock. Back leaves the app. */
@Composable
fun AppLockScreen(onUnlock: () -> Unit) {
  val activity = LocalActivity.current
  BackHandler { activity?.moveTaskToBack(true) }
  Surface(Modifier.fillMaxSize(), color = Jn.Black) {
    Box(contentAlignment = Alignment.Center) {
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(32.dp)) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(16.dp))) {
          Image(painterResource(R.drawable.ic_launcher_background), null)
          Image(painterResource(R.drawable.ic_launcher_foreground), null)
        }
        Text("PC REMOTE", fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, letterSpacing = 2.sp, color = Jn.White)
        Text("Locked", style = MaterialTheme.typography.bodyMedium, color = Jn.Muted)
        Button(onClick = onUnlock) { Text("Unlock") }
      }
    }
  }
}

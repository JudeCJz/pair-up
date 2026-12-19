package com.pcremote.app.actions

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.pcremote.app.App
import com.pcremote.app.data.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Unlock PC" from a widget, an action or the app: a see-through activity (like ClipActivity)
 * that asks for the fingerprint / screen lock when "Ask for fingerprint first" is on, then
 * sends the saved PIN or password, shows the PC's answer as a toast and closes.
 * If the phone has no screen lock at all there is nothing to ask, so it sends straight away.
 */
class UnlockActivity : ComponentActivity() {
  private lateinit var auth: DeviceAuth
  private var started = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    auth = DeviceAuth(this)
    started = savedInstanceState?.getBoolean("started") == true
    if (started) finish() // recreated mid-prompt (rare): don't type the password twice
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putBoolean("started", started)
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (!hasFocus || started) return
    started = true
    if (!SecretStore.has()) return done(PcUnlock.NOT_SET)
    if (App.instance.prefs.unlockAskAuth.value && DeviceAuth.available(this)) {
      auth.prompt("Unlock the PC", App.instance.prefs.pc.value?.name) { r ->
        when (r) {
          DeviceAuth.Result.OK, DeviceAuth.Result.UNAVAILABLE -> send()
          DeviceAuth.Result.CANCELLED -> finish()
        }
      }
    } else {
      send()
    }
  }

  private fun send() {
    lifecycleScope.launch {
      val msg = withContext(Dispatchers.IO) {
        runCatching { PcUnlock.send(applicationContext) }.getOrElse { "Can't reach the PC" }
      }
      done(msg)
    }
  }

  private fun done(message: String) {
    Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    finish()
  }

  companion object {
    fun intent(context: Context): Intent = Intent(context, UnlockActivity::class.java)
      .setData(android.net.Uri.parse("pcremote://unlock"))
      // No FLAG_ACTIVITY_NO_HISTORY: on Android 8-10 the confirm-credential screen opens on
      // top, and a no-history activity would be finished (losing the result) right then.
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
  }
}

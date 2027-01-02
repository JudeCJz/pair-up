package com.pairup.app.widget

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import com.pairup.app.actions.ActionRunner
import com.pairup.app.actions.PcAction
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.lifecycleScope
import com.pairup.app.net.OneShot
import com.pairup.app.net.Proto
import com.pairup.app.net.Streams
import com.pairup.app.net.SystemAction
import com.pairup.app.ui.PairUpTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sleep / Restart / Shut down from a PC actions widget button: asks first, in a small dialog over
 * the home screen. Started by [com.pairup.app.actions.ActionRunner.activityIntent].
 */
class PowerConfirmActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val action = intent.getIntExtra("action", 0)
    val (title, text) = when (action) {
      SystemAction.SLEEP -> "Sleep" to "Put the PC to sleep?"
      SystemAction.RESTART -> "Restart" to "Restart the PC in 20 seconds?"
      else -> "Shut down" to "Shut down the PC in 20 seconds?"
    }
    setContent {
      PairUpTheme {
        AlertDialog(
          onDismissRequest = { finish() },
          title = { Text(title) },
          text = { Text(text) },
          confirmButton = {
            Button(
              onClick = {
                lifecycleScope.launch {
                  val ok = withContext(Dispatchers.IO) { OneShot.request(this@PowerConfirmActivity, Proto.SYSTEM, byteArrayOf(action.toByte())) != null }
                  Toast.makeText(this@PowerConfirmActivity, if (ok) "$title: sent" else "Can't reach the PC", Toast.LENGTH_SHORT).show()
                  finish()
                }
              },
              colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            ) { Text(title) }
          },
          dismissButton = { TextButton(onClick = { finish() }) { Text("Cancel") } },
        )
      }
    }
  }
}

/**
 * Clipboard to / from the PC from a PC actions widget button: a see-through activity, because
 * Android only lets the app in front read the clipboard. It reads (or writes) once it has focus,
 * sends, shows a toast and closes. Started by [com.pairup.app.actions.ActionRunner.activityIntent].
 */
class ClipActivity : ComponentActivity() {
  private var done = false

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (!hasFocus || done) return
    done = true
    val toPc = intent.getBooleanExtra("toPc", true)
    val cm = getSystemService(ClipboardManager::class.java)
    lifecycleScope.launch {
      val msg = try {
        if (toPc) {
          val clip = cm?.primaryClip
          val sensitive = if (Build.VERSION.SDK_INT >= 33) {
            clip?.description?.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, false) == true
          } else {
            clip?.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
          }
          val text = if (sensitive) null else clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@ClipActivity)?.toString()
          if (sensitive) "Sensitive clipboard content was not sent"
          else if (text.isNullOrEmpty()) "Phone clipboard is empty"
          else {
            withContext(Dispatchers.IO) { Streams.setPcClipboard(this@ClipActivity, text) }
            "Copied to the PC"
          }
        } else {
          val text = withContext(Dispatchers.IO) { Streams.getPcClipboard(this@ClipActivity) }
          if (text.isEmpty()) "PC clipboard is empty"
          else {
            cm?.setPrimaryClip(ClipData.newPlainText("From PC", text))
            if (Build.VERSION.SDK_INT >= 33) null else "Copied from the PC" // Android 13+ shows its own
          }
        }
      } catch (e: Streams.NotPaired) {
        "Pair with a PC first"
      } catch (e: Exception) {
        "Can't reach the PC"
      }
      msg?.let { Toast.makeText(this@ClipActivity, it, Toast.LENGTH_SHORT).show() }
      finish()
    }
  }
}

/** Fingerprint / screen-lock gate before running a locked macro from a home-screen widget. */
class MacroAuthActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val macroId = intent.getStringExtra("macroId")
    val macro = macroId?.let { com.pairup.app.data.Macros.get(this, it) }
    if (macroId == null || macro == null) {
      finish()
      return
    }
    com.pairup.app.actions.DeviceAuth(this).prompt("Run ${macro.name}", "Verify fingerprint") { r ->
      if (r == com.pairup.app.actions.DeviceAuth.Result.CANCELLED) {
        finish()
      } else {
        lifecycleScope.launch {
          val err = withContext(Dispatchers.IO) { ActionRunner.runDirect(this@MacroAuthActivity, PcAction.MACRO, macroId) }
          err?.let { Toast.makeText(this@MacroAuthActivity, it, Toast.LENGTH_SHORT).show() }
          finish()
        }
      }
    }
  }
}

package com.pcremote.app.widget

import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.lifecycleScope
import com.pcremote.app.net.OneShot
import com.pcremote.app.net.Proto
import com.pcremote.app.net.Streams
import com.pcremote.app.net.SystemAction
import com.pcremote.app.ui.PcRemoteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sleep / Restart / Shut down from the Power widget: asks first, in a small dialog over the home screen. */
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
      PcRemoteTheme {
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

  companion object {
    fun intent(context: Context, action: Int): PendingIntent {
      val i = Intent(context, PowerConfirmActivity::class.java).putExtra("action", action)
        .setData(android.net.Uri.parse("pcremote://power/$action"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
      return PendingIntent.getActivity(context, 100 + action, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
  }
}

/**
 * Clipboard widget: a see-through activity, because Android only lets the app in front read
 * the clipboard. It reads (or writes) once it has focus, sends, shows a toast and closes.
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
          val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@ClipActivity)?.toString()
          if (text.isNullOrEmpty()) "Phone clipboard is empty"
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

  companion object {
    fun intent(context: Context, toPc: Boolean): PendingIntent {
      val i = Intent(context, ClipActivity::class.java).putExtra("toPc", toPc)
        .setData(android.net.Uri.parse("pcremote://clip/$toPc"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
      return PendingIntent.getActivity(context, if (toPc) 201 else 202, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
  }
}

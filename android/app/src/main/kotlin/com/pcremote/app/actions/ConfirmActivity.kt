package com.pcremote.app.actions

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.lifecycleScope
import com.pcremote.app.net.SystemAction
import com.pcremote.app.ui.PcRemoteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Asks before a power action that PowerConfirmActivity (widget/) doesn't word for: sign out.
 * A small dialog over the home screen; sends through the live link or OneShot.
 * Extra [EXTRA_SYSTEM] = SystemAction value.
 */
class ConfirmActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val action = intent.getIntExtra(EXTRA_SYSTEM, 0)
    val (title, text) = when (action) {
      SystemAction.SIGN_OUT -> "Sign out" to "Sign out of Windows? Unsaved work may be lost."
      SystemAction.SLEEP -> "Sleep" to "Put the PC to sleep?"
      SystemAction.RESTART -> "Restart" to "Restart the PC in 20 seconds?"
      SystemAction.SHUTDOWN -> "Shut down" to "Shut down the PC in 20 seconds?"
      else -> { finish(); return }
    }
    setContent {
      PcRemoteTheme {
        AlertDialog(
          onDismissRequest = { finish() },
          title = { Text(title) },
          text = { Text(text) },
          confirmButton = {
            Button(onClick = {
              lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) { runCatching { PcLink.system(applicationContext, action) }.getOrDefault(false) }
                Toast.makeText(applicationContext, if (ok) "$title: sent" else "Can't reach the PC", Toast.LENGTH_SHORT).show()
                finish()
              }
            }) { Text(title) }
          },
          dismissButton = { TextButton(onClick = { finish() }) { Text("Cancel") } },
        )
      }
    }
  }

  companion object {
    const val EXTRA_SYSTEM = "system"

    fun intent(context: Context, systemAction: Int): Intent = Intent(context, ConfirmActivity::class.java)
      .putExtra(EXTRA_SYSTEM, systemAction)
      .setData(android.net.Uri.parse("pcremote://confirm/$systemAction"))
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
  }
}

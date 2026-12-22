package com.pcremote.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.app.data.TransferState
import com.pcremote.app.data.Transfers
import com.pcremote.app.ui.PcRemoteTheme

/**
 * "Share → PC Remote" from any app. Shows a small progress dialog; the transfer goes on in the
 * background when it is hidden ([TransferService] gets the right to read the files).
 */
class ShareActivity : ComponentActivity() {
  @Suppress("DEPRECATION")
  private fun sharedUris(): List<Uri> = when (intent?.action) {
    Intent.ACTION_SEND -> listOfNotNull(
      if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
      else intent.getParcelableExtra(Intent.EXTRA_STREAM),
    )
    Intent.ACTION_SEND_MULTIPLE ->
      (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
      else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
    else -> emptyList()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val uris = sharedUris()
    val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
    Transfers.clear()
    // Once, not again after the screen was turned. The service carries on when this closes.
    if (savedInstanceState == null && uris.isNotEmpty() && App.instance.prefs.pc.value != null) Transfers.send(this, uris)
    setContent {
      val s by App.instance.prefs.settings.collectAsState()
      val pc by App.instance.prefs.pc.collectAsState()
      val state by Transfers.state.collectAsState()
      PcRemoteTheme(s.theme) {
        LaunchedEffect(Unit) {
          if (pc == null) return@LaunchedEffect
          if (uris.isEmpty() && !text.isNullOrEmpty()) {
            // Shared text (a link, a note) goes to the PC's clipboard.
            runCatching {
              kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.pcremote.app.net.Streams.setPcClipboard(this@ShareActivity, text)
              }
            }.onSuccess { kotlinx.coroutines.delay(300); finish() }
          }
        }
        AlertDialog(
          onDismissRequest = {},
          title = { Text(if (pc == null) "Not paired yet" else "Sending to ${pc!!.name}") },
          text = {
            Column {
              when {
                pc == null -> Text("Open PC Remote and connect to your PC first.")
                uris.isEmpty() && text != null -> Text("Copying the text to the PC's clipboard…")
                else -> when (val t = state) {
                  is TransferState.Sending -> {
                    Text("${t.name} (${t.index} of ${t.count})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { t.progress }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Text(t.info.line(), style = MaterialTheme.typography.bodySmall)
                  }
                  is TransferState.Done -> Text(t.message, color = MaterialTheme.colorScheme.primary)
                  is TransferState.Failed -> Text(t.message, color = MaterialTheme.colorScheme.error)
                  else -> Text("Connecting…")
                }
              }
            }
          },
          confirmButton = {
            val done = pc == null || state is TransferState.Done || state is TransferState.Failed
            Button(onClick = { finish() }) { Text(if (done) "Close" else "Hide") }
          },
          dismissButton = {
            if (state is TransferState.Sending) TextButton(onClick = { Transfers.cancel() }) { Text("Cancel") }
          },
        )
      }
    }
  }
}

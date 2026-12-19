package com.pcremote.app.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pcremote.app.SpeakerService
import com.pcremote.app.SpeakerState
import com.pcremote.app.data.TransferState
import com.pcremote.app.data.Transfers
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.Ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MoreScreen(onGamepad: () -> Unit) {
  var showLayouts by rememberSaveable { mutableStateOf(false) }
  if (showLayouts) {
    BackHandler { showLayouts = false }
    Column(Modifier.fillMaxSize()) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { showLayouts = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to More") }
        Text("My layouts", style = MaterialTheme.typography.titleMedium)
      }
      LayoutsScreen()
    }
    return
  }
  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    OpenCard(Icons.Filled.SportsEsports, "Gamepad", "Full-screen Xbox controller for PC games", onGamepad)
    SpeakerCard()
    FilesCard()
    ClipboardCard()
    OpenCard(Icons.Filled.GridView, "My layouts", "Your own pads of shortcut buttons") { showLayouts = true }
  }
}

@Composable
private fun OpenCard(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
  Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
      Spacer(Modifier.size(16.dp))
      Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Note(subtitle)
      }
      Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
  }
}

@Composable
private fun FeatureCard(icon: ImageVector, title: String, subtitle: String, trailing: (@Composable () -> Unit)? = null, body: @Composable () -> Unit) {
  Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
          Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          Note(subtitle)
        }
        trailing?.invoke()
      }
      body()
    }
  }
}

@Composable
private fun SpeakerCard() {
  val context = LocalContext.current
  val state by SpeakerService.state.collectAsState()
  val on = state is SpeakerState.Playing || state is SpeakerState.Connecting
  val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { SpeakerService.start(context) }
  fun toggle(v: Boolean) {
    if (!v) return SpeakerService.stop(context)
    // The "playing" notification (with its Stop button) needs permission on Android 13+.
    if (Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else SpeakerService.start(context)
  }
  FeatureCard(
    Icons.Filled.Speaker, "Phone as speaker", "Play the PC's sound on this phone over Wi-Fi",
    trailing = { Switch(checked = on, onCheckedChange = ::toggle) },
  ) {
    val line = when (val s = state) {
      SpeakerState.Off -> "Keeps playing with the screen off. Stop it here or from the notification."
      SpeakerState.Connecting -> "Connecting…"
      is SpeakerState.Playing -> "Playing (${s.sampleRate / 1000} kHz). Tip: turn the PC's own speakers down."
      is SpeakerState.Error -> s.message
    }
    Spacer(Modifier.height(8.dp))
    Text(line, style = MaterialTheme.typography.bodySmall,
      color = if (state is SpeakerState.Error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun FilesCard() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val state by Transfers.state.collectAsState()
  val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
    if (uris.isNotEmpty()) scope.launch { Transfers.send(context, uris) }
  }
  val busy = state is TransferState.Sending || state is TransferState.Receiving
  FeatureCard(Icons.Filled.Folder, "Files", "Phone → PC: saved in the PC's Downloads\\PC Remote") {
    Spacer(Modifier.height(12.dp))
    Button(onClick = { pick.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Send files to the PC") }
    Spacer(Modifier.height(8.dp))
    Note("Also works from any app: Share → PC Remote. To send from the PC, right-click its tray icon → \"Send a file to the phone…\"; it arrives in this phone's Downloads/PC Remote.")
    when (val s = state) {
      is TransferState.Sending -> {
        Spacer(Modifier.height(8.dp))
        Text("Sending ${s.name} (${s.index} of ${s.count})", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
      }
      is TransferState.Receiving -> {
        Spacer(Modifier.height(8.dp))
        Text("Receiving ${s.name}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
      }
      is TransferState.Done -> { Spacer(Modifier.height(8.dp)); Text(s.message, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
      is TransferState.Failed -> { Spacer(Modifier.height(8.dp)); Text(s.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
      TransferState.Idle -> {}
    }
  }
}

@Composable
private fun ClipboardCard() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<String?>(null) }
  val cm = context.getSystemService(ClipboardManager::class.java)

  fun run(block: suspend () -> String) {
    busy = true
    scope.launch {
      result = runCatching { block() }.getOrElse {
        if (it is Streams.NotPaired) "Pair with a PC first." else "Couldn't reach the PC. Check it's on and try again."
      }
      busy = false
    }
  }

  FeatureCard(Icons.Filled.ContentPaste, "Clipboard", "Copy on one device, paste on the other") {
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(
        enabled = !busy,
        modifier = Modifier.weight(1f),
        onClick = {
          val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
          if (text.isNullOrEmpty()) {
            result = "Your phone's clipboard is empty. Copy some text first."
          } else run {
            withContext(Dispatchers.IO) { Streams.setPcClipboard(context, text) }
            "Sent. Press Ctrl+V on the PC to paste."
          }
        },
      ) { Text("Phone → PC") }
      OutlinedButton(
        enabled = !busy,
        modifier = Modifier.weight(1f),
        onClick = {
          run {
            val text = withContext(Dispatchers.IO) { Streams.getPcClipboard(context) }
            if (text.isEmpty()) "The PC's clipboard has no text." else {
              cm?.setPrimaryClip(ClipData.newPlainText("From PC", text))
              // Android 13+ shows its own "Copied" message.
              if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied from the PC", Toast.LENGTH_SHORT).show()
              "Copied to this phone: \"${text.take(40)}${if (text.length > 40) "…" else ""}\""
            }
          }
        },
      ) { Text("PC → Phone") }
    }
    if (busy) {
      Spacer(Modifier.height(8.dp))
      CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    }
    result?.let {
      Spacer(Modifier.height(8.dp))
      Note(it)
    }
  }
}

package com.pcremote.app.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MoreScreen(onGamepad: () -> Unit) {
  // Sub-pages drawn in the More tab's place (back arrow / back gesture returns here).
  var showFiles by rememberSaveable { mutableStateOf(false) }
  if (showFiles) {
    FileBrowserScreen(onBack = { showFiles = false })
    return
  }
  var showSlides by rememberSaveable { mutableStateOf(false) }
  if (showSlides) {
    SlidesScreen(onBack = { showSlides = false })
    return
  }
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val stats by com.pcremote.app.ui.app.conn.stats.collectAsState()
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  androidx.compose.runtime.LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
      while (true) { com.pcremote.app.ui.app.conn.requestStats(); kotlinx.coroutines.delay(3000) }
    }
  }
  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    stats?.let { s ->
      val line = listOfNotNull(
        "CPU ${s.cpu}%", "RAM ${s.ramPercent}%",
        s.gpu?.let { "GPU $it%" }, s.gpuTemp?.let { "$it°C" },
        s.battery?.let { "BAT $it%" + if (s.charging) "+" else "" },
      ).joinToString("   ")
      Text(line, fontFamily = com.pcremote.app.ui.dotFamily(), style = MaterialTheme.typography.titleMedium)
    }
    FilesCard(onBrowse = { showFiles = true })
    OpenCard(Icons.Filled.Screenshot, "Screenshot", "Saved to Pictures/PC Remote") {
      scope.launch { Transfers.screenshot(context) }
    }
    WidgetsCard()
    OpenCard(Icons.Filled.SportsEsports, "Gamepad", "Xbox controller", onGamepad)
    OpenCard(Icons.Filled.Slideshow, "Slides", "Next, previous, black screen; volume keys turn slides") { showSlides = true }
    SpeakerCard()
    ClipboardCard()
    // v1.4 A entries
    V14aMoreEntries()
    // /v1.4 A entries
    // v1.4 B entries
    OpenCard(com.pcremote.app.tasks.ExtraScreens.TasksIcon, "Task manager", "See and end PC tasks") {
      com.pcremote.app.tasks.ExtraScreens.show(com.pcremote.app.tasks.ExtraScreen.TASKS)
    }
    OpenCard(com.pcremote.app.tasks.ExtraScreens.ProjectorIcon, "Show on PC", "Phone screen, camera or a photo") {
      com.pcremote.app.tasks.ExtraScreens.show(com.pcremote.app.tasks.ExtraScreen.PROJECTOR)
    }
    // /v1.4 B entries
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
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
  }
}

/**
 * "Add widgets": the launcher shows one pin dialog at a time, so the user picks which widget.
 * PC sound has a fixed look; PC actions' buttons and look are on the widget: long-press, Reconfigure.
 */
@Composable
private fun WidgetsCard() {
  val context = LocalContext.current
  var open by rememberSaveable { mutableStateOf(false) }
  Card(onClick = { open = !open }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.GridView, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
          Text("Add widgets", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          Text("PC sound and PC actions", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
      }
      if (open) {
        Spacer(Modifier.height(12.dp))
        val choices = listOf(
          "PC sound" to com.pcremote.app.widget.SpeakerWidget::class.java,
          "PC actions" to com.pcremote.app.widget.ActionsWidget::class.java,
        )
        for (row in choices.chunked(2)) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            for ((name, cls) in row) {
              OutlinedButton(
                onClick = {
                  if (!com.pcremote.app.widget.Widgets.requestPin(context, cls)) {
                    Toast.makeText(context, "Long-press your home screen, Widgets, PC Remote", Toast.LENGTH_LONG).show()
                  }
                },
                modifier = Modifier.weight(1f),
              ) { Text(name, maxLines = 1) }
            }
            // An odd last button keeps half width, in line with the grid above.
            if (row.size == 1) Spacer(Modifier.weight(1f))
          }
        }
        Text(
          "PC actions: 1 to 8 buttons of your choice (power, media, slides, macros...). Long-press the widget, Reconfigure, to pick them.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(top = 10.dp),
        )
      }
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
    Icons.Filled.Speaker, "Phone as speaker", "PC sound on this phone",
    trailing = { Switch(checked = on, onCheckedChange = ::toggle) },
  ) {
    val line = when (val s = state) {
      SpeakerState.Off -> ""
      SpeakerState.Connecting -> "Connecting…"
      is SpeakerState.Playing -> "Playing"
      is SpeakerState.Error -> s.message
    }
    if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall,
      color = if (state is SpeakerState.Error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    // v1.4 A boost
    SpeakerBoostPercent() // v1.4.1: real gain in %, see SpeakerGain.kt
    // /v1.4 A boost
  }
}

/**
 * Everything about files in one card (1.4.1 merged "PC files" into it): send phone files to the PC,
 * browse the PC's folders and download from them, and how files come from the PC by themselves.
 */
@Composable
private fun FilesCard(onBrowse: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val state by Transfers.state.collectAsState()
  val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
    if (uris.isNotEmpty()) scope.launch { Transfers.send(context, uris) }
  }
  val busy = state is TransferState.Sending || state is TransferState.Receiving
  FeatureCard(Icons.Filled.Folder, "Files", "Send or receive files") {
    Spacer(Modifier.height(4.dp))
    Note("Send or receive files between this phone and the PC")
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = { pick.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.weight(1f)) {
        Text("Send to PC", maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      OutlinedButton(onClick = onBrowse, modifier = Modifier.weight(1f)) {
        Text("Get from PC", maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
    Spacer(Modifier.height(10.dp))
    Note("Send to PC: pick files on this phone; they land in the PC's Downloads\\PC Remote.")
    Note("Get from PC: browse the PC's folders. Tap a file to view or play it straight from the PC; long-press a file or folder to download it (whole folders too). Needs \"Allow phones to browse and download files\" in the PC's tray menu.")
    Note("From the PC: tray menu, Send a file to the phone. It arrives in Downloads/PC Remote as soon as the app is open.")
    Note("From any app: Share, PC Remote.")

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
        if (it is Streams.NotPaired) "Pair with a PC first." else "Can't reach the PC"
      }
      busy = false
    }
  }

  FeatureCard(Icons.Filled.ContentPaste, "Clipboard", "Copy ↔ paste") {
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(
        enabled = !busy,
        modifier = Modifier.weight(1f),
        onClick = {
          val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
          if (text.isNullOrEmpty()) {
            result = "Phone clipboard is empty"
          } else run {
            withContext(Dispatchers.IO) { Streams.setPcClipboard(context, text) }
            "Sent to the PC"
          }
        },
      ) { Text("Phone → PC") }
      OutlinedButton(
        enabled = !busy,
        modifier = Modifier.weight(1f),
        onClick = {
          run {
            val text = withContext(Dispatchers.IO) { Streams.getPcClipboard(context) }
            if (text.isEmpty()) "PC clipboard is empty" else {
              cm?.setPrimaryClip(ClipData.newPlainText("From PC", text))
              // Android 13+ shows its own "Copied" message.
              if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied from the PC", Toast.LENGTH_SHORT).show()
              "Copied to phone"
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

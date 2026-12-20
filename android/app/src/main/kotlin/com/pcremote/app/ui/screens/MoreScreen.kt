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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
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
import com.pcremote.app.ui.NeuCard
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.Ui
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MoreScreen(onGamepad: () -> Unit) {
  // Sub-pages drawn in the More tab's place (back arrow / back gesture returns here).
  var showSlides by rememberSaveable { mutableStateOf(false) }
  if (showSlides) {
    SlidesScreen(onBack = { showSlides = false })
    return
  }
  var showScreenshots by rememberSaveable { mutableStateOf(false) }
  if (showScreenshots) {
    ScreenshotsGalleryScreen(onBack = { showScreenshots = false })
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
    FeatureCard(Icons.Filled.Screenshot, "Screenshots", "Capture or browse saved screenshots") {
      Spacer(Modifier.height(12.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
          onClick = { scope.launch { Transfers.screenshot(context) } },
          modifier = Modifier.weight(1f),
        ) { Text("Take", maxLines = 1) }
        OutlinedButton(
          onClick = { showScreenshots = true },
          modifier = Modifier.weight(1f),
        ) { Text("Gallery", maxLines = 1) }
      }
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
  NeuCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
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
  NeuCard(onClick = { open = !open }, modifier = Modifier.fillMaxWidth()) {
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
  NeuCard(modifier = Modifier.fillMaxWidth()) {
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
    if (Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else SpeakerService.start(context)
  }
  val sub = when (val s = state) {
    SpeakerState.Off -> "PC sound on this phone"
    SpeakerState.Connecting -> "Connecting…"
    is SpeakerState.Playing -> "Playing"
    is SpeakerState.Error -> s.message
  }
  NeuCard(modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Speaker, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
          Text("Phone as speaker", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          Text(
            sub,
            style = MaterialTheme.typography.bodySmall,
            color = if (state is SpeakerState.Error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Switch(checked = on, onCheckedChange = ::toggle)
      }
      // v1.4 A boost
      SpeakerBoostPercent() // v1.4.1: real gain in %, see SpeakerGain.kt
      // /v1.4 A boost
    }
  }
}

/**
 * Everything about files in one card (1.4.1 merged "PC files" into it): send phone files to the PC,
 * browse the PC's folders and download from them, and how files come from the PC by themselves.
 */
@Composable
private fun ClipboardCard() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<String?>(null) }
  var history by remember { mutableStateOf<List<String>?>(null) }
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
              if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied from the PC", Toast.LENGTH_SHORT).show()
              "Copied to phone"
            }
          }
        },
      ) { Text("PC → Phone", maxLines = 1) }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
      enabled = !busy,
      modifier = Modifier.fillMaxWidth(),
      onClick = {
        busy = true
        scope.launch {
          val list = runCatching { withContext(Dispatchers.IO) { Streams.getPcClipboardHistory(context) } }.getOrElse {
            result = if (it is Streams.NotPaired) "Pair with a PC first." else "Update PC Remote on the PC or check connection"
            null
          }
          if (list != null) {
            if (list.isEmpty()) result = "PC clipboard history is empty" else history = list
          }
          busy = false
        }
      },
    ) { Text("View PC clipboard history") }
    if (busy) {
      Spacer(Modifier.height(8.dp))
      CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    }
    result?.let {
      Spacer(Modifier.height(8.dp))
      Note(it)
    }
  }
  history?.let { items ->
    AlertDialog(
      onDismissRequest = { history = null },
      title = { Text("PC clipboard history") },
      text = {
        LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          items(items) { entry ->
            NeuCard(
              onClick = {
                cm?.setPrimaryClip(ClipData.newPlainText("From PC", entry))
                Toast.makeText(context, "Copied to phone", Toast.LENGTH_SHORT).show()
                history = null
              },
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                entry,
                style = MaterialTheme.typography.bodySmall,
                color = com.pcremote.app.ui.Jn.White,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(12.dp),
              )
            }
          }
        }
      },
      confirmButton = { TextButton(onClick = { history = null }) { Text("Close") } },
    )
  }
}

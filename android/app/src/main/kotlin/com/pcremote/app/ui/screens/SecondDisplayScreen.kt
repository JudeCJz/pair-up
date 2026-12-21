package com.pcremote.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.app.net.PcDisplay
import com.pcremote.app.net.Streams
import com.pcremote.app.tasks.ExtraScreen
import com.pcremote.app.tasks.ExtraScreens
import com.pcremote.app.ui.ClickSound
import com.pcremote.app.ui.ClickTone
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.NeuCard
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.Ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SecondDisplayScreen(
  onBack: (() -> Unit)? = null,
  isActive: Boolean = true,
  onOpenDisplay: (Int) -> Unit,
) {
  if (onBack != null) BackHandler(enabled = isActive, onBack = onBack)

  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var displays by remember { mutableStateOf<List<PcDisplay>>(emptyList()) }
  var loading by remember { mutableStateOf(true) }
  var error by remember { mutableStateOf<String?>(null) }
  var modeBusy by remember { mutableStateOf(false) }
  var modeNote by remember { mutableStateOf<String?>(null) }

  fun loadDisplays() {
    scope.launch {
      loading = true
      error = null
      val res = runCatching { withContext(Dispatchers.IO) { Streams.listDisplays(context) } }
      res.onSuccess {
        displays = it
      }.onFailure {
        error = if (it is Streams.NotPaired) "Pair with a PC first." else "Could not load displays."
      }
      loading = false
    }
  }

  fun applyDisplayMode(mode: String, label: String) {
    ClickSound.play(ClickTone.ACTION)
    modeBusy = true
    modeNote = null
    scope.launch {
      val ok = runCatching { withContext(Dispatchers.IO) { Streams.setDisplayMode(context, mode) } }
        .getOrElse { false }
      modeNote = if (ok) "$label applied" else "Could not switch display mode"
      modeBusy = false
      delay(350)
      loadDisplays()
    }
  }

  DisposableEffect(isActive) {
    if (isActive) {
      MoreNav.subTitle = if (onBack != null) "Second display" else "Display"
      MoreNav.subBack = onBack
      MoreNav.subAction = {
        IconButton(onClick = { ClickSound.play(ClickTone.SOFT); loadDisplays() }) {
          Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Jn.Red)
        }
      }
    }
    onDispose {
      if (isActive) {
        MoreNav.subTitle = null
        MoreNav.subBack = null
        MoreNav.subAction = null
      }
    }
  }

  LaunchedEffect(Unit) { loadDisplays() }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(Jn.Black)
      .verticalScroll(rememberScrollState())
      .padding(Ui.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // Watch PC on phone
    SectionTitle("WATCH PC ON PHONE")
    Button(
      onClick = {
        ClickSound.play(ClickTone.ACTION)
        onOpenDisplay(0)
      },
      colors = ButtonDefaults.buttonColors(containerColor = Jn.Red, contentColor = Color.White),
      shape = RoundedCornerShape(Ui.KeyRadius),
      modifier = Modifier.fillMaxWidth().height(52.dp),
    ) {
      Icon(Icons.Filled.Smartphone, contentDescription = null, modifier = Modifier.size(20.dp))
      Spacer(Modifier.size(10.dp))
      Text("Watch PC screen on phone", fontWeight = FontWeight.SemiBold)
    }

    // Connected PC displays
    SectionTitle("PC DISPLAYS")
    when {
      loading -> {
        NeuCard(modifier = Modifier.fillMaxWidth()) {
          Box(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            contentAlignment = Alignment.Center,
          ) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = Jn.Red)
          }
        }
      }
      error != null -> {
        NeuCard(modifier = Modifier.fillMaxWidth()) {
          Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(error ?: "Error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { loadDisplays() }) { Text("Retry") }
          }
        }
      }
      displays.isEmpty() -> {
        NeuCard(modifier = Modifier.fillMaxWidth()) {
          Box(Modifier.fillMaxWidth().padding(16.dp)) {
            Note("No displays reported by the PC.")
          }
        }
      }
      else -> {
        displays.forEach { d ->
          NeuCard(
            onClick = {
              ClickSound.play(ClickTone.ACTION)
              onOpenDisplay(d.index)
            },
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(16.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(Icons.Filled.Monitor, contentDescription = null, tint = Jn.Red, modifier = Modifier.size(26.dp))
              Spacer(Modifier.size(14.dp))
              Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  Text(
                    text = if (d.name.isNotBlank()) "Display ${d.index + 1} · ${d.name}" else "Display ${d.index + 1}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Jn.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                  )
                  if (d.primary) {
                    Surface(
                      shape = RoundedCornerShape(999.dp),
                      color = Jn.Red.copy(alpha = 0.18f),
                    ) {
                      Text(
                        text = "Primary",
                        style = MaterialTheme.typography.labelSmall,
                        color = Jn.Red,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                      )
                    }
                  }
                }
                Text(
                  text = "${d.width} × ${d.height}",
                  style = MaterialTheme.typography.bodySmall,
                  color = Jn.Muted,
                )
              }
              Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Jn.Muted)
            }
          }
        }
      }
    }

    // Show phone on PC
    SectionTitle("SHOW PHONE ON PC")
    NeuCard(
      onClick = {
        ClickSound.play(ClickTone.ACTION)
        ExtraScreens.show(ExtraScreen.PROJECTOR)
      },
      modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Filled.CastConnected, contentDescription = null, tint = Jn.Red, modifier = Modifier.size(26.dp))
        Spacer(Modifier.size(14.dp))
        Column(Modifier.weight(1f)) {
          Text("Cast phone to PC", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White)
          Text("Show phone screen, camera, or photos on the PC", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Jn.Muted)
      }
    }

    // Windows display mode
    SectionTitle("WINDOWS DISPLAY MODE")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
          enabled = !modeBusy,
          onClick = { applyDisplayMode("clone", "Duplicate") },
          modifier = Modifier.weight(1f),
        ) { Text("Duplicate", maxLines = 1) }
        OutlinedButton(
          enabled = !modeBusy,
          onClick = { applyDisplayMode("extend", "Extend") },
          modifier = Modifier.weight(1f),
        ) { Text("Extend", maxLines = 1) }
      }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
          enabled = !modeBusy,
          onClick = { applyDisplayMode("internal", "PC only") },
          modifier = Modifier.weight(1f),
        ) { Text("PC only", maxLines = 1) }
        OutlinedButton(
          enabled = !modeBusy,
          onClick = { applyDisplayMode("external", "Second only") },
          modifier = Modifier.weight(1f),
        ) { Text("Second only", maxLines = 1) }
      }
      OutlinedButton(
        enabled = !modeBusy,
        onClick = { applyDisplayMode("settings", "Display settings") },
        modifier = Modifier.fillMaxWidth(),
      ) {
        Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text("Display settings")
      }
      if (modeBusy) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Jn.Red)
      }
      modeNote?.let { Note(it) }
    }

    Spacer(Modifier.height(8.dp))
  }
}

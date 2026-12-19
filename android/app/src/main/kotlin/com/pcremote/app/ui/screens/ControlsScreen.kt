@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TvOff
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Slider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.pcremote.app.VolumeKeys
import com.pcremote.app.data.Vk
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.Proto
import com.pcremote.app.net.SystemAction
import com.pcremote.app.ui.Gap
import com.pcremote.app.ui.KeyButton
import com.pcremote.app.ui.KeyRow
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.POWER_LABEL
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import com.pcremote.app.ui.rememberHaptic
import com.pcremote.app.ui.settings
import kotlinx.coroutines.delay

@Composable
fun ControlsScreen() {
  var section by rememberSaveable { mutableIntStateOf(0) }
  Column(Modifier.fillMaxSize()) {
    SecondaryTabRow(selectedTabIndex = section) {
      listOf("Media", "Slides", "Browser", "Power").forEachIndexed { i, t ->
        Tab(selected = section == i, onClick = { section = i }, text = { Text(t) })
      }
    }
    Column(
      Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(Ui.Gap),
    ) {
      when (section) {
        0 -> Media()
        1 -> Slides()
        2 -> Browser()
        else -> Power()
      }
    }
  }
}

@Composable
private fun Media() {
  val conn = app.conn
  val media by conn.media.collectAsState()
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  // Ask the PC what's playing while this tab is visible (a tiny packet every 1.5 s).
  LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
      while (true) {
        conn.requestMediaInfo()
        delay(1500)
      }
    }
  }
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.padding(14.dp)) {
      val m = media
      if (m == null || m.title.isBlank()) {
        Text("Nothing playing right now", style = MaterialTheme.typography.titleSmall)
        Note("Controls whatever plays on the PC: Spotify, YouTube, VLC, Netflix and more.")
      } else {
        Note(if (m.playing) "Now playing" else "Paused")
        Text(m.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (m.artist.isNotBlank()) Note(m.artist)
      }
    }
  }
  Gap(4)
  KeyRow {
    KeyButton("Previous", { conn.tap(Vk.PREV_TRACK) }, Modifier.weight(1f), icon = Icons.Filled.SkipPrevious, height = 84)
    KeyButton("Play / Pause", { conn.tap(Vk.PLAY_PAUSE) }, Modifier.weight(1.4f), icon = Icons.Filled.PlayArrow, height = 84, emphasized = true)
    KeyButton("Next", { conn.tap(Vk.NEXT_TRACK) }, Modifier.weight(1f), icon = Icons.Filled.SkipNext, height = 84)
  }
  KeyRow {
    Spacer(Modifier.weight(1f))
    KeyButton("Stop", { conn.tap(Vk.STOP) }, Modifier.weight(1.4f), icon = Icons.Filled.Stop)
    Spacer(Modifier.weight(1f))
  }
  SectionTitle("PC volume")
  VolumeSlider(media?.volume, media?.muted == true)
  KeyRow {
    KeyButton("Quieter", { conn.tap(Vk.VOL_DOWN) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.VolumeDown, repeat = true, height = 72)
    KeyButton("Mute", { conn.tap(Vk.VOL_MUTE) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.VolumeOff, height = 72)
    KeyButton("Louder", { conn.tap(Vk.VOL_UP) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.VolumeUp, repeat = true, height = 72)
  }
  Note("Hold Quieter or Louder to keep changing the volume.")
}

/** Drag to set the PC's exact volume. Shows the PC's real level when not being dragged. */
@Composable
private fun VolumeSlider(pcVolume: Int?, muted: Boolean) {
  val conn = app.conn
  var dragging by remember { mutableStateOf(false) }
  var local by remember { mutableFloatStateOf(0f) }
  var lastSent by remember { mutableLongStateOf(0L) }
  val shown = if (dragging || pcVolume == null) local else pcVolume.toFloat()
  Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
    Slider(
      value = shown,
      onValueChange = {
        dragging = true
        local = it
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastSent > 60) { conn.setVolume(it.toInt()); lastSent = now }
      },
      onValueChangeFinished = { conn.setVolume(local.toInt()); dragging = false },
      valueRange = 0f..100f,
      enabled = pcVolume != null,
      modifier = Modifier.weight(1f).semantics { contentDescription = "PC volume" },
    )
    Spacer(Modifier.size(12.dp))
    Text(
      when {
        pcVolume == null -> "–"
        muted && !dragging -> "Muted"
        else -> "${shown.toInt()}%"
      },
      style = MaterialTheme.typography.labelLarge,
      modifier = Modifier.width(52.dp),
    )
  }
}

@Composable
private fun Slides() {
  val conn = app.conn
  val s = settings()
  val haptic by rememberUpdatedState(rememberHaptic())
  // While this tab is open, the phone's volume buttons can change slides.
  DisposableEffect(s.volumeKeysForSlides) {
    VolumeKeys.handler = if (s.volumeKeysForSlides) { dir: Int ->
      conn.tap(if (dir > 0) Vk.LEFT else Vk.RIGHT)
      haptic()
    } else null
    onDispose { VolumeKeys.handler = null }
  }
  Note("Next and Previous work in PowerPoint, Google Slides, Keynote and PDF viewers.")
  KeyRow {
    KeyButton("Previous", { conn.tap(Vk.LEFT) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.ArrowBack, height = 120)
    KeyButton("Next", { conn.tap(Vk.RIGHT) }, Modifier.weight(1.6f), icon = Icons.AutoMirrored.Filled.ArrowForward, height = 120, emphasized = true)
  }
  KeyRow {
    KeyButton("Black screen", { conn.tap(Vk.letter('B')) }, Modifier.weight(1f), icon = Icons.Filled.DarkMode, hint = "press again to return")
    KeyButton("End show", { conn.tap(Vk.ESC) }, Modifier.weight(1f), icon = Icons.Filled.Close)
  }
  SectionTitle("Start the show")
  KeyRow {
    KeyButton("From slide 1", { conn.tap(Vk.f(5)) }, Modifier.weight(1f), icon = Icons.Filled.Slideshow, hint = "PowerPoint · F5")
    KeyButton("From this slide", { conn.combo(listOf(Vk.SHIFT, Vk.f(5))) }, Modifier.weight(1f), icon = Icons.Filled.Slideshow, hint = "PowerPoint · Shift+F5")
  }
  KeyRow {
    KeyButton("Present", { conn.combo(listOf(Vk.CTRL, Vk.f(5))) }, Modifier.weight(1f), icon = Icons.Filled.Slideshow, hint = "Google Slides · Ctrl+F5")
  }
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
    ListItem(
      colors = ListItemDefaults.colors(containerColor = Color.Transparent),
      modifier = Modifier.toggleable(
        value = s.volumeKeysForSlides,
        role = Role.Switch,
        onValueChange = { v -> app.prefs.update { it.copy(volumeKeysForSlides = v) } },
      ),
      headlineContent = { Text("Use phone volume buttons") },
      supportingContent = { Text("Volume down = next slide, volume up = previous. Only while this tab is open.") },
      trailingContent = { Switch(checked = s.volumeKeysForSlides, onCheckedChange = null) },
    )
  }
}

@Composable
private fun Browser() {
  val conn = app.conn
  KeyRow {
    KeyButton("Back", { conn.tap(Vk.BROWSER_BACK) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.ArrowBack)
    KeyButton("Forward", { conn.tap(Vk.BROWSER_FORWARD) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.ArrowForward)
    KeyButton("Reload", { conn.tap(Vk.BROWSER_REFRESH) }, Modifier.weight(1f), icon = Icons.Filled.Refresh)
  }
  KeyRow {
    KeyButton("Home", { conn.tap(Vk.BROWSER_HOME) }, Modifier.weight(1f), icon = Icons.Filled.Home)
    KeyButton("Address bar", { conn.combo(listOf(Vk.CTRL, Vk.letter('L'))) }, Modifier.weight(1f), icon = Icons.Filled.Search)
    KeyButton("Full screen", { conn.tap(Vk.f(11)) }, Modifier.weight(1f), icon = Icons.Filled.Fullscreen)
  }
  SectionTitle("Tabs")
  KeyRow {
    KeyButton("New tab", { conn.combo(listOf(Vk.CTRL, Vk.letter('T'))) }, Modifier.weight(1f), hint = "Ctrl+T")
    KeyButton("Close tab", { conn.combo(listOf(Vk.CTRL, Vk.letter('W'))) }, Modifier.weight(1f), hint = "Ctrl+W")
    KeyButton("Reopen tab", { conn.combo(listOf(Vk.CTRL, Vk.SHIFT, Vk.letter('T'))) }, Modifier.weight(1f), hint = "Ctrl+Shift+T")
  }
  KeyRow {
    KeyButton("Previous tab", { conn.combo(listOf(Vk.CTRL, Vk.SHIFT, Vk.TAB)) }, Modifier.weight(1f), hint = "Ctrl+Shift+Tab")
    KeyButton("Next tab", { conn.combo(listOf(Vk.CTRL, Vk.TAB)) }, Modifier.weight(1f), hint = "Ctrl+Tab")
  }
  SectionTitle("Page")
  KeyRow {
    KeyButton("Zoom out", { conn.combo(listOf(Vk.CTRL, Vk.MINUS)) }, Modifier.weight(1f), icon = Icons.Filled.ZoomOut)
    KeyButton("Zoom 100%", { conn.combo(listOf(Vk.CTRL, '0'.code)) }, Modifier.weight(1f), icon = Icons.Filled.Search)
    KeyButton("Zoom in", { conn.combo(listOf(Vk.CTRL, Vk.PLUS)) }, Modifier.weight(1f), icon = Icons.Filled.ZoomIn)
  }
  KeyRow {
    KeyButton("Page up", { conn.tap(Vk.PGUP) }, Modifier.weight(1f), repeat = true)
    KeyButton("Page down", { conn.tap(Vk.PGDN) }, Modifier.weight(1f), repeat = true)
    KeyButton("Find", { conn.combo(listOf(Vk.CTRL, Vk.letter('F'))) }, Modifier.weight(1f), hint = "Ctrl+F")
  }
}

private data class PowerAction(
  val label: String,
  val icon: ImageVector,
  val action: Int,
  val hint: String?,
  /** Non-null = ask before doing it. */
  val confirm: String?,
)

private val quickActions = listOf(
  PowerAction("Lock", Icons.Filled.Lock, SystemAction.LOCK, "unlock on the PC", null),
  PowerAction("Screen off", Icons.Filled.TvOff, SystemAction.DISPLAY_OFF, "touchpad wakes it", null),
)

private val gatedActions = listOf(
  PowerAction("Sleep", Icons.Filled.Bedtime, SystemAction.SLEEP, null,
    "Put the PC to sleep now? Wake it with its own keyboard or power button. The phone can't wake it."),
  PowerAction("Sign out", Icons.AutoMirrored.Filled.Logout, SystemAction.SIGN_OUT, null,
    "Sign out of Windows now? Unsaved work in open apps may be lost."),
  PowerAction("Restart", Icons.Filled.RestartAlt, SystemAction.RESTART, "in 20 s",
    "Restart the PC? It restarts in 20 seconds, and you can cancel until then."),
  PowerAction("Shut down", Icons.Filled.PowerSettingsNew, SystemAction.SHUTDOWN, "in 20 s",
    "Shut down the PC? It shuts down in 20 seconds, and you can cancel until then."),
)

@Composable
private fun Power() {
  val conn = app.conn
  val caps by conn.caps.collectAsState()
  val state by conn.state.collectAsState()
  val online = state is LinkState.Online
  val allowed = online && caps and Proto.CAP_POWER != 0
  var confirm by remember { mutableStateOf<PowerAction?>(null) }
  var secondsLeft by remember { mutableIntStateOf(0) }

  LaunchedEffect(secondsLeft > 0) {
    while (secondsLeft > 0) {
      delay(1000)
      secondsLeft--
    }
  }

  if (!online) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
      Text("Not connected to the PC.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
    }
  }

  SectionTitle("Quick")
  KeyRow {
    quickActions.forEach { a ->
      KeyButton(a.label, { conn.system(a.action) }, Modifier.weight(1f), icon = a.icon, hint = a.hint, height = 84, enabled = online)
    }
  }

  SectionTitle("Needs permission on the PC")
  if (online && !allowed) {
    Note("Turned off on this PC. To allow them, right-click the PC Remote tray icon and tick \"$POWER_LABEL\".")
  }
  gatedActions.chunked(2).forEach { row ->
    KeyRow {
      row.forEach { a ->
        KeyButton(a.label, { confirm = a }, Modifier.weight(1f), icon = a.icon, hint = a.hint, height = 84, enabled = allowed)
      }
    }
  }

  Gap(4)
  if (secondsLeft > 0) {
    OutlinedButton(
      onClick = { conn.system(SystemAction.CANCEL_SHUTDOWN); secondsLeft = 0 },
      modifier = Modifier.fillMaxWidth(),
    ) { Text("Cancel restart / shut down ($secondsLeft s)") }
  } else {
    TextButton(onClick = { conn.system(SystemAction.CANCEL_SHUTDOWN) }, enabled = online, modifier = Modifier.fillMaxWidth()) {
      Text("Cancel a pending restart or shut down")
    }
  }
  Note("The phone can't type on the PC's lock screen or in admin windows unless PC Remote runs as administrator.")

  confirm?.let { a ->
    AlertDialog(
      onDismissRequest = { confirm = null },
      icon = { Icon(a.icon, null) },
      title = { Text(a.label) },
      text = { Text(a.confirm ?: "") },
      confirmButton = {
        Button(
          onClick = {
            conn.system(a.action)
            if (a.action == SystemAction.RESTART || a.action == SystemAction.SHUTDOWN) secondsLeft = 20
            confirm = null
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text(a.label) }
      },
      dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
    )
  }
}

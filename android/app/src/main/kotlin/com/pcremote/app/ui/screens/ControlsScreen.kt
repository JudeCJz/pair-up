@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pcremote.app.VolumeKeys
import com.pcremote.app.data.Vk
import com.pcremote.app.ui.KeyButton
import com.pcremote.app.ui.KeyRow
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import com.pcremote.app.ui.rememberHaptic
import com.pcremote.app.ui.settings
import kotlinx.coroutines.delay

@Composable
fun ControlsScreen() {
  var section by rememberSaveable { mutableIntStateOf(0) }
  val tabs = listOf("Media", "Slides", "Browser")
  if (section >= tabs.size) section = 0
  Column(Modifier.fillMaxSize()) {
    SecondaryTabRow(selectedTabIndex = section) {
      tabs.forEachIndexed { i, t ->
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
        else -> Browser()
      }
    }
  }
}

@Composable
private fun Media() {
  val conn = app.conn
  val media by conn.media.collectAsState()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  // Ask the PC what's playing while this tab is visible (a tiny packet every 1.5 s).
  LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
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
        Text("Nothing playing", style = MaterialTheme.typography.titleSmall)
      } else {
        Text(m.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (m.artist.isNotBlank()) Note(m.artist)
      }
    }
  }
  KeyRow {
    KeyButton("", { conn.tap(Vk.PREV_TRACK) }, Modifier.weight(1f), icon = Icons.Filled.SkipPrevious, height = 84, description = "Previous track")
    KeyButton("", { conn.tap(Vk.PLAY_PAUSE) }, Modifier.weight(1.4f), icon = Icons.Filled.PlayArrow, height = 84, emphasized = true, description = "Play or pause")
    KeyButton("", { conn.tap(Vk.NEXT_TRACK) }, Modifier.weight(1f), icon = Icons.Filled.SkipNext, height = 84, description = "Next track")
  }
  KeyRow {
    Spacer(Modifier.weight(1f))
    KeyButton("", { conn.tap(Vk.STOP) }, Modifier.weight(1.4f), icon = Icons.Filled.Stop, description = "Stop")
    Spacer(Modifier.weight(1f))
  }
  SectionTitle("Volume")
  VolumeSlider(media?.volume, media?.muted == true)
  KeyRow {
    KeyButton("", { conn.tap(Vk.VOL_DOWN) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.VolumeDown, repeat = true, height = 64, description = "Volume down")
    KeyButton("", { conn.tap(Vk.VOL_MUTE) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.VolumeOff, height = 64, description = "Mute")
    KeyButton("", { conn.tap(Vk.VOL_UP) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.VolumeUp, repeat = true, height = 64, description = "Volume up")
  }
}

/** Drag to set the PC's exact volume. Shows the PC's real level when not being dragged. */
@Composable
private fun VolumeSlider(pcVolume: Int?, muted: Boolean) {
  val conn = app.conn
  var dragging by remember { mutableStateOf(false) }
  var local by remember { mutableFloatStateOf(0f) }
  var lastSent by remember { mutableLongStateOf(0L) }
  val shown = if (dragging || pcVolume == null) local else pcVolume.toFloat()
  Row(verticalAlignment = Alignment.CenterVertically) {
    Slider(
      value = shown,
      onValueChange = {
        dragging = true
        local = it
        val now = SystemClock.uptimeMillis()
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
  // Every row uses equal-weight buttons of one height, so the grid lines up.
  KeyRow {
    KeyButton("", { conn.tap(Vk.LEFT) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.ArrowBack, height = 112, description = "Previous slide")
    KeyButton("", { conn.tap(Vk.RIGHT) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.ArrowForward, height = 112, emphasized = true, description = "Next slide")
  }
  KeyRow {
    KeyButton("Black", { conn.tap(Vk.letter('B')) }, Modifier.weight(1f), icon = Icons.Filled.DarkMode, height = 64, description = "Black screen")
    KeyButton("End", { conn.tap(Vk.ESC) }, Modifier.weight(1f), icon = Icons.Filled.Close, height = 64, description = "End show")
  }
  SectionTitle("Start")
  KeyRow {
    KeyButton("PowerPoint", { conn.tap(Vk.f(5)) }, Modifier.weight(1f), icon = Icons.Filled.Slideshow, height = 64)
    KeyButton("From here", { conn.combo(listOf(Vk.SHIFT, Vk.f(5))) }, Modifier.weight(1f), icon = Icons.Filled.Slideshow, height = 64,
      description = "PowerPoint, from the current slide")
    KeyButton("Google", { conn.combo(listOf(Vk.CTRL, Vk.f(5))) }, Modifier.weight(1f), icon = Icons.Filled.Slideshow, height = 64,
      description = "Google Slides")
  }
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
    ListItem(
      colors = ListItemDefaults.colors(containerColor = Color.Transparent),
      modifier = Modifier.toggleable(
        value = s.volumeKeysForSlides,
        role = Role.Switch,
        onValueChange = { v -> app.prefs.update { it.copy(volumeKeysForSlides = v) } },
      ),
      headlineContent = { Text("Volume keys turn slides") },
      trailingContent = { Switch(checked = s.volumeKeysForSlides, onCheckedChange = null) },
    )
  }
}

@Composable
private fun Browser() {
  val conn = app.conn
  KeyRow {
    KeyButton("", { conn.tap(Vk.BROWSER_BACK) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.ArrowBack, description = "Back")
    KeyButton("", { conn.tap(Vk.BROWSER_FORWARD) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.ArrowForward, description = "Forward")
    KeyButton("", { conn.tap(Vk.BROWSER_REFRESH) }, Modifier.weight(1f), icon = Icons.Filled.Refresh, description = "Reload")
  }
  KeyRow {
    KeyButton("", { conn.tap(Vk.BROWSER_HOME) }, Modifier.weight(1f), icon = Icons.Filled.Home, description = "Home page")
    KeyButton("", { conn.combo(listOf(Vk.CTRL, Vk.letter('L'))) }, Modifier.weight(1f), icon = Icons.Filled.Search, description = "Address bar")
    KeyButton("", { conn.tap(Vk.f(11)) }, Modifier.weight(1f), icon = Icons.Filled.Fullscreen, description = "Full screen")
  }
  SectionTitle("Tabs")
  KeyRow {
    KeyButton("New", { conn.combo(listOf(Vk.CTRL, Vk.letter('T'))) }, Modifier.weight(1f), description = "New tab")
    KeyButton("Close", { conn.combo(listOf(Vk.CTRL, Vk.letter('W'))) }, Modifier.weight(1f), description = "Close tab")
    KeyButton("Reopen", { conn.combo(listOf(Vk.CTRL, Vk.SHIFT, Vk.letter('T'))) }, Modifier.weight(1f), description = "Reopen closed tab")
  }
  KeyRow {
    KeyButton("Previous", { conn.combo(listOf(Vk.CTRL, Vk.SHIFT, Vk.TAB)) }, Modifier.weight(1f), description = "Previous tab")
    KeyButton("Next", { conn.combo(listOf(Vk.CTRL, Vk.TAB)) }, Modifier.weight(1f), description = "Next tab")
  }
  SectionTitle("Page")
  KeyRow {
    KeyButton("", { conn.combo(listOf(Vk.CTRL, Vk.MINUS)) }, Modifier.weight(1f), icon = Icons.Filled.ZoomOut, description = "Zoom out")
    KeyButton("100%", { conn.combo(listOf(Vk.CTRL, '0'.code)) }, Modifier.weight(1f), description = "Reset zoom")
    KeyButton("", { conn.combo(listOf(Vk.CTRL, Vk.PLUS)) }, Modifier.weight(1f), icon = Icons.Filled.ZoomIn, description = "Zoom in")
  }
  KeyRow {
    KeyButton("Page up", { conn.tap(Vk.PGUP) }, Modifier.weight(1f), repeat = true)
    KeyButton("Page down", { conn.tap(Vk.PGDN) }, Modifier.weight(1f), repeat = true)
    KeyButton("Find", { conn.combo(listOf(Vk.CTRL, Vk.letter('F'))) }, Modifier.weight(1f))
  }
}

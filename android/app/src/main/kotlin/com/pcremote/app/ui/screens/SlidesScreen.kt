package com.pcremote.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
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

/**
 * Presenter remote, opened from the More tab's "Slides" card (it was a section of the Controls tab
 * until 1.4.1). While this page is on screen, the phone's volume buttons can turn slides: it claims
 * [VolumeKeys.handler], which MainActivity.dispatchKeyEvent reads, and lets go when it closes.
 */
@Composable
fun SlidesScreen(onBack: () -> Unit) {
  BackHandler(onBack = onBack)
  Column(Modifier.fillMaxSize()) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to More") }
      Text("Slides", style = MaterialTheme.typography.titleMedium)
    }
    Column(
      Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(Ui.Gap),
    ) {
      Slides()
    }
  }
}

@Composable
private fun Slides() {
  val conn = app.conn
  val s = settings()
  val haptic by rememberUpdatedState(rememberHaptic())
  // While this page is open, the phone's volume buttons can change slides (up = previous, down = next).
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
      supportingContent = { Note("While this page is open: volume down = next, volume up = previous") },
      trailingContent = { Switch(checked = s.volumeKeysForSlides, onCheckedChange = null) },
    )
  }
}

package com.pcremote.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pcremote.app.data.Vk
import com.pcremote.app.ui.ClickSound
import com.pcremote.app.ui.ClickTone
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.NeuCard
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import com.pcremote.app.ui.dotFamily
import kotlinx.coroutines.delay

@Composable
fun MediaScreen(onBack: () -> Unit) {
  BackHandler(onBack = onBack)

  DisposableEffect(Unit) {
    MoreNav.subTitle = "Media"
    MoreNav.subBack = onBack
    MoreNav.subAction = null
    onDispose {
      MoreNav.subTitle = null
      MoreNav.subBack = null
      MoreNav.subAction = null
    }
  }

  val media by app.conn.media.collectAsState()
  val lifecycle = LocalLifecycleOwner.current.lifecycle

  LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        app.conn.requestMediaInfo()
        delay(1500)
      }
    }
  }

  var draggingVolume by remember { mutableStateOf(false) }
  var sliderVolume by remember { mutableFloatStateOf((media?.volume ?: 50).toFloat()) }
  LaunchedEffect(media?.volume, draggingVolume) {
    if (!draggingVolume) {
      media?.volume?.let { sliderVolume = it.toFloat().coerceIn(0f, 100f) }
    }
  }

  fun sendMediaKey(vk: Int) {
    ClickSound.play(ClickTone.ACTION)
    app.conn.tap(vk)
    app.conn.requestMediaInfo()
  }

  val title = media?.title?.takeIf { it.isNotBlank() } ?: "Nothing playing"
  val artist = media?.artist?.takeIf { it.isNotBlank() }
  val playing = media?.playing == true
  val muted = media?.muted == true

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(Jn.Black)
      .verticalScroll(rememberScrollState())
      .padding(Ui.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    // Now playing card
    NeuCard(modifier = Modifier.fillMaxWidth()) {
      Column(
        modifier = Modifier.fillMaxWidth().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.MusicNote, contentDescription = null, tint = Jn.Red, modifier = Modifier.size(20.dp))
            Text("NOW PLAYING", style = MaterialTheme.typography.labelMedium, color = Jn.Muted)
          }
          Surface(
            shape = RoundedCornerShape(999.dp),
            color = if (playing) Jn.Red.copy(alpha = 0.18f) else Jn.Raised,
          ) {
            Text(
              text = if (playing) "Playing" else "Paused",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = if (playing) Jn.Red else Jn.Muted,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
          }
        }
        Text(
          text = title,
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.Bold,
          color = Jn.White,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        if (artist != null) {
          Text(
            text = artist,
            style = MaterialTheme.typography.bodyMedium,
            color = Jn.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }

    // Playback controls card
    NeuCard(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = { sendMediaKey(Vk.PREV_TRACK) }, modifier = Modifier.size(48.dp)) {
          Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous track", tint = Jn.White, modifier = Modifier.size(30.dp))
        }
        Box(
          modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .background(Jn.Red)
            .clickable { sendMediaKey(Vk.PLAY_PAUSE) },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (playing) "Pause" else "Play",
            tint = Color.White,
            modifier = Modifier.size(34.dp),
          )
        }
        IconButton(onClick = { sendMediaKey(Vk.STOP) }, modifier = Modifier.size(48.dp)) {
          Icon(Icons.Filled.Stop, contentDescription = "Stop", tint = Jn.White, modifier = Modifier.size(28.dp))
        }
        IconButton(onClick = { sendMediaKey(Vk.NEXT_TRACK) }, modifier = Modifier.size(48.dp)) {
          Icon(Icons.Filled.SkipNext, contentDescription = "Next track", tint = Jn.White, modifier = Modifier.size(30.dp))
        }
      }
    }

    // Volume card
    NeuCard(modifier = Modifier.fillMaxWidth()) {
      Column(
        modifier = Modifier.fillMaxWidth().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("VOLUME", style = MaterialTheme.typography.labelMedium, color = Jn.Muted)
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (muted) {
              Text("Muted", style = MaterialTheme.typography.labelSmall, color = Jn.Red, fontWeight = FontWeight.SemiBold)
            }
            Text(
              text = "${sliderVolume.toInt()}%",
              fontFamily = dotFamily(),
              style = MaterialTheme.typography.titleMedium,
              color = Jn.White,
            )
          }
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          IconButton(onClick = { sendMediaKey(Vk.VOL_MUTE) }) {
            Icon(
              imageVector = if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
              contentDescription = if (muted) "Unmute" else "Mute",
              tint = if (muted) Jn.Red else Jn.White,
            )
          }
          IconButton(onClick = { sendMediaKey(Vk.VOL_DOWN) }) {
            Icon(Icons.AutoMirrored.Filled.VolumeDown, contentDescription = "Volume down", tint = Jn.White)
          }
          Slider(
            value = sliderVolume,
            onValueChange = { value ->
              draggingVolume = true
              sliderVolume = value
              app.conn.setVolume(value.toInt())
            },
            onValueChangeFinished = {
              draggingVolume = false
              app.conn.requestMediaInfo()
            },
            valueRange = 0f..100f,
            colors = SliderDefaults.colors(
              thumbColor = Jn.Red,
              activeTrackColor = Jn.Red,
              inactiveTrackColor = Jn.Pressed,
            ),
            modifier = Modifier.weight(1f),
          )
          IconButton(onClick = { sendMediaKey(Vk.VOL_UP) }) {
            Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = "Volume up", tint = Jn.White)
          }
        }
      }
    }
    Spacer(Modifier.height(8.dp))
  }
}

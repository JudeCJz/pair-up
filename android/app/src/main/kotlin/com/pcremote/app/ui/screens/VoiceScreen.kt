package com.pcremote.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pcremote.app.VoiceService
import com.pcremote.app.VoiceState
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Hear the room at the PC through its microphone, and talk through its speakers. */
@Composable
fun VoiceScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val listening by VoiceService.listening.collectAsState()
  val talking by VoiceService.talking.collectAsState()
  val pc = app.prefs.pc.collectAsState().value?.name ?: "the PC"
  BackHandler(onBack = onBack)

  val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
    if (ok) VoiceService.setTalking(context, true)
    else Toast.makeText(context, "Without the microphone the PC can't hear you. Allow it in Android's app settings.", Toast.LENGTH_LONG).show()
  }

  Column(
    Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding().verticalScroll(rememberScrollState()),
  ) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) }
      Text("Microphone & voice", style = MaterialTheme.typography.titleMedium, color = Jn.White)
    }
    Column(Modifier.padding(horizontal = Ui.ScreenPadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      VoiceRow(Icons.Filled.Hearing, "Listen", "Hear the room through the microphone of $pc", listening) { VoiceService.setListening(context, it) }
      if (listening.active) {
        Meter(VoiceService.level.collectAsState().value, "Loudness at the PC")
        val gain by app.prefs.micGain.collectAsState()
        LabelledSlider("Louder", "${(gain * 100).roundToInt()} %", gain, 1f..8f) { app.prefs.setMicGain(it) }
      }

      HorizontalDivider(color = Jn.Border)

      VoiceRow(Icons.Filled.RecordVoiceOver, "Speak", "Your voice comes out of the speakers of $pc", talking) { on ->
        when {
          !on -> VoiceService.setTalking(context, false)
          hasMic(context) -> VoiceService.setTalking(context, true)
          else -> askMic.launch(Manifest.permission.RECORD_AUDIO)
        }
      }
      if (talking.active) {
        Meter(VoiceService.voice.collectAsState().value, "Your voice")
        PcVolume()
      }

      HorizontalDivider(color = Jn.Border)
      Note("While you listen, the PC shows a notification that its microphone is on. Both go on with the screen off until you stop them.")
      if (listening.active && talking.active) Note("Listening pauses while you talk, so you don't hear your own voice come back.")
    }
  }
}

private val VoiceState.active get() = this == VoiceState.On || this == VoiceState.Connecting

private fun hasMic(context: Context) =
  ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Composable
private fun VoiceRow(icon: ImageVector, title: String, about: String, state: VoiceState, onChange: (Boolean) -> Unit) {
  Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, tint = if (state == VoiceState.On) Jn.Red else Jn.White, modifier = Modifier.size(28.dp))
    Spacer(Modifier.size(16.dp))
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White)
      Text(
        when (state) {
          VoiceState.Off, VoiceState.On -> about
          VoiceState.Connecting -> "Connecting…"
          is VoiceState.Error -> state.message
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (state is VoiceState.Error) MaterialTheme.colorScheme.error else Jn.Muted,
      )
    }
    Spacer(Modifier.size(12.dp))
    Switch(checked = state.active, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = title })
  }
}

@Composable
private fun Meter(level: Float, what: String) {
  // Speech is mostly quiet: the square root makes it visible.
  val shown by animateFloatAsState(kotlin.math.sqrt(level.coerceIn(0f, 1f)), label = "level")
  LinearProgressIndicator(
    progress = { shown },
    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).semantics { contentDescription = what },
    color = Jn.Red, trackColor = Jn.Raised, gapSize = 0.dp, drawStopIndicator = {},
  )
}

@Composable
private fun LabelledSlider(title: String, value: String, at: Float, range: ClosedFloatingPointRange<Float>, onDone: () -> Unit = {}, onChange: (Float) -> Unit) {
  Column {
    Row {
      Text(title, style = MaterialTheme.typography.bodyMedium, color = Jn.White, modifier = Modifier.weight(1f))
      Text(value, style = MaterialTheme.typography.labelLarge, color = Jn.Red)
    }
    Slider(at.coerceIn(range), onChange, valueRange = range, onValueChangeFinished = onDone, modifier = Modifier.semantics { contentDescription = title })
  }
}

/** The PC's own volume decides whether anyone hears the voice. */
@Composable
private fun PcVolume() {
  val media by app.conn.media.collectAsState()
  var moving by remember { mutableStateOf<Float?>(null) }
  LaunchedEffect(Unit) { while (true) { app.conn.requestMediaInfo(); delay(2000) } }
  LaunchedEffect(media) { if (moving == null) return@LaunchedEffect; delay(600); moving = null }
  val m = media ?: return
  val v = moving ?: m.volume.toFloat()
  LabelledSlider("PC volume", if (m.muted) "Muted" else "${v.roundToInt()} %", v, 0f..100f, onDone = { app.conn.setVolume(v.roundToInt()); app.conn.requestMediaInfo() }) { moving = it }
  if (m.muted) Note("The PC is muted: nobody hears you. Unmute it with the mute key or the volume mixer.")
}

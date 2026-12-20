package com.pcremote.app.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.app
import kotlin.math.roundToInt

/**
 * v1.4.1 "Boost" slider for the Speaker card: real gain on the PC sound, 100 % (off) to 400 %
 * in 10 % steps. SpeakerService applies it live, with a limiter so loud parts don't clip.
 */
@Composable
fun SpeakerBoostPercent() {
  val pct by app.prefs.speakerBoostPct.collectAsState()
  Spacer(Modifier.height(8.dp))
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text("Boost", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    Text(
      if (pct <= 100) "100% (off)" else "$pct%",
      style = MaterialTheme.typography.labelLarge,
      color = if (pct <= 100) Jn.Muted else Jn.Red,
    )
  }
  Slider(
    value = pct.toFloat(),
    onValueChange = { app.prefs.setSpeakerBoostPct((it / 10f).roundToInt() * 10) },
    valueRange = 100f..400f,
    steps = 29, // 10 % steps
    modifier = Modifier.semantics {
      contentDescription = "Speaker boost"
      stateDescription = "$pct percent"
    },
  )
  if (pct >= 250) Note("Loud parts are squeezed so they don't clip. Small speakers can still rattle.")
}

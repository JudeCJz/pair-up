package com.pcremote.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.app
import kotlin.math.roundToInt

/**
 * Compact inline Boost slider (100 % .. 400 % in 10 % steps).
 */
@Composable
fun SpeakerBoostPercent() {
  val pct by app.prefs.speakerBoostPct.collectAsState()
  Row(
    Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Text("Boost", style = MaterialTheme.typography.labelMedium, color = Jn.Muted)
    Slider(
      value = pct.toFloat(),
      onValueChange = { app.prefs.setSpeakerBoostPct((it / 10f).roundToInt() * 10) },
      valueRange = 100f..400f,
      steps = 29,
      modifier = Modifier.weight(1f).semantics {
        contentDescription = "Speaker boost"
        stateDescription = "$pct percent"
      },
    )
    Text(
      if (pct <= 100) "100%" else "$pct%",
      style = MaterialTheme.typography.labelLarge,
      color = if (pct <= 100) Jn.Muted else Jn.Red,
      textAlign = TextAlign.End,
      modifier = Modifier.widthIn(min = 42.dp),
    )
  }
}

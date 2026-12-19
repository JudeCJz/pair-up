package com.pcremote.app.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pcremote.app.data.Transfers
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.Proto
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.app
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** v1.4 A entries of the More tab (called from MoreScreen's `// v1.4 A entries` block). */
@Composable
fun V14aMoreEntries() {
  ExtraOpenCard(Icons.AutoMirrored.Filled.PlaylistPlay, "Macros", "Several steps in one tap") { MoreNav.macros = true }
  PcPhotoCard()
}

@Composable
private fun ExtraOpenCard(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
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

/** Laptop camera photo: saved to the phone's Pictures/PC Remote (and on the PC). */
@Composable
private fun PcPhotoCard() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val state by app.conn.state.collectAsState()
  val caps by app.conn.caps.collectAsState()
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<String?>(null) }
  var failed by remember { mutableStateOf(false) }
  var preview by remember { mutableStateOf<ImageBitmap?>(null) }
  val turnedOff = state is LinkState.Online && caps and Proto.CAP_CAMERA == 0

  Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.PhotoCamera, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
          Text("PC camera photo", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          Text("Saved to Pictures/PC Remote", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      Spacer(Modifier.height(8.dp))
      Note(
        if (turnedOff) "Turned off on the PC. Tick \"Allow phones to take camera photos\" in its tray menu."
        else "Uses the laptop's camera. The photo is also saved on the PC.",
      )
      Spacer(Modifier.height(12.dp))
      Button(
        enabled = !busy,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
          busy = true
          result = null
          scope.launch {
            val r = Transfers.pcPhoto(context)
            // Small preview only: decode at a fraction of the size to stay light on memory.
            preview = r.png?.let { png -> withContext(Dispatchers.Default) { thumbnail(png) } }
            result = r.message
            failed = r.png == null
            busy = false
          }
        },
      ) { Text(if (busy) "Taking photo…" else "Take photo") }
      if (busy) {
        Spacer(Modifier.height(8.dp))
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
      }
      preview?.let {
        Spacer(Modifier.height(12.dp))
        Image(
          it, "Last PC camera photo",
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(12.dp)),
        )
      }
      result?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, style = MaterialTheme.typography.bodySmall,
          color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
      }
    }
  }
}

private fun thumbnail(png: ByteArray): ImageBitmap? = runCatching {
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
  var sample = 1
  while (bounds.outWidth / (sample * 2) >= 640) sample *= 2
  BitmapFactory.decodeByteArray(png, 0, png.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

/**
 * "Boost" slider for the Speaker card (v1.4 A): LoudnessEnhancer gain 0..+12 dB on the phone's
 * playback of PC sound; SpeakerService picks up changes live.
 */
@Composable
fun SpeakerBoost() {
  val db by app.prefs.speakerBoostDb.collectAsState()
  Spacer(Modifier.height(8.dp))
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text("Boost", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    Text(if (db == 0) "Off" else "+$db dB", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
  }
  Slider(
    value = db.toFloat(),
    onValueChange = { app.prefs.setSpeakerBoostDb(it.roundToInt()) },
    valueRange = 0f..12f,
    steps = 11,
    modifier = Modifier.semantics { contentDescription = "Speaker boost" },
  )
  if (db >= 9) Note("Very loud settings can crackle on small speakers.")
}

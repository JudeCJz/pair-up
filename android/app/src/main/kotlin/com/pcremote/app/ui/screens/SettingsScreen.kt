@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.pcremote.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pcremote.app.BuildConfig
import com.pcremote.app.data.SavedPc
import com.pcremote.app.data.Settings
import com.pcremote.app.ui.BackTo
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.app
import com.pcremote.app.ui.settings
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(pc: SavedPc, onBack: () -> Unit, onChangePc: () -> Unit) {
  BackTo(onBack)
  val s = settings()
  fun set(f: (Settings) -> Settings) = app.prefs.update(f)
  var confirmForget by remember { mutableStateOf(false) }
  // ListItem already has a 16dp inset; titles and buttons get the same 16dp so everything lines up.
  val inset = Modifier.padding(horizontal = 16.dp)

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
      )
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
      SectionTitle("Touchpad", inset)
      SliderSetting("Pointer speed", s.pointerSpeed, 0.4f..3f) { v -> set { it.copy(pointerSpeed = v) } }
      SwitchSetting("Pointer acceleration", "Fast swipes move the pointer further, slow ones stay precise", s.acceleration) { v -> set { it.copy(acceleration = v) } }
      SliderSetting("Scroll speed", s.scrollSpeed, 0.3f..3f) { v -> set { it.copy(scrollSpeed = v) } }
      SwitchSetting("Reverse scroll direction", "Off: the page moves with your fingers, as on the phone", s.reverseScroll) { v -> set { it.copy(reverseScroll = v) } }
      SwitchSetting("Tap to click", "Tap = left click, two-finger tap = right click", s.tapToClick) { v -> set { it.copy(tapToClick = v) } }

      SectionTitle("Gamepad", inset)
      SwitchSetting("Tilt to steer", "Tilt the phone like a steering wheel to move the left stick", s.tiltSteering) { v -> set { it.copy(tiltSteering = v) } }

      SectionTitle("General", inset)
      SwitchSetting("Vibrate on press", null, s.haptics) { v -> set { it.copy(haptics = v) } }
      SwitchSetting("Keep screen on while connected", null, s.keepScreenOn) { v -> set { it.copy(keepScreenOn = v) } }
      ListItem(
        headlineContent = { Text("Theme") },
        supportingContent = {
          SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            listOf("System", "Light", "Dark").forEachIndexed { i, t ->
              SegmentedButton(selected = s.theme == i, onClick = { set { it.copy(theme = i) } }, shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text(t) }
            }
          }
        },
      )

      SectionTitle("Paired PC", inset)
      ListItem(headlineContent = { Text(pc.name) }, supportingContent = { Text(pc.host) })
      FlowRow(inset, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onChangePc) { Text("Connect to another PC") }
        TextButton(onClick = { confirmForget = true }) { Text("Forget this PC", color = MaterialTheme.colorScheme.error) }
      }

      SectionTitle("About", inset)
      ListItem(
        headlineContent = { Text("PC Remote ${BuildConfig.VERSION_NAME}") },
        supportingContent = { Text("No ads, no account, no tracking. Works only on your own Wi-Fi network.") },
      )
    }
  }

  if (confirmForget) {
    AlertDialog(
      onDismissRequest = { confirmForget = false },
      title = { Text("Forget ${pc.name}?") },
      text = { Text("This phone disconnects. To use this PC again you'll need its PIN.") },
      confirmButton = {
        Button(
          onClick = {
            confirmForget = false
            app.conn.stop()
            app.prefs.savePc(null)
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text("Forget") }
      },
      dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
    )
  }
}

/** The whole row toggles (big target, read as one switch by TalkBack). */
@Composable
private fun SwitchSetting(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
  ListItem(
    headlineContent = { Text(title) },
    supportingContent = subtitle?.let { { Text(it) } },
    trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    modifier = Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
  )
}

@Composable
private fun SliderSetting(title: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
  ListItem(
    headlineContent = {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f))
        Text("${(value * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
      }
    },
    supportingContent = {
      Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.semantics { contentDescription = title })
    },
  )
}

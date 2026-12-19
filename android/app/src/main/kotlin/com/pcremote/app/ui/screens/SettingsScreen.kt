@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.pcremote.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.runtime.saveable.rememberSaveable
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
      SwitchSetting("Pointer acceleration", null, s.acceleration) { v -> set { it.copy(acceleration = v) } }
      SliderSetting("Scroll speed", s.scrollSpeed, 0.3f..3f) { v -> set { it.copy(scrollSpeed = v) } }
      SwitchSetting("Reverse scroll direction", null, s.reverseScroll) { v -> set { it.copy(reverseScroll = v) } }
      SwitchSetting("Tap to click", null, s.tapToClick) { v -> set { it.copy(tapToClick = v) } }

      SectionTitle("Gamepad", inset)
      SwitchSetting("Tilt to steer", null, s.tiltSteering) { v -> set { it.copy(tiltSteering = v) } }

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

      SectionTitle("How to use", inset)
      Help()

      SectionTitle("Paired PC", inset)
      ListItem(headlineContent = { Text(pc.name) }, supportingContent = { Text(pc.host) })
      FlowRow(inset, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onChangePc) { Text("Connect to another PC") }
        TextButton(onClick = { confirmForget = true }) { Text("Forget this PC", color = MaterialTheme.colorScheme.error) }
      }

      SectionTitle("About", inset)
      ListItem(headlineContent = { Text("PC Remote ${BuildConfig.VERSION_NAME}") })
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

/** Every section's features and gestures, kept here so the remote screens stay uncluttered. */
private val helpTopics = listOf(
  "Touchpad" to listOf(
    "1 finger: move the pointer",
    "Tap: left click · 2-finger tap: right click · 3-finger tap: middle click",
    "2 fingers: scroll",
    "Drag: tap, then quickly touch again and move",
    "Side strip: top button = air mouse (point the phone, hold your thumb on the pad); below = scroll wheel",
    "Bottom: left / middle / right buttons (hold to drag)",
    "Power row: lock, screen off, sleep, sign out, restart, shut down. The last four need \"Allow power controls\" ticked in the PC's tray menu",
  ),
  "Keyboard" to listOf(
    "Type box: text appears on the PC as you type, corrections included",
    "Ctrl / Alt / Shift / Win: tap = next key only, double-tap = keep held",
    "Keys: Esc, Tab, Delete, Backspace, Home, End, Page Up/Down, arrows (hold to repeat)",
    "F1–F12, and 27 Windows shortcuts (editing, windows, system)",
  ),
  "Screen" to listOf(
    "Shows the PC's main screen live",
    "Mouse mode: tap = click, hold = right-click, drag = drag, pinch = zoom the picture, 2 fingers = scroll",
    "Touch mode: your fingers act as a real touchscreen on the PC (pinch, swipe and scroll inside apps)",
    "Top bar: exit, mouse / touch mode, PC sound on the phone, HD / SD quality, keyboard, fit to screen",
  ),
  "Controls" to listOf(
    "Media: what's playing, play/pause, previous/next, stop, volume slider and buttons",
    "Slides: previous/next, black screen, end show; start in PowerPoint (from the start or from here) or Google Slides; phone volume keys can turn slides",
    "Browser: back, forward, reload, home, address bar, full screen, tabs, zoom, page up/down, find",
  ),
  "More" to listOf(
    "Gamepad: Xbox controller. Double-tap and hold a stick to click it; tilt to steer. Needs the free ViGEmBus driver on the PC (tray menu → Gamepad)",
    "Phone as speaker: the PC's sound plays on this phone, also with the screen off",
    "Files: send files to the PC's Downloads\\PC Remote, or use Share → PC Remote in any app. From the PC: tray menu → Send a file to the phone",
    "Clipboard: copy on one device, paste on the other",
    "My layouts: build your own pads of shortcut, text or mouse buttons",
  ),
  "PC tray icon" to listOf(
    "Click: pairing PIN and the PC's address",
    "Right-click: send a file, fix firewall, run as administrator (to control admin windows), start with Windows, allow power controls, change PIN, forget phones",
  ),
)

@Composable
private fun Help() {
  var open by rememberSaveable { mutableStateOf<String?>(null) }
  helpTopics.forEach { (topic, lines) ->
    val expanded = open == topic
    ListItem(
      headlineContent = { Text(topic) },
      trailingContent = { Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null) },
      modifier = Modifier.clickable { open = if (expanded) null else topic },
    )
    if (expanded) {
      Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        lines.forEach { line ->
          Row {
            Text("•  ", color = MaterialTheme.colorScheme.primary)
            Text(line, style = MaterialTheme.typography.bodyMedium)
          }
        }
      }
    }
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

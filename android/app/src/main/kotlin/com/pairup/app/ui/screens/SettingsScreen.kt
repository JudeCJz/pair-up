@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.pairup.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pairup.app.BuildConfig
import com.pairup.app.data.SavedPc
import com.pairup.app.data.Settings
import com.pairup.app.net.LinkState
import com.pairup.app.net.WsClient
import com.pairup.app.start
import com.pairup.app.ui.AppThemes
import com.pairup.app.ui.BackTo
import com.pairup.app.ui.Jn
import com.pairup.app.ui.Ui
import com.pairup.app.ui.ReorderableColumn
import com.pairup.app.ui.app
import com.pairup.app.ui.neuPressed
import com.pairup.app.ui.neuRaised
import com.pairup.app.ui.settings
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(pc: SavedPc, onBack: () -> Unit, onChangePc: () -> Unit, onEditTabs: () -> Unit, section: String? = null) {
  BackTo(onBack)
  val s = settings()
  fun set(f: (Settings) -> Settings) = app.prefs.update(f)
  var confirmForget by remember { mutableStateOf(false) }
  var showHelp by rememberSaveable { mutableStateOf(false) }

  CompositionLocalProvider(LocalSection provides section) {
  Scaffold(
    containerColor = Jn.Black,
    topBar = {
      TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Jn.Black),
        title = { Text("Settings", fontWeight = FontWeight.SemiBold, color = Jn.White) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) } },
        actions = { IconButton(onClick = { AppNav.search(null) }) { Icon(Icons.Filled.Search, "Search everything", tint = Jn.White) } },
      )
    },
  ) { padding ->
    Column(
      Modifier
        .padding(padding)
        .fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = Ui.ScreenPadding, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Category(S_TOUCH) {
        CompactSlider("Pointer speed", s.pointerSpeed, 0.4f..3f) { v -> set { it.copy(pointerSpeed = v) } }
        RowDivider()
        CompactSlider("Scroll speed", s.scrollSpeed, 0.3f..3f) { v -> set { it.copy(scrollSpeed = v) } }
        RowDivider()
        CompactSwitch("Pointer acceleration", s.acceleration) { v -> set { it.copy(acceleration = v) } }
        RowDivider()
        CompactSwitch("Reverse scroll direction", s.reverseScroll) { v -> set { it.copy(reverseScroll = v) } }
        RowDivider()
        CompactSwitch("Tap to click", s.tapToClick) { v -> set { it.copy(tapToClick = v) } }
        RowDivider()
        CompactSwitch("Tilt to steer (Gamepad)", s.tiltSteering) { v -> set { it.copy(tiltSteering = v) } }
        RowDivider()
        CompactSwitch("Game rumble vibrates the phone (Gamepad)", s.gameRumble) { v -> set { it.copy(gameRumble = v) } }
      }

      Category(S_APP) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text("Color theme", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AppThemes.forEach { t ->
              val active = s.theme == t.id
              val shape = RoundedCornerShape(10.dp)
              Row(
                Modifier
                  .then(if (active) Modifier.neuPressed(10.dp, t.pressed) else Modifier.neuRaised(10.dp, elevation = 3.dp))
                  .clip(shape)
                  .then(if (active) Modifier.border(1.dp, t.accent, shape) else Modifier)
                  .clickable { set { it.copy(theme = t.id) } }
                  .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Box(Modifier.size(12.dp).background(t.accent, CircleShape).border(1.dp, t.base, CircleShape))
                Text(t.name, style = MaterialTheme.typography.labelMedium, color = if (active) Jn.White else Jn.Muted)
              }
            }
          }
        }
        RowDivider()
        Row(Modifier.fillMaxWidth().clickable(onClick = onEditTabs).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text("Main tabs", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
            Text("Choose and order the pages in the bottom bar", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
          }
          Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Jn.Muted)
        }
        RowDivider()
        CompactSwitch("Vibrate on press", s.haptics) { v -> set { it.copy(haptics = v) } }
        RowDivider()
        CompactSwitch("Keep screen on while connected", s.keepScreenOn) { v -> set { it.copy(keepScreenOn = v) } }
      }

      Category(S_SECURITY) {
        // v1.4 A settings
        V14aSettings()
        // /v1.4 A settings
      }

      val powerOrder by app.prefs.powerOrder.collectAsState()
      val powerHidden by app.prefs.powerHidden.collectAsState()
      var editPowerBar by remember { mutableStateOf(false) }
      Category(S_POWER) {
        Row(
          Modifier
            .fillMaxWidth()
            .clickable { editPowerBar = !editPowerBar }
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(Modifier.weight(1f)) {
            Text("Arrange and hide power buttons", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
            Text("Behind the power button at the top", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
          }
          Icon(if (editPowerBar) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = Jn.Muted)
        }
        if (editPowerBar) {
          RowDivider()
          ReorderableColumn(
            items = powerOrder,
            onMove = { from, to ->
              val next = powerOrder.toMutableList()
              next.add(to, next.removeAt(from))
              app.prefs.setPowerOrder(next)
            },
          ) { idx, key, isDragging ->
            val isHidden = key in powerHidden
            val label = com.pairup.app.data.Prefs.POWER_ITEM_LABELS[key] ?: key
            Column(Modifier.fillMaxWidth().background(if (isDragging) Jn.Card else Color.Transparent)) {
              Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                com.pairup.app.ui.powerItemIcon(key)?.let {
                  Icon(it, null, tint = if (isHidden) Jn.Muted else Jn.White, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.size(12.dp))
                }
                Text(
                  label,
                  style = MaterialTheme.typography.bodyMedium,
                  color = if (isHidden) Jn.Muted else Jn.White,
                  modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { app.prefs.setPowerHidden(key, !isHidden) }) {
                  Icon(
                    if (isHidden) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    if (isHidden) "Show $label in the power bar" else "Hide $label from the power bar",
                    tint = if (isHidden) Jn.Muted else Jn.White,
                  )
                }
                Icon(Icons.Rounded.DragHandle, "Long-press and drag to reorder", tint = if (isDragging) Jn.White else Jn.Muted)
              }
              if (idx < powerOrder.lastIndex) RowDivider()
            }
          }
          RowDivider()
          Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Long-press a row and drag to move it.", style = MaterialTheme.typography.bodySmall, color = Jn.Muted, modifier = Modifier.weight(1f))
            TextButton(onClick = { app.prefs.resetPowerBar() }) { Text("Reset", color = Jn.Red) }
          }
        }
      }

      val moreOrder by app.prefs.moreOrder.collectAsState()
      val moreHidden by app.prefs.moreHidden.collectAsState()
      val moreList by app.prefs.moreList.collectAsState()
      var editMoreTools by remember { mutableStateOf(false) }
      Category("More tools") {
        CompactSwitch("Grid view", !moreList) { app.prefs.setMoreList(!it) }
        RowDivider()
        Row(
          Modifier
            .fillMaxWidth()
            .clickable { editMoreTools = !editMoreTools }
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(Modifier.weight(1f)) {
            Text("Arrange and hide tools", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
            Text("Shown in the More tab", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
          }
          Icon(if (editMoreTools) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = Jn.Muted)
        }
        if (editMoreTools) {
          RowDivider()
          ReorderableColumn(
            items = moreOrder,
            onMove = { from, to ->
              val next = moreOrder.toMutableList()
              next.add(to, next.removeAt(from))
              app.prefs.setMoreOrder(next)
            },
          ) { idx, key, isDragging ->
            val isHidden = key in moreHidden
            val label = com.pairup.app.data.Prefs.MORE_ITEM_LABELS[key] ?: key
            Column(Modifier.fillMaxWidth().background(if (isDragging) Jn.Card else Color.Transparent)) {
              Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(moreIcon(key), null, tint = if (isHidden) Jn.Muted else Jn.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(12.dp))
                Text(
                  label,
                  style = MaterialTheme.typography.bodyMedium,
                  color = if (isHidden) Jn.Muted else Jn.White,
                  modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { app.prefs.setMoreHidden(key, !isHidden) }) {
                  Icon(
                    if (isHidden) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    if (isHidden) "Show $label in More" else "Hide $label from More",
                    tint = if (isHidden) Jn.Muted else Jn.White,
                  )
                }
                Icon(Icons.Rounded.DragHandle, "Long-press and drag to reorder", tint = if (isDragging) Jn.White else Jn.Muted)
              }
              if (idx < moreOrder.lastIndex) RowDivider()
            }
          }
          RowDivider()
          Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Long-press a row and drag to move it.", style = MaterialTheme.typography.bodySmall, color = Jn.Muted, modifier = Modifier.weight(1f))
            TextButton(onClick = { app.prefs.resetMoreHidden() }) { Text("Reset", color = Jn.Red) }
          }
        }
      }

      Category(S_PC) {
        Row(
          Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(Modifier.weight(1f)) {
            Text(pc.name, style = MaterialTheme.typography.titleSmall, color = Jn.White)
            Text(pc.host, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
          }
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onChangePc) { Text("Switch") }
            TextButton(onClick = { confirmForget = true }) { Text("Forget", color = Jn.Red) }
          }
        }
      }

      val connState by app.conn.state.collectAsState()
      val route by app.conn.route.collectAsState()
      val viaInternet = connState is LinkState.Online && route != com.pairup.app.net.Connection.Route.LAN
      val relayConfigured = pc.relayId.isNotEmpty() && pc.relayUrl.isNotEmpty()
      val relayStatus = when {
        viaInternet && route == com.pairup.app.net.Connection.Route.DIRECT -> "Connected via Internet, directly"
        viaInternet -> "Connected via Internet"
        relayConfigured -> "Relay ready (on LAN)"
        else -> "Not configured — pair on LAN or enter Relay URL"
      }
      var relayUrlInput by remember(pc.relayUrl) { mutableStateOf(pc.relayUrl) }
      val normalizedRelayUrl = WsClient.normalizeUrl(relayUrlInput)
      val canSaveRelay = normalizedRelayUrl.isNotEmpty() && normalizedRelayUrl != pc.relayUrl
      fun saveRelayUrl() {
        if (!canSaveRelay) return
        val updated = pc.copy(relayUrl = normalizedRelayUrl)
        app.prefs.savePc(updated)
        relayUrlInput = normalizedRelayUrl
        if (connState is LinkState.Lost || connState is LinkState.Connecting || app.conn.viaInternet) {
          app.conn.start(updated)
        }
      }

      Category(S_RELAY) {
        Column(
          Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Text("Status", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
          Text(
            relayStatus,
            style = MaterialTheme.typography.bodyMedium,
            color = when {
              viaInternet -> Color(0xFF22C55E)
              relayConfigured -> Jn.White
              else -> Jn.Muted
            },
          )
        }
        RowDivider()
        Column(
          Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Text("Relay ID", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
          Text(
            pc.relayId.ifEmpty { "Not paired" },
            style = MaterialTheme.typography.bodyMedium,
            color = if (pc.relayId.isNotEmpty()) Jn.White else Jn.Muted,
          )
        }
        RowDivider()
        Column(
          Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedTextField(
            value = relayUrlInput,
            onValueChange = { relayUrlInput = it },
            label = { Text("Relay URL") },
            placeholder = { Text("wss://relay.example.com") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { saveRelayUrl() }),
            modifier = Modifier.fillMaxWidth(),
          )
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(onClick = ::saveRelayUrl, enabled = canSaveRelay) {
              Text("Save")
            }
          }
        }
      }

      Category(S_HELP) {
        Row(
          Modifier
            .fillMaxWidth()
            .clickable { showHelp = true }
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("How to use", style = MaterialTheme.typography.bodyMedium, color = Jn.White, modifier = Modifier.weight(1f))
          Text("Gestures & tips", style = MaterialTheme.typography.labelMedium, color = Jn.Red)
        }
        RowDivider()
        Row(
          Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Version", style = MaterialTheme.typography.bodyMedium, color = Jn.Muted, modifier = Modifier.weight(1f))
          Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.labelLarge, color = Jn.White)
        }
        RowDivider()
        val autoUpdate by app.prefs.autoUpdate.collectAsState()
        CompactSwitch("Look for updates by itself", autoUpdate) { app.prefs.setAutoUpdate(it) }
        RowDivider()
        val update by com.pairup.app.data.Updater.state.collectAsState()
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        Row(
          Modifier
            .fillMaxWidth()
            .clickable { scope.launch { com.pairup.app.data.Updater.check() } }
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Check for updates", style = MaterialTheme.typography.bodyMedium, color = Jn.White, modifier = Modifier.weight(1f))
          Text(
            when (val u = update) {
              com.pairup.app.data.Updater.State.Checking -> "Checking…"
              is com.pairup.app.data.Updater.State.Message -> u.text
              else -> ""
            },
            style = MaterialTheme.typography.labelMedium,
            color = Jn.Muted,
          )
        }
      }

      Spacer(Modifier.height(12.dp))
    }
  }
  }

  if (showHelp) {
    HelpDialog(onDismiss = { showHelp = false })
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
            // v1.4.26: with more saved PCs, the next one takes over.
            app.prefs.forgetPc(pc.token)?.let { app.conn.start(it) }
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text("Forget") }
      },
      dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
    )
  }
}

// Section titles; the search leads to them.
internal const val S_TOUCH = "Touchpad & Controls"
internal const val S_APP = "App & Theme"
internal const val S_SECURITY = "Security & Unlock"
internal const val S_POWER = "Power bar"
internal const val S_PC = "Paired PC"
internal const val S_RELAY = "Internet relay"
internal const val S_HELP = "Help & About"

/** The section to scroll to, or null. */
private val LocalSection = compositionLocalOf<String?> { null }

@Composable
private fun Category(title: String, content: @Composable ColumnScope.() -> Unit) {
  val wanted = LocalSection.current == title
  val here = remember { BringIntoViewRequester() }
  if (wanted) LaunchedEffect(Unit) { delay(250); here.bringIntoView() }
  Column(Modifier.bringIntoViewRequester(here)) {
    Text(
      title.uppercase(),
      style = MaterialTheme.typography.labelSmall,
      color = if (wanted) Jn.Red else Jn.Muted,
      letterSpacing = 1.5.sp,
      modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
    )
    Column(
      Modifier
        .fillMaxWidth()
        .neuRaised(Ui.KeyRadius, elevation = 4.dp)
        .clip(RoundedCornerShape(Ui.KeyRadius)),
      content = content,
    )
  }
}

@Composable
private fun RowDivider() {
  HorizontalDivider(
    modifier = Modifier.padding(horizontal = 14.dp),
    color = Jn.Border.copy(alpha = 0.55f),
  )
}

@Composable
private fun CompactSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
  Row(
    Modifier
      .fillMaxWidth()
      .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
      .padding(horizontal = 14.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(title, style = MaterialTheme.typography.bodyMedium, color = Jn.White, modifier = Modifier.weight(1f))
    Switch(checked = checked, onCheckedChange = null)
  }
}

@Composable
private fun CompactSlider(title: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
  Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(title, style = MaterialTheme.typography.bodyMedium, color = Jn.White, modifier = Modifier.weight(1f))
      Text("${(value * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = Jn.Red)
    }
    Slider(
      value = value,
      onValueChange = onChange,
      valueRange = range,
      modifier = Modifier.semantics { contentDescription = title },
    )
  }
}

private val helpTopics = listOf(
  "Touchpad" to listOf(
    "1 finger: move pointer · Tap: left click · 2-finger tap: right click · 3-finger tap: middle click",
    "2 fingers: scroll, flick to glide on, pinch to zoom · Tap, then touch again and move: drag",
    "3 fingers: up = all windows, down = desktop, left or right = switch apps · 4 fingers: switch desktops",
    "Air: hold the pad and move the phone. The Air pointer widget does it from the home screen",
    "Side strip: top = air mouse · below = scroll wheel",
    "Power row: lock, screen off, sleep, sign out, restart, shut down",
  ),
  "Keyboard" to listOf(
    "Keys tab: full PC QWERTY + quick shortcuts strip",
    "Function keys tab: F1-F12, navigation, media & Windows shortcuts",
    "Ctrl / Alt / Shift / Win: tap = next key, double-tap = hold",
  ),
  "Screen" to listOf(
    "Mouse mode: tap = click, 2-finger tap = right click, hold = drag, pinch = zoom, 2 fingers = scroll",
    "Touch mode: direct multi-touch on the PC",
    "Floating dot: drag to any edge, tap to open vertical or horizontal controls",
  ),
  "Files & More" to listOf(
    "Magnifier at the top or in the floating bar: search everything, from tools and settings to the PC's apps",
    "Files tab: browse PC folders, switch List / 2-column Grid, long-press to Download or Open in Explorer",
    "More tab: list or grid with the button at the top, hold a tool and drag it to rearrange",
    "Transfers go on when you close the app; cancel them on their card or in the notification",
    "Gamepad: Xbox controller, up to 4 phones at once",
    "Mic & voice: hear the room at the PC, or talk through its speakers",
    "Terminal: PowerShell or Command Prompt on the PC; save commands as buttons",
    "Slides & laser: hold the pad and move the phone in the air to point; the circle comes back where you left it",
    "Webcam: the phone becomes a camera for Zoom, Teams, OBS and browsers on the PC",
    "Notifications to PC: this phone's notifications pop up on the PC",
    "Macros: custom step sequences with Lucide icons, runnable in-app or from widgets",
  ),
)

@Composable
private fun HelpDialog(onDismiss: () -> Unit) {
  var open by rememberSaveable { mutableStateOf<String?>(helpTopics.first().first) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("How to use") },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        helpTopics.forEach { (topic, lines) ->
          val expanded = open == topic
          Row(
            Modifier
              .fillMaxWidth()
              .clickable { open = if (expanded) null else topic }
              .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(topic, style = MaterialTheme.typography.titleSmall, color = Jn.White, modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = Jn.Muted)
          }
          if (expanded) {
            Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              lines.forEach { line ->
                Row {
                  Text("·  ", color = Jn.Red)
                  Text(line, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
                }
              }
            }
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
  )
}

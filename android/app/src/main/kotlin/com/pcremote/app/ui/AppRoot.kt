@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.app.data.SavedPc
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.Proto
import com.pcremote.app.ui.screens.ConnectScreen
import com.pcremote.app.ui.screens.ControlsScreen
import com.pcremote.app.ui.screens.GamepadScreen
import com.pcremote.app.ui.screens.KeyboardScreen
import com.pcremote.app.ui.screens.LayoutsScreen
import com.pcremote.app.ui.screens.SettingsScreen
import com.pcremote.app.ui.screens.TouchpadScreen

enum class Tab(val title: String, val icon: ImageVector) {
  TOUCHPAD("Touchpad", Icons.Filled.Mouse),
  KEYBOARD("Keyboard", Icons.Filled.Keyboard),
  GAMEPAD("Gamepad", Icons.Filled.SportsEsports),
  CONTROLS("Controls", Icons.Filled.Tune),
  LAYOUTS("Layouts", Icons.Filled.GridView),
}

@Composable
fun AppRoot() {
  val pc by app.prefs.pc.collectAsState()
  val state by app.conn.state.collectAsState()
  val s = settings()
  var choosing by rememberSaveable { mutableStateOf(false) }

  val view = LocalView.current
  DisposableEffect(s.keepScreenOn, state is LinkState.Online) {
    view.keepScreenOn = s.keepScreenOn && state is LinkState.Online
    onDispose { view.keepScreenOn = false }
  }

  Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    val current = pc
    if (current == null || choosing) {
      ConnectScreen(
        onPaired = { saved ->
          app.prefs.savePc(saved)
          app.conn.start(saved.host, saved.token)
          choosing = false
        },
        onBack = if (current != null) ({ choosing = false }) else null,
      )
    } else {
      MainScreen(current, onChangePc = { choosing = true })
    }
  }
}

@Composable
private fun MainScreen(pc: SavedPc, onChangePc: () -> Unit) {
  var tab by rememberSaveable { mutableIntStateOf(Tab.TOUCHPAD.ordinal) }
  var lastTab by rememberSaveable { mutableIntStateOf(Tab.TOUCHPAD.ordinal) }
  var showSettings by rememberSaveable { mutableStateOf(false) }
  var showSheet by rememberSaveable { mutableStateOf(false) }
  val state by app.conn.state.collectAsState()

  if (state is LinkState.Unauthorized) {
    AlertDialog(
      onDismissRequest = {},
      title = { Text("Pair this phone again") },
      text = {
        Text(
          "${pc.name} doesn't recognize this phone any more. This happens when paired phones are " +
            "forgotten on the PC. Pair again with the PIN from the PC's tray icon.",
        )
      },
      confirmButton = { Button(onClick = onChangePc) { Text("Pair again") } },
    )
  }

  if (showSettings) {
    SettingsScreen(pc = pc, onBack = { showSettings = false }, onChangePc = { showSettings = false; onChangePc() })
    return
  }

  if (tab == Tab.GAMEPAD.ordinal) {
    GamepadScreen(onExit = { tab = lastTab })
    return
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(Tab.entries[tab].title, fontWeight = FontWeight.SemiBold) },
        actions = {
          ConnectionChip(pc, state, onClick = { showSheet = true })
          IconButton(onClick = { showSettings = true }) {
            Icon(Icons.Filled.Settings, contentDescription = "Settings")
          }
        },
      )
    },
    bottomBar = {
      NavigationBar {
        Tab.entries.forEach { t ->
          NavigationBarItem(
            selected = tab == t.ordinal,
            onClick = {
              if (t == Tab.GAMEPAD) lastTab = tab
              tab = t.ordinal
            },
            icon = { Icon(t.icon, contentDescription = null) },
            label = { Text(t.title, maxLines = 1) },
          )
        }
      }
    },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
      ConnectionBanner(pc, state, onChangePc)
      Box(Modifier.weight(1f).fillMaxWidth()) {
        when (Tab.entries[tab]) {
          Tab.TOUCHPAD -> TouchpadScreen()
          Tab.KEYBOARD -> KeyboardScreen()
          Tab.CONTROLS -> ControlsScreen()
          Tab.LAYOUTS -> LayoutsScreen()
          Tab.GAMEPAD -> {}
        }
      }
    }
  }

  if (showSheet) {
    ConnectionSheet(pc, state, onDismiss = { showSheet = false }, onChangePc = { showSheet = false; onChangePc() })
  }
}

fun statusColor(state: LinkState): Color = when (state) {
  is LinkState.Online -> Brand.Green
  LinkState.Connecting, LinkState.Idle -> Brand.Amber
  else -> Brand.Red
}

fun statusText(state: LinkState): String = when (state) {
  is LinkState.Online -> "Connected · ${state.rttMs} ms"
  LinkState.Connecting, LinkState.Idle -> "Connecting…"
  LinkState.Lost -> "Not reachable"
  LinkState.Unauthorized -> "Needs pairing"
}

@Composable
private fun ConnectionChip(pc: SavedPc, state: LinkState, onClick: () -> Unit) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(50),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier = Modifier.padding(end = 4.dp),
  ) {
    Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.size(10.dp).background(statusColor(state), CircleShape))
      Spacer(Modifier.size(8.dp))
      Text(
        pc.name,
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 120.dp),
      )
    }
  }
}

/** Explains, in plain words, why controls aren't working right now and what to do. */
@Composable
private fun ConnectionBanner(pc: SavedPc, state: LinkState, onChangePc: () -> Unit) {
  AnimatedVisibility(visible = state == LinkState.Connecting) {
    Column(Modifier.fillMaxWidth()) {
      LinearProgressIndicator(Modifier.fillMaxWidth())
      Text(
        "Connecting to ${pc.name}…",
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
      )
    }
  }
  AnimatedVisibility(visible = state == LinkState.Lost) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
      Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(
          "Can't reach ${pc.name}",
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Text(
          "Check that the PC is on, PC Remote is running in its tray, and both are on the same Wi-Fi. " +
            "Retrying automatically.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          TextButton(onClick = { app.conn.start(pc.host, pc.token) }) { Text("Retry now") }
          TextButton(onClick = onChangePc) { Text("Choose another PC") }
        }
      }
    }
  }
}

@Composable
private fun ConnectionSheet(pc: SavedPc, state: LinkState, onDismiss: () -> Unit, onChangePc: () -> Unit) {
  val caps by app.conn.caps.collectAsState()
  val online = state is LinkState.Online
  ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
      Text(pc.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
      Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(statusColor(state), CircleShape))
        Spacer(Modifier.size(8.dp))
        Text(statusText(state), style = MaterialTheme.typography.bodyMedium)
      }
      Gap(12)
      HorizontalDivider()
      ListItem(headlineContent = { Text("Address") }, supportingContent = { Text(pc.host) })
      ListItem(
        headlineContent = { Text("Gamepad") },
        supportingContent = {
          Text(
            when {
              !online -> "Unknown until connected"
              caps and Proto.CAP_GAMEPAD != 0 -> "Ready"
              else -> "Driver missing on the PC. Right-click the tray icon, then \"Gamepad: install driver\"."
            },
          )
        },
      )
      ListItem(
        headlineContent = { Text("Power controls") },
        supportingContent = {
          Text(
            when {
              !online -> "Unknown until connected"
              caps and Proto.CAP_POWER != 0 -> "Allowed"
              else -> "Turned off on the PC (tray menu)"
            },
          )
        },
      )
      Gap(8)
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { app.conn.start(pc.host, pc.token); onDismiss() }) { Text("Reconnect") }
        Button(onClick = onChangePc) { Text("Connect to another PC") }
      }
    }
  }
}

/** Wraps a screen that has its own back arrow so the system back gesture does the same thing. */
@Composable
fun BackTo(onBack: () -> Unit) = BackHandler(onBack = onBack)

@Composable
fun ClickableRow(onClick: () -> Unit, content: @Composable () -> Unit) =
  Box(Modifier.fillMaxWidth().clickable(onClick = onClick)) { content() }

@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.pairup.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pairup.app.BuildConfig
import com.pairup.app.data.Prefs
import com.pairup.app.data.SavedPc
import com.pairup.app.data.Settings
import com.pairup.app.data.Updater
import com.pairup.app.elevated.ElevatedClient
import com.pairup.app.net.Connection
import com.pairup.app.net.LinkState
import com.pairup.app.net.WsClient
import com.pairup.app.start
import com.pairup.app.ui.AppThemes
import com.pairup.app.ui.BackTo
import com.pairup.app.ui.Jn
import com.pairup.app.ui.ReorderableColumn
import com.pairup.app.ui.Ui
import com.pairup.app.ui.app
import com.pairup.app.ui.neuPressed
import com.pairup.app.ui.neuRaised
import com.pairup.app.ui.powerItemIcon
import com.pairup.app.ui.settings
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Section titles; search leads directly to them.
internal const val S_TOUCH = "Touchpad & Controls"
internal const val S_APP = "App & Theme"
internal const val S_SECURITY = "Security & Unlock"
internal const val S_POWER = "Power bar"
internal const val S_MORE = "More tools"
internal const val S_CLIPBOARD = "Clipboard"
internal const val S_PC = "Paired PC"
internal const val S_RELAY = "Internet relay"
internal const val S_RELAY_DETAIL = "Relay servers"
internal const val S_ELEVATED = "Elevated helper"
internal const val S_HELP = "Help & About"

@Composable
fun SettingsScreen(
  pc: SavedPc,
  onBack: () -> Unit,
  onChangePc: () -> Unit,
  onEditTabs: () -> Unit,
  section: String? = null,
) {
  var openSection by rememberSaveable { mutableStateOf(section) }
  var flashSection by remember { mutableStateOf(section) }
  var confirmForget by remember { mutableStateOf(false) }
  var showHelp by rememberSaveable { mutableStateOf(false) }
  var showRenamePhone by remember { mutableStateOf(false) }
  val phoneNameOverride by app.prefs.phoneNameOverride.collectAsState()
  val context = androidx.compose.ui.platform.LocalContext.current
  val currentPhoneName = remember(phoneNameOverride) { com.pairup.app.net.QrPairing.phoneName(context) }

  LaunchedEffect(section) {
    if (section != null) {
      openSection = section
      flashSection = section
    }
  }
  LaunchedEffect(flashSection) {
    if (flashSection != null) {
      delay(950)
      flashSection = null
    }
  }

  val goBack = {
    when (openSection) {
      S_RELAY_DETAIL -> openSection = S_RELAY
      null -> onBack()
      else -> openSection = null
    }
  }
  BackTo(goBack)

  val s = settings()
  fun set(f: (Settings) -> Settings) = app.prefs.update(f)

  val powerOrder by app.prefs.powerOrder.collectAsState()
  val powerHidden by app.prefs.powerHidden.collectAsState()
  val moreOrder by app.prefs.moreOrder.collectAsState()
  val moreHidden by app.prefs.moreHidden.collectAsState()
  val moreList by app.prefs.moreList.collectAsState()
  val appLock by app.prefs.appLock.collectAsState()
  val unlockEnrolled by app.prefs.unlockEnrolled.collectAsState()
  val autoUpdate by app.prefs.autoUpdate.collectAsState()
  val clipShareEnabled by app.prefs.clipShareEnabled.collectAsState()
  val clipAcceptEnabled by app.prefs.clipAcceptEnabled.collectAsState()
  val linksFromPcEnabled by app.prefs.linksFromPcEnabled.collectAsState()
  val awayMode by app.prefs.awayMode.collectAsState()
  val usbOnly by app.prefs.usbOnly.collectAsState()
  val knownNetworksOnly by app.prefs.knownNetworksOnly.collectAsState()
  val knownNetworks by app.prefs.knownNetworks.collectAsState()
  val stopLookingMinutes by app.prefs.stopLookingMinutes.collectAsState()
  val customRelays by app.prefs.customRelays.collectAsState()
  val connState by app.conn.state.collectAsState()
  val route by app.conn.route.collectAsState()

  val viaInternet = connState is LinkState.Online && route != Connection.Route.LAN
  val relayConfigured = pc.relayId.isNotEmpty() && pc.relayUrl.isNotEmpty()
  val relayStatus = when {
    viaInternet && route == Connection.Route.DIRECT -> "Connected via Internet, directly"
    viaInternet -> "Connected via Internet"
    relayConfigured -> "Relay ready (on LAN)"
    else -> "Not configured"
  }
  val activeThemeName = AppThemes.firstOrNull { it.id == s.theme }?.name ?: "Obsidian Red"

  Scaffold(
    containerColor = Jn.Black,
    topBar = {
      TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Jn.Black),
        title = {
          Text(
            when (openSection) {
              S_PC -> pc.name
              S_RELAY -> "Connection"
              S_RELAY_DETAIL -> "Relay servers"
              null -> "Settings"
              else -> openSection!!
            },
            fontWeight = FontWeight.SemiBold,
            color = Jn.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        navigationIcon = {
          IconButton(onClick = goBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White)
          }
        },
        actions = {
          IconButton(onClick = { AppNav.search(null) }) {
            Icon(Icons.Filled.Search, "Search everything", tint = Jn.White)
          }
        },
      )
    },
  ) { padding ->
    AnimatedContent(
      targetState = openSection,
      modifier = Modifier.padding(padding).fillMaxSize(),
      transitionSpec = {
        val enteringSubpage = targetState != null
        val curve = tween<androidx.compose.ui.unit.IntOffset>(220, easing = FastOutSlowInEasing)
        if (enteringSubpage) {
          (slideInHorizontally(curve) { it / 3 } + fadeIn(tween(180)))
            .togetherWith(slideOutHorizontally(curve) { -it / 4 } + fadeOut(tween(140)))
        } else {
          (slideInHorizontally(curve) { -it / 3 } + fadeIn(tween(180)))
            .togetherWith(slideOutHorizontally(curve) { it / 4 } + fadeOut(tween(140)))
        }
      },
      label = "settingsNav",
    ) { current ->
      Column(
        Modifier
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = Ui.ScreenPadding, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        when (current) {
          null -> {
            // Settings Home: clean grouped rows with live summary subtitles (NectarLink style).
            HomeGroup("YOUR PC") {
              val pcStatus = when (connState) {
                is LinkState.Online -> "Connected"
                is LinkState.Connecting -> "Connecting…"
                else -> "Not connected"
              }
              HomeRow(
                icon = Icons.Filled.Computer,
                title = pc.name,
                summary = pcStatus,
                onClick = { openSection = S_PC },
              )
              RowDivider()
              HomeRow(
                icon = Icons.Filled.Add,
                title = "Pair a device",
                summary = "Scan QR or enter PIN",
                onClick = onChangePc,
              )
              RowDivider()
              HomeRow(
                icon = Icons.Filled.Smartphone,
                title = "This phone's name",
                summary = currentPhoneName,
                onClick = { showRenamePhone = true },
              )
            }

            HomeGroup("CONTROLS & FEATURES") {
              HomeRow(
                icon = Icons.Filled.TouchApp,
                title = S_TOUCH,
                summary = "Pointer ${(s.pointerSpeed * 100).roundToInt()}% · Scroll ${(s.scrollSpeed * 100).roundToInt()}%",
                onClick = { openSection = S_TOUCH },
              )
              RowDivider()
              HomeRow(
                icon = Icons.Filled.PowerSettingsNew,
                title = S_POWER,
                summary = "${powerOrder.size - powerHidden.size} of ${powerOrder.size} buttons shown",
                onClick = { openSection = S_POWER },
              )
              RowDivider()
              HomeRow(
                icon = Icons.Filled.GridView,
                title = S_MORE,
                summary = "${if (!moreList) "Grid" else "List"} · ${moreOrder.size - moreHidden.size} visible",
                onClick = { openSection = S_MORE },
              )
              RowDivider()
              HomeRow(
                icon = Icons.Filled.Lock,
                title = S_SECURITY,
                summary = "${if (appLock) "App lock on" else "App lock off"} · ${if (unlockEnrolled) "Fingerprint enrolled" else "No fingerprint key"}",
                onClick = { openSection = S_SECURITY },
              )
              RowDivider()
              val clipSummary = when {
                clipShareEnabled && clipAcceptEnabled -> "Two-way sync on"
                clipShareEnabled -> "Share only"
                clipAcceptEnabled -> "Receive only"
                else -> "Off"
              }
              HomeRow(
                icon = Icons.Filled.ContentPaste,
                title = S_CLIPBOARD,
                summary = clipSummary,
                onClick = { openSection = S_CLIPBOARD },
              )
            }

            HomeGroup("APP") {
              HomeRow(
                icon = Icons.Filled.Palette,
                title = S_APP,
                summary = "$activeThemeName · ${if (s.haptics) "Haptics on" else "Haptics off"}",
                onClick = { openSection = S_APP },
              )
              RowDivider()
              val connSummary = when {
                connState is LinkState.Online && route == Connection.Route.LAN -> "Connected · Wi-Fi"
                connState is LinkState.Online && route == Connection.Route.DIRECT -> "Connected · Direct"
                connState is LinkState.Online -> "Connected · Relay"
                connState is LinkState.Connecting -> "Connecting…"
                else -> "Not connected"
              }
              HomeRow(
                icon = Icons.Filled.Wifi,
                title = "Connection",
                summary = connSummary,
                onClick = { openSection = S_RELAY },
              )
              RowDivider()
              val elevCtx = LocalContext.current
              val elev by ElevatedClient.status.collectAsState()
              LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) { ElevatedClient.refresh(elevCtx, force = false) }
              }
              val permCount = remember(elev) {
                val n = if (NotificationManagerCompat.getEnabledListenerPackages(elevCtx).contains(elevCtx.packageName)) 1 else 0
                val d = if (runCatching { elevCtx.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true }.getOrDefault(false)) 1 else 0
                val w = if (runCatching { AndroidSettings.System.canWrite(elevCtx) }.getOrDefault(false)) 1 else 0
                n + d + w
              }
              HomeRow(
                icon = Icons.Filled.Build,
                title = S_ELEVATED,
                summary = if (elev.running) "Running · UID ${elev.uid} · $permCount/3 perms" else "Stopped · $permCount/3 perms",
                onClick = { openSection = S_ELEVATED },
              )
            }

            val update by Updater.state.collectAsState()
            val scope = rememberCoroutineScope()
            HomeGroup(S_HELP.uppercase()) {
              Row(
                Modifier.fillMaxWidth().clickable { showHelp = true }.padding(horizontal = 14.dp, vertical = 12.dp),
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
              CompactSwitch("Look for updates by itself", autoUpdate) { app.prefs.setAutoUpdate(it) }
              RowDivider()
              Row(
                Modifier.fillMaxWidth().clickable { scope.launch { Updater.check() } }.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text("Check for updates", style = MaterialTheme.typography.bodyMedium, color = Jn.White, modifier = Modifier.weight(1f))
                Text(
                  when (val u = update) {
                    Updater.State.Checking -> "Checking…"
                    is Updater.State.Message -> u.text
                    else -> ""
                  },
                  style = MaterialTheme.typography.labelMedium,
                  color = Jn.Muted,
                )
              }
            }
          }

          S_PC -> {
            val pcStatus = when (connState) {
              is LinkState.Online -> "Connected"
              is LinkState.Connecting -> "Connecting…"
              else -> "Not connected"
            }
            val pcDotColor = when (connState) {
              is LinkState.Online -> Jn.Red
              is LinkState.Connecting -> Jn.Red.copy(alpha = 0.55f)
              else -> Jn.Muted
            }
            // Device header (NectarLink DevicePage style, themed with Jn.*).
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
              Box(Modifier.size(56.dp)) {
                Box(
                  Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Jn.Red.copy(alpha = 0.12f))
                    .border(1.dp, Jn.Red.copy(alpha = 0.25f), RoundedCornerShape(16.dp)),
                  contentAlignment = Alignment.Center,
                ) {
                  Icon(Icons.Filled.Computer, null, tint = Jn.Red, modifier = Modifier.size(28.dp))
                }
                Box(
                  Modifier
                    .size(14.dp)
                    .align(Alignment.BottomEnd)
                    .background(pcDotColor, CircleShape)
                    .border(2.dp, Jn.Black, CircleShape),
                )
              }
              Column {
                Text(pc.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = Jn.White)
                Text(pcStatus, style = MaterialTheme.typography.bodyMedium, color = Jn.Muted)
              }
            }

            HomeGroup("CLIPBOARD & LINKS") {
              CompactSwitch("Share clipboard to ${pc.name}", clipShareEnabled) { app.prefs.setClipShareEnabled(it) }
              RowDivider()
              CompactSwitch("Accept clipboard from ${pc.name}", clipAcceptEnabled) { app.prefs.setClipAcceptEnabled(it) }
              RowDivider()
              CompactSwitch("Open links from ${pc.name}", linksFromPcEnabled) { app.prefs.setLinksFromPcEnabled(it) }
            }

            HomeGroup("UNLOCK") {
              HomeRow(
                icon = Icons.Filled.Lock,
                title = "Unlock ${pc.name} with your fingerprint",
                summary = if (unlockEnrolled) "Fingerprint key enrolled" else "Enroll in Security & Unlock",
                onClick = { openSection = S_SECURITY },
              )
            }

            SectionCard(highlight = flashSection == S_PC) {
              Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                  Text("Unpair", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
                  Text(
                    "Both devices forget each other. You can pair them again any time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Jn.Muted,
                  )
                }
                OutlinedButton(
                  onClick = { confirmForget = true },
                  border = androidx.compose.foundation.BorderStroke(1.dp, Jn.Red.copy(alpha = 0.6f)),
                  colors = ButtonDefaults.outlinedButtonColors(contentColor = Jn.Red),
                ) {
                  Text("Unpair")
                }
              }
            }
          }

          S_RELAY -> {
            var showStopMenu by remember { mutableStateOf(false) }
            val stopLabel = when (stopLookingMinutes) {
              0 -> "Never stop"
              60 -> "1 hour"
              else -> "$stopLookingMinutes min"
            }
            HomeGroup("WAYS TO CONNECT") {
              SubtitleSwitch(
                title = "Connect over mobile data",
                subtitle = "Stay connected over LTE/5G or relay when away from Wi-Fi. Relay servers see your phone's IP address.",
                checked = awayMode,
                onChange = { app.prefs.setAwayMode(it) },
              )
              RowDivider()
              Row(
                Modifier
                  .fillMaxWidth()
                  .clickable { openSection = S_RELAY_DETAIL }
                  .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(Modifier.weight(1f)) {
                  Text("Relay servers", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
                  Text("For mobile data, when you're away from Wi-Fi.", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Jn.Muted)
              }
              RowDivider()
              SubtitleSwitch(
                title = "USB only",
                subtitle = "Connect to PCs only through a USB cable: no Wi-Fi, mobile data or local discovery.",
                checked = usbOnly,
                onChange = { app.prefs.setUsbOnly(it) },
              )
            }
            HomeGroup("LOOKING FOR YOUR PCS") {
              SubtitleSwitch(
                title = "Only on networks where a PC was found",
                subtitle = "Looks for your PCs by itself only on Wi-Fi where it reached one before. ${knownNetworks.size} ${if (knownNetworks.size == 1) "network" else "networks"} so far.",
                checked = knownNetworksOnly,
                onChange = { app.prefs.setKnownNetworksOnly(it) },
              )
              Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.Start,
              ) {
                TextButton(
                  onClick = {
                    app.prefs.clearKnownNetworks()
                    android.widget.Toast.makeText(context, "Forgot saved networks", android.widget.Toast.LENGTH_SHORT).show()
                  },
                  enabled = knownNetworks.isNotEmpty(),
                ) {
                  Text("Forget them")
                }
              }
              RowDivider()
              Row(
                Modifier
                  .fillMaxWidth()
                  .clickable { showStopMenu = true }
                  .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                  Text("Stop looking after", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
                  Text(
                    "With no PC reachable for this long, stop looking until the network changes or you open Pair Up.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Jn.Muted,
                  )
                }
                Box {
                  Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stopLabel, style = MaterialTheme.typography.bodyMedium, color = Jn.White)
                    Icon(Icons.Filled.ExpandMore, null, tint = Jn.Muted, modifier = Modifier.size(18.dp))
                  }
                  DropdownMenu(expanded = showStopMenu, onDismissRequest = { showStopMenu = false }) {
                    listOf(0 to "Never stop", 5 to "5 min", 15 to "15 min", 30 to "30 min", 60 to "1 hour").forEach { (mins, label) ->
                      DropdownMenuItem(
                        text = { Text(label) },
                        onClick = {
                          app.prefs.setStopLookingMinutes(mins)
                          showStopMenu = false
                        },
                      )
                    }
                  }
                }
              }
            }
          }

          S_RELAY_DETAIL -> {
            val scope = rememberCoroutineScope()
            var relayUrlInput by remember { mutableStateOf("") }
            var checking by remember { mutableStateOf(false) }
            var pingResults by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
            val allRelays = remember(pc.relayUrl, customRelays) {
              buildList {
                if (pc.relayUrl.isNotEmpty()) add(pc.relayUrl)
                customRelays.forEach { if (it !in this) add(it) }
              }
            }
            fun addRelay() {
              val normalized = WsClient.normalizeUrl(relayUrlInput)
              if (normalized.isEmpty()) return
              app.prefs.addCustomRelay(normalized)
              val updated = pc.copy(relayUrl = normalized)
              app.prefs.savePc(updated)
              relayUrlInput = ""
              if (connState is LinkState.Lost || connState is LinkState.Connecting || app.conn.viaInternet) {
                app.conn.start(updated)
              }
            }
            fun checkAll() {
              if (checking || allRelays.isEmpty()) return
              checking = true
              scope.launch {
                val results = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                  allRelays.associateWith { raw ->
                    val httpUrl = raw
                      .replaceFirst("wss://", "https://")
                      .replaceFirst("ws://", "http://")
                    val start = System.currentTimeMillis()
                    runCatching {
                      val c = java.net.URL(httpUrl).openConnection() as java.net.HttpURLConnection
                      c.connectTimeout = 4000
                      c.readTimeout = 4000
                      c.requestMethod = "HEAD"
                      c.responseCode
                      c.disconnect()
                      "${System.currentTimeMillis() - start} ms"
                    }.getOrElse { "Unreachable" }
                  }
                }
                pingResults = results
                checking = false
              }
            }
            if (!awayMode) {
              Text(
                "Turn on Connect over mobile data to use your enabled relays.",
                style = MaterialTheme.typography.bodySmall,
                color = Jn.Muted,
                modifier = Modifier.padding(horizontal = 4.dp),
              )
            }
            HomeGroup("HOME RELAY") {
              Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp)) {
                Text(
                  pc.relayUrl.ifEmpty { "No home relay selected" },
                  style = MaterialTheme.typography.bodyMedium,
                  color = if (pc.relayUrl.isNotEmpty()) Jn.White else Jn.Muted,
                )
              }
            }
            HomeGroup("DEVICE TRAFFIC VIA RELAY") {
              Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp)) {
                Text(
                  when {
                    viaInternet && route == Connection.Route.DIRECT -> "Connected directly (STUN)"
                    viaInternet -> "${pc.name} routed through relay"
                    else -> "No device traffic routed through a relay"
                  },
                  style = MaterialTheme.typography.bodyMedium,
                  color = if (viaInternet) Jn.White else Jn.Muted,
                )
              }
            }
            SectionCard(highlight = flashSection == S_RELAY_DETAIL) {
              Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text("Check all relays", style = MaterialTheme.typography.bodyMedium, color = Jn.White, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = ::checkAll, enabled = !checking && allRelays.isNotEmpty()) {
                  Text(if (checking) "Checking…" else "Check all relays")
                }
              }
              RowDivider()
              Column(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                OutlinedTextField(
                  value = relayUrlInput,
                  onValueChange = { relayUrlInput = it },
                  label = { Text("Custom relay address") },
                  placeholder = { Text("wss://relay.example.com") },
                  singleLine = true,
                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                  keyboardActions = KeyboardActions(onDone = { addRelay() }),
                  modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                  Button(onClick = ::addRelay, enabled = WsClient.normalizeUrl(relayUrlInput).isNotEmpty()) {
                    Text("Add relay")
                  }
                }
              }
            }
            if (allRelays.isNotEmpty()) {
              HomeGroup("CONFIGURED RELAYS") {
                allRelays.forEachIndexed { idx, url ->
                  val active = url == pc.relayUrl
                  Row(
                    Modifier.fillMaxWidth().clickable {
                      val updated = pc.copy(relayUrl = url)
                      app.prefs.savePc(updated)
                      if (connState is LinkState.Lost || connState is LinkState.Connecting || app.conn.viaInternet) {
                        app.conn.start(updated)
                      }
                    }.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Column(Modifier.weight(1f)) {
                      Text(url, style = MaterialTheme.typography.bodyMedium, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                      Text(
                        pingResults[url] ?: if (checking) "Checking…" else "Not checked",
                        style = MaterialTheme.typography.bodySmall,
                        color = Jn.Muted,
                      )
                    }
                    Switch(
                      checked = active,
                      onCheckedChange = { on ->
                        app.prefs.addCustomRelay(url)
                        val nextUrl = if (on) url else ""
                        val updated = pc.copy(relayUrl = nextUrl)
                        app.prefs.savePc(updated)
                        if (on && (connState is LinkState.Lost || connState is LinkState.Connecting || app.conn.viaInternet)) {
                          app.conn.start(updated)
                        }
                      },
                    )
                  }
                  if (idx < allRelays.lastIndex) RowDivider()
                }
              }
            }
          }

          S_TOUCH -> {
            SectionCard(highlight = flashSection == S_TOUCH) {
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
          }

          S_POWER -> {
            SectionCard(highlight = flashSection == S_POWER) {
              ReorderableColumn(
                items = powerOrder,
                onMove = { from, to ->
                  val next = powerOrder.toMutableList()
                  next.add(to, next.removeAt(from))
                  app.prefs.setPowerOrder(next)
                },
              ) { idx, key, isDragging ->
                val isHidden = key in powerHidden
                val label = Prefs.POWER_ITEM_LABELS[key] ?: key
                Column(Modifier.fillMaxWidth().background(if (isDragging) Jn.Card else Color.Transparent)) {
                  Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    powerItemIcon(key)?.let {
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

          S_MORE -> {
            SectionCard(highlight = flashSection == S_MORE) {
              SubtitleSwitch(
                title = "Grid view",
                subtitle = "Show tools as a grid in the More tab",
                checked = !moreList,
                onChange = { app.prefs.setMoreList(!it) },
              )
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
                val label = Prefs.MORE_ITEM_LABELS[key] ?: key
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

          S_CLIPBOARD -> {
            SectionCard(highlight = flashSection == S_CLIPBOARD) {
              CompactSwitch("Share clipboard to ${pc.name}", clipShareEnabled) { app.prefs.setClipShareEnabled(it) }
              RowDivider()
              CompactSwitch("Accept clipboard from ${pc.name}", clipAcceptEnabled) { app.prefs.setClipAcceptEnabled(it) }
              RowDivider()
              CompactSwitch("Open links from ${pc.name}", linksFromPcEnabled) { app.prefs.setLinksFromPcEnabled(it) }
            }
          }

          S_SECURITY -> {
            SectionCard(highlight = flashSection == S_SECURITY) {
              V14aSettings()
            }
          }

          S_APP -> {
            SectionCard(highlight = flashSection == S_APP) {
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
              Row(
                Modifier.fillMaxWidth().clickable(onClick = onEditTabs).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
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
          }

          S_ELEVATED -> {
            val ctx = LocalContext.current
            val elev by ElevatedClient.status.collectAsState()
            val scope = rememberCoroutineScope()
            var copied by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
              withContext(Dispatchers.IO) { ElevatedClient.refresh(ctx) }
            }
            SectionCard(highlight = flashSection == S_ELEVATED) {
              Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                  if (elev.running) "Running (UID ${elev.uid})" else "Not running",
                  style = MaterialTheme.typography.titleMedium,
                  color = if (elev.running) Jn.Red else Jn.White,
                )
                Text(
                  "Allows PC Quick controls to toggle Wi-Fi, Bluetooth, Location, and Hotspot via a loopback-only shell helper protected by a random 192-bit token.",
                  style = MaterialTheme.typography.bodySmall,
                  color = Jn.Muted,
                )
                if (elev.lastError.isNotBlank()) {
                  Text(elev.lastError, style = MaterialTheme.typography.bodySmall, color = Jn.Red)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  Button(
                    onClick = {
                      scope.launch(Dispatchers.IO) { ElevatedClient.startWithRoot(ctx) }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Jn.Red),
                  ) {
                    Text("Start (Root)")
                  }
                  OutlinedButton(
                    onClick = {
                      val cm = ctx.getSystemService(ClipboardManager::class.java)
                      cm?.setPrimaryClip(ClipData.newPlainText("PairUp ADB command", ElevatedClient.adbCommand(ctx)))
                      copied = true
                    },
                  ) {
                    Text(if (copied) "Copied!" else "Copy ADB cmd")
                  }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  TextButton(onClick = { scope.launch(Dispatchers.IO) { ElevatedClient.refresh(ctx) } }) {
                    Text("Refresh status", color = Jn.White)
                  }
                  if (elev.running) {
                    TextButton(onClick = { scope.launch(Dispatchers.IO) { ElevatedClient.stop(ctx) } }) {
                      Text("Stop helper", color = Jn.Red)
                    }
                  }
                }
                Text(
                  "No root? Enable Wireless Debugging in Developer Options and run the copied adb shell command from a PC (or Shizuku/ADB terminal on the phone).",
                  style = MaterialTheme.typography.bodySmall,
                  color = Jn.Muted,
                )
              }
            }
            Spacer(Modifier.height(10.dp))
            val lifecycleOwner = LocalLifecycleOwner.current
            var permTick by remember { mutableIntStateOf(0) }
            DisposableEffect(lifecycleOwner) {
              val obs = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                  permTick++
                }
              }
              lifecycleOwner.lifecycle.addObserver(obs)
              onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
            }
            val notifOk = remember(elev, permTick) {
              NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
            }
            val dndOk = remember(elev, permTick) {
              runCatching { ctx.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true }.getOrDefault(false)
            }
            val writeOk = remember(elev, permTick) {
              runCatching { AndroidSettings.System.canWrite(ctx) }.getOrDefault(false)
            }
            SectionCard(highlight = false) {
              Row(
                Modifier.fillMaxWidth().clickable {
                  runCatching { ctx.startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                }.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(Modifier.weight(1f)) {
                  Text("Notification access", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
                  Text("Needed for PC Hero Card Media player", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
                }
                Text(if (notifOk) "Granted" else "Open", style = MaterialTheme.typography.labelMedium, color = if (notifOk) Jn.Muted else Jn.Red)
              }
              RowDivider()
              Row(
                Modifier.fillMaxWidth().clickable {
                  runCatching { ctx.startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                }.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(Modifier.weight(1f)) {
                  Text("Do Not Disturb access", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
                  Text("Allows DND toggle without Elevated helper", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
                }
                Text(if (dndOk) "Granted" else "Open", style = MaterialTheme.typography.labelMedium, color = if (dndOk) Jn.Muted else Jn.Red)
              }
              RowDivider()
              Row(
                Modifier.fillMaxWidth().clickable {
                  runCatching {
                    ctx.startActivity(
                      Intent(AndroidSettings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}")),
                    )
                  }
                }.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(Modifier.weight(1f)) {
                  Text("Modify system settings", style = MaterialTheme.typography.bodyMedium, color = Jn.White)
                  Text("Allows brightness control without Elevated helper", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
                }
                Text(if (writeOk) "Granted" else "Open", style = MaterialTheme.typography.labelMedium, color = if (writeOk) Jn.Muted else Jn.Red)
              }
            }
          }

          S_HELP -> {
            val update by Updater.state.collectAsState()
            val scope = rememberCoroutineScope()
            SectionCard(highlight = flashSection == S_HELP) {
              Row(
                Modifier.fillMaxWidth().clickable { showHelp = true }.padding(horizontal = 14.dp, vertical = 12.dp),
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
              CompactSwitch("Look for updates by itself", autoUpdate) { app.prefs.setAutoUpdate(it) }
              RowDivider()
              Row(
                Modifier.fillMaxWidth().clickable { scope.launch { Updater.check() } }.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text("Check for updates", style = MaterialTheme.typography.bodyMedium, color = Jn.White, modifier = Modifier.weight(1f))
                Text(
                  when (val u = update) {
                    Updater.State.Checking -> "Checking…"
                    is Updater.State.Message -> u.text
                    else -> ""
                  },
                  style = MaterialTheme.typography.labelMedium,
                  color = Jn.Muted,
                )
              }
            }
          }
        }
        Spacer(Modifier.height(12.dp))
      }
    }
  }

  if (showHelp) {
    HelpDialog(onDismiss = { showHelp = false })
  }

  if (showRenamePhone) {
    val defaultPhoneName = remember {
      android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME)
        ?.takeIf { it.isNotBlank() }
        ?: "${android.os.Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${android.os.Build.MODEL}"
    }
    var draft by remember(phoneNameOverride) { mutableStateOf(phoneNameOverride) }
    AlertDialog(
      onDismissRequest = { showRenamePhone = false },
      title = { Text("This phone's name") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            "How this phone shows on your PCs. Leave it empty to use $defaultPhoneName.",
            style = MaterialTheme.typography.bodySmall,
            color = Jn.Muted,
          )
          OutlinedTextField(
            value = draft,
            onValueChange = { if (it.length <= 60) draft = it },
            placeholder = { Text(defaultPhoneName) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
              app.prefs.setPhoneNameOverride(draft)
              showRenamePhone = false
            }),
            modifier = Modifier.fillMaxWidth(),
          )
        }
      },
      confirmButton = {
        Button(onClick = {
          app.prefs.setPhoneNameOverride(draft)
          showRenamePhone = false
        }) { Text("Save") }
      },
      dismissButton = {
        TextButton(onClick = { showRenamePhone = false }) { Text("Cancel") }
      },
    )
  }

  if (confirmForget) {
    AlertDialog(
      onDismissRequest = { confirmForget = false },
      title = { Text("Unpair ${pc.name}?") },
      text = { Text("Both devices forget each other. You can pair them again any time.") },
      confirmButton = {
        Button(
          onClick = {
            confirmForget = false
            app.conn.stop()
            app.prefs.forgetPc(pc.token)?.let { app.conn.start(it) }
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text("Unpair") }
      },
      dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun HomeGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
  Column {
    Text(
      title,
      style = MaterialTheme.typography.labelSmall,
      color = Jn.Muted,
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
private fun HomeRow(
  icon: ImageVector,
  title: String,
  summary: String,
  summaryColor: Color = Jn.Muted,
  onClick: () -> Unit,
) {
  Row(
    Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      Modifier
        .size(36.dp)
        .clip(RoundedCornerShape(10.dp))
        .background(Jn.Red.copy(alpha = 0.12f)),
      contentAlignment = Alignment.Center,
    ) {
      Icon(icon, null, tint = Jn.Red, modifier = Modifier.size(19.dp))
    }
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(summary, style = MaterialTheme.typography.bodySmall, color = summaryColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Jn.Muted)
  }
}

@Composable
private fun SectionCard(highlight: Boolean, content: @Composable ColumnScope.() -> Unit) {
  val borderColor by animateColorAsState(
    targetValue = if (highlight) Jn.Red.copy(alpha = 0.85f) else Color.Transparent,
    animationSpec = tween(350),
    label = "sectionFlash",
  )
  Column(
    Modifier
      .fillMaxWidth()
      .neuRaised(Ui.KeyRadius, elevation = 4.dp)
      .border(1.5.dp, borderColor, RoundedCornerShape(Ui.KeyRadius))
      .clip(RoundedCornerShape(Ui.KeyRadius)),
    content = content,
  )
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
private fun SubtitleSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
  Row(
    Modifier
      .fillMaxWidth()
      .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
      .padding(horizontal = 14.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) {
      Text(title, style = MaterialTheme.typography.bodyMedium, color = Jn.White)
      Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
    }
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

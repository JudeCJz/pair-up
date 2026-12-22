@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.pcremote.app.ui

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pcremote.app.data.SavedPc
import com.pcremote.app.start
import com.pcremote.app.net.Discovery
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.Proto
import com.pcremote.app.ui.screens.AppNav
import com.pcremote.app.ui.screens.ConnectScreen
import com.pcremote.app.ui.screens.Go
import com.pcremote.app.ui.screens.FileBrowserScreen
import com.pcremote.app.ui.screens.GamepadScreen
import com.pcremote.app.ui.screens.KeyboardScreen
import com.pcremote.app.data.Transfers
import com.pcremote.app.ui.screens.MoreScreen
import com.pcremote.app.ui.screens.ScreenViewScreen
import com.pcremote.app.ui.screens.SettingsScreen
import com.pcremote.app.ui.screens.TouchpadScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch // v1.4 A

enum class Tab(val title: String, val icon: ImageVector) {
  TOUCHPAD("Touchpad", Icons.Filled.Mouse),
  KEYBOARD("Keyboard", Icons.Filled.Keyboard),
  SCREEN("Display", Icons.Filled.DesktopWindows),
  FILES("Files", Icons.Filled.Folder),
  // 1.4.1: the Controls tab is gone (its Slides page lives in More now).
  MORE("More", Icons.Filled.GridView),
  ;

  companion object {
    /** The tab at a saved index, or Touchpad when that index no longer exists (e.g. state saved by an older version). */
    fun at(index: Int): Tab = entries.getOrNull(index) ?: TOUCHPAD
  }
}

/** Top-level tabs hosted in the horizontal pager (full-screen Screen View opens separately). */
private val PAGER_TABS = listOf(Tab.TOUCHPAD, Tab.KEYBOARD, Tab.SCREEN, Tab.FILES, Tab.MORE)

/** Wording shared with the PC tray menu (desktop/src/tray.rs POWER_LABEL). */
const val POWER_LABEL = "Allow power controls (sleep, sign out, restart, shut down)"

@Composable
fun AppRoot() {
  val pc by app.prefs.pc.collectAsState()
  val state by app.conn.state.collectAsState()
  val s = settings()
  var choosing by rememberSaveable { mutableStateOf(false) }
  // Kept here (not in MainScreen) so the selected tab survives a visit to the Connect screen.
  val tab = rememberSaveable { mutableIntStateOf(Tab.TOUCHPAD.ordinal) }

  val view = LocalView.current
  DisposableEffect(s.keepScreenOn, state is LinkState.Online) {
    view.keepScreenOn = s.keepScreenOn && state is LinkState.Online
    onDispose { view.keepScreenOn = false }
  }

  Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    QrPairingDialog()
    UpdateDialog()
    val current = pc
    if (current == null || choosing) {
      ConnectScreen(
        saved = current,
        onPaired = { saved ->
          app.prefs.savePc(saved)
          app.conn.start(saved)
          choosing = false
        },
        onBack = if (current != null) ({ choosing = false }) else null,
      )
    } else {
      FollowPcAddress(current, state)
      MainScreen(current, tab, onChangePc = { choosing = true })
    }
  }
}

/** Offers a new app version (checked at most twice a day; Settings > Help & About to check now). */
@Composable
private fun UpdateDialog() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val state by com.pcremote.app.data.Updater.state.collectAsState()
  LaunchedEffect(Unit) { com.pcremote.app.data.Updater.autoCheck() }
  when (val s = state) {
    is com.pcremote.app.data.Updater.State.Available -> AlertDialog(
      onDismissRequest = { com.pcremote.app.data.Updater.dismiss() },
      title = { Text("Update to ${s.release.version}?") },
      text = { Text("A new version of PC Remote is ready. Android asks once more before installing it.") },
      confirmButton = { Button(onClick = { scope.launch { com.pcremote.app.data.Updater.install(context, s.release) } }) { Text("Update") } },
      dismissButton = { androidx.compose.material3.TextButton(onClick = { com.pcremote.app.data.Updater.dismiss(skip = s.release) }) { Text("Skip this version") } },
    )
    is com.pcremote.app.data.Updater.State.Downloading -> AlertDialog(
      onDismissRequest = {},
      title = { Text("Downloading ${s.release.version}") },
      text = { Text("${s.percent}%") },
      confirmButton = {},
    )
    else -> {}
  }
}

/**
 * Routers hand out new IP addresses now and then. While the saved PC is unreachable, look for
 * it by name on the network and reconnect at its new address with the same token (no PIN).
 */
@Composable
private fun FollowPcAddress(pc: SavedPc, state: LinkState) {
  val context = LocalContext.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  // v1.4 B: also runs while connected, to move onto the USB cable when it is plugged in and back
  // to Wi-Fi when it is pulled out (Discovery.followPc). An answer over the cable is preferred.
  val lost = state == LinkState.Lost
  val userOff by app.conn.userDisconnected.collectAsState()
  LaunchedEffect(pc, lost, userOff) {
    if (userOff) return@LaunchedEffect // the user disconnected: don't reconnect behind their back
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      Discovery.followPc(context, pc, lost = { lost }) { moved ->
        app.prefs.savePc(moved)
        app.conn.start(moved)
      }
    }
  }
  // /v1.4 B
}

@Composable
private fun MainScreen(pc: SavedPc, tabState: MutableIntState, onChangePc: () -> Unit) {
  var tab by tabState
  // A saved index from before a tab was removed falls back to Touchpad instead of crashing.
  if (tab !in Tab.entries.indices) tab = Tab.TOUCHPAD.ordinal
  var showSettings by rememberSaveable { mutableStateOf(false) }
  var settingsSection by rememberSaveable { mutableStateOf<String?>(null) }
  var showSheet by rememberSaveable { mutableStateOf(false) }
  var showPowerBar by rememberSaveable { mutableStateOf(false) }
  var showGamepad by rememberSaveable { mutableStateOf(false) }
  var streamingScreen by rememberSaveable { mutableStateOf(false) }
  var screenDisplayIndex by rememberSaveable { mutableIntStateOf(0) }
  val state by app.conn.state.collectAsState()
  val caps by app.conn.caps.collectAsState()
  val context = LocalContext.current

  // Files the PC queued with "Send a file to the phone…" download as soon as the app is open.
  LaunchedEffect(caps and Proto.CAP_FILES_WAITING != 0) {
    if (caps and Proto.CAP_FILES_WAITING != 0) Transfers.receive(context)
  }

  val transferState by Transfers.state.collectAsState()
  val folderState by Transfers.folder.collectAsState()
  // Without it Android hides the progress and its Cancel once the app is closed.
  val askNotify = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
  val transferring = folderState?.active == true || transferState is com.pcremote.app.data.TransferState.Sending || transferState.let { it is com.pcremote.app.data.TransferState.Receiving && it.info != null }
  LaunchedEffect(transferring) {
    if (transferring && android.os.Build.VERSION.SDK_INT >= 33 && !app.prefs.askedNotifications &&
      androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
    ) {
      app.prefs.askedNotifications = true
      askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
  }
  folderState?.takeIf { it.phase == com.pcremote.app.data.FolderDownload.Phase.CONFIRM }?.let { com.pcremote.app.ui.screens.FolderConfirmDialog(it) }

  // Search results and links from anywhere in the app.
  LaunchedEffect(AppNav.go) {
    val go = AppNav.go ?: return@LaunchedEffect
    AppNav.go = null
    showSettings = false
    streamingScreen = false
    showGamepad = false
    com.pcremote.app.ui.screens.MoreNav.macros = false
    com.pcremote.app.ui.screens.MoreNav.inSubPage = false
    when (go) {
      is Go.ToTab -> tab = go.tab.ordinal
      is Go.More -> {
        tab = Tab.MORE.ordinal
        com.pcremote.app.ui.screens.MoreNav.pending = go.key
      }
      is Go.Settings -> { settingsSection = go.section; showSettings = true }
      Go.PowerBar -> showPowerBar = true
      Go.Connection -> showSheet = true
    }
  }

  if (state is LinkState.Unauthorized) {
    AlertDialog(
      onDismissRequest = {},
      title = { Text("Pair this phone again") },
      text = {
        Text(
          "${pc.name} doesn't recognize this phone any more. This happens after \"Forget all paired " +
            "phones\" on the PC. Pair again with the PIN from the PC's tray icon.",
        )
      },
      confirmButton = { Button(onClick = onChangePc) { Text("Pair again") } },
    )
  }

  if (AppNav.searching) {
    com.pcremote.app.ui.screens.SearchScreen(onBack = { AppNav.searching = false })
    return
  }

  // v1.4 B: Task manager / Show on PC pages (More tab cards, widget intent "open" = "tasks").
  if (com.pcremote.app.tasks.ExtraScreens.drawOpen()) return
  // /v1.4 B

  if (showSettings) {
    SettingsScreen(pc = pc, onBack = { showSettings = false; settingsSection = null }, onChangePc = { showSettings = false; onChangePc() }, section = settingsSection)
    return
  }

  if (showGamepad) {
    GamepadScreen(onExit = { showGamepad = false })
    return
  }

  if (streamingScreen) {
    ScreenViewScreen(
      displayIndex = screenDisplayIndex,
      onExit = {
        streamingScreen = false
        screenDisplayIndex = 0
      },
    )
    return
  }

  // Back from any tab goes to Touchpad first instead of closing the app.
  BackHandler(enabled = tab != Tab.TOUCHPAD.ordinal) { tab = Tab.TOUCHPAD.ordinal }

  val pagerState = rememberPagerState(
    initialPage = PAGER_TABS.indexOf(Tab.at(tab)).coerceAtLeast(0),
    pageCount = { PAGER_TABS.size },
  )
  val scope = rememberCoroutineScope()
  var pendingPillTarget by remember { mutableIntStateOf(-1) }

  LaunchedEffect(pagerState) {
    snapshotFlow { pagerState.settledPage }.collect { page ->
      val targetTab = PAGER_TABS[page].ordinal
      if (pendingPillTarget == page) {
        pendingPillTarget = -1
      } else if (tab != targetTab) {
        ClickSound.play(ClickTone.TAB)
      }
      if (tab != targetTab) {
        tab = targetTab
      }
    }
  }

  LaunchedEffect(tab) {
    val target = PAGER_TABS.indexOf(Tab.at(tab))
    if (target >= 0 && pagerState.currentPage != target) {
      try {
        pagerState.animateScrollToPage(target)
      } finally {
        if (pendingPillTarget == target) pendingPillTarget = -1
      }
    } else if (pendingPillTarget == target) {
      pendingPillTarget = -1
    }
  }

  val inMoreSub = tab == Tab.MORE.ordinal &&
    (com.pcremote.app.ui.screens.MoreNav.macros || com.pcremote.app.ui.screens.MoreNav.inSubPage)
  val useSubHeader = tab == Tab.FILES.ordinal || tab == Tab.SCREEN.ordinal || inMoreSub
  val barTitle = if (useSubHeader) com.pcremote.app.ui.screens.MoreNav.subTitle ?: "" else Tab.entries[tab].title
  val subBack = if (useSubHeader) com.pcremote.app.ui.screens.MoreNav.subBack else null
  val subAction = if (useSubHeader) com.pcremote.app.ui.screens.MoreNav.subAction else null

  Scaffold(
    topBar = {
      // JNToolz-style bar: dynamic tab/sub-tool header, connection dot, power, settings.
      TopAppBar(
        expandedHeight = 52.dp,
        colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = Jn.Black),
        navigationIcon = {
          if (subBack != null) {
            IconButton(onClick = subBack) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Jn.White)
            }
          }
        },
        title = { if (barTitle.isNotEmpty()) TabHeader(barTitle) },
        actions = {
          IconButton(onClick = { ClickSound.play(ClickTone.ACTION); AppNav.searching = true }) {
            Icon(Icons.Filled.Search, contentDescription = "Search everything")
          }
          ConnectionChip(pc, state, onClick = { ClickSound.play(ClickTone.SOFT); showSheet = true })
          IconButton(onClick = { ClickSound.play(ClickTone.ACTION); showPowerBar = !showPowerBar }) {
            Icon(
              Icons.Filled.PowerSettingsNew,
              contentDescription = "Power options",
              tint = if (showPowerBar) Jn.Red else MaterialTheme.colorScheme.onSurface,
            )
          }
          IconButton(onClick = { ClickSound.play(ClickTone.ACTION); showSettings = true }) {
            Icon(Icons.Filled.Settings, contentDescription = "Settings")
          }
        },
      )
    },
    bottomBar = {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(Jn.Black)
          .navigationBarsPadding()
          .padding(horizontal = 10.dp, vertical = 6.dp)
          .height(50.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Tab.entries.forEach { t ->
          val active = tab == t.ordinal
          val shape = RoundedCornerShape(14.dp)
          Column(
            modifier = Modifier
              .weight(1f)
              .height(46.dp)
              .then(if (active) Modifier.neuPressed(14.dp) else Modifier.neuRaised(14.dp, elevation = 3.dp))
              .clip(shape)
              .clickable {
                ClickSound.play(ClickTone.TAB)
                val target = PAGER_TABS.indexOf(t)
                if (target >= 0 && target != pagerState.currentPage) {
                  pendingPillTarget = target
                  tab = t.ordinal
                  scope.launch {
                    try {
                      pagerState.animateScrollToPage(target)
                    } finally {
                      if (pendingPillTarget == target) pendingPillTarget = -1
                    }
                  }
                } else if (target >= 0) {
                  tab = t.ordinal
                }
              },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
          ) {
            Icon(t.icon, contentDescription = t.title, tint = if (active) Jn.Red else Jn.Muted, modifier = Modifier.size(20.dp))
            if (active) {
              Text(t.title, fontSize = 10.sp, lineHeight = 11.sp, fontWeight = FontWeight.SemiBold, color = Jn.Red, maxLines = 1)
            }
          }
        }
      }
    },
  ) { padding ->
    Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
      PowerBar(expanded = showPowerBar, onDismiss = { showPowerBar = false })
      ConnectionBanner(pc, state, onChangePc)
      Box(Modifier.weight(1f).fillMaxWidth()) {
        HorizontalPager(
          state = pagerState,
          modifier = Modifier.fillMaxSize(),
          key = { PAGER_TABS[it].name },
        ) { page ->
          when (PAGER_TABS[page]) {
            Tab.TOUCHPAD -> TouchpadScreen()
            Tab.KEYBOARD -> KeyboardScreen()
            Tab.SCREEN -> com.pcremote.app.ui.screens.SecondDisplayScreen(
              onBack = null,
              isActive = PAGER_TABS[pagerState.currentPage] == Tab.SCREEN,
              onOpenDisplay = { idx ->
                screenDisplayIndex = idx
                streamingScreen = true
              },
            )
            Tab.FILES -> FileBrowserScreen(
              onBack = { tab = Tab.TOUCHPAD.ordinal },
              isActive = PAGER_TABS[pagerState.currentPage] == Tab.FILES,
            )
            // v1.4 A: Macros page shows in the More tab's place (opened from its "Macros" card).
            Tab.MORE -> if (com.pcremote.app.ui.screens.MoreNav.macros) {
              com.pcremote.app.ui.screens.MacrosScreen(onBack = { com.pcremote.app.ui.screens.MoreNav.macros = false })
            } else MoreScreen(onGamepad = { showGamepad = true })
          }
        }
        if (useSubHeader && subAction != null) {
          Surface(
            shape = RoundedCornerShape(999.dp),
            color = Color(0xE6181A20),
            border = androidx.compose.foundation.BorderStroke(1.dp, Jn.Border),
            modifier = Modifier
              .align(Alignment.BottomEnd)
              .padding(end = 14.dp, bottom = 14.dp),
          ) {
            Row(
              Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              subAction()
            }
          }
        }
        LaunchedEffect(transferState) {
          if (transferState is com.pcremote.app.data.TransferState.Done || transferState is com.pcremote.app.data.TransferState.Failed) {
            kotlinx.coroutines.delay(3000)
            Transfers.clear()
          }
        }
        val below = Modifier
          .align(Alignment.BottomCenter)
          .fillMaxWidth()
          .padding(start = Ui.ScreenPadding, end = Ui.ScreenPadding, bottom = if (useSubHeader && subAction != null) 72.dp else Ui.ScreenPadding)
        // The folder card has its place in the file browser; elsewhere it shows while it works.
        val folder = folderState?.takeIf { it.active && tab != Tab.FILES.ordinal }
        if (folder != null) Box(below) { com.pcremote.app.ui.screens.FolderCard(folder) }
        else if (transferState != com.pcremote.app.data.TransferState.Idle && (folderState == null || tab != Tab.FILES.ordinal)) {
          com.pcremote.app.ui.screens.TransferOverlay(
            state = transferState,
            modifier = below,
            onOpenScreenshots = {
              tab = Tab.MORE.ordinal
              com.pcremote.app.ui.screens.MoreNav.macros = false
              com.pcremote.app.ui.screens.MoreNav.openPhonePictures = true
            },
          )
        }
      }
    }
  }
  // v1.4 A: leaving the More tab closes the Macros page, like any other tab switch.
  LaunchedEffect(tab) {
    if (tab != Tab.MORE.ordinal) {
      com.pcremote.app.ui.screens.MoreNav.macros = false
      com.pcremote.app.ui.screens.MoreNav.inSubPage = false
    }
    if (tab != Tab.MORE.ordinal && tab != Tab.FILES.ordinal) {
      com.pcremote.app.ui.screens.MoreNav.subTitle = null
      com.pcremote.app.ui.screens.MoreNav.subBack = null
      com.pcremote.app.ui.screens.MoreNav.subAction = null
    }
  }

  if (showSheet) {
    ConnectionSheet(pc, state, onDismiss = { showSheet = false }, onChangePc = { showSheet = false; onChangePc() })
  }
}

@Composable
private fun TabHeader(title: String) {
  // Shrinks a long folder name before cutting it off.
  androidx.compose.foundation.text.BasicText(
    title.uppercase(),
    style = androidx.compose.ui.text.TextStyle(
      fontWeight = FontWeight.Bold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = Jn.White,
    ),
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 16.sp, stepSize = 0.5.sp),
  )
}

/** Shows progress / result of pairing started by scanning the PC's QR code. */
@Composable
private fun QrPairingDialog() {
  val qr by com.pcremote.app.net.QrPairing.state.collectAsState()
  val context = LocalContext.current
  when (val s = qr) {
    is com.pcremote.app.net.QrState.Pairing -> AlertDialog(
      onDismissRequest = {},
      title = { Text("Pairing with ${s.pcName}") },
      text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
      confirmButton = {},
    )
    is com.pcremote.app.net.QrState.Done -> LaunchedEffect(s) {
      android.widget.Toast.makeText(context, "Paired with ${s.pcName} · encrypted", android.widget.Toast.LENGTH_SHORT).show()
      com.pcremote.app.net.QrPairing.clear()
    }
    is com.pcremote.app.net.QrState.Failed -> AlertDialog(
      onDismissRequest = { com.pcremote.app.net.QrPairing.clear() },
      title = { Text("Couldn't pair") },
      text = { Text(s.message) },
      confirmButton = { TextButton(onClick = { com.pcremote.app.net.QrPairing.clear() }) { Text("OK") } },
    )
    com.pcremote.app.net.QrState.Idle -> {}
  }
}

@Composable
private fun ConnectionChip(pc: SavedPc, state: LinkState, onClick: () -> Unit) {
  IconButton(
    onClick = onClick,
    modifier = Modifier.semantics { stateDescription = statusText(state) },
  ) {
    StatusDot(state, 10.dp)
  }
}

/** Explains, in plain words, why controls aren't working right now and what to do. */
@Composable
private fun ConnectionBanner(pc: SavedPc, state: LinkState, onChangePc: () -> Unit) {
  val context = LocalContext.current
  val onWifi by produceState(true, state) {
    if (state != LinkState.Lost) return@produceState // only poll while the banner is shown
    while (true) {
      value = Discovery.onLocalNetwork(context)
      delay(2000)
    }
  }
  val userOff by app.conn.userDisconnected.collectAsState()
  AnimatedVisibility(visible = userOff && state == LinkState.Idle) {
    Row(
      Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Note("Disconnected from ${pc.name}", Modifier.weight(1f))
      TextButton(onClick = { app.conn.start(pc) }) { Text("Connect") }
    }
  }
  AnimatedVisibility(visible = state == LinkState.Connecting) {
    Column(Modifier.fillMaxWidth()) {
      LinearProgressIndicator(Modifier.fillMaxWidth(), color = LocalStatusColors.current.busy)
      Note("Connecting to ${pc.name}…", Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
    }
  }
  AnimatedVisibility(visible = state == LinkState.Lost) {
    val ink = MaterialTheme.colorScheme.onErrorContainer
    val buttons = ButtonDefaults.textButtonColors(contentColor = ink)
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
      Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        if (!onWifi) {
          Text("This phone isn't on Wi-Fi", style = MaterialTheme.typography.titleSmall, color = ink)
          Text(
            "Use the same Wi-Fi as ${pc.name}.",
            style = MaterialTheme.typography.bodySmall,
            color = ink,
          )
          TextButton(onClick = { context.startActivity(Intent(AndroidSettings.ACTION_WIFI_SETTINGS)) }, colors = buttons) {
            Text("Wi-Fi settings")
          }
        } else {
          Text("Can't reach ${pc.name}", style = MaterialTheme.typography.titleSmall, color = ink)
          Text(
            "Is the PC on with PC Remote running? Retrying…",
            style = MaterialTheme.typography.bodySmall,
            color = ink,
          )
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { app.conn.start(pc) }, colors = buttons) { Text("Retry now") }
            // v1.4 A: Wake-on-LAN when the PC is asleep or off.
            val wake = rememberWakePc()
            TextButton(onClick = wake, colors = buttons) { Text("Wake PC") }
            TextButton(onClick = onChangePc, colors = buttons) { Text("Connect to another PC") }
          }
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
    Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
      Column(Modifier.padding(horizontal = 24.dp)) {
        Text(pc.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
          StatusDot(state)
          Spacer(Modifier.size(8.dp))
          Text(statusText(state, caps), style = MaterialTheme.typography.bodyMedium)
        }
        Gap(12)
      }
      HorizontalDivider(Modifier.padding(horizontal = 24.dp))
      SavedPcsList(current = pc, state = state, onPicked = onDismiss)
      // ListItem has its own 16dp inset; 8dp more lines it up with the 24dp header.
      val inset = Modifier.padding(horizontal = 8.dp)
      ListItem(modifier = inset, headlineContent = { Text("Address") }, supportingContent = { Text(pc.host) })
      ListItem(
        modifier = inset,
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
        modifier = inset,
        headlineContent = { Text("Power controls") },
        supportingContent = {
          Text(
            when {
              !online -> "Unknown until connected"
              caps and Proto.CAP_POWER != 0 -> "Allowed"
              else -> "Turned off on the PC. Tick \"$POWER_LABEL\" in its tray menu."
            },
          )
        },
      )
      Gap(8)
      FlowRow(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val userOff by app.conn.userDisconnected.collectAsState()
        OutlinedButton(onClick = { app.conn.start(pc); onDismiss() }) { Text(if (userOff) "Connect" else "Reconnect") }
        if (!userOff) {
          OutlinedButton(
            onClick = { app.conn.disconnect(); onDismiss() },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Jn.Red),
            border = androidx.compose.foundation.BorderStroke(1.dp, Jn.Red.copy(alpha = 0.6f)),
          ) { Text("Disconnect") }
        }
        // v1.4 A
        if (!online) {
          val wake = rememberWakePc()
          OutlinedButton(onClick = wake) { Text("Wake PC") }
        }
        Button(onClick = onChangePc) { Text("Add a PC") }
      }
    }
  }
}

/**
 * v1.4.26: every saved PC, with a dot: the one in use shows its link (green / orange / red), the
 * others green when they answered a quick scan of this network and grey when not. Tap one to
 * switch to it (no pairing needed); the X forgets it.
 */
@Composable
private fun SavedPcsList(current: SavedPc, state: LinkState, onPicked: () -> Unit) {
  val pcs by app.prefs.pcs.collectAsState()
  if (pcs.size < 2) return
  val context = LocalContext.current
  // Names of the PCs that answered the scan (null while scanning).
  val found by produceState<Set<String>?>(null) {
    val names = HashSet<String>()
    runCatching { kotlinx.coroutines.withTimeoutOrNull(2500) { Discovery.scan(context) { names += it.name.lowercase() } } }
    value = names
  }
  var forget by remember { mutableStateOf<SavedPc?>(null) }
  Text(
    "YOUR PCS", style = MaterialTheme.typography.labelSmall, color = Jn.Muted,
    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp),
  )
  pcs.forEach { p ->
    val inUse = p.token == current.token
    Row(
      Modifier.fillMaxWidth()
        .clickable(enabled = !inUse) {
          app.prefs.switchPc(p.token)
          app.prefs.pc.value?.let { app.conn.start(it) }
          onPicked()
        }
        .padding(start = 24.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (inUse) {
        StatusDot(state, 10.dp)
      } else {
        val f = found
        val color = when {
          f == null -> Jn.Muted
          p.name.lowercase() in f -> Color(0xFF22C55E)
          else -> NoLink
        }
        Box(Modifier.size(10.dp).background(color, CircleShape))
      }
      Spacer(Modifier.size(14.dp))
      Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
        Text(p.name, style = MaterialTheme.typography.bodyLarge, color = if (inUse) Jn.White else Jn.White.copy(alpha = 0.85f), maxLines = 1)
        val sub = when {
          inUse -> statusText(state)
          found == null -> "Looking…"
          p.name.lowercase() in found.orEmpty() -> "On this network. Tap to switch"
          p.relayUrl.isNotEmpty() -> "Not on this network (Internet relay set up). Tap to switch"
          else -> "Not found on this network"
        }
        Text(sub, style = MaterialTheme.typography.bodySmall, color = Jn.Muted, maxLines = 1)
      }
      if (!inUse) {
        IconButton(onClick = { forget = p }) { Icon(Icons.Filled.Close, "Forget ${p.name}", tint = Jn.Muted) }
      }
    }
  }
  forget?.let { p ->
    AlertDialog(
      onDismissRequest = { forget = null },
      title = { Text("Forget ${p.name}?") },
      text = { Text("To use this PC again you'll need to pair it with its PIN or QR code.") },
      confirmButton = { TextButton(onClick = { app.prefs.forgetPc(p.token); forget = null }) { Text("Forget", color = Jn.Red) } },
      dismissButton = { TextButton(onClick = { forget = null }) { Text("Cancel") } },
    )
  }
  HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
}

/**
 * v1.4 A: "Wake PC" click handler: sends the Wake-on-LAN packet off the main thread and toasts
 * the result ("Connect once so the app learns this PC's address" until a MAC is known).
 */
@Composable
private fun rememberWakePc(): () -> Unit {
  val context = LocalContext.current
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  return {
    scope.launch {
      val msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching { com.pcremote.app.net.Wol.wake(context) }.getOrElse { "Couldn't send the wake-up signal" }
      }
      android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
    }
  }
}

/** Wraps a screen that has its own back arrow so the system back gesture does the same thing. */
@Composable
fun BackTo(onBack: () -> Unit) = BackHandler(onBack = onBack)

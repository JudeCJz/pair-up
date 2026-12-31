@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.pairup.app.ui

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.TransformOrigin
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
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import com.pairup.app.data.SavedPc
import com.pairup.app.start
import com.pairup.app.net.Discovery
import com.pairup.app.net.LinkState
import com.pairup.app.net.Proto
import com.pairup.app.ui.screens.AppNav
import com.pairup.app.ui.screens.ConnectScreen
import com.pairup.app.ui.screens.Go
import com.pairup.app.ui.screens.GamepadScreen
import com.pairup.app.ui.screens.KeyboardScreen
import com.pairup.app.data.Transfers
import com.pairup.app.ui.screens.MoreNav
import com.pairup.app.ui.screens.MoreScreen
import com.pairup.app.ui.screens.ScreenViewScreen
import com.pairup.app.ui.screens.SettingsScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch // v1.4 A

/** Wording shared with the PC tray menu (desktop/src/tray.rs POWER_LABEL). */
const val POWER_LABEL = "Allow power controls (sleep, sign out, restart, shut down)"

@Composable
fun AppRoot() {
  val pc by app.prefs.pc.collectAsState()
  val state by app.conn.state.collectAsState()
  val s = settings()
  var choosing by rememberSaveable { mutableStateOf(false) }
  // Kept here (not in MainScreen) so the selected tab survives a visit to the Connect screen.
  // The saver ignores what older versions saved (a number). Empty = the first tab.
  val tab = rememberSaveable(saver = androidx.compose.runtime.saveable.Saver({ it.value }, { mutableStateOf(it as? String ?: "") })) { mutableStateOf("") }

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
  val state by com.pairup.app.data.Updater.state.collectAsState()
  LaunchedEffect(Unit) { com.pairup.app.data.Updater.autoCheck() }
  when (val s = state) {
    is com.pairup.app.data.Updater.State.Available -> AlertDialog(
      onDismissRequest = { com.pairup.app.data.Updater.dismiss() },
      title = { Text("Update to ${s.release.version}?") },
      text = { Text("A new version of Pair Up is ready. Android asks once more before installing it.") },
      confirmButton = { Button(onClick = { scope.launch { com.pairup.app.data.Updater.install(context, s.release) } }) { Text("Update") } },
      dismissButton = { androidx.compose.material3.TextButton(onClick = { com.pairup.app.data.Updater.dismiss(skip = s.release) }) { Text("Skip this version") } },
    )
    is com.pairup.app.data.Updater.State.Downloading -> AlertDialog(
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
      Discovery.followPc(context, pc, lost = { lost }, roaming = { app.conn.viaInternet }, networkChanges = { app.conn.networkChanges }) { moved ->
        app.prefs.savePc(moved)
        app.conn.start(moved)
      }
    }
  }
  // /v1.4 B
}

@Composable
private fun SearchButton(folder: String?) {
  IconButton(onClick = { ClickSound.play(ClickTone.ACTION); AppNav.search(folder) }) {
    Icon(Icons.Filled.Search, contentDescription = "Search everything", tint = Jn.White)
  }
}

@Composable
private fun MainScreen(pc: SavedPc, tabState: androidx.compose.runtime.MutableState<String>, onChangePc: () -> Unit) {
  var tab by tabState
  val tabs by app.prefs.mainTabs.collectAsState()
  // What the pager swipes through; a gamepad or PC camera button in the bar has no page.
  val pages = remember(tabs) { tabs.filter { it !in LAUNCH_TOOLS } + MORE_TAB }
  // The first time, or its tab was moved to More.
  if (tab !in pages) tab = pages.first()
  val bars = remember { HashMap<String, PageBar>() }
  fun barOf(key: String) = bars.getOrPut(key) { PageBar(isTab = key != MORE_TAB) }
  val scope = rememberCoroutineScope()
  var editTabs by rememberSaveable { mutableStateOf(false) }
  var showSettings by rememberSaveable { mutableStateOf(false) }
  var settingsSection by rememberSaveable { mutableStateOf<String?>(null) }
  var showSheet by rememberSaveable { mutableStateOf(false) }
  var popupTool by remember { mutableStateOf<String?>(null) }
  var clipboardHistory by remember { mutableStateOf<List<String>?>(null) }
  var showGamepad by rememberSaveable { mutableStateOf(false) }
  var showKeyboard by rememberSaveable { mutableStateOf(false) }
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
  val transferring = folderState?.active == true || transferState is com.pairup.app.data.TransferState.Sending || transferState.let { it is com.pairup.app.data.TransferState.Receiving && it.info != null }
  LaunchedEffect(transferring) {
    if (transferring && android.os.Build.VERSION.SDK_INT >= 33 && !app.prefs.askedNotifications &&
      androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
    ) {
      app.prefs.askedNotifications = true
      askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
  }
  folderState?.takeIf { it.phase == com.pairup.app.data.FolderDownload.Phase.CONFIRM }?.let { com.pairup.app.ui.screens.FolderConfirmDialog(it) }

  /** Opens a page or starts a tool, wherever it is: its tab, the More tab's place, or full screen. */
  fun openPage(key: String) {
    val full = FULL_PAGES[key]
    when {
      key == "gamepad" -> showGamepad = true
      key == "keyboard" -> showKeyboard = true
      key == "screenshot" && key !in pages -> scope.launch { Transfers.screenshot(context) }
      key in pages -> { MoreNav.page = null; tab = key }
      key in setOf("voice", "media", "speaker", "clipboard", "terminal", "slides", "tasks", "phone_storage", "macros", "windows", "mixer", "webcam") -> { popupTool = key }
      full != null -> com.pairup.app.tasks.ExtraScreens.show(full)
      key == "pc_camera" -> { MoreNav.page = null; MoreNav.pending = key; tab = MORE_TAB }
      else -> { MoreNav.page = key; tab = MORE_TAB }
    }
  }

  // Search results and links from anywhere in the app.
  LaunchedEffect(AppNav.go) {
    val go = AppNav.go ?: return@LaunchedEffect
    AppNav.go = null
    showSettings = false
    streamingScreen = false
    showGamepad = false
    showKeyboard = false
    editTabs = false
    when (go) {
      is Go.Page -> openPage(go.key)
      Go.Watch -> { screenDisplayIndex = 0; streamingScreen = true }
      is Go.Settings -> { settingsSection = go.section; showSettings = true }
      is Go.Folder -> {
        com.pairup.app.ui.screens.FilesNav.show(go.path)
        openPage("files")
      }
      Go.PowerBar, Go.Connection -> showSheet = true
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
    com.pairup.app.ui.screens.SearchScreen(onBack = { AppNav.searching = false })
    return
  }

  // v1.4 B: Task manager / Show on PC pages (More tab cards, widget intent "open" = "tasks").
  if (com.pairup.app.tasks.ExtraScreens.drawOpen()) return
  // /v1.4 B

  if (editTabs) {
    MainTabsScreen(onBack = { editTabs = false })
    return
  }

  if (showSettings) {
    SettingsScreen(pc = pc, onBack = { showSettings = false; settingsSection = null }, onChangePc = { showSettings = false; onChangePc() }, onEditTabs = { editTabs = true }, section = settingsSection)
    return
  }

  if (showGamepad) {
    GamepadScreen(onExit = { showGamepad = false })
    return
  }

  if (showKeyboard) {
    KeyboardScreen(onExit = { showKeyboard = false })
    return
  }

  clipboardHistory?.let { items ->
    Scaffold(
      topBar = {
        TopAppBar(
          expandedHeight = 52.dp,
          colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = Jn.Black),
          navigationIcon = {
            IconButton(onClick = { clipboardHistory = null }) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Jn.White)
            }
          },
          title = { TabHeader("Clipboard") },
        )
      },
      containerColor = Jn.Black,
    ) { pad ->
      Box(Modifier.fillMaxSize().padding(pad)) {
        com.pairup.app.ui.screens.ClipboardPage(
          items = items,
          onBack = { clipboardHistory = null },
          onNew = { clipboardHistory = it },
          usePageBar = false,
        )
      }
    }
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

  // Back from any tab goes to the first one before it closes the app; from a page in More to More.
  BackHandler(enabled = popupTool != null) { popupTool = null }
  BackHandler(enabled = popupTool == null && tab != pages.first()) { tab = pages.first() }
  BackHandler(enabled = popupTool == null && tab == MORE_TAB && MoreNav.page != null) { MoreNav.page = null }

  val pagerState = rememberPagerState(initialPage = pages.indexOf(tab).coerceAtLeast(0), pageCount = { pages.size })
  var pendingPillTarget by remember { mutableIntStateOf(-1) }

  LaunchedEffect(pagerState, pages) {
    // The first one is where the pager starts, not a swipe.
    snapshotFlow { pagerState.settledPage }.drop(1).collect { page ->
      val targetTab = pages.getOrNull(page) ?: return@collect
      if (pendingPillTarget == page) {
        pendingPillTarget = -1
      } else if (pendingPillTarget < 0 && tab != targetTab) {
        ClickSound.play(ClickTone.TAB)
        tab = targetTab
      }
    }
  }

  LaunchedEffect(tab) {
    val target = pages.indexOf(tab)
    if (target >= 0 && (pagerState.currentPage != target || pagerState.currentPageOffsetFraction != 0f)) {
      try {
        pagerState.animateScrollToPage(target)
      } finally {
        if (pendingPillTarget == target) pendingPillTarget = -1
      }
    } else if (pendingPillTarget == target) {
      pendingPillTarget = -1
    }
  }

  val bar = barOf(tab)
  val morePage = MoreNav.page.takeIf { tab == MORE_TAB }
  val barTitle = bar.title ?: com.pairup.app.data.Prefs.MORE_ITEM_LABELS[morePage ?: tab] ?: "More"
  val subBack = bar.back ?: if (morePage != null) ({ MoreNav.page = null }) else null
  val subAction = bar.action

  // The floating bar at the bottom right is there: the search is its first button then.
  val floating = subAction != null
  // From the PC's files, the search starts with the folder on screen.
  val inFiles = (morePage ?: tab) == "files"
  val searchIn = if (inFiles) com.pairup.app.ui.screens.FilesNav.stack.last() else null

  Scaffold(
    topBar = {
      // JNToolz-style bar: dynamic tab/sub-tool header, search, PC button (link color, power), settings.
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
          PcButton(state, onClick = { ClickSound.play(ClickTone.SOFT); showSheet = true })
          IconButton(onClick = { ClickSound.play(ClickTone.ACTION); showSettings = true }) {
            Icon(Icons.Filled.Settings, contentDescription = "Settings")
          }
        },
      )
    },
    bottomBar = {
      val hideTabBar = (morePage ?: tab) == "touchpad" && com.pairup.app.ui.screens.TouchpadNav.keyboardOpen
      Box(Modifier.fillMaxWidth().background(Jn.Black).navigationBarsPadding()) {
        AnimatedVisibility(
          visible = !hideTabBar,
          enter = expandVertically(tween(240, easing = FastOutSlowInEasing), expandFrom = Alignment.Bottom) +
            slideInVertically(tween(240, easing = FastOutSlowInEasing)) { it } +
            fadeIn(tween(180)),
          exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Bottom) +
            slideOutVertically(tween(220, easing = FastOutSlowInEasing)) { it } +
            fadeOut(tween(140)),
        ) {
          val barKeys = tabs + MORE_TAB
          val mappedPagerPos = if (pages.isNotEmpty()) {
            val pos = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
              .coerceIn(0f, (pages.size - 1).coerceAtLeast(0).toFloat())
            val i0 = pos.toInt().coerceIn(0, pages.lastIndex)
            val i1 = (i0 + 1).coerceIn(0, pages.lastIndex)
            val frac = pos - i0
            val k0 = barKeys.indexOf(pages[i0]).coerceAtLeast(0).toFloat()
            val k1 = barKeys.indexOf(pages[i1]).coerceAtLeast(0).toFloat()
            k0 + (k1 - k0) * frac
          } else null
          TabBar(
            barKeys,
            active = tab,
            pagerPosition = mappedPagerPos,
            isSwiping = pagerState.isScrollInProgress,
            onLongClick = { ClickSound.play(ClickTone.ACTION); editTabs = true },
          ) { key ->
            ClickSound.play(ClickTone.TAB)
            val target = pages.indexOf(key)
            when {
              target < 0 -> openPage(key)
              target != pagerState.currentPage || pagerState.currentPageOffsetFraction != 0f -> {
                pendingPillTarget = target
                tab = key
              }
              // Its tab again: from a page in More back to the tools.
              tab == key && key == MORE_TAB -> MoreNav.page = null
              else -> tab = key
            }
          }
        }
      }
    },
  ) { padding ->
    Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
      ConnectionBanner(pc, state, onChangePc)
      Box(Modifier.weight(1f).fillMaxWidth()) {
        HorizontalPager(
          state = pagerState,
          modifier = Modifier.fillMaxSize(),
          key = { pages[it] },
        ) { page ->
          val key = pages[page]
          androidx.compose.runtime.CompositionLocalProvider(LocalPageBar provides barOf(key)) {
            val sub = if (key == MORE_TAB) MoreNav.page else key
            if (sub == null) MoreScreen(onOpen = ::openPage, onEditTabs = { editTabs = true })
            else PageContent(
              sub,
              onBack = { if (key == MORE_TAB) MoreNav.page = null else tab = pages.first() },
              isActive = pages.getOrNull(pagerState.currentPage) == key,
              onOpenDisplay = { idx ->
                screenDisplayIndex = idx
                streamingScreen = true
              },
            )
          }
        }
        if (subAction != null) {
          Box(
            modifier = Modifier
              .align(Alignment.BottomEnd)
              .padding(end = 14.dp, bottom = 14.dp)
              .neuRaised(999.dp, elevation = 6.dp, color = Jn.Card)
              .clip(RoundedCornerShape(999.dp)),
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
          if (transferState is com.pairup.app.data.TransferState.Done || transferState is com.pairup.app.data.TransferState.Failed) {
            kotlinx.coroutines.delay(3000)
            Transfers.clear()
          }
        }
        val below = Modifier
          .align(Alignment.BottomCenter)
          .fillMaxWidth()
          .padding(start = Ui.ScreenPadding, end = Ui.ScreenPadding, bottom = if (floating) 72.dp else Ui.ScreenPadding)
        // The folder card has its place in the file browser; elsewhere it shows while it works.
        val folder = folderState?.takeIf { it.active && !inFiles }
        if (folder != null) Box(below) { com.pairup.app.ui.screens.FolderCard(folder) }
        else if (transferState != com.pairup.app.data.TransferState.Idle && (folderState == null || !inFiles)) {
          com.pairup.app.ui.screens.TransferOverlay(
            state = transferState,
            modifier = below,
            onOpenScreenshots = {
              MoreNav.openPhonePictures = true
              openPage("phone_storage")
            },
          )
        }
        // Dim scrim behind the ChatGPT-style floating tool popup card.
        androidx.compose.animation.AnimatedVisibility(
          visible = popupTool != null,
          enter = fadeIn(tween(160)),
          exit = fadeOut(tween(130)),
          modifier = Modifier.fillMaxSize(),
        ) {
          Box(
            Modifier
              .fillMaxSize()
              .background(Color.Black.copy(alpha = 0.42f))
              .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
              ) { popupTool = null },
          )
        }
        // ChatGPT-style floating rounded card for compact More tools (voice, media, speaker, clipboard).
        var lastPopupTool by remember { mutableStateOf<String?>(null) }
        if (popupTool != null) lastPopupTool = popupTool
        androidx.compose.animation.AnimatedVisibility(
          visible = popupTool != null,
          enter = scaleIn(tween(220, easing = FastOutSlowInEasing), initialScale = 0.85f, transformOrigin = TransformOrigin.Center) +
            slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it / 8 } +
            fadeIn(tween(180)),
          exit = scaleOut(tween(150, easing = FastOutSlowInEasing), targetScale = 0.88f, transformOrigin = TransformOrigin.Center) +
            fadeOut(tween(130)),
          modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp),
        ) {
          val activeTool = lastPopupTool
          if (activeTool != null) {
            val title = when (activeTool) {
              "voice" -> "Microphone & voice"
              "media" -> "Media"
              "speaker" -> "Speaker"
              "clipboard" -> "Clipboard"
              "terminal" -> "Terminal"
              "slides" -> "Slides & laser"
              "tasks" -> "Task manager"
              "phone_storage" -> "Phone files"
              "macros" -> "Macros"
              "windows" -> "Windows & apps"
              "mixer" -> "Volume mixer"
              "webcam" -> "Webcam"
              else -> activeTool
            }
            val canMaximize = activeTool in setOf("terminal", "slides", "tasks", "macros")
            val selfScrolling = activeTool in setOf("terminal", "tasks", "phone_storage", "macros", "windows", "mixer")
            fun maximizeActive() {
              val target = activeTool
              popupTool = null
              when (target) {
                "terminal" -> com.pairup.app.tasks.ExtraScreens.show(com.pairup.app.tasks.ExtraScreen.TERMINAL)
                "tasks" -> com.pairup.app.tasks.ExtraScreens.show(com.pairup.app.tasks.ExtraScreen.TASKS)
                "slides" -> { MoreNav.page = "slides"; tab = MORE_TAB }
                "macros" -> { MoreNav.page = "macros"; tab = MORE_TAB }
                else -> { MoreNav.page = target; tab = MORE_TAB }
              }
            }
            Column(
              Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .neuRaised(26.dp, elevation = 10.dp, color = Jn.Card)
                .border(1.dp, Jn.Border, RoundedCornerShape(26.dp))
                .clip(RoundedCornerShape(26.dp))
                .then(if (selfScrolling) Modifier else Modifier.verticalScroll(rememberScrollState()))
                .padding(horizontal = if (selfScrolling) 0.dp else 16.dp, vertical = 12.dp),
            ) {
              Row(
                Modifier
                  .fillMaxWidth()
                  .then(if (selfScrolling) Modifier.padding(horizontal = 16.dp) else Modifier)
                  .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  title,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = Jn.White,
                  modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                if (canMaximize) {
                  IconButton(onClick = {
                    ClickSound.play(ClickTone.SOFT)
                    maximizeActive()
                  }) {
                    Icon(Icons.Filled.OpenInFull, "Maximize", tint = Jn.Muted, modifier = Modifier.size(18.dp))
                  }
                }
                IconButton(onClick = {
                  ClickSound.play(ClickTone.SOFT)
                  popupTool = null
                }) {
                  Icon(Icons.Filled.Close, "Close", tint = Jn.Muted, modifier = Modifier.size(20.dp))
                }
              }
              androidx.compose.material3.HorizontalDivider(color = Jn.Border)
              Spacer(Modifier.height(if (selfScrolling) 0.dp else 8.dp))
              when (activeTool) {
                "voice" -> com.pairup.app.ui.screens.VoiceContent()
                "media" -> com.pairup.app.ui.screens.MediaCard(embedded = true)
                "speaker" -> com.pairup.app.ui.screens.SpeakerCard(embedded = true)
                "clipboard" -> com.pairup.app.ui.screens.ClipboardCard(
                  onOpenHistory = { list ->
                    popupTool = null
                    clipboardHistory = list
                  },
                )
                "slides" -> com.pairup.app.ui.screens.Slides()
                "terminal" -> Box(Modifier.fillMaxWidth().height(420.dp)) {
                  com.pairup.app.tasks.TerminalScreen(onBack = { popupTool = null }, embedded = true)
                }
                "tasks" -> Box(Modifier.fillMaxWidth().height(420.dp)) {
                  com.pairup.app.tasks.TaskManagerScreen(onBack = { popupTool = null }, embedded = true)
                }
                "phone_storage" -> Box(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                  com.pairup.app.ui.screens.PhoneStorageScreen(onBack = { popupTool = null }, embedded = true)
                }
                "macros" -> Box(Modifier.fillMaxWidth().height(420.dp)) {
                  com.pairup.app.ui.screens.MacrosScreen(onBack = { popupTool = null }, embedded = true)
                }
                "windows" -> Box(Modifier.fillMaxWidth().height(420.dp)) {
                  com.pairup.app.tasks.WindowsScreen(onBack = { popupTool = null }, embedded = true)
                }
                "mixer" -> Box(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                  com.pairup.app.tasks.MixerScreen(onBack = { popupTool = null }, embedded = true)
                }
                "webcam" -> com.pairup.app.projector.ProjectorScreen(onBack = { popupTool = null }, embedded = true)
              }
              Spacer(Modifier.height(4.dp))
            }
          }
        }
      }
    }
  }
  // Leaving the More tab closes the page that is open in it.
  LaunchedEffect(tab) { if (tab != MORE_TAB) MoreNav.page = null }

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
  val qr by com.pairup.app.net.QrPairing.state.collectAsState()
  val context = LocalContext.current
  when (val s = qr) {
    is com.pairup.app.net.QrState.Pairing -> AlertDialog(
      onDismissRequest = {},
      title = { Text("Pairing with ${s.pcName}") },
      text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
      confirmButton = {},
    )
    is com.pairup.app.net.QrState.Done -> LaunchedEffect(s) {
      android.widget.Toast.makeText(context, "Paired with ${s.pcName} · encrypted", android.widget.Toast.LENGTH_SHORT).show()
      com.pairup.app.net.QrPairing.clear()
    }
    is com.pairup.app.net.QrState.Failed -> AlertDialog(
      onDismissRequest = { com.pairup.app.net.QrPairing.clear() },
      title = { Text("Couldn't pair") },
      text = { Text(s.message) },
      confirmButton = { TextButton(onClick = { com.pairup.app.net.QrPairing.clear() }) { Text("OK") } },
    )
    com.pairup.app.net.QrState.Idle -> {}
  }
}

/** The power button in the color of the link: opens the connection and the power controls. */
@Composable
private fun PcButton(state: LinkState, onClick: () -> Unit) {
  val userOff by app.conn.userDisconnected.collectAsState()
  val strength by app.conn.strength.collectAsState()
  val color by androidx.compose.animation.animateColorAsState(linkColor(state, userOff, strength), androidx.compose.animation.core.tween(900), label = "pc-button")
  IconButton(onClick = onClick, modifier = Modifier.semantics { stateDescription = statusText(state) }) {
    Icon(Icons.Filled.PowerSettingsNew, contentDescription = "Connection and power", tint = color)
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
        // With internet control set up Wi-Fi isn't needed: then the PC is what's missing.
        if (!onWifi && pc.relayUrl.isEmpty()) {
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
            if (onWifi) "Is the PC on with Pair Up running? Retrying…"
            else "Is the PC on, online, and running Pair Up? Retrying…",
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
      PowerBar(expanded = true, onDismiss = onDismiss, sidePadding = 24.dp)
      Gap(8)
      HorizontalDivider(Modifier.padding(horizontal = 24.dp))
      SavedPcsList(current = pc, state = state, onPicked = onDismiss)
      Gap(12)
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
        runCatching { com.pairup.app.net.Wol.wake(context) }.getOrElse { "Couldn't send the wake-up signal" }
      }
      android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
    }
  }
}

/** Wraps a screen that has its own back arrow so the system back gesture does the same thing. */
@Composable
fun BackTo(onBack: () -> Unit) = BackHandler(onBack = onBack)

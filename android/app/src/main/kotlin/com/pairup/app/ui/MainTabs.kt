package com.pairup.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pairup.app.data.Prefs
import com.pairup.app.tasks.ExtraScreen
import com.pairup.app.ui.screens.moreIcon
import com.pairup.app.ui.screens.toolName

/** The tab that is always there, last: it holds every page that is not a tab itself. */
const val MORE_TAB = "more"

/**
 * What a page puts in the app's top bar and the floating bar. Every tab has its own, so two pages
 * on screen during a swipe don't get in each other's way.
 */
class PageBar(val isTab: Boolean = false) {
  var title by mutableStateOf<String?>(null)
  var back by mutableStateOf<(() -> Unit)?>(null)
  var action by mutableStateOf<(@Composable () -> Unit)?>(null)

  /** The arrow that leaves the page: a tab has none. */
  fun leave(onBack: () -> Unit): (() -> Unit)? = if (isTab) null else onBack

  fun clear() {
    title = null
    back = null
    action = null
  }
}

val LocalPageBar = staticCompositionLocalOf { PageBar() }

/** System back leaves the page, except when it is a tab (the app's own back works there). */
@Composable
fun LeaveHandler(onBack: () -> Unit) = BackHandler(enabled = !LocalPageBar.current.isTab, onBack = onBack)

/** Back arrow of a page that draws its own title row. */
@Composable
fun PageBack(onBack: () -> Unit) {
  if (LocalPageBar.current.isTab) Spacer(Modifier.width(Ui.ScreenPadding))
  else IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) }
}

/** Title in such a row; as a tab the app's top bar already shows it. */
@Composable
fun RowScope.PageTitle(text: String, style: TextStyle = MaterialTheme.typography.titleMedium) {
  if (LocalPageBar.current.isTab) Spacer(Modifier.weight(1f))
  else Text(text, style = style, color = Jn.White, maxLines = 1, modifier = Modifier.weight(1f))
}

/** Tools that do something instead of having a page in the bar's place: a tab button starts them. */
val LAUNCH_TOOLS = setOf("gamepad", "keyboard", "pc_camera")

/** Tools with a full-screen page of their own when they are opened from More. */
val FULL_PAGES = mapOf(
  "tasks" to ExtraScreen.TASKS, "windows" to ExtraScreen.WINDOWS, "mixer" to ExtraScreen.MIXER,
  "terminal" to ExtraScreen.TERMINAL, "webcam" to ExtraScreen.PROJECTOR,
  "voice" to ExtraScreen.VOICE, "chat" to ExtraScreen.CHAT,
)

/** One page, as a tab or in the More tab's place. */
@Composable
fun PageContent(key: String, onBack: () -> Unit, isActive: Boolean, onOpenDisplay: (Int) -> Unit) {
  when (key) {
    "touchpad" -> com.pairup.app.ui.screens.TouchpadScreen()
    "screen" -> com.pairup.app.ui.screens.SecondDisplayScreen(
      onBack = onBack.takeUnless { LocalPageBar.current.isTab }, isActive = isActive, onOpenDisplay = onOpenDisplay,
    )
    "files" -> com.pairup.app.ui.screens.FileBrowserScreen(onBack = onBack, isActive = isActive)
    "slides" -> com.pairup.app.ui.screens.SlidesScreen(onBack = onBack)
    "phone_storage" -> com.pairup.app.ui.screens.PhoneStorageScreen(onBack = onBack)
    "macros" -> com.pairup.app.ui.screens.MacrosScreen(onBack = onBack)
    "tasks" -> com.pairup.app.tasks.TaskManagerScreen(onBack = onBack)
    "windows" -> com.pairup.app.tasks.WindowsScreen(onBack = onBack)
    "mixer" -> com.pairup.app.tasks.MixerScreen(onBack = onBack)
    "terminal" -> com.pairup.app.tasks.TerminalScreen(onBack = onBack)
    "webcam" -> com.pairup.app.projector.ProjectorScreen(onBack = onBack)
    "voice" -> com.pairup.app.ui.screens.VoiceScreen(onBack = onBack)
    // As a tab the pictures folder is the page, with the screenshot button in its bar.
    "screenshot" -> com.pairup.app.ui.screens.ScreenshotsGalleryScreen(onBack = onBack)
    "chat" -> com.pairup.app.chat.ChatScreen(onBack = onBack)
    else -> com.pairup.app.ui.screens.ToolCardPage(key, onBack = onBack)
  }
}

/** The floating pill bar at the bottom with a sliding active pill indicator. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TabBar(
  keys: List<String>,
  active: String?,
  modifier: Modifier = Modifier,
  pagerPosition: Float? = null,
  isSwiping: Boolean = false,
  onLongClick: (() -> Unit)? = null,
  onClick: (String) -> Unit,
) {
  val activeIndex = keys.indexOf(active)
  val targetPos = (pagerPosition ?: activeIndex.coerceAtLeast(0).toFloat())
    .coerceIn(0f, (keys.size - 1).coerceAtLeast(0).toFloat())
  val animatedPos by animateFloatAsState(
    targetValue = targetPos,
    animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
    label = "pillSlide",
  )
  val slidePos = if (isSwiping && pagerPosition != null) targetPos else animatedPos

  Box(
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 8.dp),
  ) {
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxWidth()
        .height(54.dp)
        .neuRaised(27.dp, elevation = 4.dp, color = Jn.Card)
        .border(1.dp, Jn.Border, CircleShape)
        .clip(CircleShape)
        .padding(horizontal = 5.dp, vertical = 5.dp),
    ) {
      val count = keys.size.coerceAtLeast(1)
      val slotWidth = maxWidth / count
      if (activeIndex >= 0 || pagerPosition != null) {
        Box(
          Modifier
            .width(slotWidth)
            .fillMaxHeight()
            .graphicsLayer { translationX = slidePos * slotWidth.toPx() }
            .clip(CircleShape)
            .background(Jn.Red.copy(alpha = 0.14f), CircleShape)
            .border(1.dp, Jn.Red.copy(alpha = 0.28f), CircleShape),
        )
      }
      Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        keys.forEach { key ->
          val on = key == active
          val tint by animateColorAsState(
            targetValue = if (on) Jn.Red else Jn.Muted,
            label = "tabTint",
          )
          Column(
            modifier = Modifier
              .weight(1f)
              .fillMaxHeight()
              .clip(CircleShape)
              .combinedClickable(onLongClickLabel = onLongClick?.let { "Choose the tabs" }, onLongClick = onLongClick) { onClick(key) }
              .padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
          ) {
            Icon(moreIcon(key), contentDescription = if (on) null else toolName(key), tint = tint, modifier = Modifier.size(19.dp))
            if (on) {
              BasicText(
                toolName(key),
                style = TextStyle(color = tint, fontWeight = FontWeight.SemiBold, lineHeight = 11.sp),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 10.sp, stepSize = 0.5.sp),
              )
            }
          }
        }
      }
    }
  }
}

/** Which pages are tabs, and in what order. Everything else is in More. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainTabsScreen(onBack: () -> Unit) {
  BackTo(onBack)
  val tabs by app.prefs.mainTabs.collectAsState()
  val order by app.prefs.moreOrder.collectAsState()
  val rest = order.filter { it !in tabs }
  val full = tabs.size >= Prefs.MAX_TABS
  fun change(next: List<String>) {
    ClickSound.play(ClickTone.SOFT)
    app.prefs.setMainTabs(next)
  }
  Scaffold(
    containerColor = Jn.Black,
    topBar = {
      TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Jn.Black),
        title = { Text("Main tabs", fontWeight = FontWeight.SemiBold, color = Jn.White) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) } },
        actions = { TextButton(onClick = { change(Prefs.MAIN_TABS_DEFAULT) }, enabled = tabs != Prefs.MAIN_TABS_DEFAULT) { Text("Reset") } },
      )
    },
    // The bar as it will look, where it will be.
    bottomBar = {
      TabBar(tabs + MORE_TAB, active = tabs.first(), modifier = Modifier.background(Jn.Black).navigationBarsPadding()) {}
    },
  ) { padding ->
    Column(
      Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Ui.ScreenPadding, vertical = 8.dp),
    ) {
      Part("In the bar", "${tabs.size + 1} of ${Prefs.MAX_TABS + 1}")
      ReorderableColumn(
        items = tabs,
        onMove = { from, to -> app.prefs.setMainTabs(tabs.toMutableList().apply { add(to, removeAt(from)) }) },
      ) { _, key, dragging ->
        PageRow(key, dragging) {
          IconButton(onClick = { change(tabs - key) }, enabled = tabs.size > 1) {
            Icon(Icons.Filled.Remove, "Move ${toolName(key)} to More", tint = if (tabs.size > 1) Jn.Red else Jn.Border)
          }
          Icon(Icons.Rounded.DragHandle, "Hold and drag to move", tint = if (dragging) Jn.White else Jn.Muted)
        }
      }
      PageRow(MORE_TAB, false) { Text("Always last", style = MaterialTheme.typography.bodySmall, color = Jn.Muted, modifier = Modifier.padding(end = 8.dp)) }
      Note(if (full) "The bar is full. Take one out to add another." else "Hold a row and drag it to change the order. The first tab opens with the app.", Modifier.padding(top = 6.dp))
      Spacer(Modifier.height(20.dp))
      Part("In More", "${rest.size}")
      rest.forEach { key ->
        PageRow(key, false) {
          IconButton(onClick = { change(tabs + key) }, enabled = !full) {
            Icon(Icons.Filled.Add, "Put ${toolName(key)} in the bar", tint = if (full) Jn.Border else Jn.White)
          }
        }
      }
    }
  }
}

@Composable
private fun ColumnScope.Part(title: String, count: String) {
  Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
    Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = Jn.Muted, letterSpacing = 1.5.sp, modifier = Modifier.weight(1f))
    Text(count, style = MaterialTheme.typography.labelSmall, color = Jn.Muted)
  }
}

@Composable
private fun PageRow(key: String, dragging: Boolean, end: @Composable RowScope.() -> Unit) {
  Row(
    Modifier.fillMaxWidth().background(if (dragging) Jn.Card else Color.Transparent).height(48.dp).padding(start = 4.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(moreIcon(key), null, tint = Jn.White, modifier = Modifier.size(20.dp))
    Text(Prefs.MORE_ITEM_LABELS[key] ?: "More", style = MaterialTheme.typography.bodyLarge, color = Jn.White, maxLines = 1, modifier = Modifier.weight(1f).padding(start = 14.dp))
    end()
  }
}

package com.pcremote.app.ui.screens

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Cable
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.app.data.Fuzzy
import com.pcremote.app.data.Macros
import com.pcremote.app.data.PhoneRoot
import com.pcremote.app.data.PhoneStorage
import com.pcremote.app.tasks.ExtraScreen
import com.pcremote.app.tasks.ExtraScreens
import com.pcremote.app.tasks.PcApps
import com.pcremote.app.tasks.PcIcon
import com.pcremote.app.tasks.PcWindow
import com.pcremote.app.tasks.StartApp
import com.pcremote.app.tasks.WinAction
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.SearchBar
import com.pcremote.app.ui.Tab
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.WithSearchBar
import com.pcremote.app.ui.app
import com.pcremote.app.ui.powerItemIcon
import com.pcremote.app.ui.screens.files.FileKinds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a search result leads. AppRoot carries it out. */
sealed interface Go {
  data class ToTab(val tab: Tab) : Go
  /** A tool of the More page by its key (Prefs.MORE_ITEM_LABELS), started as if tapped there. */
  data class More(val key: String) : Go
  /** Settings, scrolled to a section. */
  data class Settings(val section: String?) : Go
  data object PowerBar : Go
  data object Connection : Go
}

/** Navigation asked for from anywhere in the app. */
object AppNav {
  var searching by mutableStateOf(false)
  var go by mutableStateOf<Go?>(null)

  fun open(target: Go) {
    searching = false
    ExtraScreens.close()
    go = target
  }
}

private class Hit(val id: String, val title: String, val also: List<String> = emptyList(), val sub: String? = null, val icon: ImageVector? = null, val open: () -> Unit)

private fun features(): List<Hit> = buildList {
  fun tab(t: Tab, vararg also: String) = add(Hit("tab_${t.name}", t.title, also.toList(), "Tab", t.icon) { AppNav.open(Go.ToTab(t)) })
  tab(Tab.TOUCHPAD, "mouse", "air mouse", "scroll", "pointer")
  tab(Tab.KEYBOARD, "keys", "shortcuts", "type", "function keys")
  tab(Tab.SCREEN, "screen view", "second display", "monitor", "remote desktop", "gamepad overlay", "draw on screen")
  tab(Tab.FILES, "PC files", "download", "upload", "explorer", "drives", "send file")
  tab(Tab.MORE, "tools")
  val also = mapOf(
    "screenshot" to listOf("capture", "screen shot", "picture of the screen"),
    "pc_camera" to listOf("photo", "laptop camera"),
    "gamepad" to listOf("controller", "xbox", "joystick", "games", "tilt steering"),
    "slides" to listOf("presentation", "powerpoint", "pointer"),
    "media" to listOf("music", "play pause", "next track", "volume", "now playing"),
    "phone_storage" to listOf("downloads", "saved files", "pictures", "phone files"),
    "speaker" to listOf("sound", "audio", "PC sound on phone"),
    "clipboard" to listOf("copy", "paste", "clipboard history"),
    "macros" to listOf("automation", "shortcut", "sequence"),
    "tasks" to listOf("processes", "end task", "CPU", "RAM", "memory"),
    "windows" to listOf("open windows", "start menu", "programs", "launch app"),
    "mixer" to listOf("volume", "app volume", "mute", "sound output", "headphones"),
    "terminal" to listOf("PowerShell", "command prompt", "cmd", "console", "shell"),
    "webcam" to listOf("phone camera", "cast", "show phone screen", "projector"),
    "notifications" to listOf("phone notifications", "alerts"),
    "voice" to listOf("microphone", "mic", "listen", "speak", "talk", "intercom", "hear"),
  )
  com.pcremote.app.data.Prefs.MORE_ITEM_LABELS.forEach { (key, label) ->
    add(Hit("more_$key", label, also[key].orEmpty(), "More", moreIcon(key)) { AppNav.open(Go.More(key)) })
  }
  com.pcremote.app.data.Prefs.POWER_ITEM_LABELS.forEach { (key, label) ->
    val names = mapOf("shutdown" to listOf("turn off", "power off"), "restart" to listOf("reboot"), "lock" to listOf("lock PC", "unlock"), "screen_off" to listOf("display off", "monitor off"), "sign_out" to listOf("log out"))
    add(Hit("power_$key", label, names[key].orEmpty() + "power", "Power bar", powerItemIcon(key)) { AppNav.open(Go.PowerBar) })
  }
  add(Hit("link", "Connection", listOf("switch PC", "disconnect", "connect", "wake PC", "add a PC", "address", "pair"), "Status and saved PCs", Icons.Filled.Cable) { AppNav.open(Go.Connection) })
}

/** Titles as in SettingsScreen, with the section they are in. */
private fun settingsHits(): List<Hit> = listOf(
  Triple("Pointer speed", S_TOUCH, listOf("mouse speed", "sensitivity")),
  Triple("Scroll speed", S_TOUCH, emptyList()),
  Triple("Pointer acceleration", S_TOUCH, listOf("mouse acceleration")),
  Triple("Reverse scroll direction", S_TOUCH, listOf("natural scrolling")),
  Triple("Tap to click", S_TOUCH, emptyList()),
  Triple("Tilt to steer", S_TOUCH, listOf("gamepad", "steering wheel")),
  Triple("Game rumble", S_TOUCH, listOf("vibration", "gamepad")),
  Triple("Color theme", S_APP, listOf("dark mode", "light mode", "colour", "appearance")),
  Triple("Vibrate on press", S_APP, listOf("haptics", "vibration")),
  Triple("Keep screen on", S_APP, listOf("display timeout", "awake")),
  Triple("App lock", S_SECURITY, listOf("fingerprint", "lock the app", "security", "password")),
  Triple("Arrange power buttons", S_POWER, listOf("power bar", "hide")),
  Triple("Paired PC", S_PC, listOf("forget PC", "switch PC", "unpair")),
  Triple("Internet relay", S_RELAY, listOf("internet", "remote access", "relay URL", "away from home")),
  Triple("How to use", S_HELP, listOf("help", "gestures", "tips", "manual")),
  Triple("Check for updates", S_HELP, listOf("version", "update", "about")),
).map { (title, section, also) -> Hit("set_$title", title, also, "Settings, $section", Icons.Filled.Settings) { AppNav.open(Go.Settings(section)) } }

/** Hits that match, best first; literal matches before similar ones. */
private fun <T> ranked(all: List<T>, query: String, title: (T) -> String, also: (T) -> List<String> = { emptyList() }): List<T> =
  all.mapNotNull { x -> Fuzzy.score(query, title(x), also(x))?.let { x to it } }.sortedBy { it.second }.map { it.first }

/**
 * One search for everything: first what the app can do, then its settings and macros, then the
 * PC's open windows and apps, then files saved on the phone. Picking a result goes straight there.
 */
@Composable
fun SearchScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val keyboard = LocalSoftwareKeyboardController.current
  val focus = remember { FocusRequester() }
  var query by rememberSaveable { mutableStateOf("") }
  val source = remember { PcApps(context, scope) }
  DisposableEffect(source) { onDispose { source.close() } }
  var apps by remember { mutableStateOf<List<StartApp>>(emptyList()) }
  var windows by remember { mutableStateOf<List<PcWindow>>(emptyList()) }
  var files by remember { mutableStateOf(emptyList<Hit>()) }
  val macros by remember { Macros.flow(context) }.collectAsState()
  val features = remember { features() }
  val settings = remember { settingsHits() }
  val online = app.conn.state.collectAsState().value is com.pcremote.app.net.LinkState.Online
  BackHandler(onBack = onBack)

  LaunchedEffect(Unit) { delay(50); runCatching { focus.requestFocus() }; keyboard?.show() }
  // The PC's part arrives when it arrives; the app's own results never wait for it.
  LaunchedEffect(online) {
    if (!online) return@LaunchedEffect
    runCatching { withContext(Dispatchers.IO) { source.list() } }.onSuccess { apps = it }
    runCatching { withContext(Dispatchers.IO) { source.openWindows() } }.onSuccess { windows = it }
  }
  LaunchedEffect(Unit) {
    files = withContext(Dispatchers.IO) {
      PhoneRoot.entries.flatMap { root ->
        runCatching { PhoneStorage.list(context, root) }.getOrDefault(emptyList()).map { f ->
          Hit("file_${f.uri}", f.name, sub = "Phone, ${root.subtitle} · ${FileKinds.formatSize(f.sizeBytes)}", icon = FileKinds.icon(f.name, f.sizeBytes)) { view(context, f.uri, f.mime, f.name) }
        }
      }
    }
  }

  fun onPc(name: String, block: () -> Boolean) {
    keyboard?.hide()
    scope.launch {
      val ok = runCatching { withContext(Dispatchers.IO) { block() } }.getOrDefault(false)
      Toast.makeText(context, if (ok) "Opened $name on the PC" else "Couldn't open $name", Toast.LENGTH_SHORT).show()
    }
  }

  val q = query.trim()
  val groups: List<Pair<String, List<Any>>> = remember(q, apps, windows, files, macros) {
    val macroHits = macros.map { m -> Hit("macro_${m.id}", m.name, listOf("macro"), "Macro", Icons.AutoMirrored.Filled.PlaylistPlay) { AppNav.open(Go.More("macros")) } }
    if (q.isEmpty()) listOf("In the app" to features)
    else listOf(
      "In the app" to ranked(features, q, { it.title }, { it.also }),
      "Settings" to ranked(settings, q, { it.title }, { it.also }),
      "Macros" to ranked(macroHits, q, { it.title }).take(10),
      "Open windows on the PC" to ranked(windows, q, { it.title }, { listOf(it.app) }).take(8),
      "Apps on the PC" to ranked(apps, q, { it.name }).take(30),
      "Files on the phone" to ranked(files, q, { it.title }).take(20),
    ).filter { it.second.isNotEmpty() }
  }
  fun open(x: Any) = when (x) {
    is Hit -> { keyboard?.hide(); x.open() }
    is StartApp -> onPc(x.name) { source.open(x) }
    is PcWindow -> onPc(x.title.take(40)) { source.act(x.id, WinAction.FOCUS) }
    else -> {}
  }

  val list = rememberLazyListState()
  LaunchedEffect(q) { list.scrollToItem(0) }
  // safeDrawing includes the keyboard, so the bar at the bottom sits right above it.
  WithSearchBar(
    Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding(),
    bar = {
      Row(Modifier.padding(start = 4.dp, end = Ui.ScreenPadding, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) }
        SearchBar(query, { query = it }, "Search everything", field = Modifier.focusRequester(focus), onGo = { groups.firstOrNull()?.second?.firstOrNull()?.takeIf { q.isNotEmpty() }?.let(::open) })
      }
    },
  ) { m ->
    if (groups.isEmpty()) Box(m, contentAlignment = Alignment.Center) {
      Text(if (online) "Nothing matches \"$q\"" else "Nothing matches \"$q\". Connect to the PC to search its apps too.", color = Jn.Muted, modifier = Modifier.padding(32.dp))
    } else LazyColumn(m, list, contentPadding = PaddingValues(vertical = 8.dp)) {
      groups.forEach { (title, hits) ->
        item(key = "head_$title") {
          Text(title, color = Jn.Red, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = Ui.ScreenPadding, top = 12.dp, bottom = 4.dp))
        }
        items(hits, key = { x -> when (x) { is Hit -> x.id; is StartApp -> "app_${x.id}"; is PcWindow -> "win_${x.id}"; else -> x.hashCode() } }) { x ->
          Row(Modifier.fillMaxWidth().clickable { open(x) }.padding(horizontal = Ui.ScreenPadding, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            when (x) {
              is Hit -> {
                x.icon?.let { Icon(it, null, tint = Jn.White, modifier = Modifier.size(24.dp)) }
                Words(x.title, x.sub)
              }
              is StartApp -> { PcIcon(source, x.id, x.name, 26); Words(x.name, null) }
              is PcWindow -> { PcIcon(source, x.id, x.app.ifBlank { x.title }, 26); Words(x.title, x.app.ifBlank { null }) }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun Words(title: String, sub: String?) = Column(Modifier.padding(start = 14.dp)) {
  Text(title, color = Jn.White, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
  if (sub != null) Text(sub, color = Jn.Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

private fun view(context: Context, uri: android.net.Uri, mime: String, name: String) {
  val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  runCatching { context.startActivity(Intent.createChooser(i, name)) }
    .onFailure { Toast.makeText(context, "No app to open $name", Toast.LENGTH_SHORT).show() }
}

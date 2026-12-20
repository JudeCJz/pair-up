package com.pcremote.app.ui.screens

import android.content.pm.ActivityInfo
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardBackspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.pcremote.app.data.Vk
import com.pcremote.app.net.Connection
import com.pcremote.app.net.LinkState
import com.pcremote.app.ui.HoldButton
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.KeyButton
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import com.pcremote.app.ui.neuPressed
import com.pcremote.app.ui.neuRaised
import kotlinx.coroutines.delay

private enum class Mod { OFF, ONCE, LOCKED }

/** An unassigned key code: tapped before releasing an unused Win/Alt so Windows doesn't open Start or the menu bar. */
private const val VK_NONE = 0xE8

/** Second tap within this time locks a modifier. */
private const val DOUBLE_TAP_MS = 350L

/** Auto-repeat like a real keyboard: first repeat after 450 ms, then every 55 ms. */
private const val REPEAT_DELAY_MS = 450L
private const val REPEAT_EVERY_MS = 55L

/** The main keyboard grid is 15 units wide; every row adds up to 15. */
private const val GRID_UNITS = 15

/**
 * Ctrl/Alt/Shift/Win like Shift on a phone keyboard:
 * tap = applies to the next key, tap again = off, double-tap = stays held until tapped again.
 */
private class Modifiers(private val conn: Connection) {
  val state = mutableStateMapOf<Int, Mod>().apply { Vk.modifiers.forEach { put(it, Mod.OFF) } }
  private val used = HashMap<Int, Boolean>()
  private val lastTap = HashMap<Int, Long>()

  fun tap(vk: Int) {
    val now = SystemClock.uptimeMillis()
    when (state[vk]) {
      Mod.OFF -> {
        state[vk] = Mod.ONCE
        used[vk] = false
        conn.keyDown(vk)
      }
      Mod.ONCE -> if (now - (lastTap[vk] ?: 0) < DOUBLE_TAP_MS) state[vk] = Mod.LOCKED else release(vk)
      else -> release(vk)
    }
    lastTap[vk] = now
  }

  private fun release(vk: Int) {
    if (used[vk] != true && (vk == Vk.WIN || vk == Vk.ALT)) conn.tap(VK_NONE)
    state[vk] = Mod.OFF
    conn.keyUp(vk)
  }

  /** Call after any key: one-shot modifiers are released, locked ones stay. */
  fun afterKey() {
    state.filterValues { it != Mod.OFF }.keys.forEach { used[it] = true }
    state.filterValues { it == Mod.ONCE }.keys.forEach { release(it) }
  }

  fun releaseAll() {
    state.filterValues { it != Mod.OFF }.keys.forEach { release(it) }
  }
}

/**
 * Caps Lock as this app last set it. The phone can't read the PC's real Caps Lock, so this is
 * best effort; it lives outside the screen so it survives switching tabs.
 */
private object CapsMemory {
  val on = mutableStateOf(false)
}

/** All key state of the on-screen keyboard. Every key that went down is tracked until it goes up. */
private class KeyboardModel(private val conn: Connection) {
  val mods = Modifiers(conn)
  var caps by CapsMemory.on
    private set

  private val held = LinkedHashSet<Int>()

  val shift get() = (mods.state[Vk.SHIFT] ?: Mod.OFF) != Mod.OFF

  fun down(vk: Int) {
    held.add(vk)
    conn.keyDown(vk)
  }

  /** Typematic repeat: Windows repeats a held key by sending key down again. */
  fun repeat(vk: Int) {
    if (vk in held) conn.keyDown(vk)
  }

  fun up(vk: Int) {
    if (!held.remove(vk)) return // already released (releaseAll), nothing to do
    conn.keyUp(vk)
    mods.afterKey()
  }

  fun capsDown() {
    held.add(Vk.CAPS)
    conn.keyDown(Vk.CAPS)
    caps = !caps
  }

  fun capsUp() {
    if (held.remove(Vk.CAPS)) conn.keyUp(Vk.CAPS)
  }

  /** Shortcut buttons carry their own Ctrl/Win/Alt, so any sticky modifier is let go first. */
  fun shortcut(keys: List<Int>) {
    mods.releaseAll()
    conn.combo(keys)
  }

  /** Never leave anything held on the PC. */
  fun releaseAll() {
    held.toList().forEach { conn.keyUp(it) }
    held.clear()
    mods.releaseAll()
  }
}

// ---- key definitions ----

private enum class Kind { KEY, MOD, CAPS }

private data class KeyDef(
  val vk: Int = 0,
  val w: Float = 1f,
  val label: String = "",
  val shifted: String? = null,
  val icon: ImageVector? = null,
  val desc: String? = null,
  val kind: Kind = Kind.KEY,
  val repeat: Boolean = false,
  val letter: Boolean = false,
  val muted: Boolean = false,
)

private fun letter(c: Char) = KeyDef(Vk.letter(c), label = c.toString(), letter = true, repeat = true)

private fun sym(vk: Int, normal: String, shifted: String, desc: String, w: Float = 1f) =
  KeyDef(vk, w, normal, shifted = shifted, desc = desc, repeat = true)

private fun word(vk: Int, label: String, w: Float = 1f, desc: String? = null, repeat: Boolean = false, muted: Boolean = false) =
  KeyDef(vk, w, label, desc = desc, repeat = repeat, muted = muted)

private fun iconKey(vk: Int, icon: ImageVector, desc: String, w: Float = 1f, repeat: Boolean = false, muted: Boolean = false) =
  KeyDef(vk, w, icon = icon, desc = desc, repeat = repeat, muted = muted)

private fun mod(vk: Int, label: String, w: Float = 1f, desc: String = label) =
  KeyDef(vk, w, label, desc = desc, kind = Kind.MOD, muted = true)

private val capsKey = KeyDef(Vk.CAPS, 1.75f, "Caps", desc = "Caps Lock", kind = Kind.CAPS, muted = true)

private val mainRows: List<List<KeyDef>> = listOf(
  listOf(sym(Vk.BACKTICK, "`", "~", "Backtick")) +
    "1234567890".zip("!@#$%^&*()").map { (n, s) -> sym(Vk.letter(n), n.toString(), s.toString(), n.toString()) } +
    listOf(
      sym(Vk.MINUS, "-", "_", "Minus"),
      sym(Vk.PLUS, "=", "+", "Equals"),
      iconKey(Vk.BACK, Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace", 2f, repeat = true),
    ),
  listOf(word(Vk.TAB, "Tab", 1.5f, muted = true)) +
    "QWERTYUIOP".map(::letter) +
    listOf(
      sym(Vk.LBRACKET, "[", "{", "Left bracket"),
      sym(Vk.RBRACKET, "]", "}", "Right bracket"),
      sym(Vk.BACKSLASH, "\\", "|", "Backslash", 1.5f),
    ),
  listOf(capsKey) +
    "ASDFGHJKL".map(::letter) +
    listOf(
      sym(Vk.SEMICOLON, ";", ":", "Semicolon"),
      sym(Vk.QUOTE, "'", "\"", "Apostrophe"),
      iconKey(Vk.ENTER, Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", 2.25f),
    ),
  listOf(mod(Vk.SHIFT, "Shift", 1.75f)) +
    "ZXCVBNM".map(::letter) +
    listOf(
      sym(Vk.COMMA, ",", "<", "Comma"),
      sym(Vk.PERIOD, ".", ">", "Period"),
      sym(Vk.SLASH, "/", "?", "Slash"),
      mod(Vk.SHIFT, "Shift", 1.25f, "Right Shift"),
      iconKey(Vk.UP, Icons.Filled.KeyboardArrowUp, "Up arrow", repeat = true),
      word(Vk.DELETE, "Del", 1f, desc = "Delete", repeat = true, muted = true),
    ),
  listOf(
    word(Vk.ESC, "Esc", 1f, desc = "Escape", muted = true),
    mod(Vk.CTRL, "Ctrl", 1.25f),
    mod(Vk.WIN, "Win", 1.25f, "Windows key"),
    mod(Vk.ALT, "Alt", 1.25f),
    iconKey(Vk.SPACE, Icons.Filled.SpaceBar, "Space", 5f, repeat = true, muted = true),
    mod(Vk.ALT, "Alt", 1.25f, "Right Alt"),
    mod(Vk.CTRL, "Ctrl", 1f, "Right Ctrl"),
    iconKey(Vk.LEFT, Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Left arrow", repeat = true),
    iconKey(Vk.DOWN, Icons.Filled.KeyboardArrowDown, "Down arrow", repeat = true),
    iconKey(Vk.RIGHT, Icons.AutoMirrored.Filled.KeyboardArrowRight, "Right arrow", repeat = true),
  ),
)

// ---- sizes ----

private class Metrics(val rowH: Dp, val gap: Dp, unit: Dp, toSp: (Dp) -> TextUnit, val font: FontFamily) {
  val keyW = unit - gap
  val keyH = rowH - gap
  private val base = minOf(keyW * 0.72f, keyH * 0.42f).coerceIn(12.dp, 22.dp)
  val letter = toSp(base)
  val symbol = toSp(base * 0.86f)
  val small = toSp((base * 0.58f).coerceIn(8.dp, 13.dp))
  val wordMax = toSp((base * 0.74f).coerceIn(9.dp, 15.dp))
  val wordMin = toSp(7.dp)
  val icon = minOf(keyW * 0.85f, keyH * 0.48f).coerceIn(14.dp, 26.dp)
  val radius = (minOf(keyW, keyH) * 0.24f).coerceIn(5.dp, 11.dp)
}

@Composable
private fun rememberMetrics(rowH: Dp, gap: Dp, unit: Dp): Metrics {
  val density = LocalDensity.current
  val font = MaterialTheme.typography.labelLarge.fontFamily ?: FontFamily.Monospace
  return remember(rowH, gap, unit, density, font) { Metrics(rowH, gap, unit, { with(density) { it.toSp() } }, font) }
}

// ---- screen ----

@Composable
fun KeyboardScreen() {
  val conn = app.conn
  val kb = remember { KeyboardModel(conn) }
  val state by conn.state.collectAsState()
  var tab by rememberSaveable { mutableIntStateOf(0) } // 0 = Keys, 1 = Function keys
  var wideLandscape by rememberSaveable { mutableStateOf(false) }
  val activity = LocalActivity.current

  DisposableEffect(wideLandscape) {
    val old = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    if (wideLandscape) {
      activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    onDispose {
      if (wideLandscape) activity?.requestedOrientation = old
    }
  }

  // Never leave a key or Ctrl/Alt/Shift/Win held: on leaving the tab, the app, or losing the PC.
  DisposableEffect(Unit) { onDispose { kb.releaseAll() } }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { kb.releaseAll() }
  LaunchedEffect(state is LinkState.Online) { if (state !is LinkState.Online) kb.releaseAll() }

  Column(
    Modifier
      .fillMaxSize()
      .background(Jn.Black),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = Ui.ScreenPadding, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      KeyboardTabBar(
        selected = tab,
        onSelect = { tab = it },
        modifier = Modifier.weight(1f),
      )
      Box(
        modifier = Modifier
          .size(40.dp)
          .then(if (wideLandscape) Modifier.neuPressed(10.dp, Jn.Red) else Modifier.neuRaised(10.dp, elevation = 3.dp))
          .clip(RoundedCornerShape(10.dp))
          .clickable { wideLandscape = !wideLandscape },
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          Icons.Filled.ScreenRotation,
          contentDescription = if (wideLandscape) "Exit landscape keyboard" else "Landscape QWERTY keyboard",
          tint = if (wideLandscape) Jn.White else Jn.Muted,
          modifier = Modifier.size(18.dp),
        )
      }
    }

    AnimatedContent(
      targetState = tab,
      modifier = Modifier.weight(1f).fillMaxWidth(),
      transitionSpec = {
        val dir = if (targetState > initialState) 1 else -1
        (fadeIn(spring(stiffness = Spring.StiffnessMedium)) + slideInHorizontally { dir * it / 6 })
          .togetherWith(fadeOut(spring(stiffness = Spring.StiffnessHigh)) + slideOutHorizontally { -dir * it / 6 })
      },
      label = "kb-tab",
    ) { current ->
      if (current == 0) {
        KeysTab(kb, Modifier.fillMaxSize())
      } else {
        FunctionKeysTab(kb, Modifier.fillMaxSize())
      }
    }
  }
}

@Composable
private fun KeyboardTabBar(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
  val shape = RoundedCornerShape(12.dp)
  val itemShape = RoundedCornerShape(9.dp)
  Row(
    modifier = modifier
      .neuPressed(12.dp)
      .clip(shape)
      .padding(4.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    listOf("Keys", "Function keys").forEachIndexed { idx, title ->
      val active = selected == idx
      Box(
        modifier = Modifier
          .weight(1f)
          .then(if (active) Modifier.neuRaised(9.dp, elevation = 3.dp, color = Jn.Red) else Modifier)
          .clip(itemShape)
          .clickable { onSelect(idx) }
          .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = title,
          style = MaterialTheme.typography.labelLarge,
          fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
          color = if (active) Jn.White else Jn.Muted,
        )
      }
    }
  }
}

@Composable
private fun KeysTab(kb: KeyboardModel, modifier: Modifier = Modifier) {
  BoxWithConstraints(modifier) {
    val padH = 6.dp
    val padV = 6.dp
    val gap = if (maxWidth > maxHeight) 5.dp else 4.dp
    val kbW = (maxWidth - padH * 2).coerceAtLeast(100.dp)
    val kbH = (maxHeight - padV * 2).coerceAtLeast(150.dp)
    val unit = kbW / GRID_UNITS
    val rowH = kbH / mainRows.size
    val m = rememberMetrics(rowH, gap, unit)
    Box(Modifier.fillMaxSize().padding(horizontal = padH, vertical = padV)) {
      KeyboardGrid(kb, m, Modifier.fillMaxSize())
    }
  }
}

@Composable
private fun KeyboardGrid(kb: KeyboardModel, m: Metrics, modifier: Modifier) {
  // A PC keyboard is left-to-right in every language; arrows must not swap in RTL locales.
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(modifier) {
      mainRows.forEachIndexed { r, row ->
        Row(Modifier.fillMaxWidth().weight(1f)) {
          row.forEachIndexed { i, k ->
            key(r, i) {
              Box(Modifier.weight(k.w).fillMaxHeight().padding(m.gap / 2)) {
                KeyCap(k, kb, m, Modifier.fillMaxSize())
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun FunctionKeysTab(kb: KeyboardModel, modifier: Modifier = Modifier) {
  val m = rememberMetrics(rowH = 54.dp, gap = 6.dp, unit = 76.dp)
  val fnGrid: List<List<KeyDef>> = remember {
    (1..12).map { word(Vk.f(it), "F$it", desc = "F$it") }.chunked(4)
  }
  val navGrid: List<List<KeyDef>> = remember {
    listOf(
      listOf(
        word(Vk.ESC, "Esc", desc = "Escape", muted = true),
        word(Vk.INSERT, "Ins", desc = "Insert"),
        word(Vk.HOME, "Home", desc = "Home"),
        word(Vk.PGUP, "PgUp", desc = "Page Up", repeat = true),
      ),
      listOf(
        word(Vk.PRTSC, "PrtSc", desc = "Print Screen"),
        word(Vk.DELETE, "Del", desc = "Delete", repeat = true),
        word(Vk.END, "End", desc = "End"),
        word(Vk.PGDN, "PgDn", desc = "Page Down", repeat = true),
      ),
      listOf(
        word(Vk.SCROLL, "ScrLk", desc = "Scroll Lock", muted = true),
        word(Vk.PAUSE, "Pause", desc = "Pause", muted = true),
        word(Vk.MENU, "Menu", desc = "Menu key", muted = true),
        word(Vk.TAB, "Tab", desc = "Tab", muted = true),
      ),
    )
  }
  val mediaGrid: List<List<KeyDef>> = remember {
    listOf(
      listOf(
        iconKey(Vk.PREV_TRACK, Icons.Filled.SkipPrevious, "Previous track"),
        iconKey(Vk.PLAY_PAUSE, Icons.Filled.PlayArrow, "Play or pause"),
        iconKey(Vk.NEXT_TRACK, Icons.Filled.SkipNext, "Next track"),
      ),
      listOf(
        iconKey(Vk.VOL_MUTE, Icons.AutoMirrored.Filled.VolumeOff, "Mute"),
        iconKey(Vk.VOL_DOWN, Icons.AutoMirrored.Filled.VolumeDown, "Volume down", repeat = true),
        iconKey(Vk.VOL_UP, Icons.AutoMirrored.Filled.VolumeUp, "Volume up", repeat = true),
      ),
    )
  }
  val modRow = remember {
    listOf(
      mod(Vk.CTRL, "Ctrl"),
      mod(Vk.SHIFT, "Shift"),
      mod(Vk.ALT, "Alt"),
      mod(Vk.WIN, "Win", desc = "Windows key"),
    )
  }

  Column(
    modifier = modifier
      .verticalScroll(rememberScrollState())
      .padding(horizontal = Ui.ScreenPadding, vertical = 4.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    SectionLabel("Modifiers (tap once or double-tap to hold)")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      modRow.forEach { k ->
        KeyCap(k, kb, m, Modifier.weight(1f).height(44.dp))
      }
    }

    SectionLabel("Function keys")
    KeyRows(fnGrid, kb, m, keyHeight = 48.dp)

    SectionLabel("Navigation & system")
    KeyRows(navGrid, kb, m, keyHeight = 46.dp)

    SectionLabel("Media & volume")
    KeyRows(mediaGrid, kb, m, keyHeight = 48.dp)

    shortcutGroups.forEach { (title, list) ->
      SectionLabel(title)
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        list.chunked(3).forEach { row ->
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { s ->
              KeyButton(
                label = s.label,
                onTap = { kb.shortcut(s.keys) },
                modifier = Modifier.weight(1f),
                height = 44,
                description = "${s.label}, ${Vk.comboName(s.keys)}",
              )
            }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
          }
        }
      }
    }

    Spacer(Modifier.height(12.dp))
  }
}

@Composable
private fun SectionLabel(text: String) {
  Text(
    text = text.uppercase(),
    style = MaterialTheme.typography.labelSmall,
    color = Jn.Muted,
    letterSpacing = 1.5.sp,
  )
}

@Composable
private fun KeyRows(rows: List<List<KeyDef>>, kb: KeyboardModel, m: Metrics, keyHeight: Dp) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    rows.forEach { row ->
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        row.forEach { k ->
          KeyCap(k, kb, m, Modifier.weight(1f).height(keyHeight))
        }
      }
    }
  }
}

private fun describe(k: KeyDef, st: Mod, caps: Boolean): String {
  val base = k.desc ?: k.label
  return when (k.kind) {
    Kind.MOD -> when (st) {
      Mod.OFF -> base
      Mod.ONCE -> "$base, on for the next key"
      Mod.LOCKED -> "$base, held"
    }
    Kind.CAPS -> if (caps) "$base, on" else "$base, off"
    Kind.KEY -> if (k.shifted != null && k.desc != k.label) "$base, ${k.label} or ${k.shifted}" else base
  }
}

private val DotOff = Color(0xFF3A3A3A)

@Composable
private fun KeyCap(k: KeyDef, kb: KeyboardModel, m: Metrics, modifier: Modifier) {
  var held by remember { mutableStateOf(false) }
  if (k.repeat) {
    LaunchedEffect(held) {
      if (held) {
        delay(REPEAT_DELAY_MS)
        while (true) {
          kb.repeat(k.vk)
          delay(REPEAT_EVERY_MS)
        }
      }
    }
  }
  val st = when (k.kind) {
    Kind.MOD -> kb.mods.state[k.vk] ?: Mod.OFF
    Kind.CAPS -> if (kb.caps) Mod.ONCE else Mod.OFF
    else -> Mod.OFF
  }
  val shape = RoundedCornerShape(m.radius)
  HoldButton(
    onDown = {
      when (k.kind) {
        Kind.KEY -> {
          kb.down(k.vk)
          held = true
        }
        Kind.MOD -> kb.mods.tap(k.vk)
        Kind.CAPS -> kb.capsDown()
      }
    },
    // Always called after onDown (also when the finger slides off or the key leaves the screen).
    onUp = {
      when (k.kind) {
        Kind.KEY -> {
          held = false
          kb.up(k.vk)
        }
        Kind.CAPS -> kb.capsUp()
        else -> {}
      }
    },
    modifier = modifier,
    description = describe(k, st, kb.caps),
    shape = shape,
    color = if (st == Mod.LOCKED) Jn.Red else Jn.Card,
    pressedColor = if (st == Mod.LOCKED) Jn.Red.copy(alpha = 0.75f) else Jn.Red,
  ) { pressed ->
    val lit = pressed || st == Mod.LOCKED
    val ink = when {
      lit -> Jn.White
      st == Mod.ONCE -> Jn.Red
      k.muted -> Jn.Muted
      else -> Jn.White
    }
    val secondary = if (lit) Jn.White.copy(alpha = 0.7f) else Jn.Muted
    Box(
      Modifier
        .fillMaxSize()
        .then(if (st == Mod.ONCE && !pressed) Modifier.border(1.5.dp, Jn.Red, shape) else Modifier),
      contentAlignment = Alignment.Center,
    ) {
      when {
        k.icon != null -> Icon(k.icon, contentDescription = null, tint = ink, modifier = Modifier.size(m.icon))
        k.letter -> {
          val upper = kb.shift != kb.caps
          Text(
            if (upper) k.label.uppercase() else k.label.lowercase(),
            color = ink,
            fontSize = m.letter,
            lineHeight = m.letter,
            fontFamily = m.font,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
          )
        }
        k.shifted != null -> {
          // Both legends like a real key cap; the one Shift would type now is white.
          val sh = kb.shift
          Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(k.shifted, color = if (sh) ink else secondary, fontSize = m.small, lineHeight = m.small, fontFamily = m.font, maxLines = 1, softWrap = false)
            Text(k.label, color = if (sh) secondary else ink, fontSize = m.symbol, lineHeight = m.symbol, fontFamily = m.font, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
          }
        }
        else -> BasicText(
          k.label,
          modifier = Modifier.padding(horizontal = 2.dp),
          style = TextStyle(color = ink, fontFamily = m.font, fontWeight = FontWeight.Medium),
          maxLines = 1,
          softWrap = false,
          autoSize = TextAutoSize.StepBased(minFontSize = m.wordMin, maxFontSize = m.wordMax, stepSize = 0.5.sp),
        )
      }
      // Held modifier: a short bar under the legend. Caps Lock: a status dot, red when on.
      if (st == Mod.LOCKED && k.kind != Kind.CAPS) {
        Box(
          Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(width = 10.dp, height = 2.dp)
            .background(Jn.White, RoundedCornerShape(1.dp)),
        )
      }
      if (k.kind == Kind.CAPS) {
        Box(
          Modifier.align(Alignment.TopEnd).padding(4.dp).size(4.dp)
            .background(if (lit) Jn.White else if (kb.caps) Jn.Red else DotOff, CircleShape),
        )
      }
    }
  }
}

// ---- shortcuts ----

private data class Shortcut(val label: String, val keys: List<Int>)

private fun sc(label: String, vararg keys: Int) = Shortcut(label, keys.toList())

private val shortcutGroups = listOf(
  "Editing" to listOf(
    sc("Copy", Vk.CTRL, Vk.letter('C')), sc("Paste", Vk.CTRL, Vk.letter('V')), sc("Cut", Vk.CTRL, Vk.letter('X')),
    sc("Undo", Vk.CTRL, Vk.letter('Z')), sc("Redo", Vk.CTRL, Vk.letter('Y')), sc("Select all", Vk.CTRL, Vk.letter('A')),
    sc("Save", Vk.CTRL, Vk.letter('S')), sc("Find", Vk.CTRL, Vk.letter('F')), sc("Print", Vk.CTRL, Vk.letter('P')),
  ),
  "Windows" to listOf(
    sc("Last app", Vk.ALT, Vk.TAB), sc("All windows", Vk.WIN, Vk.TAB), sc("Desktop", Vk.WIN, Vk.letter('D')),
    sc("Close window", Vk.ALT, Vk.f(4)), sc("Maximize", Vk.WIN, Vk.UP), sc("Minimize", Vk.WIN, Vk.DOWN),
    sc("Snap left", Vk.WIN, Vk.LEFT), sc("Snap right", Vk.WIN, Vk.RIGHT), sc("Start menu", Vk.WIN),
  ),
  "System" to listOf(
    sc("Screenshot", Vk.WIN, Vk.SHIFT, Vk.letter('S')), sc("Task Manager", Vk.CTRL, Vk.SHIFT, Vk.ESC),
    sc("File Explorer", Vk.WIN, Vk.letter('E')),
    sc("Settings", Vk.WIN, Vk.letter('I')), sc("Run", Vk.WIN, Vk.letter('R')), sc("Search", Vk.WIN, Vk.letter('S')),
    sc("Clipboard", Vk.WIN, Vk.letter('V')), sc("Emoji", Vk.WIN, Vk.PERIOD), sc("Display mode", Vk.WIN, Vk.letter('P')),
  ),
)

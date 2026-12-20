package com.pcremote.app.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.coerceIn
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
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.app
import kotlinx.coroutines.delay

private enum class Mod { OFF, ONCE, LOCKED }

/** An unassigned key code: tapped before releasing an unused Win/Alt so Windows doesn't open Start or the menu bar. */
private const val VK_NONE = 0xE8

/** Second tap within this time locks a modifier (or the Fn layer). */
private const val DOUBLE_TAP_MS = 350L

/** Auto-repeat like a real keyboard: first repeat after 450 ms, then every 55 ms. */
private const val REPEAT_DELAY_MS = 450L
private const val REPEAT_EVERY_MS = 55L

/** The keyboard grid is 15 units wide (a standard PC main block); every row adds up to 15. */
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

  /** Fn layer, same convention as the modifiers: tap = one key, double-tap = stays. */
  var fn by mutableStateOf(Mod.OFF)
    private set
  private var fnLastTap = 0L

  var caps by CapsMemory.on
    private set

  private val held = LinkedHashSet<Int>()

  val shift get() = (mods.state[Vk.SHIFT] ?: Mod.OFF) != Mod.OFF

  fun tapFn() {
    val now = SystemClock.uptimeMillis()
    fn = when (fn) {
      Mod.OFF -> Mod.ONCE
      Mod.ONCE -> if (now - fnLastTap < DOUBLE_TAP_MS) Mod.LOCKED else Mod.OFF
      Mod.LOCKED -> Mod.OFF
    }
    fnLastTap = now
  }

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
    if (fn == Mod.ONCE) fn = Mod.OFF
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

// ---- layout ----

private enum class Kind { KEY, MOD, CAPS, FN, GAP }

/**
 * One key cap. [w] is its width in grid units. [shifted] is the small secondary legend.
 * [muted] keys (modifiers, Tab, Esc...) draw their legend in the grey ink.
 */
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

private fun mod(vk: Int, label: String, w: Float, desc: String = label) =
  KeyDef(vk, w, label, desc = desc, kind = Kind.MOD, muted = true)

private fun gap(w: Float) = KeyDef(w = w, kind = Kind.GAP)

private val capsKey = KeyDef(Vk.CAPS, 1.75f, "Caps", desc = "Caps Lock", kind = Kind.CAPS, muted = true)
private val fnKey = KeyDef(0, 1f, "Fn", desc = "Fn layer: function and navigation keys", kind = Kind.FN, muted = true)

private val upKey = iconKey(Vk.UP, Icons.Filled.KeyboardArrowUp, "Up arrow", repeat = true)

/** Shared by both layers: Esc Ctrl Win Alt Space Alt Ctrl, then the arrows under Up. */
private val bottomRow = listOf(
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
)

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
      upKey,
      fnKey,
    ),
  bottomRow,
)

/** Function / navigation / media layer. Shift and the bottom row stay, so Alt+F4 or Shift+End work. */
private val fnRows: List<List<KeyDef>> = listOf(
  listOf(word(Vk.ESC, "Esc", 1.5f, desc = "Escape")) + (1..12).map { word(Vk.f(it), "F$it", 1.125f) },
  listOf(
    word(Vk.PRTSC, "PrtSc", 1.75f, desc = "Print Screen"),
    word(Vk.SCROLL, "ScrLk", 1.75f, desc = "Scroll Lock"),
    word(Vk.PAUSE, "Pause", 1.75f),
    word(Vk.MENU, "Menu", 1.75f, desc = "Menu key (right-click menu)"),
    gap(0.5f),
    word(Vk.INSERT, "Ins", 2.5f, desc = "Insert"),
    word(Vk.HOME, "Home", 2.5f),
    word(Vk.PGUP, "PgUp", 2.5f, desc = "Page Up", repeat = true),
  ),
  listOf(
    iconKey(Vk.PREV_TRACK, Icons.Filled.SkipPrevious, "Previous track", 1.75f),
    iconKey(Vk.PLAY_PAUSE, Icons.Filled.PlayArrow, "Play or pause", 1.75f),
    iconKey(Vk.NEXT_TRACK, Icons.Filled.SkipNext, "Next track", 1.75f),
    iconKey(Vk.VOL_MUTE, Icons.AutoMirrored.Filled.VolumeOff, "Mute", 1.75f),
    gap(0.5f),
    word(Vk.DELETE, "Del", 2.5f, desc = "Delete", repeat = true),
    word(Vk.END, "End", 2.5f),
    word(Vk.PGDN, "PgDn", 2.5f, desc = "Page Down", repeat = true),
  ),
  listOf(
    mod(Vk.SHIFT, "Shift", 1.75f),
    iconKey(Vk.VOL_DOWN, Icons.AutoMirrored.Filled.VolumeDown, "Volume down", 1.75f, repeat = true),
    iconKey(Vk.VOL_UP, Icons.AutoMirrored.Filled.VolumeUp, "Volume up", 1.75f, repeat = true),
    word(Vk.TAB, "Tab", 1.75f, muted = true),
    iconKey(Vk.BACK, Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace", 2f, repeat = true),
    iconKey(Vk.ENTER, Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", 2.75f),
    mod(Vk.SHIFT, "Shift", 1.25f, "Right Shift"),
    upKey,
    fnKey,
  ),
  bottomRow,
)

// ---- sizes ----

/** Sizes for one keyboard, derived from the row height and the grid unit. Legends in dp so big system fonts can't overflow keys. */
private class Metrics(val rowH: Dp, val gap: Dp, unit: Dp, toSp: (Dp) -> TextUnit, val font: FontFamily) {
  val keyW = unit - gap
  val keyH = rowH - gap
  private val base = minOf(keyW * 0.7f, keyH * 0.42f).coerceIn(12.dp, 22.dp)
  val letter = toSp(base)
  val symbol = toSp(base * 0.86f)
  val small = toSp((base * 0.6f).coerceIn(8.dp, 13.dp))
  val wordMax = toSp((base * 0.74f).coerceIn(9.dp, 15.dp))
  val wordMin = toSp(7.dp)
  val icon = minOf(keyW * 0.85f, keyH * 0.5f).coerceIn(14.dp, 26.dp)
  val radius = (minOf(keyW, keyH) * 0.24f).coerceIn(5.dp, 12.dp)
}

@Composable
private fun rememberMetrics(rowH: Dp, gap: Dp, unit: Dp): Metrics {
  val density = LocalDensity.current
  // Nothing's NType headline face when the phone has it (the theme already picked it), else monospace.
  val font = MaterialTheme.typography.labelLarge.fontFamily ?: FontFamily.Monospace
  return remember(rowH, gap, unit, density, font) { Metrics(rowH, gap, unit, { with(density) { it.toSp() } }, font) }
}

// ---- screen ----

@Composable
fun KeyboardScreen() {
  val conn = app.conn
  val kb = remember { KeyboardModel(conn) }
  val state by conn.state.collectAsState()

  // Never leave a key or Ctrl/Alt/Shift/Win held: on leaving the tab, the app, or losing the PC.
  DisposableEffect(Unit) { onDispose { kb.releaseAll() } }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { kb.releaseAll() }
  LaunchedEffect(state is LinkState.Online) { if (state !is LinkState.Online) kb.releaseAll() }

  BoxWithConstraints(Modifier.fillMaxSize().background(Jn.Black)) {
    val landscape = maxWidth > maxHeight
    if (landscape) {
      // Keyboard on the left, using the full height; shortcuts in a side column.
      val pad = 8.dp
      val gap = 5.dp
      val rowH = ((maxHeight - pad * 2) / 5).coerceIn(28.dp, 72.dp)
      val minPanel = 150.dp
      // Keys no wider than 1.5x their height; any width left over goes to the shortcuts.
      val kbW = minOf(maxWidth - pad * 3 - minPanel, rowH * 1.5f * GRID_UNITS).coerceIn(0.dp, maxWidth)
      val m = rememberMetrics(rowH, gap, kbW / GRID_UNITS)
      Row(Modifier.fillMaxSize().padding(pad)) {
        Keyboard(kb, m, Modifier.width(kbW).align(Alignment.Bottom))
        Spacer(Modifier.width(pad))
        ShortcutsPanel(kb, columns = 2, Modifier.weight(1f).fillMaxHeight())
      }
    } else {
      // Shortcuts on top (secondary), the keyboard at the bottom where thumbs are.
      val side = 4.dp
      val gap = 4.dp
      val kbW = maxWidth - side * 2
      val unit = kbW / GRID_UNITS
      val avail = maxHeight - 24.dp // vertical padding + the spacer above the keyboard
      val rowH = ((avail - 120.dp) / 5).coerceIn(44.dp, minOf(60.dp, (unit * 2.5f).coerceIn(44.dp, 60.dp)))
        .let { minOf(it, avail / 5) } // tiny window: shrink rather than overflow
      val m = rememberMetrics(rowH, gap, unit)
      val cols = ((maxWidth - 24.dp) / 96.dp).toInt().coerceIn(3, 6)
      Column(Modifier.fillMaxSize().padding(horizontal = side, vertical = 8.dp)) {
        ShortcutsPanel(kb, cols, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp))
        Spacer(Modifier.height(8.dp))
        Keyboard(kb, m, Modifier.fillMaxWidth())
      }
    }
  }
}

@Composable
private fun Keyboard(kb: KeyboardModel, m: Metrics, modifier: Modifier) {
  val layer = if (kb.fn != Mod.OFF) 1 else 0
  val rows = if (layer == 1) fnRows else mainRows
  // A PC keyboard is left-to-right in every language; arrows must not swap in RTL locales.
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(modifier) {
      rows.forEachIndexed { r, row ->
        Row(Modifier.fillMaxWidth().height(m.rowH)) {
          row.forEachIndexed { i, k ->
            // Keyed by layer: a key held while the layer flips is disposed, which sends its key up,
            // instead of being reused for a different key.
            key(layer, r, i) {
              Box(Modifier.weight(k.w).fillMaxHeight().padding(m.gap / 2)) {
                if (k.kind != Kind.GAP) KeyCap(k, kb, m, Modifier.fillMaxSize())
              }
            }
          }
        }
      }
    }
  }
}

private fun describe(k: KeyDef, st: Mod, caps: Boolean): String {
  val base = k.desc ?: k.label
  return when (k.kind) {
    Kind.MOD, Kind.FN -> when (st) {
      Mod.OFF -> base
      Mod.ONCE -> "$base, on for the next key"
      Mod.LOCKED -> "$base, held"
    }
    Kind.CAPS -> if (caps) "$base, on" else "$base, off"
    Kind.KEY -> if (k.shifted != null && k.desc != k.label) "$base, ${k.label} or ${k.shifted}" else base
    Kind.GAP -> ""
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
    Kind.FN -> kb.fn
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
        Kind.FN -> kb.tapFn()
        Kind.GAP -> {}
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
      // Held modifier / Fn: a short bar under the legend. Caps Lock: a status dot, red when on.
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

/** The 27 labelled Windows shortcuts, grouped, in a scrolling panel next to / above the keyboard. */
@Composable
private fun ShortcutsPanel(kb: KeyboardModel, columns: Int, modifier: Modifier) {
  Column(modifier.verticalScroll(rememberScrollState())) {
    shortcutGroups.forEach { (title, list) ->
      Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = Jn.Muted,
        letterSpacing = 1.5.sp,
        modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
      )
      list.chunked(columns).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          row.forEach { s ->
            KeyButton(
              s.label,
              { kb.shortcut(s.keys) },
              Modifier.weight(1f),
              height = 40,
              description = "${s.label}, ${Vk.comboName(s.keys)}",
            )
          }
          repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
        Spacer(Modifier.height(6.dp))
      }
    }
    Note(
      "Shift, Ctrl, Alt, Win and Fn: tap once for the next key, tap twice quickly to keep them on.",
      Modifier.padding(top = 6.dp, bottom = 4.dp),
    )
  }
}

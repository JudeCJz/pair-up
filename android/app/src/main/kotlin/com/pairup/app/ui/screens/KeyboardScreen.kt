package com.pairup.app.ui.screens

import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardBackspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.pairup.app.data.Vk
import com.pairup.app.net.Connection
import com.pairup.app.net.LinkState
import com.pairup.app.ui.ClickTone
import com.pairup.app.ui.rememberHaptic
import com.pairup.app.ui.HoldButton
import com.pairup.app.ui.Jn
import com.pairup.app.ui.Ui
import com.pairup.app.ui.app
import kotlinx.coroutines.delay

private enum class Mod { OFF, LOCKED }

private const val VK_NONE = 0xE8
private const val LONG_PRESS_MS = 450L
private const val REPEAT_DELAY_MS = 450L
private const val REPEAT_EVERY_MS = 55L

/**
 * Modifiers (Ctrl / Alt / Shift / Win):
 * - short tap = a normal key tap (Win alone opens Start),
 * - hold it while pressing other keys = a normal chord (Ctrl+C with two fingers),
 * - long press on its own = locked down (lit red) until tapped again; keys pressed meanwhile combine with it.
 */
private class Modifiers(private val conn: Connection, private val localOnly: Boolean = false) {
  val state = mutableStateMapOf<Int, Mod>().apply { Vk.modifiers.forEach { put(it, Mod.OFF) } }
  /** Modifiers a finger is on right now (so Shift held shows the shifted labels). */
  val pressed = mutableStateMapOf<Int, Boolean>()
  private val used = HashMap<Int, Boolean>()
  private val latchedThisHold = HashSet<Int>()
  private val unlocking = HashSet<Int>()

  fun down(vk: Int) {
    pressed[vk] = true
    if (state[vk] == Mod.LOCKED) {
      unlocking.add(vk) // the tap that unlocks it; released on lift
      return
    }
    if (!localOnly) conn.keyDown(vk)
    used[vk] = false
  }

  /** Called while the key is still held, [LONG_PRESS_MS] after it went down. True if it just locked. */
  fun longPress(vk: Int): Boolean {
    if (pressed[vk] != true || vk in unlocking || state[vk] != Mod.OFF || used[vk] == true) return false
    state[vk] = Mod.LOCKED
    latchedThisHold.add(vk)
    return true
  }

  fun up(vk: Int) {
    pressed.remove(vk)
    when {
      unlocking.remove(vk) -> release(vk)
      // Locked by this hold: stays down, unless it was used as a chord after locking.
      latchedThisHold.remove(vk) -> if (used[vk] == true) release(vk)
      state[vk] == Mod.OFF -> release(vk, suppressMenu = false) // short tap or chord: a normal key
    }
  }

  fun afterKey() {
    Vk.modifiers.forEach { vk -> if (pressed[vk] == true || state[vk] == Mod.LOCKED) used[vk] = true }
  }

  fun releaseAll() {
    Vk.modifiers.forEach { if (state[it] != Mod.OFF || pressed[it] == true) release(it) }
    pressed.clear()
    latchedThisHold.clear()
    unlocking.clear()
  }

  /**
   * [suppressMenu]: a Win/Alt that was locked and let go unused sends a blank key first, so
   * Windows doesn't open Start or the menu bar. A plain short tap leaves it off, so Win opens Start.
   */
  private fun release(vk: Int, suppressMenu: Boolean = used[vk] != true) {
    state[vk] = Mod.OFF
    if (localOnly) return
    if ((vk == Vk.WIN || vk == Vk.ALT) && suppressMenu && used[vk] != true) {
      conn.keyDown(VK_NONE)
      conn.keyUp(VK_NONE)
    }
    conn.keyUp(vk)
  }
}

private class KeyboardModel(private val conn: Connection, private val onTermInput: ((String) -> Unit)? = null) {
  val mods = Modifiers(conn, localOnly = onTermInput != null)
  var caps by mutableStateOf(false)
    private set
  private val held = LinkedHashSet<Int>()

  val shift get() = mods.state[Vk.SHIFT] == Mod.LOCKED || mods.pressed[Vk.SHIFT] == true
  val ctrl get() = mods.state[Vk.CTRL] == Mod.LOCKED || mods.pressed[Vk.CTRL] == true
  val alt get() = mods.state[Vk.ALT] == Mod.LOCKED || mods.pressed[Vk.ALT] == true

  fun down(vk: Int) {
    held.add(vk)
    val term = onTermInput
    if (term != null) {
      vkToTermSeq(vk, shift, ctrl, alt, caps)?.let(term)
    } else {
      conn.keyDown(vk)
    }
  }

  fun repeat(vk: Int) {
    if (vk !in held) return
    val term = onTermInput
    if (term != null) {
      vkToTermSeq(vk, shift, ctrl, alt, caps)?.let(term)
    } else {
      conn.keyDown(vk)
    }
  }

  fun up(vk: Int) {
    if (!held.remove(vk)) return
    if (onTermInput == null) conn.keyUp(vk)
    mods.afterKey()
  }

  fun capsDown() {
    held.add(Vk.CAPS)
    if (onTermInput == null) conn.keyDown(Vk.CAPS)
    caps = !caps
  }

  fun capsUp() {
    if (held.remove(Vk.CAPS) && onTermInput == null) conn.keyUp(Vk.CAPS)
  }

  fun releaseAll() {
    if (onTermInput == null) held.toList().forEach { conn.keyUp(it) }
    held.clear()
    mods.releaseAll()
  }
}

private fun vkToTermSeq(vk: Int, shift: Boolean, ctrl: Boolean, alt: Boolean, caps: Boolean): String? {
  val seq = when (vk) {
    in 0x41..0x5A -> {
      if (ctrl) ((vk - 0x40).toChar()).toString()
      else {
        val c = vk.toChar()
        if (shift xor caps) c.toString() else c.lowercaseChar().toString()
      }
    }
    in 0x30..0x39 -> {
      if (shift) ")!@#$%^&*("[vk - 0x30].toString() else vk.toChar().toString()
    }
    Vk.BACKTICK -> if (shift) "~" else "`"
    Vk.MINUS -> if (shift) "_" else "-"
    Vk.PLUS -> if (shift) "+" else "="
    Vk.LBRACKET -> when { ctrl -> "\u001b"; shift -> "{"; else -> "[" }
    Vk.RBRACKET -> when { ctrl -> "\u001d"; shift -> "}"; else -> "]" }
    Vk.BACKSLASH -> when { ctrl -> "\u001c"; shift -> "|"; else -> "\\" }
    Vk.SEMICOLON -> if (shift) ":" else ";"
    Vk.QUOTE -> if (shift) "\"" else "'"
    Vk.COMMA -> if (shift) "<" else ","
    Vk.PERIOD -> if (shift) ">" else "."
    Vk.SLASH -> if (shift) "?" else "/"
    Vk.ENTER -> "\r"
    Vk.BACK -> "\u007f"
    Vk.TAB -> if (shift) "\u001b[Z" else "\t"
    Vk.ESC -> "\u001b"
    Vk.SPACE -> if (ctrl) "\u0000" else " "
    Vk.UP -> "\u001b[A"
    Vk.DOWN -> "\u001b[B"
    Vk.RIGHT -> "\u001b[C"
    Vk.LEFT -> "\u001b[D"
    Vk.HOME -> "\u001b[H"
    Vk.END -> "\u001b[F"
    Vk.INSERT -> "\u001b[2~"
    Vk.DELETE -> "\u001b[3~"
    Vk.PGUP -> "\u001b[5~"
    Vk.PGDN -> "\u001b[6~"
    Vk.f(1) -> "\u001bOP"
    Vk.f(2) -> "\u001bOQ"
    Vk.f(3) -> "\u001bOR"
    Vk.f(4) -> "\u001bOS"
    Vk.f(5) -> "\u001b[15~"
    Vk.f(6) -> "\u001b[17~"
    Vk.f(7) -> "\u001b[18~"
    Vk.f(8) -> "\u001b[19~"
    Vk.f(9) -> "\u001b[20~"
    Vk.f(10) -> "\u001b[21~"
    Vk.f(11) -> "\u001b[23~"
    Vk.f(12) -> "\u001b[24~"
    else -> null
  } ?: return null
  return if (alt && !seq.startsWith("\u001b")) "\u001b$seq" else seq
}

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

/** Full-screen landscape PC keyboard. Enters sensor landscape and hides system bars until [onExit]. */
@Composable
fun KeyboardScreen(onExit: () -> Unit = {}) {
  val activity = LocalActivity.current
  val view = LocalView.current

  BackHandler(onBack = onExit)

  DisposableEffect(Unit) {
    val old = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
    activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    val ctl = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
    ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    ctl?.hide(WindowInsetsCompat.Type.systemBars())
    onDispose {
      ctl?.show(WindowInsetsCompat.Type.systemBars())
      activity?.requestedOrientation = old
    }
  }

  ScreenKeyboard(Modifier.fillMaxSize(), onExit = onExit)
}

private enum class PortraitPage { ABC, SYM, FN }

/** Compact 5-row portrait PC keyboard embedded inside [TouchpadScreen]. */
@Composable
internal fun PortraitKeyboard(
  onRotate: () -> Unit,
  modifier: Modifier = Modifier,
  onTermInput: ((String) -> Unit)? = null,
) {
  val conn = app.conn
  val kb = remember(onTermInput) { KeyboardModel(conn, onTermInput) }
  val state by conn.state.collectAsState()
  var page by remember { mutableStateOf(PortraitPage.ABC) }

  DisposableEffect(Unit) { onDispose { kb.releaseAll() } }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { kb.releaseAll() }
  LaunchedEffect(state is LinkState.Online) { if (state !is LinkState.Online) kb.releaseAll() }

  val topStrip = remember {
    listOf(
      word(Vk.ESC, "Esc", 1f, "Escape", muted = true),
      word(Vk.TAB, "Tab", 1f, "Tab", repeat = true, muted = true),
      iconKey(Vk.LEFT, Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Left arrow", 0.9f, repeat = true, muted = true),
      iconKey(Vk.UP, Icons.Filled.KeyboardArrowUp, "Up arrow", 0.9f, repeat = true, muted = true),
      iconKey(Vk.DOWN, Icons.Filled.KeyboardArrowDown, "Down arrow", 0.9f, repeat = true, muted = true),
      iconKey(Vk.RIGHT, Icons.AutoMirrored.Filled.KeyboardArrowRight, "Right arrow", 0.9f, repeat = true, muted = true),
    )
  }

  val qRow = remember { "QWERTYUIOP".map(::letter) }
  val aRow = remember { "ASDFGHJKL".map(::letter) }
  val zRow = remember {
    listOf(mod(Vk.SHIFT, "Shift", 1.55f)) +
      "ZXCVBNM".map(::letter) +
      listOf(iconKey(Vk.BACK, Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace", 1.55f, repeat = true, muted = true))
  }
  val bottomRow = remember {
    listOf(
      mod(Vk.CTRL, "Ctrl", 1.25f),
      mod(Vk.WIN, "Win", 1.05f, "Windows key"),
      mod(Vk.ALT, "Alt", 1.05f),
      iconKey(Vk.SPACE, Icons.Filled.SpaceBar, "Space", 3.4f, repeat = true, muted = true),
      iconKey(Vk.ENTER, Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", 1.75f),
    )
  }

  val numRow = remember { "1234567890".zip("!@#$%^&*()").map { (n, s) -> sym(Vk.letter(n), n.toString(), s.toString(), n.toString()) } }
  val symRow = remember {
    listOf(
      sym(Vk.BACKTICK, "`", "~", "Backtick"),
      sym(Vk.MINUS, "-", "_", "Minus"),
      sym(Vk.PLUS, "=", "+", "Equals"),
      sym(Vk.LBRACKET, "[", "{", "Left bracket"),
      sym(Vk.RBRACKET, "]", "}", "Right bracket"),
      sym(Vk.BACKSLASH, "\\", "|", "Backslash"),
      sym(Vk.SEMICOLON, ";", ":", "Semicolon"),
      sym(Vk.QUOTE, "'", "\"", "Apostrophe"),
    )
  }
  val symRow2 = remember {
    listOf(
      mod(Vk.SHIFT, "Shift", 1.5f),
      sym(Vk.COMMA, ",", "<", "Comma"),
      sym(Vk.PERIOD, ".", ">", "Period"),
      sym(Vk.SLASH, "/", "?", "Slash"),
      KeyDef(Vk.CAPS, 1.3f, "Caps", desc = "Caps Lock", kind = Kind.CAPS, muted = true),
      iconKey(Vk.BACK, Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace", 1.5f, repeat = true, muted = true),
    )
  }

  val fnRow1 = remember { (1..6).map { word(Vk.f(it), "F$it", desc = "F$it", muted = true) } }
  val fnRow2 = remember { (7..12).map { word(Vk.f(it), "F$it", desc = "F$it", muted = true) } }
  val sysRow = remember {
    listOf(
      word(Vk.PRTSC, "PrtSc", desc = "Print Screen", muted = true),
      word(Vk.SCROLL, "ScrLk", desc = "Scroll Lock", muted = true),
      word(Vk.PAUSE, "Pause", desc = "Pause", muted = true),
      word(Vk.INSERT, "Ins", desc = "Insert", muted = true),
      word(Vk.MENU, "Menu", desc = "Menu key", muted = true),
      word(Vk.DELETE, "Del", desc = "Delete", repeat = true, muted = true),
    )
  }
  val mediaRow = remember {
    listOf(
      iconKey(Vk.PREV_TRACK, Icons.Filled.SkipPrevious, "Previous track", muted = true),
      iconKey(Vk.PLAY_PAUSE, Icons.Filled.PlayArrow, "Play or pause", muted = true),
      iconKey(Vk.NEXT_TRACK, Icons.Filled.SkipNext, "Next track", muted = true),
      iconKey(Vk.VOL_MUTE, Icons.AutoMirrored.Filled.VolumeOff, "Mute", muted = true),
      iconKey(Vk.VOL_DOWN, Icons.AutoMirrored.Filled.VolumeDown, "Volume down", repeat = true, muted = true),
      iconKey(Vk.VOL_UP, Icons.AutoMirrored.Filled.VolumeUp, "Volume up", repeat = true, muted = true),
    )
  }
  val navRow = remember {
    listOf(
      word(Vk.HOME, "Home", desc = "Home", muted = true),
      word(Vk.PGUP, "PgUp", desc = "Page Up", repeat = true, muted = true),
      word(Vk.PGDN, "PgDn", desc = "Page Down", repeat = true, muted = true),
      word(Vk.END, "End", desc = "End", muted = true),
    )
  }

  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(
      modifier
        .fillMaxWidth()
        .background(Jn.Black)
        .padding(top = 4.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      Row(
        Modifier.height(38.dp).fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        topStrip.forEach { k ->
          Box(Modifier.weight(k.w).fillMaxHeight()) { KeyCap(k, kb, Modifier.fillMaxSize()) }
        }
        PagePill(
          label = if (page == PortraitPage.SYM) "ABC" else "123",
          active = page == PortraitPage.SYM,
          modifier = Modifier.weight(1.0f).fillMaxHeight(),
          onClick = { page = if (page == PortraitPage.SYM) PortraitPage.ABC else PortraitPage.SYM },
        )
        PagePill(
          label = if (page == PortraitPage.FN) "ABC" else "Fn",
          active = page == PortraitPage.FN,
          modifier = Modifier.weight(0.9f).fillMaxHeight(),
          onClick = { page = if (page == PortraitPage.FN) PortraitPage.ABC else PortraitPage.FN },
        )
        Box(
          Modifier
            .weight(0.9f)
            .fillMaxHeight()
            .clip(RoundedCornerShape(8.dp))
            .background(Jn.Card)
            .clickable(onClick = onRotate),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            Icons.Filled.ScreenRotation,
            contentDescription = "Full-screen landscape keyboard",
            tint = Jn.Muted,
            modifier = Modifier.size(16.dp),
          )
        }
      }

      when (page) {
        PortraitPage.ABC -> {
          KeyRow(qRow, kb, Modifier.height(48.dp), gap = 4.dp)
          KeyRow(aRow, kb, Modifier.height(48.dp), gap = 4.dp, horizontalPad = 14.dp)
          KeyRow(zRow, kb, Modifier.height(48.dp), gap = 4.dp)
          KeyRow(bottomRow, kb, Modifier.height(48.dp), gap = 4.dp)
        }
        PortraitPage.SYM -> {
          KeyRow(numRow, kb, Modifier.height(48.dp), gap = 4.dp)
          KeyRow(symRow, kb, Modifier.height(48.dp), gap = 4.dp)
          KeyRow(symRow2, kb, Modifier.height(48.dp), gap = 4.dp)
          KeyRow(bottomRow, kb, Modifier.height(48.dp), gap = 4.dp)
        }
        PortraitPage.FN -> {
          KeyRow(fnRow1, kb, Modifier.height(38.dp), gap = 4.dp)
          KeyRow(fnRow2, kb, Modifier.height(38.dp), gap = 4.dp)
          KeyRow(sysRow, kb, Modifier.height(38.dp), gap = 4.dp)
          KeyRow(mediaRow, kb, Modifier.height(38.dp), gap = 4.dp)
          KeyRow(navRow, kb, Modifier.height(38.dp), gap = 4.dp)
        }
      }
    }
  }
}

@Composable
private fun PagePill(label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val bg = if (active) Jn.Red else Jn.Card
  val fg = if (active) Color.White else MaterialTheme.colorScheme.onSurface
  Box(
    modifier
      .clip(RoundedCornerShape(8.dp))
      .background(bg)
      .clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1)
  }
}

@Composable
private fun CloseButton(modifier: Modifier, onClick: () -> Unit) {
  Box(
    modifier
      .clip(RoundedCornerShape(8.dp))
      .background(Jn.Card)
      .clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      Icons.Filled.Close,
      contentDescription = "Close keyboard",
      tint = Jn.Muted,
      modifier = Modifier.size(16.dp),
    )
  }
}

/**
 * The whole PC keyboard in landscape for [KeyboardScreen] and the screen view overlay:
 * function keys, numbers, QWERTY with its symbols, modifiers and arrows in six rows, laid out
 * like a laptop. Hold to repeat, long-press Ctrl / Alt / Shift / Win to lock them.
 */
@Composable
internal fun ScreenKeyboard(
  modifier: Modifier = Modifier,
  onExit: (() -> Unit)? = null,
  onPhoneKeys: (() -> Unit)? = null,
) {
  val conn = app.conn
  val kb = remember { KeyboardModel(conn) }
  val state by conn.state.collectAsState()
  DisposableEffect(Unit) { onDispose { kb.releaseAll() } }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { kb.releaseAll() }
  LaunchedEffect(state is LinkState.Online) { if (state !is LinkState.Online) kb.releaseAll() }

  val rows = remember {
    listOf(
      listOf(word(Vk.ESC, "Esc", 1.2f, "Escape", muted = true)) +
        (1..12).map { word(Vk.f(it), "F$it", desc = "F$it", muted = true) } +
        listOf(word(Vk.PRTSC, "PrtSc", 1.1f, "Print Screen", muted = true), word(Vk.DELETE, "Del", 1.1f, "Delete", repeat = true, muted = true)),
      listOf(sym(Vk.BACKTICK, "`", "~", "Backtick")) +
        "1234567890".zip("!@#$%^&*()").map { (n, s) -> sym(Vk.letter(n), n.toString(), s.toString(), n.toString()) } +
        listOf(
          sym(Vk.MINUS, "-", "_", "Minus"), sym(Vk.PLUS, "=", "+", "Equals"),
          iconKey(Vk.BACK, Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace", 1.6f, repeat = true, muted = true),
          word(Vk.HOME, "Home", desc = "Home", muted = true),
        ),
      listOf(word(Vk.TAB, "Tab", 1.4f, "Tab", repeat = true, muted = true)) + "QWERTYUIOP".map(::letter) +
        listOf(
          sym(Vk.LBRACKET, "[", "{", "Left bracket"), sym(Vk.RBRACKET, "]", "}", "Right bracket"),
          sym(Vk.BACKSLASH, "\\", "|", "Backslash", 1.2f), word(Vk.END, "End", desc = "End", muted = true),
        ),
      listOf(KeyDef(Vk.CAPS, 1.7f, "Caps", desc = "Caps Lock", kind = Kind.CAPS, muted = true)) + "ASDFGHJKL".map(::letter) +
        listOf(
          sym(Vk.SEMICOLON, ";", ":", "Semicolon"), sym(Vk.QUOTE, "'", "\"", "Apostrophe"),
          iconKey(Vk.ENTER, Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", 1.9f),
          word(Vk.PGUP, "PgUp", desc = "Page Up", repeat = true, muted = true),
        ),
      listOf(mod(Vk.SHIFT, "Shift", 2.1f)) + "ZXCVBNM".map(::letter) +
        listOf(
          sym(Vk.COMMA, ",", "<", "Comma"), sym(Vk.PERIOD, ".", ">", "Period"), sym(Vk.SLASH, "/", "?", "Slash"),
          word(Vk.INSERT, "Ins", 1.4f, "Insert", muted = true),
          iconKey(Vk.UP, Icons.Filled.KeyboardArrowUp, "Up arrow", repeat = true, muted = true),
          word(Vk.PGDN, "PgDn", desc = "Page Down", repeat = true, muted = true),
        ),
      listOf(
        mod(Vk.CTRL, "Ctrl", 1.5f), mod(Vk.WIN, "Win", 1.2f, "Windows key"), mod(Vk.ALT, "Alt", 1.2f),
        iconKey(Vk.SPACE, Icons.Filled.SpaceBar, "Space", 6.1f, repeat = true, muted = true),
        word(Vk.MENU, "Menu", 1.2f, "Menu key", muted = true),
        iconKey(Vk.LEFT, Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Left arrow", repeat = true, muted = true),
        iconKey(Vk.DOWN, Icons.Filled.KeyboardArrowDown, "Down arrow", repeat = true, muted = true),
        iconKey(Vk.RIGHT, Icons.AutoMirrored.Filled.KeyboardArrowRight, "Right arrow", repeat = true, muted = true),
      ),
    )
  }
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(modifier.background(Jn.Black).padding(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      rows.forEachIndexed { i, r ->
        if (i == 0 && (onExit != null || onPhoneKeys != null)) {
          Row(
            Modifier.weight(0.8f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            r.forEach { k ->
              Box(Modifier.weight(k.w).fillMaxHeight()) { KeyCap(k, kb, Modifier.fillMaxSize()) }
            }
            if (onPhoneKeys != null) {
              Box(
                Modifier
                  .weight(1.0f)
                  .fillMaxHeight()
                  .clip(RoundedCornerShape(8.dp))
                  .background(Jn.Card)
                  .clickable(onClick = onPhoneKeys),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  Icons.Filled.TextFields,
                  contentDescription = "Switch to phone keyboard",
                  tint = Jn.Muted,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
            if (onExit != null) {
              CloseButton(Modifier.weight(1.0f).fillMaxHeight(), onClick = onExit)
            }
          }
        } else {
          KeyRow(r, kb, Modifier.weight(if (i == 0) 0.8f else 1f), gap = 3.dp)
        }
      }
    }
  }
}

@Composable
private fun KeyRow(keys: List<KeyDef>, kb: KeyboardModel, modifier: Modifier, gap: Dp = 4.dp, horizontalPad: Dp = 0.dp) {
  Row(
    modifier.fillMaxWidth().padding(horizontal = horizontalPad),
    horizontalArrangement = Arrangement.spacedBy(gap),
  ) {
    keys.forEach { k ->
      Box(Modifier.weight(k.w).fillMaxHeight()) {
        KeyCap(k, kb, Modifier.fillMaxSize())
      }
    }
  }
}

@Composable
private fun KeyCap(k: KeyDef, kb: KeyboardModel, modifier: Modifier) {
  var holding by remember { mutableStateOf(false) }
  if (k.repeat) {
    LaunchedEffect(holding) {
      if (!holding) return@LaunchedEffect
      delay(REPEAT_DELAY_MS)
      while (true) {
        kb.repeat(k.vk)
        delay(REPEAT_EVERY_MS)
      }
    }
  }
  if (k.kind == Kind.MOD) {
    val haptic by rememberUpdatedState(rememberHaptic(ClickTone.MOD))
    LaunchedEffect(holding) {
      if (!holding) return@LaunchedEffect
      delay(LONG_PRESS_MS)
      if (kb.mods.longPress(k.vk)) haptic() // locked: lights red now, so you know to let go
    }
  }

  val modState = if (k.kind == Kind.MOD) kb.mods.state[k.vk] ?: Mod.OFF else Mod.OFF
  val capsOn = k.kind == Kind.CAPS && kb.caps
  val lit = modState != Mod.OFF || capsOn
  val locked = modState == Mod.LOCKED || capsOn
  val shiftOn = kb.shift
  val upper = if (k.letter) shiftOn xor kb.caps else shiftOn
  val text = when {
    k.shifted != null && shiftOn -> k.shifted
    k.letter -> if (upper) k.label else k.label.lowercase()
    else -> k.label
  }
  val sub = if (k.shifted != null && !shiftOn) k.shifted else null

  val containerColor = when {
    locked -> Jn.Red
    k.muted -> Jn.Card
    else -> MaterialTheme.colorScheme.surfaceContainerHigh
  }

  val onDown: () -> Unit = {
    holding = true
    when (k.kind) {
      Kind.KEY -> kb.down(k.vk)
      Kind.MOD -> kb.mods.down(k.vk)
      Kind.CAPS -> kb.capsDown()
    }
  }
  val onUp: () -> Unit = {
    holding = false
    when (k.kind) {
      Kind.KEY -> kb.up(k.vk)
      Kind.MOD -> kb.mods.up(k.vk)
      Kind.CAPS -> kb.capsUp()
    }
  }

  HoldButton(
    onDown = onDown,
    onUp = { onUp() },
    modifier = modifier,
    description = k.desc ?: text,
    tone = if (k.kind != Kind.KEY || k.muted) ClickTone.MOD else ClickTone.KEY,
    color = containerColor,
    shape = RoundedCornerShape(Ui.KeyRadius),
  ) { pressed ->
    KeyFace(text, sub, k.icon, k.desc, pressed, lit, k.muted)
  }
}

@Composable
private fun KeyFace(
  text: String,
  sub: String?,
  icon: ImageVector?,
  desc: String?,
  pressed: Boolean,
  lit: Boolean,
  muted: Boolean,
) {
  val tint: Color = when {
    lit -> Jn.White
    pressed -> MaterialTheme.colorScheme.onPrimary
    muted -> Jn.Muted
    else -> MaterialTheme.colorScheme.onSurface
  }
  when {
    icon != null -> Icon(icon, desc, tint = tint, modifier = Modifier.size(18.dp))
    sub != null -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
      Text(sub, fontSize = 9.sp, lineHeight = 10.sp, color = Jn.Muted, maxLines = 1)
      Text(text, fontSize = 14.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, color = tint, maxLines = 1)
    }
    else -> Text(
      text = text,
      fontSize = when {
        text.length == 1 -> 15.sp
        text.length <= 4 -> 11.5.sp
        else -> 10.sp
      },
      fontWeight = if (text.length == 1) FontWeight.Medium else FontWeight.SemiBold,
      color = tint,
      maxLines = 1,
      softWrap = false,
      overflow = TextOverflow.Clip,
    )
  }
}

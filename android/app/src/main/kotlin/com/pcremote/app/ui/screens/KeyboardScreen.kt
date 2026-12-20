package com.pcremote.app.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.pcremote.app.data.Vk
import com.pcremote.app.net.Connection
import com.pcremote.app.net.LinkState
import com.pcremote.app.ui.ClickSound
import com.pcremote.app.ui.ClickTone
import com.pcremote.app.ui.HoldButton
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import kotlinx.coroutines.delay

private enum class Mod { OFF, ONCE, LOCKED }

private const val VK_NONE = 0xE8
private const val VK_NUMLOCK = 0x90
private const val DOUBLE_TAP_MS = 350L
private const val REPEAT_DELAY_MS = 450L
private const val REPEAT_EVERY_MS = 55L

/**
 * Sticky modifiers (Ctrl / Alt / Shift / Win):
 * tap = applies to next key, tap again = off, double-tap = locked until tapped again.
 */
private class Modifiers(private val conn: Connection) {
  val state = mutableStateMapOf<Int, Mod>().apply { Vk.modifiers.forEach { put(it, Mod.OFF) } }
  private val used = HashMap<Int, Boolean>()
  private val lastTap = HashMap<Int, Long>()

  fun down(vk: Int) {
    val cur = state[vk] ?: Mod.OFF
    if (cur == Mod.OFF) {
      conn.keyDown(vk)
      used[vk] = false
    }
  }

  fun up(vk: Int) {
    val now = SystemClock.uptimeMillis()
    val cur = state[vk] ?: Mod.OFF
    val prevTap = lastTap[vk] ?: 0L
    lastTap[vk] = now
    when (cur) {
      Mod.OFF -> if (used[vk] == true) release(vk) else state[vk] = Mod.ONCE
      Mod.ONCE -> if (now - prevTap <= DOUBLE_TAP_MS) state[vk] = Mod.LOCKED else release(vk)
      Mod.LOCKED -> release(vk)
    }
  }

  fun afterKey() {
    Vk.modifiers.forEach { vk ->
      when (state[vk]) {
        Mod.OFF -> used[vk] = true
        Mod.ONCE -> release(vk)
        Mod.LOCKED, null -> {}
      }
    }
  }

  fun releaseAll() = Vk.modifiers.forEach { if (state[it] != Mod.OFF) release(it) }

  private fun release(vk: Int) {
    state[vk] = Mod.OFF
    if ((vk == Vk.WIN || vk == Vk.ALT) && used[vk] != true) {
      conn.keyDown(VK_NONE)
      conn.keyUp(VK_NONE)
    }
    conn.keyUp(vk)
  }
}

private class KeyboardModel(private val conn: Connection) {
  val mods = Modifiers(conn)
  var caps by mutableStateOf(false)
    private set
  private val held = LinkedHashSet<Int>()

  val shift get() = (mods.state[Vk.SHIFT] ?: Mod.OFF) != Mod.OFF

  fun down(vk: Int) {
    held.add(vk)
    conn.keyDown(vk)
  }

  fun repeat(vk: Int) {
    if (vk in held) conn.keyDown(vk)
  }

  fun up(vk: Int) {
    if (!held.remove(vk)) return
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

  fun releaseAll() {
    held.toList().forEach { conn.keyUp(it) }
    held.clear()
    mods.releaseAll()
  }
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

/** Single unified portrait keyboard: Media, Function keys, Numpad, Navigation, Numbers, QWERTY, Symbols, and Modifiers with zero tabs and zero duplicate keys. */
@Composable
fun KeyboardScreen() {
  val conn = app.conn
  val kb = remember { KeyboardModel(conn) }
  val state by conn.state.collectAsState()

  DisposableEffect(Unit) { onDispose { kb.releaseAll() } }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { kb.releaseAll() }
  LaunchedEffect(state is LinkState.Online) { if (state !is LinkState.Online) kb.releaseAll() }

  val mediaRow = remember {
    listOf(
      iconKey(Vk.PREV_TRACK, Icons.Filled.SkipPrevious, "Previous track", muted = true),
      iconKey(Vk.PLAY_PAUSE, Icons.Filled.PlayArrow, "Play or pause", muted = true),
      iconKey(Vk.NEXT_TRACK, Icons.Filled.SkipNext, "Next track", muted = true),
      iconKey(Vk.VOL_MUTE, Icons.AutoMirrored.Filled.VolumeOff, "Mute", muted = true),
      iconKey(Vk.VOL_DOWN, Icons.AutoMirrored.Filled.VolumeDown, "Volume down", repeat = true, muted = true),
      iconKey(Vk.VOL_UP, Icons.AutoMirrored.Filled.VolumeUp, "Volume up", repeat = true, muted = true),
      word(Vk.PRTSC, "PrtSc", desc = "Print Screen", muted = true),
      word(Vk.SCROLL, "ScrLk", desc = "Scroll Lock", muted = true),
      word(Vk.PAUSE, "Pause", desc = "Pause", muted = true),
    )
  }

  val fnRow1 = remember { (1..6).map { word(Vk.f(it), "F$it", desc = "F$it", muted = true) } }
  val fnRow2 = remember { (7..12).map { word(Vk.f(it), "F$it", desc = "F$it", muted = true) } }

  val numpadRows = remember {
    listOf(
      listOf(
        word(VK_NUMLOCK, "Num", desc = "Num Lock", muted = true),
        word(0x6F, "N /", desc = "Numpad divide", repeat = true, muted = true),
        word(0x6A, "N *", desc = "Numpad multiply", repeat = true, muted = true),
        word(0x6D, "N -", desc = "Numpad minus", repeat = true, muted = true),
        word(0x6B, "N +", desc = "Numpad plus", repeat = true, muted = true),
      ),
      listOf(
        word(0x67, "N7", desc = "Numpad 7", repeat = true),
        word(0x68, "N8", desc = "Numpad 8", repeat = true),
        word(0x69, "N9", desc = "Numpad 9", repeat = true),
        word(0x64, "N4", desc = "Numpad 4", repeat = true),
        word(0x65, "N5", desc = "Numpad 5", repeat = true),
      ),
      listOf(
        word(0x66, "N6", desc = "Numpad 6", repeat = true),
        word(0x61, "N1", desc = "Numpad 1", repeat = true),
        word(0x62, "N2", desc = "Numpad 2", repeat = true),
        word(0x63, "N3", desc = "Numpad 3", repeat = true),
        word(0x60, "N0", desc = "Numpad 0", repeat = true),
        word(0x6E, "N.", desc = "Numpad decimal", repeat = true),
      ),
    )
  }

  val navRow = remember {
    listOf(
      word(Vk.ESC, "Esc", desc = "Escape", muted = true),
      word(Vk.TAB, "Tab", desc = "Tab", muted = true),
      word(Vk.INSERT, "Ins", desc = "Insert", muted = true),
      word(Vk.HOME, "Home", desc = "Home", muted = true),
      word(Vk.PGUP, "PgUp", desc = "Page Up", repeat = true, muted = true),
      word(Vk.PGDN, "PgDn", desc = "Page Down", repeat = true, muted = true),
      word(Vk.END, "End", desc = "End", muted = true),
      word(Vk.MENU, "Menu", desc = "Menu key", muted = true),
      word(Vk.DELETE, "Del", desc = "Delete", repeat = true, muted = true),
    )
  }

  val numRow = remember {
    "1234567890".zip("!@#$%^&*()").map { (n, s) -> sym(Vk.letter(n), n.toString(), s.toString(), n.toString()) }
  }
  val qRow = remember { "QWERTYUIOP".map(::letter) }
  val aRow = remember { "ASDFGHJKL".map(::letter) }
  val zRow = remember {
    listOf(mod(Vk.SHIFT, "Shift", 1.5f)) +
      "ZXCVBNM".map(::letter) +
      listOf(iconKey(Vk.BACK, Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace", 1.5f, repeat = true, muted = true))
  }

  val symRow1 = remember {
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

  val symArrowRow = remember {
    listOf(
      sym(Vk.COMMA, ",", "<", "Comma"),
      sym(Vk.PERIOD, ".", ">", "Period"),
      sym(Vk.SLASH, "/", "?", "Slash"),
      iconKey(Vk.LEFT, Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Left arrow", repeat = true, muted = true),
      iconKey(Vk.UP, Icons.Filled.KeyboardArrowUp, "Up arrow", repeat = true, muted = true),
      iconKey(Vk.DOWN, Icons.Filled.KeyboardArrowDown, "Down arrow", repeat = true, muted = true),
      iconKey(Vk.RIGHT, Icons.AutoMirrored.Filled.KeyboardArrowRight, "Right arrow", repeat = true, muted = true),
    )
  }

  val bottomRow = remember {
    listOf(
      KeyDef(Vk.CAPS, 1.15f, "Caps", desc = "Caps Lock", kind = Kind.CAPS, muted = true),
      mod(Vk.CTRL, "Ctrl", 1.15f),
      mod(Vk.WIN, "Win", 1.05f, "Windows key"),
      mod(Vk.ALT, "Alt", 1.05f),
      iconKey(Vk.SPACE, Icons.Filled.SpaceBar, "Space", 3.6f, repeat = true, muted = true),
      iconKey(Vk.ENTER, Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", 1.6f),
    )
  }

  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(
      Modifier
        .fillMaxSize()
        .background(Jn.Black)
        .padding(horizontal = 6.dp, vertical = 6.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      KeyRow(mediaRow, kb, Modifier.weight(0.9f))
      KeyRow(fnRow1, kb, Modifier.weight(0.9f))
      KeyRow(fnRow2, kb, Modifier.weight(0.9f))
      numpadRows.forEach { row -> KeyRow(row, kb, Modifier.weight(0.9f)) }
      KeyRow(navRow, kb, Modifier.weight(0.95f))
      KeyRow(numRow, kb, Modifier.weight(1.05f))
      KeyRow(qRow, kb, Modifier.weight(1.1f))
      KeyRow(aRow, kb, Modifier.weight(1.1f), horizontalPad = 14.dp)
      KeyRow(zRow, kb, Modifier.weight(1.1f))
      KeyRow(symRow1, kb, Modifier.weight(1.0f))
      KeyRow(symArrowRow, kb, Modifier.weight(1.0f))
      KeyRow(bottomRow, kb, Modifier.weight(1.15f))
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
    modState == Mod.ONCE -> Jn.Red.copy(alpha = 0.45f)
    k.muted -> Jn.Card
    else -> MaterialTheme.colorScheme.surfaceContainerHigh
  }

  val onDown: () -> Unit = {
    holding = true
    ClickSound.play(if (k.kind != Kind.KEY || k.muted) ClickTone.MOD else ClickTone.KEY)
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
      fontSize = if (text.length == 1) 15.sp else 11.sp,
      fontWeight = if (text.length == 1) FontWeight.Medium else FontWeight.SemiBold,
      color = tint,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

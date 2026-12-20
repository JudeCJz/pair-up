package com.pcremote.app.ui.screens

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.pcremote.app.ui.KeyButton
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import com.pcremote.app.ui.neuPressed
import com.pcremote.app.ui.neuRaised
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

@Composable
fun KeyboardScreen() {
  val conn = app.conn
  val kb = remember { KeyboardModel(conn) }
  val state by conn.state.collectAsState()
  var tab by rememberSaveable { mutableIntStateOf(0) } // 0 = QWERTY, 1 = Function, 2 = Numpad

  DisposableEffect(Unit) { onDispose { kb.releaseAll() } }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { kb.releaseAll() }
  LaunchedEffect(state is LinkState.Online) { if (state !is LinkState.Online) kb.releaseAll() }

  Column(
    Modifier
      .fillMaxSize()
      .background(Jn.Black)
      .padding(horizontal = 8.dp, vertical = 6.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    KeyboardTabBar(
      selected = tab,
      onSelect = {
        ClickSound.play(ClickTone.TAB)
        tab = it
      },
      modifier = Modifier.fillMaxWidth(),
    )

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
      when (current) {
        0 -> QwertyTab(kb, Modifier.fillMaxSize())
        1 -> FunctionKeysTab(kb, Modifier.fillMaxSize())
        else -> NumpadTab(kb, Modifier.fillMaxSize())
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
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    listOf("QWERTY", "Function", "Numpad").forEachIndexed { idx, title ->
      val active = selected == idx
      Box(
        modifier = Modifier
          .weight(1f)
          .then(if (active) Modifier.neuRaised(9.dp, elevation = 3.dp, color = Jn.Red) else Modifier)
          .clip(itemShape)
          .clickable { onSelect(idx) }
          .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = title,
          style = MaterialTheme.typography.labelLarge,
          fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
          color = if (active) Jn.White else Jn.Muted,
          maxLines = 1,
        )
      }
    }
  }
}

/** Portrait-first QWERTY layout inspired by the reference PC Remote app: comfortable key heights, no stretched rows. */
@Composable
private fun QwertyTab(kb: KeyboardModel, modifier: Modifier = Modifier) {
  var symMode by rememberSaveable { mutableStateOf(false) }

  val utilRow = remember {
    listOf(
      word(Vk.ESC, "Esc", 1f, "Escape", muted = true),
      word(Vk.TAB, "Tab", 1f, "Tab", muted = true),
      mod(Vk.CTRL, "Ctrl", 1.1f),
      mod(Vk.ALT, "Alt", 1f),
      mod(Vk.WIN, "Win", 1f, "Windows key"),
      iconKey(Vk.LEFT, Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Left arrow", 0.9f, repeat = true, muted = true),
      iconKey(Vk.UP, Icons.Filled.KeyboardArrowUp, "Up arrow", 0.9f, repeat = true, muted = true),
      iconKey(Vk.DOWN, Icons.Filled.KeyboardArrowDown, "Down arrow", 0.9f, repeat = true, muted = true),
      iconKey(Vk.RIGHT, Icons.AutoMirrored.Filled.KeyboardArrowRight, "Right arrow", 0.9f, repeat = true, muted = true),
      word(Vk.DELETE, "Del", 1f, "Delete", repeat = true, muted = true),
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
  val symRow2 = remember {
    listOf(
      sym(Vk.COMMA, ",", "<", "Comma"),
      sym(Vk.PERIOD, ".", ">", "Period"),
      sym(Vk.SLASH, "/", "?", "Slash"),
      word(Vk.HOME, "Home", 1.2f, muted = true),
      word(Vk.END, "End", 1.2f, muted = true),
      word(Vk.PGUP, "PgUp", 1.2f, repeat = true, muted = true),
      word(Vk.PGDN, "PgDn", 1.2f, repeat = true, muted = true),
      iconKey(Vk.BACK, Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace", 1.4f, repeat = true, muted = true),
    )
  }

  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(
      modifier = modifier.verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.Bottom,
    ) {
      Spacer(Modifier.weight(1f, fill = true))
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        KeyRow(utilRow, kb, height = 40.dp)
        KeyRow(numRow, kb, height = 46.dp)
        if (!symMode) {
          KeyRow(qRow, kb, height = 48.dp)
          KeyRow(aRow, kb, height = 48.dp, horizontalPad = 14.dp)
          KeyRow(zRow, kb, height = 48.dp)
        } else {
          KeyRow(symRow1, kb, height = 48.dp)
          KeyRow(symRow2, kb, height = 48.dp)
        }
        // Bottom row: ?123 / ABC toggle, Caps, Space, comma, period, Enter
        Row(Modifier.fillMaxWidth().height(50.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
          val shape = RoundedCornerShape(Ui.KeyRadius)
          Box(
            modifier = Modifier
              .weight(1.4f)
              .fillMaxHeight()
              .then(if (symMode) Modifier.neuPressed(Ui.KeyRadius, Jn.Red) else Modifier.neuRaised(Ui.KeyRadius, elevation = 3.dp, color = Jn.Card))
              .clip(shape)
              .clickable {
                ClickSound.play(ClickTone.MOD)
                symMode = !symMode
              },
            contentAlignment = Alignment.Center,
          ) {
            Text(
              if (symMode) "ABC" else "?123",
              fontSize = 13.sp,
              fontWeight = FontWeight.SemiBold,
              color = if (symMode) Jn.White else Jn.Muted,
              maxLines = 1,
            )
          }
          Box(Modifier.weight(1.1f).fillMaxHeight()) {
            KeyCap(KeyDef(Vk.CAPS, 1f, "Caps", desc = "Caps Lock", kind = Kind.CAPS, muted = true), kb, Modifier.fillMaxSize())
          }
          Box(Modifier.weight(3.8f).fillMaxHeight()) {
            KeyCap(iconKey(Vk.SPACE, Icons.Filled.SpaceBar, "Space", 1f, repeat = true, muted = true), kb, Modifier.fillMaxSize())
          }
          Box(Modifier.weight(1f).fillMaxHeight()) {
            KeyCap(sym(Vk.COMMA, ",", "<", "Comma"), kb, Modifier.fillMaxSize())
          }
          Box(Modifier.weight(1f).fillMaxHeight()) {
            KeyCap(sym(Vk.PERIOD, ".", ">", "Period"), kb, Modifier.fillMaxSize())
          }
          Box(Modifier.weight(1.7f).fillMaxHeight()) {
            KeyCap(iconKey(Vk.ENTER, Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", 1f), kb, Modifier.fillMaxSize())
          }
        }
      }
    }
  }
}

@Composable
private fun FunctionKeysTab(kb: KeyboardModel, modifier: Modifier = Modifier) {
  val fnGrid = remember { (1..12).map { word(Vk.f(it), "F$it", desc = "F$it") }.chunked(4) }
  val navGrid = remember {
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
  val modRow = remember {
    listOf(mod(Vk.CTRL, "Ctrl"), mod(Vk.SHIFT, "Shift"), mod(Vk.ALT, "Alt"), mod(Vk.WIN, "Win", desc = "Windows key"))
  }
  val mediaGrid = remember {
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

  Column(
    modifier = modifier.verticalScroll(rememberScrollState()).padding(top = 4.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    SectionLabel("Function keys")
    fnGrid.forEach { row -> KeyRow(row, kb, height = 48.dp) }
    SectionLabel("Navigation & system")
    navGrid.forEach { row -> KeyRow(row, kb, height = 46.dp) }
    SectionLabel("Modifiers")
    KeyRow(modRow, kb, height = 46.dp)
    SectionLabel("Media")
    mediaGrid.forEach { row -> KeyRow(row, kb, height = 48.dp) }
  }
}

@Composable
private fun NumpadTab(kb: KeyboardModel, modifier: Modifier = Modifier) {
  val rows = remember {
    listOf(
      listOf(
        word(VK_NUMLOCK, "Num", desc = "Num Lock", muted = true),
        word(0x6F, "/", desc = "Divide", repeat = true, muted = true),
        word(0x6A, "*", desc = "Multiply", repeat = true, muted = true),
        word(0x6D, "-", desc = "Subtract", repeat = true, muted = true),
      ),
      listOf(
        word(0x67, "7", desc = "Numpad 7", repeat = true),
        word(0x68, "8", desc = "Numpad 8", repeat = true),
        word(0x69, "9", desc = "Numpad 9", repeat = true),
        word(0x6B, "+", desc = "Add", repeat = true, muted = true),
      ),
      listOf(
        word(0x64, "4", desc = "Numpad 4", repeat = true),
        word(0x65, "5", desc = "Numpad 5", repeat = true),
        word(0x66, "6", desc = "Numpad 6", repeat = true),
        iconKey(Vk.BACK, Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace", repeat = true, muted = true),
      ),
      listOf(
        word(0x61, "1", desc = "Numpad 1", repeat = true),
        word(0x62, "2", desc = "Numpad 2", repeat = true),
        word(0x63, "3", desc = "Numpad 3", repeat = true),
        iconKey(Vk.ENTER, Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", muted = false),
      ),
      listOf(
        word(0x60, "0", w = 2f, desc = "Numpad 0", repeat = true),
        word(0x6E, ".", desc = "Decimal", repeat = true),
        word(Vk.DELETE, "Del", desc = "Delete", repeat = true, muted = true),
      ),
    )
  }

  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(
      modifier = modifier.verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.Bottom,
    ) {
      Spacer(Modifier.weight(1f, fill = true))
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { row -> KeyRow(row, kb, height = 58.dp, gap = 8.dp) }
      }
    }
  }
}

@Composable
private fun SectionLabel(text: String) {
  Text(
    text.uppercase(),
    style = MaterialTheme.typography.labelSmall,
    color = Jn.Muted,
    letterSpacing = 1.sp,
    modifier = Modifier.padding(horizontal = 4.dp),
  )
}

@Composable
private fun KeyRow(keys: List<KeyDef>, kb: KeyboardModel, height: Dp, gap: Dp = 5.dp, horizontalPad: Dp = 0.dp) {
  Row(
    Modifier.fillMaxWidth().padding(horizontal = horizontalPad).height(height),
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

  val shape = RoundedCornerShape(Ui.KeyRadius)
  HoldButton(
    onDown = onDown,
    onUp = { onUp() },
    modifier = modifier,
    description = k.desc ?: text,
    color = containerColor,
    shape = shape,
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

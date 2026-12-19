@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardBackspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.pcremote.app.data.Vk
import com.pcremote.app.net.Connection
import com.pcremote.app.net.LinkState
import com.pcremote.app.ui.Gap
import com.pcremote.app.ui.KeyButton
import com.pcremote.app.ui.KeyRow
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app

private enum class Mod { OFF, ONCE, LOCKED }

/** An unassigned key code: tapped before releasing an unused Win/Alt so Windows doesn't open Start or the menu bar. */
private const val VK_NONE = 0xE8

/**
 * Ctrl/Alt/Shift/Win like Shift on a phone keyboard:
 * tap = applies to the next key, tap again = off, double-tap = stays held until tapped again.
 */
private class Modifiers(private val conn: Connection) {
  val state = mutableStateMapOf<Int, Mod>().apply { Vk.modifiers.forEach { put(it, Mod.OFF) } }
  private val used = HashMap<Int, Boolean>()
  private val lastTap = HashMap<Int, Long>()
  val anyActive get() = state.values.any { it != Mod.OFF }

  fun tap(vk: Int) {
    val now = SystemClock.uptimeMillis()
    when (state[vk]) {
      Mod.OFF -> {
        state[vk] = Mod.ONCE
        used[vk] = false
        conn.keyDown(vk)
      }
      Mod.ONCE -> if (now - (lastTap[vk] ?: 0) < 350) state[vk] = Mod.LOCKED else release(vk)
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

/** US-layout key for a character typed while a modifier is on, so Ctrl+/ or Ctrl+- work. */
private fun vkFor(c: Char): Int? = when (c) {
  in 'a'..'z', in 'A'..'Z', in '0'..'9' -> Vk.letter(c)
  ' ' -> Vk.SPACE; '-' -> Vk.MINUS; '=', '+' -> Vk.PLUS; ',' -> 0xBC; '.' -> Vk.PERIOD; '/' -> Vk.SLASH
  ';' -> 0xBA; '\'' -> 0xDE; '[' -> 0xDB; ']' -> 0xDD; '\\' -> 0xDC; '`' -> Vk.BACKTICK
  else -> null
}

@Composable
fun KeyboardScreen() {
  val conn = app.conn
  val mods = remember { Modifiers(conn) }
  var section by rememberSaveable { mutableIntStateOf(0) }
  val state by conn.state.collectAsState()

  // Never leave Ctrl/Alt/Shift/Win held: on leaving the tab, the app, or losing the PC.
  DisposableEffect(Unit) { onDispose { mods.releaseAll() } }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { mods.releaseAll() }
  LaunchedEffect(state is LinkState.Online) { if (state !is LinkState.Online) mods.releaseAll() }

  fun press(vk: Int) {
    conn.tap(vk)
    mods.afterKey()
  }

  Column(Modifier.fillMaxSize()) {
    LiveTyping(conn, mods)
    // Shortcut buttons already include their own Ctrl/Win, so the modifier row is hidden there.
    if (section != 2) ModifierRow(mods)
    SecondaryTabRow(selectedTabIndex = section) {
      listOf("Keys", "F1–F12", "Shortcuts").forEachIndexed { i, t ->
        Tab(
          selected = section == i,
          onClick = {
            if (i == 2) mods.releaseAll()
            section = i
          },
          text = { Text(t) },
        )
      }
    }
    Column(
      Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(Ui.Gap),
    ) {
      when (section) {
        0 -> SpecialKeys(::press)
        1 -> FunctionKeys(::press)
        else -> Shortcuts(conn)
      }
    }
  }
}

/** Zero-width marker kept at the start of the box, so Backspace still reaches the PC when the box looks empty. */
private const val MARK = "​"

/** Whatever is typed here is typed on the PC immediately, including corrections. */
@Composable
private fun LiveTyping(conn: Connection, mods: Modifiers) {
  var value by remember { mutableStateOf(TextFieldValue(MARK, TextRange(1))) }
  OutlinedTextField(
    value = value,
    onValueChange = { next ->
      val hasMark = next.text.startsWith(MARK)
      val oldBody = value.text.removePrefix(MARK)
      val newBody = if (hasMark) next.text.substring(1) else next.text.replace(MARK, "")
      var p = 0
      while (p < oldBody.length && p < newBody.length && oldBody[p] == newBody[p]) p++
      val backspaces = (oldBody.length - p) + if (hasMark) 0 else 1
      val added = newBody.substring(p)
      repeat(backspaces) { conn.tap(Vk.BACK) }

      var body = newBody
      if (added.isNotEmpty()) {
        val vk = if (added.length == 1) vkFor(added[0]) else null
        if (mods.anyActive && vk != null) {
          // Ctrl+C etc: send the real key so the shortcut works; it isn't text, so don't keep it.
          conn.tap(vk)
          body = oldBody.substring(0, p)
        } else {
          conn.text(added)
        }
        mods.afterKey()
      }

      value = if (hasMark && body == newBody && body.length <= 40 && next.selection.min >= 1) {
        next // keep the keyboard's word composition intact
      } else {
        val keep = body.takeLast(40)
        TextFieldValue(MARK + keep, TextRange(keep.length + 1))
      }
    },
    label = { Text("Type here: it appears on the PC instantly") },
    singleLine = true,
    trailingIcon = {
      IconButton(onClick = { conn.tap(Vk.BACK) }) {
        Icon(Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace on the PC")
      }
    },
    keyboardOptions = KeyboardOptions(
      capitalization = KeyboardCapitalization.Sentences,
      autoCorrectEnabled = false,
      imeAction = ImeAction.Send,
    ),
    keyboardActions = KeyboardActions(onSend = {
      conn.tap(Vk.ENTER)
      mods.afterKey()
      value = TextFieldValue(MARK, TextRange(1))
    }),
    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
  )
}

@Composable
private fun ModifierRow(mods: Modifiers) {
  val cs = MaterialTheme.colorScheme
  Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
    Row(
      Modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Vk.modifiers.forEach { vk ->
        val st = mods.state[vk] ?: Mod.OFF
        FilterChip(
          selected = st != Mod.OFF,
          onClick = { mods.tap(vk) },
          label = { Text(Vk.name(vk)) },
          leadingIcon = if (st == Mod.LOCKED) ({ Icon(Icons.Filled.Lock, "held", Modifier.size(16.dp)) }) else null,
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = cs.primary,
            selectedLabelColor = cs.onPrimary,
            selectedLeadingIconColor = cs.onPrimary,
          ),
        )
      }
    }
    Note(
      when {
        mods.state.values.any { it == Mod.LOCKED } -> "Locked keys stay held until you tap them again."
        mods.anyActive -> "Applies to the next key. Double-tap to keep it held."
        else -> "Tap Ctrl, Alt, Shift or Win, then a key, for shortcuts like Ctrl+C."
      },
    )
  }
}

@Composable
private fun SpecialKeys(press: (Int) -> Unit) {
  KeyRow {
    KeyButton("Esc", { press(Vk.ESC) }, Modifier.weight(1f))
    KeyButton("Tab", { press(Vk.TAB) }, Modifier.weight(1f))
    KeyButton("Delete", { press(Vk.DELETE) }, Modifier.weight(1f), repeat = true)
    KeyButton("Backspace", { press(Vk.BACK) }, Modifier.weight(1.4f), icon = Icons.AutoMirrored.Filled.KeyboardBackspace, repeat = true)
  }
  KeyRow {
    KeyButton("Home", { press(Vk.HOME) }, Modifier.weight(1f))
    KeyButton("End", { press(Vk.END) }, Modifier.weight(1f))
    KeyButton("Page Up", { press(Vk.PGUP) }, Modifier.weight(1f), repeat = true)
    KeyButton("Page Down", { press(Vk.PGDN) }, Modifier.weight(1f), repeat = true)
  }
  Gap(4)
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Ui.Gap)) {
    Column(Modifier.weight(3f), verticalArrangement = Arrangement.spacedBy(Ui.Gap)) {
      KeyRow {
        Spacer(Modifier.weight(1f))
        KeyButton("", { press(Vk.UP) }, Modifier.weight(1f), icon = Icons.Filled.KeyboardArrowUp, repeat = true, description = "Up arrow")
        Spacer(Modifier.weight(1f))
      }
      KeyRow {
        KeyButton("", { press(Vk.LEFT) }, Modifier.weight(1f), icon = Icons.Filled.KeyboardArrowLeft, repeat = true, description = "Left arrow")
        KeyButton("", { press(Vk.DOWN) }, Modifier.weight(1f), icon = Icons.Filled.KeyboardArrowDown, repeat = true, description = "Down arrow")
        KeyButton("", { press(Vk.RIGHT) }, Modifier.weight(1f), icon = Icons.Filled.KeyboardArrowRight, repeat = true, description = "Right arrow")
      }
    }
    KeyButton("Enter", { press(Vk.ENTER) }, Modifier.weight(1.3f), icon = Icons.AutoMirrored.Filled.KeyboardReturn, height = 120, emphasized = true)
  }
  KeyRow {
    KeyButton("Space", { press(Vk.SPACE) }, Modifier.weight(3f), icon = Icons.Filled.SpaceBar, repeat = true)
    KeyButton("Menu", { press(Vk.MENU) }, Modifier.weight(1.2f), hint = "right-click menu")
  }
  KeyRow {
    KeyButton("Print Screen", { press(Vk.PRTSC) }, Modifier.weight(1f))
    KeyButton("Insert", { press(Vk.INSERT) }, Modifier.weight(1f))
    KeyButton("Caps Lock", { press(Vk.CAPS) }, Modifier.weight(1f))
  }
}

@Composable
private fun FunctionKeys(press: (Int) -> Unit) {
  (0 until 3).forEach { row ->
    KeyRow {
      (1..4).forEach { col ->
        val n = row * 4 + col
        KeyButton("F$n", { press(Vk.f(n)) }, Modifier.weight(1f), height = 64)
      }
    }
  }
  Note("Tip: F5 refreshes, F2 renames, F11 toggles full screen in most apps.")
}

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
    sc("Windows Settings", Vk.WIN, Vk.letter('I')), sc("Run", Vk.WIN, Vk.letter('R')), sc("Search", Vk.WIN, Vk.letter('S')),
    sc("Clipboard", Vk.WIN, Vk.letter('V')), sc("Emoji", Vk.WIN, Vk.PERIOD), sc("Display mode", Vk.WIN, Vk.letter('P')),
  ),
)

@Composable
private fun Shortcuts(conn: Connection) {
  shortcutGroups.forEach { (title, list) ->
    SectionTitle(title)
    list.chunked(3).forEach { row ->
      KeyRow {
        row.forEach { s -> KeyButton(s.label, { conn.combo(s.keys) }, Modifier.weight(1f), hint = Vk.comboName(s.keys), height = 64) }
        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
      }
    }
  }
  Gap(4)
  Note(
    "Admin windows such as Task Manager and \"Allow changes?\" prompts ignore the phone unless PC Remote runs " +
      "as administrator: right-click its tray icon, then \"Restart as administrator\".",
  )
}

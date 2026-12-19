@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.ui.screens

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
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.pcremote.app.data.Vk
import com.pcremote.app.net.Connection
import com.pcremote.app.ui.Gap
import com.pcremote.app.ui.KeyButton
import com.pcremote.app.ui.KeyRow
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.app

private enum class Mod { OFF, ONCE, LOCKED }

/**
 * Ctrl/Alt/Shift/Win that apply to the next key (tap once) or stay held (tap twice),
 * like Shift and Caps Lock on a phone keyboard.
 */
private class Modifiers(private val conn: Connection) {
  val state = mutableStateMapOf<Int, Mod>().apply { Vk.modifiers.forEach { put(it, Mod.OFF) } }
  val anyActive get() = state.values.any { it != Mod.OFF }

  fun toggle(vk: Int) {
    when (state[vk]) {
      Mod.OFF -> { state[vk] = Mod.ONCE; conn.keyDown(vk) }
      Mod.ONCE -> state[vk] = Mod.LOCKED
      else -> { state[vk] = Mod.OFF; conn.keyUp(vk) }
    }
  }

  /** Call after any key: one-shot modifiers are released, locked ones stay. */
  fun afterKey() {
    state.filterValues { it == Mod.ONCE }.keys.forEach { state[it] = Mod.OFF; conn.keyUp(it) }
  }

  fun releaseAll() {
    state.filterValues { it != Mod.OFF }.keys.forEach { state[it] = Mod.OFF; conn.keyUp(it) }
  }
}

@Composable
fun KeyboardScreen() {
  val conn = app.conn
  val mods = remember { Modifiers(conn) }
  var section by rememberSaveable { mutableIntStateOf(0) }
  DisposableEffect(Unit) { onDispose { mods.releaseAll() } }

  fun press(vk: Int) {
    conn.tap(vk)
    mods.afterKey()
  }

  Column(Modifier.fillMaxSize()) {
    LiveTyping(conn, mods)
    ModifierRow(mods)
    PrimaryTabRow(selectedTabIndex = section) {
      listOf("Keys", "F1–F12", "Shortcuts").forEachIndexed { i, t ->
        Tab(selected = section == i, onClick = { section = i }, text = { Text(t) })
      }
    }
    Column(
      Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      when (section) {
        0 -> SpecialKeys(::press)
        1 -> FunctionKeys(::press)
        else -> Shortcuts(conn)
      }
    }
  }
}

/** Whatever is typed here is typed on the PC immediately, including corrections. */
@Composable
private fun LiveTyping(conn: Connection, mods: Modifiers) {
  var value by remember { mutableStateOf(TextFieldValue("")) }
  OutlinedTextField(
    value = value,
    onValueChange = { next ->
      val old = value.text
      val new = next.text
      var p = 0
      while (p < old.length && p < new.length && old[p] == new[p]) p++
      repeat(old.length - p) { conn.tap(Vk.BACK) }
      val added = new.substring(p)
      if (added.isNotEmpty()) {
        if (mods.anyActive && added.length == 1 && added[0].isLetterOrDigit() && added[0].code < 128) {
          // Ctrl+C etc: send the real key so the shortcut works.
          conn.tap(Vk.letter(added[0]))
          mods.afterKey()
        } else {
          conn.text(added)
        }
      }
      // Keep the local buffer short; the PC already has the text.
      value = if (new.length > 64) TextFieldValue("") else next
    },
    placeholder = { Text("Type here. It appears on the PC as you type") },
    singleLine = true,
    trailingIcon = {
      if (value.text.isNotEmpty()) {
        IconButton(onClick = { value = TextFieldValue("") }) { Icon(Icons.Filled.Clear, "Clear this box (doesn't delete on the PC)") }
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
      value = TextFieldValue("", TextRange.Zero)
    }),
    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp),
  )
}

@Composable
private fun ModifierRow(mods: Modifiers) {
  Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Vk.modifiers.forEach { vk ->
        val st = mods.state[vk] ?: Mod.OFF
        FilterChip(
          selected = st != Mod.OFF,
          onClick = { mods.toggle(vk) },
          label = { Text(Vk.name(vk)) },
          leadingIcon = if (st == Mod.LOCKED) ({ Icon(Icons.Filled.Lock, "held", Modifier.size(16.dp)) }) else null,
        )
      }
    }
    Text(
      when {
        mods.state.values.any { it == Mod.LOCKED } -> "Locked keys stay held until you tap them again."
        mods.anyActive -> "Applies to the next key. Tap again to keep it held."
        else -> "Tap Ctrl, Alt, Shift or Win, then a key, for shortcuts like Ctrl+C."
      },
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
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
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Column(Modifier.weight(3f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      KeyRow {
        Spacer(Modifier.weight(1f))
        KeyButton("", { press(Vk.UP) }, Modifier.weight(1f), icon = Icons.Filled.KeyboardArrowUp, repeat = true)
        Spacer(Modifier.weight(1f))
      }
      KeyRow {
        KeyButton("", { press(Vk.LEFT) }, Modifier.weight(1f), icon = Icons.Filled.KeyboardArrowLeft, repeat = true)
        KeyButton("", { press(Vk.DOWN) }, Modifier.weight(1f), icon = Icons.Filled.KeyboardArrowDown, repeat = true)
        KeyButton("", { press(Vk.RIGHT) }, Modifier.weight(1f), icon = Icons.Filled.KeyboardArrowRight, repeat = true)
      }
    }
    KeyButton("Enter", { press(Vk.ENTER) }, Modifier.weight(1.3f), icon = Icons.AutoMirrored.Filled.KeyboardReturn, height = 120, emphasized = true)
  }
  KeyRow {
    KeyButton("Space", { press(Vk.SPACE) }, Modifier.weight(3f), icon = Icons.Filled.SpaceBar, repeat = true)
    KeyButton("Menu", { press(Vk.MENU) }, Modifier.weight(1f), hint = "right-click")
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
  Text(
    "Tip: F5 refreshes, F2 renames, F11 toggles full screen in most apps.",
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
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
    sc("Settings", Vk.WIN, Vk.letter('I')), sc("Run", Vk.WIN, Vk.letter('R')), sc("Search", Vk.WIN, Vk.letter('S')),
    sc("Clipboard", Vk.WIN, Vk.letter('V')), sc("Emoji", Vk.WIN, Vk.PERIOD), sc("Display mode", Vk.WIN, Vk.letter('P')),
  ),
)

@Composable
private fun Shortcuts(conn: Connection) {
  shortcutGroups.forEach { (title, list) ->
    SectionTitle(title, Modifier.padding(start = 4.dp))
    list.chunked(3).forEach { row ->
      KeyRow {
        row.forEach { s -> KeyButton(s.label, { conn.combo(s.keys) }, Modifier.weight(1f), hint = Vk.comboName(s.keys), height = 62) }
        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
      }
    }
  }
}

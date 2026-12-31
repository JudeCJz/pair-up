package com.pairup.app.tasks

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pairup.app.ui.LeaveHandler
import com.pairup.app.ui.PageBack
import com.pairup.app.ui.PageTitle
import com.pairup.app.ui.Jn
import com.pairup.app.ui.Undo
import com.pairup.app.ui.app
import com.pairup.app.ui.rememberHaptic
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private val TermBack = Color(0xFF0B0C0E)
private val TermText = Color(0xFFDADDE1)

/**
 * Remote terminal: the PC's shells as tabs, over the local network or the internet. They run on
 * the PC, so leaving this page or losing the link never ends one.
 */
@Composable
fun TerminalScreen(onBack: () -> Unit, embedded: Boolean = false) {
  val context = LocalContext.current
  val state by Terminal.state.collectAsState()
  val note by Terminal.note.collectAsState()
  val commands by app.prefs.commands.collectAsState()
  val haptic = rememberHaptic()
  var input by rememberSaveable { mutableStateOf("") }
  var fontSp by rememberSaveable { mutableIntStateOf(12) }
  val history = remember { ArrayList<String>() }
  val allSessions by Terminal.sessions.collectAsState()
  val hidden by Terminal.hidden.collectAsState()
  val sessions = allSessions.filter { it.id !in hidden }
  var live by remember { mutableStateOf(app.prefs.termLive) }
  val current by Terminal.current.collectAsState()
  val scope = rememberCoroutineScope()
  var choosing by remember { mutableStateOf(false) }
  var showSnatch by remember { mutableStateOf(false) }
  var showPcKeyboard by rememberSaveable { mutableStateOf(false) }
  var checked by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }

  // Back on the page (or in the app): straight to the shell that was open, else the newest one.
  LifecycleStartEffect(Unit) {
    val job = scope.launch {
      if (Terminal.current.value != 0) Terminal.open(context, Terminal.current.value)
      while (true) {
        val ok = withContext(Dispatchers.IO) { Terminal.refresh(context) }
        if (ok && !checked) {
          if (Terminal.state.value == Terminal.State.OFF) Terminal.sessions.value.lastOrNull { it.id !in Terminal.hidden.value }?.let { Terminal.open(context, it.id) }
        }
        checked = true
        delay(4000)
      }
    }
    onStopOrDispose { job.cancel(); Terminal.detach() }
  }

  fun start(shell: Int) { choosing = false; Terminal.open(context, 0, shell) }

  /** Closing hides the tab at once and asks "Undo?"; the shell on the PC ends when the time is up. */
  fun end(id: Int) {
    val number = sessions.indexOfFirst { it.id == id } + 1
    val wasCurrent = id == current
    val appContext = context.applicationContext
    Terminal.hidden.value = Terminal.hidden.value + id
    if (wasCurrent) {
      Terminal.detach()
      Terminal.current.value = 0
      sessions.lastOrNull { it.id != id }?.let { Terminal.open(context, it.id) }
    }
    Undo.offer(
      "Terminal $number closed",
      onUndo = {
        Terminal.hidden.value = Terminal.hidden.value - id
        if (wasCurrent) Terminal.open(appContext, id)
      },
      commit = {
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
          Terminal.end(appContext, id)
          Terminal.hidden.value = Terminal.hidden.value - id
        }
      },
    )
  }
  if (!embedded) LeaveHandler(onBack)

  fun submit() {
    Terminal.send(input + "\r")
    if (input.isNotBlank() && history.lastOrNull() != input) history.add(input)
    input = ""
  }

  Box(
    Modifier
      .fillMaxSize()
      .background(if (embedded) Jn.Card else Jn.Black)
      .then(if (embedded) Modifier else Modifier.safeDrawingPadding().imePadding()),
  ) {
    Column(Modifier.fillMaxSize()) {
      Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!embedded) {
          PageBack(onBack)
          PageTitle("Terminal", MaterialTheme.typography.titleSmall)
        }
        TextButton(
          onClick = {
            live = !live
            app.prefs.termLive = live
            Toast.makeText(context, if (live) "Live typing: every key goes to the PC" else "Line typing: sent when you press Enter", Toast.LENGTH_SHORT).show()
          },
          modifier = Modifier.width(56.dp),
        ) { Text(if (live) "Live" else "Line", color = if (live) Jn.Red else Jn.Muted) }
        TextButton(onClick = { fontSp = (fontSp - 1).coerceAtLeast(8) }, modifier = Modifier.width(48.dp)) { Text("A-", color = Jn.Muted) }
        TextButton(onClick = { fontSp = (fontSp + 1).coerceAtMost(20) }, modifier = Modifier.width(48.dp)) { Text("A+", color = Jn.Muted) }
        IconButton(onClick = { showPcKeyboard = !showPcKeyboard }) {
          Icon(Icons.Filled.Keyboard, "PC keyboard", tint = if (showPcKeyboard) Jn.Red else Jn.White)
        }
        IconButton(onClick = {
          val text = Terminal.read { t -> t.lines.joinToString("\n") { String(it.chars, 0, it.used()) }.trimEnd() }
          context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Terminal", text))
          Toast.makeText(context, "Output copied", Toast.LENGTH_SHORT).show()
        }) { Icon(Icons.Filled.ContentCopy, "Copy everything", tint = Jn.Muted) }
        if (current != 0) IconButton(onClick = {
          val id = current
          scope.launch {
            val ok = withContext(Dispatchers.IO) { Terminal.showOnPc(context, id) }
            Toast.makeText(context, if (ok) "Open on the PC. Both show the same terminal." else "Couldn't open it on the PC", Toast.LENGTH_SHORT).show()
          }
        }) {
          val onPc = sessions.any { it.id == current && it.onPc }
          Icon(Icons.Filled.DesktopWindows, "Show this terminal on the PC", tint = if (onPc) Jn.Red else Jn.White)
        }
      }

      // One tab per shell.
      if (sessions.isNotEmpty() || current != 0) Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
      ) {
        sessions.forEachIndexed { i, t ->
          val active = t.id == current
          Row(
            Modifier.clip(RoundedCornerShape(10.dp)).background(if (active) TermBack else Jn.Card)
              .clickable { if (!active || state == Terminal.State.OFF) Terminal.open(context, t.id) },
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              "${i + 1}  ${if (t.shell == 1) "cmd" else "PowerShell"}", maxLines = 1,
              color = if (active) Jn.Red else Jn.Muted, style = MaterialTheme.typography.labelMedium,
              modifier = Modifier.padding(start = 12.dp, top = 9.dp, bottom = 9.dp),
            )
            Icon(
              Icons.Filled.Close, "End terminal ${i + 1}", tint = Jn.Muted,
              modifier = Modifier.clickable { end(t.id) }.padding(9.dp).size(14.dp),
            )
          }
        }
        IconButton(onClick = { choosing = true }, modifier = Modifier.size(34.dp)) { Icon(Icons.Filled.Add, "New terminal", tint = Jn.White) }
        Row(
          Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Jn.Card)
            .clickable { showSnatch = true }
            .padding(horizontal = 10.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Icon(Icons.Filled.Laptop, null, tint = Jn.White, modifier = Modifier.size(14.dp))
          Text("Snatch from PC", color = Jn.White, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
      }

      BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().background(TermBack).padding(horizontal = 6.dp, vertical = 4.dp)) {
        val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = fontSp.sp, lineHeight = (fontSp * 1.25f).sp, color = TermText)
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val cell = remember(fontSp, density) { measurer.measure("M".repeat(20), style).size }
        val cols = (constraints.maxWidth * 20 / cell.width.coerceAtLeast(1)).coerceIn(20, 200)
        val rows = (constraints.maxHeight / cell.height.coerceAtLeast(1)).coerceIn(5, 100)
        LaunchedEffect(cols, rows) {
          delay(150) // the keyboard sliding in changes the height many times
          Terminal.resize(cols, rows)
        }
        Output(style, with(density) { (cell.width / 20f).toDp() })
        if ((state == Terminal.State.OFF && checked) || choosing) {
          Column(
            Modifier.align(Alignment.Center).clip(RoundedCornerShape(14.dp)).background(Jn.Card).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text(
              (if (choosing) null else note) ?: "New terminal", color = Jn.Muted, style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              TextButton(onClick = { start(0) }) { Text("PowerShell", color = Jn.Red) }
              TextButton(onClick = { start(1) }) { Text("Command Prompt", color = Jn.Red) }
              if (choosing) TextButton(onClick = { choosing = false }) { Text("Cancel", color = Jn.Muted) }
            }
            TextButton(onClick = { choosing = false; showSnatch = true }) {
              Icon(Icons.Filled.Laptop, null, tint = Jn.White, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(6.dp))
              Text("Snatch from PC", color = Jn.White)
            }
          }
        } else if (state != Terminal.State.RUNNING) {
          Text(
            "Connecting…", color = Jn.White,
            modifier = Modifier.align(Alignment.TopEnd).clip(RoundedCornerShape(8.dp)).background(Jn.Card).padding(horizontal = 10.dp, vertical = 5.dp),
          )
        }
      }

      val on = state == Terminal.State.RUNNING
      Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        @Composable
        fun key(label: String, seq: String) = Key(label) { if (on) { haptic(); Terminal.send(seq) } }
        key("Ctrl+C", "\u0003")
        key("Tab", "\t")
        key("Shift+Tab", "\u001b[Z")
        key("Esc", "\u001b")
        key("↑", "\u001b[A")
        key("↓", "\u001b[B")
        key("←", "\u001b[D")
        key("→", "\u001b[C")
        key("Enter", "\r")
        key("Bksp", "\u007f")
        key("Del", "\u001b[3~")
        key("Home", "\u001b[H")
        key("End", "\u001b[F")
        key("PgUp", "\u001b[5~")
        key("PgDn", "\u001b[6~")
        key("Ctrl+A", "\u0001")
        key("Ctrl+E", "\u0005")
        key("Ctrl+R", "\u0012")
        key("Ctrl+L", "\u000c")
        key("Ctrl+Z", "\u001a")
        key("Ctrl+D", "\u0004")
      }
      if (commands.isNotEmpty()) Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        commands.forEach { c ->
          Row(
            Modifier.clip(RoundedCornerShape(8.dp)).background(Jn.Card),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              c, maxLines = 1, color = Jn.White, style = MaterialTheme.typography.labelMedium,
              modifier = Modifier.clickable { if (on) { haptic(); Terminal.send(c + "\r") } }.padding(start = 10.dp, top = 9.dp, bottom = 9.dp, end = 4.dp),
            )
            Icon(
              Icons.Filled.Close, "Remove $c", tint = Jn.Muted,
              modifier = Modifier.clickable { app.prefs.setCommands(commands - c) }.padding(8.dp).heightIn(max = 14.dp),
            )
          }
        }
      }
      if (showPcKeyboard) {
        com.pairup.app.ui.screens.PortraitKeyboard(
          onRotate = { showPcKeyboard = false },
          modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
          onTermInput = { seq -> if (on) Terminal.send(seq) },
        )
      }
      if (live) LiveInput(on) else Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        BasicTextField(
          value = input,
          onValueChange = { input = it },
          singleLine = true,
          textStyle = TextStyle(color = Jn.White, fontFamily = FontFamily.Monospace, fontSize = 14.sp),
          cursorBrush = SolidColor(Jn.Red),
          // No suggestions or capital letters: this is typed exactly as it stands.
          keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Send,
          ),
          keyboardActions = KeyboardActions(onSend = { if (on) submit() }),
          modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Jn.Card).padding(horizontal = 12.dp, vertical = 12.dp),
          decorationBox = { inner ->
            if (input.isEmpty()) Text("Type a command", color = Jn.Muted, fontSize = 14.sp)
            inner()
          },
        )
        if (input.isBlank() && history.isNotEmpty()) {
          TextButton(onClick = { input = history.last() }) { Text("Last", color = Jn.Muted) }
        } else if (input.isNotBlank()) {
          IconButton(onClick = {
            if (input !in commands) app.prefs.setCommands(commands + input)
            Toast.makeText(context, "Saved as a button", Toast.LENGTH_SHORT).show()
          }) { Icon(Icons.Filled.BookmarkAdd, "Save as a button", tint = Jn.Muted) }
        }
        IconButton(onClick = { haptic(); submit() }, enabled = on) {
          Icon(Icons.AutoMirrored.Filled.Send, "Run", tint = if (on) Jn.Red else Jn.Muted)
        }
      }
    }
  }
  if (showSnatch) {
    SnatchPcTerminalDialog(
      onDismiss = { showSnatch = false },
      onPick = { item ->
        showSnatch = false
        choosing = false
        Terminal.snatchPcTerminal(context, item.pid)
      },
    )
  }
}

@Composable
private fun SnatchPcTerminalDialog(
  onDismiss: () -> Unit,
  onPick: (PcTerminal) -> Unit,
) {
  val context = LocalContext.current
  var items by remember { mutableStateOf<List<PcTerminal>>(emptyList()) }
  var loading by remember { mutableStateOf(true) }
  var error by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(Unit) {
    loading = true
    error = null
    runCatching { withContext(Dispatchers.IO) { Terminal.listPcTerminals(context) } }
      .onSuccess { items = it; loading = false }
      .onFailure { error = it.message ?: "Can't list PC terminals"; loading = false }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = Jn.Dialog,
    titleContentColor = Jn.White,
    title = { Text("Snatch from PC") },
    text = {
      Box(Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 320.dp)) {
        when {
          loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(24.dp), strokeWidth = 2.dp)
          error != null -> Text(error!!, color = Jn.Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.align(Alignment.Center))
          items.isEmpty() -> Text("No running terminals found on the PC.", color = Jn.Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.align(Alignment.Center))
          else -> LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(items.size, key = { items[it].pid }) { i ->
              val item = items[i]
              val kindLabel = when (item.kind) {
                0 -> "PowerShell"
                1 -> "cmd"
                else -> "Terminal"
              }
              Row(
                Modifier
                  .fillMaxWidth()
                  .clip(RoundedCornerShape(8.dp))
                  .background(Jn.Card)
                  .clickable { onPick(item) }
                  .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Icon(Icons.Filled.Laptop, null, tint = Jn.Red, modifier = Modifier.size(18.dp))
                Column(Modifier.weight(1f)) {
                  Text(
                    item.title.ifBlank { kindLabel },
                    color = Jn.White,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                  Text(
                    "$kindLabel  PID ${item.pid}",
                    color = Jn.Muted,
                    style = MaterialTheme.typography.labelSmall,
                  )
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("Close", color = Jn.Muted) }
    },
  )
}

/**
 * Live typing: every key is sent to the PC the moment it is typed, so programs that react to single
 * keys work (the / command menu of AI tools, Tab completion, history with the arrows). The field
 * only mirrors what was typed; a hidden character at its start catches Backspace on an empty field.
 */
@Composable
private fun LiveInput(on: Boolean) {
  val start = "\u200B"
  var text by remember { mutableStateOf(start) }
  val haptic = rememberHaptic()
  fun enter() { haptic(); Terminal.send("\r"); text = start }
  Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    BasicTextField(
      value = text,
      onValueChange = { new ->
        if (!on) return@BasicTextField
        if (!new.startsWith(start)) {
          Terminal.send("\u007f") // Backspace with nothing typed since the last Enter
          text = start
          return@BasicTextField
        }
        var common = 0
        while (common < text.length && common < new.length && text[common] == new[common]) common++
        val gone = text.length - common
        val added = new.substring(common)
        if (gone > 0) Terminal.send("\u007f".repeat(gone))
        if (added.isNotEmpty()) Terminal.send(added.replace("\n", "\r"))
        text = if (new.length > 80) start else new
      },
      singleLine = true,
      textStyle = TextStyle(color = Jn.White, fontFamily = FontFamily.Monospace, fontSize = 14.sp),
      cursorBrush = SolidColor(Jn.Red),
      // A password-type keyboard has no suggestions that rewrite words behind the PC's back.
      keyboardOptions = KeyboardOptions(
        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Send,
      ),
      keyboardActions = KeyboardActions(onSend = { if (on) enter() }),
      modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Jn.Card).padding(horizontal = 12.dp, vertical = 12.dp),
      decorationBox = { inner ->
        if (text == start) Text("Live: keys go straight to the PC", color = Jn.Muted, fontSize = 14.sp)
        inner()
      },
    )
    IconButton(onClick = ::enter, enabled = on) {
      Icon(Icons.AutoMirrored.Filled.Send, "Enter", tint = if (on) Jn.Red else Jn.Muted)
    }
  }
}

@Composable
private fun Key(label: String, onClick: () -> Unit) {
  Text(
    label, color = Jn.White, style = MaterialTheme.typography.labelMedium,
    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Jn.Card).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
  )
}

@Composable
private fun Output(style: TextStyle, cellWidth: Dp) {
  // A snapshot of the lines, at most 30 times a second: a program printing nonstop must not
  // keep the phone busy drawing.
  var shown by remember { mutableStateOf(emptyList<AnnotatedString>()) }
  var cols by remember { mutableIntStateOf(1) }
  LaunchedEffect(Unit) {
    var last = -1
    while (true) {
      Terminal.version.first { it != last }
      last = Terminal.version.value
      shown = Terminal.read { t ->
        cols = t.cols
        val end = (t.lines.indexOfLast { it.used() > 0 } + 1).coerceAtLeast(t.lines.size - t.rows + t.y + 1)
        val cursorLine = t.lines.size - t.rows + t.y
        List(end) { i -> render(t.lines[i], if (i == cursorLine && Terminal.state.value == Terminal.State.RUNNING) t.x else -1) }
      }
      delay(33)
    }
  }
  val list = rememberLazyListState()
  LaunchedEffect(Unit) {
    // Follow the output, unless the user scrolled up to read.
    var count = 0
    snapshotFlow { shown.size }.collect { n ->
      val info = list.layoutInfo
      val atEnd = (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= count - 3
      count = n
      if (n > 0 && atEnd) list.scrollToItem(n - 1)
    }
  }
  // Wider than the phone only while the window on the PC decides the size: then it scrolls sideways.
  BoxWithConstraints(Modifier.fillMaxSize()) {
  val width = maxOf(maxWidth, cellWidth * cols)
  Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) { SelectionContainer {
    LazyColumn(Modifier.width(width).fillMaxHeight(), state = list) {
      items(shown.size) { Text(shown.getOrNull(it) ?: AnnotatedString(""), style = style, maxLines = 1, softWrap = false) }
    }
  } }
  }
}

private fun render(l: TermScreen.Line, cursor: Int): AnnotatedString = buildAnnotatedString {
  val n = maxOf(l.used(), cursor + 1)
  if (n == 0) { append(" "); return@buildAnnotatedString }
  append(String(l.chars, 0, n))
  var i = 0
  while (i < n) {
    val c = l.colors[i]
    var j = i + 1
    while (j < n && l.colors[j] == c) j++
    if (c != 0) addStyle(SpanStyle(color = Color(c)), i, j)
    i = j
  }
  if (cursor in 0 until n) addStyle(SpanStyle(background = Color(0xFF8A8F98), color = TermBack), cursor, cursor + 1)
}

package com.pcremote.app.tasks

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.app.net.Proto
import com.pcremote.app.net.SecureSocket
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.app
import com.pcremote.app.ui.rememberHaptic
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * The running shell (stream kind 29). Lives outside the page, so a long command keeps going while
 * the user looks at another page; it ends with the End button or when the link drops.
 */
object Terminal {
  enum class State { OFF, STARTING, RUNNING }

  val state = MutableStateFlow(State.OFF)
  /** Why the last shell ended, for the page. */
  val note = MutableStateFlow<String?>(null)
  /** Goes up when the screen changed (at most every 16 ms worth of reads). */
  val version = MutableStateFlow(0)
  var shell = 0
    private set

  private val lock = Any()
  private var screen = TermScreen(48, 30)
  private var session: Session? = null

  private class Session(val out: LinkedBlockingQueue<ByteArray> = LinkedBlockingQueue()) {
    @Volatile var socket: SecureSocket? = null
    @Volatile var ended = false
  }

  fun <T> read(f: (TermScreen) -> T): T = synchronized(lock) { f(screen) }

  fun start(context: Context, shell: Int, cols: Int, rows: Int) {
    stop(null)
    this.shell = shell
    val s = Session()
    synchronized(lock) { screen = TermScreen(cols, rows) }
    session = s
    note.value = null
    state.value = State.STARTING
    version.value++
    Thread({ run(context.applicationContext, s, cols, rows) }, "pcremote-term").apply { isDaemon = true }.start()
  }

  fun stop(why: String? = null) {
    val s = session ?: return
    session = null
    s.ended = true
    s.out.offer(ByteArray(0))
    Thread({ runCatching { s.socket?.close() } }, "pcremote-term-close").start()
    note.value = why
    state.value = State.OFF
  }

  fun send(text: String) {
    if (text.isNotEmpty()) session?.out?.offer(byteArrayOf(1) + text.toByteArray(Charsets.UTF_8))
  }

  fun resize(cols: Int, rows: Int) {
    val changed = synchronized(lock) { (screen.cols != cols || screen.rows != rows).also { screen.resize(cols, rows) } }
    if (!changed) return
    version.value++
    session?.out?.offer(ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put(2).putShort(cols.toShort()).putShort(rows.toShort()).array())
  }

  private fun run(context: Context, s: Session, cols: Int, rows: Int) {
    fun end(why: String) { if (session === s) stop(why) }
    var answered = false
    try {
      val sock = Streams.open(context, Proto.STREAM_TERM)
      s.socket = sock
      if (s.ended) { sock.close(); return }
      sock.setReadTimeout(15_000)
      sock.send(ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put(shell.toByte()).putShort(cols.toShort()).putShort(rows.toShort()).array())
      val first = sock.recv()
      answered = true
      when (first.firstOrNull()?.toInt()) {
        0 -> {}
        -1 -> return end("Turned off on the PC. In its tray menu: Settings, \"Allow files, commands and terminal\".")
        else -> return end(String(first, 1, maxOf(0, first.size - 1), Charsets.UTF_8).ifEmpty { "The PC couldn't start it" })
      }
      sock.setReadTimeout(0)
      if (session === s) state.value = State.RUNNING
      Thread({
        try {
          while (true) {
            val m = s.out.take()
            if (s.ended) break
            sock.send(m)
          }
        } catch (_: Exception) {
        }
      }, "pcremote-term-tx").apply { isDaemon = true }.start()
      while (!s.ended) {
        val f = sock.recv()
        when (f.firstOrNull()?.toInt()) {
          1 -> {
            val reply = synchronized(lock) {
              if (session !== s) return
              screen.feed(String(f, 1, f.size - 1, Charsets.UTF_8))
              screen.replies.toString().also { screen.replies.clear() }
            }
            send(reply)
            version.value++
          }
          2 -> return end("The shell ended")
        }
      }
    } catch (_: Streams.NotPaired) {
      end("Pair with a PC first")
    } catch (_: EOFException) {
      end(if (answered) "The shell ended" else "Update PC Remote on the PC to use the terminal")
    } catch (_: Exception) {
      end(if (answered) "Lost the connection to the PC" else "Can't reach the PC")
    } finally {
      runCatching { s.socket?.close() }
    }
  }
}

private val TermBack = Color(0xFF0B0C0E)
private val TermText = Color(0xFFDADDE1)

/** Remote terminal: PowerShell or cmd on the PC, over the local network or the internet. */
@Composable
fun TerminalScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val state by Terminal.state.collectAsState()
  val note by Terminal.note.collectAsState()
  val commands by app.prefs.commands.collectAsState()
  val haptic = rememberHaptic()
  var input by rememberSaveable { mutableStateOf("") }
  var fontSp by rememberSaveable { mutableIntStateOf(12) }
  var grid by remember { mutableStateOf(48 to 30) }
  val history = remember { ArrayList<String>() }
  BackHandler(onBack = onBack)

  fun submit() {
    Terminal.send(input + "\r")
    if (input.isNotBlank() && history.lastOrNull() != input) history.add(input)
    input = ""
  }

  Box(Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding().imePadding()) {
    Column(Modifier.fillMaxSize()) {
      Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) }
        Text(
          if (state == Terminal.State.OFF) "Terminal" else if (Terminal.shell == 1) "cmd" else "PowerShell",
          maxLines = 1,
          style = MaterialTheme.typography.titleSmall, color = Jn.White, modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { fontSp = (fontSp - 1).coerceAtLeast(8) }, modifier = Modifier.width(48.dp)) { Text("A-", color = Jn.Muted) }
        TextButton(onClick = { fontSp = (fontSp + 1).coerceAtMost(20) }, modifier = Modifier.width(48.dp)) { Text("A+", color = Jn.Muted) }
        IconButton(onClick = {
          val text = Terminal.read { t -> t.lines.joinToString("\n") { String(it.chars, 0, it.used()) }.trimEnd() }
          context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Terminal", text))
          Toast.makeText(context, "Output copied", Toast.LENGTH_SHORT).show()
        }) { Icon(Icons.Filled.ContentCopy, "Copy everything", tint = Jn.Muted) }
        if (state != Terminal.State.OFF) IconButton(onClick = { Terminal.stop("Ended") }) { Icon(Icons.Filled.Close, "End the shell", tint = Jn.Red) }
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
          grid = cols to rows
          Terminal.resize(cols, rows)
        }
        Output(style)
        if (state == Terminal.State.OFF) {
          Column(
            Modifier.align(Alignment.Center).clip(RoundedCornerShape(14.dp)).background(Jn.Card).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            note?.let { Text(it, color = Jn.Muted, style = MaterialTheme.typography.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              TextButton(onClick = { Terminal.start(context, 0, grid.first, grid.second) }) { Text("PowerShell", color = Jn.Red) }
              TextButton(onClick = { Terminal.start(context, 1, grid.first, grid.second) }) { Text("Command Prompt", color = Jn.Red) }
            }
          }
        } else if (state == Terminal.State.STARTING) {
          Text("Starting…", color = Jn.Muted, modifier = Modifier.align(Alignment.Center))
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
        key("Esc", "\u001b")
        key("↑", "\u001b[A")
        key("↓", "\u001b[B")
        key("←", "\u001b[D")
        key("→", "\u001b[C")
        key("Enter", "\r")
        key("Bksp", "\u007f")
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
      Row(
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
}

@Composable
private fun Key(label: String, onClick: () -> Unit) {
  Text(
    label, color = Jn.White, style = MaterialTheme.typography.labelMedium,
    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Jn.Card).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
  )
}

@Composable
private fun Output(style: TextStyle) {
  // A snapshot of the lines, at most 30 times a second: a program printing nonstop must not
  // keep the phone busy drawing.
  var shown by remember { mutableStateOf(emptyList<AnnotatedString>()) }
  LaunchedEffect(Unit) {
    var last = -1
    while (true) {
      Terminal.version.first { it != last }
      last = Terminal.version.value
      shown = Terminal.read { t ->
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
  SelectionContainer {
    LazyColumn(Modifier.fillMaxSize(), state = list) {
      items(shown.size) { Text(shown.getOrNull(it) ?: AnnotatedString(""), style = style, maxLines = 1, softWrap = false) }
    }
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

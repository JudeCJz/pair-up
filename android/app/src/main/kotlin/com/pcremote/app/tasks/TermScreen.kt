package com.pcremote.app.tasks

/**
 * A small VT terminal: turns the PC console's output (text plus escape sequences) into lines of
 * characters and colors. No Android classes in here, so it runs in plain unit tests.
 *
 * The last [rows] lines are the console's screen; everything above is history. Not thread-safe:
 * the session guards it.
 */
class TermScreen(var cols: Int, var rows: Int, private val maxHistory: Int = 3000) {
  class Line(n: Int) {
    var chars = CharArray(n) { ' ' }
    /** Color per cell: 0 = default, else ARGB. */
    var colors = IntArray(n)

    fun blank(from: Int, to: Int) {
      for (i in from.coerceAtLeast(0) until to.coerceAtMost(chars.size)) { chars[i] = ' '; colors[i] = 0 }
    }

    /** Length without trailing blanks. */
    fun used(): Int {
      var n = chars.size
      while (n > 0 && chars[n - 1] == ' ') n--
      return n
    }
  }

  val lines = ArrayList<Line>().apply { repeat(rows) { add(Line(cols)) } }
  var x = 0
    private set
  /** Cursor row on the screen (not counting history). */
  var y = 0
    private set
  /** What the terminal must send back (cursor position and identity reports). */
  val replies = StringBuilder()

  private var color = 0
  private var bold = false
  private var savedX = 0
  private var savedY = 0
  /** The cursor sits past the last column: the next character starts a new line. */
  private var wrap = false

  private enum class St { TEXT, ESC, CSI, OSC, OSC_ESC, SKIP1 }
  private var st = St.TEXT
  private val args = StringBuilder()

  private val top get() = lines.size - rows
  private fun line(row: Int) = lines[top + row]

  fun resize(newCols: Int, newRows: Int) {
    if (newCols == cols && newRows == rows) return
    if (newCols != cols) for (l in lines) {
      val old = l.chars.size
      l.chars = l.chars.copyOf(newCols)
      l.colors = l.colors.copyOf(newCols)
      for (i in old until newCols) l.chars[i] = ' '
    }
    val cursor = top + y // the same line of text before and after
    // Shrinking drops empty lines under the cursor first, so the text stays where it is.
    if (newRows < rows) {
      var drop = rows - newRows
      while (drop > 0 && lines.size - 1 > cursor && lines.last().used() == 0) { lines.removeAt(lines.size - 1); drop-- }
      // The rest scrolls into history.
    }
    cols = newCols
    rows = newRows
    while (lines.size < rows) lines.add(Line(cols))
    x = x.coerceAtMost(cols - 1)
    y = (cursor - top).coerceIn(0, rows - 1)
    wrap = false
  }

  fun feed(s: String) { for (c in s) feed(c) }

  private fun feed(c: Char) {
    when (st) {
      St.TEXT -> text(c)
      St.ESC -> {
        st = St.TEXT
        when (c) {
          '[' -> { args.clear(); st = St.CSI }
          ']', 'P', '_', '^' -> st = St.OSC
          '(', ')', '#', '%' -> st = St.SKIP1
          '7' -> { savedX = x; savedY = y }
          '8' -> moveTo(savedX, savedY)
          'M' -> if (y > 0) y-- else insertLines(0, 1)
          'D' -> newLine()
          'E' -> { x = 0; newLine() }
          'c' -> { color = 0; bold = false; clearScreen(); moveTo(0, 0) }
        }
      }
      St.CSI -> if (c in '@'..'~') { st = St.TEXT; csi(c) } else if (args.length < 64) args.append(c)
      St.OSC -> if (c == '\u0007') st = St.TEXT else if (c == '\u001b') st = St.OSC_ESC
      St.OSC_ESC -> st = St.TEXT
      St.SKIP1 -> st = St.TEXT
    }
  }

  private fun text(c: Char) {
    when (c) {
      '\u001b' -> st = St.ESC
      '\r' -> { x = 0; wrap = false }
      '\n' -> newLine()
      '\b' -> { if (x > 0) x--; wrap = false }
      '\t' -> { x = ((x / 8 + 1) * 8).coerceAtMost(cols - 1) }
      else -> if (c >= ' ' && c != '\u007f') {
        if (wrap) { x = 0; newLine() }
        val l = line(y)
        l.chars[x] = c
        l.colors[x] = if (color == 0 && bold) BOLD_WHITE else color
        if (x == cols - 1) wrap = true else x++
      }
    }
  }

  private fun newLine() {
    wrap = false
    if (y < rows - 1) { y++; return }
    lines.add(Line(cols))
    if (lines.size > rows + maxHistory + 200) lines.subList(0, 200).clear()
  }

  private fun moveTo(nx: Int, ny: Int) {
    x = nx.coerceIn(0, cols - 1)
    y = ny.coerceIn(0, rows - 1)
    wrap = false
  }

  private fun clearScreen() { for (r in 0 until rows) line(r).blank(0, cols) }

  private fun insertLines(at: Int, n: Int) = repeat(n.coerceAtMost(rows - at)) {
    lines.removeAt(lines.size - 1)
    lines.add(top + at + 1, Line(cols)) // top is one lower until this add
  }

  private fun deleteLines(at: Int, n: Int) = repeat(n.coerceAtMost(rows - at)) {
    lines.removeAt(top + at)
    lines.add(Line(cols))
  }

  private fun csi(cmd: Char) {
    val raw = args.toString()
    if (raw.startsWith("?") || raw.startsWith(">") || raw.startsWith("=")) return // modes we don't need
    val p = raw.split(';').map { it.takeWhile(Char::isDigit).toIntOrNull() }
    fun n(i: Int, def: Int = 1) = (p.getOrNull(i) ?: 0).let { if (it == 0) def else it }
    when (cmd) {
      'A' -> moveTo(x, y - n(0))
      'B', 'e' -> moveTo(x, y + n(0))
      'C', 'a' -> moveTo(x + n(0), y)
      'D' -> moveTo(x - n(0), y)
      'E' -> moveTo(0, y + n(0))
      'F' -> moveTo(0, y - n(0))
      'G', '`' -> moveTo(n(0) - 1, y)
      'd' -> moveTo(x, n(0) - 1)
      'H', 'f' -> moveTo(n(1) - 1, n(0) - 1)
      'J' -> when (p[0] ?: 0) {
        0 -> { line(y).blank(x, cols); for (r in y + 1 until rows) line(r).blank(0, cols) }
        1 -> { line(y).blank(0, x + 1); for (r in 0 until y) line(r).blank(0, cols) }
        2 -> clearScreen()
        3 -> if (top > 0) lines.subList(0, top).clear()
      }
      'K' -> when (p[0] ?: 0) {
        0 -> line(y).blank(x, cols)
        1 -> line(y).blank(0, x + 1)
        2 -> line(y).blank(0, cols)
      }
      'X' -> line(y).blank(x, x + n(0))
      'P' -> line(y).let { l ->
        val k = n(0).coerceAtMost(cols - x)
        l.chars.copyInto(l.chars, x, x + k, cols)
        l.colors.copyInto(l.colors, x, x + k, cols)
        l.blank(cols - k, cols)
      }
      '@' -> line(y).let { l ->
        val k = n(0).coerceAtMost(cols - x)
        l.chars.copyInto(l.chars, x + k, x, cols - k)
        l.colors.copyInto(l.colors, x + k, x, cols - k)
        l.blank(x, x + k)
      }
      'L' -> insertLines(y, n(0))
      'M' -> deleteLines(y, n(0))
      'S' -> repeat(n(0).coerceAtMost(rows)) { lines.add(Line(cols)) }
      'm' -> sgr(p)
      's' -> { savedX = x; savedY = y }
      'u' -> moveTo(savedX, savedY)
      'n' -> if (p[0] == 6) replies.append("\u001b[${y + 1};${x + 1}R")
      'c' -> replies.append("\u001b[?1;0c")
    }
  }

  private fun sgr(p: List<Int?>) {
    var i = 0
    while (i < p.size) {
      when (val v = p[i] ?: 0) {
        0 -> { color = 0; bold = false }
        1 -> bold = true
        22 -> bold = false
        in 30..37 -> color = BASE[v - 30 + if (bold) 8 else 0]
        in 90..97 -> color = BASE[v - 90 + 8]
        39 -> color = 0
        38, 48 -> {
          var c = 0
          when (p.getOrNull(i + 1)) {
            5 -> { c = indexed(p.getOrNull(i + 2) ?: 7); i += 2 }
            2 -> { c = rgb(p.getOrNull(i + 2) ?: 0, p.getOrNull(i + 3) ?: 0, p.getOrNull(i + 4) ?: 0); i += 4 }
          }
          if (v == 38) color = c
        }
      }
      i++
    }
  }

  companion object {
    private const val BOLD_WHITE = 0xFFFFFFFF.toInt()
    // Lifted a little from the classic palette: dark blue on black is unreadable on a phone.
    private val BASE = intArrayOf(
      0xFF7A7A7A.toInt(), 0xFFE5534B.toInt(), 0xFF3FB950.toInt(), 0xFFD4A72C.toInt(),
      0xFF5B9BF5.toInt(), 0xFFBF7AF0.toInt(), 0xFF39C5CF.toInt(), 0xFFD0D0D0.toInt(),
      0xFF9A9A9A.toInt(), 0xFFFF7B72.toInt(), 0xFF6FDD8B.toInt(), 0xFFF2CC60.toInt(),
      0xFF82B6FF.toInt(), 0xFFD2A8FF.toInt(), 0xFF76E3EA.toInt(), 0xFFFFFFFF.toInt(),
    )

    private fun rgb(r: Int, g: Int, b: Int) =
      (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun indexed(n: Int): Int = when (n) {
      in 0..15 -> BASE[n]
      in 16..231 -> (n - 16).let { k ->
        fun step(v: Int) = if (v == 0) 0 else 55 + v * 40
        rgb(step(k / 36), step(k / 6 % 6), step(k % 6))
      }
      else -> (8 + (n - 232) * 10).let { rgb(it, it, it) }
    }
  }
}

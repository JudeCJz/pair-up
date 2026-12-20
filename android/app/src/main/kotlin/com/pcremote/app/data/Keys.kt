package com.pcremote.app.data

/** Windows virtual-key codes, plus readable names for showing shortcuts like "Ctrl+Shift+T". */
object Vk {
  const val BACK = 0x08
  const val TAB = 0x09
  const val ENTER = 0x0D
  const val SHIFT = 0xA0
  const val CTRL = 0xA2
  const val ALT = 0xA4
  const val WIN = 0x5B
  const val PAUSE = 0x13
  const val CAPS = 0x14
  const val ESC = 0x1B
  const val SPACE = 0x20
  const val PGUP = 0x21
  const val PGDN = 0x22
  const val END = 0x23
  const val HOME = 0x24
  const val LEFT = 0x25
  const val UP = 0x26
  const val RIGHT = 0x27
  const val DOWN = 0x28
  const val PRTSC = 0x2C
  const val INSERT = 0x2D
  const val DELETE = 0x2E
  const val MENU = 0x5D
  const val F1 = 0x70
  const val BROWSER_BACK = 0xA6
  const val BROWSER_FORWARD = 0xA7
  const val BROWSER_REFRESH = 0xA8
  const val BROWSER_HOME = 0xAC
  const val VOL_MUTE = 0xAD
  const val VOL_DOWN = 0xAE
  const val VOL_UP = 0xAF
  const val NEXT_TRACK = 0xB0
  const val PREV_TRACK = 0xB1
  const val STOP = 0xB2
  const val PLAY_PAUSE = 0xB3
  const val PLUS = 0xBB
  const val MINUS = 0xBD
  const val PERIOD = 0xBE
  const val SLASH = 0xBF
  const val BACKTICK = 0xC0
  const val SEMICOLON = 0xBA
  const val COMMA = 0xBC
  const val LBRACKET = 0xDB
  const val BACKSLASH = 0xDC
  const val RBRACKET = 0xDD
  const val QUOTE = 0xDE
  const val SCROLL = 0x91

  fun letter(c: Char) = c.uppercaseChar().code // 'A'..'Z' and '0'..'9' share their ASCII code
  fun f(n: Int) = F1 + n - 1

  val modifiers = listOf(CTRL, SHIFT, ALT, WIN)

  /** Every key offered in the layout editor, grouped for the picker. */
  val catalog: List<Pair<String, List<Int>>> = listOf(
    "Letters" to ('A'..'Z').map { it.code },
    "Numbers" to ('0'..'9').map { it.code },
    "Function keys" to (1..24).map { f(it) },
    "Editing" to listOf(ENTER, SPACE, TAB, BACK, DELETE, INSERT, ESC, CAPS),
    "Navigation" to listOf(UP, DOWN, LEFT, RIGHT, HOME, END, PGUP, PGDN),
    "Symbols" to listOf(0xBA, PLUS, 0xBC, MINUS, PERIOD, SLASH, BACKTICK, 0xDB, 0xDC, 0xDD, 0xDE),
    "Media" to listOf(PLAY_PAUSE, NEXT_TRACK, PREV_TRACK, STOP, VOL_UP, VOL_DOWN, VOL_MUTE),
    "Other" to listOf(PRTSC, PAUSE, MENU, BROWSER_BACK, BROWSER_FORWARD, BROWSER_REFRESH, BROWSER_HOME),
  )

  fun name(vk: Int): String = when (vk) {
    in 0x41..0x5A, in 0x30..0x39 -> vk.toChar().toString()
    in F1..(F1 + 23) -> "F${vk - F1 + 1}"
    BACK -> "Backspace"; TAB -> "Tab"; ENTER -> "Enter"; SHIFT -> "Shift"; CTRL -> "Ctrl"; ALT -> "Alt"
    WIN -> "Win"; PAUSE -> "Pause"; CAPS -> "Caps Lock"; ESC -> "Esc"; SPACE -> "Space"
    PGUP -> "Page Up"; PGDN -> "Page Down"; END -> "End"; HOME -> "Home"
    LEFT -> "←"; UP -> "↑"; RIGHT -> "→"; DOWN -> "↓"
    PRTSC -> "Print Screen"; SCROLL -> "Scroll Lock"; INSERT -> "Insert"; DELETE -> "Delete"; MENU -> "Menu"
    0xBA -> ";"; PLUS -> "="; 0xBC -> ","; MINUS -> "-"; PERIOD -> "."; SLASH -> "/"; BACKTICK -> "`"
    0xDB -> "["; 0xDC -> "\\"; 0xDD -> "]"; 0xDE -> "'"
    PLAY_PAUSE -> "Play/Pause"; NEXT_TRACK -> "Next track"; PREV_TRACK -> "Previous track"; STOP -> "Stop"
    VOL_UP -> "Volume up"; VOL_DOWN -> "Volume down"; VOL_MUTE -> "Mute"
    BROWSER_BACK -> "Browser back"; BROWSER_FORWARD -> "Browser forward"
    BROWSER_REFRESH -> "Refresh"; BROWSER_HOME -> "Browser home"
    else -> "Key 0x" + vk.toString(16).uppercase()
  }

  fun comboName(vks: List<Int>) = vks.joinToString("+") { name(it) }
}

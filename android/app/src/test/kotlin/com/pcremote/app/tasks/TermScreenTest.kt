package com.pcremote.app.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TermScreenTest {
  private fun TermScreen.text() = lines.map { String(it.chars, 0, it.used()) }.dropLastWhile { it.isEmpty() }
  private val esc = "\u001b"

  /** Exactly what Windows sent for `cmd` + `set /a 40+2` (recorded from the PC app). */
  @Test fun realCmdSession() {
    val t = TermScreen(100, 30)
    t.feed("$esc[?9001h$esc[?1004h")
    t.feed("$esc[?25l$esc[2J$esc[m$esc[HMicrosoft Windows [Version 10.0.26300.10251]$esc]0;C:\\WINDOWS\\SYSTEM32\\cmd.exe\u0007$esc[?25h")
    t.feed("$esc[?25l\r\n(c) Microsoft Corporation. All rights reserved.$esc[4;1HC:\\Users\\judey>$esc[?25h")
    t.feed("set /a 40+2\r\n")
    t.feed("42\r\nC:\\Users\\judey>")
    assertEquals(
      listOf(
        "Microsoft Windows [Version 10.0.26300.10251]", "(c) Microsoft Corporation. All rights reserved.", "",
        "C:\\Users\\judey>set /a 40+2", "42", "C:\\Users\\judey>",
      ),
      t.text(),
    )
    assertEquals(15, t.x)
    assertEquals(5, t.y)
  }

  @Test fun scrollsIntoHistoryAndKeepsIt() {
    val t = TermScreen(20, 5, maxHistory = 100)
    for (i in 1..50) t.feed("line $i\r\n")
    assertEquals("line 1", t.text().first())
    assertEquals("line 50", t.text().last())
    // Absolute positions are on the visible screen, not in the history.
    t.feed("$esc[1;1H$esc[KX")
    assertEquals("X", t.text()[t.lines.size - 5])
    for (i in 1..1000) t.feed("more $i\r\n")
    assertTrue(t.lines.size <= 305)
  }

  @Test fun wrapsLongLinesOnce() {
    val t = TermScreen(5, 4)
    t.feed("abcde")
    assertEquals(listOf("abcde"), t.text())
    t.feed("\r\nfg") // a full line followed by a line break is one line, not two
    assertEquals(listOf("abcde", "fg"), t.text())
    t.feed("$esc[H$esc[2Jabcdefg")
    assertEquals(listOf("abcde", "fg"), t.text())
  }

  @Test fun editsLines() {
    val t = TermScreen(20, 4)
    t.feed("hello\b\b$esc[K")
    assertEquals(listOf("hel"), t.text())
    t.feed("\rabcdef$esc[1;3H$esc[2P")
    assertEquals(listOf("abef"), t.text())
    t.feed("$esc[2@")
    assertEquals(listOf("ab  ef"), t.text())
    t.feed("\r\n2\r\n3$esc[2;1H$esc[L")
    assertEquals(listOf("ab  ef", "", "2", "3"), t.text())
    t.feed("$esc[M")
    assertEquals(listOf("ab  ef", "2", "3"), t.text())
    assertEquals(4, t.lines.size)
  }

  @Test fun colorsAndReports() {
    val t = TermScreen(20, 4)
    t.feed("$esc[31mr$esc[38;5;196mx$esc[38;2;1;2;3my$esc[0mn$esc[48;5;4;32mg")
    val c = t.lines[0].colors
    assertNotEquals(0, c[0])
    assertEquals(0xFFFF0000.toInt(), c[1])
    assertEquals(0xFF010203.toInt(), c[2])
    assertEquals(0, c[3])
    assertNotEquals(0, c[4])
    t.feed("$esc[6n$esc[c")
    assertEquals("$esc[1;6R$esc[?1;0c", t.replies.toString())
  }

  @Test fun resizeKeepsTheText() {
    val t = TermScreen(20, 6)
    t.feed("one\r\ntwo\r\nthree")
    t.resize(10, 4)
    assertEquals(listOf("one", "two", "three"), t.text())
    assertEquals(2, t.y)
    t.resize(10, 2)
    assertEquals(listOf("one", "two", "three"), t.text())
    assertEquals(1, t.y)
    t.feed("!")
    assertEquals("three!", t.text().last())
    t.resize(30, 10)
    t.feed("\r\nend")
    assertTrue(t.text().contains("three!") && t.text().contains("end"))
  }

  @Test fun survivesGarbage() {
    val t = TermScreen(7, 3)
    val r = java.util.Random(4)
    val pool = "$esc$esc[[]?;0123456789ABCDEFGHJKLMPSTXmnhl@\r\n\b\tabc\u0007"
    repeat(200_000) { t.feed(pool[r.nextInt(pool.length)].toString()) }
    repeat(300) { t.resize(1 + r.nextInt(40), 1 + r.nextInt(20)); t.feed("$esc[${r.nextInt(30)};${r.nextInt(50)}Hx$esc[${r.nextInt(9)}L$esc[${r.nextInt(9)}M\n") }
    assertTrue(t.lines.size >= t.rows)
  }
}

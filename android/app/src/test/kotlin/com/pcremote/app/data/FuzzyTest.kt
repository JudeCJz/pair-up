package com.pcremote.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyTest {
  private fun s(q: String, t: String) = Fuzzy.score(q, t)

  @Test fun literalMatchesInOrder() {
    assertEquals(0, s("Gamepad", "gamepad"))
    assertEquals(1, s("game", "Gamepad"))
    assertEquals(2, s("man", "Task manager"))
    assertEquals(3, s("vsc", "Visual Studio Code"))
    assertEquals(4, s("pad", "Gamepad"))
    assertEquals(5, s("speed pointer", "Pointer speed"))
  }

  @Test fun forgivesTypos() {
    for ((q, t) in listOf("gamepd" to "Gamepad", "termnal" to "Terminal", "sceenshot" to "Take screenshot", "vloume" to "Volume mixer",
      "clipbord" to "Clipboard", "mcaros" to "Macros", "chrmoe" to "Google Chrome", "scrnsht" to "Screenshot", "pointr sped" to "Pointer speed")) {
      val r = s(q, t)
      assertNotNull("$q -> $t", r)
      assertTrue("$q -> $t is only similar", r!! >= Fuzzy.SIMILAR)
    }
  }

  @Test fun butDoesNotMatchEverything() {
    for ((q, t) in listOf("chrome" to "Gamepad", "xyz" to "Macros", "abc" to "Clipboard", "spotify" to "Pointer speed", "word" to "Keyboard", "steam" to "Terminal")) {
      assertNull("$q -> $t", s(q, t))
    }
  }

  @Test fun otherNamesCountLessThanTheTitle() {
    val byTitle = Fuzzy.score("volume", "Volume mixer", emptyList())!!
    val byOther = Fuzzy.score("volume", "Media controls", listOf("volume"))!!
    assertTrue(byTitle < byOther && byOther < Fuzzy.SIMILAR)
  }
}

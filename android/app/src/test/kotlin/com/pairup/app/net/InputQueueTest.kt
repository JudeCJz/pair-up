package com.pairup.app.net

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The queue against a PC like desktop/src/ordered.rs, over links that lose, delay and reorder. */
class InputQueueTest {
  private class Pc {
    var epoch: Int? = null
    var done = IntArray(5)
    var last: Int? = null
    var seq = 0
    var x = 0; var y = 0; var wheel = 0
    /** Event data with the pointer's place when it came. */
    val log = mutableListOf<Pair<String, Int>>()
    var biggestMove = 0

    private fun go(t: IntArray) {
      biggestMove = maxOf(biggestMove, kotlin.math.abs(t[0] - done[0]))
      x += t[0] - done[0]; y += t[1] - done[1]; wheel += t[2] - done[2]
      done = t
    }

    fun take(s: Int, p: ByteArray): Triple<Int, Int, Int>? {
      val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
      val e = b.int
      val flags = b.get().toInt()
      fun totals() = IntArray(5) { b.int }.also { b.int }
      val now = totals()
      val n = b.get().toInt() and 0xFF
      val events = List(n) { val no = b.int; val t = totals(); b.get(); Triple(no, t, ByteArray(b.short.toInt()).also(b::get)) }
      if (epoch != e) {
        if (epoch != null && e - epoch!! <= 0) return null
        epoch = e; seq = s - 1
        done = if (flags and 1 != 0) IntArray(5) else events.firstOrNull()?.second ?: now
      }
      for ((no, t, d) in events) if (last == null || no - last!! > 0) { go(t); log += String(d) to x; last = no }
      if (s - seq > 0) { seq = s; go(now) }
      return if (flags and 2 != 0 || n > 0) Triple(s, e, last ?: 0) else null
    }
  }

  private class Link(val loss: Float, val delay: Int, val jitter: Int, seed: Int = 1) {
    val rnd = Random(seed)
    var dead = false
    val line = PriorityQueue<Pair<Long, () -> Unit>>(compareBy { it.first })
    fun put(t: Long, f: () -> Unit) {
      if (dead || rnd.nextFloat() < loss) return
      line += (t + delay + rnd.nextInt(jitter + 1)) to f
      if (rnd.nextFloat() < loss / 3) line += (t + delay + 40) to f // some come twice
    }
    fun run(t: Long) { while (line.isNotEmpty() && line.peek()!!.first <= t) line.poll()!!.second() }
  }

  private var packets = 0

  /** One ms at a time; [act] is the user. */
  private fun play(q: InputQueue, pc: Pc, link: Link, ms: Long, act: (Long) -> Unit) {
    var seq = 1000
    var next = 0L
    packets = 0
    for (t in 0 until ms) {
      act(t)
      link.run(t)
      val turn = q.poll(t)
      turn.packet?.let { p ->
        val s = seq++
        q.sent(s, t)
        packets++
        link.put(t) { pc.take(s, p)?.let { (a, e, l) -> link.put(clock) { q.answered(a, e, l, clock) } } }
      }
      clock = t + 1
      next++
    }
  }

  private var clock = 0L
  private var numbers = 1
  private fun queue() = InputQueue { numbers++ }

  @Test fun everythingArrivesInOrderAndInPlace() {
    for ((loss, delay, jitter) in listOf(Triple(0f, 2, 1), Triple(0.1f, 5, 30), Triple(0.3f, 40, 80), Triple(0.4f, 20, 20))) {
      val q = queue(); val pc = Pc()
      val expected = mutableListOf<Pair<String, Int>>()
      var x = 0
      play(q, pc, Link(loss, delay, jitter), 12_000) { t ->
        if (t < 6000 && t % 8 == 0L) { q.move(3, -1); x += 3; q.scroll(1, 0) }
        if (t < 6000 && t % 90 == 7L) { val k = "k${t / 90}"; q.event(0x20, k.toByteArray(), InputQueue.KEEP_MS, t); expected += k to x }
      }
      assertEquals("loss $loss", expected, pc.log)
      assertEquals(x, pc.x)
      assertEquals(-x / 3, pc.y)
      assertEquals(x / 3, pc.wheel)
      assertEquals("quiet when all is confirmed", -1L, q.poll(99_999).wait)
    }
  }

  @Test fun cleanLinkRepeatsNothing() {
    val q = queue(); val pc = Pc()
    play(q, pc, Link(0f, 3, 2), 3000) { t -> if (t % 200 == 0L && t < 2800) q.event(0x20, byteArrayOf(65), 1500, t) }
    assertEquals(14, packets)
    // Far away over the relay: still one packet each once the answer time is known.
    val far = queue().apply { relayed = true }
    play(far, Pc(), Link(0f, 150, 20), 6000) { t -> if (t % 400 == 0L && t < 5200) far.event(0x20, byteArrayOf(65), 1500, t) }
    assertTrue("$packets packets for 13 keys", packets <= 15)
  }

  @Test fun outageNeitherJumpsNorClicksLate() {
    val q = queue(); val pc = Pc(); val link = Link(0f, 5, 5)
    play(q, pc, link, 11_000) { t ->
      link.dead = t in 1000..6100
      if (t < 10_000 && t % 10 == 0L) q.move(2, 0)
      if (t == 1200L) q.event(0x11, "down".toByteArray(), InputQueue.PRESS_MS, t)
      if (t == 1300L) q.event(0x11, "up".toByteArray(), InputQueue.KEEP_MS, t)
    }
    assertEquals(listOf("up"), pc.log.map { it.first })
    assertTrue("jump of ${pc.biggestMove}", pc.biggestMove <= 420)
    assertTrue(pc.x > 700)
  }

  @Test fun longTextGoesInPieces() {
    val q = queue(); val pc = Pc()
    val parts = List(60) { "$it-" + "x".repeat(200) }
    play(q, pc, Link(0.2f, 10, 10), 5000) { t -> if (t == 0L) parts.forEach { q.event(0x21, it.toByteArray(), InputQueue.KEEP_MS, 0) } }
    assertEquals(parts, pc.log.map { it.first })
  }

  @Test fun pcRestartCarriesOn() {
    val q = queue(); var pc = Pc()
    play(q, pc, Link(0f, 2, 0), 500) { t -> if (t % 10 == 0L) q.move(5, 0) }
    val second = Pc()
    var seq = 5000
    q.move(4, 0)
    val p = q.poll(600).packet
    assertNotNull(p)
    q.sent(seq, 600)
    second.take(seq, p!!)
    assertEquals("no jump by the old total", 0, second.x)
    q.move(4, 0)
    second.take(++seq, q.poll(700).packet!!)
    assertEquals(4, second.x)
    q.clear()
    assertNull(q.poll(800).packet)
  }
}

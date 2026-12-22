package com.pcremote.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SendWindowTest {
  /** A link of [rate] bytes/s and [rtt] s. Returns (bytes per second, longest way of a frame). */
  private fun run(rate: Double, rtt: Double): Pair<Double, Double> {
    val w = SendWindow()
    val onWay = ArrayDeque<Pair<Double, Double>>()
    var now = 0.0
    var free = 0.0
    var worst = 0.0
    while (now < 30) {
      while (w.room()) {
        w.sent(SendWindow.CHUNK, (now * 1e9).toLong())
        free = maxOf(free, now) + SendWindow.CHUNK / rate
        onWay.addLast(now to free + rtt)
      }
      val (sent, t) = onWay.removeFirst()
      now = t
      if (now > 8) worst = maxOf(worst, now - sent)
      w.arrived((now * 1e9).toLong())
    }
    return w.acked / now to worst
  }

  @Test fun fillsTheLinkWithoutALongQueue() {
    for ((rate, rtt) in listOf(1.2e6 to 0.08, 50e6 to 0.004, 8e6 to 0.25, 0.1e6 to 0.1)) {
      val (got, worst) = run(rate, rtt)
      val frame = SendWindow.CHUNK / rate
      assertTrue("$got of $rate", got > rate * 0.85)
      assertTrue("$worst s at $rate", worst < 2 * (rtt + frame) + 2 * frame + 0.05)
    }
  }

  @Test fun speedFollowsTheLastSeconds() {
    val m = SpeedMeter()
    var done = 0L
    var v = 0L
    for (t in 0..10_000L step 200) { v = m.at(t, done); done += 200_000 }
    assertEquals(1_000_000.0, v.toDouble(), 1000.0)
    for (t in 10_200..20_000L step 200) { v = m.at(t, done); done += 20_000 }
    assertEquals(100_000.0, v.toDouble(), 1000.0)
    assertEquals(0L, m.at(20_200, 0)) // started over
  }
}

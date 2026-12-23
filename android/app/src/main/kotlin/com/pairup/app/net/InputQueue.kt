package com.pairup.app.net

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pointer, clicks and keys on their way to the PC, so that a bad link loses and mixes up nothing
 * (packet type INPUT, the PC's side is desktop/src/ordered.rs, the format is explained there).
 *
 * Movement is sent as totals, so any packet makes good for all lost ones before it. Clicks, keys and
 * text are numbered, go along in every packet until the PC confirms them, and carry the totals of
 * the moment they happened: a click lands where the pointer was. A press nobody confirmed for
 * [PRESS_MS] is given up (a late click is worse than none), a release is kept longer, because a
 * key must not stay down. After [REBASE_MS] without any answer the movement of that time is
 * forgotten instead of coming as one jump.
 *
 * Only state and timing: [poll] says what to send now and when to ask again. Thread-safe.
 */
class InputQueue(private val nextNumber: () -> Int) {
  private data class Totals(
    val mx: Int = 0, val my: Int = 0, val sv: Int = 0, val sh: Int = 0,
    val absN: Int = 0, val ax: Int = 0, val ay: Int = 0,
  )

  private class Event(val number: Int, var at: Totals, val type: Int, val data: ByteArray, val made: Long, val keepMs: Long)
  private class Sent(val seq: Int, val at: Long, val totals: Totals)

  /** [packet] to send now (then call [sent]); [wait] ms until the next [poll], -1 = not needed. */
  class Turn(val packet: ByteArray?, val wait: Long)

  // Clock-based like every number here: the PC takes a higher one for a new start.
  private var epoch = nextNumber()
  private var fresh = true
  private var now = Totals()
  private var confirmed = Totals()
  private val pending = ArrayDeque<Event>()
  private val ring = ArrayDeque<Sent>()

  private var changed = false
  private var newEvent = false
  private var cut = false
  private var building = Totals()
  private var lastSend = Long.MIN_VALUE / 2
  private var lastAsk = Long.MIN_VALUE / 2
  private var waitingSince = -1L
  private var tries = 0
  private var srtt = 0f
  private var varRtt = 0f

  /** Over the relay (TCP) nothing gets lost, only late: be slower to repeat, and send less often. */
  @Volatile var relayed = false

  /** Several repeats without an answer: worth trying another way as well. */
  @get:Synchronized val struggling get() = tries >= 2

  @Synchronized fun move(dx: Int, dy: Int) { now = now.copy(mx = now.mx + dx, my = now.my + dy); changed = true }
  @Synchronized fun scroll(v: Int, h: Int) { now = now.copy(sv = now.sv + v, sh = now.sh + h); changed = true }
  @Synchronized fun moveTo(x: Int, y: Int) { now = now.copy(absN = now.absN + 1, ax = x, ay = y); changed = true }

  @Synchronized fun event(type: Int, data: ByteArray, keepMs: Long, time: Long) {
    pending.addLast(Event(nextNumber(), now, type, data, time, keepMs))
    changed = true
    newEvent = true
  }

  /** Forgets everything (other PC, disconnected). */
  @Synchronized fun clear() {
    pending.clear()
    rebase()
    pathChanged()
  }

  /** Another way to the PC: its answer times say nothing about the new one. */
  @Synchronized fun pathChanged() { srtt = 0f; varRtt = 0f; tries = 0 }

  private fun rebase() {
    epoch = nextNumber()
    fresh = true
    now = Totals()
    confirmed = now
    pending.forEach { it.at = now }
    ring.clear()
    waitingSince = -1
    changed = pending.isNotEmpty()
  }

  /** How long to wait for an answer before sending again. */
  private fun patience(): Long {
    val base = if (srtt == 0f) (if (relayed) 400f else 120f) else srtt + maxOf(4 * varRtt, 15f)
    val least = if (relayed) 200f else 35f
    return (base.coerceIn(least, 1000f) * (if (tries < 4) 1 else 2)).toLong().coerceAtMost(1000)
  }

  @Synchronized fun poll(time: Long): Turn {
    pending.removeAll { time - it.made > it.keepMs }
    if (waitingSince >= 0 && time - waitingSince > REBASE_MS) rebase()
    val open = now != confirmed || pending.isNotEmpty()
    if (!open) {
      tries = 0
      waitingSince = -1
      changed = false
      return Turn(null, -1)
    }
    val since = time - lastSend
    val again = since >= patience()
    val pace = if (newEvent) 0L else if (relayed) RELAY_PACE_MS else PACE_MS
    if (!(changed && since >= pace) && !again) {
      return Turn(null, (if (changed) minOf(pace, patience()) else patience()) - since)
    }
    if (again && !changed) tries++
    if (waitingSince < 0) waitingSince = time

    var size = HEAD
    var n = 0
    for (e in pending) {
      if (n > 0 && size + EVENT + e.data.size > MAX || n == 255) break
      size += EVENT + e.data.size
      n++
    }
    cut = n < pending.size
    // Never past an event the PC doesn't have yet.
    building = if (cut) pending[n - 1].at else now
    val ask = again || n > 0 || time - lastAsk >= ASK_MS
    if (ask) lastAsk = time
    val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    b.putInt(epoch).put(((if (fresh) 1 else 0) or (if (ask) 2 else 0)).toByte())
    put(b, building)
    b.put(n.toByte())
    for (i in 0 until n) {
      val e = pending[i]
      b.putInt(e.number)
      put(b, e.at)
      b.put(e.type.toByte()).putShort(e.data.size.toShort()).put(e.data)
    }
    changed = false
    newEvent = false
    lastSend = time
    return Turn(b.array(), patience())
  }

  private fun put(b: ByteBuffer, t: Totals) {
    b.putInt(t.mx).putInt(t.my).putInt(t.sv).putInt(t.sh).putInt(t.absN).putShort(t.ax.toShort()).putShort(t.ay.toShort())
  }

  /** The packet of the last [poll] went out as [seq]. */
  @Synchronized fun sent(seq: Int, time: Long) {
    ring.addLast(Sent(seq, time, building))
    if (ring.size > 256) ring.removeFirst()
  }

  /** The PC answered packet [seq]; [last] = the newest event it has. True = ask [poll] right away. */
  @Synchronized fun answered(seq: Int, ofEpoch: Int, last: Int, time: Long): Boolean {
    if (ofEpoch != epoch) return false
    val s = ring.firstOrNull { it.seq == seq } ?: return false
    while (ring.first() !== s) ring.removeFirst()
    ring.removeFirst()
    val rtt = (time - s.at).toFloat()
    if (srtt == 0f) { srtt = rtt.coerceAtLeast(1f); varRtt = rtt / 2 }
    varRtt += (kotlin.math.abs(rtt - srtt) - varRtt) * 0.25f
    srtt += (rtt - srtt) * 0.125f
    fresh = false
    confirmed = s.totals
    while (pending.isNotEmpty() && pending.first().number - last <= 0) pending.removeFirst()
    tries = 0
    waitingSince = if (now != confirmed || pending.isNotEmpty()) time else -1
    if (cut && pending.isNotEmpty()) { cut = false; changed = true; newEvent = true; return true }
    return false
  }

  companion object {
    const val PRESS_MS = 1500L
    const val KEEP_MS = 5000L
    const val REBASE_MS = 2000L
    private const val PACE_MS = 4L
    private const val RELAY_PACE_MS = 12L
    private const val ASK_MS = 40L
    private const val HEAD = 4 + 1 + 24 + 1
    private const val EVENT = 4 + 24 + 1 + 2
    /** Fits every network in one piece, sealed. */
    private const val MAX = 1100
  }
}

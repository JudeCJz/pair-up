package com.pcremote.app.net

/**
 * The one source of packet sequence numbers for this app process: the live [Connection] and
 * every [OneShot] (widgets, macros, unlock) draw from it, so their seqs never collide and never
 * go backwards relative to each other.
 *
 * Why it matters (desktop/src/server.rs): the PC remembers the last 64 reliable seqs per phone
 * and silently drops a repeat (it is taken for a resend), and for KEY / BUTTON packets it ignores
 * any seq that is not newer (wrapping i32 compare) than the last one seen for that key. Two
 * senders with separate counters could therefore swallow each other's key taps.
 *
 * The wall clock (ms) is only a floor: after an app restart the new seqs are still newer than
 * the previous run's, as before. Within the process the value strictly increases even if the
 * clock is set back, and it may run ahead of the clock during bursts (more than 1000 packets/s).
 */
object Seq {
  private val lock = Any()
  private var last = System.currentTimeMillis().toInt() - 1

  fun next(): Int = synchronized(lock) {
    val clock = System.currentTimeMillis().toInt()
    // Int arithmetic wraps, exactly like the PC's `seq.wrapping_sub(last) as i32` compare.
    last = if (clock - last > 0) clock else last + 1
    last
  }
}

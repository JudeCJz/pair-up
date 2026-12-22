package com.pcremote.app.net

/**
 * How much of an upload may be on its way: twice what the link moves in one round trip, from the
 * fastest rate seen lately and the shortest round trip. More would only wait in a queue somewhere,
 * in front of the user's input. The PC does the same for downloads (desktop/src/transfer.rs, Flow).
 * Times in nanoseconds.
 */
class SendWindow {
  private class Frame(val bytes: Int, val at: Long, val ackedThen: Long)

  private val waiting = ArrayDeque<Frame>()
  private val rates = ArrayDeque<Pair<Long, Double>>()
  private var minRtt = Double.MAX_VALUE
  private var window = 2.0 * MIN
  var inFlight = 0
    private set
  /** Bytes the PC has confirmed. */
  var acked = 0L
    private set

  fun room() = inFlight == 0 || inFlight < window

  fun sent(bytes: Int, now: Long) {
    waiting.addLast(Frame(bytes, now, acked))
    inFlight += bytes
  }

  /** The oldest frame arrived. */
  fun arrived(now: Long) {
    val f = waiting.removeFirstOrNull() ?: return
    inFlight -= f.bytes
    acked += f.bytes
    val took = ((now - f.at) / 1e9).coerceAtLeast(0.0005)
    minRtt = minOf(minRtt, took)
    rates.addLast(now to (acked - f.ackedThen) / took)
    while (now - rates.first().first > 4_000_000_000L) rates.removeFirst()
    window = (2 * rates.maxOf { it.second } * minRtt).coerceIn(MIN, MAX)
  }

  companion object {
    const val CHUNK = 128 * 1024
    private const val MIN = 256.0 * 1024
    private const val MAX = 16.0 * 1024 * 1024
  }
}

/** Bytes per second over the last seconds: steady enough to read, quick enough to be true. */
class SpeedMeter(private val spanMs: Long = 4000) {
  private val points = ArrayDeque<Pair<Long, Long>>()

  /** [done] = bytes so far. Returns the speed, 0 while there is too little to tell. */
  fun at(nowMs: Long, done: Long): Long {
    if (points.isNotEmpty() && done < points.last().second) points.clear() // started over
    points.addLast(nowMs to done)
    while (points.size > 2 && nowMs - points.first().first > spanMs) points.removeFirst()
    val (t0, d0) = points.first()
    val ms = nowMs - t0
    return if (ms < 300) 0 else (done - d0) * 1000 / ms
  }

  fun reset() = points.clear()
}

package com.pcremote.app.net

import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Wire constants. Must match desktop/src/proto.rs and PROTOCOL.md. */
object Proto {
  const val PORT = 47800
  const val VERSION: Byte = 1

  const val DISCOVER = 0x01
  const val DISCOVER_REPLY = 0x02
  const val PAIR = 0x03
  const val PAIR_REPLY = 0x04
  const val PING = 0x05
  const val PONG = 0x06
  const val ACK = 0x07
  const val UNAUTHORIZED = 0x08
  const val BYE = 0x09
  const val MOVE = 0x10
  const val BUTTON = 0x11
  const val SCROLL = 0x12
  const val KEY = 0x20
  const val TEXT = 0x21
  const val COMBO = 0x22
  const val GAMEPAD = 0x30
  const val GAMEPAD_OFF = 0x31
  const val SYSTEM = 0x40

  const val ABS_MOVE = 0x13
  const val TOUCH = 0x14
  const val MEDIA_INFO = 0x50
  const val MEDIA_INFO_REPLY = 0x51
  const val SET_VOLUME = 0x52

  const val CAP_GAMEPAD = 1
  const val CAP_POWER = 2
  const val CAP_FILES_WAITING = 4

  // TCP stream kinds (see desktop/src/stream.rs)
  const val STREAM_SCREEN = 1
  const val STREAM_AUDIO = 2
  const val STREAM_UPLOAD = 3
  const val STREAM_DOWNLOAD = 4
  const val STREAM_CLIP_GET = 5
  const val STREAM_CLIP_SET = 6

  fun open(type: Int, extra: Int = 0): ByteBuffer =
    ByteBuffer.allocate(4 + extra).order(ByteOrder.LITTLE_ENDIAN).apply {
      put('P'.code.toByte()); put('R'.code.toByte()); put(VERSION); put(type.toByte())
    }

  fun isValid(b: ByteArray, len: Int) =
    len >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'R'.code.toByte() && b[2] == VERSION
}

/** Mouse buttons as the PC expects them. */
object Mouse {
  const val LEFT = 1
  const val RIGHT = 2
  const val MIDDLE = 3
  const val BACK = 4
  const val FORWARD = 5
}

/** System actions (SYSTEM packet). */
object SystemAction {
  const val LOCK = 1
  const val SLEEP = 2
  const val SHUTDOWN = 3
  const val RESTART = 4
  const val CANCEL_SHUTDOWN = 5
  const val SIGN_OUT = 6
  const val DISPLAY_OFF = 7
}

sealed interface LinkState {
  /** Not connected and not trying (app in background, or no PC chosen). */
  data object Idle : LinkState
  data object Connecting : LinkState
  data class Online(val rttMs: Int) : LinkState
  /** Was connected (or tried) but the PC stopped answering. Keeps retrying by itself. */
  data object Lost : LinkState
  /** The PC no longer knows this phone (it was forgotten on the PC). Needs pairing again. */
  data object Unauthorized : LinkState
}

/**
 * One UDP socket to the paired PC. All network I/O runs on one background thread
 * (sends) plus one receive thread; the UI just calls the methods below.
 */
class Connection(private val context: android.content.Context) {
  private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
  val state: StateFlow<LinkState> = _state.asStateFlow()

  private val _caps = MutableStateFlow(0)
  /** Capability bits from the PC (Proto.CAP_*). */
  val caps: StateFlow<Int> = _caps.asStateFlow()

  private val _media = MutableStateFlow<MediaInfo?>(null)
  /** Latest answer to [requestMediaInfo]; null until the PC has answered once. */
  val media: StateFlow<MediaInfo?> = _media.asStateFlow()

  private val io = Executors.newSingleThreadScheduledExecutor { r ->
    Thread(r, "pcremote-io").apply { isDaemon = true }
  }
  @Volatile private var socket: DatagramSocket? = null
  @Volatile private var target: InetSocketAddress? = null
  @Volatile private var token = 0L
  @Volatile private var lastPong = 0L
  @Volatile private var startedAt = 0L
  // Seeded from the clock so that after an app restart the PC still sees seqs as newer
  // than the previous run's (it ignores "older" key events to prevent stuck keys).
  private val seq = AtomicInteger(System.currentTimeMillis().toInt())
  private val pending = ConcurrentHashMap<Int, ByteArray>()
  private var pingTask: ScheduledFuture<*>? = null

  fun start(host: String, pairedToken: Long) {
    io.execute {
      closeNow()
      try {
        val s = DatagramSocket().apply { soTimeout = 1000 }
        Discovery.bindToLocal(context, s)
        socket = s
        target = InetSocketAddress(InetAddress.getByName(host), Proto.PORT)
        token = pairedToken
        lastPong = 0
        startedAt = SystemClock.elapsedRealtime()
        _state.value = LinkState.Connecting
        Thread({ receiveLoop(s) }, "pcremote-rx").apply { isDaemon = true }.start()
        pingTask = io.scheduleWithFixedDelay(::tick, 0, 1000, TimeUnit.MILLISECONDS)
      } catch (e: Exception) {
        _state.value = LinkState.Lost
      }
    }
  }

  /** Disconnects; tells the PC so it releases anything held right away. */
  fun stop() {
    io.execute {
      // Sent even if the link looked lost: the PC may still be holding keys for us.
      if (socket != null) {
        val bye = packet(Proto.BYE, 0) {}
        repeat(3) { rawSend(bye) }
      }
      closeNow()
      _state.value = LinkState.Idle
    }
  }

  private fun closeNow() {
    pingTask?.cancel(false)
    pingTask = null
    socket?.close()
    socket = null
    target = null
    pending.clear()
  }

  private fun tick() {
    val now = SystemClock.elapsedRealtime()
    send(Proto.PING, 4) { putInt(now.toInt()) }
    val silentFor = if (lastPong == 0L) now - startedAt else now - lastPong
    if (silentFor > 3500 && _state.value !is LinkState.Unauthorized) _state.value = LinkState.Lost
  }

  private fun receiveLoop(s: DatagramSocket) {
    val buf = ByteArray(1500)
    val p = DatagramPacket(buf, buf.size)
    while (!s.isClosed) {
      try {
        p.length = buf.size
        s.receive(p)
        handle(buf, p.length)
      } catch (_: SocketTimeoutException) {
      } catch (_: Exception) {
        if (s.isClosed) return
      }
    }
  }

  private fun handle(b: ByteArray, len: Int) {
    if (!Proto.isValid(b, len) || len < 16) return
    val bb = ByteBuffer.wrap(b, 0, len).order(ByteOrder.LITTLE_ENDIAN)
    when (b[3].toInt()) {
      Proto.PONG -> if (len >= 21) {
        val now = SystemClock.elapsedRealtime()
        val rtt = (now.toInt() - bb.getInt(16)).coerceIn(0, 9999)
        _caps.value = b[20].toInt() and 0xFF
        lastPong = now
        _state.value = LinkState.Online(rtt)
      }
      Proto.ACK -> pending.remove(bb.getInt(12))
      Proto.MEDIA_INFO_REPLY -> if (len >= 23) runCatching {
        bb.position(16)
        val vol = bb.get().toInt() and 0xFF
        val muted = bb.get().toInt() != 0
        val playing = bb.get().toInt() != 0
        fun str(): String {
          val n = bb.getShort().toInt() and 0xFFFF
          val s = String(b, bb.position(), n, Charsets.UTF_8)
          bb.position(bb.position() + n)
          return s
        }
        val title = str()
        val artist = str()
        _media.value = MediaInfo(vol, muted, playing, title, artist)
      }
      Proto.UNAUTHORIZED -> {
        _state.value = LinkState.Unauthorized
        io.execute { closeNow() }
      }
    }
  }

  private inline fun packet(type: Int, size: Int, fill: ByteBuffer.() -> Unit): ByteArray {
    val bb = Proto.open(type, 12 + size)
    bb.putLong(token)
    bb.putInt(seq.getAndIncrement())
    bb.fill()
    return bb.array()
  }

  private fun rawSend(data: ByteArray) {
    val s = socket ?: return
    val t = target ?: return
    try {
      s.send(DatagramPacket(data, data.size, t))
    } catch (_: Exception) {
    }
  }

  /** Fire-and-forget: used for state that is superseded quickly (moves, scroll, gamepad). */
  private fun send(type: Int, size: Int = 0, fill: ByteBuffer.() -> Unit = {}) {
    io.execute { if (socket != null) rawSend(packet(type, size, fill)) }
  }

  /**
   * Resent until the PC ACKs it. Presses give up after ~1 s (a late key press is worse than
   * none). Releases ([persistent]) keep trying every 200 ms for 5 s, because a lost
   * "key up" would leave a key stuck; Wi-Fi power-save gaps can last several hundred ms.
   */
  private fun sendReliable(type: Int, size: Int = 0, persistent: Boolean = false, fill: ByteBuffer.() -> Unit = {}) {
    io.execute {
      if (socket == null) return@execute
      val data = packet(type, size, fill)
      val id = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
      pending[id] = data
      rawSend(data)
      val delays = if (persistent) LongArray(25) { 60L + it * 200L } else longArrayOf(60, 150, 350)
      for (delay in delays) {
        io.schedule({ if (pending.containsKey(id)) rawSend(data) }, delay, TimeUnit.MILLISECONDS)
      }
      io.schedule({ pending.remove(id) }, delays.last() + 200, TimeUnit.MILLISECONDS)
    }
  }

  // ---- input API ----

  fun move(dx: Int, dy: Int) {
    if (dx == 0 && dy == 0) return
    send(Proto.MOVE, 4) { putShort(dx.clampShort()); putShort(dy.clampShort()) }
  }

  fun scroll(vertical: Int, horizontal: Int = 0) {
    if (vertical == 0 && horizontal == 0) return
    send(Proto.SCROLL, 4) { putShort(vertical.clampShort()); putShort(horizontal.clampShort()) }
  }

  fun button(button: Int, down: Boolean) =
    sendReliable(Proto.BUTTON, 2, persistent = !down) { put(button.toByte()); put(if (down) 1 else 0) }

  /** Press and release in one packet, so the pair can never be split by packet loss. */
  fun click(button: Int) = sendReliable(Proto.BUTTON, 2) { put(button.toByte()); put(2) }

  fun keyDown(vk: Int) = key(vk, 1)
  fun keyUp(vk: Int) = key(vk, 0)
  fun tap(vk: Int) = key(vk, 2)
  private fun key(vk: Int, action: Int) =
    sendReliable(Proto.KEY, 3, persistent = action == 0) { putShort(vk.toShort()); put(action.toByte()) }

  /** Presses keys in order and releases them in reverse, e.g. Ctrl+Shift+Esc. */
  fun combo(vks: List<Int>) {
    if (vks.isEmpty()) return
    if (vks.size == 1) return tap(vks[0])
    val list = vks.take(8)
    sendReliable(Proto.COMBO, 1 + list.size * 2) {
      put(list.size.toByte())
      list.forEach { putShort(it.toShort()) }
    }
  }

  fun text(s: String) {
    if (s.isEmpty()) return
    // Keep each packet well under a typical MTU.
    s.chunked(300).forEach { chunk ->
      val bytes = chunk.toByteArray(Charsets.UTF_8)
      sendReliable(Proto.TEXT, bytes.size) { put(bytes) }
    }
  }

  fun gamepad(p: PadState) = send(Proto.GAMEPAD, 12) {
    putShort(p.buttons.toShort()); put(p.lt.toByte()); put(p.rt.toByte())
    putShort(p.lx.toShort()); putShort(p.ly.toShort()); putShort(p.rx.toShort()); putShort(p.ry.toShort())
  }

  fun gamepadOff() = sendReliable(Proto.GAMEPAD_OFF, persistent = true)

  fun system(action: Int) = sendReliable(Proto.SYSTEM, 1) { put(action.toByte()) }

  /** Pointer to a point of the streamed screen, both axes 0..65535. */
  fun moveTo(x: Int, y: Int) = send(Proto.ABS_MOVE, 4) {
    putShort(x.coerceIn(0, 65535).toShort()); putShort(y.coerceIn(0, 65535).toShort())
  }

  /**
   * Real touch on the PC: every finger currently down as (id 0..9, x, y), x/y 0..65535.
   * An empty list lifts all fingers; it is sent three times so a lost packet can't leave
   * a finger "down" (the PC also lifts everything after 0.6 s of silence).
   */
  fun touch(points: List<Triple<Int, Int, Int>>) {
    val list = points.take(10)
    repeat(if (list.isEmpty()) 3 else 1) {
      send(Proto.TOUCH, 1 + list.size * 5) {
        put(list.size.toByte())
        list.forEach { (id, x, y) ->
          put(id.toByte()); putShort(x.coerceIn(0, 65535).toShort()); putShort(y.coerceIn(0, 65535).toShort())
        }
      }
    }
  }

  fun requestMediaInfo() = send(Proto.MEDIA_INFO)

  fun setVolume(percent: Int) = send(Proto.SET_VOLUME, 1) { put(percent.coerceIn(0, 100).toByte()) }

  private fun Int.clampShort(): Short = coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
}

data class MediaInfo(val volume: Int, val muted: Boolean, val playing: Boolean, val title: String, val artist: String)

/** Snapshot of the virtual Xbox controller. Sticks are -32768..32767, triggers 0..255. */
data class PadState(
  val buttons: Int = 0,
  val lt: Int = 0,
  val rt: Int = 0,
  val lx: Int = 0,
  val ly: Int = 0,
  val rx: Int = 0,
  val ry: Int = 0,
)

/** XInput button bits. */
object PadButton {
  const val UP = 0x0001
  const val DOWN = 0x0002
  const val LEFT = 0x0004
  const val RIGHT = 0x0008
  const val START = 0x0010
  const val BACK = 0x0020
  const val L3 = 0x0040
  const val R3 = 0x0080
  const val LB = 0x0100
  const val RB = 0x0200
  const val GUIDE = 0x0400
  const val A = 0x1000
  const val B = 0x2000
  const val X = 0x4000
  const val Y = 0x8000
}

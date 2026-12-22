package com.pcremote.app.net

import android.content.Context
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Wire constants. Must match desktop/src/proto.rs and PROTOCOL.md (v2: encrypted). */
object Proto {
  const val PORT = 47800
  const val VERSION: Byte = 2
  const val SEALED = 0xE0

  const val DISCOVER = 0x01
  const val DISCOVER_REPLY = 0x02
  const val PAIR = 0x03
  const val PAIR_REPLY = 0x04
  const val PING = 0x05
  const val PONG = 0x06
  const val ACK = 0x07
  const val UNAUTHORIZED = 0x08
  const val BYE = 0x09
  const val PAIR_HELLO = 0x0B
  const val PAIR_HELLO_REPLY = 0x0C
  const val MOVE = 0x10
  const val BUTTON = 0x11
  const val SCROLL = 0x12
  const val ABS_MOVE = 0x13
  const val TOUCH = 0x14
  /** Laser pointer circle over the PC's screen (see SlidesScreen), latest wins. */
  const val LASER = 0x15
  /** A phone notification for the PC: app, title, text (u16 length + UTF-8 each). */
  const val NOTIFY = 0x60
  const val KEY = 0x20
  const val TEXT = 0x21
  const val COMBO = 0x22
  const val GAMEPAD = 0x30
  const val GAMEPAD_OFF = 0x31
  /** v1.4.26, PC to phone: large motor u8, small motor u8 of this phone's virtual pad. */
  const val RUMBLE = 0x32
  const val SYSTEM = 0x40
  const val MEDIA_INFO = 0x50
  const val MEDIA_INFO_REPLY = 0x51
  const val SET_VOLUME = 0x52
  const val STATS = 0x53
  const val STATS_REPLY = 0x54
  /** v1.4: type the lock-screen PIN/password (payload UTF-8); PC answers UNLOCK_REPLY status u8. */
  const val UNLOCK = 0x41
  const val UNLOCK_REPLY = 0x42

  const val CAP_GAMEPAD = 1
  const val CAP_POWER = 2
  const val CAP_FILES_WAITING = 4
  const val CAP_FILE_BROWSE = 8
  const val CAP_CAMERA = 16
  const val CAP_TASKS = 32
  const val CAP_UNLOCK = 64
  /**
   * v1.4.1: the PC just started and nobody is signed in yet; its sign-in screen receiver
   * answers. Only touchpad, mouse buttons, scroll, keyboard, Unlock and power actions work.
   */
  const val CAP_SIGNIN = 128

  // TCP stream kinds (see desktop/src/stream.rs)
  const val STREAM_SCREEN = 1
  const val STREAM_AUDIO = 2
  const val STREAM_UPLOAD = 3
  const val STREAM_DOWNLOAD = 4
  const val STREAM_CLIP_GET = 5
  const val STREAM_CLIP_SET = 6
  const val STREAM_LIST = 7
  const val STREAM_GET = 8
  const val STREAM_SCREENSHOT = 9
  const val STREAM_PHOTO = 10
  const val STREAM_TASKS = 11
  /** v1.4.26: window switcher (list, focus, minimize, maximize, close). */
  const val STREAM_WINDOWS = 27
  /** v1.4.26: volume mixer (per-app volume / mute, master, playback device). */
  const val STREAM_MIXER = 28
  /** Remote terminal (PowerShell / cmd). */
  const val STREAM_TERM = 29
  /** Start menu apps with icons. */
  const val STREAM_APPS = 30
  /** Small JPEG of the PC's screen. */
  const val STREAM_PREVIEW = 31
  /** v1.8: transfers that go on where they stopped, and the PC's queue for the phone ([FileStreams]). */
  const val STREAM_GET_FROM = 32
  const val STREAM_PUT = 33
  const val STREAM_OUTBOX = 34
  /** v1.8: the PC's microphone, and the phone's voice on its speakers ([com.pcremote.app.VoiceService]). */
  const val STREAM_MIC = 35
  const val STREAM_SPEAK = 36
  const val STREAM_PROJECT = 12
  /** v1.4.2: draw over the PC screen (see PROTOCOL.md, stream kind 13). */
  const val STREAM_DRAW = 13
  const val STREAM_READ = 14
  const val STREAM_THUMB = 15
  const val STREAM_EXPLORER = 16
  const val STREAM_LAUNCH = 17
  const val STREAM_CLIP_HISTORY = 18
  const val STREAM_RENAME = 19
  const val STREAM_DELETE = 20

  fun open(type: Int, extra: Int = 0): ByteBuffer =
    ByteBuffer.allocate(4 + extra).order(ByteOrder.LITTLE_ENDIAN).apply {
      put('P'.code.toByte()); put('R'.code.toByte()); put(VERSION); put(type.toByte())
    }

  fun isValid(b: ByteArray, len: Int) =
    len >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'R'.code.toByte() && b[2] == VERSION

  /** "PR" 2 0xE0 id — also the AES-GCM associated data of the packet. */
  fun sealedHeader(id: Long): ByteArray =
    ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
      put('P'.code.toByte()); put('R'.code.toByte()); put(VERSION); put(SEALED.toByte()); putLong(id)
    }.array()

  /** Builds a sealed packet: header | seal(type, seq, payload). */
  fun seal(sealer: Sealer, id: Long, type: Int, seq: Int, payload: ByteArray): ByteArray {
    val plain = ByteBuffer.allocate(5 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
      .put(type.toByte()).putInt(seq).put(payload).array()
    val hdr = sealedHeader(id)
    return hdr + sealer.seal(hdr, plain)
  }

  /** Opens a sealed packet → (type, seq, payload), or null. */
  fun unseal(sealer: Sealer, b: ByteArray, len: Int): Triple<Int, Int, ByteArray>? {
    if (len < 12 + 28 || (b[3].toInt() and 0xFF) != SEALED) return null
    val plain = sealer.open(b.copyOfRange(0, 12), b, 12, len - 12) ?: return null
    if (plain.size < 5) return null
    val seq = ByteBuffer.wrap(plain, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
    return Triple(plain[0].toInt() and 0xFF, seq, plain.copyOfRange(5, plain.size))
  }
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

object LinkQuality {
  private const val BEST_MS = 12f
  private const val WORST_MS = 700f

  /**
   * 0..1. Logarithmic, because 20 -> 60 ms is felt as much as 200 -> 600 ms. From 1.5 s without an
   * answer (they come every second) it sinks to 0 until the link counts as lost at 3.5 s.
   */
  fun of(ms: Float, silentMs: Long): Float {
    val byTime = 1f - kotlin.math.ln(ms.coerceIn(BEST_MS, WORST_MS) / BEST_MS) / kotlin.math.ln(WORST_MS / BEST_MS)
    return byTime * (1f - ((silentMs - 1500) / 2000f).coerceIn(0f, 1f))
  }
}

data class MediaInfo(val volume: Int, val muted: Boolean, val playing: Boolean, val title: String, val artist: String)

/** PC status. Unknown values are null (no battery, no NVIDIA GPU). */
data class PcStats(
  val cpu: Int,
  val ramUsedMb: Int,
  val ramTotalMb: Int,
  val battery: Int?,
  val charging: Boolean,
  val gpu: Int?,
  val gpuTemp: Int?,
  val uptimeMin: Int,
) {
  val ramPercent get() = if (ramTotalMb > 0) ramUsedMb * 100 / ramTotalMb else 0

  companion object {
    fun parse(p: ByteArray): PcStats? {
      if (p.size < 17) return null
      val bb = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
      val cpu = bb.get().toInt() and 0xFF
      val used = bb.int
      val total = bb.int
      val bat = bb.get().toInt() and 0xFF
      val chg = bb.get().toInt() != 0
      val gpu = bb.get().toInt() and 0xFF
      val temp = bb.get().toInt() and 0xFF
      val up = bb.int
      return PcStats(cpu, used, total, bat.takeIf { it != 255 }, chg, gpu.takeIf { it != 255 }, temp.takeIf { it != 255 }, up)
    }
  }
}

/**
 * One UDP socket to the paired PC. All network I/O runs on one background thread
 * (sends) plus one receive thread; the UI just calls the methods below.
 * Every packet is AES-256-GCM sealed with the key agreed at pairing.
 */
class Connection(private val context: Context) {
  private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
  val state: StateFlow<LinkState> = _state.asStateFlow()

  private val _strength = MutableStateFlow(0f)
  /**
   * How good the link is right now, 1 = as good as it gets, 0 = gone: from the answer time
   * (smoothed, so one slow answer doesn't flash), how much it jumps around, and answers that
   * fail to arrive. Drives the color of the connection dot.
   */
  val strength: StateFlow<Float> = _strength.asStateFlow()
  private var avgRtt = 0f
  private var jitter = 0f

  /** [silentMs] = time since the last answer. */
  private fun rate(rtt: Int?, silentMs: Long) {
    if (rtt != null) {
      val r = rtt.toFloat()
      if (avgRtt == 0f) avgRtt = r
      jitter += (kotlin.math.abs(r - avgRtt) - jitter) * 0.25f
      avgRtt += (r - avgRtt) * 0.3f
    }
    _strength.value = LinkQuality.of(avgRtt + jitter, silentMs)
  }

  private val _caps = MutableStateFlow(0)
  /**
   * Capability bits from the latest PONG (Proto.CAP_*), e.g. v1.4 CAP_CAMERA, CAP_TASKS, CAP_UNLOCK.
   * Keeps the last known value while offline; check [state] is Online before trusting it.
   */
  val caps: StateFlow<Int> = _caps.asStateFlow()

  private val _player = MutableStateFlow(0)
  /** This phone's controller number (1-4), 0 = none, 5 = all 4 controller slots are in use. */
  val player: StateFlow<Int> = _player.asStateFlow()

  private val _media = MutableStateFlow<MediaInfo?>(null)
  val media: StateFlow<MediaInfo?> = _media.asStateFlow()

  private val _stats = MutableStateFlow<PcStats?>(null)
  val stats: StateFlow<PcStats?> = _stats.asStateFlow()

  private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "pcremote-io").apply { isDaemon = true } }
  private val moveIo = Executors.newSingleThreadExecutor { r -> Thread(r, "pcremote-move").apply { isDaemon = true } }
  private val pendingMoveX = AtomicInteger(0)
  private val pendingMoveY = AtomicInteger(0)
  private val moveScheduled = AtomicBoolean(false)
  private val pendingAbs = AtomicLong(-1L)
  private val absScheduled = AtomicBoolean(false)
  @Volatile private var socket: DatagramSocket? = null
  @Volatile private var target: InetSocketAddress? = null
  @Volatile private var token = 0L
  @Volatile private var sealer: Sealer? = null
  @Volatile private var lastPong = 0L
  @Volatile private var lastUdpPong = 0L
  @Volatile private var startedAt = 0L
  private var relaySince = 0L
  @Volatile var viaInternet = false
    private set
  // v1.4 A: seqs come from the process-wide [Seq] (shared with OneShot), still clock-seeded so
  // the PC sees them as newer than the previous run's (it ignores "older" key events).
  private val pending = ConcurrentHashMap<Int, ByteArray>()
  private var pingTask: ScheduledFuture<*>? = null

  private val _userDisconnected = MutableStateFlow(false)
  /**
   * True after the user tapped Disconnect: nothing reconnects by itself (address following, USB
   * switch) until they tap Connect or reopen the app.
   */
  val userDisconnected: StateFlow<Boolean> = _userDisconnected.asStateFlow()

  /** User-requested disconnect from the connection sheet. */
  fun disconnect() {
    _userDisconnected.value = true
    stop()
  }

  fun start(host: String, pairedToken: Long, key: ByteArray) {
    _userDisconnected.value = false
    io.execute {
      closeNow()
      try {
        val s = DatagramSocket().apply { soTimeout = 1000 }
        Discovery.bindToLocal(context, s)
        socket = s
        target = InetSocketAddress(InetAddress.getByName(host), Proto.PORT)
        token = pairedToken
        sealer = Sealer(key)
        lastPong = 0
        lastUdpPong = 0
        startedAt = SystemClock.elapsedRealtime()
        relaySince = 0L
        avgRtt = 0f
        jitter = 0f
        _strength.value = 0f
        RelayClient.resetBackoff()
        _state.value = LinkState.Connecting
        holdWifi(true)
        Thread({ receiveLoop(s) }, "pcremote-rx").apply { isDaemon = true }.start()
        if (!Discovery.onLocalNetwork(context)) {
          ensureRelay()
        }
        pingTask = io.scheduleWithFixedDelay(::tick, 0, 1000, TimeUnit.MILLISECONDS)
      } catch (e: Exception) {
        _state.value = LinkState.Lost
      }
    }
  }

  /**
   * Wi-Fi chips nap between packets and add 50-200 ms to the first ones after a pause. While the
   * app is on screen and connected this keeps the radio awake; it is released in [closeNow].
   */
  private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

  private fun holdWifi(on: Boolean) {
    if (!on) {
      runCatching { wifiLock?.release() }
      wifiLock = null
    } else if (wifiLock == null) runCatching {
      @Suppress("DEPRECATION")
      val mode = if (android.os.Build.VERSION.SDK_INT >= 29) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
      else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
      wifiLock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
        .createWifiLock(mode, "pcremote:link").apply { setReferenceCounted(false); acquire() }
    }
  }

  /** Disconnects; tells the PC so it releases anything held right away. */
  fun stop() {
    io.execute {
      if (socket != null) {
        val bye = packet(Proto.BYE, 0) {}
        repeat(3) { rawSend(bye) }
      }
      closeNow()
      _state.value = LinkState.Idle
    }
  }

  private fun closeNow(forceRelayDisconnect: Boolean = false) {
    pingTask?.cancel(false)
    pingTask = null
    holdWifi(false)
    socket?.close()
    socket = null
    target = null
    pending.clear()
    pendingMoveX.set(0)
    pendingMoveY.set(0)
    pendingAbs.set(-1L)
    viaInternet = false
    if (forceRelayDisconnect || !keepRelayAlive()) {
      RelayClient.disconnect()
    }
  }

  private fun ensureRelay() {
    val pc = com.pcremote.app.App.instance.prefs.pc.value ?: return
    if (pc.relayId.isEmpty() || pc.relayUrl.isEmpty()) return
    RelayClient.ensureConnected(
      pc.relayUrl,
      pc.relayId,
      onOpen = {
        io.execute {
          if (socket != null && sealer != null) {
            val pingPkt = packet(Proto.PING, 4) { putInt(SystemClock.elapsedRealtime().toInt()) }
            RelayClient.sendUdp(pingPkt)
          }
        }
      },
    ) { b -> handle(b, b.size, fromRelay = true) }
  }

  private fun tick() {
    val now = SystemClock.elapsedRealtime()
    val pingPkt = packet(Proto.PING, 4) { putInt(now.toInt()) }
    rawSend(pingPkt, forceUdp = true)
    val silentFor = if (lastPong == 0L) now - startedAt else now - lastPong
    val udpSilent = if (lastUdpPong == 0L) now - startedAt else now - lastUdpPong
    if (!Discovery.onLocalNetwork(context) || udpSilent > 1000) {
      // We have been asking through the relay for a while and nothing at all came back: that
      // connection is dead (the phone changed networks), a new one works.
      if (relaySince == 0L) relaySince = now
      if (now - relaySince > 8_000) RelayClient.dropIfSilent(8_000)
      ensureRelay()
      if (RelayClient.isConnected) RelayClient.sendUdp(pingPkt)
    } else {
      relaySince = 0L
    }
    if (lastPong != 0L) rate(null, silentFor)
    val relayStarting = _state.value is LinkState.Connecting && lastPong == 0L && RelayClient.isConnecting && silentFor < 10_000
    // Mobile networks pause for seconds without being gone.
    if (silentFor > (if (viaInternet) 7000 else 3500) && _state.value !is LinkState.Unauthorized && !relayStarting) {
      _state.value = LinkState.Lost
    }
  }

  private fun receiveLoop(s: DatagramSocket) {
    val buf = ByteArray(2048)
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

  private fun handle(b: ByteArray, len: Int, fromRelay: Boolean = false) {
    if (!Proto.isValid(b, len)) return
    if ((b[3].toInt() and 0xFF) == Proto.UNAUTHORIZED) {
      _state.value = LinkState.Unauthorized
      io.execute { closeNow(forceRelayDisconnect = true) }
      return
    }
    val sl = sealer ?: return
    val (type, s, p) = Proto.unseal(sl, b, len) ?: return
    val bb = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
    when (type) {
      Proto.PONG -> if (p.size >= 5) {
        val now = SystemClock.elapsedRealtime()
        val rtt = (now.toInt() - bb.getInt(0)).coerceIn(0, 9999)
        _caps.value = p[4].toInt() and 0xFF
        _player.value = if (p.size >= 6) p[5].toInt() and 0xFF else 0
        // v1.4 A: trailing 6-byte LAN MAC, kept with the paired PC for Wake-on-LAN.
        if (p.size >= 12) Wol.learn(p.copyOfRange(6, 12))
        if (p.size > 12) {
          val ridLen = p[12].toInt() and 0xFF
          if (p.size >= 13 + ridLen + 1) {
            val rid = String(p, 13, ridLen, Charsets.UTF_8)
            val urlLen = p[13 + ridLen].toInt() and 0xFF
            if (p.size >= 14 + ridLen + urlLen) {
              val rurl = String(p, 14 + ridLen, urlLen, Charsets.UTF_8)
              com.pcremote.app.App.instance.prefs.savePcRelay(rid, rurl)
            }
          }
        }
        if (!fromRelay) {
          lastUdpPong = now
          viaInternet = false
        } else if (lastUdpPong == 0L || now - lastUdpPong > 2500) {
          viaInternet = true
        }
        lastPong = now
        rate(rtt, 0)
        _state.value = LinkState.Online(rtt)
      }
      Proto.ACK -> pending.remove(s)
      Proto.RUMBLE -> if (p.size >= 2) Rumble.play(context, p[0].toInt() and 0xFF, p[1].toInt() and 0xFF)
      Proto.MEDIA_INFO_REPLY -> if (p.size >= 7) runCatching {
        val vol = bb.get().toInt() and 0xFF
        val muted = bb.get().toInt() != 0
        val playing = bb.get().toInt() != 0
        fun str(): String {
          val n = bb.getShort().toInt() and 0xFFFF
          val str = String(p, bb.position(), n, Charsets.UTF_8)
          bb.position(bb.position() + n)
          return str
        }
        _media.value = MediaInfo(vol, muted, playing, str(), str())
      }
      Proto.STATS_REPLY -> PcStats.parse(p)?.let { _stats.value = it }
    }
  }

  private inline fun packet(type: Int, size: Int, fill: ByteBuffer.() -> Unit): ByteArray {
    val payload = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
    return Proto.seal(sealer!!, token, type, Seq.next(), payload)
  }

  private fun rawSend(data: ByteArray, forceUdp: Boolean = false) {
    if (!forceUdp && viaInternet) {
      if (RelayClient.isConnected) RelayClient.sendUdp(data)
      return
    }
    val s = socket ?: return
    val t = target ?: return
    try {
      s.send(DatagramPacket(data, data.size, t))
    } catch (_: Exception) {
    }
  }

  /** Fire-and-forget: used for state that is superseded quickly (moves, scroll, gamepad). */
  private fun send(type: Int, size: Int = 0, fill: ByteBuffer.() -> Unit = {}) {
    io.execute { if (socket != null && sealer != null) rawSend(packet(type, size, fill)) }
  }

  /**
   * Resent until the PC ACKs it. Presses give up after ~1 s (a late key press is worse than
   * none). Releases ([persistent]) keep trying every 200 ms for 5 s, because a lost
   * "key up" would leave a key stuck; Wi-Fi power-save gaps can last several hundred ms.
   */
  private fun sendReliable(type: Int, size: Int = 0, persistent: Boolean = false, fill: ByteBuffer.() -> Unit = {}) {
    io.execute {
      if (socket == null || sealer == null) return@execute
      val id = Seq.next()
      val payload = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
      val data = Proto.seal(sealer!!, token, type, id, payload)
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
    pendingMoveX.addAndGet(dx)
    pendingMoveY.addAndGet(dy)
    if (moveScheduled.compareAndSet(false, true)) {
      moveIo.execute(::drainMove)
    }
  }

  private fun drainMove() {
    val dx = pendingMoveX.getAndSet(0)
    val dy = pendingMoveY.getAndSet(0)
    moveScheduled.set(false)
    if ((dx != 0 || dy != 0) && socket != null && sealer != null) {
      rawSend(packet(Proto.MOVE, 4) { putShort(dx.clampShort()); putShort(dy.clampShort()) })
    }
    if ((pendingMoveX.get() != 0 || pendingMoveY.get() != 0) && moveScheduled.compareAndSet(false, true)) {
      moveIo.execute(::drainMove)
    }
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
  fun moveTo(x: Int, y: Int) {
    val cx = x.coerceIn(0, 65535).toLong()
    val cy = y.coerceIn(0, 65535).toLong()
    pendingAbs.set((cx shl 16) or cy)
    if (absScheduled.compareAndSet(false, true)) {
      moveIo.execute(::drainAbsMove)
    }
  }

  private fun drainAbsMove() {
    val packed = pendingAbs.getAndSet(-1L)
    absScheduled.set(false)
    if (packed >= 0L && socket != null && sealer != null) {
      val x = ((packed ushr 16) and 0xFFFFL).toInt()
      val y = (packed and 0xFFFFL).toInt()
      rawSend(packet(Proto.ABS_MOVE, 4) { putShort(x.toShort()); putShort(y.toShort()) })
    }
    if (pendingAbs.get() >= 0L && absScheduled.compareAndSet(false, true)) {
      moveIo.execute(::drainAbsMove)
    }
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

  private val pendingLaser = java.util.concurrent.atomic.AtomicReference<ByteArray?>(null)

  /**
   * The laser circle: [x], [y] 0..65535 over the PC's screen, [size] = diameter in 1/1000 of the
   * screen height. The PC hides it by itself 0.7 s after the last call.
   */
  fun laser(show: Boolean, x: Int, y: Int, size: Int, argb: Int, ring: Boolean) {
    val body = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
      .put(if (show) 1 else 0).putShort(x.coerceIn(0, 65535).toShort()).putShort(y.coerceIn(0, 65535).toShort())
      .putShort(size.toShort()).putInt(argb).put(if (ring) 1 else 0).array()
    // Only the newest position matters: a busy sender skips the ones in between.
    if (pendingLaser.getAndSet(body) == null) moveIo.execute {
      val b = pendingLaser.getAndSet(null) ?: return@execute
      if (socket != null && sealer != null) repeat(if (show) 1 else 3) { rawSend(packet(Proto.LASER, b.size) { put(b) }) }
    }
  }

  fun requestMediaInfo() = send(Proto.MEDIA_INFO)
  fun requestStats() = send(Proto.STATS)

  fun setVolume(percent: Int) = send(Proto.SET_VOLUME, 1) { put(percent.coerceIn(0, 100).toByte()) }

  private fun Int.clampShort(): Short = coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
}

internal fun keepRelayAlive(): Boolean =
  com.pcremote.app.SpeakerService.isOn ||
    com.pcremote.app.VoiceService.isOn ||
    com.pcremote.app.data.Transfers.isBusy ||
    // Webcam / casting run on in the background.
    com.pcremote.app.projector.Projector.running ||
    com.pcremote.app.data.Transfers.state.value.let {
      it is com.pcremote.app.data.TransferState.Sending || it is com.pcremote.app.data.TransferState.Receiving
    }

/** Background work ended: with the app closed nobody else needs the relay connection. */
internal fun releaseRelayIfUnused() {
  if (com.pcremote.app.App.instance.conn.state.value is LinkState.Idle && !keepRelayAlive()) RelayClient.disconnect()
}

/**
 * Sends one sealed packet without a running [Connection] and waits for its answer:
 * used by home-screen widgets (the app may not be open). Blocking: call off the main thread.
 */
object OneShot {
  fun ping(context: Context, timeoutMs: Int = 600): Boolean =
    request(context, Proto.PING, answer = Proto.PONG, timeoutMs = timeoutMs) != null

  fun request(context: Context, type: Int, payload: ByteArray = ByteArray(0), answer: Int = Proto.ACK, timeoutMs: Int = 1500): ByteArray? {
    val pc = com.pcremote.app.App.instance.prefs.pc.value ?: return null
    val key = pc.key ?: return null
    val sealer = Sealer(key)
    // v1.4 A: shared counter, so this can't collide with (or be "older" than) the live link's
    // seqs; every resend below reuses it, so the PC acts on the request only once.
    val seq = Seq.next()
    val data = Proto.seal(sealer, pc.token, type, seq, payload)
    val hasRelay = pc.relayId.isNotEmpty() && pc.relayUrl.isNotEmpty()
    val viaRelayOnly = com.pcremote.app.App.instance.conn.viaInternet || !Discovery.onLocalNetwork(context)

    if (!(viaRelayOnly && hasRelay)) {
      val lanTimeout = if (hasRelay) minOf(timeoutMs, 800) else timeoutMs
      val lan = requestLan(context, pc.host, sealer, data, answer, lanTimeout)
      if (lan != null) return lan
    }
    if (hasRelay) {
      return requestRelay(pc.relayUrl, pc.relayId, sealer, data, answer, maxOf(timeoutMs, 2000))
    }
    return null
  }

  private fun requestLan(
    context: Context,
    host: String,
    sealer: Sealer,
    data: ByteArray,
    answer: Int,
    timeoutMs: Int,
  ): ByteArray? = runCatching {
    DatagramSocket().use { s ->
      Discovery.bindToLocal(context, s)
      s.soTimeout = minOf(500, maxOf(100, timeoutMs))
      val addr = InetSocketAddress(InetAddress.getByName(host), Proto.PORT)
      val buf = ByteArray(2048)
      val deadline = SystemClock.elapsedRealtime() + timeoutMs
      while (SystemClock.elapsedRealtime() < deadline) {
        s.send(DatagramPacket(data, data.size, addr))
        try {
          val p = DatagramPacket(buf, buf.size)
          s.receive(p)
          val (t, _, body) = Proto.unseal(sealer, buf, p.length) ?: continue
          if (t == answer) return@use body
        } catch (_: SocketTimeoutException) {
        }
      }
      null
    }
  }.getOrNull()

  private fun requestRelay(
    relayUrl: String,
    relayId: String,
    sealer: Sealer,
    data: ByteArray,
    answer: Int,
    timeoutMs: Int,
  ): ByteArray? {
    val queue = LinkedBlockingQueue<ByteArray>()
    val listener: (ByteArray) -> Unit = { queue.offer(it) }
    RelayClient.addUdpListener(listener)
    val openedHere = !RelayClient.isConnected
    try {
      if (!RelayClient.isConnected) {
        RelayClient.ensureConnected(relayUrl, relayId, onUdp = null)
        val connectDeadline = SystemClock.elapsedRealtime() + maxOf(timeoutMs, 3000)
        while (!RelayClient.isConnected && SystemClock.elapsedRealtime() < connectDeadline) {
          Thread.sleep(50)
        }
      }
      if (!RelayClient.isConnected) return null
      val deadline = SystemClock.elapsedRealtime() + timeoutMs
      while (SystemClock.elapsedRealtime() < deadline) {
        RelayClient.sendUdp(data)
        val roundEnd = minOf(deadline, SystemClock.elapsedRealtime() + 450)
        while (SystemClock.elapsedRealtime() < roundEnd) {
          val rem = roundEnd - SystemClock.elapsedRealtime()
          if (rem <= 0) break
          val pkt = queue.poll(rem, TimeUnit.MILLISECONDS) ?: break
          val (t, _, body) = Proto.unseal(sealer, pkt, pkt.size) ?: continue
          if (t == answer) return body
        }
      }
      return null
    } catch (_: Exception) {
      return null
    } finally {
      RelayClient.removeUdpListener(listener)
      if (openedHere && com.pcremote.app.App.instance.conn.state.value is LinkState.Idle && !keepRelayAlive()) {
        RelayClient.disconnect()
      }
    }
  }
}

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

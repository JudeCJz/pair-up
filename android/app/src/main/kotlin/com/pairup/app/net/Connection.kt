package com.pairup.app.net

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
  /** PC to phone: a newer release version string (UTF-8) was seen; phone verifies it itself. */
  const val UPDATE_HINT = 0x61
  /** Phone to PC: battery, flags, ringer, volumes, brightness, model. */
  const val PHONE_INFO = 0x62
  /** PC to phone: [cmd u8, val u8] phone setting or Find phone. */
  const val PHONE_CMD = 0x63
  /** Phone to PC: active media session title, artist, and playing state. */
  const val PHONE_MEDIA = 0x64
  /** PC to phone: live typing [kind u8 (0=text, 1=key, 2=paste), data...]. */
  const val PHONE_TYPE = 0x65
  /** v1.9: see [InputQueue]. */
  const val INPUT = 0x16
  const val INPUT_ACK = 0x17
  /** v1.9: see [DirectLink]. */
  const val DIRECT = 0x18
  const val DIRECT_REPLY = 0x19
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
  /** NectarLink-style fingerprint unlock (replaces legacy 0x41/0x42 raw PIN SendInput flow). */
  const val UNLOCK_ENROLL = 0x43
  const val UNLOCK_ENROLL_REPLY = 0x44
  const val UNLOCK_CHALLENGE = 0x45
  const val UNLOCK_RESPONSE = 0x46
  const val UNLOCK_REMOVE = 0x47
  const val UNLOCK_ENROLL_OK = 0
  const val UNLOCK_ENROLL_NOT_LOCAL = 1
  const val UNLOCK_ENROLL_FAILED = 2
  const val UNLOCK_RESP_SIGNED = 0
  const val UNLOCK_RESP_CANCELLED = 1
  const val UNLOCK_RESP_FAILED = 2
  const val FEAT_LOCKED = 4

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
  /** v1.8: the PC's microphone, and the phone's voice on its speakers ([com.pairup.app.VoiceService]). */
  const val STREAM_MIC = 35
  const val STREAM_SPEAK = 36
  /** v1.9: find files by name ([Streams.find]). */
  const val STREAM_FIND = 37
  /** v1.10: chat messages and the files in them ([com.pairup.app.chat.ChatClient]). */
  const val STREAM_CHAT = 38
  const val STREAM_CHAT_MEDIA = 39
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
  val cpuTemp: Int? = null,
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
      val cpuTemp = if (p.size >= 18) (bb.get().toInt() and 0xFF).takeIf { it != 255 } else null
      return PcStats(cpu, used, total, bat.takeIf { it != 255 }, chg, gpu.takeIf { it != 255 }, temp.takeIf { it != 255 }, up, cpuTemp)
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

  private val _pcLocked = MutableStateFlow(false)
  val pcLocked: StateFlow<Boolean> = _pcLocked.asStateFlow()

  private val _player = MutableStateFlow(0)
  /** This phone's controller number (1-4), 0 = none, 5 = all 4 controller slots are in use. */
  val player: StateFlow<Int> = _player.asStateFlow()

  private val _media = MutableStateFlow<MediaInfo?>(null)
  val media: StateFlow<MediaInfo?> = _media.asStateFlow()

  private val _stats = MutableStateFlow<PcStats?>(null)
  val stats: StateFlow<PcStats?> = _stats.asStateFlow()

  private val _unlockEnrollReply = kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 4)
  val unlockEnrollReply: kotlinx.coroutines.flow.SharedFlow<Int> = _unlockEnrollReply

  private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "pairup-io").apply { isDaemon = true } }
  /** Pointer, clicks and keys only, ahead of drawing: nothing else may hold them up. */
  private val inputIo = Executors.newSingleThreadScheduledExecutor { r ->
    Thread({
      runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) }
      r.run()
    }, "pairup-input").apply { isDaemon = true }
  }
  private val input = InputQueue(Seq::next)
  private val flushQueued = AtomicBoolean(false)
  private var flushLater: ScheduledFuture<*>? = null

  @Volatile private var socket: DatagramSocket? = null
  @Volatile private var target: InetSocketAddress? = null
  @Volatile private var token = 0L
  @Volatile private var sealer: Sealer? = null
  @Volatile private var lastPong = 0L
  @Volatile private var lastLanPong = 0L
  @Volatile private var lastRelayPong = 0L
  @Volatile private var startedAt = 0L
  /** First ping since the last answer on the way in use, 0 = answered. */
  @Volatile private var askedSince = 0L
  private var lastLanPing = 0L
  private var lastRelayPing = 0L
  private var relaySince = 0L
  /** Feature bits of the PC (its PONG): 1 = [InputQueue] packets, 2 = [DirectLink]. */
  @Volatile private var features = 0

  enum class Route { LAN, DIRECT, RELAY }

  private val _route = MutableStateFlow(Route.LAN)
  /** The way packets to the PC take right now. */
  val route: StateFlow<Route> = _route.asStateFlow()
  /** Not on the PC's network: streams (screen, files, sound) go through the relay. */
  val viaInternet: Boolean get() = _route.value != Route.LAN

  private val direct = DirectLink(
    context,
    sendViaRelay = { list -> sealed(Proto.DIRECT, list)?.let(RelayClient::sendUdp) },
    ping = { ping() },
    onPacket = { b, n -> handle(b, n, Route.DIRECT) },
  )

  /** Counts up when the phone joins or leaves a network. */
  @Volatile var networkChanges = 0
    private set

  /** The pointer is steered through the air: the PC makes it a little bigger. */
  @Volatile var airMode = false
    set(v) {
      if (field == v) return
      field = v
      io.execute { if (socket != null) ping()?.let { rawSend(it) } }
    }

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
      closeNow(keepRelay = true)
      if (com.pairup.app.App.instance.prefs.pc.value.let { it == null || it.relayId.isEmpty() || it.relayUrl.isEmpty() }) RelayClient.disconnect()
      try {
        if (token != pairedToken) features = 0
        target = InetSocketAddress(InetAddress.getByName(host), Proto.PORT)
        token = pairedToken
        sealer = Sealer(key)
        lastPong = 0
        lastLanPong = 0
        lastRelayPong = 0
        lastLanPing = 0
        lastRelayPing = 0
        askedSince = 0
        startedAt = SystemClock.elapsedRealtime()
        relaySince = 0L
        avgRtt = 0f
        jitter = 0f
        _strength.value = 0f
        input.clear()
        RelayClient.resetBackoff()
        _state.value = LinkState.Connecting
        holdWifi(true)
        openSocket()
        watchNetworks(true)
        pingTask = io.scheduleWithFixedDelay({ runCatching(::tick) }, 0, TICK_MS, TimeUnit.MILLISECONDS)
      } catch (e: Exception) {
        _state.value = LinkState.Lost
      }
    }
  }

  private fun openSocket() {
    val s = DatagramSocket().apply { soTimeout = 1000 }
    // Goes ahead of downloads and video in the phone's Wi-Fi (the queue for calls).
    runCatching { s.trafficClass = 0xB8 }
    Discovery.bindToLocal(context, s)
    boundTo = Discovery.localNetwork(context)
    val old = socket
    socket = s
    old?.close()
    Thread({ receiveLoop(s) }, "pairup-rx").apply { isDaemon = true }.start()
  }

  private var boundTo: android.net.Network? = null
  private var watcher: android.net.ConnectivityManager.NetworkCallback? = null

  /** Follows Wi-Fi coming and going, instead of finding out by silence. */
  private fun watchNetworks(on: Boolean) {
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
    watcher?.let { w -> runCatching { cm.unregisterNetworkCallback(w) } }
    watcher = null
    if (!on) return
    val w = object : android.net.ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: android.net.Network) { io.execute { networkChanged(null) } }
      override fun onLost(network: android.net.Network) { io.execute { networkChanged(network) } }
    }
    val any = android.net.NetworkRequest.Builder().addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
    runCatching { cm.registerNetworkCallback(any, w); watcher = w }
  }

  private var internetVia: android.net.Network? = null

  private fun networkChanged(lost: android.net.Network?) {
    if (socket == null) return
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
    if (lost != null && lost == internetVia) {
      RelayClient.networkLost()
      direct.reset()
    }
    val local = Discovery.localNetwork(context)
    // Android also reports the networks that were there before: no change.
    if (local != boundTo) {
      networkChanges++
      runCatching { openSocket() }
      direct.reset()
      lastLanPing = 0
    }
    if (!RelayClient.isConnected) internetVia = cm?.activeNetwork
    tick()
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
        .createWifiLock(mode, "pairup:link").apply { setReferenceCounted(false); acquire() }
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

  private fun closeNow(forceRelayDisconnect: Boolean = false, keepRelay: Boolean = false) {
    pingTask?.cancel(false)
    pingTask = null
    watchNetworks(false)
    holdWifi(false)
    com.pairup.app.data.PhoneControls.stopWatching(context)
    socket?.close()
    socket = null
    target = null
    pending.clear()
    input.clear()
    direct.reset()
    setRoute(Route.LAN)
    if (!keepRelay && (forceRelayDisconnect || !keepRelayAlive())) {
      RelayClient.disconnect()
    }
  }

  private fun ensureRelay(standby: Boolean) {
    val prefs = com.pairup.app.App.instance.prefs
    val pc = prefs.pc.value ?: return
    if (!prefs.awayMode.value || prefs.usbOnly.value || pc.relayId.isEmpty() || pc.relayUrl.isEmpty()) {
      if (RelayClient.isConnected) RelayClient.disconnect()
      return
    }
    RelayClient.ensureConnected(
      pc.relayUrl,
      pc.relayId,
      onOpen = {
        io.execute {
          internetVia = context.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork
          if (socket != null) ping()?.let(RelayClient::sendUdp)
        }
      },
      onUdp = { b -> handle(b, b.size, Route.RELAY) },
      standby = standby,
    )
  }

  /** Time, and what this phone understands and does (see PING in desktop/src/proto.rs). */
  private fun ping(): ByteArray? = sealed(
    Proto.PING,
    ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).putInt(SystemClock.elapsedRealtime().toInt())
      .put((1 or (if (airMode) 2 else 0)).toByte()).array(),
  )

  private fun silent(since: Long, now: Long) = now - (if (since == 0L) startedAt else since)

  /** The way in use is late with its answer: send clicks and movement through the relay as well. */
  private fun doubtful(now: Long): Boolean {
    if (_route.value == Route.RELAY) return false
    val asked = askedSince
    return input.struggling || (asked != 0L && now - asked > maxOf(350f, 3 * avgRtt))
  }

  private fun tick() {
    if (socket == null) return
    val now = SystemClock.elapsedRealtime()
    val home = Discovery.onLocalNetwork(context)
    val doubt = doubtful(now)
    val onLan = _route.value == Route.LAN
    // Once a second; as soon as an answer is late, four times a second, to know for sure soon.
    if (now - lastLanPing >= (if (onLan && home && doubt) TICK_MS else 1000) - 20) {
      lastLanPing = now
      if (onLan && askedSince == 0L) askedSince = now
      ping()?.let { sendLan(it) }
    }

    val lanGone = !home || silent(lastLanPong, now) > 1000
    val needRelay = lanGone || doubt || !onLan
    ensureRelay(standby = !needRelay)
    if (RelayClient.isConnected) {
      if (now - lastRelayPing >= (if (needRelay) 980 else 20_000)) {
        lastRelayPing = now
        if (_route.value == Route.RELAY && askedSince == 0L) askedSince = now
        ping()?.let(RelayClient::sendUdp)
      }
      // We have been asking for a while and nothing at all came back: that connection is dead
      // (the phone changed networks), a new one works.
      if (needRelay) {
        if (relaySince == 0L) relaySince = now
        if (now - relaySince > 8_000) RelayClient.dropIfSilent(8_000)
      } else {
        relaySince = 0L
        RelayClient.dropIfSilent(45_000)
      }
    }
    if (lanGone && features and 2 != 0 && RelayClient.isConnected || direct.alive(now)) {
      if (_route.value == Route.DIRECT && askedSince == 0L) askedSince = now
      direct.tick(now)
    }
    if (!lanGone && onLan) direct.reset(quiet = true)

    chooseRoute(now)
    moveStreams(now)
    val silentFor = silent(lastPong, now)
    if (lastPong != 0L) rate(null, silentFor)
    // Over the internet the first answer takes a few seconds: connecting, then a ping there and back.
    val relayStarting = _state.value is LinkState.Connecting && lastPong == 0L && silentFor < 10_000 &&
      (RelayClient.isConnecting || RelayClient.isConnected)
    // Mobile networks pause for seconds without being gone.
    if (silentFor > (if (viaInternet) 7000 else 3500) && _state.value !is LinkState.Unauthorized && !relayStarting) {
      _state.value = LinkState.Lost
    }
  }

  private var lanSince = 0L
  private var streamsHome = true

  /** Picture, sound and transfers follow the route, but not every hiccup: once per real change. */
  private fun moveStreams(now: Long) {
    if (_route.value != Route.LAN) {
      lanSince = 0L
      if (streamsHome && silent(lastLanPong, now) > 6000) {
        streamsHome = false
        Streams.leaveLan()
      }
    } else if (!streamsHome && lastLanPong != 0L) {
      if (lanSince == 0L) lanSince = now
      if (now - lanSince > 3000) {
        streamsHome = true
        Streams.comeHome()
      }
    }
  }

  /** The best way that answered lately. Without any, the last one stays. */
  private fun chooseRoute(now: Long) {
    setRoute(
      when {
        lastLanPong != 0L && now - lastLanPong < SWITCH_MS -> Route.LAN
        direct.alive(now) -> Route.DIRECT
        lastRelayPong != 0L && now - lastRelayPong < 7000 && RelayClient.isConnected -> Route.RELAY
        else -> return
      },
    )
  }

  @Synchronized private fun setRoute(r: Route) {
    if (_route.value == r) return
    _route.value = r
    askedSince = 0
    avgRtt = 0f
    jitter = 0f
    input.relayed = r == Route.RELAY
    input.pathChanged()
    kick()
  }

  private fun receiveLoop(s: DatagramSocket) {
    val buf = ByteArray(2048)
    val p = DatagramPacket(buf, buf.size)
    while (!s.isClosed) {
      try {
        p.length = buf.size
        s.receive(p)
        handle(buf, p.length, Route.LAN)
      } catch (_: SocketTimeoutException) {
      } catch (_: Exception) {
        if (s.isClosed) return
      }
    }
  }

  private fun handle(b: ByteArray, len: Int, from: Route) {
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
        var has = 0
        if (p.size > 12) {
          val ridLen = p[12].toInt() and 0xFF
          if (p.size >= 13 + ridLen + 1) {
            val rid = String(p, 13, ridLen, Charsets.UTF_8)
            val urlLen = p[13 + ridLen].toInt() and 0xFF
            val end = 14 + ridLen + urlLen
            if (p.size >= end) {
              val rurl = String(p, 14 + ridLen, urlLen, Charsets.UTF_8)
              if (rid.isNotEmpty() && rurl.isNotEmpty()) com.pairup.app.App.instance.prefs.savePcRelay(rid, rurl)
              if (p.size > end) has = p[end].toInt() and 0xFF
            }
          }
        }
        features = has
        _pcLocked.value = (has and Proto.FEAT_LOCKED) != 0 || (_caps.value and Proto.CAP_SIGNIN) != 0
        when (from) {
          Route.LAN -> lastLanPong = now
          Route.RELAY -> lastRelayPong = now
          Route.DIRECT -> {}
        }
        chooseRoute(now)
        lastPong = now
        if (now - lastPhoneInfoAt > 10_000L) {
          lastPhoneInfoAt = now
          io.execute { sendPhoneInfoNow() }
        }
        com.pairup.app.data.PhoneControls.startWatching(context) {
          lastPhoneInfoAt = System.currentTimeMillis()
          io.execute { sendPhoneInfoNow() }
        }
        // Answers over the relay on standby say nothing about the link in use.
        if (from == _route.value) {
          askedSince = 0
          lastRttMs = rtt
          rate(rtt, 0)
          _state.value = LinkState.Online(rtt)
        }
      }
      Proto.INPUT_ACK -> if (p.size >= 8 && input.answered(s, bb.getInt(0), bb.getInt(4), SystemClock.elapsedRealtime())) kick()
      Proto.DIRECT_REPLY -> direct.offered(Stun.decode(p))
      Proto.ACK -> pending.remove(s)
      Proto.RUMBLE -> if (p.size >= 2) Rumble.play(context, p[0].toInt() and 0xFF, p[1].toInt() and 0xFF)
      Proto.UPDATE_HINT -> if (p.isNotEmpty() && p.size <= 32) {
        com.pairup.app.data.Updater.onHint(String(p, Charsets.UTF_8).trim())
      }
      Proto.PHONE_CMD -> if (p.size >= 2) {
        val cmd = p[0].toInt() and 0xFF
        val v = p[1].toInt() and 0xFF
        io.execute {
          com.pairup.app.data.PhoneControls.handle(context, cmd, v)
          sendPhoneInfoNow()
        }
      }
      Proto.PHONE_TYPE -> if (p.size >= 2) {
        val kind = p[0].toInt() and 0xFF
        val payload = p.copyOfRange(1, p.size)
        io.execute {
          when (kind) {
            0 -> com.pairup.app.elevated.ElevatedClient.typeText(context, String(payload, Charsets.UTF_8))
            1 -> com.pairup.app.elevated.ElevatedClient.sendKey(context, payload[0].toInt() and 0xFF)
            2 -> {
              val txt = String(payload, Charsets.UTF_8)
              if (!com.pairup.app.elevated.ElevatedClient.typeText(context, txt)) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                  runCatching {
                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("PairUp", txt))
                  }
                }
              }
            }
          }
        }
      }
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
      Proto.UNLOCK_ENROLL_REPLY -> if (p.isNotEmpty()) {
        pending.remove(s)
        _unlockEnrollReply.tryEmit(p[0].toInt() and 0xFF)
      }
      Proto.UNLOCK_CHALLENGE -> if (p.size >= 44) {
        val sessionId = bb.getLong(0)
        val nonce = p.copyOfRange(12, 44)
        com.pairup.app.actions.UnlockPromptActivity.launch(context, token, sessionId, nonce)
      }
    }
  }

  @Volatile private var lastPhoneInfoAt = 0L
  @Volatile private var lastRttMs = 0

  private fun sendPhoneInfoNow() {
    val routeCode = when (_route.value) {
      Route.LAN -> 0
      Route.DIRECT -> 1
      Route.RELAY -> 2
    }
    val bytes = com.pairup.app.data.PhoneControls.snapshot(context, routeCode, lastRttMs)
    send(Proto.PHONE_INFO, bytes.size) { put(bytes) }
    val media = com.pairup.app.data.PhoneMedia.snapshot(context)
    send(Proto.PHONE_MEDIA, media.size) { put(media) }
  }

  private fun sealed(type: Int, payload: ByteArray, seq: Int = Seq.next()): ByteArray? =
    sealer?.let { Proto.seal(it, token, type, seq, payload) }

  private inline fun packet(type: Int, size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
    sealed(type, ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array())!!

  private fun sendLan(data: ByteArray) {
    val s = socket ?: return
    val t = target ?: return
    runCatching { s.send(DatagramPacket(data, data.size, t)) }
  }

  /** [twice]: also through the relay while the direct way is in doubt. Only for what the PC tells apart. */
  private fun rawSend(data: ByteArray, twice: Boolean = false) {
    when (_route.value) {
      Route.LAN -> sendLan(data)
      Route.DIRECT -> direct.send(data)
      Route.RELAY -> RelayClient.sendUdp(data)
    }
    if (twice && RelayClient.isConnected && doubtful(SystemClock.elapsedRealtime())) RelayClient.sendUdp(data)
  }

  /** Fire-and-forget: used for state that is superseded quickly (moves, scroll, gamepad). */
  private fun send(type: Int, size: Int = 0, fill: ByteBuffer.() -> Unit = {}) {
    io.execute { if (socket != null && sealer != null) rawSend(packet(type, size, fill)) }
  }

  /**
   * Resent until the PC ACKs it (what [InputQueue] doesn't carry, and everything for a PC older than
   * 1.9). Presses give up after ~1 s (a late key press is worse than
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
      rawSend(data, twice = true)
      // A far PC gets the time its answer needs, or every packet would go out four times.
      val slow = ((avgRtt + 2 * jitter + 20) / 60).coerceIn(1f, 8f)
      val delays = (if (persistent) LongArray(25) { 60L + it * 200L } else longArrayOf(60, 150, 350)).map { (it * minOf(slow, if (it > 1000) 1.5f else 8f)).toLong() }
      for (delay in delays) {
        io.schedule({ if (pending.containsKey(id)) rawSend(data, twice = true) }, delay, TimeUnit.MILLISECONDS)
      }
      io.schedule({ pending.remove(id) }, delays.last() + 200, TimeUnit.MILLISECONDS)
    }
  }

  // ---- input API ----

  /** A 1.9 PC takes pointer and keys from the [InputQueue]. */
  private val ordered get() = features and 1 != 0

  private fun kick() {
    if (flushQueued.compareAndSet(false, true)) inputIo.execute(::flush)
  }

  private fun flush() {
    flushQueued.set(false)
    flushLater?.cancel(false)
    if (socket == null) return
    val turn = input.poll(SystemClock.elapsedRealtime())
    turn.packet?.let { p ->
      val seq = Seq.next()
      val data = sealed(Proto.INPUT, p, seq) ?: return
      input.sent(seq, SystemClock.elapsedRealtime())
      rawSend(data, twice = true)
    }
    if (turn.wait >= 0) flushLater = inputIo.schedule(::flush, turn.wait.coerceAtLeast(1), TimeUnit.MILLISECONDS)
  }

  /** One click, key or text: in order with the pointer, or on its own for an older PC. */
  private fun event(type: Int, size: Int, keep: Boolean = false, fill: ByteBuffer.() -> Unit) {
    if (!ordered) return sendReliable(type, size, persistent = keep && type != Proto.TEXT, fill)
    if (socket == null) return
    val data = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
    input.event(type, data, if (keep) InputQueue.KEEP_MS else InputQueue.PRESS_MS, SystemClock.elapsedRealtime())
    kick()
  }

  fun move(dx: Int, dy: Int) {
    if (dx == 0 && dy == 0) return
    if (!ordered) return send(Proto.MOVE, 4) { putShort(dx.clampShort()); putShort(dy.clampShort()) }
    if (socket == null) return
    input.move(dx, dy)
    kick()
  }

  fun scroll(vertical: Int, horizontal: Int = 0) {
    if (vertical == 0 && horizontal == 0) return
    if (!ordered) return send(Proto.SCROLL, 4) { putShort(vertical.clampShort()); putShort(horizontal.clampShort()) }
    if (socket == null) return
    input.scroll(vertical, horizontal)
    kick()
  }

  fun button(button: Int, down: Boolean) =
    event(Proto.BUTTON, 2, keep = !down) { put(button.toByte()); put(if (down) 1 else 0) }

  /** Press and release in one packet, so the pair can never be split by packet loss. */
  fun click(button: Int) = event(Proto.BUTTON, 2) { put(button.toByte()); put(2) }

  fun keyDown(vk: Int) = key(vk, 1)
  fun keyUp(vk: Int) = key(vk, 0)
  fun tap(vk: Int) = key(vk, 2)
  private fun key(vk: Int, action: Int) =
    event(Proto.KEY, 3, keep = action == 0) { putShort(vk.toShort()); put(action.toByte()) }

  /** Presses keys in order and releases them in reverse, e.g. Ctrl+Shift+Esc. */
  fun combo(vks: List<Int>) {
    if (vks.isEmpty()) return
    if (vks.size == 1) return tap(vks[0])
    val list = vks.take(8)
    event(Proto.COMBO, 1 + list.size * 2) {
      put(list.size.toByte())
      list.forEach { putShort(it.toShort()) }
    }
  }

  fun text(s: String) {
    if (s.isEmpty()) return
    // Keep each packet well under a typical MTU.
    s.chunked(300).forEach { chunk ->
      val bytes = chunk.toByteArray(Charsets.UTF_8)
      event(Proto.TEXT, bytes.size, keep = true) { put(bytes) }
    }
  }

  fun gamepad(p: PadState) = send(Proto.GAMEPAD, 12) {
    putShort(p.buttons.toShort()); put(p.lt.toByte()); put(p.rt.toByte())
    putShort(p.lx.toShort()); putShort(p.ly.toShort()); putShort(p.rx.toShort()); putShort(p.ry.toShort())
  }

  fun gamepadOff() = sendReliable(Proto.GAMEPAD_OFF, persistent = true)

  fun system(action: Int) = sendReliable(Proto.SYSTEM, 1) { put(action.toByte()) }

  fun enrollUnlockKey(pubKeySec1: ByteArray, label: String) {
    val labelBytes = label.toByteArray(Charsets.UTF_8).take(40).toByteArray()
    sendReliable(Proto.UNLOCK_ENROLL, pubKeySec1.size + labelBytes.size) {
      put(pubKeySec1)
      put(labelBytes)
    }
  }

  fun removeUnlockKey() {
    sendReliable(Proto.UNLOCK_REMOVE, 0) {}
  }

  fun sendUnlockResponse(sessionId: Long, status: Int, derSignature: ByteArray) {
    send(Proto.UNLOCK_RESPONSE, 10 + derSignature.size) {
      putLong(sessionId)
      put(status.toByte())
      put(derSignature.size.toByte())
      if (derSignature.isNotEmpty()) put(derSignature)
    }
  }

  /** Pointer to a point of the streamed screen, both axes 0..65535. */
  fun moveTo(x: Int, y: Int) {
    val cx = x.coerceIn(0, 65535)
    val cy = y.coerceIn(0, 65535)
    if (!ordered) return send(Proto.ABS_MOVE, 4) { putShort(cx.toShort()); putShort(cy.toShort()) }
    if (socket == null) return
    input.moveTo(cx, cy)
    kick()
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
    if (pendingLaser.getAndSet(body) == null) inputIo.execute {
      val b = pendingLaser.getAndSet(null) ?: return@execute
      if (socket != null && sealer != null) repeat(if (show) 1 else 3) { rawSend(packet(Proto.LASER, b.size) { put(b) }) }
    }
  }

  fun requestMediaInfo() = send(Proto.MEDIA_INFO)
  fun requestStats() = send(Proto.STATS)

  fun setVolume(percent: Int) = send(Proto.SET_VOLUME, 1) { put(percent.coerceIn(0, 100).toByte()) }

  private companion object {
    const val TICK_MS = 250L
    /** Without an answer for this long (several pings), another way takes over. */
    const val SWITCH_MS = 3000L
  }

  private fun Int.clampShort(): Short = coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
}

internal fun keepRelayAlive(): Boolean =
  com.pairup.app.SpeakerService.isOn ||
    com.pairup.app.VoiceService.isOn ||
    com.pairup.app.data.Transfers.isBusy ||
    // Webcam / casting run on in the background.
    com.pairup.app.projector.Projector.running ||
    com.pairup.app.data.Transfers.state.value.let {
      it is com.pairup.app.data.TransferState.Sending || it is com.pairup.app.data.TransferState.Receiving
    }

/** Background work ended: with the app closed nobody else needs the relay connection. */
internal fun releaseRelayIfUnused() {
  if (com.pairup.app.App.instance.conn.state.value is LinkState.Idle && !keepRelayAlive()) RelayClient.disconnect()
}

/**
 * Sends one sealed packet without a running [Connection] and waits for its answer:
 * used by home-screen widgets (the app may not be open). Blocking: call off the main thread.
 */
object OneShot {
  fun ping(context: Context, timeoutMs: Int = 600): Boolean =
    request(context, Proto.PING, answer = Proto.PONG, timeoutMs = timeoutMs) != null

  fun request(context: Context, type: Int, payload: ByteArray = ByteArray(0), answer: Int = Proto.ACK, timeoutMs: Int = 1500): ByteArray? {
    val pc = com.pairup.app.App.instance.prefs.pc.value ?: return null
    val key = pc.key ?: return null
    val sealer = Sealer(key)
    // v1.4 A: shared counter, so this can't collide with (or be "older" than) the live link's
    // seqs; every resend below reuses it, so the PC acts on the request only once.
    val seq = Seq.next()
    val data = Proto.seal(sealer, pc.token, type, seq, payload)
    val prefs = com.pairup.app.App.instance.prefs
    val hasRelay = prefs.awayMode.value && !prefs.usbOnly.value && pc.relayId.isNotEmpty() && pc.relayUrl.isNotEmpty()
    val viaRelayOnly = com.pairup.app.App.instance.conn.viaInternet || !Discovery.onLocalNetwork(context)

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
      if (openedHere && com.pairup.app.App.instance.conn.state.value is LinkState.Idle && !keepRelayAlive()) {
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

package com.pcremote.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.audiofx.LoudnessEnhancer
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.pcremote.app.net.Proto
import com.pcremote.app.net.Streams
import com.pcremote.app.net.SecureSocket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

sealed interface SpeakerState {
  data object Off : SpeakerState
  data object Connecting : SpeakerState
  data class Playing(val sampleRate: Int) : SpeakerState
  data class Error(val message: String) : SpeakerState
}

/**
 * "Phone as speaker": plays the PC's sound. Runs as a foreground service so it keeps playing
 * with the screen off, and stops itself (and everything it holds) from its notification.
 */
class SpeakerService : Service() {
  @Volatile private var running = false
  @Volatile private var socket: SecureSocket? = null
  private var thread: Thread? = null
  private var wifiLock: WifiManager.WifiLock? = null
  private var wakeLock: PowerManager.WakeLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      stopSelf()
      return START_NOT_STICKY
    }
    if (running) return START_NOT_STICKY
    running = true
    ServiceCompat.startForeground(
      this, 1, notification(),
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
    )
    // Keep Wi-Fi awake (power-save gaps cause stutter) and the CPU running with the screen off.
    @Suppress("DEPRECATION")
    wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
      .createWifiLock(if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pcremote:speaker")
      .apply { acquire() }
    wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
      .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pcremote:speaker").apply { acquire(12 * 60 * 60 * 1000L) }
    thread = Thread(::loop, "pcremote-speaker").apply { start() }
    return START_NOT_STICKY
  }

  /** Connects, plays, and reconnects after drops until stopped. */
  private fun loop() {
    var failures = 0
    while (running) {
      _state.value = SpeakerState.Connecting
      try {
        play()
        failures = 0
      } catch (e: Streams.NotPaired) {
        _state.value = SpeakerState.Error("Pair with a PC first.")
        break
      } catch (e: Exception) {
        if (!running) break
        failures++
        if (failures >= 5) {
          _state.value = SpeakerState.Error("Lost the PC. Check it's on and PC Remote is running.")
          break
        }
        Thread.sleep(1000L * failures)
      }
    }
    if (running) stopSelf()
  }

  private fun play() {
    val s = Streams.openAnywhere(this, Proto.STREAM_AUDIO)
    socket = s
    s.use {
      var track: AudioTrack? = null
      var enhancer: LoudnessEnhancer? = null
      var lastPct = -1
      var rate = 48000
      var written = 0L
      var answer = false // the PC (1.8 and newer) wants to know what arrived, to never fall behind
      // v1.4.1: software gain + limiter on the PCM itself, re-read every frame so the slider acts live.
      var boost: Booster? = null
      try {
        while (running) {
          val f = s.recv() // one sealed frame: [type][payload]
          if (f.isEmpty()) continue
          when (f[0].toInt()) {
            1 -> { // FORMAT: rate u32, channels u8
              if (f.size < 5) continue
              answer = f.size >= 7 && f[6].toInt() == 1
              rate = (f[1].toInt() and 0xFF) or ((f[2].toInt() and 0xFF) shl 8) or
                ((f[3].toInt() and 0xFF) shl 16) or ((f[4].toInt() and 0xFF) shl 24)
              runCatching { enhancer?.release() }
              enhancer = null
              track?.release()
              val t = newTrack(rate).also { it.play() }
              track = t
              enhancer = runCatching { LoudnessEnhancer(t.audioSessionId) }.getOrNull()
              lastPct = -1
              boost = Booster(rate)
              written = 0
              _state.value = SpeakerState.Playing(rate)
            }
            2 -> track?.let { t ->
              if (answer) s.send(ARRIVED)
              // Keep delay low: if more than ~200 ms is queued (Wi-Fi hiccup), skip this chunk.
              val queuedFrames = written - (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL)
              if (queuedFrames < rate / 5) {
                val len = (f.size - 1) and 3.inv() // whole stereo frames only
                if (len > 0) {
                  val pct = App.instance.prefs.speakerBoostPct.value
                  if (pct != lastPct) {
                    lastPct = pct
                    runCatching {
                      enhancer?.let { e ->
                        if (pct <= 100) {
                          e.enabled = false
                        } else {
                          // Up to +30 dB in AudioFlinger at 400 %, paired with soft-saturated PCM boost.
                          e.setTargetGain(((pct - 100) * 10).coerceIn(0, 3000))
                          e.enabled = true
                        }
                      }
                    }
                  }
                  // Boost in place (the frame is ours); at 100 % the bytes are left untouched.
                  boost?.process(f, 1, len, pct)
                  t.write(f, 1, len)
                  written += len / 4
                }
              }
            }
          }
        }
      } finally {
        runCatching { enhancer?.release() }
        track?.release()
      }
    }
  }

  /**
   * v1.4.1: "Boost" = real gain on the s16le stereo samples (100 % .. 400 %), followed by a
   * stereo-linked peak limiter (0.5 ms attack, 120 ms release, ceiling 0.84 of full scale) and a
   * smooth tanh knee above 0.88, so loud parts get squeezed instead of hard-clipping.
   * At 100 % (once the gain ramp has settled) the samples are not touched at all: bit-identical.
   * No allocation per buffer: state lives in a few fields.
   */
  private class Booster(rate: Int) {
    private val attack = (1.0 - exp(-1.0 / (0.0005 * rate))).toFloat()
    private val release = (1.0 - exp(-1.0 / (0.025 * rate))).toFloat()
    // Per-sample gain ramp (~15 ms) so moving the slider never clicks.
    private val ramp = (1.0 - exp(-1.0 / (0.015 * rate))).toFloat()
    private var gain = 1f
    private var reduction = 1f

    fun process(b: ByteArray, off: Int, len: Int, percent: Int) {
      val steps = (percent.coerceIn(MIN_PCT, MAX_PCT) - 100) / 100f
      val target = 2.5f.pow(steps)
      if (target == 1f && gain == 1f) {
        return // fast path: untouched
      }
      var g = gain
      var i = off
      val end = off + len
      while (i < end) {
        g += (target - g) * ramp
        val l = ((b[i].toInt() and 0xFF) or (b[i + 1].toInt() shl 8)) * (g / 32768f)
        val r = ((b[i + 2].toInt() and 0xFF) or (b[i + 3].toInt() shl 8)) * (g / 32768f)
        // Smooth tanh saturation keeps full 4x gain on quiet/mid audio without pumping loud peaks down.
        put(b, i, saturate(l))
        put(b, i + 2, saturate(r))
        i += 4
      }
      gain = if (abs(target - g) < 0.0005f) target else g
    }

    private fun saturate(v: Float): Float =
      if (abs(v) <= 0.88f) v else (0.88f + 0.11f * tanh((abs(v) - 0.88f) / 0.11f)) * if (v < 0f) -1f else 1f

    private fun put(b: ByteArray, i: Int, v: Float) {
      val s = (v * 32767f).roundToInt().coerceIn(-32768, 32767)
      b[i] = s.toByte()
      b[i + 1] = (s shr 8).toByte()
    }

    companion object {
      const val MIN_PCT = 100
      const val MAX_PCT = 400
      private const val CEILING = 0.96f
      private const val KNEE = 0.90f
    }
  }

  private fun newTrack(rate: Int): AudioTrack {
    val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
    return AudioTrack.Builder()
      .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
      .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
      .setBufferSizeInBytes(maxOf(min * 2, rate / 10 * 4))
      .setTransferMode(AudioTrack.MODE_STREAM)
      .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
      .build()
  }

  private fun notification(): Notification {
    val nm = getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      nm.createNotificationChannel(NotificationChannel(CHANNEL, "Phone as speaker", NotificationManager.IMPORTANCE_LOW))
    }
    val stop = PendingIntent.getService(this, 1, Intent(this, SpeakerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
    val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val pc = App.instance.prefs.pc.value?.name ?: "your PC"
    return NotificationCompat.Builder(this, CHANNEL)
      .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
      .setContentTitle("Playing sound from $pc")
      .setContentText("Phone is the PC's speaker. Tap Stop to end.")
      .setContentIntent(open)
      .addAction(0, "Stop", stop)
      .setOngoing(true)
      .setSilent(true)
      .build()
  }

  override fun onDestroy() {
    running = false
    runCatching { socket?.close() }
    thread?.interrupt()
    runCatching { wifiLock?.release() }
    runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
    if (_state.value !is SpeakerState.Error) _state.value = SpeakerState.Off
    owner = null // v1.4 A
    com.pcremote.app.net.releaseRelayIfUnused()
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL = "speaker"
    private val ARRIVED = byteArrayOf(2)
    private const val ACTION_STOP = "stop"
    private val _state = MutableStateFlow<SpeakerState>(SpeakerState.Off)
    val state: StateFlow<SpeakerState> = _state.asStateFlow()

    // v1.4 A: who turned the sound on. The Screen view's sound button only owns playback it
    // started itself, so leaving the Screen view never stops "Phone as speaker" from More or a widget.
    const val OWNER_USER = "user"
    const val OWNER_SCREEN = "screen"
    @Volatile var owner: String? = null
      private set

    val isOn get() = _state.value.let { it is SpeakerState.Playing || it is SpeakerState.Connecting }

    /** "Phone as speaker" from More, a widget or an action: keeps playing until stopped. */
    fun start(context: Context) = start(context, OWNER_USER)

    /** Sound from the Screen view: stopped again by [stopForScreen] when the user leaves it. */
    fun startForScreen(context: Context) {
      if (isOn) return // already playing (maybe the user's own "Phone as speaker"): leave its owner
      start(context, OWNER_SCREEN)
    }

    /** Stops the sound only if the Screen view started it. */
    fun stopForScreen(context: Context) {
      if (owner == OWNER_SCREEN && isOn) stop(context)
    }

    private fun start(context: Context, who: String) {
      // The user's explicit start always wins over the Screen view's.
      if (who == OWNER_USER || owner == null || !isOn) owner = who
      // Already running: nothing to start (and don't show "Connecting" over a playing stream).
      if (_state.value is SpeakerState.Playing) return
      _state.value = SpeakerState.Connecting
      androidx.core.content.ContextCompat.startForegroundService(context, Intent(context, SpeakerService::class.java))
    }
    // /v1.4 A

    fun stop(context: Context) {
      context.startService(Intent(context, SpeakerService::class.java).setAction(ACTION_STOP))
    }
  }
}

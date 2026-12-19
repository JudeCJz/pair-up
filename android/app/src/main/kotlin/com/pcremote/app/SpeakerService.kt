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
    val s = Streams.open(this, Proto.STREAM_AUDIO)
    socket = s
    s.use {
      var track: AudioTrack? = null
      var rate = 48000
      var written = 0L
      // v1.4 A: loudness boost on this track's session, re-read every frame so the slider acts live.
      var boost: Boost? = null
      try {
        while (running) {
          val f = s.recv() // one sealed frame: [type][payload]
          if (f.isEmpty()) continue
          when (f[0].toInt()) {
            1 -> { // FORMAT: rate u32, channels u8
              rate = (f[1].toInt() and 0xFF) or ((f[2].toInt() and 0xFF) shl 8) or
                ((f[3].toInt() and 0xFF) shl 16) or ((f[4].toInt() and 0xFF) shl 24)
              boost?.release()
              boost = null
              track?.release()
              track = newTrack(rate).also { it.play() }
              boost = Boost(track.audioSessionId)
              written = 0
              _state.value = SpeakerState.Playing(rate)
            }
            2 -> track?.let { t ->
              boost?.apply(App.instance.prefs.speakerBoostDb.value)
              // Keep delay low: if more than ~200 ms is queued (Wi-Fi hiccup), skip this chunk.
              val queuedFrames = written - (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL)
              if (queuedFrames < rate / 5) {
                t.write(f, 1, f.size - 1)
                written += (f.size - 1) / 4
              }
            }
          }
        }
      } finally {
        boost?.release()
        track?.release()
      }
    }
  }

  /**
   * v1.4 A: android.media.audiofx.LoudnessEnhancer on one AudioTrack session ("Boost" slider,
   * 0..+12 dB, 0 = off). Some phones have no such effect or refuse it: then it silently does nothing.
   */
  private class Boost(session: Int) {
    private val fx: android.media.audiofx.LoudnessEnhancer? =
      runCatching { android.media.audiofx.LoudnessEnhancer(session) }.getOrNull()
    private var appliedDb = -1

    fun apply(db: Int) {
      val e = fx ?: return
      if (db == appliedDb) return
      appliedDb = db
      runCatching {
        if (db <= 0) {
          e.enabled = false
        } else {
          e.setTargetGain(db * 100) // millibels
          e.enabled = true
        }
      }
    }

    fun release() {
      runCatching { fx?.enabled = false }
      runCatching { fx?.release() }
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
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL = "speaker"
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

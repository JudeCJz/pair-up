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
import com.pcremote.app.net.Streams.u32le
import java.io.DataInputStream
import java.net.Socket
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
  @Volatile private var socket: Socket? = null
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
      val din = DataInputStream(s.getInputStream().buffered(32 * 1024))
      var track: AudioTrack? = null
      var rate = 48000
      var written = 0L
      try {
        var buf = ByteArray(16 * 1024)
        while (running) {
          val type = din.readUnsignedByte()
          val len = din.u32le().toInt()
          if (len > buf.size) buf = ByteArray(len)
          din.readFully(buf, 0, len)
          when (type) {
            1 -> { // FORMAT
              rate = (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8) or
                ((buf[2].toInt() and 0xFF) shl 16) or ((buf[3].toInt() and 0xFF) shl 24)
              track?.release()
              track = newTrack(rate).also { it.play() }
              written = 0
              _state.value = SpeakerState.Playing(rate)
            }
            2 -> track?.let { t ->
              // Keep delay low: if more than ~200 ms is queued (Wi-Fi hiccup), skip this chunk.
              val queuedFrames = written - (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL)
              if (queuedFrames < rate / 5) {
                t.write(buf, 0, len)
                written += len / 4
              }
            }
          }
        }
      } finally {
        track?.release()
      }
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
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL = "speaker"
    private const val ACTION_STOP = "stop"
    private val _state = MutableStateFlow<SpeakerState>(SpeakerState.Off)
    val state: StateFlow<SpeakerState> = _state.asStateFlow()

    fun start(context: Context) {
      _state.value = SpeakerState.Connecting
      androidx.core.content.ContextCompat.startForegroundService(context, Intent(context, SpeakerService::class.java))
    }

    fun stop(context: Context) {
      context.startService(Intent(context, SpeakerService::class.java).setAction(ACTION_STOP))
    }
  }
}

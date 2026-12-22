package com.pcremote.app

import android.annotation.SuppressLint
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
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pcremote.app.net.Proto
import com.pcremote.app.net.SecureSocket
import com.pcremote.app.net.Streams
import com.pcremote.app.net.releaseRelayIfUnused
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface VoiceState {
  data object Off : VoiceState
  data object Connecting : VoiceState
  data object On : VoiceState
  data class Error(val message: String) : VoiceState
}

/**
 * The PC's microphone on the phone (listen) and the phone's voice on the PC's speakers (talk),
 * stream kinds 35 and 36: 16 kHz mono PCM. Each can be on by itself; both go on with the screen
 * off until they are stopped here or from the notification.
 */
class VoiceService : Service() {
  private var listen: Line? = null
  private var talk: Line? = null
  private var wifiLock: WifiManager.WifiLock? = null
  private var wakeLock: PowerManager.WakeLock? = null
  /** Until then the PC's microphone stays quiet here: it would only bring our own voice back. */
  @Volatile private var ownVoiceUntil = 0L

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      LISTEN -> if (listen == null) listen = Line(_listening, "listen") { playMicrophone(it) }
      TALK -> if (talk == null) talk = Line(_talking, "talk") { sendVoice(it) }
      LISTEN_OFF -> listen?.end().also { listen = null }
      TALK_OFF -> talk?.end().also { talk = null }
      STOP -> { listen?.end(); talk?.end(); listen = null; talk = null }
    }
    if (listen == null && talk == null) {
      stopSelf()
      return START_NOT_STICKY
    }
    val type = (if (listen != null) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0) or
      (if (talk != null && Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
    try {
      ServiceCompat.startForeground(this, NOTIF_ID, notification(), if (Build.VERSION.SDK_INT >= 29) type else 0)
    } catch (e: Exception) { // no microphone permission any more, or started from the background
      talk?.end(); talk = null
      _talking.value = VoiceState.Error("Android didn't allow the microphone. Open the app and try again.")
      if (listen == null) { stopSelf(); return START_NOT_STICKY }
    }
    if (wakeLock == null) {
      @Suppress("DEPRECATION")
      wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createWifiLock(if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pcremote:voice")
        .apply { acquire() }
      wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pcremote:voice").apply { acquire(12 * 60 * 60 * 1000L) }
    }
    listen?.begin()
    talk?.begin()
    return START_NOT_STICKY
  }

  /** One direction: connects, runs [work], and reconnects after drops until it is ended. */
  private inner class Line(val state: MutableStateFlow<VoiceState>, name: String, val work: (Line) -> Unit) {
    @Volatile var alive = true
    @Volatile var socket: SecureSocket? = null
    private val thread = Thread(::loop, "pcremote-$name")

    fun begin() { if (thread.state == Thread.State.NEW) thread.start() }

    fun end() {
      alive = false
      state.value = VoiceState.Off
      val s = socket
      Thread({ runCatching { s?.close() } }, "pcremote-voice-close").start()
      thread.interrupt()
    }

    private fun loop() {
      var goodAt = SystemClock.elapsedRealtime()
      while (alive) {
        state.value = VoiceState.Connecting
        try {
          work(this)
        } catch (e: Exception) {
          if (!alive) return
          if (state.value == VoiceState.On) goodAt = SystemClock.elapsedRealtime()
          val final = when (e) {
            is Streams.NotPaired -> "Pair with a PC first."
            is Streams.PcTooOld -> "Update PC Remote on the PC to use this."
            is Streams.PcError -> e.message
            else -> if (SystemClock.elapsedRealtime() - goodAt > 60_000) "Lost the PC. Check it's on and PC Remote is running." else null
          }
          if (final != null) {
            alive = false
            state.value = VoiceState.Error(final)
            ContextCompat.getMainExecutor(this@VoiceService).execute { gone(this) }
            return
          }
          state.value = VoiceState.Connecting
          com.pcremote.app.net.RelayClient.dropIfSilent(8_000)
          runCatching { Thread.sleep(1000) }
        } finally {
          runCatching { socket?.close() }
        }
      }
    }

    fun open(kind: Int): Pair<SecureSocket, ByteArray> {
      val s = Streams.openAnywhere(this@VoiceService, kind)
      socket = s
      if (!alive) throw IOException("ended")
      s.setReadTimeout(10_000)
      val h = try { s.recv() } catch (_: EOFException) { throw Streams.PcTooOld() }
      if (h.size == 1 && h[0] == OFF) throw Streams.PcError(TURNED_OFF)
      if (h.isEmpty() || h[0].toInt() != 0) throw Streams.PcError(String(h, 1, (h.size - 1).coerceAtLeast(0)).ifBlank { "The PC couldn't start it" })
      return s to h
    }
  }

  /** A direction gave up by itself. */
  private fun gone(l: Line) {
    if (listen === l) listen = null
    if (talk === l) talk = null
    if (listen == null && talk == null) stopSelf()
    else getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification())
  }

  private fun playMicrophone(l: Line) {
    val (s, _) = l.open(Proto.STREAM_MIC)
    val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val track = AudioTrack.Builder()
      .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
      .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
      .setBufferSizeInBytes(maxOf(min * 2, RATE / 5 * 2))
      .setTransferMode(AudioTrack.MODE_STREAM)
      .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
      .build()
    try {
      track.play()
      l.state.value = VoiceState.On
      var written = 0L
      while (l.alive) {
        val f = s.recv()
        if (f.size == 1 && f[0] == OFF) throw Streams.PcError(TURNED_OFF)
        if (f.isEmpty() || f[0].toInt() != 2) continue
        s.send(ARRIVED) // the PC leaves sound out when these come late
        val n = (f.size - 1) and 1.inv()
        if (n <= 0) continue
        _level.value = level(f, 1, n)
        // More than a quarter second waiting (a hiccup on the way): skip, to stay live.
        val queued = written - (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL)
        if (queued > RATE / 4) continue
        amplify(f, n, if (SystemClock.elapsedRealtime() < ownVoiceUntil) 0f else App.instance.prefs.micGain.value)
        track.write(f, 1, n)
        written += n / 2
      }
    } finally {
      _level.value = 0f
      track.release()
    }
  }

  private fun amplify(f: ByteArray, n: Int, gain: Float) {
    if (gain == 1f) return
    val bb = ByteBuffer.wrap(f, 1, n).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 1 until 1 + n step 2) bb.putShort(i, (bb.getShort(i) * gain).toInt().coerceIn(-32768, 32767).toShort())
  }

  /** 0..1, the loudest moment. */
  private fun level(b: ByteArray, off: Int, n: Int): Float {
    var m = 0
    for (i in off until off + n - 1 step 2) m = maxOf(m, abs((b[i].toInt() and 0xFF) or (b[i + 1].toInt() shl 8)))
    return m / 32768f
  }

  @SuppressLint("MissingPermission") // asked for by the screen before it starts this
  private fun sendVoice(l: Line) {
    val (s, _) = l.open(Proto.STREAM_SPEAK)
    val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    // This source takes out what the phone itself plays (the PC's microphone, if listening).
    val rec = try {
      AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE / 5))
    } catch (e: SecurityException) {
      throw Streams.PcError("Allow the microphone for PC Remote first.")
    }
    try {
      if (rec.state != AudioRecord.STATE_INITIALIZED) throw Streams.PcError("The phone's microphone is in use by another app.")
      rec.startRecording()
      l.state.value = VoiceState.On
      val buf = ByteArray(1 + FRAME)
      buf[0] = 2
      while (l.alive) {
        var n = 0
        while (n < FRAME) {
          val r = rec.read(buf, 1 + n, FRAME - n)
          if (r <= 0) throw Streams.PcError("The phone's microphone stopped.")
          n += r
        }
        val v = level(buf, 1, FRAME)
        _voice.value = v
        if (v > 0.04f) ownVoiceUntil = SystemClock.elapsedRealtime() + 700
        s.send(buf)
      }
    } finally {
      _voice.value = 0f
      runCatching { rec.stop() }
      rec.release()
    }
  }

  private fun notification(): Notification {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel(CHANNEL, "Microphone and voice", NotificationManager.IMPORTANCE_LOW))
    }
    val stop = PendingIntent.getService(this, 7, Intent(this, VoiceService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
    val open = PendingIntent.getActivity(this, 8, Intent(this, MainActivity::class.java).putExtra("open", "voice"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val pc = App.instance.prefs.pc.value?.name ?: "your PC"
    return NotificationCompat.Builder(this, CHANNEL)
      .setSmallIcon(android.R.drawable.ic_btn_speak_now)
      .setContentTitle(
        when {
          listen != null && talk != null -> "Listening and speaking on $pc"
          talk != null -> "Speaking on $pc"
          else -> "Listening to $pc"
        },
      )
      .setContentText("Tap Stop to end it.")
      .setContentIntent(open)
      .addAction(0, "Stop", stop)
      .setOngoing(true)
      .setSilent(true)
      .build()
  }

  override fun onDestroy() {
    listen?.end()
    talk?.end()
    listen = null
    talk = null
    runCatching { wifiLock?.release() }
    runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
    releaseRelayIfUnused()
    super.onDestroy()
  }

  companion object {
    const val RATE = 16_000
    /** 20 ms. */
    private const val FRAME = RATE / 50 * 2
    private const val OFF = 0xFF.toByte()
    private val ARRIVED = byteArrayOf(2)
    private const val TURNED_OFF = "Turned off on the PC: tray menu, Settings, \"Allow microphone and speaking\"."
    private const val CHANNEL = "voice"
    private const val NOTIF_ID = 47804
    private const val LISTEN = "listen"
    private const val LISTEN_OFF = "listen_off"
    private const val TALK = "talk"
    private const val TALK_OFF = "talk_off"
    private const val STOP = "stop"

    private val _listening = MutableStateFlow<VoiceState>(VoiceState.Off)
    val listening: StateFlow<VoiceState> = _listening.asStateFlow()
    private val _talking = MutableStateFlow<VoiceState>(VoiceState.Off)
    val talking: StateFlow<VoiceState> = _talking.asStateFlow()
    /** How loud the PC's microphone / the phone's voice is, 0..1. */
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()
    private val _voice = MutableStateFlow(0f)
    val voice: StateFlow<Float> = _voice.asStateFlow()

    private fun on(s: VoiceState) = s == VoiceState.On || s == VoiceState.Connecting
    val isOn get() = on(_listening.value) || on(_talking.value)

    fun setListening(context: Context, on: Boolean) = send(context, if (on) LISTEN else LISTEN_OFF, on, _listening)
    /** Needs RECORD_AUDIO. */
    fun setTalking(context: Context, on: Boolean) = send(context, if (on) TALK else TALK_OFF, on, _talking)

    private fun send(context: Context, action: String, on: Boolean, state: MutableStateFlow<VoiceState>) {
      val i = Intent(context, VoiceService::class.java).setAction(action)
      if (on) {
        state.value = VoiceState.Connecting
        runCatching { ContextCompat.startForegroundService(context, i) }
          .onFailure { state.value = VoiceState.Error("Android didn't allow it. Try again.") }
      } else {
        state.value = VoiceState.Off
        runCatching { context.startService(i) }
      }
    }
  }
}

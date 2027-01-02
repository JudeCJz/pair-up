package com.pairup.app.data

import android.app.NotificationManager
import android.app.WallpaperManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import com.pairup.app.elevated.ElevatedClient
import kotlin.math.roundToInt

/**
 * Handles PC -> phone control commands (Proto.PHONE_CMD = 0x63) and builds the live
 * telemetry snapshot (Proto.PHONE_INFO = 0x62) sent back to the PC Home screen.
 */
object PhoneControls {
  const val CMD_DND = 1
  const val CMD_TORCH = 2
  const val CMD_RINGER = 3
  const val CMD_VOL_MEDIA = 4
  const val CMD_VOL_RING = 5
  const val CMD_VOL_NOTIF = 6
  const val CMD_VOL_ALARM = 7
  const val CMD_BRIGHTNESS = 8
  const val CMD_AUTO_BRIGHT = 9
  const val CMD_FIND_PHONE = 10
  const val CMD_WIFI = 11
  const val CMD_BT = 12
  const val CMD_LOCATION = 13
  const val CMD_HOTSPOT = 14
  const val CMD_MEDIA_PLAY_PAUSE = 15
  const val CMD_MEDIA_NEXT = 16
  const val CMD_MEDIA_PREV = 17
  const val CMD_SPEAKER = 18
  const val CMD_WEBCAM = 19

  @Volatile private var torchOn = false
  @Volatile private var lastRing: Ringtone? = null
  @Volatile private var savedAlarmVol: Int = -1
  private val main = Handler(Looper.getMainLooper())
  private var stopFindTask: Runnable? = null
  private var pushTask: Runnable? = null
  private var receiver: BroadcastReceiver? = null
  private var observer: ContentObserver? = null
  @Volatile private var watching = false

  /** Watches phone volume, ringer, DND, Wi-Fi, BT, Location, power & brightness for instant PC sync. */
  fun startWatching(context: Context, onChanged: () -> Unit) {
    if (watching) return
    val app = context.applicationContext
    watching = true
    val trigger = Runnable {
      pushTask?.let { main.removeCallbacks(it) }
      val task = Runnable { onChanged() }
      pushTask = task
      main.postDelayed(task, 250L)
    }
    val br = object : BroadcastReceiver() {
      override fun onReceive(c: Context?, i: Intent?) {
        trigger.run()
      }
    }
    val filter = IntentFilter().apply {
      addAction("android.media.VOLUME_CHANGED_ACTION")
      addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
      addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
      addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
      addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
      addAction(LocationManager.MODE_CHANGED_ACTION)
      addAction(Intent.ACTION_POWER_CONNECTED)
      addAction(Intent.ACTION_POWER_DISCONNECTED)
    }
    runCatching {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        app.registerReceiver(br, filter, Context.RECEIVER_NOT_EXPORTED)
      } else {
        app.registerReceiver(br, filter)
      }
      receiver = br
    }
    val obs = object : ContentObserver(main) {
      override fun onChange(selfChange: Boolean) {
        trigger.run()
      }
    }
    runCatching {
      app.contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, obs)
      app.contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE), false, obs)
      app.contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.LOCATION_MODE), false, obs)
      observer = obs
    }
  }

  fun stopWatching(context: Context) {
    if (!watching) return
    watching = false
    val app = context.applicationContext
    pushTask?.let { main.removeCallbacks(it) }
    pushTask = null
    receiver?.let { runCatching { app.unregisterReceiver(it) } }
    receiver = null
    observer?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
    observer = null
  }

  /** Builds the compact PHONE_INFO payload matching desktop/src/proto.rs PhoneInfo::parse. */
  fun snapshot(context: Context, route: Int = 0, rttMs: Int = 0): ByteArray {
    val app = context.applicationContext
    val batIntent = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    val battery = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else 255
    val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

    val nm = app.getSystemService(NotificationManager::class.java)
    val dnd = runCatching {
      val f = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
      f != NotificationManager.INTERRUPTION_FILTER_ALL
    }.getOrDefault(false)

    val autoBright = runCatching {
      Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) ==
        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }.getOrDefault(false)

    val elev = ElevatedClient.refresh(app, force = false)
    val wifi = if (elev.running) elev.wifi else runCatching {
      app.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
    }.getOrDefault(false)

    val bt = if (elev.running) elev.bt else runCatching {
      app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    }.getOrDefault(false)

    var flags = 0
    if (charging) flags = flags or 1
    if (dnd) flags = flags or 2
    if (torchOn) flags = flags or 4
    if (autoBright) flags = flags or 8
    if (wifi) flags = flags or 16
    if (bt) flags = flags or 32
    if (elev.running && elev.location) flags = flags or 64
    if (elev.running && elev.hotspot) flags = flags or 128

    val am = app.getSystemService(AudioManager::class.java)
    val ringer = when (am?.ringerMode) {
      AudioManager.RINGER_MODE_VIBRATE -> 1
      AudioManager.RINGER_MODE_SILENT -> 2
      else -> 0
    }
    fun pct(stream: Int): Int {
      am ?: return 0
      val max = runCatching { am.getStreamMaxVolume(stream) }.getOrDefault(1).coerceAtLeast(1)
      val cur = runCatching { am.getStreamVolume(stream) }.getOrDefault(0)
      return ((cur * 100f) / max).roundToInt().coerceIn(0, 100)
    }

    val rawBright = runCatching {
      Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
    }.getOrDefault(128)
    val brightPct = ((rawBright * 100f) / 255f).roundToInt().coerceIn(0, 100)

    val modelBytes = trimUtf8(Build.MODEL.orEmpty().trim(), 48)

    val chargeMin = if (charging && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      runCatching {
        val ms = app.getSystemService(BatteryManager::class.java)?.computeChargeTimeRemaining() ?: -1L
        if (ms > 0L) (ms / 60_000L).toInt().coerceIn(1, 600) else 0
      }.getOrDefault(0)
    } else {
      0
    }

    var wp1 = 0
    var wp2 = 0
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      runCatching {
        val colors = app.getSystemService(WallpaperManager::class.java)?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
        if (colors != null) {
          wp1 = colors.primaryColor.toArgb() and 0xFFFFFF
          wp2 = (colors.secondaryColor ?: colors.primaryColor).toArgb() and 0xFFFFFF
        }
      }
    }

    val osBytes = trimUtf8(Build.VERSION.RELEASE.orEmpty().trim(), 16)

    val out = ByteArray(10 + modelBytes.size + 12 + osBytes.size)
    out[0] = battery.toByte()
    out[1] = flags.toByte()
    out[2] = ringer.toByte()
    out[3] = pct(AudioManager.STREAM_MUSIC).toByte()
    out[4] = pct(AudioManager.STREAM_RING).toByte()
    out[5] = pct(AudioManager.STREAM_NOTIFICATION).toByte()
    out[6] = pct(AudioManager.STREAM_ALARM).toByte()
    out[7] = brightPct.toByte()
    out[8] = modelBytes.size.toByte()
    System.arraycopy(modelBytes, 0, out, 9, modelBytes.size)
    var pos = 9 + modelBytes.size
    out[pos++] = if (elev.running) 1 else 0
    out[pos++] = (chargeMin and 0xFF).toByte()
    out[pos++] = ((chargeMin shr 8) and 0xFF).toByte()
    out[pos++] = route.coerceIn(0, 2).toByte()
    val rtt = rttMs.coerceIn(0, 65535)
    out[pos++] = (rtt and 0xFF).toByte()
    out[pos++] = ((rtt shr 8) and 0xFF).toByte()
    out[pos++] = ((wp1 shr 16) and 0xFF).toByte()
    out[pos++] = ((wp1 shr 8) and 0xFF).toByte()
    out[pos++] = (wp1 and 0xFF).toByte()
    out[pos++] = ((wp2 shr 16) and 0xFF).toByte()
    out[pos++] = ((wp2 shr 8) and 0xFF).toByte()
    out[pos++] = (wp2 and 0xFF).toByte()
    out[pos++] = osBytes.size.toByte()
    System.arraycopy(osBytes, 0, out, pos, osBytes.size)
    return out
  }

  /** Applies one command from the PC off the input thread. Always safe on missing permissions. */
  fun handle(context: Context, cmd: Int, value: Int) {
    val app = context.applicationContext
    val am = app.getSystemService(AudioManager::class.java)
    when (cmd) {
      CMD_DND -> runCatching {
        val nm = app.getSystemService(NotificationManager::class.java)
        if (nm != null && nm.isNotificationPolicyAccessGranted) {
          nm.setInterruptionFilter(
            if (value != 0) NotificationManager.INTERRUPTION_FILTER_PRIORITY
            else NotificationManager.INTERRUPTION_FILTER_ALL,
          )
        } else {
          ElevatedClient.setDnd(app, value != 0)
        }
      }
      CMD_TORCH -> runCatching {
        val cm = app.getSystemService(CameraManager::class.java) ?: return
        val id = cm.cameraIdList.firstOrNull {
          cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return
        val on = value != 0
        cm.setTorchMode(id, on)
        torchOn = on
      }
      CMD_RINGER -> runCatching {
        am ?: return
        val mode = when (value) {
          1 -> AudioManager.RINGER_MODE_VIBRATE
          2 -> AudioManager.RINGER_MODE_SILENT
          else -> AudioManager.RINGER_MODE_NORMAL
        }
        am.ringerMode = mode
      }
      CMD_VOL_MEDIA -> setStreamPct(app, am, AudioManager.STREAM_MUSIC, value)
      CMD_VOL_RING -> setStreamPct(app, am, AudioManager.STREAM_RING, value)
      CMD_VOL_NOTIF -> setStreamPct(app, am, AudioManager.STREAM_NOTIFICATION, value)
      CMD_VOL_ALARM -> setStreamPct(app, am, AudioManager.STREAM_ALARM, value)
      CMD_BRIGHTNESS -> runCatching {
        val v = ((value.coerceIn(0, 100) * 255f) / 100f).roundToInt().coerceIn(1, 255)
        if (Settings.System.canWrite(app)) {
          Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
          Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, v)
        } else {
          ElevatedClient.setBrightness(app, v)
        }
      }
      CMD_AUTO_BRIGHT -> runCatching {
        if (Settings.System.canWrite(app)) {
          val mode = if (value != 0) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
          Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
        } else {
          ElevatedClient.setAutoBrightness(app, value != 0)
        }
      }
      CMD_FIND_PHONE -> if (value != 0) startFind(app) else stopFind(app)
      CMD_WIFI -> ElevatedClient.setWifi(app, value != 0)
      CMD_BT -> ElevatedClient.setBluetooth(app, value != 0)
      CMD_LOCATION -> ElevatedClient.setLocation(app, value != 0)
      CMD_HOTSPOT -> ElevatedClient.setHotspot(app, value != 0)
      CMD_MEDIA_PLAY_PAUSE, CMD_MEDIA_NEXT, CMD_MEDIA_PREV -> PhoneMedia.control(app, cmd)
    }
  }

  private fun setStreamPct(app: Context, am: AudioManager?, stream: Int, pct: Int) {
    am ?: return
    val max = runCatching { am.getStreamMaxVolume(stream) }.getOrDefault(1).coerceAtLeast(1)
    val target = ((pct.coerceIn(0, 100) * max) / 100f).roundToInt().coerceIn(0, max)
    val ok = runCatching {
      am.setStreamVolume(stream, target, 0)
      true
    }.getOrDefault(false)
    if (!ok) {
      ElevatedClient.setVolumeIndex(app, stream, target)
    }
  }

  private fun trimUtf8(text: String, maxBytes: Int): ByteArray {
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return bytes
    var end = maxBytes
    while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
    return bytes.copyOf(end)
  }

  private fun startFind(app: Context) = synchronized(this) {
    stopFind(app)
    runCatching {
      val am = app.getSystemService(AudioManager::class.java)
      if (am != null && savedAlarmVol < 0) {
        savedAlarmVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
      }
      val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
      lastRing = RingtoneManager.getRingtone(app, uri)?.also { it.play() }
      val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        app.getSystemService(VibratorManager::class.java)?.defaultVibrator
      } else {
        @Suppress("DEPRECATION")
        app.getSystemService(Vibrator::class.java)
      }
      vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 500, 350), 0))
      val stop = Runnable { stopFind(app) }
      stopFindTask = stop
      main.postDelayed(stop, 30_000L)
    }
  }

  private fun stopFind(app: Context) = synchronized(this) {
    stopFindTask?.let { main.removeCallbacks(it) }
    stopFindTask = null
    runCatching { lastRing?.stop() }
    lastRing = null
    runCatching {
      val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        app.getSystemService(VibratorManager::class.java)?.defaultVibrator
      } else {
        @Suppress("DEPRECATION")
        app.getSystemService(Vibrator::class.java)
      }
      vib?.cancel()
    }
    if (savedAlarmVol >= 0) {
      runCatching {
        val am = app.getSystemService(AudioManager::class.java)
        am?.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVol, 0)
      }
      savedAlarmVol = -1
    }
  }
}

package com.pcremote.app.net

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * v1.4.26: turns a PC game's gamepad rumble (RUMBLE packet, large + small motor 0..255) into phone
 * vibration. Each burst lasts at most [MAX_MS]; the PC repeats non-zero rumble every 1.5 s, so the
 * phone keeps buzzing while the game does and can never stay stuck on after the link drops.
 */
object Rumble {
  private const val MAX_MS = 2000L
  @Volatile private var lastLevel = 0
  @Volatile private var lastAt = 0L

  fun play(context: Context, large: Int, small: Int) {
    if (!com.pcremote.app.App.instance.prefs.settings.value.gameRumble) return
    val vib = vibrator(context) ?: return
    // The big motor is the heavy rumble; the small one is a light buzz, so it counts for less.
    val level = maxOf(large, small * 2 / 3).coerceIn(0, 255)
    val now = SystemClock.uptimeMillis()
    if (level == lastLevel && level != 0 && now - lastAt < 500) return // a repeat while still buzzing
    lastLevel = level
    lastAt = now
    if (level < 8) {
      vib.cancel()
      return
    }
    val effect = if (vib.hasAmplitudeControl()) {
      VibrationEffect.createOneShot(MAX_MS, level.coerceIn(1, 255))
    } else {
      // No strength control: short pulses, denser for stronger rumble.
      val on = 40L + level / 4
      val off = (300L - level).coerceAtLeast(40L)
      val n = (MAX_MS / (on + off)).toInt().coerceAtLeast(1)
      VibrationEffect.createWaveform(LongArray(n * 2) { if (it % 2 == 0) off else on }.also { it[0] = 0 }, -1)
    }
    runCatching { vib.vibrate(effect) }
  }

  private fun vibrator(context: Context): Vibrator? =
    if (Build.VERSION.SDK_INT >= 31) {
      context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
      @Suppress("DEPRECATION")
      context.getSystemService(Vibrator::class.java)
    }?.takeIf { it.hasVibrator() }
}

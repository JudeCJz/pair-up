package com.pcremote.app.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import com.pcremote.app.R
import kotlin.random.Random

/** Pitched/toned variants of the single `gtag_click.mp3` sound effect. */
enum class ClickTone(val rate: Float, val volume: Float, val jitter: Float) {
  TAP(1.00f, 0.78f, 0.03f),
  KEY(1.18f, 0.65f, 0.05f),
  MOD(0.90f, 0.75f, 0.02f),
  TAB(1.08f, 0.82f, 0.02f),
  ACTION(0.84f, 0.92f, 0.02f),
  SOFT(1.26f, 0.55f, 0.03f),
}

object ClickSound {
  private var pool: SoundPool? = null
  private var soundId: Int = 0
  @Volatile private var loaded: Boolean = false
  @Volatile private var explicitInTouch: Boolean = false
  @Volatile private var lastPlayMs: Long = 0L

  fun init(context: Context) {
    if (pool != null) return
    val attrs = AudioAttributes.Builder()
      .setUsage(AudioAttributes.USAGE_GAME)
      .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
      .build()
    val sp = SoundPool.Builder()
      .setMaxStreams(8)
      .setAudioAttributes(attrs)
      .build()
    sp.setOnLoadCompleteListener { _, sampleId, status ->
      if (status == 0 && sampleId == soundId) {
        loaded = true
        sp.play(sampleId, 0f, 0f, 0, 0, 1f)
      }
    }
    soundId = sp.load(context.applicationContext, R.raw.gtag_click, 1)
    pool = sp
  }

  /** Called on ACTION_DOWN by MainActivity so each gesture can deduplicate fallback taps. */
  fun beginTouch() {
    explicitInTouch = false
  }

  fun play(tone: ClickTone = ClickTone.TAP, fromFallback: Boolean = false) {
    val sp = pool ?: return
    if (!loaded || soundId == 0) return
    val now = SystemClock.uptimeMillis()
    if (fromFallback) {
      if (explicitInTouch || now - lastPlayMs < 70L) return
    } else {
      explicitInTouch = true
    }
    lastPlayMs = now
    val delta = if (tone.jitter > 0f) (Random.nextFloat() * 2f - 1f) * tone.jitter else 0f
    val rate = (tone.rate + delta).coerceIn(0.5f, 2.0f)
    val vol = (tone.volume * 0.30f).coerceIn(0f, 1f)
    sp.play(soundId, vol, vol, 1, 0, rate)
  }
}

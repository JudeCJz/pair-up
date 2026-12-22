package com.pcremote.app.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.pcremote.app.R
import kotlin.math.hypot
import kotlin.random.Random

/** Pitched/toned variants of the single `click.wav` sound effect. */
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
    soundId = sp.load(context.applicationContext, R.raw.click, 1)
    pool = sp
  }

  // One click per touch, as early as possible: when the finger lands on something that can be
  // pressed. Buttons that play their own tone on release would only repeat it, so they stay quiet.
  private val main = Handler(Looper.getMainLooper())
  private var clicked = false
  private var downX = 0f
  private var downY = 0f
  private var downAt = 0L
  private val waiting = Runnable { emit(ClickTone.TAP) }

  /** MainActivity hands every touch over: before ([beforeViews]) and after the views got it. */
  fun touch(root: View, ev: MotionEvent, beforeViews: Boolean) {
    when (ev.actionMasked) {
      MotionEvent.ACTION_DOWN -> if (beforeViews) {
        clicked = false
        main.removeCallbacks(waiting)
        downX = ev.x; downY = ev.y; downAt = ev.eventTime
      } else if (!clicked) when (pressable(root, ev.rawX, ev.rawY)) {
        Hit.BUTTON -> emit(ClickTone.TAP)
        // The finger may be starting to scroll: wait just long enough to tell.
        Hit.IN_LIST -> main.postDelayed(waiting, SCROLL_WAIT_MS)
        Hit.NOTHING -> {}
      }
      MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN ->
        if (beforeViews && main.hasCallbacks(waiting) && moved(root, ev)) main.removeCallbacks(waiting)
      MotionEvent.ACTION_CANCEL -> main.removeCallbacks(waiting)
      MotionEvent.ACTION_UP -> if (!beforeViews) {
        main.removeCallbacks(waiting)
        // A tap quicker than the wait, or on something without a press of its own.
        if (!clicked && ev.eventTime - downAt < 280L && !moved(root, ev)) emit(ClickTone.TAP)
      }
    }
  }

  private fun moved(root: View, ev: MotionEvent) =
    hypot(ev.x - downX, ev.y - downY) > ViewConfiguration.get(root.context).scaledTouchSlop

  /** A tone on a finished press or an event. Quiet when this touch already clicked. */
  fun play(tone: ClickTone = ClickTone.TAP) {
    if (!clicked) emit(tone)
  }

  /** A key or pad button going down: always heard, also with other fingers held. */
  fun press(tone: ClickTone) = emit(tone)

  private fun emit(tone: ClickTone) {
    val sp = pool ?: return
    if (!loaded || soundId == 0) return
    clicked = true
    main.removeCallbacks(waiting)
    val delta = if (tone.jitter > 0f) (Random.nextFloat() * 2f - 1f) * tone.jitter else 0f
    val rate = (tone.rate + delta).coerceIn(0.5f, 2.0f)
    val vol = (tone.volume * 0.30f).coerceIn(0f, 1f)
    sp.play(soundId, vol, vol, 1, 0, rate)
  }

  private const val SCROLL_WAIT_MS = 45L

  private enum class Hit { NOTHING, BUTTON, IN_LIST }

  /** What is under the finger, from the same tree TalkBack uses. */
  private fun pressable(root: View, rawX: Float, rawY: Float): Hit {
    val compose = findCompose(root) ?: return Hit.NOTHING
    val at = IntArray(2).also { compose.getLocationOnScreen(it) }
    val p = Offset(rawX - at[0], rawY - at[1])
    var hit = Hit.NOTHING
    fun walk(n: SemanticsNode, inList: Boolean) {
      if (!n.boundsInRoot.contains(p)) return
      val c = n.config
      val scrolls = inList || c.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { it.maxValue() > 0f } == true
      if (c.getOrNull(SemanticsActions.OnClick) != null && c.getOrNull(SemanticsProperties.Disabled) == null) {
        hit = if (scrolls) Hit.IN_LIST else Hit.BUTTON
      }
      n.children.forEach { walk(it, scrolls) }
    }
    runCatching { (compose as RootForTest).semanticsOwner.unmergedRootSemanticsNode.let { walk(it, false) } }
    return hit
  }

  private fun findCompose(v: View): View? {
    if (v is RootForTest) return v
    if (v is ViewGroup) for (i in 0 until v.childCount) findCompose(v.getChildAt(i))?.let { return it }
    return null
  }
}

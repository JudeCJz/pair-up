package com.pairup.app.ui.screens

import com.pairup.app.data.Vk
import androidx.compose.runtime.rememberCoroutineScope
import android.os.SystemClock
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.pairup.app.net.Mouse
import androidx.compose.material3.Surface
import com.pairup.app.ui.HoldButton
import com.pairup.app.ui.Jn
import com.pairup.app.ui.AirMotion
import com.pairup.app.ui.Note
import com.pairup.app.ui.Ui
import com.pairup.app.ui.app
import com.pairup.app.ui.neuPressed
import com.pairup.app.ui.neuRaised
import com.pairup.app.ui.neuSurface
import com.pairup.app.ui.rememberHaptic
import com.pairup.app.ui.settings
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged

/** [aiming]: the pad is held, so moving the phone moves the pointer. */
internal class AirMouseState {
  @Volatile var aiming: Boolean = false
}

/** Shared state so AppRoot hides the bottom TabBar while Touchpad's portrait keyboard is open. */
internal object TouchpadNav {
  var keyboardOpen by mutableStateOf(false)
}

@Composable
fun TouchpadScreen() {
  val context = LocalContext.current
  val hasGyro = remember(context) {
    context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
  }
  var airMouse by rememberSaveable { mutableStateOf(false) }
  var showKeyboard by rememberSaveable { mutableStateOf(false) }
  androidx.compose.runtime.LaunchedEffect(showKeyboard) { TouchpadNav.keyboardOpen = showKeyboard }
  androidx.compose.runtime.DisposableEffect(Unit) { onDispose { TouchpadNav.keyboardOpen = false } }
  androidx.activity.compose.BackHandler(enabled = showKeyboard) { showKeyboard = false }
  val airMouseOn = airMouse && hasGyro
  val airMouseState = remember { AirMouseState() }

  AirMouseSensor(enabled = airMouseOn, state = airMouseState)

  Column(Modifier.fillMaxSize().padding(Ui.ScreenPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      Pad(Modifier.weight(1f).fillMaxHeight(), airMouseOn = airMouseOn, airMouseState = airMouseState)
      // Side strip: scroll wheel on top, air-cursor toggle, then keyboard toggle.
      Column(Modifier.width(52.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScrollStrip(Modifier.fillMaxWidth().weight(1f))
        if (hasGyro) {
          val cs = MaterialTheme.colorScheme
          Surface(
            onClick = {
              com.pairup.app.ui.ClickSound.play(com.pairup.app.ui.ClickTone.SOFT)
              airMouse = !airMouse
              if (airMouse) {
                android.widget.Toast.makeText(
                  context,
                  "Hold touchpad while moving phone in the air",
                  android.widget.Toast.LENGTH_SHORT,
                ).show()
              }
            },
            shape = RoundedCornerShape(Ui.KeyRadius),
            color = Color.Transparent,
            modifier = Modifier
              .fillMaxWidth()
              .height(54.dp)
              .neuSurface(pressed = airMouseOn, cornerRadius = Ui.KeyRadius, color = Jn.Card, pressedColor = cs.primary),
          ) {
            Column(
              Modifier.fillMaxSize().padding(horizontal = 2.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
            ) {
              Icon(
                Icons.Filled.ScreenRotation,
                if (airMouseOn) "Air cursor on" else "Air cursor off",
                tint = if (airMouseOn) cs.onPrimary else cs.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
              )
              Text(
                "Air",
                fontSize = 10.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.Medium,
                color = if (airMouseOn) cs.onPrimary else cs.onSurfaceVariant,
                maxLines = 1,
              )
            }
          }
        }
        run {
          val cs = MaterialTheme.colorScheme
          Surface(
            onClick = {
              com.pairup.app.ui.ClickSound.play(com.pairup.app.ui.ClickTone.SOFT)
              showKeyboard = !showKeyboard
            },
            shape = RoundedCornerShape(Ui.KeyRadius),
            color = Color.Transparent,
            modifier = Modifier
              .fillMaxWidth()
              .height(54.dp)
              .neuSurface(pressed = showKeyboard, cornerRadius = Ui.KeyRadius, color = Jn.Card, pressedColor = cs.primary),
          ) {
            Column(
              Modifier.fillMaxSize().padding(horizontal = 2.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
            ) {
              Icon(
                Icons.Filled.Keyboard,
                if (showKeyboard) "Hide keyboard" else "Show keyboard",
                tint = if (showKeyboard) cs.onPrimary else cs.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
              )
              Text(
                "Keys",
                fontSize = 10.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.Medium,
                color = if (showKeyboard) cs.onPrimary else cs.onSurfaceVariant,
                maxLines = 1,
              )
            }
          }
        }
      }
    }
    AnimatedContent(
      targetState = showKeyboard,
      transitionSpec = {
        val curve = tween<androidx.compose.ui.unit.IntSize>(240, easing = FastOutSlowInEasing)
        val slide = tween<androidx.compose.ui.unit.IntOffset>(240, easing = FastOutSlowInEasing)
        if (targetState) {
          (slideInVertically(slide) { it / 2 } + fadeIn(tween(200)))
            .togetherWith(fadeOut(tween(130)))
        } else {
          fadeIn(tween(200, delayMillis = 40))
            .togetherWith(slideOutVertically(slide) { it / 2 } + fadeOut(tween(150)))
        }.using(SizeTransform(clip = true, sizeAnimationSpec = { _, _ -> curve }))
      },
      label = "touchpadKeyboard",
    ) { kbOpen ->
      if (kbOpen) {
        PortraitKeyboard(onRotate = {
          AppNav.go = Go.Page("keyboard")
        })
      } else {
        MouseButtons()
      }
    }
  }
}

@Composable
internal fun AirMouseSensor(enabled: Boolean, state: AirMouseState) {
  val context = LocalContext.current
  val s by rememberUpdatedState(settings())
  val conn = app.conn

  LifecycleStartEffect(enabled) {
    if (!enabled) {
      state.aiming = false
      return@LifecycleStartEffect onStopOrDispose {}
    }
    var remX = 0f
    var remY = 0f
    val motion = AirMotion(context, still = 0.008f) { yaw, pitch, dt ->
      if (!state.aiming) {
        remX = 0f
        remY = 0f
      } else {
        val gain = 900f * s.pointerSpeed
        remX -= yaw * dt * gain
        remY -= pitch * dt * gain
        val ix = remX.toInt()
        val iy = remY.toInt()
        remX -= ix
        remY -= iy
        if (ix != 0 || iy != 0) conn.move(ix, iy)
      }
    }
    motion.start()
    conn.airMode = true
    onStopOrDispose {
      motion.stop()
      state.aiming = false
      conn.airMode = false
    }
  }
}

/** What the fingers on the pad are doing, once it is clear. */
private enum class Two { UNDECIDED, SCROLL, ZOOM }

/**
 * The touchpad, with the gestures of a laptop's: one finger moves, tap clicks, tap and touch again
 * drags; two fingers scroll (gliding on after a flick), zoom, or tap for a right click; three swipe
 * between apps, to all windows or to the desktop, or tap for the middle button; four swipe between
 * virtual desktops. With [airMouseOn], holding it steers by moving the phone instead.
 */
@Composable
internal fun Pad(modifier: Modifier, airMouseOn: Boolean, airMouseState: AirMouseState) {
  val s by rememberUpdatedState(settings())
  val airMouse by rememberUpdatedState(airMouseOn)
  val conn = app.conn
  val haptic by rememberUpdatedState(rememberHaptic())
  var lastTapUp by remember { mutableLongStateOf(0L) }
  val scope = rememberCoroutineScope()

  Box(
    modifier
      // Swipes that start near the screen edge move the pointer instead of triggering "Back".
      .systemGestureExclusion()
      .neuPressed(Ui.SurfaceRadius)
      .clip(RoundedCornerShape(Ui.SurfaceRadius))
      .semantics { contentDescription = "Touchpad. Drag to move the mouse pointer, tap to click." }
      .pointerInput(Unit) {
        val dp = density
        val slop = viewConfiguration.touchSlop
        var glide: Job? = null
        awaitEachGesture {
          val first = awaitFirstDown(requireUnconsumed = false)
          glide?.cancel() // touching the pad stops the page, like on a laptop
          val downAt = first.uptimeMillis
          // Tap, then quickly touch again and move = drag (like a laptop touchpad).
          // The button goes down only once that second touch really moves with one finger.
          val wantsDrag = s.tapToClick && downAt - lastTapUp < 300
          var dragging = false
          var maxFingers = 1
          var travel = 0f
          var moving = false
          var sentX = 0
          var sentY = 0
          var remX = 0f
          var remY = 0f
          var smoothSpeed = 0f
          var two = Two.UNDECIDED
          var twoMove = Offset.Zero
          var twoSpan = 0f
          var vertical = true
          var horizontal = true
          var scrollV = 0f
          var scrollH = 0f
          var speedV = 0f // wheel units per ms, for the glide
          var speedH = 0f
          var scrolledAt = 0L
          var swipe = Offset.Zero
          var swiped = false
          var altHeld = false
          var altStep = 0f
          var ctrlHeld = false
          var zoom = 0f
          var upAt = downAt
          var cancelled = false
          fun dragNow() {
            dragging = true
            conn.button(Mouse.LEFT, true)
            haptic()
          }
          try {
            while (true) {
              // Air mouse: steer once the pad is held for a moment, so that a tap clicks exactly
              // where the pointer is.
              var ev: PointerEvent? = null
              if (airMouse && maxFingers == 1 && !airMouseState.aiming) {
                val left = downAt + AIR_HOLD_MS - SystemClock.uptimeMillis()
                if (left > 0) ev = withTimeoutOrNull(left) { awaitPointerEvent() }
                if (ev == null) {
                  airMouseState.aiming = true
                  if (wantsDrag) dragNow()
                }
              }
              if (ev == null) ev = awaitPointerEvent()
              val down = ev.changes.filter { it.pressed }
              if (down.isEmpty()) {
                upAt = ev.changes.maxOf { it.uptimeMillis }
                // A system gesture or palm rejection took the touch: never click for that.
                cancelled = ev.changes.all { it.isConsumed }
                break
              }
              maxFingers = max(maxFingers, down.size)
              if (maxFingers > 1) airMouseState.aiming = false
              var avg = Offset.Zero
              down.forEach { avg += it.positionChange() }
              avg /= down.size.toFloat()
              travel += avg.getDistance()
              if (down.size == 1 && maxFingers == 1) {
                val c = down[0]
                val d = c.positionChange()
                if (wantsDrag && !dragging && !airMouse && travel > slop) dragNow()
                if (!airMouse) {
                  // A finger that only taps rolls a little: that must not move the pointer.
                  if (!moving && (c.position - first.position).getDistance() > 3 * dp) moving = true
                  val rawDt = c.uptimeMillis - c.previousUptimeMillis
                  val dt = if (rawDt <= 0L) 8L else rawDt.coerceAtLeast(4L)
                  val instSpeed = d.getDistance() / dp / dt // dp per ms
                  smoothSpeed = smoothSpeed * 0.5f + instSpeed * 0.5f
                  if (moving) {
                    // Slow = exact, fast = far, without a step in between.
                    val accel = if (s.acceleration) 0.65f + 2.6f * (1f - exp(-0.75f * smoothSpeed)) else 1f
                    val gain = 3.5f * s.pointerSpeed * accel / dp
                    remX += d.x * gain
                    remY += d.y * gain
                    val ix = remX.toInt()
                    val iy = remY.toInt()
                    remX -= ix
                    remY -= iy
                    sentX += ix
                    sentY += iy
                    conn.move(ix, iy)
                  }
                }
              } else if (down.size == 2 && maxFingers == 2) {
                val a = down[0]
                val b = down[1]
                val spread = (a.position - b.position).getDistance() - (a.previousPosition - b.previousPosition).getDistance()
                if (two == Two.UNDECIDED) {
                  twoMove += avg
                  twoSpan += spread
                  if (abs(twoSpan) > 22 * dp && abs(twoSpan) > 2 * twoMove.getDistance()) {
                    two = Two.ZOOM
                    ctrlHeld = true
                    conn.keyDown(Vk.CTRL)
                  } else if (twoMove.getDistance() > 5 * dp) {
                    two = Two.SCROLL
                    // Mostly one way = only that way, or a page scrolled down would sway sideways.
                    vertical = abs(twoMove.y) * 2 > abs(twoMove.x)
                    horizontal = abs(twoMove.x) * 2 > abs(twoMove.y)
                  }
                }
                if (two == Two.ZOOM) {
                  zoom += spread / dp * 3f
                  val i = zoom.toInt() / 30 * 30
                  if (i != 0) { zoom -= i; conn.scroll(i) }
                } else if (two == Two.SCROLL) {
                  // Content follows the fingers, like scrolling on the phone itself.
                  val k = 4f * s.scrollSpeed * (if (s.reverseScroll) -1f else 1f) / dp
                  val v = if (vertical) avg.y * k else 0f
                  val h = if (horizontal) -avg.x * k else 0f
                  scrollV += v
                  scrollH += h
                  val iv = scrollV.toInt()
                  val ih = scrollH.toInt()
                  scrollV -= iv
                  scrollH -= ih
                  conn.scroll(iv, ih)
                  val at = down.maxOf { it.uptimeMillis }
                  if (avg != Offset.Zero) {
                    val ms = (at - scrolledAt).coerceIn(4L, 100L)
                    speedV = speedV * 0.6f + v / ms * 0.4f
                    speedH = speedH * 0.6f + h / ms * 0.4f
                    scrolledAt = at
                  }
                }
              } else if (down.size >= 3 && down.size == maxFingers) {
                if (two == Two.UNDECIDED) swipe += avg
                val sideways = abs(swipe.x) > abs(swipe.y)
                if (altHeld) {
                  altStep += avg.x
                  if (abs(altStep) > 48 * dp) {
                    // Every further stretch goes one app on; letting go picks it.
                    if (altStep > 0) conn.tap(Vk.TAB) else conn.combo(listOf(Vk.SHIFT, Vk.TAB))
                    altStep = 0f
                    haptic()
                  }
                } else if (!swiped && swipe.getDistance() > 36 * dp) {
                  swiped = true
                  haptic()
                  if (maxFingers >= 4) {
                    if (sideways) conn.combo(listOf(Vk.CTRL, Vk.WIN, if (swipe.x < 0) Vk.RIGHT else Vk.LEFT))
                    else conn.combo(listOf(Vk.WIN, Vk.TAB))
                  } else if (sideways) {
                    altHeld = true
                    conn.keyDown(Vk.ALT)
                    if (swipe.x > 0) conn.tap(Vk.TAB) else conn.combo(listOf(Vk.SHIFT, Vk.TAB))
                  } else {
                    conn.combo(listOf(Vk.WIN, if (swipe.y < 0) Vk.TAB else Vk.letter('D')))
                  }
                }
              }
              ev.changes.forEach { it.consume() }
            }
          } finally {
            airMouseState.aiming = false
            // Also runs if the tab changes mid-drag, so nothing can stay held on the PC.
            if (dragging) conn.button(Mouse.LEFT, false)
            if (altHeld) conn.keyUp(Vk.ALT)
            if (ctrlHeld) conn.keyUp(Vk.CTRL)
          }
          val quick = upAt - downAt < 220 && travel < 14 * dp && !swiped && two == Two.UNDECIDED
          if (dragging) {
            lastTapUp = 0
          } else if (s.tapToClick && quick && !cancelled) {
            when (maxFingers) {
              1 -> {
                // It was a tap after all: back to where the finger came down.
                conn.move(-sentX, -sentY)
                conn.click(Mouse.LEFT)
                lastTapUp = upAt
              }
              2 -> conn.click(Mouse.RIGHT)
              else -> conn.click(Mouse.MIDDLE)
            }
            haptic()
          } else if (two == Two.SCROLL && !cancelled && upAt - scrolledAt < 60 && hypot(speedV, speedH) > 0.5f) {
            glide = scope.launch { glide(speedV, speedH) { v, h -> conn.scroll(v, h) } }
          }
        }
      },
  )
}

private const val AIR_HOLD_MS = 120L

/** Scrolls on after a flick, slower and slower. [v0], [h0] in wheel units per ms. */
private suspend fun glide(v0: Float, h0: Float, scroll: (Int, Int) -> Unit) {
  var v = v0.coerceIn(-14f, 14f)
  var h = h0.coerceIn(-14f, 14f)
  var remV = 0f
  var remH = 0f
  var last = SystemClock.uptimeMillis()
  while (hypot(v, h) > 0.08f) {
    delay(12)
    val now = SystemClock.uptimeMillis()
    val ms = (now - last).coerceAtMost(50).toFloat()
    last = now
    remV += v * ms
    remH += h * ms
    val iv = remV.toInt()
    val ih = remH.toInt()
    remV -= iv
    remH -= ih
    scroll(iv, ih)
    val k = exp(-ms / 325f)
    v *= k
    h *= k
  }
}

/** Dedicated scroll wheel strip: drag up/down for precise scrolling with one thumb. */
@Composable
private fun ScrollStrip(modifier: Modifier) {
  val s by rememberUpdatedState(settings())
  val conn = app.conn
  val scope = rememberCoroutineScope()
  val shape = RoundedCornerShape(Ui.SurfaceRadius)
  val localDensity = androidx.compose.ui.platform.LocalDensity.current
  val thumbHeightPx = with(localDensity) { 48.dp.toPx() }
  val padPx = with(localDensity) { 8.dp.toPx() }
  var trackHeightPx by remember { mutableStateOf(0f) }
  val offsetPx = remember { androidx.compose.animation.core.Animatable(0f) }
  var dragging by remember { mutableStateOf(false) }
  val iconTint by androidx.compose.animation.animateColorAsState(
    targetValue = if (dragging) Jn.Red else Jn.Muted,
    label = "scrollThumbTint",
  )

  Box(
    modifier
      .systemGestureExclusion()
      .neuPressed(Ui.SurfaceRadius)
      .clip(shape)
      .onSizeChanged { trackHeightPx = it.height.toFloat() }
      .semantics { contentDescription = "Scroll wheel. Drag up or down to scroll." }
      .pointerInput(Unit) {
        var acc = 0f
        detectVerticalDragGestures(
          onDragStart = {
            acc = 0f
            dragging = true
          },
          onDragEnd = {
            dragging = false
            scope.launch {
              offsetPx.animateTo(
                0f,
                androidx.compose.animation.core.spring(
                  dampingRatio = 0.68f,
                  stiffness = androidx.compose.animation.core.Spring.StiffnessMedium,
                ),
              )
            }
          },
          onDragCancel = {
            dragging = false
            scope.launch {
              offsetPx.animateTo(
                0f,
                androidx.compose.animation.core.spring(
                  dampingRatio = 0.68f,
                  stiffness = androidx.compose.animation.core.Spring.StiffnessMedium,
                ),
              )
            }
          },
        ) { change, dy ->
          change.consume()
          val maxOff = ((trackHeightPx - thumbHeightPx) / 2f - padPx).coerceAtLeast(0f)
          if (maxOff > 0f) {
            scope.launch { offsetPx.snapTo((offsetPx.value + dy).coerceIn(-maxOff, maxOff)) }
          }
          val dir = if (s.reverseScroll) -1f else 1f
          acc += dy / density * 5f * s.scrollSpeed * dir
          val i = acc.toInt()
          acc -= i
          if (i != 0) conn.scroll(i)
        }
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .graphicsLayer { translationY = offsetPx.value }
        .width(28.dp)
        .height(48.dp)
        .neuRaised(12.dp, elevation = 3.dp),
      contentAlignment = Alignment.Center,
    ) {
      Icon(Icons.Filled.UnfoldMore, null, tint = iconTint, modifier = Modifier.size(18.dp))
    }
  }
}

@Composable
internal fun MouseButtons() {
  val conn = app.conn
  Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    listOf(Triple("Left", Mouse.LEFT, 3f), Triple("Middle", Mouse.MIDDLE, 1.4f), Triple("Right", Mouse.RIGHT, 3f)).forEach { (name, btn, w) ->
      HoldButton(
        onDown = { conn.button(btn, true) },
        onUp = { conn.button(btn, false) },
        modifier = Modifier.weight(w).fillMaxHeight(),
        description = "$name mouse button. Hold to drag.",
        releaseOnExit = false,
        shape = RoundedCornerShape(18.dp),
      ) { pressed ->
        // Left and right are self-evident by position; the middle shows a wheel mark.
        if (btn == Mouse.MIDDLE) {
          Icon(
            Icons.Filled.UnfoldMore, null, Modifier.size(18.dp),
            tint = if (pressed) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
}

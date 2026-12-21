package com.pcremote.app.ui.screens

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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
import com.pcremote.app.net.Mouse
import androidx.compose.material3.Surface
import com.pcremote.app.ui.HoldButton
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import com.pcremote.app.ui.neuPressed
import com.pcremote.app.ui.neuRaised
import com.pcremote.app.ui.neuSurface
import com.pcremote.app.ui.rememberHaptic
import com.pcremote.app.ui.settings
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private class AirMouseState {
  @Volatile var aiming: Boolean = false
}

@Composable
fun TouchpadScreen() {
  val context = LocalContext.current
  val hasGyro = remember(context) {
    context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
  }
  var airMouse by rememberSaveable { mutableStateOf(false) }
  val airMouseOn = airMouse && hasGyro
  val airMouseState = remember { AirMouseState() }

  AirMouseSensor(enabled = airMouseOn, state = airMouseState)

  Column(Modifier.fillMaxSize().padding(Ui.ScreenPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      Pad(Modifier.weight(1f).fillMaxHeight(), airMouseOn = airMouseOn, airMouseState = airMouseState)
      // Side strip: scroll wheel on top, air-cursor toggle below for easy thumb access.
      Column(Modifier.width(52.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScrollStrip(Modifier.fillMaxWidth().weight(1f))
        if (hasGyro) {
          val cs = MaterialTheme.colorScheme
          Surface(
            onClick = {
              com.pcremote.app.ui.ClickSound.play(com.pcremote.app.ui.ClickTone.SOFT)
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
      }
    }
    MouseButtons()
  }
}

@Composable
private fun AirMouseSensor(enabled: Boolean, state: AirMouseState) {
  val context = LocalContext.current
  val s by rememberUpdatedState(settings())
  val conn = app.conn

  LifecycleStartEffect(enabled) {
    if (!enabled) {
      state.aiming = false
      return@LifecycleStartEffect onStopOrDispose {}
    }
    val sm = context.getSystemService(SensorManager::class.java)
    val sensor = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    if (sensor == null) {
      return@LifecycleStartEffect onStopOrDispose {}
    }
    var lastTimestamp = 0L
    var remX = 0f
    var remY = 0f
    val listener = object : SensorEventListener {
      override fun onSensorChanged(e: SensorEvent) {
        val prev = lastTimestamp
        lastTimestamp = e.timestamp
        if (!state.aiming) {
          remX = 0f
          remY = 0f
          return
        }
        if (prev == 0L) return
        val dt = (e.timestamp - prev) / 1_000_000_000f
        if (dt <= 0f || dt > 0.25f) return

        val rx = -e.values[2]
        val ry = -e.values[0]
        val mag = hypot(rx, ry)
        val dz = 0.008f
        if (mag <= dz) return
        val scale = (mag - dz) / mag
        val sx = rx * scale
        val sy = ry * scale

        val gain = 900f * s.pointerSpeed
        remX += sx * dt * gain
        remY += sy * dt * gain
        val ix = remX.toInt()
        val iy = remY.toInt()
        remX -= ix
        remY -= iy
        if (ix != 0 || iy != 0) conn.move(ix, iy)
      }

      override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_FASTEST)
    onStopOrDispose {
      sm.unregisterListener(listener)
    }
  }
}

@Composable
private fun Pad(modifier: Modifier, airMouseOn: Boolean, airMouseState: AirMouseState) {
  val s by rememberUpdatedState(settings())
  val airMouse by rememberUpdatedState(airMouseOn)
  val conn = app.conn
  val haptic by rememberUpdatedState(rememberHaptic())
  var lastTapUp by remember { mutableLongStateOf(0L) }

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
        awaitEachGesture {
          val first = awaitFirstDown(requireUnconsumed = false)
          val downAt = first.uptimeMillis
          airMouseState.aiming = true
          // Tap, then quickly touch again and move = drag (like a laptop touchpad).
          // The button goes down only once that second touch really moves with one finger.
          val wantsDrag = s.tapToClick && downAt - lastTapUp < 300
          var dragging = false
          var maxFingers = 1
          var travel = 0f
          var remX = 0f
          var remY = 0f
          var smoothSpeed = 0f
          var scrollV = 0f
          var scrollH = 0f
          var upAt = downAt
          var cancelled = false
          try {
            while (true) {
              val ev = awaitPointerEvent()
              val down = ev.changes.filter { it.pressed }
              if (down.isEmpty()) {
                upAt = ev.changes.maxOf { it.uptimeMillis }
                // A system gesture or palm rejection took the touch: never click for that.
                cancelled = ev.changes.all { it.isConsumed }
                break
              }
              maxFingers = max(maxFingers, down.size)
              if (down.size == 1 && maxFingers == 1) {
                val c = down[0]
                val d = c.positionChange()
                travel += d.getDistance()
                if (wantsDrag && !dragging && travel > slop) {
                  dragging = true
                  conn.button(Mouse.LEFT, true)
                  haptic()
                }
                if (!airMouse) {
                  val rawDt = c.uptimeMillis - c.previousUptimeMillis
                  val dt = if (rawDt <= 0L) 8L else rawDt.coerceAtLeast(4L)
                  val instSpeed = d.getDistance() / dp / dt // dp per ms
                  smoothSpeed = smoothSpeed * 0.5f + instSpeed * 0.5f
                  val accel = if (s.acceleration) 0.95f + min(smoothSpeed, 2.5f) * 0.85f else 1f
                  val gain = 3.5f * s.pointerSpeed * accel / dp
                  remX += d.x * gain
                  remY += d.y * gain
                  val ix = remX.toInt()
                  val iy = remY.toInt()
                  remX -= ix
                  remY -= iy
                  conn.move(ix, iy)
                }
              } else if (down.size >= 2) {
                var sum = Offset.Zero
                down.forEach { sum += it.positionChange() }
                val avg = sum / down.size.toFloat()
                travel += avg.getDistance()
                // Content follows the fingers, like scrolling on the phone itself.
                val dir = if (s.reverseScroll) -1f else 1f
                scrollV += avg.y / dp * 4f * s.scrollSpeed * dir
                scrollH += -avg.x / dp * 4f * s.scrollSpeed * dir
                val iv = scrollV.toInt()
                val ih = scrollH.toInt()
                scrollV -= iv
                scrollH -= ih
                if (abs(iv) > 0 || abs(ih) > 0) conn.scroll(iv, ih)
              }
              ev.changes.forEach { it.consume() }
            }
          } finally {
            airMouseState.aiming = false
            // Also runs if the tab changes mid-drag, so the button can't stay held on the PC.
            if (dragging) conn.button(Mouse.LEFT, false)
          }
          val quick = upAt - downAt < 220 && travel < 14 * dp
          if (dragging) {
            lastTapUp = 0
          } else if (s.tapToClick && quick && !cancelled) {
            when (maxFingers) {
              1 -> { conn.click(Mouse.LEFT); lastTapUp = upAt }
              2 -> conn.click(Mouse.RIGHT)
              else -> conn.click(Mouse.MIDDLE)
            }
            haptic()
          }
        }
      },
  )
}

/** Dedicated scroll wheel strip: drag up/down for precise scrolling with one thumb. */
@Composable
private fun ScrollStrip(modifier: Modifier) {
  val s by rememberUpdatedState(settings())
  val conn = app.conn
  val shape = RoundedCornerShape(Ui.SurfaceRadius)
  Box(
    modifier
      .systemGestureExclusion()
      .neuPressed(Ui.SurfaceRadius)
      .clip(shape)
      .semantics { contentDescription = "Scroll wheel. Drag up or down to scroll." }
      .pointerInput(Unit) {
        var acc = 0f
        detectVerticalDragGestures(onDragStart = { acc = 0f }) { change, dy ->
          change.consume()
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
        .width(28.dp)
        .height(48.dp)
        .neuRaised(12.dp, elevation = 3.dp),
      contentAlignment = Alignment.Center,
    ) {
      Icon(Icons.Filled.UnfoldMore, null, tint = Jn.Muted, modifier = Modifier.size(18.dp))
    }
  }
}

@Composable
private fun MouseButtons() {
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

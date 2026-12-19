package com.pcremote.app.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pcremote.app.net.Mouse
import com.pcremote.app.ui.HoldButton
import com.pcremote.app.ui.app
import com.pcremote.app.ui.rememberHaptic
import com.pcremote.app.ui.settings
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Composable
fun TouchpadScreen() {
  Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      Pad(Modifier.weight(1f).fillMaxHeight())
      ScrollStrip(Modifier.width(52.dp).fillMaxHeight())
    }
    MouseButtons()
  }
}

@Composable
private fun Pad(modifier: Modifier) {
  val s by rememberUpdatedState(settings())
  val conn = app.conn
  val haptic by rememberUpdatedState(rememberHaptic())
  var lastTapUp by remember { mutableLongStateOf(0L) }

  Box(
    modifier
      .clip(RoundedCornerShape(20.dp))
      .background(MaterialTheme.colorScheme.surfaceContainerHigh)
      .semantics { contentDescription = "Touchpad. Drag to move the mouse pointer, tap to click." }
      .pointerInput(Unit) {
        val dp = density
        awaitEachGesture {
          val first = awaitFirstDown(requireUnconsumed = false)
          val downAt = first.uptimeMillis
          // Tap, then touch again quickly and hold = drag (like a laptop touchpad).
          val dragging = s.tapToClick && downAt - lastTapUp < 300
          if (dragging) {
            conn.button(Mouse.LEFT, true)
            haptic()
          }
          var maxFingers = 1
          var travel = 0f
          var remX = 0f
          var remY = 0f
          var scrollV = 0f
          var scrollH = 0f
          var upAt = downAt
          while (true) {
            val ev = awaitPointerEvent()
            val down = ev.changes.filter { it.pressed }
            if (down.isEmpty()) {
              upAt = ev.changes.maxOf { it.uptimeMillis }
              break
            }
            maxFingers = max(maxFingers, down.size)
            if (down.size == 1 && maxFingers == 1) {
              val c = down[0]
              val d = c.positionChange()
              travel += d.getDistance()
              val dt = max(1L, c.uptimeMillis - c.previousUptimeMillis)
              val speed = d.getDistance() / dp / dt // dp per ms
              val accel = if (s.acceleration) 0.7f + min(speed, 2.5f) * 0.9f else 1f
              val gain = 1.6f * s.pointerSpeed * accel / dp * 2.2f
              remX += d.x * gain
              remY += d.y * gain
              val ix = remX.toInt()
              val iy = remY.toInt()
              remX -= ix
              remY -= iy
              conn.move(ix, iy)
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
          val quick = upAt - downAt < 220 && travel < 14 * dp
          if (dragging) {
            conn.button(Mouse.LEFT, false)
            lastTapUp = 0
          } else if (s.tapToClick && quick) {
            when (maxFingers) {
              1 -> { conn.click(Mouse.LEFT); lastTapUp = upAt }
              2 -> conn.click(Mouse.RIGHT)
              else -> conn.click(Mouse.MIDDLE)
            }
            haptic()
          }
        }
      },
    contentAlignment = Alignment.BottomCenter,
  ) {
    Text(
      if (settings().tapToClick) {
        "Move: 1 finger  ·  Click: tap  ·  Right-click: 2-finger tap\nScroll: 2 fingers  ·  Drag: tap, then touch and hold"
      } else {
        "Move: 1 finger  ·  Scroll: 2 fingers\nTap-to-click is off. Use the buttons below."
      },
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
      textAlign = TextAlign.Center,
      modifier = Modifier.padding(14.dp),
    )
  }
}

/** Dedicated scroll wheel strip: drag up/down for precise scrolling with one thumb. */
@Composable
private fun ScrollStrip(modifier: Modifier) {
  val s by rememberUpdatedState(settings())
  val conn = app.conn
  Box(
    modifier
      .clip(RoundedCornerShape(20.dp))
      .background(MaterialTheme.colorScheme.surfaceContainer)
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
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Icon(Icons.Filled.UnfoldMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Text("Scroll", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun MouseButtons() {
  val conn = app.conn
  Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    listOf(Triple("Left", Mouse.LEFT, 3f), Triple("Middle", Mouse.MIDDLE, 1.2f), Triple("Right", Mouse.RIGHT, 3f)).forEach { (name, btn, w) ->
      HoldButton(
        onDown = { conn.button(btn, true) },
        onUp = { conn.button(btn, false) },
        modifier = Modifier.weight(w).fillMaxHeight(),
        description = "$name mouse button. Hold to drag.",
        shape = RoundedCornerShape(18.dp),
      ) {
        Text(if (btn == Mouse.MIDDLE) "•" else name, style = MaterialTheme.typography.labelLarge)
      }
    }
  }
}

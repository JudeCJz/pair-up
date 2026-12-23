package com.pairup.app.ui.screens

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.pairup.app.data.LaserStyle
import com.pairup.app.ui.AirMotion
import com.pairup.app.ui.Jn
import com.pairup.app.ui.Note
import com.pairup.app.ui.SectionTitle
import com.pairup.app.ui.Ui
import com.pairup.app.ui.app
import com.pairup.app.ui.neuPressed
import com.pairup.app.ui.neuRaised
import com.pairup.app.ui.rememberHaptic
import kotlin.math.roundToInt

/** Pointer colors (RGB); the opacity comes from the slider. */
internal val LaserColors = listOf(0xFF3B30, 0x34C759, 0x0A84FF, 0xFFD60A, 0xBF5AF2, 0xFFFFFF)

internal fun LaserStyle.argb(): Int =
  ((opacity.coerceIn(0.05f, 1f) * 255).roundToInt() shl 24) or LaserColors[color.coerceIn(0, LaserColors.lastIndex)]

/** Where the circle was last on the PC's screen (0..1): it comes back there until the app is closed. */
private object LaserSpot {
  @Volatile var x = 0.5f
  @Volatile var y = 0.5f
}

/** Moves the circle over the PC's screen with the phone, from [LaserSpot] on. */
private class Aim(context: Context) {
  @Volatile var style = LaserStyle(220, 0.35f, 1f, 0, false)
  private var sentAt = 0L
  private var on = false
  private val motion = AirMotion(context, STILL) { yaw, pitch, dt ->
    val k = style.speed * dt / FULL_WIDTH
    LaserSpot.x = (LaserSpot.x - yaw * k).coerceIn(0f, 1f)
    LaserSpot.y = (LaserSpot.y - pitch * k * 16f / 9f).coerceIn(0f, 1f)
    // About 80 a second: as smooth as the screen shows, without flooding an internet link. Sent
    // even when still, because the PC hides a circle it hears nothing about.
    val now = SystemClock.uptimeMillis()
    if (now - sentAt >= 12) { sentAt = now; send(true) }
  }
  val available get() = motion.available

  fun start() {
    if (on) return
    on = true
    motion.start()
    send(true)
  }

  fun stop() {
    if (!on) return
    on = false
    motion.stop()
    send(false)
  }

  private fun send(show: Boolean) {
    val s = style
    app.conn.laser(show, (LaserSpot.x * 65535).roundToInt(), (LaserSpot.y * 65535).roundToInt(), s.size, s.argb(), s.ring)
  }

  private companion object {
    /** Turning less than this (rad/s) is hand tremor and sensor noise. */
    const val STILL = 0.012f
    /** Turning the phone this far (rad, 40 degrees) crosses the whole screen at normal speed. */
    const val FULL_WIDTH = 0.7f
  }
}

@Composable
internal fun LaserPointer() {
  val context = LocalContext.current
  val style by app.prefs.laser.collectAsState()
  val aim = remember { Aim(context) }
  aim.style = style
  var held by remember { mutableStateOf(false) }
  var locked by remember { mutableStateOf(false) }
  val haptic by rememberUpdatedState(rememberHaptic())
  val active = held || locked

  SectionTitle("Laser pointer")
  if (!aim.available) {
    Note("This phone has no gyroscope, so it can't point in the air.")
    return
  }
  DisposableEffect(active) {
    if (active) aim.start()
    onDispose { aim.stop() }
  }
  // Leaving the app must not leave a circle on the slides.
  LifecycleStartEffect(Unit) { onStopOrDispose { locked = false; held = false; aim.stop() } }

  val shape = RoundedCornerShape(Ui.SurfaceRadius)
  Box(
    Modifier.fillMaxWidth().height(150.dp)
      .then(if (active) Modifier.neuPressed(Ui.SurfaceRadius) else Modifier.neuRaised(Ui.SurfaceRadius, elevation = 5.dp))
      .clip(shape)
      .semantics { contentDescription = "Hold and move the phone to point" }
      .pointerInput(Unit) {
        awaitEachGesture {
          awaitFirstDown().consume()
          held = true
          haptic()
          try {
            // The thumb drifts while the arm moves: keep every move, or the page would scroll and
            // the pointer would let go.
            while (true) {
              val ev = awaitPointerEvent()
              ev.changes.forEach { it.consume() }
              if (ev.changes.none { it.pressed }) break
            }
          } finally {
            held = false
          }
        }
      },
    contentAlignment = Alignment.Center,
  ) {
    val c = Color(style.argb())
    val rim = Color(0xFF000000.toInt() or LaserColors[style.color.coerceIn(0, LaserColors.lastIndex)])
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Box(Modifier.size((style.size / 9f + 18f).dp).background(if (style.ring) Color.Transparent else c, CircleShape).border(2.dp, rim, CircleShape))
      Text(if (active) "Move the phone to point" else "Hold and move the phone", color = if (active) Jn.White else Jn.Muted, style = MaterialTheme.typography.bodyMedium)
    }
  }
  Column(Modifier.fillMaxWidth().neuRaised(Ui.KeyRadius, elevation = 4.dp).clip(RoundedCornerShape(Ui.KeyRadius)).padding(horizontal = 14.dp, vertical = 8.dp)) {
    Toggle("Keep it on without holding", locked) { locked = it }
    Text(
      "Move it to the middle of the screen",
      Modifier.fillMaxWidth().clickable { haptic(); LaserSpot.x = 0.5f; LaserSpot.y = 0.5f }.padding(vertical = 10.dp),
      style = MaterialTheme.typography.bodyMedium,
      color = Jn.Red,
    )
    fun set(v: LaserStyle) = app.prefs.setLaser(v)
    LaserSlider("Size", style.size.toFloat(), 40f..800f, "${(style.size / 10f).roundToInt()}%") { set(style.copy(size = it.roundToInt())) }
    LaserSlider("See-through", 1f - style.opacity, 0.1f..0.92f, "${((1f - style.opacity) * 100).roundToInt()}%") { set(style.copy(opacity = 1f - it)) }
    LaserSlider("Speed", style.speed, 0.4f..2.5f, "${(style.speed * 100).roundToInt()}%") { set(style.copy(speed = it)) }
    Toggle("Ring only", style.ring) { set(style.copy(ring = it)) }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      LaserColors.forEachIndexed { i, rgb ->
        Box(
          Modifier.size(34.dp).clip(CircleShape).background(Color(0xFF000000.toInt() or rgb))
            .border(if (i == style.color) 3.dp else 1.dp, if (i == style.color) Jn.White else Jn.Border, CircleShape)
            .clickable { set(style.copy(color = i)) }
            .semantics { contentDescription = "Color ${i + 1}" },
        )
      }
    }
  }
}

@Composable
private fun Toggle(title: String, on: Boolean, onChange: (Boolean) -> Unit) {
  Row(
    Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Jn.White)
    Switch(checked = on, onCheckedChange = null)
  }
}

@Composable
private fun LaserSlider(title: String, value: Float, range: ClosedFloatingPointRange<Float>, label: String, onChange: (Float) -> Unit) {
  Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Jn.White)
    Text(label, style = MaterialTheme.typography.labelLarge, color = Jn.Red)
  }
  Slider(value.coerceIn(range), onChange, valueRange = range, modifier = Modifier.semantics { contentDescription = title })
}

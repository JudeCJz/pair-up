package com.pcremote.app.ui.screens

import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Surface as ViewSurface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.PadButton
import com.pcremote.app.net.PadState
import com.pcremote.app.net.Proto
import com.pcremote.app.ui.HoldButton
import com.pcremote.app.ui.app
import com.pcremote.app.ui.rememberHaptic
import com.pcremote.app.ui.settings
import com.pcremote.app.ui.statusColor
import kotlinx.coroutines.delay
import kotlin.math.hypot

/** Live controller state, written by the controls and read by the sender loop. */
private class Pad {
  var buttons by mutableIntStateOf(0)
  var lt by mutableIntStateOf(0)
  var rt by mutableIntStateOf(0)
  var lx by mutableFloatStateOf(0f)
  var ly by mutableFloatStateOf(0f)
  var rx by mutableFloatStateOf(0f)
  var ry by mutableFloatStateOf(0f)
  var tilt by mutableFloatStateOf(0f)
  var tiltOn by mutableStateOf(false)

  fun set(bit: Int, down: Boolean) {
    buttons = if (down) buttons or bit else buttons and bit.inv()
  }

  fun snapshot(): PadState {
    fun axis(v: Float) = (v.coerceIn(-1f, 1f) * 32767).toInt()
    val steer = if (tiltOn && lx == 0f && ly == 0f) tilt else lx
    return PadState(buttons, lt, rt, axis(steer), axis(ly), axis(rx), axis(ry))
  }
}

@Composable
fun GamepadScreen(onExit: () -> Unit) {
  val activity = LocalActivity.current
  val view = LocalView.current
  val conn = app.conn
  val state by conn.state.collectAsState()
  val caps by conn.caps.collectAsState()
  val pad = remember { Pad() }
  val s = settings()
  pad.tiltOn = s.tiltSteering
  var dismissedWarning by remember { mutableStateOf(false) }

  BackHandler(onBack = onExit)

  // Full screen, landscape, like a real controller. Restored when leaving.
  DisposableEffect(Unit) {
    val old = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    val ctl = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
    ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    ctl?.hide(WindowInsetsCompat.Type.systemBars())
    onDispose {
      ctl?.show(WindowInsetsCompat.Type.systemBars())
      activity?.requestedOrientation = old
      conn.gamepadOff()
    }
  }

  // Sends state at most 60 times a second when it changes, and every 200 ms anyway as a
  // heartbeat (the PC re-centres the pad if it hears nothing for 1 s).
  LaunchedEffect(Unit) {
    var last: PadState? = null
    var lastAt = 0L
    while (true) {
      val now = SystemClock.uptimeMillis()
      val st = pad.snapshot()
      if (st != last || now - lastAt > 200) {
        conn.gamepad(st)
        last = st
        lastAt = now
      }
      delay(16)
    }
  }

  TiltSensor(enabled = s.tiltSteering) { pad.tilt = it }

  Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
    Row(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
      // Left side: LT/LB, left stick, D-pad
      Column(Modifier.weight(1f).fillMaxHeight()) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          Shoulder("LT", Modifier.weight(1f), onDown = { pad.lt = 255 }, onUp = { pad.lt = 0 })
          Shoulder("LB", Modifier.weight(1f), onDown = { pad.set(PadButton.LB, true) }, onUp = { pad.set(PadButton.LB, false) })
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(top = 10.dp)) {
          val stick = min(maxHeight * 0.66f, maxWidth * 0.55f)
          Stick(
            "Left stick", stick, Modifier.align(Alignment.TopStart),
            onMove = { x, y -> pad.lx = x; pad.ly = y },
            onPress = { pad.set(PadButton.L3, it) },
          )
          DPad(min(maxHeight * 0.55f, maxWidth * 0.42f), Modifier.align(Alignment.BottomEnd), pad)
        }
      }

      Center(Modifier.width(170.dp).fillMaxHeight(), pad, state, onExit)

      // Right side: RB/RT, face buttons, right stick
      Column(Modifier.weight(1f).fillMaxHeight()) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          Shoulder("RB", Modifier.weight(1f), onDown = { pad.set(PadButton.RB, true) }, onUp = { pad.set(PadButton.RB, false) })
          Shoulder("RT", Modifier.weight(1f), onDown = { pad.rt = 255 }, onUp = { pad.rt = 0 })
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(top = 10.dp)) {
          FaceButtons(min(maxHeight * 0.66f, maxWidth * 0.55f), Modifier.align(Alignment.TopEnd), pad)
          Stick(
            "Right stick", min(maxHeight * 0.55f, maxWidth * 0.42f), Modifier.align(Alignment.BottomStart),
            onMove = { x, y -> pad.rx = x; pad.ry = y },
            onPress = { pad.set(PadButton.R3, it) },
          )
        }
      }
    }

    if (state is LinkState.Online && caps and Proto.CAP_GAMEPAD == 0 && !dismissedWarning) {
      Card(Modifier.align(Alignment.Center).widthIn(max = 420.dp).padding(16.dp)) {
        Column(Modifier.padding(20.dp)) {
          Text("The PC needs a gamepad driver", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          Spacer(Modifier.height(8.dp))
          Text(
            "On the PC, right-click the PC Remote tray icon and choose \"Gamepad: install driver\". " +
              "Install ViGEmBus. It starts working straight away, with no restart.",
            style = MaterialTheme.typography.bodyMedium,
          )
          Spacer(Modifier.height(16.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onExit) { Text("Close gamepad") }
            androidx.compose.material3.TextButton(onClick = { dismissedWarning = true }) { Text("Show anyway") }
          }
        }
      }
    }
  }
}

@Composable
private fun Center(modifier: Modifier, pad: Pad, state: LinkState, onExit: () -> Unit) {
  Column(modifier.padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Surface(onClick = onExit, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
      Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Close, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Exit", style = MaterialTheme.typography.labelLarge)
      }
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.size(8.dp).background(statusColor(state), CircleShape))
      Spacer(Modifier.width(6.dp))
      Text(
        if (state is LinkState.Online) "Controller connected" else "PC not connected",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Spacer(Modifier.weight(1f))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      SmallPadButton("View", PadButton.BACK, pad)
      SmallPadButton("Xbox", PadButton.GUIDE, pad, size = 52.dp)
      SmallPadButton("Menu", PadButton.START, pad)
    }
    Spacer(Modifier.weight(1f))
    FilterChip(
      selected = settings().tiltSteering,
      onClick = { app.prefs.update { it.copy(tiltSteering = !it.tiltSteering) } },
      label = { Text("Tilt to steer") },
      leadingIcon = { Icon(Icons.Filled.ScreenRotation, null, Modifier.size(16.dp)) },
    )
    Text(
      "Double-tap and hold a stick to click it",
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      fontSize = 10.sp,
    )
  }
}

@Composable
private fun Shoulder(label: String, modifier: Modifier, onDown: () -> Unit, onUp: () -> Unit) {
  HoldButton(onDown, onUp, modifier.height(48.dp), description = "$label button", shape = RoundedCornerShape(12.dp)) {
    Text(label, fontWeight = FontWeight.Bold)
  }
}

@Composable
private fun SmallPadButton(label: String, bit: Int, pad: Pad, size: Dp = 44.dp) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    HoldButton({ pad.set(bit, true) }, { pad.set(bit, false) }, Modifier.size(size), description = "$label button", shape = CircleShape) {}
    Text(label, style = MaterialTheme.typography.labelSmall)
  }
}

@Composable
private fun FaceButtons(size: Dp, modifier: Modifier, pad: Pad) {
  val b = size / 3
  Box(modifier.size(size)) {
    FaceButton("Y", Color(0xFFEAB308), PadButton.Y, pad, Modifier.size(b).align(Alignment.TopCenter))
    FaceButton("X", Color(0xFF3B82F6), PadButton.X, pad, Modifier.size(b).align(Alignment.CenterStart))
    FaceButton("B", Color(0xFFEF4444), PadButton.B, pad, Modifier.size(b).align(Alignment.CenterEnd))
    FaceButton("A", Color(0xFF22C55E), PadButton.A, pad, Modifier.size(b).align(Alignment.BottomCenter))
  }
}

@Composable
private fun FaceButton(label: String, color: Color, bit: Int, pad: Pad, modifier: Modifier) {
  HoldButton(
    { pad.set(bit, true) }, { pad.set(bit, false) }, modifier,
    description = "$label button",
    shape = CircleShape,
    color = color.copy(alpha = 0.22f),
    pressedColor = color.copy(alpha = 0.6f),
  ) {
    Text(label, color = color, fontWeight = FontWeight.Black, fontSize = 22.sp)
  }
}

@Composable
private fun DPad(size: Dp, modifier: Modifier, pad: Pad) {
  val b = size / 3
  Box(modifier.size(size)) {
    listOf(
      Triple("▲", PadButton.UP, Alignment.TopCenter),
      Triple("◀", PadButton.LEFT, Alignment.CenterStart),
      Triple("▶", PadButton.RIGHT, Alignment.CenterEnd),
      Triple("▼", PadButton.DOWN, Alignment.BottomCenter),
    ).forEach { (sym, bit, align) ->
      HoldButton(
        { pad.set(bit, true) }, { pad.set(bit, false) }, Modifier.size(b).align(align),
        description = "D-pad " + when (bit) { PadButton.UP -> "up"; PadButton.DOWN -> "down"; PadButton.LEFT -> "left"; else -> "right" },
        shape = RoundedCornerShape(10.dp),
      ) { Text(sym, fontSize = 18.sp) }
    }
  }
}

/** Analog stick. Output is -1..1 (up is positive, like XInput); returns to centre on release. */
@Composable
private fun Stick(name: String, size: Dp, modifier: Modifier, onMove: (Float, Float) -> Unit, onPress: (Boolean) -> Unit) {
  var knob by remember { mutableStateOf(Offset.Zero) }
  val move by rememberUpdatedState(onMove)
  val press by rememberUpdatedState(onPress)
  val haptic by rememberUpdatedState(rememberHaptic())
  val base = MaterialTheme.colorScheme.surfaceContainerHigh
  val ring = MaterialTheme.colorScheme.outlineVariant
  val knobColor = MaterialTheme.colorScheme.primary
  var lastUp by remember { mutableStateOf(0L) }
  var clicked by remember { mutableStateOf(false) }

  Canvas(
    modifier
      .size(size)
      .semantics { contentDescription = "$name. Drag to move." }
      .pointerInput(Unit) {
        val radius = this.size.width / 2f
        val center = Offset(radius, radius)
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          // Double-tap and hold = press the stick (L3/R3).
          clicked = down.uptimeMillis - lastUp < 280
          if (clicked) { press(true); haptic() }
          var id = down.id
          fun update(pos: Offset) {
            var d = pos - center
            val len = hypot(d.x, d.y)
            val max = radius * 0.8f
            if (len > max) d = d * (max / len)
            knob = d
            val nx = d.x / max
            val ny = -d.y / max
            val mag = hypot(nx, ny)
            // Small dead zone so a resting thumb doesn't drift.
            if (mag < 0.08f) move(0f, 0f) else move(nx, ny)
          }
          update(down.position)
          while (true) {
            val ev = awaitPointerEvent()
            val c = ev.changes.firstOrNull { it.id == id } ?: break
            if (!c.pressed) {
              lastUp = c.uptimeMillis
              break
            }
            update(c.position)
            c.consume()
          }
          knob = Offset.Zero
          move(0f, 0f)
          if (clicked) { press(false); clicked = false }
        }
      },
  ) {
    val r = this.size.minDimension / 2f
    drawCircle(base, r)
    drawCircle(ring, r * 0.8f, style = Stroke(width = 2.dp.toPx()))
    drawCircle(knobColor.copy(alpha = if (clicked) 1f else 0.85f), r * 0.32f, center + knob)
  }
}

/** Reads the gravity sensor and reports steering from -1 (left) to 1 (right). */
@Composable
private fun TiltSensor(enabled: Boolean, onTilt: (Float) -> Unit) {
  val context = LocalContext.current
  val view = LocalView.current
  val report by rememberUpdatedState(onTilt)
  DisposableEffect(enabled) {
    if (!enabled) {
      report(0f)
      return@DisposableEffect onDispose {}
    }
    val sm = context.getSystemService(SensorManager::class.java)
    val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val listener = object : SensorEventListener {
      override fun onSensorChanged(e: SensorEvent) {
        // In landscape the "steering wheel" axis is the device's Y axis.
        val sign = if (view.display?.rotation == ViewSurface.ROTATION_270) -1f else 1f
        val g = (e.values[1] / SensorManager.GRAVITY_EARTH) * sign
        val v = (g * 1.8f).coerceIn(-1f, 1f)
        report(if (kotlin.math.abs(v) < 0.05f) 0f else v)
      }
      override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
    onDispose {
      sm?.unregisterListener(listener)
      report(0f)
    }
  }
}

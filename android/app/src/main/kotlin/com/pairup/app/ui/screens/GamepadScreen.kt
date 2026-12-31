package com.pairup.app.ui.screens

import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Surface as ViewSurface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pairup.app.net.LinkState
import com.pairup.app.net.PadButton
import com.pairup.app.net.PadState
import com.pairup.app.net.Proto
import com.pairup.app.ui.HoldButton
import com.pairup.app.ui.Jn
import com.pairup.app.ui.PairUpTheme
import com.pairup.app.ui.StatusDot
import com.pairup.app.ui.app
import com.pairup.app.ui.rememberHaptic
import com.pairup.app.ui.settings
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Live controller state, written by the controls and read by the sender loop. */
internal class Pad {
  var buttons by mutableIntStateOf(0)
  var lt by mutableIntStateOf(0)
  var rt by mutableIntStateOf(0)
  var lx by mutableFloatStateOf(0f)
  var ly by mutableFloatStateOf(0f)
  var rx by mutableFloatStateOf(0f)
  var ry by mutableFloatStateOf(0f)
  var tilt by mutableFloatStateOf(0f)
  var tiltOn by mutableStateOf(false)
  private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

  fun nudge() { wake.trySend(Unit) }
  suspend fun awaitChange() { wake.receive() }

  fun set(bit: Int, down: Boolean) {
    val next = if (down) buttons or bit else buttons and bit.inv()
    if (next != buttons) {
      buttons = next
      nudge()
    }
  }

  fun clear() {
    buttons = 0; lt = 0; rt = 0; lx = 0f; ly = 0f; rx = 0f; ry = 0f
    nudge()
  }

  fun snapshot(): PadState {
    fun axis(v: Float) = (v.coerceIn(-1f, 1f) * 32767).toInt()
    val steer = if (tiltOn && lx == 0f && ly == 0f) tilt else lx
    return PadState(buttons, lt, rt, axis(steer), axis(ly), axis(rx), axis(ry))
  }
}

/**
 * Where one gamepad piece sits: its centre as fractions of the pad area ([x] of the width,
 * [y] of the height) and its height as a fraction of the pad area's height ([size]).
 */
internal data class PieceSpot(val x: Float, val y: Float, val size: Float)

/**
 * Every piece of the controller.
 * [aspect] = width / height.
 */
internal enum class Piece(val aspect: Float) {
  LT(2f),
  LB(2f),
  RB(2f),
  RT(2f),
  LS(1f),
  DPAD(1f),
  Y(1f),
  X(1f),
  B(1f),
  A(1f),
  RS(1f),
  BACK(1f),
  GUIDE(1f),
  START(1f),
}

/** Smallest piece on screen, whatever the default fraction says. */
internal val MinPiece = 32.dp

/**
 * Default layout for a pad area of [aspect] = width / height. Positions are worked out in units of
 * the area's height from the left edge, right edge or centre, so it fits any phone shape.
 */
internal fun defaultSpot(p: Piece, aspect: Float): PieceSpot {
  val a = max(aspect, 1f)
  fun l(h: Float) = h / a
  fun r(h: Float) = 1f - h / a
  fun c(h: Float) = 0.5f + h / a
  return when (p) {
    Piece.LT -> PieceSpot(l(0.20f), 0.09f, 0.15f)
    Piece.LB -> PieceSpot(l(0.54f), 0.09f, 0.15f)
    Piece.RB -> PieceSpot(r(0.54f), 0.09f, 0.15f)
    Piece.RT -> PieceSpot(r(0.20f), 0.09f, 0.15f)
    Piece.LS -> PieceSpot(l(0.30f), 0.43f, 0.42f)
    Piece.DPAD -> PieceSpot(l(0.74f), 0.76f, 0.38f)
    Piece.Y -> PieceSpot(r(0.36f), 0.275f, 0.16f)
    Piece.X -> PieceSpot(r(0.515f), 0.43f, 0.16f)
    Piece.B -> PieceSpot(r(0.205f), 0.43f, 0.16f)
    Piece.A -> PieceSpot(r(0.36f), 0.585f, 0.16f)
    Piece.RS -> PieceSpot(r(0.74f), 0.76f, 0.38f)
    Piece.BACK -> PieceSpot(c(-0.15f), 0.52f, 0.12f)
    Piece.GUIDE -> PieceSpot(c(0f), 0.52f, 0.14f)
    Piece.START -> PieceSpot(c(0.15f), 0.52f, 0.12f)
  }
}

/** Clamps size to fit inside [w] x [h] (at least [minPx] high) and the centre so the whole piece stays inside the area. */
internal fun clampSpot(p: Piece, s: PieceSpot, w: Float, h: Float, minPx: Float): PieceSpot {
  val hi = min(1f, w / (h * p.aspect))
  val lo = min(minPx / h, hi)
  val size = s.size.coerceIn(lo, hi)
  val hw = size * h * p.aspect / 2f / w
  val hh = size / 2f
  return PieceSpot(s.x.coerceIn(hw, max(hw, 1f - hw)), s.y.coerceIn(hh, max(hh, 1f - hh)), size)
}

@Composable
fun GamepadScreen(onExit: () -> Unit) {
  // Always dark, like a real controller, and so the coloured A/B/X/Y stay readable.
  PairUpTheme(theme = 2) { GamepadContent(onExit) }
}

@Composable
private fun GamepadContent(onExit: () -> Unit) {
  val activity = LocalActivity.current
  val view = LocalView.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val conn = app.conn
  val state by conn.state.collectAsState()
  val caps by conn.caps.collectAsState()
  val player by conn.player.collectAsState()
  val pad = remember { Pad() }
  val s = settings()
  pad.tiltOn = s.tiltSteering
  var hideWarning by remember { mutableStateOf(false) }

  BackHandler(onBack = onExit)

  // Full screen, landscape. Restored when leaving.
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

  // Sends state immediately on any button/stick change (up to ~120 Hz for sticks), plus a
  // 200 ms heartbeat (the PC re-centres the pad if it hears nothing for 1 s). Stops in background.
  LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      var last: PadState? = null
      var lastAt = 0L
      while (true) {
        val now = SystemClock.uptimeMillis()
        val st = pad.snapshot()
        if (st != last || now - lastAt >= 200) {
          conn.gamepad(st)
          last = st
          lastAt = now
        }
        kotlinx.coroutines.withTimeoutOrNull(200L) { pad.awaitChange() }
        delay(4)
      }
    }
  }

  TiltSensor(enabled = s.tiltSteering) { pad.tilt = it }

  Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    BoxWithConstraints(
      Modifier.fillMaxSize()
        .windowInsetsPadding(WindowInsets.displayCutout)
        .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
      val density = LocalDensity.current
      val w = constraints.maxWidth.toFloat()
      val h = constraints.maxHeight.toFloat()
      val minPx = with(density) { MinPiece.toPx() }
      val ready = w > 0f && h > 0f && constraints.hasBoundedWidth && constraints.hasBoundedHeight
      val aspect = if (ready) w / h else 2f

      if (ready) Piece.entries.forEach { p ->
        key(p) {
          val spot = clampSpot(p, defaultSpot(p, aspect), w, h, minPx)
          val pw = spot.size * h * p.aspect
          val ph = spot.size * h
          val left = spot.x * w - pw / 2f
          val top = spot.y * h - ph / 2f
          val wDp = with(density) { pw.toDp() }
          val hDp = with(density) { ph.toDp() }
          Box(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }.size(wDp, hDp)) {
            PieceContent(p, pad, hDp)
          }
        }
      }

      PlayChrome(
        Modifier.align(Alignment.TopCenter), state, player,
        onExit = onExit,
      )
    }

    if (state is LinkState.Online && caps and Proto.CAP_GAMEPAD == 0 && !hideWarning) {
      Card(Modifier.align(Alignment.Center).widthIn(max = 420.dp).padding(16.dp)) {
        Column(Modifier.padding(20.dp)) {
          Text("The PC needs a gamepad driver", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          Spacer(Modifier.height(8.dp))
          Text(
            "Right-click the Pair Up tray icon → \"Gamepad: install driver\".",
            style = MaterialTheme.typography.bodyMedium,
          )
          Spacer(Modifier.height(16.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onExit) { Text("Close gamepad") }
            TextButton(onClick = { hideWarning = true }) { Text("Hide this message") }
          }
        }
      }
    }
  }
}

@Composable
internal fun PieceContent(p: Piece, pad: Pad, height: Dp, consumeTouch: Boolean = false) {
  val fill = Modifier.fillMaxSize()
  when (p) {
    Piece.LT -> Shoulder("LT", true, height, fill, consumeTouch, onDown = { pad.lt = 255; pad.nudge() }, onUp = { pad.lt = 0; pad.nudge() })
    Piece.LB -> Shoulder("LB", false, height, fill, consumeTouch, onDown = { pad.set(PadButton.LB, true) }, onUp = { pad.set(PadButton.LB, false) })
    Piece.RB -> Shoulder("RB", false, height, fill, consumeTouch, onDown = { pad.set(PadButton.RB, true) }, onUp = { pad.set(PadButton.RB, false) })
    Piece.RT -> Shoulder("RT", true, height, fill, consumeTouch, onDown = { pad.rt = 255; pad.nudge() }, onUp = { pad.rt = 0; pad.nudge() })
    Piece.LS -> Stick("Left stick", fill, onMove = { x, y -> pad.lx = x; pad.ly = y; pad.nudge() }, onPress = { pad.set(PadButton.L3, it) })
    Piece.RS -> Stick("Right stick", fill, onMove = { x, y -> pad.rx = x; pad.ry = y; pad.nudge() }, onPress = { pad.set(PadButton.R3, it) })
    Piece.DPAD -> DPad(height, fill, pad)
    Piece.Y -> FaceButton("Y", Color(0xFFEAB308), Color(0xFF0B1120), PadButton.Y, pad, height, fill, consumeTouch)
    Piece.X -> FaceButton("X", Color(0xFF2563EB), Color.White, PadButton.X, pad, height, fill, consumeTouch)
    Piece.B -> FaceButton("B", Color(0xFFDC2626), Color.White, PadButton.B, pad, height, fill, consumeTouch)
    Piece.A -> FaceButton("A", Color(0xFF16A34A), Color.White, PadButton.A, pad, height, fill, consumeTouch)
    Piece.BACK -> SmallPadButton("View", Icons.Filled.FilterNone, PadButton.BACK, pad, height, fill, consumeTouch)
    Piece.GUIDE -> SmallPadButton("Xbox", Icons.Filled.SportsEsports, PadButton.GUIDE, pad, height, fill, consumeTouch)
    Piece.START -> SmallPadButton("Menu", Icons.Filled.Menu, PadButton.START, pad, height, fill, consumeTouch)
  }
}

@Composable
private fun RoundIcon(icon: ImageVector, description: String, active: Boolean = false, onClick: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  Surface(
    onClick = onClick, shape = CircleShape,
    color = if (active) cs.primary else cs.surfaceContainerHigh,
    border = BorderStroke(1.dp, if (active) Color.Transparent else Jn.Border),
    modifier = Modifier.size(40.dp),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(icon, description, Modifier.size(20.dp), tint = if (active) cs.onPrimary else cs.onSurface)
    }
  }
}

/** Exit and tilt steering, the link dot and player number. */
@Composable
private fun PlayChrome(
  modifier: Modifier,
  state: LinkState,
  player: Int,
  onExit: () -> Unit,
) {
  val tilt = settings().tiltSteering
  Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      RoundIcon(Icons.Filled.Close, "Exit gamepad", onClick = onExit)
      RoundIcon(
        Icons.Filled.ScreenRotation, if (tilt) "Tilt steering on" else "Tilt steering off", active = tilt,
        onClick = { app.prefs.update { it.copy(tiltSteering = !it.tiltSteering) } },
      )
    }
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
      StatusDot(state, 8.dp)
      // Player number from the PC (up to 4 phones play at once).
      when (player) {
        in 1..4 -> Text("  P$player", fontFamily = com.pairup.app.ui.dotFamily(), fontSize = 18.sp, color = Jn.White)
        5 -> Text("  4 CONTROLLERS IN USE", style = MaterialTheme.typography.labelSmall, color = Jn.Red)
      }
    }
  }
}

@Composable
private fun Shoulder(label: String, trigger: Boolean, height: Dp, modifier: Modifier, consumeTouch: Boolean = false, onDown: () -> Unit, onUp: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  val r = height * 0.38f
  HoldButton(
    onDown, { onUp() }, modifier,
    description = if (trigger) "$label trigger" else "$label bumper",
    releaseOnExit = false,
    consumeTouch = consumeTouch,
    shape = if (trigger) RoundedCornerShape(topStart = r, topEnd = r, bottomStart = r / 2, bottomEnd = r / 2) else RoundedCornerShape(r / 2),
    color = if (trigger) cs.primaryContainer else cs.surfaceContainerHigh,
  ) { pressed ->
    Text(label, fontWeight = FontWeight.Bold, fontSize = (height.value * 0.34f).coerceIn(11f, 24f).sp,
      color = if (pressed) cs.onPrimary else if (trigger) cs.onPrimaryContainer else cs.onSurface)
  }
}

@Composable
private fun SmallPadButton(label: String, icon: ImageVector, bit: Int, pad: Pad, size: Dp, modifier: Modifier, consumeTouch: Boolean = false) {
  HoldButton(
    { pad.set(bit, true) }, { pad.set(bit, false) }, modifier,
    description = "$label button", releaseOnExit = false, consumeTouch = consumeTouch, shape = CircleShape,
  ) { Icon(icon, null, Modifier.size((size * 0.42f).coerceIn(14.dp, 32.dp))) }
}

@Composable
private fun FaceButton(label: String, color: Color, ink: Color, bit: Int, pad: Pad, size: Dp, modifier: Modifier, consumeTouch: Boolean = false) {
  val font = (size.value * 0.4f).coerceIn(12f, 40f)
  HoldButton(
    { pad.set(bit, true) }, { pad.set(bit, false) }, modifier,
    description = "$label button",
    releaseOnExit = false,
    consumeTouch = consumeTouch,
    shape = CircleShape,
    color = color.copy(alpha = 0.85f),
    pressedColor = color,
  ) { pressed ->
    Text(label, color = ink, fontWeight = FontWeight.Black, fontSize = (if (pressed) font * 1.08f else font).sp)
  }
}

/**
 * One touch area for the whole D-pad: the direction follows the thumb, so diagonals and
 * rolling from Up to Right work like a real D-pad.
 */
@Composable
private fun DPad(size: Dp, modifier: Modifier, pad: Pad) {
  val haptic by rememberUpdatedState(rememberHaptic())
  var bits by remember { mutableIntStateOf(0) }
  val all = PadButton.UP or PadButton.DOWN or PadButton.LEFT or PadButton.RIGHT
  fun apply(new: Int) {
    if (new != bits) {
      if (new and bits.inv() != 0) haptic()
      bits = new
      pad.buttons = (pad.buttons and all.inv()) or new
      pad.nudge()
    }
  }
  val idle = MaterialTheme.colorScheme.surfaceContainerHigh
  val active = MaterialTheme.colorScheme.primary
  Box(
    modifier
      .semantics { contentDescription = "D-pad. Slide your thumb to press directions, including diagonals." }
      .pointerInput(Unit) {
        awaitEachGesture {
          val first = awaitFirstDown(requireUnconsumed = false)
          first.consume()
          fun dir(p: Offset): Int {
            val c = Offset(this.size.width / 2f, this.size.height / 2f)
            val d = p - c
            if (hypot(d.x, d.y) < this.size.width * 0.12f) return 0
            val deg = Math.toDegrees(atan2(-d.y, d.x).toDouble()).let { if (it < 0) it + 360 else it }
            val sector = ((deg + 22.5) / 45).toInt() % 8 // 0 = right, counter-clockwise
            return when (sector) {
              0 -> PadButton.RIGHT
              1 -> PadButton.RIGHT or PadButton.UP
              2 -> PadButton.UP
              3 -> PadButton.UP or PadButton.LEFT
              4 -> PadButton.LEFT
              5 -> PadButton.LEFT or PadButton.DOWN
              6 -> PadButton.DOWN
              else -> PadButton.DOWN or PadButton.RIGHT
            }
          }
          try {
            apply(dir(first.position))
            while (true) {
              val e = awaitPointerEvent()
              val c = e.changes.firstOrNull { it.id == first.id } ?: break
              if (!c.pressed) break
              apply(dir(c.position))
              c.consume()
            }
          } finally {
            apply(0)
          }
        }
      },
  ) {
    Canvas(Modifier.fillMaxSize()) {
      val w = this.size.minDimension
      val arm = w / 3
      val r = CornerRadius(min(10.dp.toPx(), arm / 3))
      fun armColor(bit: Int) = if (bits and bit != 0) active else idle
      drawRoundRect(armColor(PadButton.UP), Offset(arm, 0f), Size(arm, arm * 1.15f), r)
      drawRoundRect(armColor(PadButton.DOWN), Offset(arm, w - arm * 1.15f), Size(arm, arm * 1.15f), r)
      drawRoundRect(armColor(PadButton.LEFT), Offset(0f, arm), Size(arm * 1.15f, arm), r)
      drawRoundRect(armColor(PadButton.RIGHT), Offset(w - arm * 1.15f, arm), Size(arm * 1.15f, arm), r)
      drawRect(idle, Offset(arm, arm), Size(arm, arm))
    }
    val tint = MaterialTheme.colorScheme.onSurface
    val icon = Modifier.size((size / 6).coerceIn(14.dp, 36.dp))
    Icon(Icons.Filled.KeyboardArrowUp, null, icon.align(Alignment.TopCenter).offset(y = size / 12), tint = tint)
    Icon(Icons.Filled.KeyboardArrowDown, null, icon.align(Alignment.BottomCenter).offset(y = -size / 12), tint = tint)
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, icon.align(Alignment.CenterStart).offset(x = size / 12), tint = tint)
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, icon.align(Alignment.CenterEnd).offset(x = -size / 12), tint = tint)
  }
}

/** Analog stick. Output is -1..1 (up is positive, like XInput); returns to centre on release. */
@Composable
private fun Stick(name: String, modifier: Modifier, onMove: (Float, Float) -> Unit, onPress: (Boolean) -> Unit) {
  var knob by remember { mutableStateOf(Offset.Zero) }
  val move by rememberUpdatedState(onMove)
  val press by rememberUpdatedState(onPress)
  val haptic by rememberUpdatedState(rememberHaptic())
  val base = MaterialTheme.colorScheme.surfaceContainerHigh
  val ring = MaterialTheme.colorScheme.outlineVariant
  val knobColor = MaterialTheme.colorScheme.primary
  var lastTapUp by remember { mutableLongStateOf(0L) }
  var clicked by remember { mutableStateOf(false) }

  Canvas(
    modifier
      .semantics { contentDescription = "$name. Drag to move. Double-tap and hold to click it." }
      .pointerInput(Unit) {
        awaitEachGesture {
          val radius = min(this.size.width, this.size.height) / 2f // read per gesture: stays right after a resize
          val center = Offset(this.size.width / 2f, this.size.height / 2f)
          val max = radius * 0.8f
          val down = awaitFirstDown(requireUnconsumed = false)
          down.consume()
          // Double-TAP and hold = press the stick (L3/R3). A thumb that lifts and comes back
          // after moving the stick doesn't count, so it won't click by accident mid-game.
          clicked = down.uptimeMillis - lastTapUp < 280
          if (clicked) { press(true); haptic() }
          var travel = 0f
          var upAt = down.uptimeMillis
          fun update(pos: Offset) {
            var d = pos - center
            val len = hypot(d.x, d.y)
            if (len > max && len > 0f) d = d * (max / len)
            knob = d
            val nx = d.x / max
            val ny = -d.y / max
            // Small dead zone so a resting thumb doesn't drift.
            if (hypot(nx, ny) < 0.08f) move(0f, 0f) else move(nx, ny)
          }
          try {
            update(down.position)
            var lastPos = down.position
            while (true) {
              val ev = awaitPointerEvent()
              val c = ev.changes.firstOrNull { it.id == down.id } ?: break
              if (!c.pressed) {
                upAt = c.uptimeMillis
                break
              }
              travel += (c.position - lastPos).getDistance()
              lastPos = c.position
              update(c.position)
              c.consume()
            }
          } finally {
            knob = Offset.Zero
            move(0f, 0f)
            if (clicked) { press(false); clicked = false }
          }
          val wasTap = upAt - down.uptimeMillis < 200 && travel < 12.dp.toPx()
          lastTapUp = if (wasTap) upAt else 0L
        }
      },
  ) {
    val r = this.size.minDimension / 2f
    drawCircle(base, r)
    drawCircle(ring, r * 0.8f, style = Stroke(width = 2.dp.toPx()))
    drawCircle(knobColor.copy(alpha = if (clicked) 1f else 0.85f), r * 0.32f, center + knob)
  }
}

/** Reads the gravity sensor while the app is visible and reports steering from -1 (left) to 1 (right). */
@Composable
internal fun TiltSensor(enabled: Boolean, onTilt: (Float) -> Unit) {
  val context = LocalContext.current
  val view = LocalView.current
  val report by rememberUpdatedState(onTilt)
  LifecycleStartEffect(enabled) {
    if (!enabled) {
      report(0f)
      return@LifecycleStartEffect onStopOrDispose {}
    }
    val sm = context.getSystemService(SensorManager::class.java)
    val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val listener = object : SensorEventListener {
      override fun onSensorChanged(e: SensorEvent) {
        // In landscape the "steering wheel" axis is the device's Y axis.
        val sign = if (view.display?.rotation == ViewSurface.ROTATION_270) -1f else 1f
        val g = (e.values[1] / SensorManager.GRAVITY_EARTH) * sign
        val v = (g * 1.8f).coerceIn(-1f, 1f)
        report(if (abs(v) < 0.05f) 0f else v)
      }
      override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
    onStopOrDispose {
      sm?.unregisterListener(listener)
      report(0f)
    }
  }
}

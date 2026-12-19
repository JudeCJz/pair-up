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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.PadButton
import com.pcremote.app.net.PadState
import com.pcremote.app.net.Proto
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Slider
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import com.pcremote.app.ui.HoldButton
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.PcRemoteTheme
import com.pcremote.app.ui.StatusDot
import com.pcremote.app.ui.app
import com.pcremote.app.ui.rememberHaptic
import com.pcremote.app.ui.settings
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.atan2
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

private val MinTouch = 48.dp

@Composable
fun GamepadScreen(onExit: () -> Unit) {
  // Always dark, like a real controller, and so the coloured A/B/X/Y stay readable.
  PcRemoteTheme(theme = 2) { GamepadContent(onExit) }
}

@Composable
private fun GamepadContent(onExit: () -> Unit) {
  val activity = LocalActivity.current
  val view = LocalView.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val conn = app.conn
  val state by conn.state.collectAsState()
  val caps by conn.caps.collectAsState()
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

  // Sends state at most 60 times a second when it changes, and every 200 ms anyway as a
  // heartbeat (the PC re-centres the pad if it hears nothing for 1 s). Stops in the background.
  LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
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
  }

  TiltSensor(enabled = s.tiltSteering) { pad.tilt = it }

  var editing by rememberSaveable { mutableStateOf(false) }
  var layout by remember { mutableStateOf(PadLayoutStore.load()) }
  var selected by remember { mutableStateOf<String?>(null) }
  var area by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
  val player by conn.player.collectAsState()

  Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).onSizeChanged { area = it }) {
    Row(
      Modifier.fillMaxSize()
        .windowInsetsPadding(WindowInsets.displayCutout)
        .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
      // Every control group can be moved and resized in edit mode; positions are saved.
      @Composable
      fun Group(id: String, modifier: Modifier, content: @Composable () -> Unit) = Editable(
        item = layout[id] ?: PadItem(), editing = editing, selected = selected == id, area = area, modifier = modifier,
        onSelect = { selected = id },
        onMove = { dx, dy ->
          val it = layout[id] ?: PadItem()
          layout = layout + (id to it.copy(dx = (it.dx + dx).coerceIn(-0.6f, 0.6f), dy = (it.dy + dy).coerceIn(-0.6f, 0.6f)))
        },
        content = content,
      )

      // Left side: LT/LB, left stick (outer, top), D-pad (inner, bottom)
      Column(Modifier.weight(1f).fillMaxHeight()) {
        Group("lsh", Modifier.fillMaxWidth()) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Shoulder("LT", trigger = true, Modifier.weight(1f), onDown = { pad.lt = 255 }, onUp = { pad.lt = 0 })
            Shoulder("LB", trigger = false, Modifier.weight(1f), onDown = { pad.set(PadButton.LB, true) }, onUp = { pad.set(PadButton.LB, false) })
          }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
          val stick = min(maxHeight * 0.5f, maxWidth * 0.6f)
          val dpad = max(min(maxHeight * 0.6f, maxWidth * 0.72f), MinTouch * 3)
          Group("ls", Modifier.align(Alignment.TopStart)) {
            Stick("Left stick", stick, Modifier, onMove = { x, y -> pad.lx = x; pad.ly = y }, onPress = { pad.set(PadButton.L3, it) })
          }
          Group("dp", Modifier.align(Alignment.BottomEnd)) { DPad(dpad, Modifier, pad) }
        }
      }

      Center(
        Modifier.width(176.dp).fillMaxHeight(), pad, state, player, onExit,
        editing = editing,
        selectedScale = selected?.let { (layout[it] ?: PadItem()).scale },
        onEdit = { editing = true; selected = null },
        onScale = { v -> selected?.let { id -> layout = layout + (id to (layout[id] ?: PadItem()).copy(scale = v)) } },
        onReset = { layout = emptyMap(); selected = null },
        onDone = { PadLayoutStore.save(layout); editing = false; selected = null },
      )

      // Right side: RB/RT, face buttons (outer, top), right stick (inner, bottom)
      Column(Modifier.weight(1f).fillMaxHeight()) {
        Group("rsh", Modifier.fillMaxWidth()) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Shoulder("RB", trigger = false, Modifier.weight(1f), onDown = { pad.set(PadButton.RB, true) }, onUp = { pad.set(PadButton.RB, false) })
            Shoulder("RT", trigger = true, Modifier.weight(1f), onDown = { pad.rt = 255 }, onUp = { pad.rt = 0 })
          }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
          val face = max(min(maxHeight * 0.6f, maxWidth * 0.72f), MinTouch * 3)
          val stick = min(maxHeight * 0.5f, maxWidth * 0.6f)
          Group("face", Modifier.align(Alignment.TopEnd)) { FaceButtons(face, Modifier, pad) }
          Group("rs", Modifier.align(Alignment.BottomStart)) {
            Stick("Right stick", stick, Modifier, onMove = { x, y -> pad.rx = x; pad.ry = y }, onPress = { pad.set(PadButton.R3, it) })
          }
        }
      }
    }

    if (state is LinkState.Online && caps and Proto.CAP_GAMEPAD == 0 && !hideWarning) {
      Card(Modifier.align(Alignment.Center).widthIn(max = 420.dp).padding(16.dp)) {
        Column(Modifier.padding(20.dp)) {
          Text("The PC needs a gamepad driver", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          Spacer(Modifier.height(8.dp))
          Text(
            "Right-click the PC Remote tray icon → \"Gamepad: install driver\".",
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

/** Saved position / size of one control group, as fractions of the screen. */
private data class PadItem(val dx: Float = 0f, val dy: Float = 0f, val scale: Float = 1f)

/** Custom gamepad layout, kept on the phone: "id:dx,dy,scale;…". */
private object PadLayoutStore {
  private fun sp() = app.getSharedPreferences("gamepad_layout", android.content.Context.MODE_PRIVATE)
  fun load(): Map<String, PadItem> = sp().getString("layout", "").orEmpty().split(';').mapNotNull { e ->
    val (id, v) = e.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
    val n = v.split(',').mapNotNull { it.toFloatOrNull() }.takeIf { it.size == 3 } ?: return@mapNotNull null
    id to PadItem(n[0], n[1], n[2])
  }.toMap()
  fun save(m: Map<String, PadItem>) =
    sp().edit().putString("layout", m.entries.joinToString(";") { "${it.key}:${it.value.dx},${it.value.dy},${it.value.scale}" }).apply()
}

/** A control group that can be dragged and resized in edit mode (and plays normally otherwise). */
@Composable
private fun Editable(
  item: PadItem,
  editing: Boolean,
  selected: Boolean,
  area: androidx.compose.ui.unit.IntSize,
  modifier: Modifier,
  onSelect: () -> Unit,
  onMove: (Float, Float) -> Unit,
  content: @Composable () -> Unit,
) {
  val move by rememberUpdatedState(onMove)
  val select by rememberUpdatedState(onSelect)
  val scale by rememberUpdatedState(item.scale)
  Box(
    modifier
      .offset { androidx.compose.ui.unit.IntOffset((item.dx * area.width).toInt(), (item.dy * area.height).toInt()) }
      .graphicsLayer { scaleX = item.scale; scaleY = item.scale },
  ) {
    content()
    if (editing) {
      Box(
        Modifier.matchParentSize()
          .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
          .border(2.dp, if (selected) Jn.Red else Jn.Muted, RoundedCornerShape(12.dp))
          .pointerInput(Unit) {
            // Deltas arrive in the scaled layer's own units: scale them back to screen pixels.
            detectDragGestures(onDragStart = { select() }) { c, d ->
              c.consume()
              if (area.width > 0) move(d.x * scale / area.width, d.y * scale / area.height)
            }
          }
          .pointerInput(Unit) { detectTapGestures { select() } },
      )
    }
  }
}

@Composable
private fun Center(
  modifier: Modifier,
  pad: Pad,
  state: LinkState,
  player: Int,
  onExit: () -> Unit,
  editing: Boolean,
  selectedScale: Float?,
  onEdit: () -> Unit,
  onScale: (Float) -> Unit,
  onReset: () -> Unit,
  onDone: () -> Unit,
) {
  Column(modifier.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    if (editing) {
      // Edit panel: pick a group (tap / drag it), size it here.
      Spacer(Modifier.height(8.dp))
      Text("EDIT LAYOUT", style = MaterialTheme.typography.titleSmall, color = Jn.White)
      Spacer(Modifier.height(12.dp))
      if (selectedScale != null) {
        Text("SIZE", style = MaterialTheme.typography.labelSmall, color = Jn.Muted)
        Slider(value = selectedScale, onValueChange = onScale, valueRange = 0.6f..1.6f)
      } else {
        Text("Drag a control to move it. Tap one to resize it.", style = MaterialTheme.typography.bodySmall, color = Jn.Muted, textAlign = TextAlign.Center)
      }
      Spacer(Modifier.weight(1f))
      TextButton(onClick = onReset) { Text("Reset") }
      Button(onClick = onDone) { Text("Done") }
      Spacer(Modifier.height(8.dp))
      return@Column
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Surface(onClick = onExit, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(44.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Close, "Exit gamepad", Modifier.size(20.dp)) }
      }
      Surface(onClick = onEdit, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(44.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Edit, "Edit layout", Modifier.size(20.dp)) }
      }
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
      StatusDot(state, 8.dp)
      // Player number from the PC (up to 4 phones play at once).
      when (player) {
        in 1..4 -> Text("  P$player", fontFamily = com.pcremote.app.ui.dotFamily(), fontSize = 20.sp, color = Jn.White)
        5 -> Text("  4 CONTROLLERS IN USE", style = MaterialTheme.typography.labelSmall, color = Jn.Red)
      }
    }
    Spacer(Modifier.weight(1f))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      SmallPadButton("View", Icons.Filled.FilterNone, PadButton.BACK, pad, 48.dp)
      SmallPadButton("Xbox", Icons.Filled.SportsEsports, PadButton.GUIDE, pad, 56.dp)
      SmallPadButton("Menu", Icons.Filled.Menu, PadButton.START, pad, 48.dp)
    }
    Spacer(Modifier.weight(1f))
    val tilt = settings().tiltSteering
    Surface(
      onClick = { app.prefs.update { it.copy(tiltSteering = !it.tiltSteering) } },
      shape = CircleShape,
      color = if (tilt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
      modifier = Modifier.size(48.dp),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.ScreenRotation, if (tilt) "Tilt steering on" else "Tilt steering off",
          tint = if (tilt) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
      }
    }

  }
}

@Composable
private fun Shoulder(label: String, trigger: Boolean, modifier: Modifier, onDown: () -> Unit, onUp: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  HoldButton(
    onDown, { onUp() }, modifier.height(MinTouch),
    description = if (trigger) "$label trigger" else "$label bumper",
    releaseOnExit = false,
    shape = if (trigger) RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 8.dp, bottomEnd = 8.dp) else RoundedCornerShape(10.dp),
    color = if (trigger) cs.primaryContainer else cs.surfaceContainerHigh,
  ) { pressed ->
    Text(label, fontWeight = FontWeight.Bold, color = if (pressed) cs.onPrimary else if (trigger) cs.onPrimaryContainer else cs.onSurface)
  }
}

@Composable
private fun SmallPadButton(label: String, icon: ImageVector, bit: Int, pad: Pad, size: Dp) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    HoldButton(
      { pad.set(bit, true) }, { pad.set(bit, false) }, Modifier.size(size),
      description = "$label button", releaseOnExit = false, shape = CircleShape,
    ) { Icon(icon, null, Modifier.size(20.dp)) }
  }
}

@Composable
private fun FaceButtons(size: Dp, modifier: Modifier, pad: Pad) {
  val b = size / 3
  Box(modifier.size(size)) {
    FaceButton("Y", Color(0xFFEAB308), Color(0xFF0B1120), PadButton.Y, pad, Modifier.size(b).align(Alignment.TopCenter))
    FaceButton("X", Color(0xFF2563EB), Color.White, PadButton.X, pad, Modifier.size(b).align(Alignment.CenterStart))
    FaceButton("B", Color(0xFFDC2626), Color.White, PadButton.B, pad, Modifier.size(b).align(Alignment.CenterEnd))
    FaceButton("A", Color(0xFF16A34A), Color.White, PadButton.A, pad, Modifier.size(b).align(Alignment.BottomCenter))
  }
}

@Composable
private fun FaceButton(label: String, color: Color, ink: Color, bit: Int, pad: Pad, modifier: Modifier) {
  HoldButton(
    { pad.set(bit, true) }, { pad.set(bit, false) }, modifier,
    description = "$label button",
    releaseOnExit = false,
    shape = CircleShape,
    color = color.copy(alpha = 0.85f),
    pressedColor = color,
  ) { pressed ->
    Text(label, color = ink, fontWeight = FontWeight.Black, fontSize = if (pressed) 24.sp else 22.sp)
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
    }
  }
  val idle = MaterialTheme.colorScheme.surfaceContainerHigh
  val active = MaterialTheme.colorScheme.primary
  Box(
    modifier
      .size(size)
      .semantics { contentDescription = "D-pad. Slide your thumb to press directions, including diagonals." }
      .pointerInput(Unit) {
        awaitEachGesture {
          val first = awaitFirstDown(requireUnconsumed = false)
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
      val w = this.size.width
      val arm = w / 3
      val r = CornerRadius(10.dp.toPx())
      fun armColor(bit: Int) = if (bits and bit != 0) active else idle
      drawRoundRect(armColor(PadButton.UP), Offset(arm, 0f), Size(arm, arm * 1.15f), r)
      drawRoundRect(armColor(PadButton.DOWN), Offset(arm, w - arm * 1.15f), Size(arm, arm * 1.15f), r)
      drawRoundRect(armColor(PadButton.LEFT), Offset(0f, arm), Size(arm * 1.15f, arm), r)
      drawRoundRect(armColor(PadButton.RIGHT), Offset(w - arm * 1.15f, arm), Size(arm * 1.15f, arm), r)
      drawRect(idle, Offset(arm, arm), Size(arm, arm))
    }
    val tint = MaterialTheme.colorScheme.onSurface
    Icon(Icons.Filled.KeyboardArrowUp, null, Modifier.align(Alignment.TopCenter).padding(top = size / 10), tint = tint)
    Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.align(Alignment.BottomCenter).padding(bottom = size / 10), tint = tint)
    Icon(Icons.Filled.KeyboardArrowLeft, null, Modifier.align(Alignment.CenterStart).padding(start = size / 10), tint = tint)
    Icon(Icons.Filled.KeyboardArrowRight, null, Modifier.align(Alignment.CenterEnd).padding(end = size / 10), tint = tint)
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
  var lastTapUp by remember { mutableLongStateOf(0L) }
  var clicked by remember { mutableStateOf(false) }

  Canvas(
    modifier
      .size(size)
      .semantics { contentDescription = "$name. Drag to move. Double-tap and hold to click it." }
      .pointerInput(Unit) {
        awaitEachGesture {
          val radius = this.size.width / 2f // read per gesture: stays right after a resize
          val center = Offset(radius, radius)
          val max = radius * 0.8f
          val down = awaitFirstDown(requireUnconsumed = false)
          // Double-TAP and hold = press the stick (L3/R3). A thumb that lifts and comes back
          // after moving the stick doesn't count, so it won't click by accident mid-game.
          clicked = down.uptimeMillis - lastTapUp < 280
          if (clicked) { press(true); haptic() }
          var travel = 0f
          var upAt = down.uptimeMillis
          fun update(pos: Offset) {
            var d = pos - center
            val len = hypot(d.x, d.y)
            if (len > max) d = d * (max / len)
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
private fun TiltSensor(enabled: Boolean, onTilt: (Float) -> Unit) {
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

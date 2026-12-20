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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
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
import com.pcremote.app.data.GamepadProfiles
import com.pcremote.app.data.GamepadProfilesState
import com.pcremote.app.data.PieceSpot
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.PadButton
import com.pcremote.app.net.PadState
import com.pcremote.app.net.Proto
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

  fun clear() {
    buttons = 0; lt = 0; rt = 0; lx = 0f; ly = 0f; rx = 0f; ry = 0f
  }

  fun snapshot(): PadState {
    fun axis(v: Float) = (v.coerceIn(-1f, 1f) * 32767).toInt()
    val steer = if (tiltOn && lx == 0f && ly == 0f) tilt else lx
    return PadState(buttons, lt, rt, axis(steer), axis(ly), axis(rx), axis(ry))
  }
}

/**
 * Every piece of the controller that can be moved and resized on its own (v1.4.1).
 * [aspect] = width / height; [minSize]..[maxSize] = height as a fraction of the pad area's height.
 */
private enum class Piece(val id: String, val title: String, val aspect: Float, val minSize: Float, val maxSize: Float, val round: Boolean) {
  LT("lt", "LT trigger", 2f, 0.10f, 0.32f, false),
  LB("lb", "LB bumper", 2f, 0.10f, 0.32f, false),
  RB("rb", "RB bumper", 2f, 0.10f, 0.32f, false),
  RT("rt", "RT trigger", 2f, 0.10f, 0.32f, false),
  LS("ls", "Left stick", 1f, 0.22f, 0.80f, true),
  DPAD("dp", "D-pad", 1f, 0.24f, 0.80f, false),
  Y("y", "Y button", 1f, 0.10f, 0.40f, true),
  X("x", "X button", 1f, 0.10f, 0.40f, true),
  B("b", "B button", 1f, 0.10f, 0.40f, true),
  A("a", "A button", 1f, 0.10f, 0.40f, true),
  RS("rs", "Right stick", 1f, 0.22f, 0.80f, true),
  BACK("back", "View button", 1f, 0.09f, 0.30f, true),
  GUIDE("guide", "Xbox button", 1f, 0.09f, 0.30f, true),
  START("start", "Menu button", 1f, 0.09f, 0.30f, true),
}

/** Smallest piece on screen, whatever the saved fraction says. */
private val MinPiece = 32.dp

/**
 * Default layout for a pad area of [aspect] = width / height. Positions are worked out in units of
 * the area's height from the left edge, right edge or centre, so it fits any phone shape.
 */
private fun defaultSpot(p: Piece, aspect: Float): PieceSpot {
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

/** Allowed heights (fraction of [h]) for [p] in a [w] x [h] px area. */
private fun sizeRange(p: Piece, w: Float, h: Float, minPx: Float): ClosedFloatingPointRange<Float> {
  val hi = min(p.maxSize, min(1f, w / (h * p.aspect)))
  val lo = min(max(p.minSize, minPx / h), hi)
  return lo..hi
}

/** Clamps size to the piece's range and the centre so the whole piece stays inside the area. */
private fun clampSpot(p: Piece, s: PieceSpot, w: Float, h: Float, minPx: Float): PieceSpot {
  val size = s.size.coerceIn(sizeRange(p, w, h, minPx))
  val hw = size * h * p.aspect / 2f / w
  val hh = size / 2f
  return PieceSpot(s.x.coerceIn(hw, max(hw, 1f - hw)), s.y.coerceIn(hh, max(hh, 1f - hh)), size)
}

/**
 * 1.4.0 saved groups ("lsh" = LT+LB, "rsh" = RB+RT, "face" = A/B/X/Y, sticks, D-pad) as
 * [dx, dy, scale]; turned into per-piece spots around the new defaults.
 */
private fun convertLegacy(groups: Map<String, FloatArray>, w: Float, h: Float, minPx: Float): Map<String, PieceSpot> {
  val aspect = w / h
  val members = mapOf(
    "lsh" to listOf(Piece.LT, Piece.LB), "rsh" to listOf(Piece.RB, Piece.RT),
    "ls" to listOf(Piece.LS), "dp" to listOf(Piece.DPAD), "rs" to listOf(Piece.RS),
    "face" to listOf(Piece.Y, Piece.X, Piece.B, Piece.A),
  )
  val out = HashMap<String, PieceSpot>()
  for ((g, v) in groups) {
    val list = members[g] ?: continue
    val dx = v[0].coerceIn(-0.6f, 0.6f)
    val dy = v[1].coerceIn(-0.6f, 0.6f)
    val sc = v[2].coerceIn(0.6f, 1.6f)
    if (dx == 0f && dy == 0f && sc == 1f) continue // untouched: keep the adaptive default
    val defs = list.map { defaultSpot(it, aspect) }
    val cx = defs.map { it.x * w }.average().toFloat()
    val cy = defs.map { it.y * h }.average().toFloat()
    list.forEachIndexed { i, p ->
      val d = defs[i]
      val x = (cx + (d.x * w - cx) * sc) / w + dx
      val y = (cy + (d.y * h - cy) * sc) / h + dy
      out[p.id] = clampSpot(p, PieceSpot(x, y, d.size * sc), w, h, minPx)
    }
  }
  return out
}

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
  val player by conn.player.collectAsState()
  val pad = remember { Pad() }
  val s = settings()
  pad.tiltOn = s.tiltSteering
  var hideWarning by remember { mutableStateOf(false) }

  val profiles by GamepadProfiles.state.collectAsState()
  val profile = profiles.current
  var editing by rememberSaveable { mutableStateOf(false) }
  val editingNow by rememberUpdatedState(editing)
  // Working copy of the current profile's layout; written back when a gesture ends.
  var spots by remember(profile.id) { mutableStateOf(profile.spots) }
  var selected by remember { mutableStateOf<Piece?>(null) }
  var barAtBottom by rememberSaveable { mutableStateOf(false) }
  var showProfiles by remember { mutableStateOf(false) }
  var confirmReset by remember { mutableStateOf(false) }

  fun persist() = GamepadProfiles.saveSpots(profile.id, spots)
  fun finishEditing() { persist(); editing = false; selected = null }

  BackHandler(onBack = onExit)
  BackHandler(enabled = editing) { finishEditing() }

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

  // Editing never plays: whatever was held is let go, and only a neutral pad is sent.
  LaunchedEffect(editing) { if (editing) pad.clear() }

  // Sends state at most 60 times a second when it changes, and every 200 ms anyway as a
  // heartbeat (the PC re-centres the pad if it hears nothing for 1 s). Stops in the background.
  LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      var last: PadState? = null
      var lastAt = 0L
      val neutral = PadState()
      while (true) {
        val now = SystemClock.uptimeMillis()
        val st = if (editingNow) neutral else pad.snapshot()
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

      fun spotOf(p: Piece): PieceSpot = clampSpot(p, spots[p.id] ?: defaultSpot(p, aspect), w, h, minPx)
      fun change(p: Piece, pan: Offset, zoom: Float) {
        val cur = spotOf(p)
        spots = spots + (p.id to clampSpot(p, PieceSpot(cur.x + pan.x / w, cur.y + pan.y / h, cur.size * zoom), w, h, minPx))
      }
      val spotOfNow by rememberUpdatedState(::spotOf)
      val changeNow by rememberUpdatedState(::change)
      val persistNow by rememberUpdatedState(::persist)

      // 1.4.0 layout -> Default profile, once, now that the real pad shape is known.
      if (ready) LaunchedEffect(Unit) {
        GamepadProfiles.takeLegacy()?.let { (id, groups) ->
          val conv = convertLegacy(groups, w, h, minPx)
          if (conv.isNotEmpty()) {
            GamepadProfiles.saveSpots(id, conv)
            if (id == GamepadProfiles.state.value.currentId) spots = conv
          }
        }
      }

      if (ready) Piece.entries.forEach { p ->
        key(p) {
          val spot = spotOf(p)
          val pw = spot.size * h * p.aspect
          val ph = spot.size * h
          val left = spot.x * w - pw / 2f
          val top = spot.y * h - ph / 2f
          val wDp = with(density) { pw.toDp() }
          val hDp = with(density) { ph.toDp() }
          Box(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }.size(wDp, hDp)) {
            PieceContent(p, pad, hDp)
            if (editing) EditOverlay(p, selected == p)
          }
        }
      }

      // Edit mode gesture layer in fixed parent coordinates (above pieces so PieceContent never
      // steals touches, and below EditBar so toolbar controls always work).
      if (editing && ready) {
        val handleRadiusPx = with(density) { 22.dp.toPx() }
        val hitSlopPx = with(density) { 8.dp.toPx() }
        Box(
          Modifier.fillMaxSize().pointerInput(w, h, profile.id) {
            val slop = viewConfiguration.touchSlop
            fun hitPiece(pos: Offset): Piece? {
              var best: Piece? = null
              var bestDist = Float.MAX_VALUE
              for (p in Piece.entries) {
                val s = spotOfNow(p)
                val pw = s.size * h * p.aspect
                val ph = s.size * h
                val cx = s.x * w
                val cy = s.y * h
                if (pos.x in (cx - pw / 2f - hitSlopPx)..(cx + pw / 2f + hitSlopPx) &&
                  pos.y in (cy - ph / 2f - hitSlopPx)..(cy + ph / 2f + hitSlopPx)
                ) {
                  val d = (pos - Offset(cx, cy)).getDistance()
                  if (d < bestDist) {
                    bestDist = d
                    best = p
                  }
                }
              }
              return best
            }

            fun centroidOf(changes: List<androidx.compose.ui.input.pointer.PointerInputChange>): Offset {
              var sx = 0f
              var sy = 0f
              for (c in changes) { sx += c.position.x; sy += c.position.y }
              return Offset(sx / changes.size, sy / changes.size)
            }

            fun spanOf(changes: List<androidx.compose.ui.input.pointer.PointerInputChange>, center: Offset): Float {
              if (changes.size < 2) return 0f
              var sum = 0f
              for (c in changes) sum += (c.position - center).getDistance()
              return sum / changes.size
            }

            awaitEachGesture {
              val down = awaitFirstDown(requireUnconsumed = false)
              down.consume()
              val curSel = selected
              val resizingHandle = curSel?.let { p ->
                val s = spotOfNow(p)
                val pw = s.size * h * p.aspect
                val ph = s.size * h
                val corner = Offset(s.x * w + pw / 2f, s.y * h + ph / 2f)
                (down.position - corner).getDistance() <= handleRadiusPx
              } ?: false

              if (resizingHandle && curSel != null) {
                val s0 = spotOfNow(curSel)
                val center = Offset(s0.x * w, s0.y * h)
                val startDist = (down.position - center).getDistance().coerceAtLeast(1f)
                var changed = false
                while (true) {
                  val ev = awaitPointerEvent()
                  val c = ev.changes.firstOrNull { it.id == down.id }
                  if (c == null || !c.pressed) break
                  val curDist = (c.position - center).getDistance().coerceAtLeast(1f)
                  val factor = (curDist / startDist).coerceIn(0.25f, 4f)
                  val nextSize = s0.size * factor
                  spots = spots + (curSel.id to clampSpot(curSel, s0.copy(size = nextSize), w, h, minPx))
                  changed = true
                  ev.changes.forEach { it.consume() }
                }
                if (changed) persistNow()
              } else {
                val hit = hitPiece(down.position)
                if (hit != null) selected = hit
                var started = false
                var panAcc = Offset.Zero
                var zoomAcc = 1f
                var changed = false
                var prevCount = 1
                var prevCentroid = down.position
                var prevSpan = 0f
                while (true) {
                  val ev = awaitPointerEvent()
                  val pressed = ev.changes.filter { it.pressed }
                  if (pressed.isEmpty()) break
                  val curCentroid = centroidOf(pressed)
                  val curSpan = spanOf(pressed, curCentroid)
                  if (pressed.size != prevCount) {
                    // Pointer added/lifted: rebase centroid & span so there is never a jump.
                    prevCount = pressed.size
                    prevCentroid = curCentroid
                    prevSpan = curSpan
                    ev.changes.forEach { it.consume() }
                    continue
                  }
                  val pan = curCentroid - prevCentroid
                  val zoom = if (pressed.size >= 2 && prevSpan > 1f && curSpan > 1f) {
                    (curSpan / prevSpan).coerceIn(0.5f, 2f)
                  } else 1f
                  prevCentroid = curCentroid
                  prevSpan = curSpan
                  val target = hit ?: selected
                  if (!started) {
                    panAcc += pan
                    zoomAcc *= zoom
                    if (panAcc.getDistance() > slop || abs(zoomAcc - 1f) > 0.03f) {
                      started = true
                      if (hit != null) {
                        changeNow(hit, panAcc, zoomAcc)
                        changed = true
                      } else if (target != null && abs(zoomAcc - 1f) > 0.03f) {
                        changeNow(target, Offset.Zero, zoomAcc)
                        changed = true
                      }
                    }
                  } else if (hit != null && (pan != Offset.Zero || zoom != 1f)) {
                    changeNow(hit, pan, zoom)
                    changed = true
                  } else if (hit == null && target != null && zoom != 1f) {
                    changeNow(target, Offset.Zero, zoom)
                    changed = true
                  }
                  ev.changes.forEach { it.consume() }
                }
                if (changed) persistNow() else if (hit == null) selected = null
              }
            }
          },
        )
      }

      if (!editing) {
        PlayChrome(
          Modifier.align(Alignment.TopCenter), state, player,
          profileName = profile.name.takeIf { profiles.profiles.size > 1 },
          onExit = onExit,
          onEdit = { editing = true; selected = null },
          onProfiles = { showProfiles = true },
        )
      } else if (ready) {
        val sel = selected
        EditBar(
          Modifier.align(if (barAtBottom) Alignment.BottomCenter else Alignment.TopCenter),
          profileName = profile.name,
          selected = sel,
          size = sel?.let { spotOf(it).size },
          range = sel?.let { sizeRange(it, w, h, minPx) },
          barAtBottom = barAtBottom,
          onProfiles = { persist(); showProfiles = true },
          onSize = { v -> sel?.let { p -> val c = spotOf(p); spots = spots + (p.id to clampSpot(p, c.copy(size = v), w, h, minPx)) } },
          onSizeDone = { persist() },
          onFlip = { barAtBottom = !barAtBottom },
          onReset = { confirmReset = true },
          onDone = { finishEditing() },
        )
      }
    }

    if (state is LinkState.Online && caps and Proto.CAP_GAMEPAD == 0 && !hideWarning && !editing) {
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

  if (showProfiles) ProfilesDialog(profiles, onDismiss = { showProfiles = false }, onBeforeChange = { persist(); selected = null })
  if (confirmReset) AlertDialog(
    onDismissRequest = { confirmReset = false },
    title = { Text("Reset layout") },
    text = { Text("Put every control of \"${profile.name}\" back where it started?") },
    confirmButton = {
      TextButton(onClick = {
        spots = emptyMap(); selected = null; persist(); confirmReset = false
      }) { Text("Reset", color = Jn.Red) }
    },
    dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
  )
}

/** Dims a piece in edit mode and shows selection + corner resize handle. */
@Composable
private fun EditOverlay(p: Piece, selected: Boolean) {
  val shape: Shape = if (p.round) CircleShape else RoundedCornerShape(12.dp)
  Box(
    Modifier.fillMaxSize()
      .background(Color.Black.copy(alpha = 0.35f), shape)
      .border(if (selected) 2.dp else 1.dp, if (selected) Jn.Red else Jn.Muted, shape)
      .semantics { contentDescription = "${p.title}. Drag to move, drag corner or pinch to resize." },
  ) {
    if (selected) {
      Box(
        Modifier
          .align(Alignment.BottomEnd)
          .size(14.dp)
          .background(Jn.Red, CircleShape)
          .border(2.dp, Jn.White, CircleShape),
      )
    }
  }
}

@Composable
private fun PieceContent(p: Piece, pad: Pad, height: Dp) {
  val fill = Modifier.fillMaxSize()
  when (p) {
    Piece.LT -> Shoulder("LT", true, height, fill, onDown = { pad.lt = 255 }, onUp = { pad.lt = 0 })
    Piece.LB -> Shoulder("LB", false, height, fill, onDown = { pad.set(PadButton.LB, true) }, onUp = { pad.set(PadButton.LB, false) })
    Piece.RB -> Shoulder("RB", false, height, fill, onDown = { pad.set(PadButton.RB, true) }, onUp = { pad.set(PadButton.RB, false) })
    Piece.RT -> Shoulder("RT", true, height, fill, onDown = { pad.rt = 255 }, onUp = { pad.rt = 0 })
    Piece.LS -> Stick("Left stick", fill, onMove = { x, y -> pad.lx = x; pad.ly = y }, onPress = { pad.set(PadButton.L3, it) })
    Piece.RS -> Stick("Right stick", fill, onMove = { x, y -> pad.rx = x; pad.ry = y }, onPress = { pad.set(PadButton.R3, it) })
    Piece.DPAD -> DPad(height, fill, pad)
    Piece.Y -> FaceButton("Y", Color(0xFFEAB308), Color(0xFF0B1120), PadButton.Y, pad, height, fill)
    Piece.X -> FaceButton("X", Color(0xFF2563EB), Color.White, PadButton.X, pad, height, fill)
    Piece.B -> FaceButton("B", Color(0xFFDC2626), Color.White, PadButton.B, pad, height, fill)
    Piece.A -> FaceButton("A", Color(0xFF16A34A), Color.White, PadButton.A, pad, height, fill)
    Piece.BACK -> SmallPadButton("View", Icons.Filled.FilterNone, PadButton.BACK, pad, height, fill)
    Piece.GUIDE -> SmallPadButton("Xbox", Icons.Filled.SportsEsports, PadButton.GUIDE, pad, height, fill)
    Piece.START -> SmallPadButton("Menu", Icons.Filled.Menu, PadButton.START, pad, height, fill)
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

/** Exit, edit layout and tilt steering, the link dot, player number and (with several) the profile. */
@Composable
private fun PlayChrome(
  modifier: Modifier,
  state: LinkState,
  player: Int,
  profileName: String?,
  onExit: () -> Unit,
  onEdit: () -> Unit,
  onProfiles: () -> Unit,
) {
  val tilt = settings().tiltSteering
  Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      RoundIcon(Icons.Filled.Close, "Exit gamepad", onClick = onExit)
      RoundIcon(Icons.Filled.Edit, "Edit layout", onClick = onEdit)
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
        in 1..4 -> Text("  P$player", fontFamily = com.pcremote.app.ui.dotFamily(), fontSize = 18.sp, color = Jn.White)
        5 -> Text("  4 CONTROLLERS IN USE", style = MaterialTheme.typography.labelSmall, color = Jn.Red)
      }
    }
    if (profileName != null) {
      Text(
        profileName.uppercase(), style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 160.dp).clickable(onClick = onProfiles).padding(horizontal = 8.dp, vertical = 6.dp)
          .semantics { contentDescription = "Layout profile $profileName. Tap to switch." },
      )
    }
  }
}

/** Edit mode toolbar: profile, size of the selected piece, move this bar, reset, done. */
@Composable
private fun EditBar(
  modifier: Modifier,
  profileName: String,
  selected: Piece?,
  size: Float?,
  range: ClosedFloatingPointRange<Float>?,
  barAtBottom: Boolean,
  onProfiles: () -> Unit,
  onSize: (Float) -> Unit,
  onSizeDone: () -> Unit,
  onFlip: () -> Unit,
  onReset: () -> Unit,
  onDone: () -> Unit,
) {
  // Compact, in the middle of the top (or bottom) edge, where the default layout leaves room.
  Surface(
    modifier.width(320.dp),
    shape = RoundedCornerShape(16.dp),
    color = Jn.Card,
    border = BorderStroke(1.dp, Jn.Border),
  ) {
    Column(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onProfiles, modifier = Modifier.weight(1f)) {
          Text(profileName, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Jn.White, modifier = Modifier.weight(1f, fill = false))
          Icon(Icons.Filled.ArrowDropDown, "Layout profiles", tint = Jn.Muted)
        }
        IconButton(onClick = onFlip) {
          Icon(if (barAtBottom) Icons.Filled.VerticalAlignTop else Icons.Filled.VerticalAlignBottom,
            if (barAtBottom) "Move this bar to the top" else "Move this bar to the bottom", tint = Jn.Muted)
        }
        TextButton(onClick = onReset) { Text("Reset", color = Jn.White) }
        Button(onClick = onDone) { Text("Done") }
      }
      Box(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
        if (selected != null && size != null && range != null) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(selected.title.uppercase(), style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1,
              modifier = Modifier.width(92.dp))
            Slider(
              value = size.coerceIn(range), onValueChange = onSize, onValueChangeFinished = onSizeDone,
              valueRange = range, modifier = Modifier.weight(1f).semantics { contentDescription = "Size of ${selected.title}" },
            )
          }
        } else {
          Text("Drag a control to move it. Pinch or tap it to resize.", style = MaterialTheme.typography.bodySmall,
            color = Jn.Muted, maxLines = 2)
        }
      }
    }
  }
}

/** Switch, create, rename, duplicate and delete layout profiles. The last one can't be deleted. */
@Composable
private fun ProfilesDialog(state: GamepadProfilesState, onDismiss: () -> Unit, onBeforeChange: () -> Unit) {
  var naming by remember { mutableStateOf<String?>(null) } // "new" or a profile id to rename
  var confirmDelete by remember { mutableStateOf(false) }
  val current = state.current

  if (naming != null) {
    val forId = naming
    val initial = if (forId == "new") GamepadProfiles.nextName() else state.profiles.firstOrNull { it.id == forId }?.name.orEmpty()
    var text by remember(forId) { mutableStateOf(initial) }
    AlertDialog(
      onDismissRequest = { naming = null },
      title = { Text(if (forId == "new") "New profile" else "Rename profile") },
      text = {
        OutlinedTextField(
          value = text, onValueChange = { text = it.take(24) }, singleLine = true, label = { Text("Name") },
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
      },
      confirmButton = {
        TextButton(enabled = text.isNotBlank(), onClick = {
          onBeforeChange()
          if (forId == "new") GamepadProfiles.create(text) else if (forId != null) GamepadProfiles.rename(forId, text)
          naming = null
        }) { Text(if (forId == "new") "Create" else "Save") }
      },
      dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancel") } },
    )
    return
  }
  if (confirmDelete) {
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      title = { Text("Delete profile") },
      text = { Text("Delete \"${current.name}\"? This can't be undone.") },
      confirmButton = {
        TextButton(onClick = { onBeforeChange(); GamepadProfiles.delete(current.id); confirmDelete = false }) { Text("Delete", color = Jn.Red) }
      },
      dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
    return
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Layout profiles") },
    text = {
      Column {
        Column(Modifier.heightIn(max = 168.dp).verticalScroll(rememberScrollState())) {
          state.profiles.forEach { p ->
            val on = p.id == current.id
            Row(
              Modifier.fillMaxWidth().clickable { if (!on) { onBeforeChange(); GamepadProfiles.select(p.id) } }
                .padding(vertical = 10.dp, horizontal = 4.dp)
                .semantics { contentDescription = if (on) "${p.name}, in use" else "Use ${p.name}" },
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Box(Modifier.size(8.dp).background(if (on) Jn.Red else Color.Transparent, CircleShape)
                .border(1.dp, if (on) Jn.Red else Jn.Muted, CircleShape))
              Spacer(Modifier.width(12.dp))
              Text(p.name, color = if (on) Jn.White else Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          OutlinedButton(onClick = { naming = "new" }) { Text("New") }
          OutlinedButton(onClick = { onBeforeChange(); GamepadProfiles.duplicate(current.id) }) { Text("Copy") }
          OutlinedButton(onClick = { naming = current.id }) { Text("Rename") }
          OutlinedButton(onClick = { confirmDelete = true }, enabled = state.profiles.size > 1) { Text("Delete") }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
  )
}

@Composable
private fun Shoulder(label: String, trigger: Boolean, height: Dp, modifier: Modifier, onDown: () -> Unit, onUp: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  val r = height * 0.38f
  HoldButton(
    onDown, { onUp() }, modifier,
    description = if (trigger) "$label trigger" else "$label bumper",
    releaseOnExit = false,
    shape = if (trigger) RoundedCornerShape(topStart = r, topEnd = r, bottomStart = r / 2, bottomEnd = r / 2) else RoundedCornerShape(r / 2),
    color = if (trigger) cs.primaryContainer else cs.surfaceContainerHigh,
  ) { pressed ->
    Text(label, fontWeight = FontWeight.Bold, fontSize = (height.value * 0.34f).coerceIn(11f, 24f).sp,
      color = if (pressed) cs.onPrimary else if (trigger) cs.onPrimaryContainer else cs.onSurface)
  }
}

@Composable
private fun SmallPadButton(label: String, icon: ImageVector, bit: Int, pad: Pad, size: Dp, modifier: Modifier) {
  HoldButton(
    { pad.set(bit, true) }, { pad.set(bit, false) }, modifier,
    description = "$label button", releaseOnExit = false, shape = CircleShape,
  ) { Icon(icon, null, Modifier.size((size * 0.42f).coerceIn(14.dp, 32.dp))) }
}

@Composable
private fun FaceButton(label: String, color: Color, ink: Color, bit: Int, pad: Pad, size: Dp, modifier: Modifier) {
  val font = (size.value * 0.4f).coerceIn(12f, 40f)
  HoldButton(
    { pad.set(bit, true) }, { pad.set(bit, false) }, modifier,
    description = "$label button",
    releaseOnExit = false,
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

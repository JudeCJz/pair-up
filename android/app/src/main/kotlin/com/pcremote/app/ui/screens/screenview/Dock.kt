package com.pcremote.app.ui.screens.screenview

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.app.ui.Jn
import kotlin.math.roundToInt

/**
 * v1.4.3 Screen view controls: a small round dot on the screen edge (drag it anywhere, it snaps to
 * the nearest left / right edge and remembers where it was) that opens a vertical column of the
 * controls. In Draw mode a compact draw palette sits next to the dot instead.
 */

/** Marks a touch that starts on this control as taken, so the screen behind it never sends it to the PC. */
internal fun Modifier.claimTouches() = pointerInput(Unit) {
  awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() }
}

/** One action in the expanded dock. */
internal class DockItem(
  val icon: ImageVector,
  val description: String,
  val active: Boolean = false,
  val onClick: () -> Unit,
)

/** Pen colors (ARGB) and widths (1/1000 of the PC screen height), as sent to the PC. */
internal val DrawColors = intArrayOf(
  0xFFFF2E2E.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD60A.toInt(), 0xFF30D158.toInt(), 0xFF00E5FF.toInt(), 0xFF000000.toInt(),
)
internal val DrawColorNames = arrayOf("Red", "White", "Yellow", "Green", "Cyan", "Black")
internal val DrawWidths = intArrayOf(4, 8, 16)
internal val DrawWidthNames = arrayOf("Thin", "Medium", "Thick")

/** A stroke shown on the phone; points are 0..1 over the PC screen (same space as the video). */
internal class LocalStroke(val color: Int, val width: Int) {
  val points: SnapshotStateList<Offset> = mutableStateListOf()
}

/** Draws [strokes] over a box that shows the whole PC screen (so they zoom and pan with the video). */
internal fun DrawScope.drawStrokes(strokes: List<LocalStroke>) {
  for (s in strokes) {
    val pts = s.points
    if (pts.isEmpty()) continue
    val color = Color(s.color)
    val w = (s.width / 1000f * size.height).coerceAtLeast(1f)
    if (pts.size == 1) {
      drawCircle(color, w / 2, Offset(pts[0].x * size.width, pts[0].y * size.height))
      continue
    }
    val path = Path()
    pts.forEachIndexed { i, p ->
      val x = p.x * size.width
      val y = p.y * size.height
      if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round))
  }
}

/** Where the dot sits: right or left edge, and its height as a fraction of the free travel. */
private class DockPlace(context: Context) {
  private val prefs = context.getSharedPreferences("screen_view_dock", Context.MODE_PRIVATE)
  var right by mutableStateOf(prefs.getBoolean("right", true))
  var y by mutableStateOf(prefs.getFloat("y", 0.5f).coerceIn(0f, 1f))
  /** While dragging: the dot's top-left in px (free, no snapping yet). */
  var drag by mutableStateOf<Offset?>(null)

  // Written while laying out (not state: only read by the drag gesture).
  var placedX = 0f
  var placedY = 0f
  var width = 0
  var height = 0
  var travel = 0f
  var margin = 0f

  fun save() {
    runCatching { prefs.edit().putBoolean("right", right).putFloat("y", y).apply() }
  }
}

private val DotSize = 44.dp
private val ItemSize = 40.dp
private val PanelPad = 4.dp

/**
 * Fills the screen (place it last in the root Box) but only its dot and panels take touches.
 * [items] is the expanded column; with [drawMode] on (and the column closed) the draw palette shows.
 */
@Composable
internal fun ScreenDock(
  modifier: Modifier,
  open: Boolean,
  onToggle: () -> Unit,
  items: List<DockItem>,
  drawMode: Boolean,
  colorIndex: Int,
  widthIndex: Int,
  colorsOpen: Boolean,
  onColorsOpen: (Boolean) -> Unit,
  onColor: (Int) -> Unit,
  onWidth: () -> Unit,
  onUndo: () -> Unit,
  onClear: () -> Unit,
  onExitDraw: () -> Unit,
  haptic: () -> Unit,
) {
  val context = LocalContext.current
  val place = remember { DockPlace(context.applicationContext) }
  val toggle by rememberUpdatedState(onToggle)
  val tick by rememberUpdatedState(haptic)
  val showPalette = drawMode && !open
  Layout(
    modifier = modifier,
    content = {
      Box(
        Modifier.layoutId("dot")
          .size(DotSize)
          .semantics {
            contentDescription = if (open) "Close controls" else if (drawMode) "Controls, drawing on" else "Controls"
            role = Role.Button
            onClick { toggle(); true }
          }
          .background(Jn.Card.copy(alpha = 0.94f), CircleShape)
          .border(1.dp, if (open || drawMode) Jn.Red else Jn.Border, CircleShape)
          .pointerInput(Unit) {
            val slop = viewConfiguration.touchSlop
            awaitEachGesture {
              val down = awaitFirstDown(requireUnconsumed = false)
              down.consume()
              var total = Offset.Zero
              var dragging = false
              while (true) {
                val ev = awaitPointerEvent()
                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                if (!c.pressed) { c.consume(); break }
                val d = c.positionChange()
                total += d
                if (!dragging && total.getDistance() > slop) {
                  dragging = true
                  place.drag = Offset(place.placedX, place.placedY) + total
                } else if (dragging) {
                  val p = (place.drag ?: Offset(place.placedX, place.placedY)) + d
                  place.drag = Offset(
                    p.x.coerceIn(0f, (place.width - DotSize.toPx()).coerceAtLeast(0f)),
                    p.y.coerceIn(0f, (place.height - DotSize.toPx()).coerceAtLeast(0f)),
                  )
                }
                ev.changes.forEach { it.consume() }
              }
              val p = place.drag
              if (dragging && p != null) {
                // Snap to the nearest side edge; keep the height.
                place.right = p.x + DotSize.toPx() / 2 > place.width / 2f
                place.y = if (place.travel > 0f) ((p.y - place.margin) / place.travel).coerceIn(0f, 1f) else 0.5f
                place.drag = null
                place.save()
                tick()
              } else if (!dragging) {
                tick()
                toggle()
              }
              place.drag = null
            }
          },
        contentAlignment = Alignment.Center,
      ) {
        when {
          open -> Icon(Icons.Filled.Close, null, tint = Jn.White, modifier = Modifier.size(20.dp))
          drawMode -> Icon(Icons.Filled.Draw, null, tint = Jn.Red, modifier = Modifier.size(20.dp))
          // Nothing-style mark: one small red dot.
          else -> Box(Modifier.size(10.dp).background(Jn.Red, CircleShape))
        }
      }
      if (open) {
        Column(
          Modifier.layoutId("panel")
            .claimTouches()
            .background(Jn.Card.copy(alpha = 0.94f), RoundedCornerShape(22.dp))
            .border(1.dp, Jn.Border, RoundedCornerShape(22.dp))
            .verticalScroll(rememberScrollState())
            .padding(PanelPad),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          for (it in items) {
            DockButton(it.description, selected = it.active, onClick = { tick(); it.onClick() }) {
              Icon(it.icon, null, tint = if (it.active) Jn.Red else Jn.White, modifier = Modifier.size(22.dp))
            }
          }
        }
      } else if (showPalette) {
        Column(
          Modifier.layoutId("panel")
            .claimTouches()
            .background(Jn.Card.copy(alpha = 0.94f), RoundedCornerShape(22.dp))
            .border(1.dp, Jn.Border, RoundedCornerShape(22.dp))
            .verticalScroll(rememberScrollState())
            .padding(PanelPad),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          DockButton("Pen color: ${DrawColorNames[colorIndex]}", selected = colorsOpen, onClick = { tick(); onColorsOpen(!colorsOpen) }) {
            Swatch(Color(DrawColors[colorIndex]), 22.dp, ring = if (colorsOpen) Jn.Red else Jn.Muted)
          }
          DockButton("Pen width: ${DrawWidthNames[widthIndex]}", onClick = { tick(); onWidth() }) {
            val d = when (widthIndex) { 0 -> 5.dp; 1 -> 9.dp; else -> 15.dp }
            Box(Modifier.size(d).background(Jn.White, CircleShape))
          }
          DockButton("Undo last stroke", onClick = { tick(); onUndo() }) {
            Icon(Icons.AutoMirrored.Filled.Undo, null, tint = Jn.White, modifier = Modifier.size(22.dp))
          }
          DockButton("Clear drawings", onClick = { tick(); onClear() }) {
            Icon(Icons.Filled.DeleteSweep, null, tint = Jn.White, modifier = Modifier.size(22.dp))
          }
          DockButton("Stop drawing", onClick = { tick(); onExitDraw() }) {
            Icon(Icons.Filled.Done, null, tint = Jn.Red, modifier = Modifier.size(22.dp))
          }
        }
      }
      if (showPalette && colorsOpen) {
        Row(
          Modifier.layoutId("colors")
            .claimTouches()
            .background(Jn.Card.copy(alpha = 0.94f), RoundedCornerShape(22.dp))
            .border(1.dp, Jn.Border, RoundedCornerShape(22.dp))
            .padding(PanelPad),
          horizontalArrangement = Arrangement.spacedBy(0.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          DrawColors.forEachIndexed { i, c ->
            DockButton(DrawColorNames[i], selected = i == colorIndex, onClick = { tick(); onColor(i) }) {
              Swatch(Color(c), 22.dp, ring = if (i == colorIndex) Jn.Red else Jn.Muted)
            }
          }
        }
      }
    },
  ) { measurables, constraints ->
    val w = constraints.maxWidth
    val h = constraints.maxHeight
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val margin = 8.dp.toPx()
    val gap = 6.dp.toPx()
    val dot = measurables.first { it.layoutId == "dot" }.measure(loose)
    val panel = measurables.firstOrNull { it.layoutId == "panel" }
      ?.measure(loose.copy(maxHeight = (h - 2 * margin).roundToInt().coerceAtLeast(0)))
    val colors = measurables.firstOrNull { it.layoutId == "colors" }?.measure(loose)
    val travel = (h - dot.height - 2 * margin).coerceAtLeast(0f)
    place.width = w
    place.height = h
    place.travel = travel
    place.margin = margin
    val drag = place.drag
    val dx = (drag?.x ?: if (place.right) w - margin - dot.width else margin)
      .coerceIn(0f, (w - dot.width).toFloat().coerceAtLeast(0f))
    val dy = (drag?.y ?: (margin + place.y * travel))
      .coerceIn(0f, (h - dot.height).toFloat().coerceAtLeast(0f))
    place.placedX = dx
    place.placedY = dy
    val onRight = dx + dot.width / 2f > w / 2f
    layout(w, h) {
      dot.place(dx.roundToInt(), dy.roundToInt())
      if (panel != null) {
        val px = if (onRight) dx - gap - panel.width else dx + dot.width + gap
        val py = (dy + dot.height / 2f - panel.height / 2f)
          .coerceIn(margin.coerceAtMost(h.toFloat()), (h - margin - panel.height).coerceAtLeast(margin))
        panel.place(px.roundToInt(), py.roundToInt())
        if (colors != null) {
          // Next to the palette's first button (the color swatch).
          val cx = if (onRight) px - gap - colors.width else px + panel.width + gap
          val swatchMid = py + PanelPad.toPx() + ItemSize.toPx() / 2
          val cy = (swatchMid - colors.height / 2f).coerceIn(0f, (h - colors.height).toFloat().coerceAtLeast(0f))
          colors.place(cx.roundToInt(), cy.roundToInt())
        }
      }
    }
  }
}

/** Flat 40 dp round button with a content description (no ripple-heavy Material chrome). */
@Composable
private fun DockButton(description: String, selected: Boolean = false, onClick: () -> Unit, content: @Composable () -> Unit) {
  val click by rememberUpdatedState(onClick)
  Box(
    Modifier.size(ItemSize)
      .semantics {
        contentDescription = description
        role = Role.Button
        this.selected = selected
        onClick { click(); true }
      }
      .pointerInput(Unit) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          down.consume()
          val slop = viewConfiguration.touchSlop
          var inside = true
          while (true) {
            val ev = awaitPointerEvent()
            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
            // Moves stay unconsumed, so a dock taller than the screen can still scroll.
            if ((c.position - down.position).getDistance() > slop * 2 || c.isConsumed) inside = false
            if (!c.pressed) {
              if (inside) click()
              c.consume()
              break
            }
          }
        }
      },
    contentAlignment = Alignment.Center,
  ) { content() }
}

@Composable
private fun Swatch(color: Color, size: Dp, ring: Color) {
  Box(Modifier.size(size).border(1.dp, ring, CircleShape).padding(3.dp).background(color, CircleShape))
}

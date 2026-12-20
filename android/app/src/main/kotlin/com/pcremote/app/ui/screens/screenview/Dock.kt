package com.pcremote.app.ui.screens.screenview

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.neuRaised
import kotlin.math.roundToInt

/**
 * Screen view controls: a draggable floating dot that snaps to the nearest edge (left, right,
 * top, or bottom). Pressing the dot transforms it into a vertical menu (on left/right edges) or a
 * horizontal menu (on top/bottom edges). Tap outside (or Back) to collapse back to the dot.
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

private const val EDGE_LEFT = 0
private const val EDGE_RIGHT = 1
private const val EDGE_TOP = 2
private const val EDGE_BOTTOM = 3

/** Where the dot sits: edge (left/right/top/bottom) and its position fraction along that edge. */
private class DockPlace(context: Context) {
  private val prefs = context.getSharedPreferences("screen_view_dock", Context.MODE_PRIVATE)
  var edge by mutableIntStateOf(
    if (prefs.contains("edge")) prefs.getInt("edge", EDGE_RIGHT).coerceIn(0, 3)
    else if (prefs.getBoolean("right", true)) EDGE_RIGHT else EDGE_LEFT,
  )
  var pos by mutableStateOf(prefs.getFloat("y", 0.5f).coerceIn(0f, 1f))
  /** While dragging: the dot's top-left in px (free, no snapping yet). */
  var drag by mutableStateOf<Offset?>(null)

  var placedX = 0f
  var placedY = 0f
  var width = 0
  var height = 0
  var margin = 0f

  val isHorizontal get() = edge == EDGE_TOP || edge == EDGE_BOTTOM

  fun save() {
    runCatching { prefs.edit().putInt("edge", edge).putFloat("y", pos).apply() }
  }
}

private val DotSize = 44.dp
private val ItemSize = 40.dp
private val PanelPad = 4.dp

/**
 * Fills the screen (place it last in the root Box) but only its dot / transformed menu take touches.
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
  val horizontal = place.isHorizontal
  val dockMode = when {
    open -> 2
    showPalette -> 1
    else -> 0
  }

  Layout(
    modifier = modifier,
    content = {
      val pillShape = RoundedCornerShape(24.dp)
      Box(
        Modifier
          .layoutId("dock")
          .neuRaised(24.dp, elevation = 6.dp, color = Jn.Card.copy(alpha = 0.96f))
          .then(if (open || drawMode) Modifier.border(1.dp, Jn.Red, pillShape) else Modifier),
      ) {
        AnimatedContent(
          targetState = dockMode,
          transitionSpec = {
            (fadeIn(spring(stiffness = Spring.StiffnessMedium)) +
              scaleIn(initialScale = 0.84f, animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)))
              .togetherWith(fadeOut(spring(stiffness = Spring.StiffnessHigh)) + scaleOut(targetScale = 0.84f))
              .using(SizeTransform(clip = false) { _, _ ->
                spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
              })
          },
          label = "dock-morph",
        ) { mode ->
          when (mode) {
            2 -> {
              val itemButtons: @Composable () -> Unit = {
                for (it in items) {
                  DockButton(it.description, selected = it.active, onClick = { tick(); it.onClick() }) {
                    Icon(it.icon, null, tint = if (it.active) Jn.Red else Jn.White, modifier = Modifier.size(20.dp))
                  }
                }
              }
              if (horizontal) {
                Row(
                  Modifier
                    .claimTouches()
                    .horizontalScroll(rememberScrollState())
                    .padding(PanelPad),
                  verticalAlignment = Alignment.CenterVertically,
                ) { itemButtons() }
              } else {
                Column(
                  Modifier
                    .claimTouches()
                    .verticalScroll(rememberScrollState())
                    .padding(PanelPad),
                  horizontalAlignment = Alignment.CenterHorizontally,
                ) { itemButtons() }
              }
            }
            1 -> {
              val paletteButtons: @Composable () -> Unit = {
                DockButton("Controls", onClick = { tick(); toggle() }) {
                  Icon(Icons.Filled.Draw, null, tint = Jn.Red, modifier = Modifier.size(20.dp))
                }
                DockButton("Pen color: ${DrawColorNames[colorIndex]}", selected = colorsOpen, onClick = { tick(); onColorsOpen(!colorsOpen) }) {
                  Swatch(Color(DrawColors[colorIndex]), 22.dp, ring = if (colorsOpen) Jn.Red else Jn.Muted)
                }
                DockButton("Pen width: ${DrawWidthNames[widthIndex]}", onClick = { tick(); onWidth() }) {
                  val d = when (widthIndex) { 0 -> 5.dp; 1 -> 9.dp; else -> 15.dp }
                  Box(Modifier.size(d).background(Jn.White, CircleShape))
                }
                DockButton("Undo last stroke", onClick = { tick(); onUndo() }) {
                  Icon(Icons.AutoMirrored.Filled.Undo, null, tint = Jn.White, modifier = Modifier.size(20.dp))
                }
                DockButton("Clear drawings", onClick = { tick(); onClear() }) {
                  Icon(Icons.Filled.DeleteSweep, null, tint = Jn.White, modifier = Modifier.size(20.dp))
                }
                DockButton("Stop drawing", onClick = { tick(); onExitDraw() }) {
                  Icon(Icons.Filled.Done, null, tint = Jn.Red, modifier = Modifier.size(20.dp))
                }
              }
              if (horizontal) {
                Row(
                  Modifier
                    .claimTouches()
                    .horizontalScroll(rememberScrollState())
                    .padding(PanelPad),
                  verticalAlignment = Alignment.CenterVertically,
                ) { paletteButtons() }
              } else {
                Column(
                  Modifier
                    .claimTouches()
                    .verticalScroll(rememberScrollState())
                    .padding(PanelPad),
                  horizontalAlignment = Alignment.CenterHorizontally,
                ) { paletteButtons() }
              }
            }
            else -> {
              Box(
                Modifier
                  .size(DotSize)
                  .semantics {
                    contentDescription = "Controls"
                    role = Role.Button
                    onClick { toggle(); true }
                  }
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
                        val half = DotSize.toPx() / 2f
                        val cx = p.x + half
                        val cy = p.y + half
                        val dLeft = cx
                        val dRight = (place.width - cx).coerceAtLeast(0f)
                        val dTop = cy
                        val dBottom = (place.height - cy).coerceAtLeast(0f)
                        val minD = minOf(dLeft, dRight, dTop, dBottom)
                        place.edge = when (minD) {
                          dTop -> EDGE_TOP
                          dBottom -> EDGE_BOTTOM
                          dLeft -> EDGE_LEFT
                          else -> EDGE_RIGHT
                        }
                        val m = place.margin
                        place.pos = if (place.isHorizontal) {
                          val tx = (place.width - DotSize.toPx() - 2 * m).coerceAtLeast(0f)
                          if (tx > 0f) ((p.x - m) / tx).coerceIn(0f, 1f) else 0.5f
                        } else {
                          val ty = (place.height - DotSize.toPx() - 2 * m).coerceAtLeast(0f)
                          if (ty > 0f) ((p.y - m) / ty).coerceIn(0f, 1f) else 0.5f
                        }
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
                Box(Modifier.size(10.dp).background(Jn.Red, CircleShape))
              }
            }
          }
        }
      }

      AnimatedVisibility(
        visible = showPalette && colorsOpen,
        modifier = Modifier.layoutId("colors"),
        enter = fadeIn(spring(stiffness = Spring.StiffnessMedium)) +
          scaleIn(initialScale = 0.85f, animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)),
        exit = fadeOut(spring(stiffness = Spring.StiffnessHigh)) + scaleOut(targetScale = 0.85f),
      ) {
        Row(
          Modifier
            .claimTouches()
            .neuRaised(22.dp, elevation = 5.dp, color = Jn.Card.copy(alpha = 0.96f))
            .padding(PanelPad),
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
    place.width = w
    place.height = h
    place.margin = margin

    val dockMaxW = (w - 2 * margin).roundToInt().coerceAtLeast(0)
    val dockMaxH = (h - 2 * margin).roundToInt().coerceAtLeast(0)
    val dock = measurables.first { it.layoutId == "dock" }
      .measure(loose.copy(maxWidth = dockMaxW, maxHeight = dockMaxH))
    val colors = measurables.firstOrNull { it.layoutId == "colors" }
      ?.measure(loose.copy(maxWidth = dockMaxW, maxHeight = dockMaxH))

    val dotPx = DotSize.toPx()
    val drag = place.drag
    val (dx, dy) = if (drag != null) {
      drag.x.coerceIn(0f, (w - dock.width).toFloat().coerceAtLeast(0f)) to
        drag.y.coerceIn(0f, (h - dock.height).toFloat().coerceAtLeast(0f))
    } else {
      when (place.edge) {
        EDGE_LEFT -> {
          val travel = (h - dotPx - 2 * margin).coerceAtLeast(0f)
          val center = margin + place.pos * travel + dotPx / 2f
          margin to (center - dock.height / 2f).coerceIn(margin, (h - margin - dock.height).coerceAtLeast(margin))
        }
        EDGE_RIGHT -> {
          val travel = (h - dotPx - 2 * margin).coerceAtLeast(0f)
          val center = margin + place.pos * travel + dotPx / 2f
          (w - margin - dock.width).coerceAtLeast(margin) to
            (center - dock.height / 2f).coerceIn(margin, (h - margin - dock.height).coerceAtLeast(margin))
        }
        EDGE_TOP -> {
          val travel = (w - dotPx - 2 * margin).coerceAtLeast(0f)
          val center = margin + place.pos * travel + dotPx / 2f
          (center - dock.width / 2f).coerceIn(margin, (w - margin - dock.width).coerceAtLeast(margin)) to margin
        }
        else -> {
          val travel = (w - dotPx - 2 * margin).coerceAtLeast(0f)
          val center = margin + place.pos * travel + dotPx / 2f
          (center - dock.width / 2f).coerceIn(margin, (w - margin - dock.width).coerceAtLeast(margin)) to
            (h - margin - dock.height).coerceAtLeast(margin)
        }
      }
    }
    place.placedX = dx
    place.placedY = dy

    layout(w, h) {
      dock.place(dx.roundToInt(), dy.roundToInt())
      if (colors != null) {
        val (cx, cy) = when (place.edge) {
          EDGE_TOP -> ((dx + dock.width / 2f - colors.width / 2f).coerceIn(margin, (w - margin - colors.width).coerceAtLeast(margin))) to (dy + dock.height + gap)
          EDGE_BOTTOM -> ((dx + dock.width / 2f - colors.width / 2f).coerceIn(margin, (w - margin - colors.width).coerceAtLeast(margin))) to (dy - gap - colors.height)
          EDGE_LEFT -> (dx + dock.width + gap) to ((dy + PanelPad.toPx() + ItemSize.toPx() - colors.height / 2f).coerceIn(margin, (h - margin - colors.height).coerceAtLeast(margin)))
          else -> (dx - gap - colors.width) to ((dy + PanelPad.toPx() + ItemSize.toPx() - colors.height / 2f).coerceIn(margin, (h - margin - colors.height).coerceAtLeast(margin)))
        }
        colors.place(cx.roundToInt(), cy.roundToInt())
      }
    }
  }
}

/** Flat 40 dp round button with tactile press animation. */
@Composable
private fun DockButton(description: String, selected: Boolean = false, onClick: () -> Unit, content: @Composable () -> Unit) {
  val click by rememberUpdatedState(onClick)
  var pressed by remember { mutableStateOf(false) }
  val scale by animateFloatAsState(
    targetValue = if (pressed) 0.85f else 1f,
    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
    label = "dock-btn-scale",
  )
  Box(
    Modifier.size(ItemSize)
      .graphicsLayer { scaleX = scale; scaleY = scale }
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
          pressed = true
          val slop = viewConfiguration.touchSlop
          var inside = true
          try {
            while (true) {
              val ev = awaitPointerEvent()
              val c = ev.changes.firstOrNull { it.id == down.id } ?: break
              if ((c.position - down.position).getDistance() > slop * 2 || c.isConsumed) inside = false
              if (!c.pressed) {
                if (inside) click()
                c.consume()
                break
              }
            }
          } finally {
            pressed = false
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

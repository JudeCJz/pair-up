package com.pairup.app.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/**
 * Hold, then drag. From the long press on, the touch belongs to the drag alone: what is under the
 * finger neither scrolls nor gets a click when it is let go. [onStart] returns false to leave it.
 */
internal suspend fun PointerInputScope.detectHoldAndDrag(onStart: (Offset) -> Boolean, onDrag: (Offset) -> Unit, onEnd: () -> Unit) {
  awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
    if (!onStart(held.position)) return@awaitEachGesture
    try {
      while (true) {
        val e = awaitPointerEvent(PointerEventPass.Initial)
        val c = e.changes.firstOrNull { it.id == down.id }
        if (c != null && c.pressed) onDrag(c.positionChange())
        e.changes.forEach { it.consume() }
        if (c == null || !c.pressed) break
      }
    } finally {
      onEnd()
    }
  }
}

/**
 * Square tiles, all the same size, as many per row as fit. Hold one and drag it to its new place;
 * the others make room. For a handful of items inside a scrolling column.
 */
@Composable
fun <T : Any> ReorderableGrid(
  items: List<T>,
  onMove: (from: Int, to: Int) -> Unit,
  modifier: Modifier = Modifier,
  minTile: Dp = 74.dp,
  gap: Dp = 10.dp,
  tile: @Composable (item: T, dragging: Boolean) -> Unit,
) {
  val haptic = LocalHapticFeedback.current
  val density = LocalDensity.current
  val now by rememberUpdatedState(items)
  val move by rememberUpdatedState(onMove)
  var dragged by remember { mutableStateOf<T?>(null) }
  var at by remember { mutableStateOf(Offset.Zero) }

  BoxWithConstraints(modifier) {
    val columns = ((maxWidth + gap) / (minTile + gap)).toInt().coerceAtLeast(2)
    val side = (maxWidth - gap * (columns - 1)) / columns
    val rows = (items.size + columns - 1) / columns
    val step = with(density) { (side + gap).toPx() }
    val sidePx = with(density) { side.toPx() }
    fun place(i: Int) = Offset(i % columns * step, i / columns * step)

    Box(
      Modifier
        .size(maxWidth, side * rows + gap * (rows - 1).coerceAtLeast(0))
        .pointerInput(columns, step) {
          detectHoldAndDrag(
            onStart = { p ->
              val i = (p.y / step).toInt() * columns + (p.x / step).toInt().coerceAtMost(columns - 1)
              val inTile = p.x % step <= sidePx && p.y % step <= sidePx
              if (i !in now.indices || !inTile) return@detectHoldAndDrag false
              at = place(i)
              dragged = now[i]
              haptic.performHapticFeedback(HapticFeedbackType.LongPress)
              true
            },
            onDrag = { d ->
              at += d
              val from = now.indexOf(dragged)
              val col = ((at.x + sidePx / 2) / step).toInt().coerceIn(0, columns - 1)
              val row = ((at.y + sidePx / 2) / step).toInt().coerceAtLeast(0)
              val to = (row * columns + col).coerceIn(0, now.lastIndex)
              if (from >= 0 && to != from) {
                move(from, to)
                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
              }
            },
            onEnd = { dragged = null },
          )
        },
    ) {
      items.forEachIndexed { i, item ->
        key(item) {
          val dragging = dragged == item
          val home = place(i)
          val target = if (dragging) at else home
          val pos by animateIntOffsetAsState(
            IntOffset(target.x.roundToInt(), target.y.roundToInt()),
            if (dragging) snap() else spring(stiffness = Spring.StiffnessMediumLow),
            label = "tile",
          )
          Box(
            Modifier
              .offset { pos }
              .size(side)
              .zIndex(if (dragging) 1f else 0f)
              .graphicsLayer { if (dragging) { scaleX = 1.08f; scaleY = 1.08f } },
          ) { tile(item, dragging) }
        }
      }
    }
  }
}

/**
 * Fixed-column Bento grid with smooth long-press drag-to-reorder and spring settling.
 */
@Composable
fun <T : Any> ReorderableBentoGrid(
  items: List<T>,
  columns: Int,
  itemHeight: Dp,
  onMove: (from: Int, to: Int) -> Unit,
  modifier: Modifier = Modifier,
  gap: Dp = 10.dp,
  tile: @Composable (item: T, dragging: Boolean) -> Unit,
) {
  if (items.isEmpty()) return
  val haptic = LocalHapticFeedback.current
  val density = LocalDensity.current
  val now by rememberUpdatedState(items)
  val move by rememberUpdatedState(onMove)
  var dragged by remember { mutableStateOf<T?>(null) }
  var at by remember { mutableStateOf(Offset.Zero) }

  BoxWithConstraints(modifier) {
    val cols = columns.coerceAtLeast(1)
    val tileW = (maxWidth - gap * (cols - 1)) / cols
    val rows = (items.size + cols - 1) / cols
    val stepX = with(density) { (tileW + gap).toPx() }
    val stepY = with(density) { (itemHeight + gap).toPx() }
    val tileWPx = with(density) { tileW.toPx() }
    val tileHPx = with(density) { itemHeight.toPx() }
    fun place(i: Int) = Offset((i % cols) * stepX, (i / cols) * stepY)

    Box(
      Modifier
        .size(maxWidth, itemHeight * rows + gap * (rows - 1).coerceAtLeast(0))
        .pointerInput(cols, stepX, stepY) {
          detectHoldAndDrag(
            onStart = { p ->
              val col = (p.x / stepX).toInt().coerceIn(0, cols - 1)
              val row = (p.y / stepY).toInt().coerceAtLeast(0)
              val i = row * cols + col
              val inTile = (p.x - col * stepX) <= tileWPx && (p.y - row * stepY) <= tileHPx
              if (i !in now.indices || !inTile) return@detectHoldAndDrag false
              at = place(i)
              dragged = now[i]
              haptic.performHapticFeedback(HapticFeedbackType.LongPress)
              true
            },
            onDrag = { d ->
              at += d
              val from = now.indexOf(dragged)
              val col = ((at.x + tileWPx / 2f) / stepX).toInt().coerceIn(0, cols - 1)
              val row = ((at.y + tileHPx / 2f) / stepY).toInt().coerceAtLeast(0)
              val to = (row * cols + col).coerceIn(0, now.lastIndex)
              if (from >= 0 && to != from) {
                move(from, to)
                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
              }
            },
            onEnd = { dragged = null },
          )
        },
    ) {
      items.forEachIndexed { i, item ->
        key(item) {
          val dragging = dragged == item
          val home = place(i)
          val target = if (dragging) at else home
          val pos by animateIntOffsetAsState(
            IntOffset(target.x.roundToInt(), target.y.roundToInt()),
            if (dragging) snap() else spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
            label = "bentoTile",
          )
          val scale by androidx.compose.animation.core.animateFloatAsState(
            if (dragging) 1.05f else 1f,
            spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium),
            label = "bentoScale",
          )
          Box(
            Modifier
              .offset { pos }
              .size(tileW, itemHeight)
              .zIndex(if (dragging) 1f else 0f)
              .graphicsLayer {
                scaleX = scale
                scaleY = scale
                if (dragging) alpha = 0.96f
              },
          ) { tile(item, dragging) }
        }
      }
    }
  }
}

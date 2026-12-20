package com.pcremote.app.ui.screens.files

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize

/**
 * Pinch to zoom (1x to 6x), double tap to zoom in / back, pan when zoomed.
 *
 * At 1x a single finger is left alone, so a pager around it still swipes between pictures.
 * [oneFingerPan] = false (PDF pages in a scrolling list): one finger never gets consumed, so the
 * list keeps scrolling; when zoomed it also pans sideways.
 */
@Composable
fun ZoomBox(
  modifier: Modifier = Modifier,
  oneFingerPan: Boolean = true,
  onTap: () -> Unit = {},
  content: @Composable BoxScope.() -> Unit,
) {
  var scale by remember { mutableFloatStateOf(1f) }
  var offset by remember { mutableStateOf(Offset.Zero) }
  var size by remember { mutableStateOf(IntSize.Zero) }

  fun clamp(o: Offset, s: Float): Offset {
    val mx = size.width * (s - 1f) / 2f
    val my = size.height * (s - 1f) / 2f
    return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
  }

  // Keep the point under the fingers still while the scale changes (origin = box centre).
  fun zoomAround(centroid: Offset, newScale: Float) {
    val c = centroid - Offset(size.width / 2f, size.height / 2f)
    val ratio = newScale / scale
    offset = clamp(c - (c - offset) * ratio, newScale)
    scale = newScale
  }

  Box(
    modifier
      .clipToBounds()
      .onSizeChanged { size = it }
      .pointerInput(Unit) {
        detectTapGestures(
          onDoubleTap = { p ->
            if (scale > 1.05f) {
              scale = 1f
              offset = Offset.Zero
            } else {
              zoomAround(p, 2.5f)
            }
          },
          onTap = { onTap() },
        )
      }
      .pointerInput(oneFingerPan) {
        awaitEachGesture {
          awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
          do {
            // Initial pass: seen before the pager or list inside, so a pinch never scrolls them.
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val fingers = event.changes.count { it.pressed }
            if (fingers >= 2) {
              val zoom = event.calculateZoom()
              val pan = event.calculatePan()
              val centroid = event.calculateCentroid(useCurrent = true)
              val newScale = (scale * zoom).coerceIn(1f, 6f)
              if (centroid != Offset.Unspecified) zoomAround(centroid, newScale)
              offset = clamp(offset + pan, scale)
              if (scale <= 1.001f) { scale = 1f; offset = Offset.Zero }
              event.changes.forEach { if (it.positionChanged()) it.consume() }
            } else if (fingers == 1 && scale > 1.01f) {
              val pan = event.calculatePan()
              if (oneFingerPan) {
                offset = clamp(offset + pan, scale)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
              } else {
                offset = clamp(Offset(offset.x + pan.x, offset.y), scale)
              }
            }
          } while (event.changes.any { it.pressed })
        }
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .fillMaxSize()
        .graphicsLayer {
          scaleX = scale
          scaleY = scale
          translationX = offset.x
          translationY = offset.y
        },
      contentAlignment = Alignment.Center,
      content = content,
    )
  }
}

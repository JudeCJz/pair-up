package com.pcremote.app.ui.screens

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardBackspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material.icons.filled.Sd
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.input.pointer.PointerInputChange
import android.os.SystemClock
import com.pcremote.app.SpeakerService
import com.pcremote.app.SpeakerState
import kotlinx.coroutines.delay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import com.pcremote.app.data.Vk
import com.pcremote.app.net.Mouse
import com.pcremote.app.net.Proto
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.PcRemoteTheme
import com.pcremote.app.ui.app
import com.pcremote.app.ui.rememberHaptic
import java.io.DataInputStream
import java.net.Socket
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.pcremote.app.ui.Jn
import kotlin.math.roundToInt

/**
 * Decodes the PC's H.264 screen stream onto a Surface. Runs on its own thread; reconnects
 * after drops. Callbacks arrive on that thread (they only write Compose state).
 */
private class ScreenPlayer(
  private val context: Context,
  private val onConfig: (Int, Int) -> Unit,
  private val onCursor: (Int, Int) -> Unit,
  private val onStatus: (String?) -> Unit,
) {
  @Volatile private var running = false
  @Volatile private var socket: com.pcremote.app.net.SecureSocket? = null
  private var thread: Thread? = null

  fun start(surface: Surface, half: Boolean) {
    stop()
    running = true
    thread = Thread({ loop(surface, half) }, "pcremote-screen").apply { start() }
  }

  fun stop() {
    running = false
    runCatching { socket?.close() }
    thread?.join(800)
    thread = null
  }

  private fun requestKeyframe() {
    runCatching { socket?.send(byteArrayOf(1)) }
  }

  private fun loop(surface: Surface, half: Boolean) {
    var failures = 0
    while (running) {
      onStatus(if (failures == 0) "Connecting…" else "Reconnecting…")
      var codec: MediaCodec? = null
      try {
        val s = Streams.open(context, Proto.STREAM_SCREEN)
        socket = s
        s.send(byteArrayOf(if (half) 1 else 0, 30))
        var w = 0
        var h = 0
        var pts = 0L
        val info = MediaCodec.BufferInfo()
        while (running) {
          // One sealed frame per message: [type][payload]. `buf` = payload view, `len` = its size.
          val f = s.recv()
          if (f.isEmpty()) continue
          val type = f[0].toInt()
          val buf = f.copyOfRange(1, f.size)
          val len = buf.size
          when (type) {
            1 -> { // CONFIG
              w = (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8)
              h = (buf[2].toInt() and 0xFF) or ((buf[3].toInt() and 0xFF) shl 8)
              codec?.release()
              codec = newDecoder(surface, w, h)
              onConfig(w, h)
              onStatus(null)
              failures = 0
            }
            2 -> { // FRAME
              val key = buf[0].toInt() and 1 != 0
              onCursor(le16(buf, 1), le16(buf, 3))
              val c = codec ?: continue
              try {
                val idx = c.dequeueInputBuffer(20_000)
                if (idx < 0) {
                  requestKeyframe() // decoder is behind: skip ahead cleanly
                } else {
                  c.getInputBuffer(idx)!!.apply { clear(); put(buf, 5, len - 5) }
                  pts += 33_333
                  c.queueInputBuffer(idx, 0, len - 5, pts, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                }
                // Show every decoded frame immediately (lowest latency).
                var out = c.dequeueOutputBuffer(info, 8_000)
                while (out >= 0 || out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                  if (out >= 0) c.releaseOutputBuffer(out, true)
                  out = c.dequeueOutputBuffer(info, 0)
                }
              } catch (e: IllegalStateException) {
                // Decoder broke (e.g. surface changed): rebuild it and ask for a fresh keyframe.
                c.release()
                codec = newDecoder(surface, w, h)
                requestKeyframe()
              }
            }
            3 -> onCursor(le16(buf, 0), le16(buf, 2))
          }
        }
      } catch (e: Streams.NotPaired) {
        onStatus("Pair with a PC first.")
        return
      } catch (e: Exception) {
        if (!running) break
        failures++
        onStatus(if (failures > 3) "Can't reach the PC" else "Reconnecting…")
        Thread.sleep(min(1000L * failures, 4000L))
      } finally {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { socket?.close() }
      }
    }
  }

  private fun newDecoder(surface: Surface, w: Int, h: Int): MediaCodec {
    val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
    fmt.setInteger(MediaFormat.KEY_PRIORITY, 0) // realtime
    return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
      configure(fmt, surface, null, 0)
      start()
    }
  }

  private fun le16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
}

/** v1.4.1 mouse mode: where our pointer is on the PC (0..65535) and tap timing, across gestures. */
private class MouseTrack {
  var x = 0f
  var y = 0f
  /** When the last ABS_MOVE was sent; strokes close together continue from [x], [y]. */
  var at = 0L
  var lastTapUp = 0L
  var remX = 0f
  var remY = 0f
}

private const val LONG_PRESS_MS = 450L
private const val DOUBLE_TAP_MS = 300L
private const val CHAIN_MS = 700L

/** Current fingers in Touch mode, re-sent as a heartbeat while they rest. */
private class TouchFeed {
  @Volatile var points: List<Triple<Int, Int, Int>> = emptyList()
  @Volatile var at = 0L
}

@Composable
fun ScreenViewScreen(onExit: () -> Unit) {
  PcRemoteTheme(theme = 2) { ScreenViewContent(onExit) }
}

@Composable
private fun ScreenViewContent(onExit: () -> Unit) {
  val context = LocalContext.current
  val activity = LocalActivity.current
  val view = LocalView.current
  val conn = app.conn
  val haptic by rememberUpdatedState(rememberHaptic())

  var video by remember { mutableStateOf<IntSize?>(null) }
  var cursor by remember { mutableStateOf(Offset(-1f, -1f)) }
  var status by remember { mutableStateOf<String?>("Connecting…") }
  var half by rememberSaveable { mutableStateOf(false) }
  var typing by rememberSaveable { mutableStateOf(false) }
  // Mouse mode: relative pointer (moves with the finger), tap = click, hold = right click,
  // tap + touch again and move = drag, pinch zooms the picture.
  // Touch mode: fingers go to Windows as real multi-touch (pinch/scroll/swipe inside PC apps).
  var touchMode by rememberSaveable { mutableStateOf(false) }
  val touchModeNow by rememberUpdatedState(touchMode)
  var toast by remember { mutableStateOf<String?>(null) }
  val speaker by SpeakerService.state.collectAsState()
  // v1.4 A: the user turned sound on from this screen (so it resumes after a trip to the background).
  var screenSound by rememberSaveable { mutableStateOf(false) }
  val feed = remember { TouchFeed() }
  val mouse = remember { MouseTrack() }
  var scale by remember { mutableFloatStateOf(1f) }
  var pan by remember { mutableStateOf(Offset.Zero) }
  var area by remember { mutableStateOf(IntSize.Zero) }
  var surface by remember { mutableStateOf<Surface?>(null) }

  val player = remember {
    ScreenPlayer(
      context,
      onConfig = { w, h -> video = IntSize(w, h) },
      onCursor = { x, y -> cursor = if (x == 0xFFFF) Offset(-1f, -1f) else Offset(x / 65535f, y / 65535f) },
      onStatus = { status = it },
    )
  }

  BackHandler(onBack = onExit)
  DisposableEffect(Unit) {
    val old = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    val ctl = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
    ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    ctl?.hide(WindowInsetsCompat.Type.systemBars())
    view.keepScreenOn = true
    onDispose {
      player.stop()
      ctl?.show(WindowInsetsCompat.Type.systemBars())
      activity?.requestedOrientation = old
    }
  }
  // Stream only while visible: nothing is captured or sent with the app in the background.
  LifecycleStartEffect(surface, half) {
    surface?.let { player.start(it, half) }
    onStopOrDispose { player.stop() }
  }
  // v1.4 A: PC sound turned on from this screen stops when the app goes to the background or
  // the user leaves the Screen view, and comes back with the picture. "Phone as speaker"
  // started from More or a widget is not ours and keeps playing (see SpeakerService.owner).
  LifecycleStartEffect(Unit) {
    if (screenSound && !SpeakerService.isOn) SpeakerService.startForScreen(context)
    onStopOrDispose {
      // Resume later only if our sound was still playing (not stopped from its notification).
      screenSound = screenSound && SpeakerService.isOn && SpeakerService.owner == SpeakerService.OWNER_SCREEN
      SpeakerService.stopForScreen(context)
    }
  }

  // Where the video sits inside the screen (fitted, centred), before zoom.
  fun fitted(): FloatArray? {
    val v = video ?: return null
    if (area.width == 0) return null
    val s = min(area.width / v.width.toFloat(), area.height / v.height.toFloat())
    val w = v.width * s
    val h = v.height * s
    return floatArrayOf((area.width - w) / 2, (area.height - h) / 2, w, h)
  }

  /** Screen point → PC position (0..65535), undoing zoom and pan. Null if outside the picture (unless [clamp]). */
  fun toPc(p: Offset, clamp: Boolean = false): Pair<Int, Int>? {
    val r = fitted() ?: return null
    val cx = area.width / 2f
    val cy = area.height / 2f
    val qx = cx + (p.x - cx - pan.x) / scale
    val qy = cy + (p.y - cy - pan.y) / scale
    var nx = (qx - r[0]) / r[2]
    var ny = (qy - r[1]) / r[3]
    if (clamp) { nx = nx.coerceIn(0f, 1f); ny = ny.coerceIn(0f, 1f) }
    if (nx < 0f || ny < 0f || nx > 1f || ny > 1f) return null
    return (nx * 65535).toInt() to (ny * 65535).toInt()
  }

  // A finger held still sends no events, so repeat the current touch state; the PC lifts
  // fingers after 0.6 s of silence (safety net), which would otherwise break long-presses.
  LaunchedEffect(Unit) {
    while (true) {
      delay(150)
      val p = feed.points
      if (p.isNotEmpty() && SystemClock.uptimeMillis() - feed.at > 150) {
        conn.touch(p)
        feed.at = SystemClock.uptimeMillis()
      }
    }
  }
  LaunchedEffect(toast) {
    if (toast != null) { delay(1200); toast = null }
  }

  fun clampPan(p: Offset): Offset {
    val maxX = area.width * (scale - 1) / 2
    val maxY = area.height * (scale - 1) / 2
    return Offset(p.x.coerceIn(-maxX, maxX), p.y.coerceIn(-maxY, maxY))
  }

  Box(
    Modifier.fillMaxSize().background(Color.Black)
      .onSizeChanged { area = it }
      .pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
          val first = awaitFirstDown(requireUnconsumed = false)
          if (touchModeNow) {
            // Touch mode: every finger is a real touch point on the PC (ids 0..9).
            val ids = LinkedHashMap<Long, Int>()
            fun sendAll(down: List<PointerInputChange>) {
              ids.keys.retainAll(down.map { it.id.value }.toSet())
              val pts = down.mapNotNull { c ->
                val id = ids.getOrPut(c.id.value) { (0..9).firstOrNull { it !in ids.values } ?: return@mapNotNull null }
                toPc(c.position, clamp = true)?.let { (x, y) -> Triple(id, x, y) }
              }
              feed.points = pts
              feed.at = SystemClock.uptimeMillis()
              conn.touch(pts)
            }
            try {
              sendAll(listOf(first))
              while (true) {
                val ev = awaitPointerEvent()
                val down = ev.changes.filter { it.pressed }
                if (down.isEmpty()) break
                sendAll(down)
                ev.changes.forEach { it.consume() }
              }
            } finally {
              feed.points = emptyList()
              conn.touch(emptyList())
            }
            return@awaitEachGesture
          }
          // v1.4.1 mouse mode: relative, like the touchpad. The pointer stays where it is and
          // follows the finger's movement at the picture's on-screen scale (so it tracks the
          // finger visually at any zoom). Tap = left click at the pointer, hold = right click,
          // tap then touch again and move (or hold) = drag, two fingers = zoom / pan / scroll,
          // two-finger tap = right click.
          // Started on the toolbar or the typing bar (they claim their touches): not for the PC.
          if (first.isConsumed) return@awaitEachGesture
          val start = first.position
          val startAt = first.uptimeMillis
          val wantsDrag = startAt - mouse.lastTapUp < DOUBLE_TAP_MS
          var mode = 0 // 0 undecided, 1 moving, 2 two-finger, 3 long-pressed (right click sent), 4 dragging (left held)
          var scrollAcc = 0f
          var upAt = startAt
          var cancelled = false
          var twoTap = false
          var twoAt = 0L
          var twoTravel = 0f
          var absolute: Boolean? = null // null = not decided yet in this gesture
          fun moveBy(d: Offset) {
            if (d == Offset.Zero) return
            val r = fitted() ?: return
            val pw = r[2] * scale
            val ph = r[3] * scale
            if (pw <= 0f || ph <= 0f) return
            val now = SystemClock.uptimeMillis()
            val useAbs = absolute ?: run {
              val c = cursor
              when {
                now - mouse.at < CHAIN_MS -> true // carry on from our own last position (the stream lags)
                c.x >= 0f -> { mouse.x = c.x * 65535f; mouse.y = c.y * 65535f; true }
                else -> false // pointer hidden or on another monitor: plain relative moves
              }
            }.also { absolute = it }
            if (useAbs) {
              // ABS_MOVE from where the pointer is now, so it follows the finger's path exactly
              // (no Windows pointer acceleration, no guessing the PC's resolution).
              mouse.x = (mouse.x + d.x / pw * 65535f).coerceIn(0f, 65535f)
              mouse.y = (mouse.y + d.y / ph * 65535f).coerceIn(0f, 65535f)
              conn.moveTo(mouse.x.roundToInt(), mouse.y.roundToInt())
              mouse.at = now
            } else {
              // MOVE in PC pixels: video pixels (doubled in Smooth quality) per phone pixel.
              val v = video ?: return
              val k = v.width * (if (half) 2f else 1f) / pw
              mouse.remX += d.x * k
              mouse.remY += d.y * k
              val ix = mouse.remX.toInt()
              val iy = mouse.remY.toInt()
              mouse.remX -= ix
              mouse.remY -= iy
              conn.move(ix, iy)
            }
          }
          try {
            while (true) {
              val ev = if (mode == 0) {
                val left = startAt + LONG_PRESS_MS - SystemClock.uptimeMillis()
                if (left <= 0) null else withTimeoutOrNull(left) { awaitPointerEvent() }
              } else {
                awaitPointerEvent()
              }
              if (ev == null) {
                // Held still: the second touch of a double tap starts a drag, otherwise right click.
                if (wantsDrag) {
                  conn.button(Mouse.LEFT, true); mode = 4
                } else {
                  conn.click(Mouse.RIGHT); mode = 3
                }
                haptic()
                continue
              }
              val down = ev.changes.filter { it.pressed }
              if (down.isEmpty()) {
                upAt = ev.changes.maxOf { it.uptimeMillis }
                // A system gesture or palm rejection took the touch: never click for that.
                cancelled = ev.changes.all { it.isConsumed }
                break
              }
              if (down.size >= 2 && mode != 4) {
                // Two fingers: pinch to zoom the picture, drag to pan it (or scroll the PC when not zoomed).
                if (mode != 2) { twoTap = mode == 0; twoAt = ev.changes.maxOf { it.uptimeMillis } }
                mode = 2
                val a = down[0]; val b = down[1]
                val prevSpan = hypot(a.previousPosition.x - b.previousPosition.x, a.previousPosition.y - b.previousPosition.y)
                val span = hypot(a.position.x - b.position.x, a.position.y - b.position.y)
                val move = (a.positionChange() + b.positionChange()) / 2f
                twoTravel += move.getDistance() + abs(span - prevSpan)
                if (prevSpan > 0f && abs(span - prevSpan) > 1f) {
                  scale = (scale * span / prevSpan).coerceIn(1f, 5f)
                }
                if (scale > 1.02f) {
                  pan = clampPan(pan + move)
                } else {
                  pan = Offset.Zero
                  scrollAcc += move.y / density * 4f
                  val i = scrollAcc.toInt()
                  scrollAcc -= i
                  if (i != 0) conn.scroll(i)
                }
                ev.changes.forEach { it.consume() }
                continue
              }
              if (mode == 2) { ev.changes.forEach { it.consume() }; continue } // one finger left after a pinch
              val c = down.firstOrNull { it.id == first.id } ?: down[0]
              if (mode == 0) {
                if ((c.position - start).getDistance() > slop) {
                  if (wantsDrag) {
                    // Tap, then touch again and move = drag (select text, move windows), like the touchpad.
                    conn.button(Mouse.LEFT, true); haptic(); mode = 4
                  } else {
                    mode = 1
                  }
                  moveBy(c.position - start) // include the slop, so no movement is lost
                }
              } else {
                moveBy(c.positionChange())
              }
              c.consume()
            }
          } finally {
            // Also runs if the screen closes mid-drag, so the button can't stay held on the PC.
            if (mode == 4) conn.button(Mouse.LEFT, false)
          }
          when {
            mode == 0 && !cancelled -> { conn.click(Mouse.LEFT); haptic(); mouse.lastTapUp = upAt }
            mode == 2 && twoTap && !cancelled && upAt - twoAt < 300 && twoTravel < slop * 2 -> {
              conn.click(Mouse.RIGHT); haptic(); mouse.lastTapUp = 0L
            }
            else -> mouse.lastTapUp = 0L
          }
        }
      },
  ) {
    val r = fitted()
    val d = LocalDensity.current
    // One TextureView for the whole session (only its size changes), so the decoder's
    // surface is never torn down when the first frame arrives.
    Box(
      if (r == null) Modifier.size(1.dp) else Modifier
        .padding(start = with(d) { r[0].toDp() }, top = with(d) { r[1].toDp() })
        .size(with(d) { r[2].toDp() }, with(d) { r[3].toDp() })
        .graphicsLayer {
          // Zoom around the screen centre, expressed relative to this box.
          transformOrigin = androidx.compose.ui.graphics.TransformOrigin(
            (area.width / 2f - r[0]) / r[2], (area.height / 2f - r[1]) / r[3],
          )
          scaleX = scale
          scaleY = scale
          translationX = pan.x
          translationY = pan.y
        },
    ) {
      VideoSurface(onSurface = { surface = it })
      // The PC's pointer, drawn here because the stream doesn't include it.
      if (r != null) Canvas(Modifier.fillMaxSize()) {
          if (cursor.x >= 0f) {
            val p = Offset(cursor.x * size.width, cursor.y * size.height)
            val k = density / scale // 1 dp, kept the same size on screen when zoomed in
            val path = Path().apply {
              moveTo(p.x, p.y)
              lineTo(p.x, p.y + 18 * k)
              lineTo(p.x + 5 * k, p.y + 14 * k)
              lineTo(p.x + 12 * k, p.y + 13 * k)
              close()
            }
            drawPath(path, Color.White)
            drawPath(path, Color.Black, style = Stroke(width = 1.2f * k))
          }
      }
    }

    status?.let {
      Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Spacer(Modifier.size(12.dp))
        Text(it, color = Color.White, style = MaterialTheme.typography.bodyMedium)
      }
    }

    Toolbar(
      Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.displayCutout).padding(top = 6.dp),
      half = half,
      zoomed = scale > 1.02f,
      typing = typing,
      touchMode = touchMode,
      soundOn = speaker is SpeakerState.Playing || speaker is SpeakerState.Connecting,
      onExit = onExit,
      onQuality = { half = !half; toast = if (half) "Smooth" else "Sharp" },
      onKeyboard = { typing = !typing },
      onResetZoom = { scale = 1f; pan = Offset.Zero },
      onMode = {
        touchMode = !touchMode
        scale = 1f
        pan = Offset.Zero
        toast = if (touchMode) "Touch mode" else "Mouse mode"
      },
      onSound = {
        val on = speaker is SpeakerState.Playing || speaker is SpeakerState.Connecting
        // v1.4 A: started here = owned by the Screen view (stops when leaving it); turning it
        // off here is an explicit choice, so it stops whoever started it.
        screenSound = !on
        if (on) SpeakerService.stop(context) else SpeakerService.startForScreen(context)
        toast = if (on) "Sound off" else "Sound on phone"
      },
    )
    // v1.4.1: glowing HD badge while the picture is Sharp (full resolution) and at least 720p.
    val v = video
    if (!half && status == null && v != null && (v.width >= 1280 || v.height >= 720)) {
      HdBadge(Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.displayCutout).padding(top = 16.dp, end = 16.dp))
    }
    toast?.let {
      Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(50), color = Color.Black.copy(alpha = 0.7f)) {
        Text(it, color = Color.White, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
      }
    }
    if (typing) {
      QuickTyping(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.displayCutout))
    }
  }
}

/** Small flat "HD" tag in the red accent with a soft, slowly pulsing glow (drawn, so no recomposition per frame). */
@Composable
private fun HdBadge(modifier: Modifier) {
  val pulse = rememberInfiniteTransition(label = "hd")
  val glow by pulse.animateFloat(
    initialValue = 0.45f, targetValue = 1f,
    animationSpec = infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    label = "hdGlow",
  )
  val shape = RoundedCornerShape(6.dp)
  Box(
    modifier
      .semantics { contentDescription = "HD, full resolution" }
      .drawBehind {
        // Glow: a few widening, faint red layers behind the tag (works on every Android version).
        val step = 2.5.dp.toPx()
        val cr = 6.dp.toPx()
        for (i in 4 downTo 1) {
          val g = step * i
          drawRoundRect(
            Jn.Red.copy(alpha = 0.075f * glow),
            topLeft = Offset(-g, -g),
            size = Size(size.width + 2 * g, size.height + 2 * g),
            cornerRadius = CornerRadius(cr + g),
          )
        }
      }
      .background(Color.Black.copy(alpha = 0.6f), shape)
      .border(1.dp, Jn.Red, shape)
      .padding(horizontal = 7.dp, vertical = 2.dp),
  ) {
    Text(
      "HD",
      color = Jn.Red,
      style = MaterialTheme.typography.labelMedium.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.5.sp,
        shadow = Shadow(Jn.Red.copy(alpha = 0.9f), Offset.Zero, blurRadius = 10f),
      ),
    )
  }
}

@Composable
private fun VideoSurface(onSurface: (Surface?) -> Unit) {
  val cb by rememberUpdatedState(onSurface)
  AndroidView(
    modifier = Modifier.fillMaxSize(),
    factory = { ctx ->
      TextureView(ctx).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
          var surface: Surface? = null
          override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
            surface = Surface(st)
            cb(surface)
          }
          override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
          override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            cb(null)
            surface?.release()
            return true
          }
          override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
      }
    },
  )
}

/**
 * v1.4.1: marks a touch that starts on this control as taken (after the control has seen it), so the
 * mouse-mode gesture behind it never clicks, right-clicks or drags on the PC for it.
 */
private fun Modifier.claimTouches() = pointerInput(Unit) {
  awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() }
}

@Composable
private fun Toolbar(
  modifier: Modifier,
  half: Boolean,
  zoomed: Boolean,
  typing: Boolean,
  touchMode: Boolean,
  soundOn: Boolean,
  onExit: () -> Unit,
  onQuality: () -> Unit,
  onKeyboard: () -> Unit,
  onResetZoom: () -> Unit,
  onMode: () -> Unit,
  onSound: () -> Unit,
) {
  val on = MaterialTheme.colorScheme.primary
  val off = MaterialTheme.colorScheme.onSurface
  Surface(modifier.claimTouches(), shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f)) {
    Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onExit) { Icon(Icons.Filled.Close, "Exit screen view") }
      IconButton(onClick = onMode) {
        Icon(if (touchMode) Icons.Filled.TouchApp else Icons.Filled.Mouse, if (touchMode) "Touch mode (tap for mouse mode)" else "Mouse mode (tap for touch mode)")
      }
      IconButton(onClick = onSound) {
        Icon(if (soundOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
          if (soundOn) "PC sound on phone: on" else "PC sound on phone: off", tint = if (soundOn) on else off)
      }
      IconButton(onClick = onQuality) { Icon(if (half) Icons.Filled.Sd else Icons.Filled.Hd, if (half) "Smooth quality" else "Sharp quality") }
      IconButton(onClick = onKeyboard) {
        Icon(Icons.Filled.Keyboard, if (typing) "Hide keyboard" else "Type on the PC", tint = if (typing) on else off)
      }
      if (zoomed) IconButton(onClick = onResetZoom) { Icon(Icons.Filled.ZoomOutMap, "Fit to screen") }
    }
  }
}

/** Compact typing bar for screen view: types live, plus Enter / Backspace / Esc. */
@Composable
private fun QuickTyping(modifier: Modifier) {
  val conn = app.conn
  val mark = "​"
  var value by remember { mutableStateOf(TextFieldValue(mark, TextRange(1))) }
  Surface(modifier.fillMaxWidth().claimTouches(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      OutlinedTextField(
        value = value,
        onValueChange = { next ->
          val hasMark = next.text.startsWith(mark)
          val oldBody = value.text.removePrefix(mark)
          val newBody = if (hasMark) next.text.substring(1) else next.text.replace(mark, "")
          var p = 0
          while (p < oldBody.length && p < newBody.length && oldBody[p] == newBody[p]) p++
          repeat(oldBody.length - p + if (hasMark) 0 else 1) { conn.tap(Vk.BACK) }
          newBody.substring(p).takeIf { it.isNotEmpty() }?.let { conn.text(it) }
          value = if (hasMark && newBody.length <= 40) next else TextFieldValue(mark + newBody.takeLast(40), TextRange(newBody.takeLast(40).length + 1))
        },
        label = { Text("Type on the PC") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { conn.tap(Vk.ENTER); value = TextFieldValue(mark, TextRange(1)) }),
        modifier = Modifier.weight(1f),
      )
      IconButton(onClick = { conn.tap(Vk.BACK) }) { Icon(Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace") }
      IconButton(onClick = { conn.tap(Vk.ENTER) }) { Icon(Icons.AutoMirrored.Filled.KeyboardReturn, "Enter") }
      TextButton(onClick = { conn.tap(Vk.ESC) }) { Text("Esc") }
    }
  }
}

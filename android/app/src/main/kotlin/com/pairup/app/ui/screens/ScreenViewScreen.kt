package com.pairup.app.ui.screens

import android.content.Context
import android.content.pm.ActivityInfo
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardBackspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import android.widget.Toast
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material.icons.filled.Sd
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.pointer.PointerInputChange
import android.os.SystemClock
import com.pairup.app.MainActivity
import com.pairup.app.SpeakerService
import com.pairup.app.SpeakerState
import com.pairup.app.actions.DeviceAuth
import kotlinx.coroutines.delay
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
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
import com.pairup.app.data.Vk
import com.pairup.app.net.Mouse
import com.pairup.app.net.Proto
import com.pairup.app.net.Streams
import com.pairup.app.ui.PairUpTheme
import com.pairup.app.ui.app
import com.pairup.app.ui.rememberHaptic
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Slider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pairup.app.net.DrawClient
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TextFields
import com.pairup.app.ui.Jn
import com.pairup.app.net.PadState
import com.pairup.app.net.SecureSocket
import com.pairup.app.ui.settings
import com.pairup.app.ui.screens.screenview.DockItem
import com.pairup.app.ui.screens.screenview.DrawColors
import com.pairup.app.ui.screens.screenview.DrawWidths
import com.pairup.app.ui.screens.screenview.LocalStroke
import com.pairup.app.ui.screens.screenview.ScreenDock
import com.pairup.app.ui.screens.screenview.claimTouches
import com.pairup.app.ui.screens.screenview.drawStrokes

/**
 * Decodes the PC's H.264 screen stream onto a Surface. Runs on its own thread; reconnects
 * after drops. Callbacks arrive on that thread (they only write Compose state).
 *
 * v1.4.3 quality switch: every start() is its own [Session] (own socket, own "alive" flag), so an
 * old loop can never close the new socket or keep running after a fast stop/start. start() and
 * stop() never block the UI thread: the old session is cancelled (socket closed, so its recv
 * fails at once) and the new thread waits for the old one to release its decoder before it
 * attaches one to the same Surface, while its TCP stream is already being opened.
 */
private class ScreenPlayer(
  private val context: Context,
  private val onConfig: (Int, Int) -> Unit,
  private val onCursor: (Int, Int) -> Unit,
  private val onStatus: (String?) -> Unit,
  private val onLocked: (Boolean) -> Unit = {},
) {
  private class Session(
    val surface: Surface,
    val half: Boolean,
    val displayIndex: Int,
    val label: String,
    @Volatile var prev: Session?,
  ) {
    @Volatile var alive = true
    @Volatile var socket: SecureSocket? = null
    @Volatile var thread: Thread? = null
    var lastKeyRequest = 0L

    fun cancel() {
      alive = false
      runCatching { socket?.close() }
    }
  }

  /** UI thread only. */
  private var current: Session? = null

  /** [label] is shown while the first connection is made ("Connecting…", "Smooth…"). */
  fun start(surface: Surface, half: Boolean, displayIndex: Int = 0, label: String = "Connecting…") {
    val old = current
    old?.cancel()
    val s = Session(surface, half, displayIndex, label, old)
    current = s
    s.thread = Thread({ loop(s) }, "pairup-screen").apply { isDaemon = true; start() }
  }

  fun stop() {
    current?.cancel()
    current = null
  }

  private fun requestKeyframe(s: Session) {
    val now = SystemClock.uptimeMillis()
    if (now - s.lastKeyRequest < 400) return // one is on its way; don't flood the encoder
    s.lastKeyRequest = now
    runCatching { s.socket?.send(byteArrayOf(1)) }
  }

  /** The previous session's decoder must be gone before ours uses the same Surface. */
  private fun waitForPrevious(s: Session) {
    val p = s.prev ?: return
    s.prev = null
    runCatching { p.thread?.join(1500) }
  }

  private class Packet(val type: Int, val buf: ByteArray)

  /**
   * Shows the newest finished picture and drops older ones that finished with it (showing them
   * all would only queue them up in front of the display). Returns how many came out.
   */
  private fun drainOutputs(c: MediaCodec, info: MediaCodec.BufferInfo, firstWaitUs: Long): Int {
    var n = 0
    var newest = -1
    var out = c.dequeueOutputBuffer(info, firstWaitUs)
    while (out >= 0 || out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
      if (out >= 0) {
        n++
        if (newest >= 0) c.releaseOutputBuffer(newest, false)
        newest = out
      }
      out = c.dequeueOutputBuffer(info, 0)
    }
    if (newest >= 0) c.releaseOutputBuffer(newest, true)
    return n
  }

  private fun loop(sess: Session) {
    var failures = 0
    fun status(t: String?) { if (sess.alive) onStatus(t) }
    while (sess.alive) {
      status(if (failures == 0) sess.label else "Reconnecting…")
      var codec: MediaCodec? = null
      var s: SecureSocket? = null
      var readerThread: Thread? = null
      try {
        s = Streams.open(context, Proto.STREAM_SCREEN)
        sess.socket = s
        if (!sess.alive) break // cancelled while connecting (cancel() may have missed this socket)
        s.send(byteArrayOf(if (sess.half) 1 else 0, 60, sess.displayIndex.coerceIn(0, 255).toByte(), 1))

        // Decouple socket recv() from MediaCodec input/output draining via a small bounded queue.
        // CURSOR messages are dispatched immediately on the reader thread; FRAME messages coalesce
        // on overflow so network reads never stall behind the decoder.
        val lock = ReentrantLock()
        val notEmpty = lock.newCondition()
        val queue = ArrayDeque<Packet>(8)
        var readerDone = false
        var readerErr: Exception? = null
        // No picture size after 12 s: this attempt is stuck, try a new one.
        s.setReadTimeout(12_000)
        var talks = false
        var overflowed = false

        readerThread = Thread({
          try {
            while (sess.alive) {
              val f = s.recv()
              if (f.isEmpty()) continue
              val type = f[0].toInt()
              if (type == 4 && !talks) {
                // This PC says something every second, so silence means the link is gone. Without
                // this the picture would just stay frozen.
                talks = true
                s.setReadTimeout(7_000)
              }
              if (type == 1 && !talks) s.setReadTimeout(0)
              if (type == 3) { // CURSOR
                if (f.size >= 5 && sess.alive) onCursor(le16(f, 1), le16(f, 3))
                continue
              }
              val buf = f.copyOfRange(1, f.size)
              val len = buf.size
              when (type) {
                1 -> { // CONFIG
                  if (len < 4) continue
                  lock.withLock {
                    queue.removeAll { it.type == 2 }
                    queue.addLast(Packet(1, buf))
                    notEmpty.signal()
                  }
                }
                2 -> { // FRAME
                  // "Arrived": the PC measures the link with these and never lets video pile up
                  // on a slow one (older PCs ignore them).
                  s.send(ARRIVED)
                  if (len < 5) continue
                  if (sess.alive) onCursor(le16(buf, 1), le16(buf, 3))
                  val isKey = buf[0].toInt() and 1 != 0
                  lock.withLock {
                    if (queue.size >= 6) {
                      if (isKey) {
                        queue.removeAll { it.type == 2 }
                        queue.addLast(Packet(2, buf))
                      } else {
                        overflowed = true
                      }
                    } else {
                      queue.addLast(Packet(2, buf))
                    }
                    notEmpty.signal()
                  }
                }
              }
            }
          } catch (e: Exception) {
            if (sess.alive) {
              lock.withLock { readerErr = e }
            }
          } finally {
            lock.withLock {
              readerDone = true
              notEmpty.signalAll()
            }
          }
        }, "pairup-screen-rx").apply { isDaemon = true; start() }

        var w = 0
        var h = 0
        var pts = 0L
        var needKey = true // after a (re)built decoder or a dropped frame: skip to the next keyframe
        val info = MediaCodec.BufferInfo()
        // Frames given to the decoder whose picture hasn't come out yet, and when to stop waiting
        // for them (some decoders hold one back).
        var decoding = 0
        var decodeUntil = 0L
        while (sess.alive) {
          // Show each picture the moment it is decoded, not when the next frame arrives: that
          // cost a whole frame of delay, and hid the last change on a still desktop.
          val dec = codec
          if (dec != null && decoding > 0) {
            try {
              while (sess.alive && decoding > 0 && SystemClock.uptimeMillis() < decodeUntil && lock.withLock { queue.isEmpty() && !readerDone }) {
                decoding -= drainOutputs(dec, info, 3_000)
              }
            } catch (_: IllegalStateException) {
              // Handled below, when the next frame meets the broken decoder.
            }
            if (SystemClock.uptimeMillis() >= decodeUntil) decoding = 0
          }
          var pkt: Packet? = null
          var dropped = false
          var err: Exception? = null
          lock.withLock {
            while (queue.isEmpty() && !readerDone && sess.alive) {
              notEmpty.await()
            }
            if (overflowed) {
              overflowed = false
              dropped = true
            }
            pkt = queue.removeFirstOrNull()
            if (pkt == null && readerDone) {
              err = readerErr
            }
          }
          if (!sess.alive) break
          if (dropped) {
            needKey = true
            requestKeyframe(sess)
          }
          if (pkt == null) {
            if (err != null) throw err
            break
          }
          val buf = pkt.buf
          val len = buf.size
          when (pkt.type) {
            1 -> { // CONFIG
              onLocked(false)
              w = (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8)
              h = (buf[2].toInt() and 0xFF) or ((buf[3].toInt() and 0xFF) shl 8)
              runCatching { codec?.stop() }
              runCatching { codec?.release() }
              codec = null
              waitForPrevious(sess)
              if (!sess.alive) break
              codec = newDecoderRetrying(sess, w, h)
              needKey = true
              if (sess.alive) onConfig(w, h)
              status(null)
              failures = 0
            }
            2 -> { // FRAME
              val key = buf[0].toInt() and 1 != 0
              val c = codec ?: continue
              if (needKey && !key) { requestKeyframe(sess); continue } // a P-frame now would only smear
              try {
                // Drain completed outputs before requesting an input buffer to avoid spurious stalls.
                drainOutputs(c, info, 0)
                var idx = c.dequeueInputBuffer(4_000)
                if (idx < 0) {
                  var tries = 0
                  while (idx < 0 && tries < 2 && sess.alive) {
                    drainOutputs(c, info, 4_000)
                    idx = c.dequeueInputBuffer(12_000)
                    tries++
                  }
                }
                if (idx < 0) {
                  needKey = true
                  requestKeyframe(sess) // decoder is genuinely behind: skip ahead cleanly
                } else {
                  c.getInputBuffer(idx)!!.apply { clear(); put(buf, 5, len - 5) }
                  pts = max(pts + 1L, System.nanoTime() / 1000L)
                  c.queueInputBuffer(idx, 0, len - 5, pts, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                  if (key) needKey = false
                  decoding++
                  decodeUntil = SystemClock.uptimeMillis() + 120
                }
                decoding = max(0, decoding - drainOutputs(c, info, 0))
              } catch (e: IllegalStateException) {
                // Decoder broke (e.g. surface changed): rebuild it and ask for a fresh keyframe.
                runCatching { c.release() }
                codec = null
                if (!sess.alive) break
                codec = newDecoderRetrying(sess, w, h)
                needKey = true
                sess.lastKeyRequest = 0L
                requestKeyframe(sess)
              }
            }
            5 -> { // LOCKED
              onLocked(buf.isNotEmpty() && buf[0].toInt() != 0)
              status(null)
              failures = 0
            }
          }
        }
      } catch (e: Streams.NotPaired) {
        status("Pair with a PC first.")
        return
      } catch (e: Exception) {
        if (!sess.alive) break
        failures++
        status(if (failures > 3) "Can't reach the PC" else "Reconnecting…")
        // Short first retry: right after a quality switch the PC may still be letting go of
        // the old stream.
        runCatching { Thread.sleep(if (failures == 1) 250L else min(700L * failures, 2500L)) }
      } finally {
        runCatching { s?.close() }
        runCatching { readerThread?.join(500) }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        if (sess.socket === s) sess.socket = null
      }
    }
  }

  /** The Surface may still be attached to the previous decoder for a moment: retry briefly. */
  private fun newDecoderRetrying(sess: Session, w: Int, h: Int): MediaCodec {
    var last: Exception? = null
    repeat(4) {
      if (!sess.alive) throw IllegalStateException("stopped")
      try {
        return newDecoder(sess.surface, w, h)
      } catch (e: Exception) {
        last = e
        Thread.sleep(120)
      }
    }
    throw last ?: IllegalStateException("no decoder")
  }

  private fun newDecoder(surface: Surface, w: Int, h: Int): MediaCodec {
    val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
    fmt.setInteger(MediaFormat.KEY_PRIORITY, 0) // realtime
    val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    try {
      c.configure(fmt, surface, null, 0)
      c.start()
    } catch (e: Exception) {
      runCatching { c.release() }
      throw e
    }
    return c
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

private val ARRIVED = byteArrayOf(2)
private const val LONG_PRESS_MS = 450L
private const val DOUBLE_TAP_MS = 300L
private const val CHAIN_MS = 250L
private const val LOCAL_HOLD_MS = 600L // ignore the PC's stale cursor reports this long after a local move

/** Current fingers in Touch mode, re-sent as a heartbeat while they rest. */
private class TouchFeed {
  @Volatile var points: List<Triple<Int, Int, Int>> = emptyList()
  @Volatile var at = 0L
}

@Composable
fun ScreenViewScreen(displayIndex: Int = 0, onExit: () -> Unit) {
  PairUpTheme(theme = 2) { ScreenViewContent(displayIndex, onExit) }
}

@Composable
private fun ScreenViewContent(displayIndex: Int, onExit: () -> Unit) {
  val context = LocalContext.current
  val activity = LocalActivity.current
  val view = LocalView.current
  val conn = app.conn
  val haptic by rememberUpdatedState(rememberHaptic())

  var video by remember { mutableStateOf<IntSize?>(null) }
  var targetCursor by remember { mutableStateOf(Offset(-1f, -1f)) }
  var displayCursor by remember { mutableStateOf(Offset(-1f, -1f)) }
  var status by remember { mutableStateOf<String?>("Connecting…") }
  var pcLocked by remember { mutableStateOf(false) }
  var showSetPin by remember { mutableStateOf(false) }
  val caps by conn.caps.collectAsState()
  val pc by app.prefs.pc.collectAsState()
  val hasUnlockSecret by app.prefs.unlockSecretSet.collectAsState()
  var typing by rememberSaveable { mutableStateOf(false) }
  // The full PC keyboard under the picture.
  var keysOn by rememberSaveable { mutableStateOf(false) }
  // Mouse mode: relative pointer (moves with the finger), tap = click, hold = left button held
  // (drag), two-finger tap = right click, pinch zooms the picture.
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
  // v1.4.3: the controls dock (a dot on the edge) and drawing over the PC screen.
  var dockOpen by remember { mutableStateOf(false) }
  var colorsOpen by remember { mutableStateOf(false) }
  var drawMode by rememberSaveable { mutableStateOf(false) }
  var gamepadOn by rememberSaveable { mutableStateOf(false) }
  val pad = remember { Pad() }
  var drawColor by rememberSaveable { mutableIntStateOf(0) }
  var drawWidth by rememberSaveable { mutableIntStateOf(1) }
  val s = settings()
  // Shown on the phone until Undo / Clear. The PC draws the very same strokes (same coordinates)
  // into the video, so keeping our copy hides the stream's lag and lines up exactly; the sender
  // replays them if its stream has to reconnect, so both sides stay the same.
  val strokes = remember { mutableStateListOf<LocalStroke>() }
  // Which PC monitor is shown; the dock's monitor button switches it mid-stream.
  var display by rememberSaveable { mutableIntStateOf(displayIndex) }
  var displays by remember { mutableStateOf<List<com.pairup.app.net.PcDisplay>>(emptyList()) }
  LaunchedEffect(Unit) {
    displays = runCatching {
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Streams.listDisplays(context) }
    }.getOrDefault(emptyList()).sortedBy { it.index }
  }
  // One drawing layer per monitor: the PC puts it over the monitor being viewed when it opens.
  val draw = remember(display) { DrawClient(context.applicationContext) { msg -> toast = msg } }
  DisposableEffect(draw) { onDispose { draw.close() } }
  // Set by monitor switch: what to show while the new stream starts.
  var switchLabel by remember { mutableStateOf<String?>(null) }

  val player = remember {
    ScreenPlayer(
      context,
      onConfig = { w, h ->
        if (video != null && video?.height != h) toast = "${h}p"
        video = IntSize(w, h)
      },
      onCursor = { x, y ->
        // While the finger is driving the pointer, the PC's reported position is stale (it is
        // still catching up), so applying it would yank the phone cursor backwards (rubber band).
        if (SystemClock.uptimeMillis() - mouse.at >= LOCAL_HOLD_MS) {
          targetCursor = if (x == 0xFFFF) Offset(-1f, -1f) else Offset(x / 65535f, y / 65535f)
        }
      },
      onStatus = { status = it },
      onLocked = { pcLocked = it },
    )
  }

  LaunchedEffect(Unit) {
    conn.unlockReply.collect { st ->
      val msg = when (st) {
        Proto.UNLOCK_TYPED -> "Unlock sent to ${pc?.name ?: "PC"}"
        Proto.UNLOCK_NOT_LOCKED -> "PC is already unlocked"
        Proto.UNLOCK_NOT_SET_UP -> "Lock screen service is not set up on PC"
        else -> "Could not type on PC lock screen"
      }
      toast = msg
    }
  }

  // Smooth 120 Hz cursor interpolation at display refresh rate.
  LaunchedEffect(Unit) {
    var lastNs = 0L
    while (true) {
      withFrameNanos { nowNs ->
        val target = targetCursor
        val cur = displayCursor
        if (target.x < 0f) {
          if (cur.x >= 0f) displayCursor = target
          lastNs = nowNs
          return@withFrameNanos
        }
        if (cur.x < 0f) {
          displayCursor = target
          lastNs = nowNs
          return@withFrameNanos
        }
        val dt = if (lastNs == 0L) 0.008f else ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
        lastNs = nowNs
        val dx = target.x - cur.x
        val dy = target.y - cur.y
        if (abs(dx) < 0.0002f && abs(dy) < 0.0002f) {
          if (cur != target) displayCursor = target
        } else {
          val alpha = 1f - exp(-45f * dt)
          displayCursor = Offset(cur.x + dx * alpha, cur.y + dy * alpha)
        }
      }
    }
  }

  LaunchedEffect(gamepadOn) {
    if (!gamepadOn) {
      conn.gamepadOff()
      return@LaunchedEffect
    }
    var last: com.pairup.app.net.PadState? = null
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
  DisposableEffect(Unit) { onDispose { conn.gamepadOff() } }

  BackHandler(onBack = {
    when {
      keysOn && !dockOpen && !colorsOpen -> keysOn = false
      gamepadOn && !dockOpen && !colorsOpen -> gamepadOn = false
      dockOpen || colorsOpen -> { dockOpen = false; colorsOpen = false }
      typing -> typing = false
      drawMode -> drawMode = false
      else -> onExit()
    }
  })
  DisposableEffect(Unit) {
    val old = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    val ctl = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
    ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    ctl?.hide(WindowInsetsCompat.Type.systemBars())
    view.keepScreenOn = true
    onDispose {
      player.stop() // the drawing layer is closed by its own effect (the PC removes the drawings)
      ctl?.show(WindowInsetsCompat.Type.systemBars())
      activity?.requestedOrientation = old
    }
  }
  // Stream only while visible: nothing is captured or sent with the app in the background.
  LifecycleStartEffect(surface, display) {
    surface?.let { player.start(it, false, display, switchLabel ?: "Connecting…") }
    switchLabel = null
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
    if (toast != null) { delay(1600); toast = null }
  }

  fun clampPan(p: Offset): Offset {
    val maxX = area.width * (scale - 1) / 2
    val maxY = area.height * (scale - 1) / 2
    return Offset(p.x.coerceIn(-maxX, maxX), p.y.coerceIn(-maxY, maxY))
  }

  Column(Modifier.fillMaxSize().background(Color.Black)) {
  Box(
    Modifier.fillMaxWidth().weight(1f).background(Color.Black)
      .systemGestureExclusion()
      .onSizeChanged { area = it }
      .pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
          val first = awaitFirstDown(requireUnconsumed = false)
          // Started on the dock or the typing bar (they claim their touches): never for the PC.
          if (first.isConsumed) return@awaitEachGesture
          if (dockOpen || colorsOpen || typing) {
            // Touching outside the open dock / typing bar just closes it; nothing reaches the PC.
            dockOpen = false
            colorsOpen = false
            typing = false
            first.consume()
            while (true) {
              val ev = awaitPointerEvent()
              ev.changes.forEach { it.consume() }
              if (ev.changes.none { it.pressed }) break
            }
            return@awaitEachGesture
          }
          if (drawMode) {
            // v1.4.3 Draw mode: one finger draws (nothing is sent as mouse / touch input), two
            // fingers zoom and pan the picture. A stroke starts once the finger moves past the
            // touch slop, so a pinch's first finger doesn't leave a mark; a tap draws a dot.
            val color = DrawColors[drawColor]
            val width = DrawWidths[drawWidth]
            val start = first.position
            var stroke: LocalStroke? = null
            var last: Pair<Int, Int>? = null
            var pinched = false
            var cancelled = false
            fun begin(p: Offset) {
              val pc = toPc(p, clamp = true) ?: return
              val s = LocalStroke(color, width)
              s.points.add(Offset(pc.first / 65535f, pc.second / 65535f))
              strokes.add(s)
              stroke = s
              last = pc
              draw.start(color, width, pc.first, pc.second)
            }
            fun extend(p: Offset) {
              val s = stroke ?: return
              val pc = toPc(p, clamp = true) ?: return
              val l = last
              // Coalesce: skip points closer than ~1 PC pixel to the previous one.
              if (l != null && abs(pc.first - l.first) + abs(pc.second - l.second) < DRAW_MIN_STEP) return
              s.points.add(Offset(pc.first / 65535f, pc.second / 65535f))
              last = pc
              draw.point(pc.first, pc.second)
            }
            fun finish() {
              if (stroke != null) draw.end()
              stroke = null
            }
            first.consume()
            try {
              while (true) {
                val ev = awaitPointerEvent()
                val down = ev.changes.filter { it.pressed }
                if (down.isEmpty()) {
                  cancelled = ev.changes.all { it.isConsumed }
                  break
                }
                if (down.size >= 2) {
                  finish() // a second finger ends the stroke (it stays)
                  pinched = true
                  val a = down[0]; val b = down[1]
                  val prevSpan = hypot(a.previousPosition.x - b.previousPosition.x, a.previousPosition.y - b.previousPosition.y)
                  val span = hypot(a.position.x - b.position.x, a.position.y - b.position.y)
                  val move = (a.positionChange() + b.positionChange()) / 2f
                  if (prevSpan > 0f && abs(span - prevSpan) > 1f) scale = (scale * span / prevSpan).coerceIn(1f, 5f)
                  pan = if (scale > 1.02f) clampPan(pan + move) else Offset.Zero
                  ev.changes.forEach { it.consume() }
                  continue
                }
                if (pinched) { ev.changes.forEach { it.consume() }; continue }
                val c = down.firstOrNull { it.id == first.id } ?: down[0]
                if (stroke == null) {
                  if ((c.position - start).getDistance() > slop) { begin(start); extend(c.position) }
                } else {
                  extend(c.position)
                }
                c.consume()
              }
              if (stroke == null && !pinched && !cancelled) begin(start) // a tap: a dot
            } finally {
              finish()
            }
            return@awaitEachGesture
          }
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
          // finger visually at any zoom). Tap = left click at the pointer, hold = the left button
          // stays down until the finger lifts (as does tapping, then touching again and moving),
          // two fingers = zoom / pan / scroll,
          // two-finger tap = right click.
          val start = first.position
          val startAt = first.uptimeMillis
          val wantsDrag = startAt - mouse.lastTapUp < DOUBLE_TAP_MS
          var mode = 0 // 0 undecided, 1 moving, 2 two-finger, 4 dragging (left held)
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
              val c = targetCursor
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
              targetCursor = Offset(mouse.x / 65535f, mouse.y / 65535f)
              displayCursor = targetCursor // snap: the finger's position is the truth, no smoothing lag
              conn.moveTo(mouse.x.roundToInt(), mouse.y.roundToInt())
              mouse.at = now
            } else {
              // MOVE in PC pixels: video pixels (doubled in Smooth quality) per phone pixel.
              val v = video ?: return
              val k = (displays.firstOrNull { it.index == display }?.width ?: maxOf(v.width, 1920)) / pw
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
                // Held still: the left button goes down and stays down until the finger lifts.
                conn.button(Mouse.LEFT, true); mode = 4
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
                if ((c.position - start).getDistance() > slop * 0.6f) {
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
      // Drawings and the PC's pointer, in the video's own box so they zoom and pan with it.
      val cursorPath = remember { Path() }
      if (r != null) Canvas(Modifier.fillMaxSize()) {
          drawStrokes(strokes)
          val c = displayCursor
          if (c.x >= 0f) {
            val p = Offset(c.x * size.width, c.y * size.height)
            val k = density / scale // 1 dp, kept the same size on screen when zoomed in
            cursorPath.reset()
            cursorPath.moveTo(p.x, p.y)
            cursorPath.lineTo(p.x, p.y + 18 * k)
            cursorPath.lineTo(p.x + 5 * k, p.y + 14 * k)
            cursorPath.lineTo(p.x + 12 * k, p.y + 13 * k)
            cursorPath.close()
            drawPath(cursorPath, Color.White)
            drawPath(cursorPath, Color.Black, style = Stroke(width = 1.2f * k))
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

    toast?.let {
      Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(50), color = Color.Black.copy(alpha = 0.7f)) {
        Text(it, color = Color.White, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
      }
    }
    if (typing) {
      QuickTyping(
        modifier = Modifier
          .align(Alignment.TopCenter)
          .windowInsetsPadding(WindowInsets.displayCutout)
          .padding(top = 10.dp),
        onSwapToQwerty = { typing = false; keysOn = true },
        onDismiss = { typing = false },
      )
    }

    val soundOn = speaker is SpeakerState.Playing || speaker is SpeakerState.Connecting
    val items = buildList {
      add(DockItem(Icons.Filled.Close, "Exit screen view") { dockOpen = false; onExit() })
      add(DockItem(Icons.Filled.Keyboard, if (typing || keysOn) "Hide keyboard" else "Keyboard", active = typing || keysOn) {
        if (typing || keysOn) {
          typing = false
          keysOn = false
        } else {
          typing = true
        }
        drawMode = false
        dockOpen = false
      })
      add(DockItem(
        if (touchMode) Icons.Filled.TouchApp else Icons.Filled.Mouse,
        if (touchMode) "Touch mode (tap for mouse mode)" else "Mouse mode (tap for touch mode)",
      ) {
        touchMode = !touchMode
        drawMode = false
        scale = 1f
        pan = Offset.Zero
        dockOpen = false
        toast = if (touchMode) "Touch mode" else "Mouse mode"
      })
      add(DockItem(Icons.Filled.Draw, if (drawMode) "Drawing on (tap to stop)" else "Draw on the PC screen", active = drawMode) {
        drawMode = !drawMode
        colorsOpen = false
        dockOpen = false
        if (drawMode) toast = "Draw: one finger draws, two fingers zoom"
      })
      add(DockItem(Icons.Filled.SportsEsports, if (gamepadOn) "Hide gamepad" else "Gamepad", active = gamepadOn) {
        gamepadOn = !gamepadOn
        if (gamepadOn) {
          drawMode = false
          typing = false
          keysOn = false
        }
        dockOpen = false
      })
      if (!drawMode && strokes.isNotEmpty()) add(DockItem(Icons.Filled.DeleteSweep, "Clear drawings") {
        strokes.clear(); draw.clear(); dockOpen = false
      })
      add(DockItem(
        if (soundOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
        if (soundOn) "PC sound on phone: on" else "PC sound on phone: off",
        active = soundOn,
      ) {
        // v1.4 A: started here = owned by the Screen view (stops when leaving it); turning it
        // off here is an explicit choice, so it stops whoever started it.
        screenSound = !soundOn
        if (soundOn) SpeakerService.stop(context) else SpeakerService.startForScreen(context)
        toast = if (soundOn) "Sound off" else "Sound on phone"
      })
      if (displays.size > 1) {
        val pos = displays.indexOfFirst { it.index == display }.coerceAtLeast(0)
        val cur = displays[pos]
        add(DockItem(
          Icons.Filled.DesktopWindows,
          "Monitor ${pos + 1} of ${displays.size}${if (cur.primary) " (main)" else ""}, ${cur.width} x ${cur.height}. Tap for the next one",
        ) {
          val next = displays[(pos + 1) % displays.size]
          // Drawings belong to the monitor they were drawn on.
          strokes.clear()
          drawMode = false
          colorsOpen = false
          scale = 1f
          pan = Offset.Zero
          switchLabel = "Monitor ${(pos + 1) % displays.size + 1}…"
          display = next.index
          dockOpen = false
          toast = "Monitor ${(pos + 1) % displays.size + 1} of ${displays.size}"
        })
      }
      if (scale > 1.02f) add(DockItem(Icons.Filled.ZoomOutMap, "Fit to screen") {
        scale = 1f; pan = Offset.Zero; dockOpen = false
      })
    }
    if (pcLocked) {
      Box(
        Modifier
          .fillMaxSize()
          .background(Color(0xE60B0D11))
          .claimTouches(),
        contentAlignment = Alignment.Center,
      ) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.padding(24.dp),
        ) {
          Icon(Icons.Filled.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(36.dp))
          Text("PC is locked", style = MaterialTheme.typography.titleMedium, color = Color.White)
          Text(
            "Streaming pauses while Windows is on the lock screen.",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xAAFFFFFF),
          )
          Button(onClick = {
            val unlockReady = caps and Proto.CAP_UNLOCK != 0
            when {
              !unlockReady -> Toast.makeText(context, "Install Lock screen control service in PC Settings", Toast.LENGTH_LONG).show()
              !DeviceAuth.available(context) -> Toast.makeText(context, "Set a phone screen lock first", Toast.LENGTH_SHORT).show()
              !hasUnlockSecret -> {
                (activity as? MainActivity)?.promptAuth("Save Windows PIN / password", "Verify with your phone's lock") { r ->
                  if (r == DeviceAuth.Result.OK) showSetPin = true
                }
              }
              else -> {
                (activity as? MainActivity)?.promptAuth("Unlock ${pc?.name ?: "PC"}", "Use fingerprint to unlock your PC") { r ->
                  if (r == DeviceAuth.Result.OK) {
                    val secret = app.prefs.loadUnlockSecret()
                    if (secret != null) {
                      conn.unlock(secret)
                      secret.fill(0)
                    } else {
                      showSetPin = true
                    }
                  }
                }
              }
            }
          }) {
            Icon(Icons.Filled.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Unlock PC")
          }
        }
      }
    }
    if (showSetPin && pc != null) {
      SetPcPinDialog(
        pcName = pc!!.name,
        hasExisting = hasUnlockSecret,
        onDismiss = { showSetPin = false },
        onSaved = {
          val secret = app.prefs.loadUnlockSecret()
          if (secret != null) {
            conn.unlock(secret)
            secret.fill(0)
          }
        },
      )
    }
    if (gamepadOn) {
      BoxWithConstraints(
        Modifier
          .fillMaxSize()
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
          androidx.compose.runtime.key(p) {
            val spot = clampSpot(p, defaultSpot(p, aspect), w, h, minPx)
            val pw = spot.size * h * p.aspect
            val ph = spot.size * h
            val left = spot.x * w - pw / 2f
            val top = spot.y * h - ph / 2f
            val wDp = with(density) { pw.toDp() }
            val hDp = with(density) { ph.toDp() }
            Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(left.roundToInt(), top.roundToInt()) }.size(wDp, hDp)) {
              PieceContent(p, pad, hDp, consumeTouch = true)
            }
          }
        }
      }
    }
    ScreenDock(
      Modifier.fillMaxSize()
        .windowInsetsPadding(WindowInsets.displayCutout),
      open = dockOpen,
      onToggle = { dockOpen = !dockOpen; colorsOpen = false },
      items = items,
      drawMode = drawMode,
      colorIndex = drawColor,
      widthIndex = drawWidth,
      colorsOpen = colorsOpen,
      onColorsOpen = { colorsOpen = it },
      onColor = { drawColor = it; colorsOpen = false },
      onWidth = { drawWidth = (drawWidth + 1) % DrawWidths.size },
      onUndo = {
        if (strokes.isNotEmpty()) { strokes.removeAt(strokes.lastIndex); draw.undo() }
      },
      onClear = {
        if (strokes.isNotEmpty()) { strokes.clear(); draw.clear() }
      },
      onExitDraw = { drawMode = false; colorsOpen = false },
      haptic = { haptic() },
    )
  }
  // The keyboard takes the whole width. The camera hole sits in the middle of one side, so the keys
  // start below it instead of leaving a gap along that side.
  if (keysOn) BoxWithConstraints(Modifier.fillMaxWidth()) {
    val full = constraints.maxHeight
    val holes = if (Build.VERSION.SDK_INT >= 28) view.rootWindowInsets?.displayCutout?.boundingRects.orEmpty() else emptyList()
    // A hole in a lower corner is the exception: there is no going below it.
    val (low, high) = holes.partition { it.centerY() > full * 3 / 5 }
    val under = high.maxOfOrNull { it.bottom } ?: 0
    val height = (full / 2).coerceAtMost(full - under).coerceAtLeast(full * 2 / 5)
    val left = low.filter { it.centerX() < constraints.maxWidth / 2 }.maxOfOrNull { it.right } ?: 0
    val right = low.filter { it.centerX() >= constraints.maxWidth / 2 }.maxOfOrNull { constraints.maxWidth - it.left } ?: 0
    with(LocalDensity.current) {
      ScreenKeyboard(
        Modifier.fillMaxWidth().height(height.toDp()).padding(start = left.toDp(), end = right.toDp()),
        onExit = { keysOn = false },
        onPhoneKeys = { keysOn = false; typing = true },
      )
    }
  }
  }
}

/** Draw points closer than this (in 0..65535 units, |dx| + |dy|) to the previous one are skipped. */
private const val DRAW_MIN_STEP = 40

@Composable
private fun VideoSurface(onSurface: (Surface?) -> Unit) {
  val cb by rememberUpdatedState(onSurface)
  AndroidView(
    modifier = Modifier.fillMaxSize(),
    factory = { ctx ->
      SurfaceView(ctx).apply {
        holder.addCallback(object : SurfaceHolder.Callback {
          override fun surfaceCreated(holder: SurfaceHolder) {
            cb(holder.surface)
          }
          override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
          override fun surfaceDestroyed(holder: SurfaceHolder) {
            cb(null)
          }
        })
      }
    },
  )
}

/** Minimalistic floating typing pill at the top of screen view; disappears when dismissed. */
@Composable
private fun QuickTyping(modifier: Modifier, onSwapToQwerty: () -> Unit, onDismiss: () -> Unit) {
  val conn = app.conn
  val mark = "​"
  var value by remember { mutableStateOf(TextFieldValue(mark, TextRange(1))) }
  val focusRequester = remember { FocusRequester() }
  LaunchedEffect(Unit) { focusRequester.requestFocus() }
  Surface(
    modifier = modifier.widthIn(min = 220.dp, max = 340.dp).claimTouches(),
    shape = RoundedCornerShape(999.dp),
    color = Color(0xCC111318),
  ) {
    Row(
      Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
        if (value.text == mark) {
          Text("Type…", color = Color(0x88FFFFFF), fontSize = 13.sp)
        }
        BasicTextField(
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
          singleLine = true,
          textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
          cursorBrush = SolidColor(Color.White),
          keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
          keyboardActions = KeyboardActions(onSend = {
            conn.tap(Vk.ENTER)
            value = TextFieldValue(mark, TextRange(1))
            onDismiss()
          }),
          modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
        )
      }
      IconButton(onClick = { conn.tap(Vk.BACK) }, modifier = Modifier.size(30.dp)) {
        Icon(Icons.AutoMirrored.Filled.KeyboardBackspace, "Backspace", tint = Color.White, modifier = Modifier.size(16.dp))
      }
      IconButton(onClick = { conn.tap(Vk.ENTER); onDismiss() }, modifier = Modifier.size(30.dp)) {
        Icon(Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", tint = Color.White, modifier = Modifier.size(16.dp))
      }
      IconButton(onClick = onSwapToQwerty, modifier = Modifier.size(30.dp)) {
        Icon(Icons.Filled.Keyboard, "Switch to QWERTY PC keyboard", tint = Color.White, modifier = Modifier.size(16.dp))
      }
      IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
        Icon(Icons.Filled.Close, "Close keyboard", tint = Color(0xAAFFFFFF), modifier = Modifier.size(16.dp))
      }
    }
  }
}

package com.pairup.app.projector

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.SystemClock
import com.pairup.app.net.Proto
import com.pairup.app.net.SecureSocket
import com.pairup.app.net.Streams
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** What is shown on the PC (first byte of stream kind 12). */
enum class ProjMode(val wire: Int, val label: String) {
  SCREEN(1, "Phone screen"),
  CAMERA(2, "Phone camera"),
  PHOTO(3, "Photo"),
  WEBCAM(4, "Webcam"),
}

sealed interface ProjState {
  data object Idle : ProjState
  data class Connecting(val mode: ProjMode) : ProjState
  data class Showing(val mode: ProjMode) : ProjState
  /** Stopped by the PC, the network or an error; [message] says which. */
  data class Ended(val mode: ProjMode, val message: String) : ProjState
}

/** Shared state of "Show on PC" (one session at a time), observed by the UI and the service. */
object Projector {
  private val _state = MutableStateFlow<ProjState>(ProjState.Idle)
  val state: StateFlow<ProjState> = _state.asStateFlow()

  private val _preview = MutableStateFlow<ByteArray?>(null)
  /** Camera mode: the latest JPEG sent (a few per second, only while [previewWanted]). */
  val preview: StateFlow<ByteArray?> = _preview.asStateFlow()

  private val _front = MutableStateFlow(false)
  val frontCamera: StateFlow<Boolean> = _front.asStateFlow()

  /** Set by the UI while it shows the camera preview, so the service skips the copy otherwise. */
  @Volatile var previewWanted = false

  val running: Boolean get() = _state.value.let { it is ProjState.Connecting || it is ProjState.Showing }

  internal fun set(s: ProjState) { _state.value = s }
  internal fun setFront(front: Boolean) { _front.value = front }
  internal fun setPreview(jpeg: ByteArray?) { _preview.value = jpeg }

  /** Showing, unless the session already ended or another one started. */
  internal fun showing(mode: ProjMode) {
    val s = _state.value
    if (s is ProjState.Connecting && s.mode == mode) _state.value = ProjState.Showing(mode)
  }

  /** Ended with [message], if this mode's session is still the current one. */
  internal fun ended(mode: ProjMode, message: String) {
    val s = _state.value
    val current = (s is ProjState.Connecting && s.mode == mode) || (s is ProjState.Showing && s.mode == mode)
    if (current) _state.value = ProjState.Ended(mode, message)
    _preview.value = null
  }

  /** Back to the three choices after an Ended message was read. */
  fun clearEnded() {
    if (_state.value is ProjState.Ended) _state.value = ProjState.Idle
  }

  internal fun openMessage(e: Throwable): String = when (e) {
    is Streams.NotPaired -> "Pair with a PC first."
    else -> "Can't reach the PC. Is Pair Up running on it?"
  }

  /** Why the PC ended the current session, when it said so (webcam). */
  @Volatile internal var pcReason: String? = null

  internal fun closedMessage(byPc: Boolean, early: Boolean): String = when {
    pcReason != null -> pcReason!!
    byPc && early -> "The PC didn't accept it. Update Pair Up on the PC to 1.4 or later."
    byPc -> "Closed on the PC"
    else -> "Lost the connection to the PC"
  }
}

/** A reusable output buffer whose bytes are sealed in place: frame = [1] + JPEG, no extra copy. */
internal class FrameBuffer(size: Int) : ByteArrayOutputStream(size) {
  fun startFrame() { reset(); write(1) }
  fun bytes(): ByteArray = buf
  fun length(): Int = count
  /** The JPEG part (copy), for the in-app preview. */
  fun jpegCopy(): ByteArray = buf.copyOfRange(1, count)
}

/**
 * Stream kind 12 to the PC. First frame: mode + title; then [1]+JPEG pictures. The PC answers [1]
 * per drawn picture (a credit): at most [MAX_IN_FLIGHT] pictures are unanswered, so lag never builds
 * up on a slow link. [0] or end of stream = the user closed the window on the PC.
 */
internal class ProjectorLink private constructor(private val socket: SecureSocket, private val listener: Listener) {
  interface Listener {
    /** A credit came back (reader thread). */
    fun onCredit()
    /** The stream ended without [close] being called (reader or sending thread). */
    fun onClosed(byPc: Boolean, early: Boolean)
  }

  private val credits = AtomicInteger(MAX_IN_FLIGHT)
  private val ended = AtomicBoolean(false)
  private val openedAt = SystemClock.elapsedRealtime()
  @Volatile private var lastCreditAt = openedAt
  @Volatile var gotCredit = false
    private set

  val isOpen: Boolean get() = !ended.get()

  private fun startReader() {
    Thread({
      var byPc = true
      try {
        while (!ended.get()) {
          val f = socket.recv()
          if (f.isEmpty()) continue
          when (f[0].toInt()) {
            1 -> {
              credits.updateAndGet { minOf(it + 1, MAX_IN_FLIGHT) }
              lastCreditAt = SystemClock.elapsedRealtime()
              gotCredit = true
              listener.onCredit()
            }
            0 -> {
              if (f.size > 1) Projector.pcReason = String(f, 1, f.size - 1, Charsets.UTF_8)
              break
            }
          }
        }
      } catch (_: EOFException) {
      } catch (_: Exception) {
        byPc = false
      }
      finish(byPc)
    }, "pairup-project-rx").apply { isDaemon = true }.start()
  }

  private fun finish(byPc: Boolean) {
    if (!ended.compareAndSet(false, true)) return // closed by us, or already reported
    runCatching { socket.close() }
    val early = !gotCredit && SystemClock.elapsedRealtime() - openedAt < 3000
    listener.onClosed(byPc, early)
  }

  /**
   * True when a picture may be sent now. If no credit came back for 2 s (a credit lost, or the PC
   * skipped drawing one), one is restored so the picture can never freeze for good.
   */
  fun canSend(): Boolean {
    if (ended.get()) return false
    if (credits.get() > 0) return true
    if (SystemClock.elapsedRealtime() - lastCreditAt > 2000) {
      credits.set(1)
      lastCreditAt = SystemClock.elapsedRealtime()
      return true
    }
    return false
  }

  /** Sends [fb] (already [1]+JPEG). Blocking. False when the stream is gone. */
  fun sendFrame(fb: FrameBuffer): Boolean {
    if (ended.get()) return false
    credits.updateAndGet { maxOf(it - 1, 0) }
    return send(fb.bytes(), fb.length())
  }

  /** Camera mode: [2, 1] = PC mirrors the picture left-right (front camera), [2, 0] = not. */
  fun sendMirror(on: Boolean): Boolean = send(byteArrayOf(2, if (on) 1 else 0), 2)

  /** Screen mode (H.264): [3, w u16 LE, h u16 LE] configures the PC's decoder. */
  fun sendVideoConfig(w: Int, h: Int): Boolean =
    send(byteArrayOf(3, (w and 0xFF).toByte(), ((w shr 8) and 0xFF).toByte(), (h and 0xFF).toByte(), ((h shr 8) and 0xFF).toByte()), 5)

  /** Screen mode (H.264): [4, flags, annex-b...] sends one encoded video frame. */
  fun sendH264(packet: ByteArray, len: Int): Boolean {
    if (ended.get()) return false
    credits.updateAndGet { maxOf(it - 1, 0) }
    return send(packet, len)
  }

  private fun send(data: ByteArray, len: Int): Boolean = try {
    socket.send(data, 0, len)
    true
  } catch (_: Exception) {
    finish(byPc = false)
    false
  }

  /** Closes the stream from our side (the PC closes its window). Safe from any thread. */
  fun close() {
    if (ended.compareAndSet(false, true)) runCatching { socket.close() }
  }

  companion object {
    const val MAX_IN_FLIGHT = 2

    /** Opens the stream and sends the mode frame. Blocking network: never on the main thread. */
    fun open(context: Context, mode: ProjMode, title: String, listener: Listener): ProjectorLink {
      Projector.pcReason = null
      val s = Streams.open(context, Proto.STREAM_PROJECT)
      try {
        s.send(byteArrayOf(mode.wire.toByte()) + title.take(60).toByteArray(Charsets.UTF_8))
      } catch (e: Exception) {
        s.close()
        throw e
      }
      return ProjectorLink(s, listener).also { it.startReader() }
    }
  }
}

/** Picture titles on the PC window: "<phone name> screen" etc. */
internal fun projectorTitle(context: Context, mode: ProjMode): String {
  val name = runCatching { com.pairup.app.net.QrPairing.phoneName(context) }.getOrDefault("Phone")
  return when (mode) {
    ProjMode.SCREEN -> "$name screen"
    ProjMode.CAMERA, ProjMode.WEBCAM -> "$name camera"
    ProjMode.PHOTO -> "$name photo"
  }
}

/**
 * Photo mode: no capture, no foreground service. One stream stays open so the picture stays up on
 * the PC; each [show] replaces it on the same stream; [done] closes it (and the PC window).
 */
object PhotoProjector {
  @Volatile private var link: ProjectorLink? = null
  private val lock = Any()

  private val _photo = MutableStateFlow<Bitmap?>(null)
  /** Small copy of the picture on the PC, for the in-app preview. */
  val photo: StateFlow<Bitmap?> = _photo.asStateFlow()

  private val listener = object : ProjectorLink.Listener {
    override fun onCredit() = Projector.showing(ProjMode.PHOTO)
    override fun onClosed(byPc: Boolean, early: Boolean) {
      link = null
      Projector.ended(ProjMode.PHOTO, Projector.closedMessage(byPc, early))
      _photo.value = null
    }
  }

  /** Decodes [uri] (long side <= 1920, EXIF upright) and shows it on the PC. Returns an error message or null. */
  suspend fun show(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    val cur = Projector.state.value
    val curMode = (cur as? ProjState.Connecting)?.mode ?: (cur as? ProjState.Showing)?.mode
    if (curMode != null && curMode != ProjMode.PHOTO) return@withContext "Stop showing the ${curMode.label.lowercase()} first"
    Projector.set(ProjState.Connecting(ProjMode.PHOTO))
    val fb = FrameBuffer(512 * 1024)
    val preview: Bitmap
    try {
      val bmp = decodePhoto(context, uri, 1920)
      try {
        fb.startFrame()
        if (!bmp.compress(Bitmap.CompressFormat.JPEG, 85, fb)) throw IOException("Can't read that picture")
        preview = scaledCopy(bmp, 720)
      } finally {
        if (!bmp.isRecycled) bmp.recycle()
      }
    } catch (e: OutOfMemoryError) {
      Projector.set(ProjState.Ended(ProjMode.PHOTO, "That picture is too big"))
      return@withContext null
    } catch (e: Exception) {
      Projector.set(link?.let { ProjState.Showing(ProjMode.PHOTO) } ?: ProjState.Ended(ProjMode.PHOTO, "Can't open that picture"))
      return@withContext if (link != null) "Can't open that picture" else null
    }
    synchronized(lock) {
      val l = link?.takeIf { it.isOpen } ?: try {
        ProjectorLink.open(context, ProjMode.PHOTO, projectorTitle(context, ProjMode.PHOTO), listener).also { link = it }
      } catch (e: Exception) {
        Projector.set(ProjState.Ended(ProjMode.PHOTO, Projector.openMessage(e)))
        return@withContext null
      }
      // Normally a credit is free at once; if the PC is still drawing, give it a moment.
      val until = SystemClock.elapsedRealtime() + 3000
      while (!l.canSend() && l.isOpen && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
      if (!l.sendFrame(fb)) return@withContext null // onClosed already set the state
      _photo.value = preview
      if (l.gotCredit) Projector.set(ProjState.Showing(ProjMode.PHOTO))
    }
    null
  }

  /** Closes the picture on the PC. */
  fun done() {
    val l = link
    link = null
    _photo.value = null
    if (l != null) Thread({ l.close() }, "pairup-project-close").start()
    val s = Projector.state.value
    if ((s is ProjState.Connecting && s.mode == ProjMode.PHOTO) || (s is ProjState.Showing && s.mode == ProjMode.PHOTO) ||
      (s is ProjState.Ended && s.mode == ProjMode.PHOTO)
    ) Projector.set(ProjState.Idle)
  }

  private fun scaledCopy(b: Bitmap, maxSide: Int): Bitmap {
    val long = maxOf(b.width, b.height)
    if (long <= maxSide) return b.copy(Bitmap.Config.ARGB_8888, false)
    val s = maxSide.toFloat() / long
    return Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
  }
}

/** Decodes an image with inSampleSize so its long side ends <= [maxSide], turned upright per EXIF. */
internal fun decodePhoto(context: Context, uri: Uri, maxSide: Int): Bitmap {
  val cr = context.contentResolver
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  // decodeStream returns null when inJustDecodeBounds is true, so check that openInputStream succeeded.
  val opened = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds); true } ?: false
  if (!opened) throw IOException("Can't open that picture")
  val w = bounds.outWidth
  val h = bounds.outHeight
  if (w <= 0 || h <= 0) throw IOException("Not a picture")
  var sample = 1
  while (maxOf(w, h) / (sample * 2) >= maxSide) sample *= 2
  val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
  var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: throw IOException("Can't open that picture")
  val long = maxOf(bmp.width, bmp.height)
  if (long > maxSide) {
    val s = maxSide.toFloat() / long
    val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt().coerceAtLeast(1), (bmp.height * s).toInt().coerceAtLeast(1), true)
    if (scaled !== bmp) bmp.recycle()
    bmp = scaled
  }
  val orientation = runCatching {
    cr.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
  }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
  val m = Matrix()
  when (orientation) {
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
    ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> { m.setRotate(180f); m.postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_TRANSPOSE -> { m.setRotate(90f); m.postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
    ExifInterface.ORIENTATION_TRANSVERSE -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(-90f)
  }
  if (!m.isIdentity) {
    val turned = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    if (turned !== bmp) bmp.recycle()
    bmp = turned
  }
  return bmp
}

package com.pairup.app.projector

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Range
import android.util.Size
import android.view.Display
import android.view.OrientationEventListener
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.pairup.app.App
import com.pairup.app.MainActivity
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * "Show on PC" for the phone screen and the phone camera. A foreground service (types
 * mediaProjection / camera) so it keeps going while the user uses other apps, with a Stop action in
 * its notification. Photo mode runs in the app ([PhotoProjector]) and does not use this service.
 *
 * Threads: lifecycle on the main thread; capture, encoding and sending on one HandlerThread per
 * session; the network connect on a short-lived thread; credits arrive on the link's reader thread.
 */
class ProjectorService : Service() {
  private val main = Handler(Looper.getMainLooper())
  private var session: Session? = null
  private var wifiLock: WifiManager.WifiLock? = null
  private var wakeLock: PowerManager.WakeLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_SCREEN -> {
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java)
        begin(ProjMode.SCREEN) { if (data == null) null else ScreenSession(code, data) }
      }
      ACTION_CAMERA -> {
        val mode = if (intent.getBooleanExtra(EXTRA_WEBCAM, false)) ProjMode.WEBCAM else ProjMode.CAMERA
        begin(mode) { CameraSession(intent.getBooleanExtra(EXTRA_FRONT, false), mode) }
      }
      ACTION_SWITCH -> (session as? CameraSession)?.switchCamera()
      else -> { // ACTION_STOP, or a restart without an intent
        end(null)
      }
    }
    return START_NOT_STICKY
  }

  /** Goes foreground with the right type FIRST (Android 14+ requires it before getMediaProjection / camera). */
  private fun begin(mode: ProjMode, make: () -> Session?) {
    session?.let { old -> session = null; old.stop() }
    Projector.set(ProjState.Connecting(mode))
    val type = when {
      Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> 0
      mode == ProjMode.SCREEN -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
      else -> 0
    }
    try {
      ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(mode), type)
    } catch (e: Exception) {
      // SecurityException (permission missing) or ForegroundServiceStartNotAllowedException.
      fail(mode, if (mode != ProjMode.SCREEN) "Android didn't allow the camera. Open the app and try again." else "Android didn't allow screen sharing. Try again.")
      return
    }
    val s = make()
    if (s == null || !s.ready) {
      s?.stop() // frees its thread
      return fail(mode, "Screen sharing was not allowed")
    }
    session = s
    acquireLocks()
    s.start()
  }

  private fun fail(mode: ProjMode, message: String) {
    Projector.ended(mode, message)
    end(message)
  }

  /** Stops the session. [message] = why (already shown); null = the user pressed Stop. */
  private fun end(message: String?) {
    val s = session
    session = null
    if (s != null) {
      s.stop()
      if (message == null) {
        val st = Projector.state.value
        if (st !is ProjState.Ended) Projector.set(ProjState.Idle)
      }
    } else if (message == null && Projector.state.value.let { it is ProjState.Connecting && it.mode != ProjMode.PHOTO }) {
      Projector.set(ProjState.Idle)
    }
    Projector.setPreview(null)
    releaseLocks()
    runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
    stopSelf()
  }

  /** Called by a session from any thread when it stops by itself (PC closed, network, user revoked). */
  private fun sessionEnded(s: Session, message: String) {
    main.post {
      if (session !== s) return@post
      Projector.ended(s.mode, message)
      end(message)
    }
  }

  override fun onDestroy() {
    session?.let { s -> session = null; s.stop(); if (Projector.state.value !is ProjState.Ended) Projector.set(ProjState.Idle) }
    releaseLocks()
    super.onDestroy()
  }

  private fun acquireLocks() {
    // Wi-Fi power-save gaps make the picture stutter; the CPU must keep encoding with the screen off (camera).
    if (wifiLock == null) runCatching {
      @Suppress("DEPRECATION")
      wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createWifiLock(if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pairup:project")
        .apply { setReferenceCounted(false); acquire() }
    }
    if (wakeLock == null) runCatching {
      wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pairup:project").apply { setReferenceCounted(false); acquire(4 * 60 * 60 * 1000L) }
    }
  }

  private fun releaseLocks() {
    runCatching { wifiLock?.release() }
    wifiLock = null
    runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
    wakeLock = null
  }

  private fun notification(mode: ProjMode): Notification {
    val nm = getSystemService(NotificationManager::class.java)
    nm?.createNotificationChannel(NotificationChannel(CHANNEL, "Show on PC", NotificationManager.IMPORTANCE_LOW))
    val stop = PendingIntent.getService(this, 11, Intent(this, ProjectorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
    val open = PendingIntent.getActivity(this, 12, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val pc = runCatching { App.instance.prefs.pc.value?.name }.getOrNull() ?: "the PC"
    return NotificationCompat.Builder(this, CHANNEL)
      .setSmallIcon(if (mode != ProjMode.SCREEN) android.R.drawable.ic_menu_camera else android.R.drawable.ic_menu_slideshow)
      .setContentTitle(if (mode == ProjMode.WEBCAM) "Webcam for $pc" else "Showing on $pc")
      .setContentText(if (mode == ProjMode.SCREEN) "Phone screen. Tap Stop to end." else "Phone camera. Tap Stop to end.")
      .setContentIntent(open)
      .addAction(0, "Stop", stop)
      .setOngoing(true)
      .setSilent(true)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .build()
  }

  // ---------------------------------------------------------------- sessions

  private abstract inner class Session(val mode: ProjMode) : ProjectorLink.Listener {
    protected val thread = HandlerThread("pairup-project").apply { start() }
    protected val handler = Handler(thread.looper)
    @Volatile protected var stopped = false
    @Volatile protected var link: ProjectorLink? = null
    protected val fb = FrameBuffer(256 * 1024)
    protected var lastSent = 0L

    /** False when the session can't run at all (no projection token). */
    open val ready: Boolean get() = true

    /** Opens the stream off the main thread, then [onLinked] on the capture thread. */
    fun start() {
      val title = projectorTitle(this@ProjectorService, mode)
      Thread({
        try {
          val l = ProjectorLink.open(this@ProjectorService, mode, title, this)
          if (stopped) {
            l.close()
          } else {
            link = l
            handler.post { if (!stopped) runCatching { onLinked(l) }.onFailure { selfStop(it.message ?: "Couldn't start") } }
          }
        } catch (e: Exception) {
          if (!stopped) selfStop(Projector.openMessage(e))
        }
      }, "pairup-project-open").apply { isDaemon = true }.start()
    }

    protected abstract fun onLinked(l: ProjectorLink)

    /** Releases capture resources. Runs on the capture thread. */
    protected abstract fun release()

    /** Main thread, or anywhere: idempotent. */
    open fun stop() {
      if (stopped) return
      stopped = true
      link?.close()
      handler.post { runCatching { release() } }
      thread.quitSafely()
    }

    protected fun selfStop(message: String) = sessionEnded(this, message)

    override fun onCredit() {
      Projector.showing(mode)
      handler.post(::creditArrived)
    }

    protected open fun creditArrived() {}

    override fun onClosed(byPc: Boolean, early: Boolean) {
      if (!stopped) selfStop(Projector.closedMessage(byPc, early))
    }

    /** Max 20 pictures per second (webcam: 30, minus a little so a 30 fps camera isn't halved). */
    protected fun tooSoon(now: Long) = now - lastSent < if (mode == ProjMode.WEBCAM) 28 else 50
  }

  // ---- phone screen: MediaProjection -> VirtualDisplay -> ImageReader (RGBA) -> JPEG

  private inner class ScreenSession(private val resultCode: Int, private val resultData: Intent) : Session(ProjMode.SCREEN) {
    @Volatile private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var encoder: MediaCodec? = null
    private var h264ConfigBytes: ByteArray? = null
    private var useH264 = false
    private val drainRunnable = Runnable { drainEncoder() }
    private var width = 0
    private var height = 0
    private var bitmap: Bitmap? = null
    private var tight: ByteBuffer? = null
    /** The newest frame not sent yet. Kept un-copied until a credit is free: no work for skipped frames. */
    private var held: Image? = null
    /** Size of the captured app when the user shares one app (Android 14+); null = whole screen. */
    private var contentSize: Size? = null
    private val dm = getSystemService(DisplayManager::class.java)
    private val flush = Runnable { maybeSend() }

    private val callback = object : MediaProjection.Callback() {
      // The user stopped sharing (status bar chip, lock screen, another app took over).
      override fun onStop() { if (!stopped) selfStop("Screen sharing stopped") }

      override fun onCapturedContentResize(width: Int, height: Int) {
        if (width > 0 && height > 0) handler.post { contentSize = Size(width, height); resizeIfNeeded() }
      }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
      override fun onDisplayAdded(displayId: Int) {}
      override fun onDisplayRemoved(displayId: Int) {}
      override fun onDisplayChanged(displayId: Int) { if (displayId == Display.DEFAULT_DISPLAY) resizeIfNeeded() }
    }

    init {
      val mpm = getSystemService(MediaProjectionManager::class.java)
      // Only valid after startForeground(mediaProjection) on Android 14+: begin() has done that.
      projection = runCatching { mpm?.getMediaProjection(resultCode, resultData) }.getOrNull()
      // Android 14+ requires the callback before createVirtualDisplay.
      projection?.let { p -> runCatching { p.registerCallback(callback, handler) }.onFailure { projection = null } }
    }

    override val ready: Boolean get() = projection != null

    override fun onLinked(l: ProjectorLink) {
      val p = projection ?: return selfStop("Screen sharing was not allowed")
      val (w, h, dpi) = target()
      val surface = startH264Encoder(w, h, l)
      if (surface != null) {
        try {
          display = p.createVirtualDisplay("Pair Up", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler)
          useH264 = true
          runCatching { dm?.registerDisplayListener(displayListener, handler) }
          handler.post(drainRunnable)
          return
        } catch (_: Exception) {
          stopH264Encoder()
        }
      }
      val r = newReader(w, h)
      try {
        display = p.createVirtualDisplay("Pair Up", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
      } catch (e: Exception) {
        r.close()
        reader = null
        return selfStop("Screen sharing was not allowed")
      }
      runCatching { dm?.registerDisplayListener(displayListener, handler) }
    }

    private fun startH264Encoder(w: Int, h: Int, l: ProjectorLink): android.view.Surface? {
      return runCatching {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
          setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
          setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
          setInteger(MediaFormat.KEY_FRAME_RATE, 60)
          setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
          }
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = enc.createInputSurface()
        enc.start()
        encoder = enc
        width = w
        height = h
        h264ConfigBytes = null
        l.sendVideoConfig(w, h)
        inputSurface
      }.getOrNull()
    }

    private fun stopH264Encoder() {
      handler.removeCallbacks(drainRunnable)
      encoder?.let { enc ->
        runCatching { enc.stop() }
        runCatching { enc.release() }
      }
      encoder = null
      h264ConfigBytes = null
      useH264 = false
    }

    private fun drainEncoder() {
      if (stopped || !useH264) return
      val enc = encoder ?: return
      val l = link ?: return
      val info = MediaCodec.BufferInfo()
      while (!stopped) {
        val idx = try { enc.dequeueOutputBuffer(info, 0) } catch (_: Exception) { break }
        if (idx < 0) break
        try {
          val buf = enc.getOutputBuffer(idx) ?: continue
          if (info.size <= 0) continue
          buf.position(info.offset)
          buf.limit(info.offset + info.size)
          val data = ByteArray(info.size)
          buf.get(data)
          val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
          val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
          if (isConfig) {
            h264ConfigBytes = data
            continue
          }
          val cfg = if (isKey) h264ConfigBytes else null
          val extra = cfg?.size ?: 0
          val pkt = ByteArray(2 + extra + data.size)
          pkt[0] = 4
          pkt[1] = if (isKey) 1 else 0
          if (cfg != null) System.arraycopy(cfg, 0, pkt, 2, cfg.size)
          System.arraycopy(data, 0, pkt, 2 + extra, data.size)
          l.sendH264(pkt, pkt.size)
          lastSent = SystemClock.uptimeMillis()
        } finally {
          runCatching { enc.releaseOutputBuffer(idx, false) }
        }
      }
      handler.postDelayed(drainRunnable, 16)
    }

    private fun newReader(w: Int, h: Int): ImageReader {
      // 3 buffers: one [held] plus two for acquireLatestImage to swap through.
      val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
      r.setOnImageAvailableListener({ onImage(it) }, handler)
      reader = r
      width = w
      height = h
      return r
    }

    /** Capture size: the screen (or the shared app), long side <= 1280, even numbers, same aspect. */
    @Suppress("DEPRECATION")
    private fun target(): Triple<Int, Int, Int> {
      val m = DisplayMetrics()
      runCatching { dm?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealMetrics(m) }
      val src = contentSize ?: Size(m.widthPixels.takeIf { it > 0 } ?: 1080, m.heightPixels.takeIf { it > 0 } ?: 1920)
      val scale = minOf(1f, 1280f / maxOf(src.width, src.height))
      val w = ((src.width * scale).toInt() and 1.inv()).coerceAtLeast(2)
      val h = ((src.height * scale).toInt() and 1.inv()).coerceAtLeast(2)
      val dpi = ((if (m.densityDpi > 0) m.densityDpi else 320) * scale).toInt().coerceAtLeast(72)
      return Triple(w, h, dpi)
    }

    /** Rotation or a resized shared app: same VirtualDisplay (a projection may create only one), new reader. */
    private fun resizeIfNeeded() {
      val d = display ?: return
      if (stopped) return
      val (w, h, dpi) = target()
      if (w == width && h == height) return
      if (useH264) {
        val l = link ?: return
        stopH264Encoder()
        val surface = startH264Encoder(w, h, l)
        if (surface != null) {
          try {
            d.resize(w, h, dpi)
            d.surface = surface
            useH264 = true
            handler.post(drainRunnable)
            return
          } catch (_: Exception) {
            stopH264Encoder()
          }
        }
      }
      val old = reader
      val oldW = width
      val oldH = height
      val r = try { newReader(w, h) } catch (_: Exception) { return }
      dropHeld() // belongs to the old reader
      try {
        d.resize(w, h, dpi)
        d.surface = r.surface
        runCatching { old?.close() }
      } catch (_: Exception) {
        // Keep showing at the old size rather than stopping.
        runCatching { r.close() }
        reader = old
        width = oldW
        height = oldH
      }
    }

    private fun onImage(r: ImageReader) {
      if (stopped || r !== reader) return
      val img: Image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return
      held?.close()
      held = img
      maybeSend()
    }

    private fun dropHeld() {
      runCatching { held?.close() }
      held = null
    }

    /** Image -> reused Bitmap, dropping the row padding some GPUs add. Cheap compared to JPEG. */
    private fun copy(img: Image) {
      val w = img.width
      val h = img.height
      val plane = img.planes[0]
      val src = plane.buffer
      val rowStride = plane.rowStride
      val row = w * 4
      var b = bitmap
      if (b == null || b.width != w || b.height != h) {
        b?.recycle()
        b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap = b
      }
      if (rowStride == row && plane.pixelStride == 4) {
        src.rewind()
        b.copyPixelsFromBuffer(src)
      } else {
        var t = tight
        if (t == null || t.capacity() < row * h) {
          t = ByteBuffer.allocateDirect(row * h)
          tight = t
        }
        t.clear()
        for (y in 0 until h) {
          src.limit(y * rowStride + row)
          src.position(y * rowStride)
          t.put(src)
        }
        t.flip()
        b.copyPixelsFromBuffer(t)
      }
    }

    override fun creditArrived() = maybeSend()

    /** Sends the newest picture when a credit is free; otherwise it waits (newer ones replace it). */
    private fun maybeSend() {
      handler.removeCallbacks(flush)
      if (stopped) return
      val img = held ?: return
      val l = link ?: return
      val now = SystemClock.uptimeMillis()
      if (tooSoon(now)) { handler.postDelayed(flush, 50 - (now - lastSent)); return }
      // No credit: a credit (or the 2 s safety in canSend) triggers the retry.
      if (!l.canSend()) { handler.postDelayed(flush, 500); return }
      held = null
      try {
        copy(img)
      } catch (_: Exception) {
        return
      } finally {
        img.close()
      }
      val b = bitmap ?: return
      fb.startFrame()
      if (!b.compress(Bitmap.CompressFormat.JPEG, 70, fb)) return
      lastSent = now
      l.sendFrame(fb)
    }

    override fun release() {
      handler.removeCallbacks(flush)
      stopH264Encoder()
      dropHeld()
      runCatching { dm?.unregisterDisplayListener(displayListener) }
      runCatching { display?.release() }
      display = null
      runCatching { reader?.close() }
      reader = null
      projection?.let { p -> runCatching { p.unregisterCallback(callback) }; runCatching { p.stop() } }
      projection = null
      bitmap?.recycle()
      bitmap = null
      tight = null
    }

    override fun stop() {
      if (stopped) return
      super.stop()
      // If the capture thread is already gone, still let go of the projection (removes the status bar chip).
      projection?.let { p -> runCatching { p.stop() } }
    }
  }

  // ---- phone camera: Camera2 -> ImageReader (YUV_420_888) -> NV21 -> upright -> JPEG

  private inner class CameraSession(private var front: Boolean, mode: ProjMode) : Session(mode) {
    private val cm = getSystemService(CameraManager::class.java)
    private var device: CameraDevice? = null
    private var capture: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var sensorOrientation = 90
    private var facingFront = false
    @Volatile private var deviceOrientation = 0
    private var nv21 = ByteArray(0)
    private var turned = ByteArray(0)
    private var lastPreview = 0L
    /** Bumps on every camera switch, so callbacks of a closed camera are ignored. */
    private var generation = 0

    private val orientation = object : OrientationEventListener(this@ProjectorService) {
      override fun onOrientationChanged(o: Int) {
        if (o == ORIENTATION_UNKNOWN) return // flat on a table: keep the last one
        val snapped = ((o + 45) / 90 * 90) % 360
        // A little hysteresis so a phone held near 45 degrees doesn't flip back and forth.
        val diff = abs(((o - deviceOrientation + 540) % 360) - 180)
        if (snapped != deviceOrientation && diff > 55) deviceOrientation = snapped
      }
    }

    override fun onLinked(l: ProjectorLink) {
      runCatching { if (orientation.canDetectOrientation()) orientation.enable() }
      openCamera()
    }

    private fun pickCamera(wantFront: Boolean): String? {
      val ids = runCatching { cm?.cameraIdList?.toList() }.getOrNull().orEmpty()
      val want = if (wantFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
      fun facing(id: String) = runCatching { cm?.getCameraCharacteristics(id)?.get(CameraCharacteristics.LENS_FACING) }.getOrNull()
      return ids.firstOrNull { facing(it) == want } ?: ids.firstOrNull()
    }

    @SuppressLint("MissingPermission") // checked just below
    private fun openCamera() {
      if (stopped) return
      val manager = cm ?: return selfStop("This phone has no camera")
      if (ContextCompat.checkSelfPermission(this@ProjectorService, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
        return selfStop("Camera permission is off")
      }
      val id = pickCamera(front) ?: return selfStop("This phone has no camera")
      val chars = try { manager.getCameraCharacteristics(id) } catch (_: Exception) { return selfStop("The camera couldn't start") }
      sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
      facingFront = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
      front = facingFront
      Projector.setFront(facingFront)
      // Video apps mirror your own preview themselves; the others must see the real picture.
      if (mode == ProjMode.CAMERA) link?.sendMirror(facingFront)
      val sizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
      val size = chooseSize(sizes.toList()) ?: return selfStop("The camera couldn't start")
      val fps = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        .filter { it.upper <= 30 }.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { -it.lower })
      val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
      r.setOnImageAvailableListener({ onImage(it) }, handler)
      reader = r
      val gen = ++generation
      try {
        manager.openCamera(id, object : CameraDevice.StateCallback() {
          override fun onOpened(camera: CameraDevice) {
            if (stopped || gen != generation) { camera.close(); return }
            device = camera
            startCapture(camera, r, fps, gen)
          }

          override fun onDisconnected(camera: CameraDevice) {
            camera.close()
            if (gen == generation) { device = null; selfStop("Another app took the camera") }
          }

          override fun onError(camera: CameraDevice, error: Int) {
            camera.close()
            if (gen == generation) { device = null; selfStop("The camera stopped (error $error)") }
          }
        }, handler)
      } catch (_: Exception) {
        selfStop("The camera couldn't start. Is another app using it?")
      }
    }

    @Suppress("DEPRECATION") // createCaptureSession(List): the simplest form, works on API 26..36
    private fun startCapture(camera: CameraDevice, r: ImageReader, fps: Range<Int>?, gen: Int) {
      try {
        camera.createCaptureSession(listOf(r.surface), object : CameraCaptureSession.StateCallback() {
          override fun onConfigured(s: CameraCaptureSession) {
            if (stopped || gen != generation) { s.close(); return }
            capture = s
            try {
              val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(r.surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                if (fps != null) set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
              }
              s.setRepeatingRequest(req.build(), null, handler)
            } catch (_: Exception) {
              selfStop("The camera couldn't start")
            }
          }

          override fun onConfigureFailed(s: CameraCaptureSession) {
            if (gen == generation) selfStop("The camera couldn't start")
          }
        }, handler)
      } catch (_: Exception) {
        selfStop("The camera couldn't start")
      }
    }

    /** ~720p, preferring 16:9. */
    private fun chooseSize(sizes: List<Size>): Size? {
      if (sizes.isEmpty()) return null
      val fit = sizes.filter { maxOf(it.width, it.height) <= 1280 && minOf(it.width, it.height) <= 720 }
      if (fit.isEmpty()) return sizes.minByOrNull { it.width * it.height }
      fun aspectOff(s: Size) = abs(maxOf(s.width, s.height).toFloat() / minOf(s.width, s.height) - 16f / 9f)
      return fit.sortedWith(compareBy<Size> { if (aspectOff(it) < 0.05f) 0 else 1 }.thenByDescending { it.width * it.height }).first()
    }

    fun switchCamera() {
      handler.post {
        if (stopped) return@post
        closeCamera()
        front = !front
        openCamera()
      }
    }

    private fun closeCamera() {
      generation++
      runCatching { capture?.close() }
      capture = null
      runCatching { device?.close() }
      device = null
      runCatching { reader?.close() }
      reader = null
    }

    private fun onImage(r: ImageReader) {
      val img: Image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return
      val l = link
      val now = SystemClock.uptimeMillis()
      var w = img.width
      var h = img.height
      try {
        // Camera frames keep coming, so with no credit (or too soon) just drop this one.
        if (stopped || r !== reader || l == null || tooSoon(now) || !l.canSend()) return
        toNv21(img, w, h)
      } catch (_: Exception) {
        return
      } finally {
        img.close()
      }
      // Turn the picture upright: same formula as Camera2's JPEG_ORIENTATION.
      val dev = deviceOrientation
      val rot = if (facingFront) (sensorOrientation - dev + 360) % 360 else (sensorOrientation + dev) % 360
      var data = nv21
      if (rot != 0) {
        data = rotateNv21(nv21, w, h, rot)
        if (rot != 180) { val t = w; w = h; h = t }
      }
      fb.startFrame()
      val ok = runCatching { YuvImage(data, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 70, fb) }.getOrDefault(false)
      if (!ok) return
      lastSent = now
      if (!l.sendFrame(fb)) return
      if (Projector.previewWanted && now - lastPreview >= 200) {
        lastPreview = now
        Projector.setPreview(fb.jpegCopy())
      }
    }

    /** YUV_420_888 (any strides) -> NV21 (Y plane, then V/U interleaved) in a reused array. */
    private fun toNv21(img: Image, w: Int, h: Int) {
      val need = w * h * 3 / 2
      if (nv21.size != need) nv21 = ByteArray(need)
      val out = nv21
      val y = img.planes[0]
      val u = img.planes[1]
      val v = img.planes[2]
      val yb = y.buffer
      var pos = 0
      if (y.pixelStride == 1 && y.rowStride == w) {
        yb.position(0)
        yb.get(out, 0, w * h)
        pos = w * h
      } else if (y.pixelStride == 1) {
        for (row in 0 until h) {
          yb.position(row * y.rowStride)
          yb.get(out, pos, w)
          pos += w
        }
      } else {
        for (row in 0 until h) for (col in 0 until w) out[pos++] = yb.get(row * y.rowStride + col * y.pixelStride)
      }
      val ub = u.buffer
      val vb = v.buffer
      val uRow = u.rowStride
      val uPix = u.pixelStride
      val vRow = v.rowStride
      val vPix = v.pixelStride
      val cw = w / 2
      val ch = h / 2
      for (row in 0 until ch) {
        val uo = row * uRow
        val vo = row * vRow
        for (col in 0 until cw) {
          out[pos++] = vb.get(vo + col * vPix)
          out[pos++] = ub.get(uo + col * uPix)
        }
      }
    }

    /** Rotates an NV21 frame clockwise by 90/180/270 degrees into a reused array. */
    private fun rotateNv21(src: ByteArray, w: Int, h: Int, deg: Int): ByteArray {
      if (turned.size != src.size) turned = ByteArray(src.size)
      val dst = turned
      val frame = w * h
      val cw = w / 2
      val ch = h / 2
      when (deg) {
        90 -> {
          for (y in 0 until h) {
            val row = y * w
            val nx = h - 1 - y
            for (x in 0 until w) dst[x * h + nx] = src[row + x]
          }
          // New chroma plane: ch columns, cw rows.
          for (cy in 0 until ch) {
            val ncx = ch - 1 - cy
            for (cx in 0 until cw) {
              val s = frame + (cy * cw + cx) * 2
              val d = frame + (cx * ch + ncx) * 2
              dst[d] = src[s]; dst[d + 1] = src[s + 1]
            }
          }
        }
        180 -> {
          for (i in 0 until frame) dst[frame - 1 - i] = src[i]
          val pairs = cw * ch
          for (i in 0 until pairs) {
            val s = frame + i * 2
            val d = frame + (pairs - 1 - i) * 2
            dst[d] = src[s]; dst[d + 1] = src[s + 1]
          }
        }
        270 -> {
          for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) dst[(w - 1 - x) * h + y] = src[row + x]
          }
          for (cy in 0 until ch) {
            for (cx in 0 until cw) {
              val s = frame + (cy * cw + cx) * 2
              val d = frame + ((cw - 1 - cx) * ch + cy) * 2
              dst[d] = src[s]; dst[d + 1] = src[s + 1]
            }
          }
        }
        else -> return src
      }
      return dst
    }

    override fun release() {
      runCatching { orientation.disable() }
      closeCamera()
      Projector.setPreview(null)
    }

    override fun stop() {
      if (stopped) return
      runCatching { orientation.disable() }
      super.stop()
    }
  }

  companion object {
    private const val CHANNEL = "projector"
    private const val NOTIFICATION_ID = 12
    private const val ACTION_SCREEN = "screen"
    private const val ACTION_CAMERA = "camera"
    private const val ACTION_SWITCH = "switch"
    private const val ACTION_STOP = "stop"
    private const val EXTRA_CODE = "code"
    private const val EXTRA_DATA = "data"
    private const val EXTRA_FRONT = "front"
    private const val EXTRA_WEBCAM = "webcam"

    /** After the user allowed screen capture ([Activity.RESULT_OK] + its data). Call from the visible app. */
    fun startScreen(context: Context, resultCode: Int, data: Intent) {
      Projector.set(ProjState.Connecting(ProjMode.SCREEN))
      start(context, Intent(context, ProjectorService::class.java).setAction(ACTION_SCREEN).putExtra(EXTRA_CODE, resultCode).putExtra(EXTRA_DATA, data))
    }

    /** Needs the CAMERA permission already granted. Call from the visible app. */
    fun startCamera(context: Context, front: Boolean, webcam: Boolean = false) {
      Projector.set(ProjState.Connecting(if (webcam) ProjMode.WEBCAM else ProjMode.CAMERA))
      start(context, Intent(context, ProjectorService::class.java).setAction(ACTION_CAMERA).putExtra(EXTRA_FRONT, front).putExtra(EXTRA_WEBCAM, webcam))
    }

    private fun start(context: Context, intent: Intent) {
      val mode = when {
        intent.action != ACTION_CAMERA -> ProjMode.SCREEN
        intent.getBooleanExtra(EXTRA_WEBCAM, false) -> ProjMode.WEBCAM
        else -> ProjMode.CAMERA
      }
      try {
        ContextCompat.startForegroundService(context, intent)
      } catch (_: Exception) {
        Projector.ended(mode, "Android didn't allow it to start. Try again.")
      }
    }

    fun switchCamera(context: Context) {
      runCatching { context.startService(Intent(context, ProjectorService::class.java).setAction(ACTION_SWITCH)) }
    }

    fun stop(context: Context) {
      // startService while the app is visible; if Android refuses, the state still goes back to idle.
      runCatching { context.startService(Intent(context, ProjectorService::class.java).setAction(ACTION_STOP)) }
        .onFailure { if (Projector.running) Projector.set(ProjState.Idle) }
    }
  }
}

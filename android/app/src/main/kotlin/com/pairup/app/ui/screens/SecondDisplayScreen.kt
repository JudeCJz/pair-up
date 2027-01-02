package com.pairup.app.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import com.pairup.app.ui.app
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pairup.app.net.PcDisplay
import com.pairup.app.net.Streams
import com.pairup.app.projector.PhotoProjector
import com.pairup.app.projector.ProjMode
import com.pairup.app.projector.ProjState
import com.pairup.app.projector.Projector
import com.pairup.app.projector.ProjectorService
import com.pairup.app.ui.ClickSound
import com.pairup.app.ui.ClickTone
import com.pairup.app.ui.Jn
import com.pairup.app.ui.NeuCard
import com.pairup.app.ui.Note
import com.pairup.app.ui.SectionTitle
import com.pairup.app.ui.Ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SecondDisplayScreen(
  onBack: (() -> Unit)? = null,
  isActive: Boolean = true,
  onOpenDisplay: (Int) -> Unit,
) {
  val pageBar = com.pairup.app.ui.LocalPageBar.current
  if (onBack != null) BackHandler(enabled = isActive, onBack = onBack)

  val context = LocalContext.current
  val activity = LocalActivity.current
  val scope = rememberCoroutineScope()

  var preview by remember { mutableStateOf<ImageBitmap?>(null) }
  var monitorPreviews by remember { mutableStateOf<Map<Int, ImageBitmap>>(emptyMap()) }
  var previewLoading by remember { mutableStateOf(false) }
  var streamReady by remember { mutableStateOf(false) }
  var streamStatus by remember { mutableStateOf<String?>(null) }
  var surfaceRef by remember { mutableStateOf<Surface?>(null) }
  val player = remember(context) {
    ScreenPlayer(
      context = context,
      onConfig = { _, _ -> streamReady = true; streamStatus = null },
      onCursor = { _, _ -> },
      onStatus = { st -> streamStatus = st },
    )
  }
  DisposableEffect(player) { onDispose { player.stop() } }

  var displays by remember { mutableStateOf<List<PcDisplay>>(emptyList()) }
  var loading by remember { mutableStateOf(true) }
  var error by remember { mutableStateOf<String?>(null) }
  var modeBusy by remember { mutableStateOf(false) }
  var modeNote by remember { mutableStateOf<String?>(null) }
  var askExtendDriver by remember { mutableStateOf(false) }

  // Cast phone to PC state (inline, no extra page)
  val projState by Projector.state.collectAsState()
  var askCameraWhy by remember { mutableStateOf(false) }
  var cameraBlocked by remember { mutableStateOf(false) }
  var pendingProj by remember { mutableStateOf<ProjMode?>(null) }
  val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }

  val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
    val data = r.data
    if (r.resultCode == Activity.RESULT_OK && data != null) ProjectorService.startScreen(context, r.resultCode, data)
    else Toast.makeText(context, "Screen sharing was not allowed", Toast.LENGTH_SHORT).show()
  }

  fun startScreenCast() {
    val mpm = context.getSystemService(MediaProjectionManager::class.java)
    try {
      capture.launch(mpm.createScreenCaptureIntent())
    } catch (_: Exception) {
      Toast.makeText(context, "This phone can't share its screen", Toast.LENGTH_LONG).show()
    }
  }

  val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) ProjectorService.startCamera(context, front = false) else cameraBlocked = true
  }

  fun startCameraCast() {
    when {
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED ->
        ProjectorService.startCamera(context, front = false)
      activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true -> askCameraWhy = true
      else -> cameraPermission.launch(Manifest.permission.CAMERA)
    }
  }

  fun goProj(mode: ProjMode) = when (mode) {
    ProjMode.SCREEN -> startScreenCast()
    ProjMode.CAMERA -> startCameraCast()
    ProjMode.PHOTO, ProjMode.WEBCAM -> {}
  }

  val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    pendingProj?.let(::goProj)
    pendingProj = null
  }

  fun beginProj(mode: ProjMode) {
    ClickSound.play(ClickTone.ACTION)
    if (Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      pendingProj = mode
      notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    } else goProj(mode)
  }

  fun showPhoto(uri: Uri?) {
    if (uri == null) return
    scope.launch {
      PhotoProjector.show(context.applicationContext, uri)?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
  }
  val pickFallback = rememberLauncherForActivityResult(ActivityResultContracts.GetContent(), ::showPhoto)
  val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::showPhoto)
  fun pickPhotoToCast() {
    ClickSound.play(ClickTone.ACTION)
    try {
      pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    } catch (_: Exception) {
      runCatching { pickFallback.launch("image/*") }
        .onFailure { Toast.makeText(context, "No app to pick a photo", Toast.LENGTH_SHORT).show() }
    }
  }

  suspend fun fetchPreview(index: Int? = null) {
    val targetIdx = index ?: displays.firstOrNull { it.primary }?.index ?: displays.firstOrNull()?.index ?: 0
    val bmp = runCatching {
      withContext(Dispatchers.IO) {
        Streams.preview(context, targetIdx)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
      }
    }.getOrNull()
    if (bmp != null) {
      monitorPreviews = monitorPreviews + (targetIdx to bmp)
      preview = bmp
    }
  }

  fun loadPreview(index: Int? = null) {
    scope.launch {
      if (preview == null) previewLoading = true
      fetchPreview(index)
      previewLoading = false
    }
  }

  fun loadDisplays() {
    scope.launch {
      loading = true
      error = null
      val res = runCatching { withContext(Dispatchers.IO) { Streams.listDisplays(context) } }
      res.onSuccess {
        displays = it
      }.onFailure {
        error = if (it is Streams.NotPaired) "Pair with a PC first." else "Could not load displays."
      }
      loading = false
    }
  }

  fun refreshAll() {
    loadDisplays()
    loadPreview()
  }

  fun applyDisplayMode(mode: String, label: String) {
    ClickSound.play(ClickTone.ACTION)
    modeBusy = true
    modeNote = null
    scope.launch {
      val ok = runCatching { withContext(Dispatchers.IO) { Streams.setDisplayMode(context, mode) } }
        .getOrElse { false }
      modeNote = if (ok) "$label applied" else "Could not switch display mode"
      modeBusy = false
      delay(350)
      refreshAll()
    }
  }

  DisposableEffect(isActive) {
    if (isActive) {
      pageBar.title = "Display"
      pageBar.back = onBack
      pageBar.action = {
        IconButton(onClick = { ClickSound.play(ClickTone.SOFT); refreshAll() }) {
          Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Jn.Red)
        }
      }
    }
    onDispose {
      if (isActive) {
        pageBar.clear()
      }
    }
  }

  val lifecycleOwner = LocalLifecycleOwner.current
  val primaryIdx = displays.firstOrNull { it.primary }?.index ?: displays.firstOrNull()?.index ?: 0
  LaunchedEffect(isActive) {
    if (isActive) {
      loadDisplays()
    }
  }
  // Start hardware-decoded live preview ONLY while this tab is visible and started.
  LaunchedEffect(isActive, surfaceRef, primaryIdx, lifecycleOwner) {
    val s = surfaceRef
    if (!isActive || s == null || !s.isValid) {
      player.stop()
      streamReady = false
      return@LaunchedEffect
    }
    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      player.start(s, half = true, displayIndex = primaryIdx)
      try {
        awaitCancellation()
      } finally {
        player.stop()
        streamReady = false
      }
    }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(Jn.Black)
      .verticalScroll(rememberScrollState())
      .padding(Ui.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // 1. Live desktop preview card (taps straight into full-screen interactive view)
    val primaryDisplay = displays.firstOrNull { it.primary } ?: displays.firstOrNull()
    SectionTitle("Watch PC on phone")
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(16f / 9f)
        .clip(RoundedCornerShape(16.dp))
        .background(Jn.Black)
        .pointerInput(Unit) {
            val tapSlopPx = 10.dp.toPx()
            awaitEachGesture {
              val down = awaitFirstDown(requireUnconsumed = true)
              down.consume()
              val w = size.width.coerceAtLeast(1).toFloat()
              val h = size.height.coerceAtLeast(1).toFloat()
              fun sendMove(x: Float, y: Float) {
                val nx = (x / w).coerceIn(0f, 1f)
                val ny = (y / h).coerceIn(0f, 1f)
                app.conn.moveTo((nx * 65535f).toInt(), (ny * 65535f).toInt())
              }
              val start = down.position
              var movedFar = false
              sendMove(start.x, start.y)
              while (true) {
                val ev = awaitPointerEvent()
                val active = ev.changes.firstOrNull { it.pressed }
                if (active != null) {
                  val dx = active.position.x - start.x
                  val dy = active.position.y - start.y
                  if (!movedFar && (dx * dx + dy * dy) > tapSlopPx * tapSlopPx) {
                    movedFar = true
                  }
                  sendMove(active.position.x, active.position.y)
                }
                ev.changes.forEach { it.consume() }
                if (ev.changes.none { it.pressed }) break
              }
              if (!movedFar) {
                ClickSound.play(ClickTone.SOFT)
                app.conn.click(0)
                scope.launch {
                  delay(80)
                  fetchPreview()
                }
              }
            }
          },
        contentAlignment = Alignment.Center,
      ) {
        // Hardware-decoded live desktop stream (smooth 30–60 FPS, half-res preview)
        AndroidView(
          factory = { ctx ->
            SurfaceView(ctx).apply {
              holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                  surfaceRef = holder.surface
                }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                  if (surfaceRef == holder.surface) surfaceRef = null
                  player.stop()
                  streamReady = false
                }
              })
            }
          },
          modifier = Modifier.fillMaxSize(),
        )
        if (!streamReady) {
          val img = preview
          if (img != null) {
            Image(
              bitmap = img,
              contentDescription = "PC screen live preview",
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          } else if (streamStatus == null || streamStatus == "Connecting…") {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = Jn.Red)
          } else {
            Icon(Icons.Filled.Monitor, contentDescription = null, tint = Jn.Muted, modifier = Modifier.size(40.dp))
          }
        }
        // Maximize button (bottom-right) opens full-screen interactive view
        Box(
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(10.dp)
            .size(40.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.65f))
            .clickable {
              ClickSound.play(ClickTone.ACTION)
              player.stop()
              streamReady = false
              onOpenDisplay(primaryDisplay?.index ?: 0)
            },
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Filled.OpenInFull, contentDescription = "Watch full screen", tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }

    // 2. Cast phone to PC (all features listed directly on this page)
    SectionTitle("CAST PHONE TO PC")
    when (val s = projState) {
      ProjState.Idle -> {
        CastOptionCard(
          icon = Icons.Filled.PhoneAndroid,
          title = ProjMode.SCREEN.label,
          subtitle = "Mirror your phone screen in a window on the PC",
          enabled = true,
          onClick = { beginProj(ProjMode.SCREEN) },
        )
        CastOptionCard(
          icon = Icons.Filled.Videocam,
          title = ProjMode.CAMERA.label,
          subtitle = if (hasCamera) "Stream phone camera to the PC" else "No camera available on this phone",
          enabled = hasCamera,
          onClick = { beginProj(ProjMode.CAMERA) },
        )
        CastOptionCard(
          icon = Icons.Filled.Image,
          title = ProjMode.PHOTO.label,
          subtitle = "Display a photo from your phone on the PC",
          enabled = true,
          onClick = { pickPhotoToCast() },
        )
      }
      is ProjState.Connecting, is ProjState.Showing -> {
        val mode = if (s is ProjState.Connecting) s.mode else (s as ProjState.Showing).mode
        val showing = s is ProjState.Showing
        NeuCard(modifier = Modifier.fillMaxWidth()) {
          Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
              Text(mode.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White)
              Text(
                text = if (showing) "Showing on PC" else "Connecting…",
                style = MaterialTheme.typography.bodySmall,
                color = if (showing) Jn.Red else Jn.Muted,
                fontWeight = FontWeight.SemiBold,
              )
            }
            if (mode == ProjMode.CAMERA || mode == ProjMode.WEBCAM) {
              OutlinedButton(onClick = { ProjectorService.switchCamera(context) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Cameraswitch, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Switch camera")
              }
            } else if (mode == ProjMode.PHOTO) {
              OutlinedButton(onClick = { pickPhotoToCast() }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Pick another photo")
              }
            }
            Button(
              onClick = {
                if (mode == ProjMode.PHOTO) PhotoProjector.done() else ProjectorService.stop(context)
              },
              colors = ButtonDefaults.buttonColors(containerColor = Jn.Red, contentColor = Color.White),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.size(8.dp))
              Text("Stop casting")
            }
          }
        }
      }
      is ProjState.Ended -> {
        NeuCard(modifier = Modifier.fillMaxWidth()) {
          Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(s.mode.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White)
            Note(s.message)
            Button(onClick = { Projector.clearEnded(); PhotoProjector.done() }, modifier = Modifier.fillMaxWidth()) { Text("OK") }
          }
        }
      }
    }

    // 4. Extend PC desktop to phone
    SectionTitle("EXTEND TO PHONE")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(
        enabled = !modeBusy,
        onClick = {
          if (displays.size >= 2) {
            ClickSound.play(ClickTone.ACTION)
            modeBusy = true
            modeNote = null
            scope.launch {
              val ok = runCatching { withContext(Dispatchers.IO) { Streams.setDisplayMode(context, "extend") } }
                .getOrElse { false }
              modeBusy = false
              if (ok) {
                delay(350)
                onOpenDisplay(1)
              } else {
                modeNote = "Could not switch Windows to Extend mode"
              }
            }
          } else {
            ClickSound.play(ClickTone.SOFT)
            askExtendDriver = true
          }
        },
        modifier = Modifier.fillMaxWidth(),
      ) { Text("Use phone as extended monitor") }
      if (modeBusy) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Jn.Red)
      }
      modeNote?.let { Note(it) }
    }

    Spacer(Modifier.height(8.dp))
  }

  if (askCameraWhy) {
    AlertDialog(
      onDismissRequest = { askCameraWhy = false },
      containerColor = Jn.Dialog,
      titleContentColor = Jn.White,
      textContentColor = Jn.Muted,
      title = { Text("Camera access") },
      text = { Text("Pair Up needs the camera to show it on your PC. Nothing is recorded or saved.") },
      confirmButton = {
        TextButton(onClick = { askCameraWhy = false; cameraPermission.launch(Manifest.permission.CAMERA) }) { Text("Continue", color = Jn.Red) }
      },
      dismissButton = { TextButton(onClick = { askCameraWhy = false }) { Text("Cancel", color = Jn.Muted) } },
    )
  }
  if (cameraBlocked) {
    AlertDialog(
      onDismissRequest = { cameraBlocked = false },
      containerColor = Jn.Dialog,
      titleContentColor = Jn.White,
      textContentColor = Jn.Muted,
      title = { Text("Camera is off for Pair Up") },
      text = { Text("Allow the camera in the app's settings to show it on your PC.") },
      confirmButton = {
        TextButton(onClick = { cameraBlocked = false; openAppSettingsForCast(context) }) { Text("App settings", color = Jn.Red) }
      },
      dismissButton = { TextButton(onClick = { cameraBlocked = false }) { Text("Cancel", color = Jn.Muted) } },
    )
  }
  if (askExtendDriver) {
    AlertDialog(
      onDismissRequest = { askExtendDriver = false },
      containerColor = Jn.Dialog,
      titleContentColor = Jn.White,
      textContentColor = Jn.Muted,
      title = { Text("Virtual display needed on PC") },
      text = {
        Text(
          "Windows needs a second monitor or a Virtual Display Driver (IddCx) to create an extended desktop.\n\n" +
            "Install a free Virtual Display Driver on your PC, then tap Refresh — Monitor 2 will appear above and stream to your phone."
        )
      },
      confirmButton = {
        TextButton(onClick = {
          askExtendDriver = false
          scope.launch {
            withContext(Dispatchers.IO) {
              runCatching { Streams.openUrl(context, "https://github.com/VirtualDrivers/Virtual-Display-Driver/releases") }
            }
          }
        }) { Text("Open driver page on PC", color = Jn.Red) }
      },
      dismissButton = { TextButton(onClick = { askExtendDriver = false }) { Text("Close", color = Jn.Muted) } },
    )
  }
}

@Composable
private fun CastOptionCard(
  icon: ImageVector,
  title: String,
  subtitle: String,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  NeuCard(
    onClick = if (enabled) onClick else null,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(icon, contentDescription = null, tint = if (enabled) Jn.Red else Jn.Muted, modifier = Modifier.size(24.dp))
      Spacer(Modifier.size(14.dp))
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = if (enabled) Jn.White else Jn.Muted)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
      }
      if (enabled) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Jn.Muted)
    }
  }
}

private fun openAppSettingsForCast(context: Context) {
  runCatching {
    context.startActivity(
      Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
  }
}

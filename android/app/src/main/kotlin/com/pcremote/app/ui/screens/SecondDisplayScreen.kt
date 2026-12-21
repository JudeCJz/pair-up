package com.pcremote.app.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.PlayArrow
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
import com.pcremote.app.net.PcDisplay
import com.pcremote.app.net.Streams
import com.pcremote.app.projector.PhotoProjector
import com.pcremote.app.projector.ProjMode
import com.pcremote.app.projector.ProjState
import com.pcremote.app.projector.Projector
import com.pcremote.app.projector.ProjectorService
import com.pcremote.app.ui.ClickSound
import com.pcremote.app.ui.ClickTone
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.NeuCard
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.Ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SecondDisplayScreen(
  onBack: (() -> Unit)? = null,
  isActive: Boolean = true,
  onOpenDisplay: (Int) -> Unit,
) {
  if (onBack != null) BackHandler(enabled = isActive, onBack = onBack)

  val context = LocalContext.current
  val activity = LocalActivity.current
  val scope = rememberCoroutineScope()

  var preview by remember { mutableStateOf<ImageBitmap?>(null) }
  var previewLoading by remember { mutableStateOf(false) }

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
    ProjMode.PHOTO -> {}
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

  fun loadPreview() {
    scope.launch {
      previewLoading = true
      val bmp = runCatching {
        withContext(Dispatchers.IO) {
          val bytes = Streams.screenshot(context)
          val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
          BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        }
      }.getOrNull()
      if (bmp != null) preview = bmp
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
      MoreNav.subTitle = if (onBack != null) "Second display" else "Display"
      MoreNav.subBack = onBack
      MoreNav.subAction = {
        IconButton(onClick = { ClickSound.play(ClickTone.SOFT); refreshAll() }) {
          Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Jn.Red)
        }
      }
    }
    onDispose {
      if (isActive) {
        MoreNav.subTitle = null
        MoreNav.subBack = null
        MoreNav.subAction = null
      }
    }
  }

  LaunchedEffect(isActive) {
    if (isActive) refreshAll()
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(Jn.Black)
      .verticalScroll(rememberScrollState())
      .padding(Ui.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // 1. Watch PC on phone with simple live preview
    SectionTitle("WATCH PC ON PHONE")
    NeuCard(
      onClick = {
        ClickSound.play(ClickTone.ACTION)
        onOpenDisplay(0)
      },
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(12.dp))
            .background(Jn.Black),
          contentAlignment = Alignment.Center,
        ) {
          val img = preview
          if (img != null) {
            Image(
              bitmap = img,
              contentDescription = "PC screen preview",
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          } else if (previewLoading) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = Jn.Red)
          } else {
            Icon(Icons.Filled.Monitor, contentDescription = null, tint = Jn.Muted, modifier = Modifier.size(40.dp))
          }
          Box(
            modifier = Modifier
              .size(48.dp)
              .clip(CircleShape)
              .background(Color.Black.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = "Watch full screen", tint = Color.White, modifier = Modifier.size(28.dp))
          }
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(Modifier.weight(1f)) {
            Text("Watch PC screen on phone", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White)
            Text("Tap preview to watch and control at 60 FPS", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
          }
          Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Jn.Muted)
        }
      }
    }

    // 2. Connected monitors list (pick which monitor to stream)
    SectionTitle("CONNECTED MONITORS")
    Note("Monitors detected on your PC. Tap one to stream and control that screen.")
    when {
      loading -> {
        NeuCard(modifier = Modifier.fillMaxWidth()) {
          Box(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            contentAlignment = Alignment.Center,
          ) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = Jn.Red)
          }
        }
      }
      error != null -> {
        NeuCard(modifier = Modifier.fillMaxWidth()) {
          Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(error ?: "Error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { loadDisplays() }) { Text("Retry") }
          }
        }
      }
      displays.isEmpty() -> {
        NeuCard(modifier = Modifier.fillMaxWidth()) {
          Box(Modifier.fillMaxWidth().padding(16.dp)) {
            Note("No displays reported by the PC.")
          }
        }
      }
      else -> {
        displays.forEach { d ->
          NeuCard(
            onClick = {
              ClickSound.play(ClickTone.ACTION)
              onOpenDisplay(d.index)
            },
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(16.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(Icons.Filled.Monitor, contentDescription = null, tint = Jn.Red, modifier = Modifier.size(24.dp))
              Spacer(Modifier.size(14.dp))
              Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  Text(
                    text = if (d.name.isNotBlank()) "Monitor ${d.index + 1} · ${d.name}" else "Monitor ${d.index + 1}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Jn.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                  )
                  if (d.primary) {
                    Surface(
                      shape = RoundedCornerShape(999.dp),
                      color = Jn.Red.copy(alpha = 0.18f),
                    ) {
                      Text(
                        text = "Primary",
                        style = MaterialTheme.typography.labelSmall,
                        color = Jn.Red,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                      )
                    }
                  }
                }
                Text(
                  text = "${d.width} × ${d.height}",
                  style = MaterialTheme.typography.bodySmall,
                  color = Jn.Muted,
                )
              }
              Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Jn.Muted)
            }
          }
        }
      }
    }

    // 3. Cast phone to PC (all features listed directly on this page)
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
            if (mode == ProjMode.CAMERA) {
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
      text = { Text("PC Remote needs the camera to show it on your PC. Nothing is recorded or saved.") },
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
      title = { Text("Camera is off for PC Remote") },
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

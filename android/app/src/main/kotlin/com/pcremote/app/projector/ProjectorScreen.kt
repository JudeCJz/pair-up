package com.pcremote.app.projector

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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.neuRaised
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CAMERA_HONEST =
  "Shows the phone camera in a window on the PC. For OBS or a video call, share or capture that " +
    "window. It is not a webcam device on the PC."

/** "Show on PC": phone screen, phone camera or one photo in a window on the PC (stream kind 12). */
@Composable
fun ProjectorScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val activity = LocalActivity.current
  val scope = rememberCoroutineScope()
  val state by Projector.state.collectAsState()
  var askCameraWhy by remember { mutableStateOf(false) }
  var cameraBlocked by remember { mutableStateOf(false) }
  /** What to start once the notification permission question is answered. */
  var pending by remember { mutableStateOf<ProjMode?>(null) }
  val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }

  BackHandler(onBack = onBack)

  val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
    val data = r.data
    if (r.resultCode == Activity.RESULT_OK && data != null) ProjectorService.startScreen(context, r.resultCode, data)
    else Toast.makeText(context, "Screen sharing was not allowed", Toast.LENGTH_SHORT).show()
  }

  fun startScreen() {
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

  fun startCamera() {
    when {
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED ->
        ProjectorService.startCamera(context, front = false)
      activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true -> askCameraWhy = true
      else -> cameraPermission.launch(Manifest.permission.CAMERA)
    }
  }

  fun go(mode: ProjMode) = when (mode) {
    ProjMode.SCREEN -> startScreen()
    ProjMode.CAMERA -> startCamera()
    ProjMode.PHOTO -> {}
  }

  // The "Showing" notification with its Stop button needs permission on Android 13+ (asked once).
  val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    pending?.let(::go)
    pending = null
  }

  fun begin(mode: ProjMode) {
    if (Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      pending = mode
      notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    } else go(mode)
  }

  fun showPhoto(uri: Uri?) {
    if (uri == null) return
    scope.launch {
      PhotoProjector.show(context.applicationContext, uri)?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
  }
  val pickFallback = rememberLauncherForActivityResult(ActivityResultContracts.GetContent(), ::showPhoto)
  val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::showPhoto)
  fun pick() {
    try {
      pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    } catch (_: Exception) {
      runCatching { pickFallback.launch("image/*") }
        .onFailure { Toast.makeText(context, "No app to pick a photo", Toast.LENGTH_SHORT).show() }
    }
  }

  Box(Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding()) {
    Column(Modifier.fillMaxSize()) {
      Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = Ui.ScreenPadding), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) }
        Text("Show on PC", style = MaterialTheme.typography.titleMedium, color = Jn.White)
      }
      Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        when (val s = state) {
          ProjState.Idle -> {
            Choice(Icons.Filled.PhoneAndroid, ProjMode.SCREEN.label, "Mirror this phone's screen in a window on the PC. Double-click the window for full screen.") {
              begin(ProjMode.SCREEN)
            }
            Choice(
              Icons.Filled.Videocam, ProjMode.CAMERA.label,
              if (hasCamera) CAMERA_HONEST else "This phone has no camera.",
              enabled = hasCamera,
            ) { begin(ProjMode.CAMERA) }
            Choice(Icons.Filled.Image, ProjMode.PHOTO.label, "Show one picture big on the PC. Pick another to replace it.") { pick() }
          }
          is ProjState.Connecting -> Running(s.mode, showing = false, onPick = ::pick)
          is ProjState.Showing -> Running(s.mode, showing = true, onPick = ::pick)
          is ProjState.Ended -> {
            Panel {
              Text(s.mode.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White)
              Spacer(Modifier.size(6.dp))
              StatusLine(s.message, Jn.Red)
              Spacer(Modifier.size(12.dp))
              Button(onClick = { Projector.clearEnded(); PhotoProjector.done() }, modifier = Modifier.fillMaxWidth()) { Text("OK") }
            }
          }
        }
      }
    }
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
        TextButton(onClick = { cameraBlocked = false; openAppSettings(context) }) { Text("App settings", color = Jn.Red) }
      },
      dismissButton = { TextButton(onClick = { cameraBlocked = false }) { Text("Cancel", color = Jn.Muted) } },
    )
  }
}

private fun openAppSettings(context: Context) {
  runCatching {
    context.startActivity(
      Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
  }
}

@Composable
private fun Running(mode: ProjMode, showing: Boolean, onPick: () -> Unit) {
  val context = LocalContext.current
  Panel {
    Text(mode.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White)
    Spacer(Modifier.size(6.dp))
    if (showing) StatusLine("Showing on PC", Jn.White) else StatusLine("Connecting…", Jn.Muted, busy = true)
    Spacer(Modifier.size(12.dp))
    when (mode) {
      ProjMode.CAMERA -> {
        CameraPreview()
        Spacer(Modifier.size(8.dp))
        Text(CAMERA_HONEST, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
        Spacer(Modifier.size(12.dp))
        val front by Projector.frontCamera.collectAsState()
        OutlinedButton(onClick = { ProjectorService.switchCamera(context) }, modifier = Modifier.fillMaxWidth()) {
          Icon(Icons.Filled.Cameraswitch, null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.size(8.dp))
          Text(if (front) "Use the back camera" else "Use the front camera")
        }
        Spacer(Modifier.size(8.dp))
        StopButton { ProjectorService.stop(context) }
      }
      ProjMode.SCREEN -> {
        Text(
          "Everything on this phone's screen shows on the PC, notifications too. Stop here or from the notification.",
          style = MaterialTheme.typography.bodySmall,
          color = Jn.Muted,
        )
        Spacer(Modifier.size(12.dp))
        StopButton { ProjectorService.stop(context) }
      }
      ProjMode.PHOTO -> {
        val photo by PhotoProjector.photo.collectAsState()
        photo?.let { b ->
          val img = remember(b) { b.asImageBitmap() }
          PreviewImage(img)
          Spacer(Modifier.size(12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = onPick, enabled = showing, modifier = Modifier.weight(1f)) { Text("Next photo") }
          Button(onClick = { PhotoProjector.done() }, modifier = Modifier.weight(1f)) { Text("Done") }
        }
      }
    }
  }
}

/** The latest picture sent to the PC, decoded small and only while this is on screen. */
@Composable
private fun CameraPreview() {
  val jpeg by Projector.preview.collectAsState()
  var img by remember { mutableStateOf<ImageBitmap?>(null) }
  DisposableEffect(Unit) {
    Projector.previewWanted = true
    onDispose { Projector.previewWanted = false }
  }
  LaunchedEffect(jpeg) {
    val j = jpeg ?: return@LaunchedEffect
    val decoded = withContext(Dispatchers.Default) {
      runCatching { BitmapFactory.decodeByteArray(j, 0, j.size, BitmapFactory.Options().apply { inSampleSize = 2 }) }.getOrNull()
    }
    if (decoded != null) img = decoded.asImageBitmap()
  }
  val i = img
  if (i == null) {
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(Ui.KeyRadius)).background(Jn.Raised), contentAlignment = Alignment.Center) {
      CircularProgressIndicator(Modifier.size(24.dp), color = Jn.Red, strokeWidth = 2.dp)
    }
  } else {
    PreviewImage(i)
  }
}

@Composable
private fun PreviewImage(img: ImageBitmap) {
  val ratio = if (img.height > 0) (img.width.toFloat() / img.height).coerceIn(0.4f, 2.5f) else 16f / 9f
  Image(
    img,
    contentDescription = "Picture on the PC",
    contentScale = ContentScale.Fit,
    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).aspectRatio(ratio, matchHeightConstraintsFirst = true)
      .clip(RoundedCornerShape(Ui.KeyRadius)).background(Jn.Raised),
  )
}

@Composable
private fun StopButton(onClick: () -> Unit) {
  Button(
    onClick = onClick,
    colors = ButtonDefaults.buttonColors(containerColor = Jn.Red, contentColor = Jn.White),
    modifier = Modifier.fillMaxWidth(),
  ) { Text("Stop") }
}

@Composable
private fun StatusLine(text: String, color: androidx.compose.ui.graphics.Color, busy: Boolean = false) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    if (busy) CircularProgressIndicator(Modifier.size(12.dp), color = Jn.Muted, strokeWidth = 1.5.dp)
    else Box(Modifier.size(8.dp).background(color, CircleShape))
    Spacer(Modifier.size(8.dp))
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
  }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
  val shape = RoundedCornerShape(Ui.SurfaceRadius)
  Column(
    Modifier.fillMaxWidth().neuRaised(Ui.SurfaceRadius, elevation = 5.dp).clip(shape).padding(16.dp),
  ) { content() }
}

@Composable
private fun Choice(icon: ImageVector, title: String, subtitle: String, enabled: Boolean = true, onClick: () -> Unit) {
  val shape = RoundedCornerShape(Ui.SurfaceRadius)
  Row(
    Modifier
      .fillMaxWidth()
      .neuRaised(Ui.SurfaceRadius, elevation = 5.dp)
      .clip(shape)
      .clickable(enabled = enabled, onClick = onClick)
      .padding(16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = if (enabled) Jn.Red else Jn.Muted, modifier = Modifier.size(28.dp))
    Spacer(Modifier.size(16.dp))
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = if (enabled) Jn.White else Jn.Muted)
      Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
    }
  }
}

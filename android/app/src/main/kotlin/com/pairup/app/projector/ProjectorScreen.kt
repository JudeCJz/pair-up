package com.pairup.app.projector

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Image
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
import com.pairup.app.ui.LeaveHandler
import com.pairup.app.ui.PageBack
import com.pairup.app.ui.PageTitle
import com.pairup.app.ui.Jn
import com.pairup.app.ui.Ui
import com.pairup.app.ui.neuRaised
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val WEBCAM_NOTE =
  "In Zoom, Teams, OBS or the browser on the PC, pick the camera \"Pair Up Phone Camera\". It is there while this runs. " +
    "Hold the phone sideways to fill the picture."

/**
 * "Webcam": the phone camera as a camera device on the PC (stream kind 12, mode 4). Casting the
 * phone screen, camera or a photo to a window is on the Display tab.
 */
@Composable
fun ProjectorScreen(onBack: () -> Unit, embedded: Boolean = false) {
  val context = LocalContext.current
  val activity = LocalActivity.current
  val state by Projector.state.collectAsState()
  var askCameraWhy by remember { mutableStateOf(false) }
  var cameraBlocked by remember { mutableStateOf(false) }
  val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }

  if (!embedded) LeaveHandler(onBack)

  val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) ProjectorService.startCamera(context, front = true, webcam = true) else cameraBlocked = true
  }

  fun startCamera() {
    when {
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED ->
        ProjectorService.startCamera(context, front = true, webcam = true)
      activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true -> askCameraWhy = true
      else -> cameraPermission.launch(Manifest.permission.CAMERA)
    }
  }

  // The "Showing" notification with its Stop button needs permission on Android 13+ (asked once).
  val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    startCamera()
  }

  fun begin() {
    if (Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS) else startCamera()
  }

  val content: @Composable () -> Unit = {
    Column(
      Modifier.fillMaxWidth().padding(if (embedded) 4.dp else Ui.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      when (val s = state) {
        ProjState.Idle -> {
          Choice(
            Icons.Filled.Videocam, "Start webcam",
            if (hasCamera) "This phone becomes the PC's camera (Windows 11)" else "No camera.",
            enabled = hasCamera,
            onClick = ::begin,
          )
          Text(WEBCAM_NOTE, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
        }
        is ProjState.Connecting -> Running(s.mode, showing = false)
        is ProjState.Showing -> Running(s.mode, showing = true)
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
  if (embedded) {
    content()
  } else {
    Box(
      Modifier
        .fillMaxSize()
        .background(Jn.Black)
        .safeDrawingPadding(),
    ) {
      Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = Ui.ScreenPadding), verticalAlignment = Alignment.CenterVertically) {
          PageBack(onBack)
          PageTitle("Webcam")
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
          content()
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
private fun Running(mode: ProjMode, showing: Boolean) {
  val context = LocalContext.current
  Panel {
    Text(mode.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White)
    Spacer(Modifier.size(6.dp))
    if (showing) StatusLine(if (mode == ProjMode.WEBCAM) "Live" else "Showing on PC", Jn.White) else StatusLine("Connecting…", Jn.Muted, busy = true)
    Spacer(Modifier.size(12.dp))
    if (mode == ProjMode.WEBCAM) {
      CameraPreview()
      Spacer(Modifier.size(8.dp))
      Text(WEBCAM_NOTE, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
      Spacer(Modifier.size(12.dp))
      val front by Projector.frontCamera.collectAsState()
      OutlinedButton(onClick = { ProjectorService.switchCamera(context) }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Cameraswitch, null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text(if (front) "Use the back camera" else "Use the front camera")
      }
    } else {
      Text("Stop this before using the phone as a webcam.", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
    }
    Spacer(Modifier.size(8.dp))
    StopButton { if (mode == ProjMode.PHOTO) PhotoProjector.done() else ProjectorService.stop(context) }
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
      if (subtitle.isNotEmpty()) {
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
      }
    }
  }
}

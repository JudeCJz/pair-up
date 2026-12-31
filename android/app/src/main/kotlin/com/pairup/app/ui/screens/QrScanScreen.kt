package com.pairup.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.pairup.app.net.QrLink
import com.pairup.app.ui.Jn
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Compact rounded inline QR scanner card (NectarLink PairingScreen style).
 * Opens directly on the pairing screen so you can point and scan immediately.
 */
@Composable
fun QrScanBox(
  onScanned: (QrLink) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  var hasPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
    )
  }
  val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    hasPermission = granted
  }
  val delivered = remember { AtomicBoolean(false) }
  val executor = remember { Executors.newSingleThreadExecutor() }
  DisposableEffect(Unit) {
    onDispose { executor.shutdown() }
  }

  Box(
    modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(28.dp))
      .background(if (hasPermission) Color.Black else Jn.Card),
    contentAlignment = Alignment.Center,
  ) {
    if (hasPermission) {
      val previewView = remember {
        PreviewView(context).apply {
          scaleType = PreviewView.ScaleType.FILL_CENTER
        }
      }
      DisposableEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(context)
        val listener = Runnable {
          val provider = runCatching { future.get() }.getOrNull() ?: return@Runnable
          val preview = Preview.Builder().build().also {
            it.surfaceProvider = previewView.surfaceProvider
          }
          val res = ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            .build()
          val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(res)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
          val reader = MultiFormatReader().apply {
            setHints(
              mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
              ),
            )
          }
          analysis.setAnalyzer(executor) { image ->
            try {
              if (!delivered.get()) {
                decodeQr(reader, image)?.let { raw ->
                  val link = runCatching { QrLink.parse(Uri.parse(raw)) }.getOrNull()
                    ?: QrLink.parseJson(raw)
                  if (link != null && delivered.compareAndSet(false, true)) {
                    previewView.post { onScanned(link) }
                  }
                }
              }
            } finally {
              image.close()
            }
          }
          runCatching {
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
          }
        }
        future.addListener(listener, ContextCompat.getMainExecutor(context))
        onDispose { runCatching { future.get().unbindAll() } }
      }
      AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
    } else {
      Column(
        Modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Text("Scan QR code", style = MaterialTheme.typography.titleMedium, color = Jn.White, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text("Allow camera access to scan the code shown on your PC.", style = MaterialTheme.typography.bodySmall, color = Jn.Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))
        Button(onClick = { askPermission.launch(Manifest.permission.CAMERA) }) {
          Text("Allow camera")
        }
      }
    }
  }
}

/**
 * In-app QR scanner powered by CameraX + ZXing (same stack as NectarLink).
 * Works completely offline without Google Play Services.
 */
@Composable
fun QrScanScreen(
  onScanned: (QrLink) -> Unit,
  onClose: () -> Unit,
) {
  BackHandler(onBack = onClose)
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  var hasPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
    )
  }
  val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    hasPermission = granted
  }
  LaunchedEffect(Unit) {
    if (!hasPermission) askPermission.launch(Manifest.permission.CAMERA)
  }

  var torchOn by remember { mutableStateOf(false) }
  var boundCamera by remember { mutableStateOf<Camera?>(null) }
  val delivered = remember { AtomicBoolean(false) }
  val executor = remember { Executors.newSingleThreadExecutor() }
  DisposableEffect(Unit) {
    onDispose { executor.shutdown() }
  }

  Box(Modifier.fillMaxSize().background(Color.Black)) {
    if (hasPermission) {
      val previewView = remember { PreviewView(context) }
      DisposableEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(context)
        val listener = Runnable {
          val provider = runCatching { future.get() }.getOrNull() ?: return@Runnable
          val preview = Preview.Builder().build().also {
            it.surfaceProvider = previewView.surfaceProvider
          }
          val res = ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            .build()
          val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(res)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
          val reader = MultiFormatReader().apply {
            setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
          }
          analysis.setAnalyzer(executor) { image ->
            try {
              if (!delivered.get()) {
                decodeQr(reader, image)?.let { raw ->
                  val link = runCatching { QrLink.parse(Uri.parse(raw)) }.getOrNull()
                    ?: QrLink.parseJson(raw)
                  if (link != null && delivered.compareAndSet(false, true)) {
                    previewView.post { onScanned(link) }
                  }
                }
              }
            } finally {
              image.close()
            }
          }
          runCatching {
            provider.unbindAll()
            boundCamera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
          }
        }
        future.addListener(listener, ContextCompat.getMainExecutor(context))
        onDispose {
          runCatching { future.get().unbindAll() }
          boundCamera = null
        }
      }
      AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

      // Viewfinder overlay frame
      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
          Modifier
            .size(240.dp)
            .clip(RoundedCornerShape(24.dp))
            .border(2.dp, Jn.Red, RoundedCornerShape(24.dp)),
        )
      }
    } else {
      Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Text("Camera permission needed", style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text("Allow camera access to scan the QR code shown in Pair Up on your PC.", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.75f), textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        Button(onClick = { askPermission.launch(Manifest.permission.CAMERA) }) {
          Text("Allow camera")
        }
      }
    }

    // Top controls
    Row(
      Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onClose,
        modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape),
      ) {
        Icon(Icons.Filled.Close, "Close scanner", tint = Color.White)
      }
      if (boundCamera?.cameraInfo?.hasFlashUnit() == true) {
        IconButton(
          onClick = {
            torchOn = !torchOn
            boundCamera?.cameraControl?.enableTorch(torchOn)
          },
          modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape),
        ) {
          Icon(if (torchOn) Icons.Filled.FlashOff else Icons.Filled.FlashOn, "Toggle flash", tint = Color.White)
        }
      }
    }

    if (hasPermission) {
      Text(
        "Point your camera at the QR code on your PC",
        style = MaterialTheme.typography.bodyMedium,
        color = Color.White,
        textAlign = TextAlign.Center,
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .safeDrawingPadding()
          .padding(horizontal = 24.dp, vertical = 32.dp)
          .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
          .padding(horizontal = 16.dp, vertical = 10.dp),
      )
    }
  }
}

private fun decodeQr(reader: MultiFormatReader, image: ImageProxy): String? {
  val plane = image.planes.firstOrNull() ?: return null
  val w = image.width
  val h = image.height
  val rowStride = plane.rowStride
  val pixelStride = plane.pixelStride
  val buf = plane.buffer
  buf.rewind()
  // Copy Y plane row-by-row into a tightly-packed width*height array.
  // Fixes IllegalArgumentException on devices where the last row omits trailing stride padding.
  val luma = ByteArray(w * h)
  if (pixelStride == 1 && rowStride == w && buf.remaining() >= w * h) {
    buf.get(luma, 0, w * h)
  } else {
    val rowBuf = ByteArray(minOf(rowStride, buf.remaining().coerceAtLeast(1)))
    for (y in 0 until h) {
      val rowStart = y * rowStride
      if (rowStart >= buf.limit()) break
      buf.position(rowStart)
      val toRead = minOf(rowBuf.size, buf.remaining())
      buf.get(rowBuf, 0, toRead)
      val dstOff = y * w
      if (pixelStride == 1) {
        val copyLen = minOf(w, toRead)
        System.arraycopy(rowBuf, 0, luma, dstOff, copyLen)
      } else {
        var x = 0
        var src = 0
        while (x < w && src < toRead) {
          luma[dstOff + x] = rowBuf[src]
          x++
          src += pixelStride
        }
      }
    }
  }
  val source = PlanarYUVLuminanceSource(luma, w, h, 0, 0, w, h, false)
  // Try HybridBinarizer, GlobalHistogramBinarizer, and inverted (for dark-mode QR codes).
  val attempts = listOf(
    BinaryBitmap(HybridBinarizer(source)),
    BinaryBitmap(GlobalHistogramBinarizer(source)),
    BinaryBitmap(HybridBinarizer(source.invert())),
  )
  for (bmp in attempts) {
    val text = runCatching { reader.decodeWithState(bmp).text }.getOrNull()
    reader.reset()
    if (!text.isNullOrEmpty()) return text
  }
  return null
}

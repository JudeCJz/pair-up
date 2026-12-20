package com.pcremote.app.ui.screens.files

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pcremote.app.data.TransferState
import com.pcremote.app.data.Transfers
import com.pcremote.app.net.RemoteEntry
import com.pcremote.app.ui.Jn
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen viewer for a tapped PC file, nothing saved to the phone's storage:
 * pictures (swipe through the folder's pictures, pinch zoom), video / audio (streamed),
 * text (first 1 MB), PDF (temp cache file, deleted on close), anything else: info + Download / Open with.
 */
@Composable
fun FileViewerDialog(start: RemoteEntry, siblings: List<RemoteEntry>, onClose: () -> Unit) {
  Dialog(
    onDismissRequest = onClose,
    properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
  ) {
    val kind = remember(start.path) { FileKinds.kindOf(start) }
    var current by remember(start.path) { mutableStateOf(start) }
    var barVisible by remember { mutableStateOf(true) }
    // A preview that failed falls back to the info panel with Download / Open with.
    var failure by remember(start.path) { mutableStateOf<String?>(null) }

    Box(Modifier.fillMaxSize().background(Jn.Black)) {
      val overlayBar = failure == null && (kind == FileKind.IMAGE || kind == FileKind.VIDEO)
      Column(Modifier.fillMaxSize()) {
        if (!overlayBar) ViewerBar(current, onClose)
        Box(Modifier.weight(1f).fillMaxWidth()) {
          when {
            failure != null -> OtherFilePanel(current, failure)
            kind == FileKind.IMAGE -> {
              val images = remember(siblings, start.path) {
                siblings.filter { !it.dir && FileKinds.kindOf(it) == FileKind.IMAGE }.ifEmpty { listOf(start) }
              }
              ImagePager(images, start, onCurrent = { current = it }, onTap = { barVisible = !barVisible })
            }
            kind == FileKind.VIDEO || kind == FileKind.AUDIO -> MediaPlayerView(
              entry = start,
              audio = kind == FileKind.AUDIO,
              controlsVisible = barVisible,
              onToggleControls = { barVisible = !barVisible },
              onHideControls = { barVisible = false },
              onFailed = { failure = it },
            )
            kind == FileKind.TEXT -> TextViewer(start, onFailed = { failure = it })
            kind == FileKind.PDF -> PdfViewer(start, onFailed = { failure = it })
            else -> OtherFilePanel(start, null)
          }
        }
      }
      if (overlayBar && barVisible) ViewerBar(current, onClose, translucent = true)
    }
  }
}

/** Back, file name, Download; a thin red bar while this file downloads. */
@Composable
private fun ViewerBar(entry: RemoteEntry, onClose: () -> Unit, translucent: Boolean = false) {
  val context = LocalContext.current
  val state by Transfers.state.collectAsState()
  Column(
    Modifier
      .fillMaxWidth()
      .background(if (translucent) Color(0xB3000000) else Jn.Black)
      .statusBarsPadding(),
  ) {
    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) }
      Text(
        entry.name,
        color = Jn.White,
        style = MaterialTheme.typography.titleMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      IconButton(onClick = { Transfers.downloadPcFileInBackground(context, entry) }) {
        Icon(Icons.Filled.Download, "Download to the phone", tint = Jn.White)
      }
    }
    when (val s = state) {
      is TransferState.Receiving -> if (s.name == entry.name) {
        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth().height(2.dp), color = Jn.Red, trackColor = Jn.Border)
      }
      is TransferState.Done -> if (s.message.contains(entry.name)) {
        Text(s.message, color = Jn.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 16.dp, bottom = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      is TransferState.Failed -> Text(s.message, color = Jn.Red, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 16.dp, bottom = 6.dp), maxLines = 2)
      else -> {}
    }
  }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
  Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Loading(progress: Float) {
  Centered {
    if (progress in 0.01f..0.999f) {
      CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(36.dp), color = Jn.Red, strokeWidth = 2.5.dp, trackColor = Jn.Border)
    } else {
      CircularProgressIndicator(Modifier.size(36.dp), color = Jn.Red, strokeWidth = 2.5.dp)
    }
  }
}

// Pictures

private sealed interface Pic {
  data class Loading(val progress: Float) : Pic
  data class Ready(val bitmap: Bitmap) : Pic
  data class Failed(val message: String) : Pic
}

@Composable
private fun ImagePager(images: List<RemoteEntry>, start: RemoteEntry, onCurrent: (RemoteEntry) -> Unit, onTap: () -> Unit) {
  val first = remember(images, start.path) { images.indexOfFirst { it.path == start.path }.coerceAtLeast(0) }
  val pager = rememberPagerState(initialPage = first) { images.size }
  LaunchedEffect(pager, images) {
    snapshotFlow { pager.currentPage }.collect { images.getOrNull(it)?.let(onCurrent) }
  }
  HorizontalPager(
    state = pager,
    modifier = Modifier.fillMaxSize(),
    key = { images[it].path },
    pageSpacing = 8.dp,
  ) { page ->
    ImagePage(images[page], onTap)
  }
}

@Composable
private fun ImagePage(entry: RemoteEntry, onTap: () -> Unit) {
  val context = LocalContext.current
  val conf = LocalConfiguration.current
  val density = LocalDensity.current.density
  // About twice the screen's pixels (sharp when zoomed a little), 2 to 8 MP.
  val maxPixels = remember(conf.screenWidthDp, conf.screenHeightDp, density) {
    (conf.screenWidthDp * density * conf.screenHeightDp * density * 2).toLong().coerceIn(2_000_000L, 8_000_000L)
  }
  var state by remember(entry.path) { mutableStateOf<Pic>(Pic.Loading(0f)) }
  LaunchedEffect(entry.path) {
    state = try {
      val (bytes, _) = ViewerIo.fetchBytes(context, entry, ViewerIo.IMAGE_LIMIT, truncate = false) { p ->
        state = Pic.Loading(p)
      }
      val bmp = withContext(Dispatchers.Default) { ViewerIo.decodeImage(bytes, maxPixels) }
      if (bmp != null) Pic.Ready(bmp) else Pic.Failed("This phone can't show this picture format.")
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      Pic.Failed(ViewerIo.errorText(e))
    }
  }
  when (val s = state) {
    is Pic.Loading -> Loading(s.progress)
    is Pic.Failed -> Centered { FallbackActions(entry, s.message) }
    is Pic.Ready -> ZoomBox(Modifier.fillMaxSize(), onTap = onTap) {
      Image(
        s.bitmap.asImageBitmap(),
        contentDescription = entry.name,
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize(),
      )
    }
  }
}

// Text

@Composable
private fun TextViewer(entry: RemoteEntry, onFailed: (String) -> Unit) {
  val context = LocalContext.current
  var lines by remember(entry.path) { mutableStateOf<List<String>?>(null) }
  var cut by remember(entry.path) { mutableStateOf(false) }
  var progress by remember { mutableFloatStateOf(0f) }
  LaunchedEffect(entry.path) {
    try {
      val (bytes, truncated) = ViewerIo.fetchBytes(context, entry, FileKinds.TEXT_LIMIT, truncate = true) { progress = it }
      val text = withContext(Dispatchers.Default) {
        // Long lines are split so the list stays smooth (minified JSON is one huge line).
        ViewerIo.decodeText(bytes).replace("\r\n", "\n").split('\n').flatMap { l -> if (l.length <= 2000) listOf(l) else l.chunked(2000) }
      }
      cut = truncated
      lines = text
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      onFailed(ViewerIo.errorText(e))
    }
  }
  val l = lines
  if (l == null) {
    Loading(progress)
    return
  }
  LazyColumn(
    Modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
  ) {
    if (cut) {
      item {
        Text(
          "Showing the first ${FileKinds.formatSize(FileKinds.TEXT_LIMIT)} of ${FileKinds.formatSize(entry.size)}. Download it for the rest.",
          color = Jn.Muted,
          style = MaterialTheme.typography.labelSmall,
          modifier = Modifier.padding(vertical = 8.dp),
        )
      }
    }
    itemsIndexed(l) { _, line ->
      Text(
        line.ifEmpty { " " },
        color = Jn.White,
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 16.sp,
      )
    }
  }
}

// PDF

@Composable
private fun PdfViewer(entry: RemoteEntry, onFailed: (String) -> Unit) {
  val context = LocalContext.current
  var doc by remember(entry.path) { mutableStateOf<PdfDoc?>(null) }
  var progress by remember { mutableFloatStateOf(0f) }
  LaunchedEffect(entry.path) {
    val file = File(FileKinds.viewerDir(context), UUID.randomUUID().toString() + ".pdf")
    try {
      ViewerIo.fetchToFile(context, entry, file, ViewerIo.PDF_LIMIT) { progress = it }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      onFailed(ViewerIo.errorText(e))
      return@LaunchedEffect
    }
    try {
      doc = withContext(Dispatchers.IO) { PdfDoc.open(file) } // PdfPages closes it and deletes the file
    } catch (e: CancellationException) {
      file.delete()
      throw e
    } catch (e: Throwable) {
      file.delete()
      onFailed(
        if (e is SecurityException) "This PDF has a password. Download it or open it in another app."
        else "Can't show this PDF here. Download it or open it in another app.",
      )
    }
  }
  val d = doc
  if (d == null) Loading(progress) else PdfPages(d, onTap = {})
}

// Anything else, or a preview that failed

@Composable
private fun OtherFilePanel(entry: RemoteEntry, failure: String?) {
  Centered {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 420.dp)) {
      Icon(FileKinds.icon(entry, false), null, tint = Jn.White, modifier = Modifier.size(56.dp))
      Spacer(Modifier.height(16.dp))
      Text(entry.name, color = Jn.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
      Spacer(Modifier.height(6.dp))
      val date = if (entry.modified > 0) " · " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(entry.modified * 1000)) else ""
      Text(FileKinds.formatSize(entry.size) + date, color = Jn.Muted, style = MaterialTheme.typography.bodySmall)
      Text(entry.path, color = Jn.Muted, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
      Spacer(Modifier.height(20.dp))
      FallbackActions(entry, failure)
    }
  }
}

/** Optional message, then Download (to Downloads/PC Remote) and Open with (cached copy, other app). */
@Composable
private fun FallbackActions(entry: RemoteEntry, message: String?) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var opening by remember { mutableStateOf(false) }
  var progress by remember { mutableFloatStateOf(0f) }
  var note by remember { mutableStateOf<String?>(null) }
  Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.navigationBarsPadding()) {
    message?.let {
      Text(it, color = Jn.Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
      Spacer(Modifier.height(16.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Button(
        onClick = { Transfers.downloadPcFileInBackground(context, entry) },
        colors = ButtonDefaults.buttonColors(containerColor = Jn.Red, contentColor = Jn.White),
      ) { Text("Download") }
      OutlinedButton(
        onClick = {
          if (opening) return@OutlinedButton
          opening = true
          note = null
          scope.launch {
            try {
              val dir = File(FileKinds.shareDir(context), UUID.randomUUID().toString().take(8)).apply { mkdirs() }
              val f = ViewerIo.fetchToFile(context, entry, File(dir, FileKinds.safeName(entry.name)), ViewerIo.OPEN_WITH_LIMIT) { progress = it }
              note = ViewerIo.openWith(context, f, FileKinds.mimeOf(entry.name))
            } catch (e: CancellationException) {
              throw e
            } catch (e: Throwable) {
              note = ViewerIo.errorText(e)
            } finally {
              opening = false
            }
          }
        },
        border = BorderStroke(1.dp, Jn.Border),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Jn.White),
      ) { Text(if (opening) "Getting it..." else "Open with") }
    }
    if (opening) {
      Spacer(Modifier.height(12.dp))
      LinearProgressIndicator(progress = { progress }, modifier = Modifier.widthIn(max = 240.dp).fillMaxWidth(), color = Jn.Red, trackColor = Jn.Border)
    }
    note?.let {
      Spacer(Modifier.height(12.dp))
      Text(it, color = Jn.Red, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
  }
}

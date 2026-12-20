@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.pcremote.app.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.app.data.FolderDownload
import com.pcremote.app.data.TransferState
import com.pcremote.app.data.Transfers
import com.pcremote.app.net.RemoteEntry
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.neuRaised
import com.pcremote.app.ui.screens.files.FileKind
import com.pcremote.app.ui.screens.files.FileKinds
import com.pcremote.app.ui.screens.files.FileViewerDialog
import com.pcremote.app.ui.screens.files.ThumbLoader
import com.pcremote.app.ui.screens.files.rememberThumb
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The PC's folders. Tap a folder to open it, tap a file to view / play it straight from the PC
 * (nothing saved), long-press anything for Download (whole folders too) and Open.
 */
@Composable
fun FileBrowserScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var stack by rememberSaveable { mutableStateOf(listOf("")) }
  val currentPath = stack.last()
  val isStart = currentPath.isEmpty()

  var entries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
  var loading by remember { mutableStateOf(true) }
  var browsingOff by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf(false) }
  var retryKey by remember { mutableIntStateOf(0) }
  var viewing by remember { mutableStateOf<RemoteEntry?>(null) }
  var menuFor by remember { mutableStateOf<RemoteEntry?>(null) }
  val browserPrefs = remember { context.getSharedPreferences("file_browser", Context.MODE_PRIVATE) }
  var gridView by remember { mutableStateOf(browserPrefs.getBoolean("grid_view", false)) }

  val transferState by Transfers.state.collectAsState()
  val folderState by Transfers.folder.collectAsState()

  // One thumbnail stream for the whole browsing session; everything is released on leaving.
  val thumbs = remember { ThumbLoader(context) }
  DisposableEffect(Unit) {
    onDispose {
      thumbs.close()
      Transfers.browserClosed()
    }
  }
  LaunchedEffect(Unit) { withContext(Dispatchers.IO) { FileKinds.sweepCache(context) } }
  val thumbPx = with(LocalDensity.current) { 48.dp.roundToPx() }.coerceIn(96, 256)
  val gridThumbPx = with(LocalDensity.current) { 140.dp.roundToPx() }.coerceIn(160, 256)

  fun goBack() {
    if (stack.size > 1) stack = stack.dropLast(1) else onBack()
  }

  BackHandler(onBack = ::goBack)

  LaunchedEffect(currentPath, retryKey) {
    loading = true
    browsingOff = false
    error = false
    try {
      entries = withContext(Dispatchers.IO) { Streams.list(context, currentPath) }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Streams.BrowsingOff) {
      browsingOff = true
      entries = emptyList()
    } catch (_: Exception) {
      error = true
      entries = emptyList()
    } finally {
      loading = false
    }
  }

  LaunchedEffect(transferState) {
    if (transferState is TransferState.Done) {
      delay(3000)
      Transfers.clear()
    }
  }

  val folderTitle = remember(currentPath) {
    if (currentPath.isEmpty()) {
      "PC files"
    } else {
      currentPath.trimEnd('\\', '/')
        .substringAfterLast('\\')
        .substringAfterLast('/')
        .ifEmpty { currentPath }
    }
  }

  fun open(entry: RemoteEntry) {
    if (entry.dir) stack = stack + entry.path else viewing = entry
  }

  Box(
    Modifier
      .fillMaxSize()
      .background(Jn.Black),
  ) {
    Column(Modifier.fillMaxSize()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(top = 8.dp, end = Ui.ScreenPadding),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = ::goBack) {
          Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Jn.White)
        }
        Column(Modifier.weight(1f)) {
          Text(
            text = folderTitle,
            style = MaterialTheme.typography.titleMedium,
            color = Jn.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (!isStart) {
            Text(
              text = currentPath,
              style = MaterialTheme.typography.labelSmall,
              color = Jn.Muted,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        IconButton(onClick = {
          gridView = !gridView
          browserPrefs.edit().putBoolean("grid_view", gridView).apply()
        }) {
          Icon(
            imageVector = if (gridView) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
            contentDescription = if (gridView) "List view" else "Grid view",
            tint = Jn.White,
          )
        }
      }

      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth(),
      ) {
        when {
          loading -> {
            CircularProgressIndicator(
              modifier = Modifier
                .size(28.dp)
                .align(Alignment.Center),
              color = Jn.Red,
              strokeWidth = 2.5.dp,
            )
          }
          browsingOff -> {
            Text(
              text = "File browsing is turned off on the PC. Turn it on in the PC Remote tray menu.",
              style = MaterialTheme.typography.bodyMedium,
              color = Jn.Muted,
              modifier = Modifier
                .align(Alignment.Center)
                .padding(Ui.ScreenPadding),
            )
          }
          error -> {
            Column(
              modifier = Modifier
                .align(Alignment.Center)
                .padding(Ui.ScreenPadding),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Text(text = "Can't open this folder", style = MaterialTheme.typography.bodyMedium, color = Jn.Muted)
              Spacer(Modifier.height(8.dp))
              TextButton(onClick = { retryKey++ }) { Text("Retry", color = Jn.Red) }
            }
          }
          entries.isEmpty() -> {
            Text(
              text = "Empty folder",
              style = MaterialTheme.typography.bodyMedium,
              color = Jn.Muted,
              modifier = Modifier.align(Alignment.Center),
            )
          }
          else -> {
            val contentPad = PaddingValues(
              start = Ui.ScreenPadding,
              top = Ui.ScreenPadding,
              end = Ui.ScreenPadding,
              bottom = 160.dp,
            )
            if (gridView) {
              LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPad,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                items(entries, key = { "${it.dir}:${it.path}:${it.name}" }) { entry ->
                  EntryGridCard(
                    entry = entry,
                    isStart = isStart,
                    thumbs = thumbs,
                    thumbPx = gridThumbPx,
                    onClick = { open(entry) },
                    onLongClick = { menuFor = entry },
                  )
                }
              }
            } else {
              LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPad,
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                items(entries, key = { "${it.dir}:${it.path}:${it.name}" }) { entry ->
                  EntryRow(
                    entry = entry,
                    isStart = isStart,
                    thumbs = thumbs,
                    thumbPx = thumbPx,
                    onClick = { open(entry) },
                    onLongClick = { menuFor = entry },
                  )
                }
              }
            }
          }
        }
      }
    }

    Column(
      Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .padding(Ui.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      folderState?.let { FolderCard(it) }
      // The folder card already says how a folder download ended.
      val sameAsFolder = folderState?.message?.let { m ->
        (transferState as? TransferState.Done)?.message == m || (transferState as? TransferState.Failed)?.message == m
      } == true
      val showSingle = folderState?.active != true && !sameAsFolder && (
        transferState is TransferState.Receiving ||
          transferState is TransferState.Done ||
          transferState is TransferState.Failed
        )
      if (showSingle) TransferOverlay(state = transferState, modifier = Modifier.fillMaxWidth())
    }
  }

  viewing?.let { file ->
    FileViewerDialog(start = file, siblings = entries, onClose = { viewing = null })
  }

  menuFor?.let { entry ->
    EntryMenu(
      entry = entry,
      onDismiss = { menuFor = null },
      onOpen = {
        menuFor = null
        open(entry)
      },
      onDownload = {
        menuFor = null
        if (entry.dir) Transfers.downloadPcFolder(context, entry) else Transfers.downloadPcFileInBackground(context, entry)
      },
      onOpenInExplorer = {
        menuFor = null
        scope.launch {
          val msg = try {
            withContext(Dispatchers.IO) { Streams.openInExplorer(context, entry.path) }
            "Opened in Explorer"
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            when (e) {
              is Streams.BrowsingOff -> "File browsing is turned off on the PC"
              is Streams.CantOpen -> "Can't open that path on the PC"
              is java.io.EOFException -> "Update PC Remote on the PC to open in Explorer"
              else -> "Couldn't reach the PC"
            }
          }
          Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
      },
    )
  }

  folderState?.takeIf { it.phase == FolderDownload.Phase.CONFIRM }?.let { f ->
    FolderConfirmDialog(f)
  }
}

@Composable
private fun EntryRow(
  entry: RemoteEntry,
  isStart: Boolean,
  thumbs: ThumbLoader,
  thumbPx: Int,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
) {
  val shape = RoundedCornerShape(Ui.KeyRadius)
  val haptic = LocalHapticFeedback.current

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .neuRaised(Ui.KeyRadius, elevation = 4.dp)
      .clip(shape)
      .combinedClickable(
        onClick = onClick,
        onLongClick = {
          haptic.performHapticFeedback(HapticFeedbackType.LongPress)
          onLongClick()
        },
        onLongClickLabel = "Download or open",
      )
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
      val thumb = if (entry.dir || isStart) null else rememberThumb(thumbs, entry, thumbPx)
      if (thumb != null) {
        Image(
          bitmap = thumb,
          contentDescription = null,
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(8.dp)),
        )
      } else {
        Icon(FileKinds.icon(entry, isStart), contentDescription = null, tint = Jn.White, modifier = Modifier.size(22.dp))
      }
    }
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
      Text(
        text = entry.name,
        style = MaterialTheme.typography.bodyLarge,
        color = Jn.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (!entry.dir) {
        Text(
          text = buildFileMeta(entry.size, entry.modified),
          style = MaterialTheme.typography.labelSmall,
          color = Jn.Muted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun EntryGridCard(
  entry: RemoteEntry,
  isStart: Boolean,
  thumbs: ThumbLoader,
  thumbPx: Int,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
) {
  val shape = RoundedCornerShape(Ui.KeyRadius)
  val haptic = LocalHapticFeedback.current

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .neuRaised(Ui.KeyRadius, elevation = 4.dp)
      .clip(shape)
      .combinedClickable(
        onClick = onClick,
        onLongClick = {
          haptic.performHapticFeedback(HapticFeedbackType.LongPress)
          onLongClick()
        },
        onLongClickLabel = "Download or open",
      )
      .padding(10.dp),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(104.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(Jn.Black),
      contentAlignment = Alignment.Center,
    ) {
      val thumb = if (entry.dir || isStart) null else rememberThumb(thumbs, entry, thumbPx)
      if (thumb != null) {
        Image(
          bitmap = thumb,
          contentDescription = null,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        Icon(FileKinds.icon(entry, isStart), contentDescription = null, tint = Jn.White, modifier = Modifier.size(32.dp))
      }
    }
    Spacer(Modifier.height(8.dp))
    Text(
      text = entry.name,
      style = MaterialTheme.typography.bodyMedium,
      color = Jn.White,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
    if (!entry.dir) {
      Spacer(Modifier.height(2.dp))
      Text(
        text = buildFileMeta(entry.size, entry.modified),
        style = MaterialTheme.typography.labelSmall,
        color = Jn.Muted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

/** Long-press sheet: Open (files), Open in Explorer, and Download (files and whole folders). */
@Composable
private fun EntryMenu(
  entry: RemoteEntry,
  onDismiss: () -> Unit,
  onOpen: () -> Unit,
  onDownload: () -> Unit,
  onOpenInExplorer: () -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Jn.Card, contentColor = Jn.White) {
    Column(
      Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(bottom = 12.dp),
    ) {
      Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(FileKinds.icon(entry, false), null, tint = Jn.White, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
          Text(entry.name, style = MaterialTheme.typography.titleMedium, color = Jn.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
          Text(
            if (entry.dir) entry.path else buildFileMeta(entry.size, entry.modified),
            style = MaterialTheme.typography.labelSmall,
            color = Jn.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      Spacer(Modifier.height(12.dp))
      if (!entry.dir) {
        val what = when (FileKinds.kindOf(entry)) {
          FileKind.VIDEO, FileKind.AUDIO -> "Play"
          FileKind.OTHER -> "Open"
          else -> "View"
        }
        MenuItem(Icons.AutoMirrored.Filled.OpenInNew, what, "Straight from the PC, nothing saved", onOpen)
      }
      MenuItem(
        Icons.Filled.Download,
        if (entry.dir) "Download folder" else "Download",
        if (entry.dir) "Everything inside, to Downloads/PC Remote/${entry.name}" else "To Downloads/PC Remote",
        onDownload,
      )
      MenuItem(
        Icons.Filled.FolderOpen,
        "Open in Explorer",
        if (entry.dir) "Open this folder on the PC" else "Select this file in Explorer on the PC",
        onOpenInExplorer,
      )
    }
  }
}

@Composable
private fun MenuItem(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
  Row(
    Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .padding(horizontal = 24.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = Jn.Red, modifier = Modifier.size(22.dp))
    Spacer(Modifier.width(16.dp))
    Column {
      Text(title, style = MaterialTheme.typography.bodyLarge, color = Jn.White)
      Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

/** Folder download progress / result card (bottom of the browser). */
@Composable
private fun FolderCard(f: FolderDownload) {
  val shape = RoundedCornerShape(Ui.KeyRadius)
  var showSkipped by remember(f.name) { mutableStateOf(false) }
  Column(
    Modifier
      .fillMaxWidth()
      .clip(shape)
      .background(Jn.Card)
      .border(1.dp, Jn.Border, shape)
      .padding(horizontal = 14.dp, vertical = 10.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(f.name, style = MaterialTheme.typography.bodyMedium, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val line = when (f.phase) {
          FolderDownload.Phase.SCANNING -> "Counting: ${f.filesTotal} files, ${FileKinds.formatSize(f.bytesTotal)}"
          FolderDownload.Phase.CONFIRM -> "${f.filesTotal} files, ${FileKinds.formatSize(f.bytesTotal)}"
          FolderDownload.Phase.DOWNLOADING ->
            "${f.filesDone} of ${f.filesTotal} files · ${FileKinds.formatSize(f.bytesDone)} of ${FileKinds.formatSize(f.bytesTotal)}"
          else -> f.message
        }
        Text(
          line,
          style = MaterialTheme.typography.labelSmall,
          color = if (f.phase == FolderDownload.Phase.FAILED) Jn.Red else Jn.Muted,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (f.active) {
        TextButton(onClick = { Transfers.cancelFolder() }) { Text("Cancel", color = Jn.Red) }
      } else {
        TextButton(onClick = { Transfers.dismissFolder() }) { Text("Close", color = Jn.Muted) }
      }
    }
    when (f.phase) {
      FolderDownload.Phase.SCANNING -> {
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Jn.Red, trackColor = Jn.Border)
      }
      FolderDownload.Phase.DOWNLOADING -> {
        Spacer(Modifier.height(6.dp))
        val p = if (f.bytesTotal > 0) f.bytesDone.toFloat() / f.bytesTotal else f.filesDone.toFloat() / f.filesTotal.coerceAtLeast(1)
        LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Jn.Red, trackColor = Jn.Border)
        if (f.current.isNotEmpty()) {
          Text(f.current, style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
      }
      else -> {}
    }
    if (f.skipped.isNotEmpty() && !f.active) {
      TextButton(onClick = { showSkipped = !showSkipped }, contentPadding = PaddingValues(0.dp)) {
        Text(if (showSkipped) "Hide skipped" else "Show ${f.skipped.size} skipped", color = Jn.Red)
      }
      if (showSkipped) {
        Column(
          Modifier
            .heightIn(max = 200.dp)
            .verticalScroll(rememberScrollState()),
        ) {
          f.skipped.take(500).forEach {
            Text(it, style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
          }
          if (f.skipped.size > 500) Text("and ${f.skipped.size - 500} more", style = MaterialTheme.typography.labelSmall, color = Jn.Muted)
        }
      }
    }
  }
}

@Composable
private fun FolderConfirmDialog(f: FolderDownload) {
  val space = f.enoughSpace
  AlertDialog(
    onDismissRequest = { Transfers.confirmFolder(false) },
    containerColor = Jn.Dialog,
    titleContentColor = Jn.White,
    textContentColor = Jn.Muted,
    title = { Text(if (space) "Download all of it?" else "Not enough space") },
    text = {
      Text(
        buildString {
          append("${f.name} has ${f.filesTotal} files, ${FileKinds.formatSize(f.bytesTotal)}.")
          if (f.freeBytes >= 0) append(" The phone has ${FileKinds.formatSize(f.freeBytes)} free.")
          if (f.skipped.isNotEmpty()) append(" ${f.skipped.size} items can't be read and will be skipped.")
          if (!space) append(" Free some space or download a smaller folder.")
        },
      )
    },
    confirmButton = {
      if (space) TextButton(onClick = { Transfers.confirmFolder(true) }) { Text("Download", color = Jn.Red) }
    },
    dismissButton = {
      TextButton(onClick = { Transfers.confirmFolder(false) }) { Text("Cancel", color = Jn.Muted) }
    },
  )
}

@Composable
private fun TransferOverlay(
  state: TransferState,
  modifier: Modifier = Modifier,
) {
  val shape = RoundedCornerShape(Ui.KeyRadius)
  Column(
    modifier = modifier
      .clip(shape)
      .background(Jn.Card)
      .border(1.dp, Jn.Border, shape)
      .padding(horizontal = 14.dp, vertical = 10.dp),
  ) {
    when (state) {
      is TransferState.Receiving -> {
        Text(
          text = state.name,
          style = MaterialTheme.typography.bodySmall,
          color = Jn.White,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
          progress = { state.progress },
          modifier = Modifier.fillMaxWidth(),
          color = Jn.Red,
          trackColor = Jn.Border,
        )
      }
      is TransferState.Done -> {
        Text(text = state.message, style = MaterialTheme.typography.bodySmall, color = Jn.White)
      }
      is TransferState.Failed -> {
        Text(text = state.message, style = MaterialTheme.typography.bodySmall, color = Jn.Red)
      }
      else -> {}
    }
  }
}

private fun buildFileMeta(size: Long, modifiedSec: Long): String {
  val sizeText = FileKinds.formatSize(size)
  if (modifiedSec <= 0L) return sizeText
  val dateText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(modifiedSec * 1000L))
  return "$sizeText · $dateText"
}

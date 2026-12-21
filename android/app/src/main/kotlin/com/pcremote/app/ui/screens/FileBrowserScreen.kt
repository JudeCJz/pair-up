@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.pcremote.app.ui.screens

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import com.pcremote.app.ui.neuPressed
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
fun FileBrowserScreen(onBack: () -> Unit, isActive: Boolean = true) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var stack by rememberSaveable { mutableStateOf(listOf("")) }
  val currentPath = stack.last()
  val isStart = currentPath.isEmpty()

  var entries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
  val cachedEntries = remember { HashMap<String, List<RemoteEntry>>() }
  val scrollPositions = remember { HashMap<String, Pair<Int, Int>>() }
  var loading by remember { mutableStateOf(true) }
  var browsingOff by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf(false) }
  var retryKey by remember { mutableIntStateOf(0) }
  fun reloadCurrent() {
    cachedEntries.remove(currentPath)
    retryKey++
  }
  var viewing by remember { mutableStateOf<RemoteEntry?>(null) }
  var menuFor by remember { mutableStateOf<RemoteEntry?>(null) }
  var renameFor by remember { mutableStateOf<RemoteEntry?>(null) }
  var deleteFor by remember { mutableStateOf<RemoteEntry?>(null) }
  var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
  var confirmDeleteSelected by remember { mutableStateOf(false) }
  val selecting = selected.isNotEmpty()
  fun toggle(e: RemoteEntry) {
    val k = e.path
    selected = if (k in selected) selected - k else selected + k
  }
  var uploadTarget by remember { mutableStateOf<String?>(null) }
  val browserPrefs = remember { context.getSharedPreferences("file_browser", Context.MODE_PRIVATE) }
  var gridView by remember { mutableStateOf(browserPrefs.getBoolean("grid_view", false)) }
  val pickUpload = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
    val target = uploadTarget
    uploadTarget = null
    if (uris.isNotEmpty() && target != null) {
      scope.launch {
        if (Transfers.send(context, uris, destDir = target) && target == currentPath) {
          reloadCurrent()
        }
      }
    }
  }
  fun sendToFolder(dirPath: String) {
    uploadTarget = dirPath
    pickUpload.launch(arrayOf("*/*"))
  }
  fun copyPath(path: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("PC path", path))
    Toast.makeText(context, "Copied path", Toast.LENGTH_SHORT).show()
  }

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

  BackHandler(enabled = isActive, onBack = ::goBack)
  BackHandler(enabled = selecting) { selected = emptySet() }

  LaunchedEffect(currentPath) {
    selected = emptySet()
  }

  LaunchedEffect(currentPath, retryKey) {
    val cached = cachedEntries[currentPath]
    if (cached != null) {
      entries = cached
      loading = false
      browsingOff = false
      error = false
      return@LaunchedEffect
    }
    loading = true
    browsingOff = false
    error = false
    try {
      val list = withContext(Dispatchers.IO) { Streams.list(context, currentPath) }
      cachedEntries[currentPath] = list
      entries = list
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

  fun openOnPc(entry: RemoteEntry) {
    scope.launch {
      val msg = try {
        withContext(Dispatchers.IO) {
          if (entry.dir) Streams.openInExplorer(context, entry.path) else Streams.launchOnPc(context, entry.path)
        }
        if (entry.dir) "Opened in Explorer" else "Opened on PC"
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        when (e) {
          is Streams.BrowsingOff -> "File browsing is turned off on the PC"
          is Streams.CantOpen -> if (entry.dir) "Can't open that path on the PC" else "Can't open that file on the PC"
          is java.io.EOFException -> if (entry.dir) "Update PC Remote on the PC to open in Explorer" else "Update PC Remote on the PC to run files"
          else -> "Couldn't reach the PC"
        }
      }
      Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }
  }

  LaunchedEffect(entries) {
    if (selected.isNotEmpty()) {
      val valid = entries.mapTo(HashSet()) { it.path }
      selected = selected.filterTo(HashSet()) { it in valid }
    }
  }

  DisposableEffect(isActive, folderTitle, currentPath, isStart, gridView, selecting) {
    if (isActive) {
      if (selecting) {
        MoreNav.subTitle = "${selected.size} selected"
        MoreNav.subBack = { selected = emptySet() }
        MoreNav.subAction = {
          IconButton(onClick = {
            selected = if (selected.size == entries.size) emptySet() else entries.mapTo(HashSet()) { it.path }
          }) {
            Icon(Icons.Filled.SelectAll, contentDescription = "Select all", tint = Jn.White)
          }
          IconButton(onClick = {
            val targets = entries.filter { it.path in selected }
            if (targets.isNotEmpty()) {
              selected = emptySet()
              targets.forEach { entry ->
                if (entry.dir) Transfers.downloadPcFolder(context, entry) else Transfers.downloadPcFileInBackground(context, entry)
              }
            }
          }) {
            Icon(Icons.Filled.Download, contentDescription = "Download selected", tint = Jn.White)
          }
          if (selected.size == 1) {
            IconButton(onClick = {
              entries.firstOrNull { it.path in selected }?.let { renameFor = it }
            }) {
              Icon(Icons.Filled.Edit, contentDescription = "Rename", tint = Jn.White)
            }
            IconButton(onClick = {
              entries.firstOrNull { it.path in selected }?.let { copyPath(it.path) }
            }) {
              Icon(Icons.Filled.ContentCopy, contentDescription = "Copy path", tint = Jn.White)
            }
            IconButton(onClick = {
              entries.firstOrNull { it.path in selected }?.let { openOnPc(it) }
            }) {
              Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open on PC", tint = Jn.White)
            }
          }
          IconButton(onClick = { confirmDeleteSelected = true }) {
            Icon(Icons.Filled.Delete, contentDescription = "Delete selected", tint = Jn.Red)
          }
        }
      } else {
        MoreNav.subTitle = folderTitle
        MoreNav.subBack = if (isStart) null else ::goBack
        MoreNav.subAction = {
          if (!isStart) {
            IconButton(onClick = { copyPath(currentPath) }) {
              Icon(Icons.Filled.ContentCopy, contentDescription = "Copy folder path", tint = Jn.White)
            }
            IconButton(onClick = { sendToFolder(currentPath) }) {
              Icon(Icons.Filled.UploadFile, contentDescription = "Send file here", tint = Jn.White)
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
  LaunchedEffect(selected.size, selecting) {
    if (selecting) MoreNav.subTitle = "${selected.size} selected"
  }

  @Composable
  fun entryDropdown(entry: RemoteEntry) {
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
      onSendHere = if (entry.dir) ({
        menuFor = null
        sendToFolder(entry.path)
      }) else null,
      onRunOnPc = if (!entry.dir) ({
        menuFor = null
        scope.launch {
          val msg = try {
            withContext(Dispatchers.IO) { Streams.launchOnPc(context, entry.path) }
            "Opened on PC"
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            when (e) {
              is Streams.BrowsingOff -> "File browsing is turned off on the PC"
              is Streams.CantOpen -> "Can't open that file on the PC"
              is java.io.EOFException -> "Update PC Remote on the PC to run files"
              else -> "Couldn't reach the PC"
            }
          }
          Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
      }) else null,
      onCopyPath = {
        menuFor = null
        copyPath(entry.path)
      },
      onRename = if (!isStart) ({
        menuFor = null
        renameFor = entry
      }) else null,
      onDelete = if (!isStart) ({
        menuFor = null
        deleteFor = entry
      }) else null,
    )
  }

  Box(
    Modifier
      .fillMaxSize()
      .background(Jn.Black),
  ) {
    Column(Modifier.fillMaxSize()) {
      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .then(
            if (!isStart) Modifier.combinedClickable(
              onClick = {},
              onLongClick = { sendToFolder(currentPath) },
              onLongClickLabel = "Send file here",
            ) else Modifier,
          ),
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
              TextButton(onClick = { reloadCurrent() }) { Text("Retry", color = Jn.Red) }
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
            val savedScroll = scrollPositions[currentPath] ?: (0 to 0)
            if (gridView) {
              val gridState = key(currentPath) {
                rememberLazyGridState(savedScroll.first, savedScroll.second)
              }
              LaunchedEffect(currentPath, gridState) {
                snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
                  .collect { scrollPositions[currentPath] = it }
              }
              LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPad,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                items(entries, key = { "${it.dir}:${it.path}:${it.name}" }) { entry ->
                  val isSel = !isStart && entry.path in selected
                  Box {
                    EntryGridCard(
                      entry = entry,
                      isStart = isStart,
                      selected = isSel,
                      thumbs = thumbs,
                      thumbPx = gridThumbPx,
                      onClick = { if (selecting && !isStart) toggle(entry) else open(entry) },
                      onLongClick = { if (!isStart) toggle(entry) else menuFor = entry },
                    )
                    if (menuFor == entry) entryDropdown(entry)
                  }
                }
              }
            } else {
              val listState = key(currentPath) {
                rememberLazyListState(savedScroll.first, savedScroll.second)
              }
              LaunchedEffect(currentPath, listState) {
                snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                  .collect { scrollPositions[currentPath] = it }
              }
              LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPad,
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                items(entries, key = { "${it.dir}:${it.path}:${it.name}" }) { entry ->
                  val isSel = !isStart && entry.path in selected
                  Box {
                    EntryRow(
                      entry = entry,
                      isStart = isStart,
                      selected = isSel,
                      thumbs = thumbs,
                      thumbPx = thumbPx,
                      onClick = { if (selecting && !isStart) toggle(entry) else open(entry) },
                      onLongClick = { if (!isStart) toggle(entry) else menuFor = entry },
                    )
                    if (menuFor == entry) entryDropdown(entry)
                  }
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
    }
  }

  viewing?.let { file ->
    FileViewerDialog(start = file, siblings = entries, onClose = { viewing = null })
  }

  renameFor?.let { entry ->
    var newName by remember(entry.path) { mutableStateOf(entry.name) }
    AlertDialog(
      onDismissRequest = { renameFor = null },
      title = { Text("Rename") },
      text = {
        OutlinedTextField(
          value = newName,
          onValueChange = { newName = it.take(180) },
          label = { Text("New name") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
      },
      confirmButton = {
        Button(
          enabled = newName.isNotBlank() && newName.trim() != entry.name,
          onClick = {
            val targetName = newName.trim()
            renameFor = null
            scope.launch {
              val msg = try {
                withContext(Dispatchers.IO) { Streams.renamePcEntry(context, entry.path, targetName) }
                reloadCurrent()
                "Renamed"
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                when (e) {
                  is Streams.BrowsingOff -> "File browsing is turned off on the PC"
                  is Streams.CantOpen -> "Can't rename (name may already exist)"
                  else -> "Couldn't reach the PC"
                }
              }
              Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
          },
        ) { Text("Rename") }
      },
      dismissButton = { TextButton(onClick = { renameFor = null }) { Text("Cancel") } },
    )
  }

  deleteFor?.let { entry ->
    AlertDialog(
      onDismissRequest = { deleteFor = null },
      title = { Text("Delete ${if (entry.dir) "folder" else "file"}?") },
      text = { Text("${entry.name} will be permanently deleted on the PC.") },
      confirmButton = {
        Button(
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
          onClick = {
            deleteFor = null
            scope.launch {
              val msg = try {
                withContext(Dispatchers.IO) { Streams.deletePcEntry(context, entry.path) }
                reloadCurrent()
                "Deleted"
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                when (e) {
                  is Streams.BrowsingOff -> "File browsing is turned off on the PC"
                  is Streams.CantOpen -> "Can't delete on the PC"
                  else -> "Couldn't reach the PC"
                }
              }
              Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
          },
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { deleteFor = null }) { Text("Cancel") } },
    )
  }

  if (confirmDeleteSelected) {
    val count = selected.size
    AlertDialog(
      onDismissRequest = { confirmDeleteSelected = false },
      title = { Text("Delete $count ${if (count == 1) "item" else "items"}?") },
      text = { Text("Selected items will be permanently deleted on the PC.") },
      confirmButton = {
        Button(
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
          onClick = {
            confirmDeleteSelected = false
            val targets = entries.filter { it.path in selected }
            scope.launch {
              var deleted = 0
              var lastErr: Exception? = null
              withContext(Dispatchers.IO) {
                for (t in targets) {
                  try {
                    Streams.deletePcEntry(context, t.path)
                    deleted++
                  } catch (e: CancellationException) {
                    throw e
                  } catch (e: Exception) {
                    lastErr = e
                  }
                }
              }
              selected = emptySet()
              if (deleted > 0) reloadCurrent()
              val msg = if (deleted == targets.size) {
                if (deleted == 1) "Deleted" else "Deleted $deleted items"
              } else when (lastErr) {
                is Streams.BrowsingOff -> "File browsing is turned off on the PC"
                is Streams.CantOpen -> "Can't delete on the PC ($deleted/${targets.size} deleted)"
                else -> "Couldn't reach the PC ($deleted/${targets.size} deleted)"
              }
              Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
          },
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { confirmDeleteSelected = false }) { Text("Cancel") } },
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
  selected: Boolean = false,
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
      .then(if (selected) Modifier.neuPressed(Ui.KeyRadius) else Modifier.neuRaised(Ui.KeyRadius, elevation = 4.dp))
      .then(if (selected) Modifier.border(1.5.dp, Jn.Red, shape) else Modifier)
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
      if (isStart && entry.dir && entry.size > 0L) {
        Spacer(Modifier.height(4.dp))
        DriveUsageBar(total = entry.size, free = entry.modified)
      } else if (!entry.dir) {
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
  selected: Boolean = false,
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
      .then(if (selected) Modifier.neuPressed(Ui.KeyRadius) else Modifier.neuRaised(Ui.KeyRadius, elevation = 4.dp))
      .then(if (selected) Modifier.border(1.5.dp, Jn.Red, shape) else Modifier)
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
    if (isStart && entry.dir && entry.size > 0L) {
      Spacer(Modifier.height(4.dp))
      DriveUsageBar(total = entry.size, free = entry.modified, compact = true)
    } else if (!entry.dir) {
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

@Composable
private fun DriveUsageBar(total: Long, free: Long, compact: Boolean = false) {
  val safeFree = free.coerceIn(0L, total)
  val used = total - safeFree
  val frac = (used.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
  val pct = kotlin.math.round(frac * 100f).toInt()
  val barColor = if (pct >= 90) Jn.Red else MaterialTheme.colorScheme.primary
  Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
    LinearProgressIndicator(
      progress = { frac },
      modifier = Modifier
        .fillMaxWidth()
        .height(6.dp)
        .clip(RoundedCornerShape(3.dp)),
      color = barColor,
      trackColor = Jn.Border,
    )
    Text(
      text = "${FileKinds.formatSize(used)} / ${FileKinds.formatSize(total)}",
      style = MaterialTheme.typography.labelSmall,
      color = Jn.Muted,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private data class SheetAction(val icon: ImageVector, val label: String, val danger: Boolean = false, val onClick: () -> Unit)

/** Compact 2-column Neumorphic long-press sheet. */
@Composable
private fun EntryMenu(
  entry: RemoteEntry,
  onDismiss: () -> Unit,
  onOpen: () -> Unit,
  onDownload: () -> Unit,
  onOpenInExplorer: () -> Unit,
  onSendHere: (() -> Unit)? = null,
  onRunOnPc: (() -> Unit)? = null,
  onCopyPath: () -> Unit,
  onRename: (() -> Unit)? = null,
  onDelete: (() -> Unit)? = null,
) {
  val actions = buildList {
    if (!entry.dir) {
      val what = when (FileKinds.kindOf(entry)) {
        FileKind.VIDEO, FileKind.AUDIO -> "Play"
        FileKind.OTHER -> "Open"
        else -> "View"
      }
      add(SheetAction(Icons.AutoMirrored.Filled.OpenInNew, what, onClick = onOpen))
    }
    if (onRunOnPc != null) add(SheetAction(Icons.Filled.PlayArrow, "Run on PC", onClick = onRunOnPc))
    if (onSendHere != null) add(SheetAction(Icons.Filled.UploadFile, "Send here", onClick = onSendHere))
    add(SheetAction(Icons.Filled.Download, if (entry.dir) "Download dir" else "Download", onClick = onDownload))
    add(SheetAction(Icons.Filled.FolderOpen, "Explorer", onClick = onOpenInExplorer))
    add(SheetAction(Icons.Filled.ContentCopy, "Copy path", onClick = onCopyPath))
    if (onRename != null) add(SheetAction(Icons.Filled.Edit, "Rename", onClick = onRename))
    if (onDelete != null) add(SheetAction(Icons.Filled.Delete, "Delete", danger = true, onClick = onDelete))
  }

  DropdownMenu(expanded = true, onDismissRequest = onDismiss, containerColor = Jn.Card) {
    actions.forEach { act ->
      DropdownMenuItem(
        leadingIcon = { Icon(act.icon, null, tint = if (act.danger) Jn.Red else Jn.White, modifier = Modifier.size(18.dp)) },
        text = { Text(act.label, color = if (act.danger) Jn.Red else Jn.White) },
        onClick = act.onClick,
      )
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
      .neuRaised(Ui.KeyRadius, elevation = 5.dp)
      .clip(shape)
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
        if (f.phase == FolderDownload.Phase.DONE) {
          val context = LocalContext.current
          TextButton(onClick = { openPhoneDownloads(context) }) { Text("Open", color = Jn.Red) }
        }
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
internal fun TransferOverlay(
  state: TransferState,
  modifier: Modifier = Modifier,
  onOpenScreenshots: (() -> Unit)? = null,
) {
  val shape = RoundedCornerShape(Ui.KeyRadius)
  Column(
    modifier = modifier
      .neuRaised(Ui.KeyRadius, elevation = 5.dp)
      .clip(shape)
      .padding(horizontal = 14.dp, vertical = 10.dp),
  ) {
    when (state) {
      is TransferState.Sending -> {
        Text(
          text = "Sending ${state.name} (${state.index}/${state.count})",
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
        val context = LocalContext.current
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text(text = state.message, style = MaterialTheme.typography.bodySmall, color = Jn.White, modifier = Modifier.weight(1f))
          TextButton(onClick = {
            if (state.message.contains("screenshot", ignoreCase = true) || state.message.contains("Pictures", ignoreCase = true)) {
              if (onOpenScreenshots != null) {
                Transfers.clear()
                onOpenScreenshots()
              } else {
                runCatching {
                  context.startActivity(
                    Intent(Intent.ACTION_VIEW, android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                  )
                }
              }
            } else {
              openPhoneDownloads(context)
            }
          }) { Text("Open", color = Jn.Red) }
        }
      }
      is TransferState.Failed -> {
        Text(text = state.message, style = MaterialTheme.typography.bodySmall, color = Jn.Red)
      }
      else -> {}
    }
  }
}

private fun openPhoneDownloads(context: Context) {
  runCatching {
    context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }.onFailure {
    Toast.makeText(context, "Saved in Downloads/PC Remote", Toast.LENGTH_SHORT).show()
  }
}

private fun buildFileMeta(size: Long, modifiedSec: Long): String {
  val sizeText = FileKinds.formatSize(size)
  if (modifiedSec <= 0L) return sizeText
  val dateText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(modifiedSec * 1000L))
  return "$sizeText · $dateText"
}

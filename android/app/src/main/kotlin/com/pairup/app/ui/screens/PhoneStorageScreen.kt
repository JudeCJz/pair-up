package com.pairup.app.ui.screens

import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pairup.app.data.Gallery
import com.pairup.app.data.PhoneEntry
import com.pairup.app.data.PhoneRoot
import com.pairup.app.data.PhoneStorage
import com.pairup.app.data.Transfers
import com.pairup.app.projector.PhotoProjector
import com.pairup.app.ui.Jn
import com.pairup.app.ui.NeuCard
import com.pairup.app.ui.Note
import com.pairup.app.ui.Ui
import com.pairup.app.ui.neuPressed
import com.pairup.app.ui.neuRaised
import com.pairup.app.ui.screens.files.FileCell
import com.pairup.app.ui.screens.files.FileCellView
import com.pairup.app.ui.screens.files.FileCollection
import com.pairup.app.ui.screens.files.FileKinds
import com.pairup.app.ui.screens.files.GridToggle
import com.pairup.app.ui.screens.files.fileMeta
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** File browser for Pair Up's saved folders on the phone (Downloads/Pair Up & Pictures/Pair Up). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhoneStorageScreen(onBack: () -> Unit, embedded: Boolean = false) {
  val pageBar = com.pairup.app.ui.LocalPageBar.current
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var activeRoot by rememberSaveable { mutableStateOf<PhoneRoot?>(null) }
  LaunchedEffect(MoreNav.openPhonePictures) {
    if (MoreNav.openPhonePictures) {
      MoreNav.openPhonePictures = false
      activeRoot = PhoneRoot.PICTURES
    }
  }
  var reloadKey by remember { mutableIntStateOf(0) }
  var loading by remember { mutableStateOf(false) }
  var entries by remember { mutableStateOf<List<PhoneEntry>>(emptyList()) }
  var counts by remember { mutableStateOf<Map<PhoneRoot, Pair<Int, Long>>>(emptyMap()) }
  var menuTarget by remember { mutableStateOf<PhoneEntry?>(null) }
  var viewerIdx by remember { mutableStateOf<Int?>(null) }
  var renameTarget by remember { mutableStateOf<PhoneEntry?>(null) }
  var renameText by remember { mutableStateOf("") }
  var deleteTarget by remember { mutableStateOf<PhoneEntry?>(null) }
  var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
  var confirmDeleteSelected by remember { mutableStateOf(false) }
  val selecting = selected.isNotEmpty()

  val imageEntries = remember(entries) { entries.filter { it.mime.startsWith("image/") } }

  fun toggle(e: PhoneEntry) {
    val k = e.uri.toString()
    selected = if (k in selected) selected - k else selected + k
  }

  BackHandler(enabled = selecting || activeRoot != null || (!embedded && !pageBar.isTab)) {
    when {
      selecting -> selected = emptySet()
      activeRoot != null -> activeRoot = null
      else -> onBack()
    }
  }

  LaunchedEffect(activeRoot, reloadKey) {
    loading = true
    if (activeRoot == null) {
      selected = emptySet()
      counts = withContext(Dispatchers.IO) {
        PhoneRoot.entries.associateWith { r ->
          val list = PhoneStorage.list(context, r)
          list.size to list.sumOf { it.sizeBytes }
        }
      }
    } else {
      entries = withContext(Dispatchers.IO) { PhoneStorage.list(context, activeRoot!!) }
      val valid = entries.mapTo(HashSet()) { it.uri.toString() }
      selected = selected.filterTo(HashSet()) { it in valid }
    }
    loading = false
  }

  fun openEntry(e: PhoneEntry) {
    if (e.mime.startsWith("image/")) {
      val idx = imageEntries.indexOfFirst { it.uri == e.uri }
      if (idx >= 0) {
        viewerIdx = idx
        return
      }
    }
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(e.uri, e.mime)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, e.name)) }
      .onFailure { Toast.makeText(context, "No app to open ${e.name}", Toast.LENGTH_SHORT).show() }
  }

  @Composable
  fun selectionActions() {
    IconButton(onClick = {
      selected = if (selected.size == entries.size) emptySet() else entries.mapTo(HashSet()) { it.uri.toString() }
    }) {
      Icon(Icons.Filled.SelectAll, "Select all", tint = Jn.White)
    }
    IconButton(onClick = {
      val uris = entries.filter { it.uri.toString() in selected }.map { it.uri }
      if (uris.isNotEmpty()) {
        selected = emptySet()
        Transfers.send(context, uris)
      }
    }) {
      Icon(Icons.Filled.UploadFile, "Send to PC", tint = Jn.White)
    }
    IconButton(onClick = {
      val sel = entries.filter { it.uri.toString() in selected }
      val uris = ArrayList(sel.map { it.uri })
      if (uris.isNotEmpty()) {
        val intent = if (uris.size == 1) {
          Intent(Intent.ACTION_SEND).apply {
            type = sel.first().mime
            putExtra(Intent.EXTRA_STREAM, uris.first())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        } else {
          Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Share files")) }
      }
    }) {
      Icon(Icons.Filled.Share, "Share selected", tint = Jn.White)
    }
    if (selected.size == 1) {
      IconButton(onClick = {
        entries.firstOrNull { it.uri.toString() in selected }?.let { target ->
          renameText = target.name
          renameTarget = target
        }
      }) {
        Icon(Icons.Filled.Edit, "Rename", tint = Jn.White)
      }
    }
    IconButton(onClick = { confirmDeleteSelected = true }) {
      Icon(Icons.Filled.Delete, "Delete selected", tint = Jn.Red)
    }
  }

  if (!embedded) androidx.compose.runtime.DisposableEffect(activeRoot, selecting) {
    if (selecting) {
      pageBar.title = "${selected.size} selected"
      pageBar.back = { selected = emptySet() }
      pageBar.action = { selectionActions() }
    } else {
      pageBar.title = activeRoot?.title ?: "Phone storage"
      pageBar.back = if (activeRoot != null) ({ activeRoot = null }) else pageBar.leave(onBack)
      pageBar.action = {
        IconButton(onClick = { reloadKey++ }) {
          Icon(Icons.Filled.Refresh, "Refresh", tint = Jn.White)
        }
        GridToggle()
      }
    }
    onDispose {
      pageBar.clear()
    }
  }
  LaunchedEffect(selected.size, selecting) {
    if (!embedded && selecting) pageBar.title = "${selected.size} selected"
  }

  @Composable
  fun phoneDropdown(target: PhoneEntry) {
    PhoneEntryMenu(
      entry = target,
      onDismiss = { menuTarget = null },
      onOpen = { menuTarget = null; openEntry(target) },
      onShare = {
        menuTarget = null
        val send = Intent(Intent.ACTION_SEND).apply {
          type = target.mime
          putExtra(Intent.EXTRA_STREAM, target.uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(send, "Share ${target.name}")) }
      },
      onSendToPc = {
        menuTarget = null
        Transfers.send(context, listOf(target.uri))
      },
      onSelect = { menuTarget = null; toggle(target) },
      onRename = {
        menuTarget = null
        renameText = target.name
        renameTarget = target
      },
      onDelete = { menuTarget = null; deleteTarget = target },
    )
  }

  Column(Modifier.fillMaxSize().background(if (embedded) Jn.Card else Jn.Black)) {
    if (embedded) {
      Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (activeRoot != null || selecting) {
          IconButton(onClick = { if (selecting) selected = emptySet() else activeRoot = null }) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White)
          }
        } else {
          Spacer(Modifier.size(8.dp))
        }
        Text(
          if (selecting) "${selected.size}" else (activeRoot?.title ?: "Folders"),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          color = Jn.White,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        if (selecting) {
          selectionActions()
        } else {
          IconButton(onClick = { reloadKey++ }) {
            Icon(Icons.Filled.Refresh, "Refresh", tint = Jn.White)
          }
          GridToggle()
        }
      }
      androidx.compose.material3.HorizontalDivider(color = Jn.Border)
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
      when {
        loading -> CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.Center), color = Jn.Red, strokeWidth = 2.5.dp)
        activeRoot == null -> FileCollection(PhoneRoot.entries, key = { it.name }) { root, grid ->
          val (n, bytes) = counts[root] ?: (0 to 0L)
          FileCellView(FileCell(root.title, Icons.Filled.Folder, "$n ${if (n == 1) "file" else "files"} · ${FileKinds.formatSize(bytes)}"), grid) { activeRoot = root }
        }
        entries.isEmpty() -> Box(Modifier.fillMaxSize().padding(Ui.ScreenPadding), contentAlignment = Alignment.Center) {
          Note("No saved files in ${activeRoot!!.subtitle}.")
        }
        else -> FileCollection(entries, key = { it.uri.toString() }) { entry, grid ->
          Box {
            FileCellView(
              FileCell(
                name = entry.name,
                icon = FileKinds.icon(entry.name, entry.sizeBytes),
                meta = fileMeta(entry.sizeBytes, entry.dateMs),
                thumb = if (entry.mime.startsWith("image/") || entry.mime.startsWith("video/")) { g -> phoneThumb(entry, if (g) 380 else 160) } else null,
              ),
              grid,
              selected = entry.uri.toString() in selected,
              onLongClick = { toggle(entry) },
            ) { if (selecting) toggle(entry) else openEntry(entry) }
            if (menuTarget == entry) phoneDropdown(entry)
          }
        }
      }
    }
  }

  if (confirmDeleteSelected) {
    val count = selected.size
    AlertDialog(
      onDismissRequest = { confirmDeleteSelected = false },
      title = { Text("Delete $count ${if (count == 1) "file" else "files"}?") },
      text = { Text("Selected files will be removed from this phone.") },
      confirmButton = {
        Button(
          onClick = {
            confirmDeleteSelected = false
            val targets = entries.filter { it.uri.toString() in selected }
            scope.launch {
              val deleted = withContext(Dispatchers.IO) { targets.count { PhoneStorage.delete(context, it) } }
              selected = emptySet()
              reloadKey++
              Toast.makeText(context, "Deleted $deleted", Toast.LENGTH_SHORT).show()
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { confirmDeleteSelected = false }) { Text("Cancel") } },
    )
  }

  viewerIdx?.let { idx ->
    if (idx in imageEntries.indices) {
      PhoneImageViewerDialog(
        items = imageEntries,
        index = idx,
        onIndexChange = { viewerIdx = it },
        onClose = { viewerIdx = null },
        onDeleted = { viewerIdx = null; reloadKey++ },
      )
    } else {
      viewerIdx = null
    }
  }

  renameTarget?.let { target ->
    AlertDialog(
      onDismissRequest = { renameTarget = null },
      title = { Text("Rename file") },
      text = {
        OutlinedTextField(value = renameText, onValueChange = { renameText = it }, singleLine = true, label = { Text("File name") })
      },
      confirmButton = {
        Button(onClick = {
          val next = renameText
          renameTarget = null
          scope.launch {
            val ok = withContext(Dispatchers.IO) { PhoneStorage.rename(context, target, next) }
            Toast.makeText(context, if (ok) "Renamed" else "Couldn't rename", Toast.LENGTH_SHORT).show()
            if (ok) reloadKey++
          }
        }) { Text("Rename") }
      },
      dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
    )
  }

  deleteTarget?.let { target ->
    AlertDialog(
      onDismissRequest = { deleteTarget = null },
      title = { Text("Delete file?") },
      text = { Text(target.name) },
      confirmButton = {
        Button(
          onClick = {
            deleteTarget = null
            scope.launch {
              val ok = withContext(Dispatchers.IO) { PhoneStorage.delete(context, target) }
              Toast.makeText(context, if (ok) "Deleted" else "Couldn't delete", Toast.LENGTH_SHORT).show()
              if (ok) reloadKey++
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun phoneThumb(entry: PhoneEntry, maxEdge: Int): ImageBitmap? {
  val context = LocalContext.current
  val thumb by produceState<ImageBitmap?>(null, entry.uri, maxEdge) {
    value = withContext(Dispatchers.IO) { decodePhoneThumb(context, entry, maxEdge)?.asImageBitmap() }
  }
  return thumb
}

@Composable
private fun PhoneImageViewerDialog(
  items: List<PhoneEntry>,
  index: Int,
  onIndexChange: (Int) -> Unit,
  onClose: () -> Unit,
  onDeleted: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val item = items[index]
  val full by produceState<ImageBitmap?>(null, item.uri) {
    value = withContext(Dispatchers.IO) { Gallery.decode(context, item.uri, 1920)?.asImageBitmap() }
  }
  var scale by remember(item.uri) { mutableFloatStateOf(1f) }
  var offset by remember(item.uri) { mutableStateOf(Offset.Zero) }
  var confirmDelete by remember { mutableStateOf(false) }

  Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Column(Modifier.fillMaxSize().background(Jn.Black)) {
      Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close", tint = Jn.White) }
        Text(item.name, style = MaterialTheme.typography.titleSmall, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        IconButton(onClick = {
          scope.launch {
            val err = PhotoProjector.show(context.applicationContext, item.uri)
            Toast.makeText(context, err ?: "Showing on PC", Toast.LENGTH_SHORT).show()
          }
        }) { Icon(Icons.Filled.Cast, "Show on PC", tint = Jn.White) }
        IconButton(onClick = {
          val send = Intent(Intent.ACTION_SEND).apply {
            type = item.mime
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
          runCatching { context.startActivity(Intent.createChooser(send, "Share ${item.name}")) }
        }) { Icon(Icons.Filled.Share, "Share", tint = Jn.White) }
        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete", tint = Jn.Red) }
      }
      Box(
        Modifier
          .weight(1f)
          .fillMaxWidth()
          .pointerInput(item.uri) {
            detectTransformGestures { _, pan, zoom, _ ->
              val next = (scale * zoom).coerceIn(1f, 5f)
              scale = next
              offset = if (next > 1f) offset + pan else Offset.Zero
            }
          },
        contentAlignment = Alignment.Center,
      ) {
        val img = full
        if (img != null) {
          Image(
            bitmap = img,
            contentDescription = item.name,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer {
              scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
            },
          )
        } else {
          CircularProgressIndicator(color = Jn.Red)
        }
      }
      if (items.size > 1) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = { onIndexChange(index - 1) }, enabled = index > 0) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous", tint = if (index > 0) Jn.White else Jn.Muted)
          }
          Text("${index + 1} / ${items.size}", style = MaterialTheme.typography.labelLarge, color = Jn.Muted)
          IconButton(onClick = { onIndexChange(index + 1) }, enabled = index < items.lastIndex) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next", tint = if (index < items.lastIndex) Jn.White else Jn.Muted)
          }
        }
      }
    }
  }

  if (confirmDelete) {
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      title = { Text("Delete file?") },
      text = { Text(item.name) },
      confirmButton = {
        Button(
          onClick = {
            confirmDelete = false
            scope.launch {
              val ok = withContext(Dispatchers.IO) { PhoneStorage.delete(context, item) }
              Toast.makeText(context, if (ok) "Deleted" else "Couldn't delete", Toast.LENGTH_SHORT).show()
              if (ok) onDeleted()
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
  }
}

private fun decodePhoneThumb(context: Context, entry: PhoneEntry, maxEdge: Int): android.graphics.Bitmap? {
  if (entry.mime.startsWith("image/")) return Gallery.decode(context, entry.uri, maxEdge)
  if (!entry.mime.startsWith("video/")) return null
  if (android.os.Build.VERSION.SDK_INT >= 29) {
    val bmp = runCatching {
      context.contentResolver.loadThumbnail(entry.uri, android.util.Size(maxEdge, maxEdge), null)
    }.getOrNull()
    if (bmp != null) return bmp
  }
  val mmr = android.media.MediaMetadataRetriever()
  return try {
    mmr.setDataSource(context, entry.uri)
    mmr.getFrameAtTime(1_000_000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
      ?: mmr.getFrameAtTime(0L)
  } catch (_: Exception) {
    null
  } finally {
    runCatching { mmr.release() }
  }
}

private data class StorageAction(val icon: ImageVector, val label: String, val danger: Boolean = false, val onClick: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneEntryMenu(
  entry: PhoneEntry,
  onDismiss: () -> Unit,
  onOpen: () -> Unit,
  onShare: () -> Unit,
  onSendToPc: () -> Unit,
  onSelect: () -> Unit,
  onRename: () -> Unit,
  onDelete: () -> Unit,
) {
  val actions = listOf(
    StorageAction(Icons.AutoMirrored.Filled.OpenInNew, "Open", onClick = onOpen),
    StorageAction(Icons.Filled.UploadFile, "Send to PC", onClick = onSendToPc),
    StorageAction(Icons.Filled.Share, "Share", onClick = onShare),
    StorageAction(Icons.Filled.SelectAll, "Select", onClick = onSelect),
    StorageAction(Icons.Filled.Edit, "Rename", onClick = onRename),
    StorageAction(Icons.Filled.Delete, "Delete", danger = true, onClick = onDelete),
  )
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

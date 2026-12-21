package com.pcremote.app.ui.screens

import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.app.data.PhoneEntry
import com.pcremote.app.data.PhoneRoot
import com.pcremote.app.data.PhoneStorage
import com.pcremote.app.data.Transfers
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.NeuCard
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.neuRaised
import com.pcremote.app.ui.rememberHaptic
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** File browser for PC Remote's saved folders on the phone (Downloads/PC Remote & Pictures/PC Remote). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhoneStorageScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val haptic = rememberHaptic()
  var activeRoot by rememberSaveable { mutableStateOf<PhoneRoot?>(null) }
  var reloadKey by remember { mutableIntStateOf(0) }
  var loading by remember { mutableStateOf(false) }
  var entries by remember { mutableStateOf<List<PhoneEntry>>(emptyList()) }
  var counts by remember { mutableStateOf<Map<PhoneRoot, Pair<Int, Long>>>(emptyMap()) }
  var menuTarget by remember { mutableStateOf<PhoneEntry?>(null) }
  var renameTarget by remember { mutableStateOf<PhoneEntry?>(null) }
  var renameText by remember { mutableStateOf("") }
  var deleteTarget by remember { mutableStateOf<PhoneEntry?>(null) }
  val browserPrefs = remember { context.getSharedPreferences("file_browser", Context.MODE_PRIVATE) }
  var gridView by remember { mutableStateOf(browserPrefs.getBoolean("grid_view", false)) }

  BackHandler {
    if (activeRoot != null) activeRoot = null else onBack()
  }

  LaunchedEffect(activeRoot, reloadKey) {
    loading = true
    if (activeRoot == null) {
      counts = withContext(Dispatchers.IO) {
        PhoneRoot.entries.associateWith { r ->
          val list = PhoneStorage.list(context, r)
          list.size to list.sumOf { it.sizeBytes }
        }
      }
    } else {
      entries = withContext(Dispatchers.IO) { PhoneStorage.list(context, activeRoot!!) }
    }
    loading = false
  }

  fun openEntry(e: PhoneEntry) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(e.uri, e.mime)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, e.name)) }
      .onFailure { Toast.makeText(context, "No app to open ${e.name}", Toast.LENGTH_SHORT).show() }
  }

  androidx.compose.runtime.DisposableEffect(activeRoot, gridView) {
    MoreNav.subTitle = activeRoot?.title ?: "Phone storage"
    MoreNav.subBack = { if (activeRoot != null) activeRoot = null else onBack() }
    MoreNav.subAction = {
      IconButton(onClick = { reloadKey++ }) {
        Icon(Icons.Filled.Refresh, "Refresh", tint = Jn.White)
      }
      IconButton(onClick = {
        gridView = !gridView
        browserPrefs.edit().putBoolean("grid_view", gridView).apply()
      }) {
        Icon(
          if (gridView) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
          if (gridView) "List view" else "Grid view",
          tint = Jn.White,
        )
      }
    }
    onDispose {
      MoreNav.subTitle = null
      MoreNav.subBack = null
      MoreNav.subAction = null
    }
  }

  Column(Modifier.fillMaxSize().background(Jn.Black)) {

    Box(Modifier.weight(1f).fillMaxWidth()) {
      when {
        loading -> CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.Center), color = Jn.Red, strokeWidth = 2.5.dp)
        activeRoot == null -> if (gridView) {
          LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(Ui.ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            items(PhoneRoot.entries) { root ->
              val (n, bytes) = counts[root] ?: (0 to 0L)
              NeuCard(onClick = { activeRoot = root }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                  Icon(Icons.Filled.Folder, null, tint = Jn.Red, modifier = Modifier.size(28.dp))
                  Text(root.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  Text("$n ${if (n == 1) "file" else "files"} · ${Formatter.formatShortFileSize(context, bytes)}", style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1)
                }
              }
            }
          }
        } else {
          LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(Ui.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            items(PhoneRoot.entries) { root ->
              val (n, bytes) = counts[root] ?: (0 to 0L)
              NeuCard(onClick = { activeRoot = root }, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                  Icon(Icons.Filled.Folder, null, tint = Jn.Red, modifier = Modifier.size(28.dp))
                  Spacer(Modifier.width(16.dp))
                  Column(Modifier.weight(1f)) {
                    Text(root.subtitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Jn.White)
                    Text(
                      "$n ${if (n == 1) "file" else "files"} · ${Formatter.formatShortFileSize(context, bytes)}",
                      style = MaterialTheme.typography.labelSmall,
                      color = Jn.Muted,
                    )
                  }
                }
              }
            }
          }
        }
        entries.isEmpty() -> Box(Modifier.fillMaxSize().padding(Ui.ScreenPadding), contentAlignment = Alignment.Center) {
          Note("No saved files in ${activeRoot!!.subtitle}.")
        }
        gridView -> LazyVerticalGrid(
          columns = GridCells.Fixed(2),
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(Ui.ScreenPadding),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(entries, key = { it.uri.toString() }) { entry ->
            val shape = RoundedCornerShape(14.dp)
            val dateStr = remember(entry.dateMs) {
              SimpleDateFormat("MMM d · HH:mm", Locale.US).format(Date(entry.dateMs))
            }
            Column(
              Modifier
                .fillMaxWidth()
                .neuRaised(14.dp, elevation = 3.dp)
                .clip(shape)
                .combinedClickable(
                  onClick = { openEntry(entry) },
                  onLongClick = { haptic(); menuTarget = entry },
                )
                .padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(entryIcon(entry.mime), null, tint = Jn.White, modifier = Modifier.size(26.dp))
              Text(entry.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
              Text("${Formatter.formatShortFileSize(context, entry.sizeBytes)} · $dateStr", style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1)
            }
          }
        }
        else -> LazyColumn(
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(Ui.ScreenPadding),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(entries, key = { it.uri.toString() }) { entry ->
            val shape = RoundedCornerShape(14.dp)
            val dateStr = remember(entry.dateMs) {
              SimpleDateFormat("MMM d · HH:mm", Locale.US).format(Date(entry.dateMs))
            }
            Row(
              Modifier
                .fillMaxWidth()
                .neuRaised(14.dp, elevation = 3.dp)
                .clip(shape)
                .combinedClickable(
                  onClick = { openEntry(entry) },
                  onLongClick = { haptic(); menuTarget = entry },
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(entryIcon(entry.mime), null, tint = Jn.White, modifier = Modifier.size(24.dp))
              Spacer(Modifier.width(14.dp))
              Column(Modifier.weight(1f)) {
                Text(entry.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${Formatter.formatShortFileSize(context, entry.sizeBytes)} · $dateStr", style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1)
              }
            }
          }
        }
      }
    }
  }

  menuTarget?.let { target ->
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
        scope.launch {
          val ok = Transfers.send(context, listOf(target.uri))
          Toast.makeText(context, if (ok) "Sent to PC" else "Couldn't send to PC", Toast.LENGTH_SHORT).show()
        }
      },
      onRename = {
        menuTarget = null
        renameText = target.name
        renameTarget = target
      },
      onDelete = { menuTarget = null; deleteTarget = target },
    )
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

private fun entryIcon(mime: String): ImageVector = when {
  mime.startsWith("image/") -> Icons.Filled.Image
  mime.startsWith("video/") -> Icons.Filled.VideoFile
  mime.startsWith("audio/") -> Icons.Filled.AudioFile
  else -> Icons.AutoMirrored.Filled.InsertDriveFile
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
  onRename: () -> Unit,
  onDelete: () -> Unit,
) {
  val actions = listOf(
    StorageAction(Icons.AutoMirrored.Filled.OpenInNew, "Open", onClick = onOpen),
    StorageAction(Icons.Filled.UploadFile, "Send to PC", onClick = onSendToPc),
    StorageAction(Icons.Filled.Share, "Share", onClick = onShare),
    StorageAction(Icons.Filled.Edit, "Rename", onClick = onRename),
    StorageAction(Icons.Filled.Delete, "Delete", danger = true, onClick = onDelete),
  )
  ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Jn.Black, contentColor = Jn.White) {
    Column(
      Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 16.dp, vertical = 4.dp)
        .padding(bottom = 12.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(entryIcon(entry.mime), null, tint = Jn.White, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
          Text(entry.name, style = MaterialTheme.typography.titleSmall, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
          val ctx = LocalContext.current
          Text("${Formatter.formatShortFileSize(ctx, entry.sizeBytes)} · ${entry.relFolder}", style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
      actions.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          pair.forEach { act ->
            val shape = RoundedCornerShape(12.dp)
            Row(
              Modifier
                .weight(1f)
                .neuRaised(12.dp, elevation = 3.dp)
                .clip(shape)
                .clickable(onClick = act.onClick)
                .padding(horizontal = 12.dp, vertical = 11.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(act.icon, null, tint = if (act.danger) Jn.Red else Jn.White, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(10.dp))
              Text(
                act.label,
                style = MaterialTheme.typography.labelLarge,
                color = if (act.danger) Jn.Red else Jn.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
          if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
      }
    }
  }
}

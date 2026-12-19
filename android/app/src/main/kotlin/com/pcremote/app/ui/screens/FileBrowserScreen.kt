package com.pcremote.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.app.data.TransferState
import com.pcremote.app.data.Transfers
import com.pcremote.app.net.RemoteEntry
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Ui
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
  var selectedFile by remember { mutableStateOf<RemoteEntry?>(null) }

  val transferState by Transfers.state.collectAsState()

  fun goBack() {
    if (stack.size > 1) {
      stack = stack.dropLast(1)
    } else {
      onBack()
    }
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
          Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back",
            tint = Jn.White,
          )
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
              Text(
                text = "Can't open this folder",
                style = MaterialTheme.typography.bodyMedium,
                color = Jn.Muted,
              )
              Spacer(Modifier.height(8.dp))
              TextButton(onClick = { retryKey++ }) {
                Text("Retry", color = Jn.Red)
              }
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
            LazyColumn(
              modifier = Modifier.fillMaxSize(),
              contentPadding = PaddingValues(
                start = Ui.ScreenPadding,
                top = Ui.ScreenPadding,
                end = Ui.ScreenPadding,
                bottom = 88.dp,
              ),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              items(entries, key = { "${it.dir}:${it.path}" }) { entry ->
                EntryRow(
                  entry = entry,
                  isStart = isStart,
                  onClick = {
                    if (entry.dir) {
                      stack = stack + entry.path
                    } else {
                      selectedFile = entry
                    }
                  },
                )
              }
            }
          }
        }
      }
    }

    if (
      transferState is TransferState.Receiving ||
      transferState is TransferState.Done ||
      transferState is TransferState.Failed
    ) {
      TransferOverlay(
        state = transferState,
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .fillMaxWidth()
          .padding(Ui.ScreenPadding),
      )
    }
  }

  selectedFile?.let { file ->
    AlertDialog(
      onDismissRequest = { selectedFile = null },
      containerColor = Jn.Dialog,
      titleContentColor = Jn.White,
      textContentColor = Jn.Muted,
      title = {
        Text(
          text = file.name,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      },
      text = {
        Text(text = formatSize(file.size))
      },
      confirmButton = {
        TextButton(
          onClick = {
            selectedFile = null
            scope.launch { Transfers.downloadPcFile(context, file) }
          },
        ) {
          Text("Download", color = Jn.Red)
        }
      },
      dismissButton = {
        TextButton(onClick = { selectedFile = null }) {
          Text("Cancel", color = Jn.Muted)
        }
      },
    )
  }
}

@Composable
private fun EntryRow(
  entry: RemoteEntry,
  isStart: Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(Ui.KeyRadius)
  val icon = when {
    entry.dir && isStart && entry.name.startsWith("Drive ") -> Icons.Filled.Storage
    entry.dir -> Icons.Filled.Folder
    else -> Icons.AutoMirrored.Filled.InsertDriveFile
  }

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(shape)
      .background(Jn.Card)
      .border(1.dp, Jn.Border, shape)
      .clickable(onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = Jn.White,
      modifier = Modifier.size(22.dp),
    )
    Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1f)) {
      Text(
        text = entry.name,
        style = MaterialTheme.typography.bodyLarge,
        color = Jn.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (!entry.dir) {
        val meta = buildFileMeta(entry.size, entry.modified)
        Text(
          text = meta,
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
        Text(
          text = state.message,
          style = MaterialTheme.typography.bodySmall,
          color = Jn.White,
        )
      }
      is TransferState.Failed -> {
        Text(
          text = state.message,
          style = MaterialTheme.typography.bodySmall,
          color = Jn.Red,
        )
      }
      else -> {}
    }
  }
}

private fun buildFileMeta(size: Long, modifiedSec: Long): String {
  val sizeText = formatSize(size)
  if (modifiedSec <= 0L) return sizeText
  val dateText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(modifiedSec * 1000L))
  return "$sizeText · $dateText"
}

private fun formatSize(bytes: Long): String {
  if (bytes < 1024L) return "$bytes B"
  val kb = bytes / 1024.0
  if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
  val mb = kb / 1024.0
  if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
  val gb = mb / 1024.0
  return String.format(Locale.US, "%.1f GB", gb)
}

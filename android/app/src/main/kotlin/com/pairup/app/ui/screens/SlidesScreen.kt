package com.pairup.app.ui.screens

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pairup.app.VolumeKeys
import com.pairup.app.data.Vk
import com.pairup.app.net.FileStreams
import com.pairup.app.net.RemoteEntry
import com.pairup.app.net.Streams
import com.pairup.app.net.TransferControl
import com.pairup.app.ui.Jn
import com.pairup.app.ui.KeyButton
import com.pairup.app.ui.KeyRow
import com.pairup.app.ui.Note
import com.pairup.app.ui.SectionTitle
import com.pairup.app.ui.Ui
import com.pairup.app.ui.app
import com.pairup.app.ui.rememberHaptic
import com.pairup.app.ui.settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Presenter remote, opened from the More tab's "Slides" card (it was a section of the Controls tab
 * until 1.4.1). While this page is on screen, the phone's volume buttons can turn slides: it claims
 * [VolumeKeys.handler], which MainActivity.dispatchKeyEvent reads, and lets go when it closes.
 */
@Composable
fun SlidesScreen(onBack: () -> Unit) {
  val pageBar = com.pairup.app.ui.LocalPageBar.current
  com.pairup.app.ui.LeaveHandler(onBack)
  androidx.compose.runtime.DisposableEffect(Unit) {
    pageBar.title = "Slides & laser"
    pageBar.back = pageBar.leave(onBack)
    pageBar.action = null
    onDispose {
      pageBar.clear()
    }
  }
  Column(Modifier.fillMaxSize()) {
    Column(
      Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(Ui.Gap),
    ) {
      Slides()
    }
  }
}

@Composable
internal fun Slides() {
  val conn = app.conn
  val s = settings()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val haptic by rememberUpdatedState(rememberHaptic())
  var uploading by remember { mutableStateOf(false) }
  var showPcPicker by remember { mutableStateOf(false) }

  val pickPhoneDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    scope.launch {
      uploading = true
      val res = runCatching {
        withContext(Dispatchers.IO) {
          val (name, size) = queryDocMeta(context, uri)
          val ctl = TransferControl()
          FileStreams.upload(
            context = context,
            name = name,
            size = size,
            folder = "",
            ctl = ctl,
            open = { context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Cannot read file") },
            onProgress = {},
          )
          val roots = Streams.list(context, "")
          val dl = roots.firstOrNull { it.dir && it.name.equals("Downloads", ignoreCase = true) }
          val pairUpDir = if (dl != null) "${dl.path}\\Pair Up" else ""
          val pcPath = if (pairUpDir.isNotEmpty()) {
            runCatching {
              Streams.list(context, pairUpDir).firstOrNull { !it.dir && it.name.equals(name, ignoreCase = true) }?.path
            }.getOrNull() ?: "$pairUpDir\\$name"
          } else name
          Streams.launchOnPc(context, pcPath)
          name
        }
      }
      uploading = false
      res.onSuccess { name ->
        Toast.makeText(context, "Opened $name on PC", Toast.LENGTH_SHORT).show()
      }.onFailure { err ->
        Toast.makeText(context, err.message ?: "Failed to open presentation", Toast.LENGTH_LONG).show()
      }
    }
  }
  // While this page is open, the phone's volume buttons can change slides (up = next, down = previous).
  DisposableEffect(s.volumeKeysForSlides) {
    VolumeKeys.handler = if (s.volumeKeysForSlides) { dir: Int ->
      conn.tap(if (dir > 0) Vk.RIGHT else Vk.LEFT)
      haptic()
    } else null
    onDispose { VolumeKeys.handler = null }
  }
  // Every row uses equal-weight buttons of one height, so the grid lines up.
  KeyRow {
    KeyButton("", { conn.tap(Vk.LEFT) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.ArrowBack, height = 112, description = "Previous slide")
    KeyButton("", { conn.tap(Vk.RIGHT) }, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.ArrowForward, height = 112, emphasized = true, description = "Next slide")
  }
  KeyRow {
    KeyButton("Black", { conn.tap(Vk.letter('B')) }, Modifier.weight(1f), icon = Icons.Filled.DarkMode, height = 64, description = "Black screen")
    KeyButton("End", { conn.tap(Vk.ESC) }, Modifier.weight(1f), icon = Icons.Filled.Close, height = 64, description = "End show")
  }
  LaserPointer()
  SectionTitle("Open presentation")
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(
      enabled = !uploading,
      onClick = {
        pickPhoneDoc.launch(
          arrayOf(
            "application/pdf",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
          ),
        )
      },
      modifier = Modifier.weight(1f),
    ) {
      if (uploading) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text("Sending…")
      } else {
        Icon(Icons.Filled.Smartphone, null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("From Phone")
      }
    }
    OutlinedButton(
      enabled = !uploading,
      onClick = { showPcPicker = true },
      modifier = Modifier.weight(1f),
    ) {
      Icon(Icons.Filled.Laptop, null, modifier = Modifier.size(18.dp))
      Spacer(Modifier.width(6.dp))
      Text("From PC")
    }
  }
  if (showPcPicker) {
    PcPresentationPickerDialog(
      onDismiss = { showPcPicker = false },
      onPick = { entry ->
        showPcPicker = false
        scope.launch {
          runCatching { withContext(Dispatchers.IO) { Streams.launchOnPc(context, entry.path) } }
            .onSuccess { Toast.makeText(context, "Opened ${entry.name} on PC", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(context, it.message ?: "Failed to open on PC", Toast.LENGTH_LONG).show() }
        }
      },
    )
  }
  SectionTitle("Start")
  KeyRow {
    KeyButton("PowerPoint", { conn.tap(Vk.f(5)) }, Modifier.weight(1f), icon = Icons.Filled.Slideshow, height = 64)
    KeyButton("From here", { conn.combo(listOf(Vk.SHIFT, Vk.f(5))) }, Modifier.weight(1f), icon = Icons.Filled.Slideshow, height = 64,
      description = "PowerPoint, from the current slide")
    KeyButton("Google", { conn.combo(listOf(Vk.CTRL, Vk.f(5))) }, Modifier.weight(1f), icon = Icons.Filled.Slideshow, height = 64,
      description = "Google Slides")
  }
  Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
    ListItem(
      colors = ListItemDefaults.colors(containerColor = Color.Transparent),
      modifier = Modifier.toggleable(
        value = s.volumeKeysForSlides,
        role = Role.Switch,
        onValueChange = { v -> app.prefs.update { it.copy(volumeKeysForSlides = v) } },
      ),
      headlineContent = { Text("Volume buttons") },
      supportingContent = { Note("Up = next · Down = previous") },
      trailingContent = { Switch(checked = s.volumeKeysForSlides, onCheckedChange = null) },
    )
  }
}

private fun queryDocMeta(context: Context, uri: Uri): Pair<String, Long> {
  var name = "presentation.pdf"
  var size = -1L
  context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
    if (c.moveToFirst()) {
      val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
      val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
      if (nameIdx >= 0) c.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
      if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
    }
  }
  if (size <= 0L) {
    size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
  }
  if (size <= 0L) {
    size = context.contentResolver.openInputStream(uri)?.use { input ->
      val buf = ByteArray(8192)
      var total = 0L
      while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
      }
      total
    } ?: 0L
  }
  return name to size
}

private fun isPresentationFile(name: String): Boolean {
  val lower = name.lowercase()
  return lower.endsWith(".pdf") || lower.endsWith(".ppt") || lower.endsWith(".pptx")
}

@Composable
private fun PcPresentationPickerDialog(
  onDismiss: () -> Unit,
  onPick: (RemoteEntry) -> Unit,
) {
  val context = LocalContext.current
  val stack = remember { mutableStateListOf("") }
  val currentPath = stack.last()
  var entries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
  var loading by remember { mutableStateOf(true) }
  var error by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(currentPath) {
    loading = true
    error = null
    runCatching {
      withContext(Dispatchers.IO) {
        Streams.list(context, currentPath).filter { it.dir || isPresentationFile(it.name) }
      }
    }.onSuccess {
      entries = it
      loading = false
    }.onFailure {
      error = it.message ?: "Can't list PC files"
      loading = false
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = Jn.Dialog,
    titleContentColor = Jn.White,
    title = {
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (stack.size > 1) {
          IconButton(onClick = { stack.removeAt(stack.lastIndex) }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up", tint = Jn.White)
          }
          Spacer(Modifier.width(4.dp))
        }
        Text(
          currentPath.ifEmpty { "PC files (PDF / PPT)" },
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    },
    text = {
      Box(Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp)) {
        when {
          loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(24.dp), strokeWidth = 2.dp)
          error != null -> Note(error!!, Modifier.align(Alignment.Center))
          entries.isEmpty() -> Note("No folders or presentations here.", Modifier.align(Alignment.Center))
          else -> LazyColumn(Modifier.fillMaxWidth()) {
            items(entries, key = { it.path }) { entry ->
              Row(
                Modifier
                  .fillMaxWidth()
                  .clip(RoundedCornerShape(8.dp))
                  .clickable {
                    if (entry.dir) stack.add(entry.path) else onPick(entry)
                  }
                  .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                  if (entry.dir) Icons.Filled.Folder else Icons.Filled.Description,
                  null,
                  tint = if (entry.dir) Jn.Red else Jn.White,
                  modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                  entry.name,
                  color = Jn.White,
                  style = MaterialTheme.typography.bodyMedium,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("Close", color = Jn.Muted) }
    },
  )
}

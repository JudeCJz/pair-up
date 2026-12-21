package com.pcremote.app.ui.screens

import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed as lazyListItemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
import com.pcremote.app.data.Gallery
import com.pcremote.app.data.GalleryItem
import com.pcremote.app.data.Transfers
import com.pcremote.app.projector.PhotoProjector
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.neuPressed
import com.pcremote.app.ui.neuRaised
import com.pcremote.app.ui.rememberHaptic
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Built-in gallery for screenshots & PC photos saved in Pictures/PC Remote. */
private data class GalleryAction(val icon: ImageVector, val label: String, val danger: Boolean = false, val onClick: () -> Unit)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ScreenshotsGalleryScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val haptic = rememberHaptic()
  var items by remember { mutableStateOf<List<GalleryItem>>(emptyList()) }
  var loading by remember { mutableStateOf(true) }
  var reloadKey by remember { mutableIntStateOf(0) }
  var viewerIdx by remember { mutableStateOf<Int?>(null) }
  var menuIdx by remember { mutableStateOf<Int?>(null) }
  var renameTarget by remember { mutableStateOf<GalleryItem?>(null) }
  var renameText by remember { mutableStateOf("") }
  var deleteTarget by remember { mutableStateOf<GalleryItem?>(null) }
  var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
  var confirmDeleteSelected by remember { mutableStateOf(false) }
  val selecting = selected.isNotEmpty()
  val browserPrefs = remember { context.getSharedPreferences("file_browser", Context.MODE_PRIVATE) }
  var gridView by remember { mutableStateOf(browserPrefs.getBoolean("grid_view", true)) }

  BackHandler(enabled = selecting) { selected = emptySet() }
  BackHandler(enabled = !selecting, onBack = onBack)

  fun toggle(item: GalleryItem) {
    val k = item.uri.toString()
    selected = if (k in selected) selected - k else selected + k
  }

  LaunchedEffect(reloadKey) {
    loading = true
    items = withContext(Dispatchers.IO) { Gallery.list(context) }
    val valid = items.mapTo(HashSet()) { it.uri.toString() }
    selected = selected.filterTo(HashSet()) { it in valid }
    loading = false
  }

  androidx.compose.runtime.DisposableEffect(selecting, gridView) {
    if (selecting) {
      MoreNav.subTitle = "${selected.size} selected"
      MoreNav.subBack = { selected = emptySet() }
      MoreNav.subAction = null
    } else {
      MoreNav.subTitle = "Screenshots"
      MoreNav.subBack = onBack
      MoreNav.subAction = {
        IconButton(onClick = {
          scope.launch {
            Transfers.screenshot(context)
            reloadKey++
          }
        }) {
          Icon(Icons.Filled.Screenshot, contentDescription = "Take screenshot", tint = Jn.Red)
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
    }
    onDispose {
      MoreNav.subTitle = null
      MoreNav.subBack = null
      MoreNav.subAction = null
    }
  }
  LaunchedEffect(selected.size, selecting) {
    if (selecting) MoreNav.subTitle = "${selected.size} selected"
  }

  Column(Modifier.fillMaxSize().background(Jn.Black)) {
    if (selecting) {
      Row(
        Modifier.fillMaxWidth().padding(horizontal = Ui.ScreenPadding, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("Tap items to select", style = MaterialTheme.typography.labelSmall, color = Jn.Muted, modifier = Modifier.weight(1f))
        IconButton(onClick = {
          selected = if (selected.size == items.size) emptySet() else items.mapTo(HashSet()) { it.uri.toString() }
        }) {
          Icon(Icons.Filled.SelectAll, "Select all", tint = Jn.White)
        }
        IconButton(onClick = {
          val uris = ArrayList(items.filter { it.uri.toString() in selected }.map { it.uri })
          if (uris.isNotEmpty()) {
            val intent = if (uris.size == 1) {
              Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
              }
            } else {
              Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/png"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
              }
            }
            context.startActivity(Intent.createChooser(intent, "Share screenshots"))
          }
        }) {
          Icon(Icons.Filled.Share, "Share selected", tint = Jn.White)
        }
        IconButton(onClick = { confirmDeleteSelected = true }) {
          Icon(Icons.Filled.Delete, "Delete selected", tint = Jn.Red)
        }
      }
    }

    Box(Modifier.weight(1f).fillMaxWidth()) {
      when {
        loading -> CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.Center), color = Jn.Red, strokeWidth = 2.5.dp)
        items.isEmpty() -> Column(
          Modifier.align(Alignment.Center).padding(Ui.ScreenPadding),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Note("No screenshots saved yet.")
          Button(onClick = {
            scope.launch {
              Transfers.screenshot(context)
              reloadKey++
            }
          }) {
            Icon(Icons.Filled.Screenshot, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Take screenshot")
          }
        }
        !gridView -> LazyColumn(
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(Ui.ScreenPadding),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          lazyListItemsIndexed(items, key = { _, it -> it.uri.toString() }) { idx, item ->
            val isSel = item.uri.toString() in selected
            val dateStr = remember(item.dateMs) {
              SimpleDateFormat("MMM d · HH:mm", Locale.US).format(Date(item.dateMs))
            }
            val shape = RoundedCornerShape(14.dp)
            Row(
              Modifier
                .fillMaxWidth()
                .then(if (isSel) Modifier.neuPressed(14.dp) else Modifier.neuRaised(14.dp, elevation = 3.dp))
                .then(if (isSel) Modifier.border(1.5.dp, Jn.Red, shape) else Modifier)
                .clip(shape)
                .combinedClickable(
                  onClick = { if (selecting) toggle(item) else viewerIdx = idx },
                  onLongClick = { haptic(); if (selecting) toggle(item) else menuIdx = idx },
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(Icons.Filled.Image, null, tint = Jn.White, modifier = Modifier.size(24.dp))
              Spacer(Modifier.width(14.dp))
              Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(dateStr, style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1)
              }
            }
          }
        }
        else -> LazyVerticalGrid(
          columns = GridCells.Fixed(2),
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(Ui.ScreenPadding),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          itemsIndexed(items, key = { _, it -> it.uri.toString() }) { idx, item ->
            val isSel = item.uri.toString() in selected
            GalleryCard(
              item = item,
              selecting = selecting,
              isSelected = isSel,
              onClick = { if (selecting) toggle(item) else viewerIdx = idx },
              onLongClick = { haptic(); if (selecting) toggle(item) else menuIdx = idx },
            )
          }
        }
      }
    }
  }

  if (confirmDeleteSelected) {
    val count = selected.size
    AlertDialog(
      onDismissRequest = { confirmDeleteSelected = false },
      title = { Text("Delete $count ${if (count == 1) "screenshot" else "screenshots"}?") },
      text = { Text("These files will be removed from ${Gallery.FOLDER}.") },
      confirmButton = {
        Button(
          onClick = {
            confirmDeleteSelected = false
            val targets = items.filter { it.uri.toString() in selected }
            scope.launch {
              val deleted = withContext(Dispatchers.IO) {
                targets.count { Gallery.delete(context, it) }
              }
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

  menuIdx?.let { idx ->
    val target = items.getOrNull(idx)
    if (target != null) {
      GalleryItemMenu(
        item = target,
        onDismiss = { menuIdx = null },
        onView = { menuIdx = null; viewerIdx = idx },
        onShowOnPc = {
          menuIdx = null
          scope.launch {
            val err = PhotoProjector.show(context.applicationContext, target.uri)
            Toast.makeText(context, err ?: "Showing on PC", Toast.LENGTH_SHORT).show()
          }
        },
        onShare = {
          menuIdx = null
          val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, target.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
          runCatching { context.startActivity(Intent.createChooser(send, "Share screenshot")) }
        },
        onSelect = { menuIdx = null; toggle(target) },
        onRename = {
          menuIdx = null
          renameText = target.name.removeSuffix(".png")
          renameTarget = target
        },
        onDelete = { menuIdx = null; deleteTarget = target },
      )
    } else {
      menuIdx = null
    }
  }

  renameTarget?.let { target ->
    AlertDialog(
      onDismissRequest = { renameTarget = null },
      title = { Text("Rename screenshot") },
      text = {
        OutlinedTextField(
          value = renameText,
          onValueChange = { renameText = it },
          singleLine = true,
          label = { Text("File name") },
        )
      },
      confirmButton = {
        Button(onClick = {
          val next = renameText
          renameTarget = null
          scope.launch {
            val ok = withContext(Dispatchers.IO) { Gallery.rename(context, target, next) }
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
      title = { Text("Delete screenshot?") },
      text = { Text(target.name) },
      confirmButton = {
        Button(
          onClick = {
            deleteTarget = null
            scope.launch {
              val ok = withContext(Dispatchers.IO) { Gallery.delete(context, target) }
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

  viewerIdx?.let { idx ->
    val current = items.getOrNull(idx)
    if (current != null) {
      GalleryViewerDialog(
        items = items,
        index = idx,
        onIndexChange = { viewerIdx = it },
        onClose = { viewerIdx = null },
        onDeleted = {
          viewerIdx = null
          reloadKey++
        },
      )
    } else {
      viewerIdx = null
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryItemMenu(
  item: GalleryItem,
  onDismiss: () -> Unit,
  onView: () -> Unit,
  onShowOnPc: () -> Unit,
  onShare: () -> Unit,
  onSelect: () -> Unit,
  onRename: () -> Unit,
  onDelete: () -> Unit,
) {
  val actions = listOf(
    GalleryAction(Icons.AutoMirrored.Filled.OpenInNew, "View", onClick = onView),
    GalleryAction(Icons.Filled.Cast, "Show on PC", onClick = onShowOnPc),
    GalleryAction(Icons.Filled.Share, "Share", onClick = onShare),
    GalleryAction(Icons.Filled.SelectAll, "Select", onClick = onSelect),
    GalleryAction(Icons.Filled.Edit, "Rename", onClick = onRename),
    GalleryAction(Icons.Filled.Delete, "Delete", danger = true, onClick = onDelete),
  )
  val dateStr = remember(item.dateMs) {
    SimpleDateFormat("MMM d · HH:mm", Locale.US).format(Date(item.dateMs))
  }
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
        Icon(Icons.Filled.Image, null, tint = Jn.White, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
          Text(item.name, style = MaterialTheme.typography.titleSmall, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(dateStr, style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1)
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryCard(
  item: GalleryItem,
  selecting: Boolean,
  isSelected: Boolean,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
) {
  val context = LocalContext.current
  val thumb by produceState<ImageBitmap?>(null, item.uri) {
    value = withContext(Dispatchers.IO) { Gallery.decode(context, item.uri, 380)?.asImageBitmap() }
  }
  val dateStr = remember(item.dateMs) {
    SimpleDateFormat("MMM d · HH:mm", Locale.US).format(Date(item.dateMs))
  }
  val shape = RoundedCornerShape(Ui.SurfaceRadius)
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .then(if (isSelected) Modifier.neuPressed(Ui.SurfaceRadius) else Modifier.neuRaised(Ui.SurfaceRadius, elevation = 4.dp))
      .then(if (isSelected) Modifier.border(1.5.dp, Jn.Red, shape) else Modifier)
      .clip(shape)
      .combinedClickable(onClick = onClick, onLongClick = onLongClick),
  ) {
    Column(Modifier.padding(8.dp)) {
      Box(
        Modifier
          .fillMaxWidth()
          .height(116.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(Jn.Pressed),
        contentAlignment = Alignment.Center,
      ) {
        val img = thumb
        if (img != null) {
          Image(img, contentDescription = item.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
          CircularProgressIndicator(Modifier.size(20.dp), color = Jn.Red, strokeWidth = 2.dp)
        }
        if (selecting) {
          Box(
            Modifier
              .align(Alignment.TopEnd)
              .padding(6.dp)
              .size(22.dp)
              .clip(CircleShape)
              .background(if (isSelected) Jn.Red else Color.Black.copy(alpha = 0.55f))
              .border(1.5.dp, if (isSelected) Jn.Red else Jn.White, CircleShape),
            contentAlignment = Alignment.Center,
          ) {
            if (isSelected) {
              Icon(Icons.Filled.CheckCircle, null, tint = Jn.White, modifier = Modifier.size(18.dp))
            }
          }
        }
      }
      Spacer(Modifier.height(6.dp))
      Text(item.name, style = MaterialTheme.typography.labelMedium, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(dateStr, style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1)
    }
  }
}

@Composable
private fun GalleryViewerDialog(
  items: List<GalleryItem>,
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

  Dialog(
    onDismissRequest = onClose,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Column(Modifier.fillMaxSize().background(Jn.Black)) {
      Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close", tint = Jn.White) }
        Text(
          item.name,
          style = MaterialTheme.typography.titleSmall,
          color = Jn.White,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        IconButton(onClick = {
          scope.launch {
            val err = PhotoProjector.show(context.applicationContext, item.uri)
            Toast.makeText(context, err ?: "Showing on PC", Toast.LENGTH_SHORT).show()
          }
        }) {
          Icon(Icons.Filled.Cast, "Show on PC", tint = Jn.White)
        }
        IconButton(onClick = {
          val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
          runCatching { context.startActivity(Intent.createChooser(send, "Share screenshot")) }
        }) {
          Icon(Icons.Filled.Share, "Share", tint = Jn.White)
        }
        IconButton(onClick = { confirmDelete = true }) {
          Icon(Icons.Filled.Delete, "Delete", tint = Jn.Red)
        }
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
            modifier = Modifier
              .fillMaxSize()
              .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
              },
          )
        } else {
          CircularProgressIndicator(color = Jn.Red)
        }
      }

      if (items.size > 1) {
        Row(
          Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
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
      title = { Text("Delete screenshot?") },
      text = { Text(item.name) },
      confirmButton = {
        Button(
          onClick = {
            confirmDelete = false
            scope.launch {
              val ok = withContext(Dispatchers.IO) { Gallery.delete(context, item) }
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

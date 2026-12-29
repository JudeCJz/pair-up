package com.pairup.app.ui.screens.files

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pairup.app.ui.Jn
import com.pairup.app.ui.Ui
import com.pairup.app.ui.app
import com.pairup.app.ui.neuPressed
import com.pairup.app.ui.neuRaised
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One file, folder or drive as both file pages (PC files and phone storage) show it. [thumb] is
 * loaded only while it is on screen. [total] > 0 = a drive with its used / free bar.
 */
class FileCell(
  val name: String,
  val icon: ImageVector,
  val meta: String? = null,
  val total: Long = 0,
  val free: Long = 0,
  val thumb: (@Composable (grid: Boolean) -> ImageBitmap?)? = null,
)

/** "1.2 MB · 2026-12-22 14:05" */
fun fileMeta(size: Long, modifiedMs: Long): String {
  val s = FileKinds.formatSize(size)
  return if (modifiedMs <= 0L) s else "$s · " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(modifiedMs))
}

/** Switches both file pages between list and grid. */
@Composable
fun GridToggle() {
  val grid by app.prefs.fileGrid.collectAsState()
  IconButton(onClick = { app.prefs.setFileGrid(!grid) }) {
    Icon(
      if (grid) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
      if (grid) "List view" else "Grid view",
      tint = Jn.White,
    )
  }
}

/** The files as rows or as two columns of cards, whichever the user chose. */
@Composable
fun <T : Any> FileCollection(
  files: List<T>,
  key: (T) -> Any,
  modifier: Modifier = Modifier,
  gridState: LazyGridState = rememberLazyGridState(),
  listState: LazyListState = rememberLazyListState(),
  /** Room for the buttons floating over the end of the list. */
  bottom: Int = 88,
  item: @Composable (file: T, grid: Boolean) -> Unit,
) {
  val grid by app.prefs.fileGrid.collectAsState()
  val pad = PaddingValues(start = Ui.ScreenPadding, top = Ui.ScreenPadding, end = Ui.ScreenPadding, bottom = bottom.dp)
  if (grid) LazyVerticalGrid(
    GridCells.Fixed(2), modifier.fillMaxSize(), gridState, pad,
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    items(files, key = key) { item(it, true) }
  } else LazyColumn(modifier.fillMaxSize(), listState, pad, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    items(files, key = key) { item(it, false) }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileCellView(cell: FileCell, grid: Boolean, selected: Boolean = false, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
  val shape = RoundedCornerShape(Ui.KeyRadius)
  val haptic = LocalHapticFeedback.current
  val base = Modifier
    .fillMaxWidth()
    .then(if (selected) Modifier.neuPressed(Ui.KeyRadius) else Modifier.neuRaised(Ui.KeyRadius, elevation = 4.dp))
    .then(if (selected) Modifier.border(1.5.dp, Jn.Red, shape) else Modifier)
    .clip(shape)
    .combinedClickable(
      onClick = onClick,
      onLongClick = onLongClick?.let { { haptic.performHapticFeedback(HapticFeedbackType.LongPress); it() } },
    )
  val thumb = cell.thumb?.invoke(grid)
  if (grid) Column(base.padding(10.dp)) {
    Box(
      Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(8.dp)).background(Jn.Black),
      contentAlignment = Alignment.Center,
    ) {
      if (thumb != null) Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
      else Icon(cell.icon, null, tint = Jn.White, modifier = Modifier.size(32.dp))
    }
    Spacer(Modifier.height(8.dp))
    // Always two lines high, so the cards of a row line up.
    Text(cell.name, style = MaterialTheme.typography.bodyMedium, color = Jn.White, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Spacer(Modifier.height(2.dp))
    Details(cell)
  } else Row(base.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
      if (thumb != null) Image(thumb, null, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
      else Icon(cell.icon, null, tint = Jn.White, modifier = Modifier.size(22.dp))
    }
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
      Text(cell.name, style = MaterialTheme.typography.bodyLarge, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Details(cell)
    }
  }
}

@Composable
private fun Details(cell: FileCell) {
  if (cell.total > 0) {
    Spacer(Modifier.height(4.dp))
    DriveUsageBar(cell.total, cell.free)
  } else if (cell.meta != null) {
    Text(cell.meta, style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

@Composable
private fun DriveUsageBar(total: Long, free: Long) {
  val freeClamped = free.coerceIn(0L, total)
  val used = total - freeClamped
  val part = (used.toDouble() / total).toFloat().coerceIn(0f, 1f)
  Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
    LinearProgressIndicator(
      progress = { part },
      modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
      color = if (part >= 0.9f) Jn.Red else MaterialTheme.colorScheme.primary,
      trackColor = Jn.Border,
    )
    Text(
      "${FileKinds.formatSize(freeClamped)} free out of ${FileKinds.formatSize(total)}",
      style = MaterialTheme.typography.labelSmall, color = Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
  }
}

package com.pairup.app.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.pairup.app.SpeakerService
import com.pairup.app.SpeakerState
import com.pairup.app.VoiceService
import com.pairup.app.VoiceState
import com.pairup.app.data.Transfers
import com.pairup.app.net.Streams
import com.pairup.app.ui.ClickSound
import com.pairup.app.ui.ClickTone
import com.pairup.app.ui.Jn
import com.pairup.app.ui.NeuCard
import com.pairup.app.tasks.ExtraScreen
import com.pairup.app.tasks.ExtraScreens
import com.pairup.app.ui.Note
import com.pairup.app.ui.ReorderableColumn
import com.pairup.app.ui.ReorderableBentoGrid
import com.pairup.app.ui.ReorderableGrid
import com.pairup.app.ui.SearchBar
import com.pairup.app.ui.WithSearchBar
import com.pairup.app.ui.neuRaised
import com.pairup.app.ui.Ui
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MoreScreen(onOpen: (String) -> Unit, onEditTabs: () -> Unit) {
  var clipboardHistory by remember { mutableStateOf<List<String>?>(null) }
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var pcCameraBusy by remember { mutableStateOf(false) }
  var pcPhotoPreview by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
  fun takePcPhoto() {
    if (pcCameraBusy) return
    ClickSound.play(ClickTone.ACTION)
    pcCameraBusy = true
    scope.launch {
      val res = Transfers.pcPhoto(context)
      pcCameraBusy = false
      val bytes = res.png
      if (bytes != null) {
        val bmp = withContext(Dispatchers.IO) {
          // About 2.1 MP (8 MB) at most: plenty for a preview, a 4K picture would be 33 MB.
          com.pairup.app.ui.screens.files.ViewerIo.decodeImage(bytes, 2_100_000L)?.asImageBitmap()
        }
        if (bmp != null) pcPhotoPreview = bmp
        else Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
      } else {
        Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
      }
    }
  }
  clipboardHistory?.let {
    ClipboardPage(it, onBack = { clipboardHistory = null }) { new -> clipboardHistory = new }
    return
  }
  val stats by com.pairup.app.ui.app.conn.stats.collectAsState()
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  androidx.compose.runtime.LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
      while (true) { com.pairup.app.ui.app.conn.requestStats(); kotlinx.coroutines.delay(3000) }
    }
  }
  fun open(key: String) = if (key == "pc_camera") takePcPhoto() else onOpen(key)
  val tabs by com.pairup.app.ui.app.prefs.mainTabs.collectAsState()
  val order by com.pairup.app.ui.app.prefs.moreOrder.collectAsState()
  val moreHidden by com.pairup.app.ui.app.prefs.moreHidden.collectAsState()
  var editHidden by remember { mutableStateOf(false) }
  var showStatsDetail by remember { mutableStateOf(false) }
  val shown = order.filter { it !in tabs && it !in moreHidden }
  fun moved(list: List<String>, from: Int, to: Int) = list.toMutableList().apply { add(to, removeAt(from)) }
  val scroll = rememberScrollState()
  LaunchedEffect(MoreNav.pending) {
    val key = MoreNav.pending ?: return@LaunchedEffect
    MoreNav.pending = null
    open(key)
  }
  Column(
    Modifier.fillMaxSize().verticalScroll(scroll).padding(Ui.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    val list by com.pairup.app.ui.app.prefs.moreList.collectAsState()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      val line = stats?.let { s ->
        listOfNotNull(
          "CPU ${s.cpu}%" + (s.cpuTemp?.let { " $it°C" } ?: ""),
          "RAM ${s.ramPercent}%",
          if (s.gpu != null || s.gpuTemp != null) {
            "GPU " + listOfNotNull(s.gpu?.let { "$it%" }, s.gpuTemp?.let { "$it°C" }).joinToString(" ")
          } else null,
          s.battery?.let { "BAT $it%" + if (s.charging) "+" else "" },
        ).joinToString("  ")
      }
      Text(
        line ?: "Tools",
        Modifier.weight(1f).clickable(enabled = stats != null) { showStatsDetail = !showStatsDetail },
        fontFamily = com.pairup.app.ui.dotFamily(),
        style = MaterialTheme.typography.titleMedium,
        maxLines = 1,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 16.sp),
      )
      androidx.compose.material3.IconButton(onClick = { ClickSound.play(ClickTone.SOFT); editHidden = true }) {
        Icon(
          if (moreHidden.isNotEmpty()) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
          "Show or hide tools",
          tint = if (moreHidden.isNotEmpty()) Jn.Red else Jn.White,
        )
      }
      androidx.compose.material3.IconButton(onClick = { ClickSound.play(ClickTone.SOFT); onEditTabs() }) {
        Icon(Icons.Filled.Edit, "Choose the main tabs", tint = Jn.White)
      }
      androidx.compose.material3.IconButton(onClick = {
        ClickSound.play(ClickTone.SOFT)
        com.pairup.app.ui.app.prefs.setMoreList(!list)
      }) {
        Icon(
          if (list) Icons.Filled.GridView else Icons.AutoMirrored.Filled.ViewList,
          if (list) "Show as grid" else "Show as list",
          tint = Jn.White,
        )
      }
    }
    if (showStatsDetail) {
      stats?.let { s ->
        Row(
          Modifier
            .fillMaxWidth()
            .neuRaised(Ui.KeyRadius, elevation = 3.dp, color = Jn.Card)
            .clip(RoundedCornerShape(Ui.KeyRadius))
            .clickable { showStatsDetail = false }
            .padding(horizontal = 12.dp, vertical = 10.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              "CPU: ${s.cpu}%${s.cpuTemp?.let { " ($it°C)" } ?: ""}",
              color = Jn.White,
              style = MaterialTheme.typography.labelMedium,
            )
            Text(
              "GPU: ${s.gpu?.let { "$it%" } ?: "N/A"}${s.gpuTemp?.let { " ($it°C)" } ?: ""}",
              color = Jn.White,
              style = MaterialTheme.typography.labelMedium,
            )
          }
          Column(verticalArrangement = Arrangement.spacedBy(2.dp), horizontalAlignment = Alignment.End) {
            val usedGb = "%.1f".format(s.ramUsedMb / 1024f)
            val totalGb = "%.0f".format(s.ramTotalMb / 1024f)
            Text("RAM: ${s.ramPercent}% ($usedGb/$totalGb GB)", color = Jn.White, style = MaterialTheme.typography.labelMedium)
            Text(
              s.battery?.let { "Battery: $it%${if (s.charging) " (charging)" else ""}" } ?: "Battery: AC",
              color = Jn.White,
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }
      }
    }
    val moveItem = { a: Int, b: Int ->
      com.pairup.app.ui.app.prefs.setMoreOrder(moved(shown, a, b) + tabs + moreHidden.filter { it !in tabs })
    }
    if (list) {
      ReorderableColumn(shown, onMove = moveItem, verticalArrangement = Arrangement.spacedBy(8.dp)) { _, key, dragging ->
        androidx.compose.runtime.key(key) {
          ToolRow(moreIcon(key), if (key == "pc_camera" && pcCameraBusy) "Taking a photo…" else com.pairup.app.data.Prefs.MORE_ITEM_LABELS[key] ?: key, dragging) { open(key) }
        }
      }
    } else {
      BentoMoreContent(
        shown = shown,
        pcCameraBusy = pcCameraBusy,
        onMoveSection = { section, from, to ->
          val full = order.toMutableList()
          val fromKey = section[from]
          val toKey = section[to]
          val a = full.indexOf(fromKey)
          val b = full.indexOf(toKey)
          if (a >= 0 && b >= 0) {
            full.add(b, full.removeAt(a))
            com.pairup.app.ui.app.prefs.setMoreOrder(full)
          }
        },
        onOpen = { open(it) },
      )
    }
  }
  if (editHidden) {
    val moreItems = order.filter { it !in tabs }
    androidx.compose.material3.AlertDialog(
      onDismissRequest = { editHidden = false },
      containerColor = Jn.Dialog,
      titleContentColor = Jn.White,
      title = { Text("Show or hide tools") },
      text = {
        Column(
          Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          moreItems.forEach { key ->
            val hidden = key in moreHidden
            val label = com.pairup.app.data.Prefs.MORE_ITEM_LABELS[key] ?: key
            Row(
              Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { com.pairup.app.ui.app.prefs.setMoreHidden(key, !hidden) }
                .padding(horizontal = 8.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(moreIcon(key), null, tint = if (hidden) Jn.Muted else Jn.White, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(12.dp))
              Text(label, color = if (hidden) Jn.Muted else Jn.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
              Icon(
                if (hidden) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                if (hidden) "Show $label" else "Hide $label",
                tint = if (hidden) Jn.Muted else Jn.White,
                modifier = Modifier.size(20.dp),
              )
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = { editHidden = false }) { Text("Done", color = Jn.White) }
      },
      dismissButton = {
        if (moreHidden.isNotEmpty()) {
          TextButton(onClick = { com.pairup.app.ui.app.prefs.resetMoreHidden() }) { Text("Reset", color = Jn.Red) }
        }
      },
    )
  }
  pcPhotoPreview?.let { img ->
    androidx.compose.material3.AlertDialog(
      onDismissRequest = { pcPhotoPreview = null },
      containerColor = Jn.Dialog,
      titleContentColor = Jn.White,
      title = { Text("PC camera") },
      text = {
        Image(
          bitmap = img,
          contentDescription = "PC camera photo",
          contentScale = androidx.compose.ui.layout.ContentScale.Fit,
          modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(img.width.toFloat() / img.height.coerceAtLeast(1).toFloat())
            .clip(RoundedCornerShape(10.dp)),
        )
      },
      confirmButton = {
        TextButton(onClick = { pcPhotoPreview = null; takePcPhoto() }) { Text("Retake", color = Jn.Red) }
      },
      dismissButton = {
        TextButton(onClick = { pcPhotoPreview = null }) { Text("Close", color = Jn.Muted) }
      },
    )
  }
}

/** The cards that open up in place; everything else is a tile. */
private val WIDE = setOf("media", "speaker", "clipboard")

/** Names short enough for a tile (the long ones are in Prefs.MORE_ITEM_LABELS). */
private val TILE_NAMES = mapOf(
  "touchpad" to "Touchpad", "keyboard" to "Keyboard", "screen" to "Display", "files" to "Files", com.pairup.app.ui.MORE_TAB to "More",
  "media" to "Media", "speaker" to "Speaker", "clipboard" to "Clipboard",
  "screenshot" to "Screenshot", "pc_camera" to "PC camera", "gamepad" to "Gamepad", "slides" to "Slides",
  "phone_storage" to "Phone files", "macros" to "Macros", "tasks" to "Tasks", "windows" to "Windows",
  "mixer" to "Mixer", "terminal" to "Terminal", "webcam" to "Webcam", "voice" to "Mic & voice", "chat" to "Chat",
)

internal fun toolName(key: String): String = TILE_NAMES[key] ?: key

private val CAPTURE_CONTROL_KEYS = listOf("screenshot", "pc_camera", "clipboard", "phone_storage", "webcam", "gamepad")
private val SYSTEM_PC_KEYS = listOf("terminal", "tasks", "windows", "mixer", "slides", "macros")
private val QUICK_CONTROL_KEYS = setOf("media", "speaker", "voice")

private val WORKSPACE_SUBTITLES = mapOf(
  "terminal" to "Shells & commands",
  "tasks" to "CPU & processes",
  "windows" to "Apps & desktop",
  "mixer" to "App volumes",
  "slides" to "Remote & laser",
  "macros" to "Key sequences",
)

@Composable
private fun BentoSectionLabel(text: String) {
  Text(
    text,
    style = MaterialTheme.typography.labelLarge,
    fontWeight = FontWeight.SemiBold,
    color = Jn.Muted,
    modifier = Modifier.padding(start = 2.dp, top = 4.dp),
  )
}

@Composable
private fun BentoMoreContent(
  shown: List<String>,
  pcCameraBusy: Boolean,
  onMoveSection: (section: List<String>, from: Int, to: Int) -> Unit,
  onOpen: (String) -> Unit,
) {
  val hasMedia = "media" in shown
  val hasSpeaker = "speaker" in shown
  val hasVoice = "voice" in shown
  // Respect the user's saved drag-and-drop order inside each Bento section.
  val captureTools = shown.filter { it in CAPTURE_CONTROL_KEYS }
  val systemTools = shown.filter { it in SYSTEM_PC_KEYS }
  val otherTools = shown.filter {
    it !in QUICK_CONTROL_KEYS && it !in CAPTURE_CONTROL_KEYS && it !in SYSTEM_PC_KEYS
  }

  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    if (hasMedia || hasSpeaker || hasVoice) {
      BentoSectionLabel("Quick controls")
      if (hasMedia) {
        BentoMediaCard(onOpen = { onOpen("media") })
      }
      if (hasSpeaker || hasVoice) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          if (hasSpeaker) {
            BentoSpeakerCard(Modifier.weight(1f), onOpen = { onOpen("speaker") })
          }
          if (hasVoice) {
            BentoVoiceCard(Modifier.weight(1f), onOpen = { onOpen("voice") })
          }
          if (hasSpeaker xor hasVoice) {
            Spacer(Modifier.weight(1f))
          }
        }
      }
    }

    if (captureTools.isNotEmpty()) {
      BentoSectionLabel("Capture & control")
      ReorderableBentoGrid(
        items = captureTools,
        columns = 3,
        itemHeight = 96.dp,
        onMove = { from, to -> onMoveSection(captureTools, from, to) },
        modifier = Modifier.fillMaxWidth(),
      ) { key, dragging ->
        BentoActionTile(
          icon = moreIcon(key),
          label = if (key == "pc_camera" && pcCameraBusy) "Taking…" else toolName(key),
          dragging = dragging,
          modifier = Modifier.fillMaxSize(),
          onClick = { onOpen(key) },
        )
      }
    }

    if (systemTools.isNotEmpty()) {
      BentoSectionLabel("PC & system")
      ReorderableBentoGrid(
        items = systemTools,
        columns = 2,
        itemHeight = 64.dp,
        onMove = { from, to -> onMoveSection(systemTools, from, to) },
        modifier = Modifier.fillMaxWidth(),
      ) { key, dragging ->
        BentoWorkspaceCard(
          icon = moreIcon(key),
          title = toolName(key),
          subtitle = WORKSPACE_SUBTITLES[key] ?: "",
          dragging = dragging,
          modifier = Modifier.fillMaxSize(),
          onClick = { onOpen(key) },
        )
      }
    }

    if (otherTools.isNotEmpty()) {
      BentoSectionLabel("Other")
      ReorderableBentoGrid(
        items = otherTools,
        columns = 3,
        itemHeight = 96.dp,
        onMove = { from, to -> onMoveSection(otherTools, from, to) },
        modifier = Modifier.fillMaxWidth(),
      ) { key, dragging ->
        BentoActionTile(
          icon = moreIcon(key),
          label = toolName(key),
          dragging = dragging,
          modifier = Modifier.fillMaxSize(),
          onClick = { onOpen(key) },
        )
      }
    }
  }
}

@Composable
private fun BentoSurface(
  modifier: Modifier = Modifier,
  radius: Int = 20,
  dragging: Boolean = false,
  onClick: (() -> Unit)? = null,
  content: @Composable () -> Unit,
) {
  val shape = RoundedCornerShape(radius.dp)
  val view = LocalView.current
  var center by remember { mutableStateOf<Offset?>(null) }
  Box(
    modifier
      .onGloballyPositioned { coords ->
        val pos = coords.positionInRoot()
        center = Offset(pos.x + coords.size.width / 2f, pos.y + coords.size.height / 2f)
      }
      .clip(shape)
      .background(if (dragging) Jn.Raised else Jn.Card)
      .border(if (dragging) 1.5.dp else 1.dp, if (dragging) Jn.Red else Jn.Border, shape)
      .then(
        if (onClick != null) Modifier.clickable {
          center?.let { c ->
            val w = view.width.coerceAtLeast(1).toFloat()
            val h = view.height.coerceAtLeast(1).toFloat()
            MoreNav.tapOrigin = TransformOrigin(
              (c.x / w).coerceIn(0.08f, 0.92f),
              (c.y / h).coerceIn(0.08f, 0.92f),
            )
          }
          onClick()
        } else Modifier,
      ),
  ) {
    content()
  }
}

@Composable
private fun BentoMediaCard(onOpen: () -> Unit) {
  val conn = com.pairup.app.ui.app.conn
  val media by conn.media.collectAsState()
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  val scope = rememberCoroutineScope()
  var draggingVolume by remember { mutableStateOf(false) }
  var sliderVolume by remember { mutableFloatStateOf((media?.volume ?: 50).toFloat()) }
  var optimisticPlaying by remember { mutableStateOf<Boolean?>(null) }

  LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
      while (true) {
        conn.requestMediaInfo()
        kotlinx.coroutines.delay(1500)
      }
    }
  }
  LaunchedEffect(media) { optimisticPlaying = null }
  LaunchedEffect(media?.volume, draggingVolume) {
    if (!draggingVolume) media?.volume?.let { sliderVolume = it.toFloat().coerceIn(0f, 100f) }
  }

  val playing = optimisticPlaying ?: (media?.playing == true)
  val title = media?.title?.takeIf { it.isNotBlank() } ?: "Media"
  val artist = media?.artist?.takeIf { it.isNotBlank() } ?: if (playing) "Playing on PC" else "Nothing playing"

  fun sendMediaKey(vk: Int) {
    ClickSound.play(ClickTone.ACTION)
    if (vk == com.pairup.app.data.Vk.PLAY_PAUSE) optimisticPlaying = !playing
    conn.tap(vk)
    scope.launch {
      kotlinx.coroutines.delay(150)
      conn.requestMediaInfo()
    }
  }

  BentoSurface(Modifier.fillMaxWidth(), radius = 20) {
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
          Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Jn.Red.copy(alpha = 0.14f)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Outlined.MusicNote, null, tint = Jn.Red, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
          Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(artist, style = MaterialTheme.typography.bodySmall, color = Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(6.dp))
        IconButton(onClick = { sendMediaKey(com.pairup.app.data.Vk.PREV_TRACK) }, modifier = Modifier.size(34.dp)) {
          Icon(Icons.Filled.SkipPrevious, "Previous", tint = Jn.White, modifier = Modifier.size(20.dp))
        }
        Box(
          Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(Jn.Red)
            .clickable { sendMediaKey(com.pairup.app.data.Vk.PLAY_PAUSE) },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            if (playing) "Pause" else "Play",
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(20.dp),
          )
        }
        IconButton(onClick = { sendMediaKey(com.pairup.app.data.Vk.NEXT_TRACK) }, modifier = Modifier.size(34.dp)) {
          Icon(Icons.Filled.SkipNext, "Next", tint = Jn.White, modifier = Modifier.size(20.dp))
        }
      }
      Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(Icons.AutoMirrored.Filled.VolumeUp, null, tint = Jn.Muted, modifier = Modifier.size(16.dp))
        Slider(
          value = sliderVolume,
          onValueChange = { draggingVolume = true; sliderVolume = it },
          onValueChangeFinished = {
            draggingVolume = false
            conn.setVolume(sliderVolume.toInt().coerceIn(0, 100))
            conn.requestMediaInfo()
          },
          valueRange = 0f..100f,
          modifier = Modifier.weight(1f).height(26.dp),
          colors = SliderDefaults.colors(
            thumbColor = Jn.Red,
            activeTrackColor = Jn.Red,
            inactiveTrackColor = Jn.Raised,
          ),
        )
        Text(
          "${sliderVolume.toInt()}%",
          fontFamily = com.pairup.app.ui.dotFamily(),
          style = MaterialTheme.typography.labelSmall,
          color = Jn.Muted,
        )
      }
    }
  }
}

@Composable
private fun BentoSpeakerCard(modifier: Modifier = Modifier, onOpen: () -> Unit) {
  val context = LocalContext.current
  val state by SpeakerService.state.collectAsState()
  val on = state is SpeakerState.Playing || state is SpeakerState.Connecting
  val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { SpeakerService.start(context) }
  fun toggle(v: Boolean) {
    ClickSound.play(ClickTone.SOFT)
    if (!v) return SpeakerService.stop(context)
    if (Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else SpeakerService.start(context)
  }
  val status = when (val s = state) {
    SpeakerState.Off -> "Off"
    SpeakerState.Connecting -> "Connecting…"
    is SpeakerState.Playing -> "Playing"
    is SpeakerState.Error -> s.message
  }
  BentoSurface(modifier, radius = 20, onClick = onOpen) {
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
          Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(Jn.Red.copy(alpha = if (on) 0.22f else 0.12f)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Filled.Speaker, null, tint = Jn.Red, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.weight(1f))
        Switch(
          checked = on,
          onCheckedChange = ::toggle,
          colors = androidx.compose.material3.SwitchDefaults.colors(
            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
            checkedTrackColor = Jn.Red,
            uncheckedThumbColor = Jn.Muted,
            uncheckedTrackColor = Jn.Raised,
            uncheckedBorderColor = Jn.Border,
          ),
        )
      }
      Column {
        Text("Speaker", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Jn.White, maxLines = 1)
        Text(
          status,
          style = MaterialTheme.typography.bodySmall,
          color = if (state is SpeakerState.Error) MaterialTheme.colorScheme.error else if (on) Jn.Red else Jn.Muted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun BentoVoiceCard(modifier: Modifier = Modifier, onOpen: () -> Unit) {
  val listening by VoiceService.listening.collectAsState()
  val talking by VoiceService.talking.collectAsState()
  val active = listening == VoiceState.On || listening == VoiceState.Connecting || talking == VoiceState.On || talking == VoiceState.Connecting
  val status = when {
    listening == VoiceState.On && talking == VoiceState.On -> "Listen & speak"
    listening == VoiceState.On || listening == VoiceState.Connecting -> "Listening…"
    talking == VoiceState.On || talking == VoiceState.Connecting -> "Speaking…"
    else -> "Ready"
  }
  BentoSurface(modifier, radius = 20, onClick = onOpen) {
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
          Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(Jn.Red.copy(alpha = if (active) 0.22f else 0.12f)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(moreIcon("voice"), null, tint = Jn.Red, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.weight(1f))
        Box(
          Modifier.size(10.dp).clip(CircleShape).background(if (active) Jn.Red else Jn.Border),
        )
      }
      Column {
        Text("Mic & voice", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Jn.White, maxLines = 1)
        Text(
          status,
          style = MaterialTheme.typography.bodySmall,
          color = if (active) Jn.Red else Jn.Muted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun BentoActionTile(
  icon: ImageVector,
  label: String,
  modifier: Modifier = Modifier,
  dragging: Boolean = false,
  onClick: () -> Unit,
) {
  BentoSurface(modifier, radius = 18, dragging = dragging, onClick = { ClickSound.play(ClickTone.SOFT); onClick() }) {
    Column(
      Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 12.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
      Box(
        Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(Jn.Red.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(icon, null, tint = Jn.Red, modifier = Modifier.size(20.dp))
      }
      androidx.compose.foundation.text.BasicText(
        label,
        style = androidx.compose.ui.text.TextStyle(color = Jn.White, fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
        maxLines = 1,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
      )
    }
  }
}

@Composable
private fun BentoWorkspaceCard(
  icon: ImageVector,
  title: String,
  subtitle: String,
  modifier: Modifier = Modifier,
  dragging: Boolean = false,
  onClick: () -> Unit,
) {
  BentoSurface(modifier, radius = 18, dragging = dragging, onClick = { ClickSound.play(ClickTone.SOFT); onClick() }) {
    Row(
      Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Box(
        Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(Jn.Raised),
        contentAlignment = Alignment.Center,
      ) {
        Icon(icon, null, tint = Jn.Red, modifier = Modifier.size(19.dp))
      }
      Column(Modifier.weight(1f)) {
        Text(
          title,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          color = Jn.White,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotEmpty()) {
          Text(
            subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = Jn.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }
}

/** One of the wide cards as a page of its own, when it is a main tab. */
@Composable
internal fun ToolCardPage(key: String, onBack: () -> Unit = {}) {
  // As a tab the clipboard is the page: both ways to copy on top, the PC's history below.
  if (key == "clipboard") { ClipboardTab(onBack); return }
  var history by remember { mutableStateOf<List<String>?>(null) }
  history?.let {
    ClipboardPage(it, onBack = { history = null }) { new -> history = new }
    return
  }
  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding)) {
    when (key) {
      "media" -> MediaCard()
      "speaker" -> SpeakerCard()
      "clipboard" -> ClipboardCard(onOpenHistory = { history = it })
    }
  }
}

/** The clipboard as a main tab: send or fetch the text, and the PC's history right under it. */
@Composable
private fun ClipboardTab(onBack: () -> Unit = {}) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val cm = remember(context) { context.getSystemService(ClipboardManager::class.java) }
  val initial = remember { MoreNav.clipboardHistory }
  var items by remember { mutableStateOf<List<String>>(initial ?: emptyList()) }
  var loaded by remember { mutableStateOf(initial != null) }
  var note by remember { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf(false) }
  fun load() {
    scope.launch {
      busy = true
      runCatching { withContext(Dispatchers.IO) { Streams.getPcClipboardHistory(context) } }
        .onSuccess { items = it; note = null; loaded = true }
        .onFailure { note = if (it is Streams.NotPaired) "Pair with a PC first." else "Can't reach the PC"; loaded = true }
      busy = false
    }
  }
  fun act(block: suspend () -> String) {
    scope.launch {
      busy = true
      note = runCatching { block() }.getOrElse { if (it is Streams.NotPaired) "Pair with a PC first." else "Can't reach the PC" }
      busy = false
    }
  }
  androidx.compose.runtime.LaunchedEffect(Unit) {
    if (initial != null) {
      MoreNav.clipboardHistory = null
    } else {
      load()
    }
  }
  Column(Modifier.fillMaxSize().background(Jn.Black)) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Ui.ScreenPadding).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(
        enabled = !busy, modifier = Modifier.weight(1f),
        onClick = {
          val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
          if (text.isNullOrEmpty()) note = "Phone clipboard is empty" else act {
            withContext(Dispatchers.IO) { Streams.setPcClipboard(context, text) }
            load()
            "Sent to the PC"
          }
        },
      ) { Text("Phone → PC") }
      OutlinedButton(
        enabled = !busy, modifier = Modifier.weight(1f),
        onClick = {
          act {
            val text = withContext(Dispatchers.IO) { Streams.getPcClipboard(context) }
            if (text.isEmpty()) "PC clipboard is empty" else {
              cm?.setPrimaryClip(ClipData.newPlainText("From PC", text))
              if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied from the PC", Toast.LENGTH_SHORT).show()
              "Copied to phone"
            }
          }
        },
      ) { Text("PC → Phone", maxLines = 1) }
    }
    note?.let { Note(it, Modifier.padding(horizontal = Ui.ScreenPadding, vertical = 6.dp)) }
    Box(Modifier.weight(1f).fillMaxWidth()) {
      if (!loaded && items.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
      } else {
        ClipboardHistoryScreen(
          items = items, onBack = onBack,
          onCopy = { entry ->
            ClickSound.play(ClickTone.SOFT)
            cm?.setPrimaryClip(ClipData.newPlainText("From PC", entry))
            Toast.makeText(context, "Copied to phone", Toast.LENGTH_SHORT).show()
          },
          onRefresh = ::load,
        )
      }
    }
  }
}

@Composable
internal fun ClipboardPage(items: List<String>, onBack: () -> Unit, usePageBar: Boolean = true, onNew: (List<String>) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val cm = remember(context) { context.getSystemService(ClipboardManager::class.java) }
  ClipboardHistoryScreen(
    items = items,
    onBack = onBack,
    usePageBar = usePageBar,
    onCopy = { entry ->
      ClickSound.play(ClickTone.SOFT)
      cm?.setPrimaryClip(ClipData.newPlainText("From PC", entry))
      Toast.makeText(context, "Copied to phone", Toast.LENGTH_SHORT).show()
    },
    onRefresh = {
      scope.launch {
        runCatching { withContext(Dispatchers.IO) { Streams.getPcClipboardHistory(context) } }.getOrNull()?.let(onNew)
      }
    },
  )
}

/** A page's icon: in the bar, on the More page and in the search. */
internal fun moreIcon(key: String): ImageVector = when (key) {
  "touchpad" -> Icons.Filled.Mouse
  "keyboard" -> Icons.Filled.Keyboard
  "screen" -> Icons.Filled.DesktopWindows
  "files" -> Icons.Filled.Folder
  com.pairup.app.ui.MORE_TAB -> Icons.Filled.GridView
  "screenshot" -> Icons.Filled.Screenshot
  "pc_camera" -> Icons.Filled.PhotoCamera
  "gamepad" -> Icons.Filled.SportsEsports
  "slides" -> Icons.Filled.Slideshow
  "media" -> Icons.Outlined.MusicNote
  "phone_storage" -> Icons.Filled.Smartphone
  "speaker" -> Icons.Filled.Speaker
  "clipboard" -> Icons.Filled.ContentPaste
  "macros" -> Icons.AutoMirrored.Filled.PlaylistPlay
  "tasks" -> ExtraScreens.TasksIcon
  "windows" -> ExtraScreens.WindowsIcon
  "mixer" -> ExtraScreens.MixerIcon
  "terminal" -> ExtraScreens.TerminalIcon
  "webcam" -> ExtraScreens.ProjectorIcon
  "chat" -> ExtraScreens.ChatIcon
  else -> ExtraScreens.VoiceIcon
}

@Composable
private fun Tile(icon: ImageVector, name: String, dragging: Boolean, onClick: () -> Unit) {
  Column(
    Modifier
      .fillMaxSize()
      .aspectRatio(1f)
      .neuRaised(Ui.KeyRadius, elevation = if (dragging) 8.dp else 4.dp, color = if (dragging) Jn.Raised else Jn.Card)
      .clip(RoundedCornerShape(Ui.KeyRadius))
      .clickable(onClick = onClick)
      .padding(horizontal = 4.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
  ) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
    androidx.compose.foundation.text.BasicText(
      name,
      style = androidx.compose.ui.text.TextStyle(color = Jn.White, fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
      maxLines = 1,
      autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
    )
  }
}

/** The same tool as a line of the list, with its whole name. */
@Composable
private fun ToolRow(icon: ImageVector, name: String, dragging: Boolean, onClick: () -> Unit) {
  Row(
    Modifier
      .fillMaxWidth()
      .height(52.dp)
      .neuRaised(Ui.KeyRadius, elevation = if (dragging) 8.dp else 4.dp, color = if (dragging) Jn.Raised else Jn.Card)
      .clip(RoundedCornerShape(Ui.KeyRadius))
      .clickable(onClick = onClick)
      .padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
    Text(name, color = Jn.White, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

@Composable
internal fun MediaCard(embedded: Boolean = false) {
  val conn = com.pairup.app.ui.app.conn
  val media by conn.media.collectAsState()
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  val scope = rememberCoroutineScope()
  var draggingVolume by remember { mutableStateOf(false) }
  var sliderVolume by remember { mutableFloatStateOf((media?.volume ?: 50).toFloat()) }
  var optimisticPlaying by remember { mutableStateOf<Boolean?>(null) }

  LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
      while (true) {
        conn.requestMediaInfo()
        kotlinx.coroutines.delay(1500)
      }
    }
  }
  LaunchedEffect(media) {
    optimisticPlaying = null
  }
  LaunchedEffect(media?.volume, draggingVolume) {
    if (!draggingVolume) {
      media?.volume?.let { sliderVolume = it.toFloat().coerceIn(0f, 100f) }
    }
  }

  val playing = optimisticPlaying ?: (media?.playing == true)

  fun sendMediaKey(vk: Int) {
    ClickSound.play(ClickTone.ACTION)
    if (vk == com.pairup.app.data.Vk.PLAY_PAUSE) {
      optimisticPlaying = !playing
    }
    conn.tap(vk)
    scope.launch {
      kotlinx.coroutines.delay(150)
      conn.requestMediaInfo()
    }
  }

  val title = media?.title?.takeIf { it.isNotBlank() } ?: "Media"
  val artist = media?.artist?.takeIf { it.isNotBlank() }
  // One line while nothing plays. It opens by itself with the music, stays a moment after a
  // pause (so Play is still there), and a tap on the line opens or closes it any time.
  var recent by remember { mutableStateOf(false) }
  var byHand by remember { mutableStateOf<Boolean?>(null) }
  LaunchedEffect(playing) {
    if (playing) recent = true else { kotlinx.coroutines.delay(20_000); recent = false }
    byHand = null
  }
  val open = if (embedded) true else (byHand ?: (playing || recent))

  val body: @Composable () -> Unit = {
    Column(
      Modifier.fillMaxWidth().animateContentSize().padding(if (embedded) 4.dp else 14.dp),
      verticalArrangement = Arrangement.spacedBy(if (embedded) 12.dp else 8.dp),
    ) {
      Row(Modifier.fillMaxWidth().then(if (embedded) Modifier else Modifier.clickable { byHand = !open }), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.MusicNote, null, tint = if (playing) Jn.Red else Jn.White, modifier = Modifier.size(if (embedded) 28.dp else 22.dp))
        Spacer(Modifier.size(if (embedded) 16.dp else 10.dp))
        Column(Modifier.weight(1f)) {
          Text(title, style = if (embedded) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
          if (embedded && artist != null) {
            Text(artist, style = MaterialTheme.typography.bodySmall, color = Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        if (!embedded && artist != null) {
          Spacer(Modifier.size(8.dp))
          Text(artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!open) {
          Spacer(Modifier.size(8.dp))
          Icon(
            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", tint = Jn.White,
            modifier = Modifier.clip(CircleShape).clickable { sendMediaKey(com.pairup.app.data.Vk.PLAY_PAUSE) }.padding(4.dp).size(22.dp),
          )
        }
      }
      if (!open) return@Column
      if (embedded) HorizontalDivider(color = Jn.Border)
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = { sendMediaKey(com.pairup.app.data.Vk.PREV_TRACK) }) {
          Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous", tint = Jn.White)
        }
        Box(
          modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(Jn.Red)
            .clickable { sendMediaKey(com.pairup.app.data.Vk.PLAY_PAUSE) },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (playing) "Pause" else "Play",
            tint = Color.White,
          )
        }
        IconButton(onClick = { sendMediaKey(com.pairup.app.data.Vk.NEXT_TRACK) }) {
          Icon(Icons.Filled.SkipNext, contentDescription = "Next", tint = Jn.White)
        }
      }
      if (embedded) HorizontalDivider(color = Jn.Border)
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = Jn.Muted, modifier = Modifier.size(18.dp))
        Slider(
          value = sliderVolume,
          onValueChange = {
            draggingVolume = true
            sliderVolume = it
          },
          onValueChangeFinished = {
            draggingVolume = false
            conn.setVolume(sliderVolume.toInt().coerceIn(0, 100))
            conn.requestMediaInfo()
          },
          valueRange = 0f..100f,
          modifier = Modifier.weight(1f),
          colors = SliderDefaults.colors(
            thumbColor = Jn.Red,
            activeTrackColor = Jn.Red,
            inactiveTrackColor = Jn.Raised,
          ),
        )
        Text(
          text = "${sliderVolume.toInt()}%",
          fontFamily = com.pairup.app.ui.dotFamily(),
          style = MaterialTheme.typography.bodySmall,
          color = Jn.Muted,
        )
      }
    }
  }
  if (embedded) body() else NeuCard(modifier = Modifier.fillMaxWidth()) { body() }
}

@Composable
internal fun SpeakerCard(embedded: Boolean = false) {
  val context = LocalContext.current
  val state by SpeakerService.state.collectAsState()
  val on = state is SpeakerState.Playing || state is SpeakerState.Connecting
  val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { SpeakerService.start(context) }
  fun toggle(v: Boolean) {
    if (!v) return SpeakerService.stop(context)
    if (Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else SpeakerService.start(context)
  }
  val sub = when (val s = state) {
    SpeakerState.Off -> null
    SpeakerState.Connecting -> "Connecting…"
    is SpeakerState.Playing -> "Playing"
    is SpeakerState.Error -> s.message
  }
  val body: @Composable () -> Unit = {
    Column(Modifier.fillMaxWidth().padding(horizontal = if (embedded) 4.dp else 14.dp, vertical = if (embedded) 6.dp else 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Speaker, null, tint = if (on) Jn.Red else if (embedded) Jn.White else MaterialTheme.colorScheme.primary, modifier = Modifier.size(if (embedded) 28.dp else 24.dp))
        Spacer(Modifier.size(if (embedded) 16.dp else 12.dp))
        Column(Modifier.weight(1f)) {
          Text("Phone as speaker", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Jn.White)
          val shownSub = sub ?: if (embedded) "Stream your PC's audio to this phone" else null
          if (shownSub != null) {
            Text(
              shownSub,
              style = MaterialTheme.typography.bodySmall,
              color = if (state is SpeakerState.Error) MaterialTheme.colorScheme.error else Jn.Muted,
              maxLines = if (embedded) 2 else 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        Spacer(Modifier.size(12.dp))
        Switch(checked = on, onCheckedChange = ::toggle)
      }
      // v1.4 A boost
      if (on) {
        if (embedded) HorizontalDivider(color = Jn.Border)
        SpeakerBoostPercent() // v1.4.1: real gain in %, see SpeakerGain.kt
      }
      // /v1.4 A boost
    }
  }
  if (embedded) body() else NeuCard(modifier = Modifier.fillMaxWidth()) { body() }
}

/**
 * Everything about files in one card (1.4.1 merged "PC files" into it): send phone files to the PC,
 * browse the PC's folders and download from them, and how files come from the PC by themselves.
 */
@Composable
internal fun ClipboardCard(onOpenHistory: (List<String>) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<String?>(null) }
  val cm = context.getSystemService(ClipboardManager::class.java)

  fun run(block: suspend () -> String) {
    busy = true
    scope.launch {
      result = runCatching { block() }.getOrElse {
        if (it is Streams.NotPaired) "Pair with a PC first." else "Can't reach the PC"
      }
      busy = false
    }
  }

  Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(
        enabled = !busy,
        modifier = Modifier.weight(1f),
        onClick = {
          val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
          if (text.isNullOrEmpty()) {
            result = "Phone clipboard is empty"
          } else run {
            withContext(Dispatchers.IO) { Streams.setPcClipboard(context, text) }
            "Sent to the PC"
          }
        },
      ) { Text("Phone → PC") }
      OutlinedButton(
        enabled = !busy,
        modifier = Modifier.weight(1f),
        onClick = {
          run {
            val text = withContext(Dispatchers.IO) { Streams.getPcClipboard(context) }
            if (text.isEmpty()) "PC clipboard is empty" else {
              cm?.setPrimaryClip(ClipData.newPlainText("From PC", text))
              if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied from the PC", Toast.LENGTH_SHORT).show()
              "Copied to phone"
            }
          }
        },
      ) { Text("PC → Phone", maxLines = 1) }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
      enabled = !busy,
      modifier = Modifier.fillMaxWidth(),
      onClick = {
        busy = true
        scope.launch {
          val list = runCatching { withContext(Dispatchers.IO) { Streams.getPcClipboardHistory(context) } }.getOrElse {
            result = if (it is Streams.NotPaired) "Pair with a PC first." else "Update Pair Up on the PC or check connection"
            null
          }
          if (list != null) {
            busy = false
            if (list.isEmpty()) result = "PC clipboard history is empty" else onOpenHistory(list)
          } else {
            busy = false
          }
        }
      },
    ) {
      if (busy) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
      }
      Text("View PC clipboard history")
    }
    result?.let {
      Spacer(Modifier.height(8.dp))
      Note(it)
    }
  }
}

@Composable
private fun ClipboardHistoryScreen(
  items: List<String>,
  onBack: () -> Unit,
  onCopy: (String) -> Unit,
  onRefresh: () -> Unit,
  usePageBar: Boolean = true,
) {
  val pageBar = com.pairup.app.ui.LocalPageBar.current
  BackHandler(enabled = !usePageBar || !pageBar.isTab, onBack = onBack)
  var expandedIdx by remember { mutableStateOf<Int?>(null) }
  var query by remember { mutableStateOf("") }
  val filtered = remember(items, query) {
    val q = query.trim()
    if (q.isEmpty()) items.withIndex().toList()
    else items.withIndex().filter { it.value.contains(q, ignoreCase = true) }
  }
  if (usePageBar) androidx.compose.runtime.DisposableEffect(Unit) {
    pageBar.title = "Clipboard"
    pageBar.back = pageBar.leave(onBack)
    pageBar.action = null // Refresh sits in the search bar
    onDispose {
      pageBar.clear()
    }
  }

  WithSearchBar(
    Modifier.fillMaxSize().background(Jn.Black).imePadding(),
    bar = {
      SearchBar(query, { query = it }, "Search clipboard", Modifier.padding(horizontal = Ui.ScreenPadding, vertical = 6.dp)) {
        IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Jn.Red) }
      }
    },
  ) { place ->
    if (items.isEmpty()) {
      Box(place, contentAlignment = Alignment.Center) {
        Note("PC clipboard history is empty.")
      }
    } else if (filtered.isEmpty()) {
      Box(place, contentAlignment = Alignment.Center) {
        Note("No matching clipboard entries.")
      }
    } else {
      LazyColumn(
        modifier = place,
        contentPadding = PaddingValues(Ui.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        itemsIndexed(filtered, key = { _, pair -> "${pair.index}:${pair.value.hashCode()}" }) { _, (idx, entry) ->
          val expanded = expandedIdx == idx
          NeuCard(onClick = { onCopy(entry) }, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                  if (idx == 0) "#1 · Latest" else "#${idx + 1}",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = if (idx == 0) Jn.Red else Jn.Muted,
                  modifier = Modifier.weight(1f),
                )
                Text(
                  "${entry.length} chars",
                  style = MaterialTheme.typography.labelSmall,
                  color = Jn.Muted,
                )
                IconButton(onClick = { onCopy(entry) }, modifier = Modifier.size(32.dp)) {
                  Icon(Icons.Filled.ContentCopy, contentDescription = "Copy", tint = Jn.White, modifier = Modifier.size(16.dp))
                }
              }
              Text(
                entry,
                style = MaterialTheme.typography.bodyMedium,
                color = Jn.White,
                maxLines = if (expanded) Int.MAX_VALUE else 8,
                overflow = TextOverflow.Ellipsis,
              )
              if (entry.length > 220 || entry.count { it == '\n' } >= 7) {
                TextButton(
                  onClick = { expandedIdx = if (expanded) null else idx },
                  contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                ) {
                  Text(if (expanded) "Show less" else "Show full text", color = Jn.Red)
                }
              }
            }
          }
        }
      }
    }
  }
}

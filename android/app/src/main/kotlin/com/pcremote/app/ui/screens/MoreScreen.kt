package com.pcremote.app.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Monitor
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pcremote.app.SpeakerService
import com.pcremote.app.SpeakerState
import com.pcremote.app.data.TransferState
import com.pcremote.app.data.Transfers
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.ClickSound
import com.pcremote.app.ui.ClickTone
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.NeuCard
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.Ui
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MoreScreen(onGamepad: () -> Unit) {
  // Sub-pages drawn in the More tab's place (back arrow / back gesture returns here).
  var showSlides by rememberSaveable { mutableStateOf(false) }
  var showScreenshots by rememberSaveable { mutableStateOf(false) }
  var showStorage by rememberSaveable { mutableStateOf(false) }
  var storageInitialRoot by remember { mutableStateOf<com.pcremote.app.data.PhoneRoot?>(null) }
  var clipboardHistory by remember { mutableStateOf<List<String>?>(null) }
  LaunchedEffect(MoreNav.openPhonePictures) {
    if (MoreNav.openPhonePictures) {
      MoreNav.openPhonePictures = false
      storageInitialRoot = com.pcremote.app.data.PhoneRoot.PICTURES
      showStorage = true
    }
  }
  val inSub = showSlides || showScreenshots || showStorage || clipboardHistory != null
  LaunchedEffect(inSub) { MoreNav.inSubPage = inSub }
  LaunchedEffect(MoreNav.inSubPage) {
    if (!MoreNav.inSubPage) {
      showSlides = false
      showScreenshots = false
      showStorage = false
      clipboardHistory = null
    }
  }

  if (showSlides) {
    SlidesScreen(onBack = { showSlides = false })
    return
  }
  if (showScreenshots) {
    ScreenshotsGalleryScreen(onBack = { showScreenshots = false })
    return
  }
  if (showStorage) {
    PhoneStorageScreen(
      initialRoot = storageInitialRoot,
      onBack = { showStorage = false; storageInitialRoot = null },
    )
    return
  }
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
          com.pcremote.app.ui.screens.files.ViewerIo.decodeImage(bytes, 2_100_000L)?.asImageBitmap()
        }
        if (bmp != null) pcPhotoPreview = bmp
        else Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
      } else {
        Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
      }
    }
  }
  clipboardHistory?.let { items ->
    val cm = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    ClipboardHistoryScreen(
      items = items,
      onBack = { clipboardHistory = null },
      onCopy = { entry ->
        ClickSound.play(ClickTone.SOFT)
        cm?.setPrimaryClip(ClipData.newPlainText("From PC", entry))
        Toast.makeText(context, "Copied to phone", Toast.LENGTH_SHORT).show()
      },
      onRefresh = {
        scope.launch {
          val list = runCatching { withContext(Dispatchers.IO) { Streams.getPcClipboardHistory(context) } }.getOrNull()
          if (list != null) clipboardHistory = list
        }
      },
    )
    return
  }
  val stats by com.pcremote.app.ui.app.conn.stats.collectAsState()
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  androidx.compose.runtime.LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
      while (true) { com.pcremote.app.ui.app.conn.requestStats(); kotlinx.coroutines.delay(3000) }
    }
  }
  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    stats?.let { s ->
      val line = listOfNotNull(
        "CPU ${s.cpu}%", "RAM ${s.ramPercent}%",
        s.gpu?.let { "GPU $it%" }, s.gpuTemp?.let { "$it°C" },
        s.battery?.let { "BAT $it%" + if (s.charging) "+" else "" },
      ).joinToString("   ")
      Text(line, fontFamily = com.pcremote.app.ui.dotFamily(), style = MaterialTheme.typography.titleMedium)
    }
    val moreOrder by com.pcremote.app.ui.app.prefs.moreOrder.collectAsState()
    moreOrder.forEach { key ->
      when (key) {
        "screenshot" -> OpenCard(Icons.Filled.Screenshot, "Take screenshot", "") {
          scope.launch { Transfers.screenshot(context) }
        }
        "pc_camera" -> OpenCard(
          Icons.Filled.PhotoCamera,
          if (pcCameraBusy) "Capturing PC camera…" else "PC camera",
          "",
        ) { takePcPhoto() }
        "gamepad" -> OpenCard(Icons.Filled.SportsEsports, "Gamepad", "", onGamepad)
        "slides" -> OpenCard(Icons.Filled.Slideshow, "Slides & laser", "") { showSlides = true }
        "media" -> MediaCard()
        "phone_storage" -> OpenCard(Icons.Filled.Folder, "Phone storage", "") { showStorage = true }
        "speaker" -> SpeakerCard()
        "clipboard" -> ClipboardCard(onOpenHistory = { clipboardHistory = it })
        "macros" -> V14aMoreEntries()
        "tasks" -> OpenCard(com.pcremote.app.tasks.ExtraScreens.TasksIcon, "Task manager", "") {
          com.pcremote.app.tasks.ExtraScreens.show(com.pcremote.app.tasks.ExtraScreen.TASKS)
        }
        "windows" -> OpenCard(com.pcremote.app.tasks.ExtraScreens.WindowsIcon, "Windows & apps", "") {
          com.pcremote.app.tasks.ExtraScreens.show(com.pcremote.app.tasks.ExtraScreen.WINDOWS)
        }
        "mixer" -> OpenCard(com.pcremote.app.tasks.ExtraScreens.MixerIcon, "Volume mixer", "") {
          com.pcremote.app.tasks.ExtraScreens.show(com.pcremote.app.tasks.ExtraScreen.MIXER)
        }
        "terminal" -> OpenCard(com.pcremote.app.tasks.ExtraScreens.TerminalIcon, "Terminal", "") {
          com.pcremote.app.tasks.ExtraScreens.show(com.pcremote.app.tasks.ExtraScreen.TERMINAL)
        }
        "webcam" -> OpenCard(com.pcremote.app.tasks.ExtraScreens.ProjectorIcon, "Webcam", "") {
          com.pcremote.app.tasks.ExtraScreens.show(com.pcremote.app.tasks.ExtraScreen.PROJECTOR)
        }
        "notifications" -> OpenCard(com.pcremote.app.tasks.ExtraScreens.NotificationsIcon, "Notifications to PC", "") {
          com.pcremote.app.tasks.ExtraScreens.show(com.pcremote.app.tasks.ExtraScreen.NOTIFICATIONS)
        }
      }
    }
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

@Composable
private fun OpenCard(icon: ImageVector, title: String, subtitle: String = "", onClick: () -> Unit) {
  NeuCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
      Spacer(Modifier.size(16.dp))
      Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (subtitle.isNotEmpty()) {
          Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
  }
}

@Composable
private fun FeatureCard(icon: ImageVector, title: String, subtitle: String, trailing: (@Composable () -> Unit)? = null, body: @Composable () -> Unit) {
  NeuCard(modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
          Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        trailing?.invoke()
      }
      body()
    }
  }
}

@Composable
private fun MediaCard() {
  val conn = com.pcremote.app.ui.app.conn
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
    if (vk == com.pcremote.app.data.Vk.PLAY_PAUSE) {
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
  val open = byHand ?: (playing || recent)

  NeuCard(modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().animateContentSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(Modifier.fillMaxWidth().clickable { byHand = !open }, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.MusicNote, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.size(10.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (artist != null) {
          Spacer(Modifier.size(8.dp))
          Text(artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!open) {
          Spacer(Modifier.size(8.dp))
          Icon(
            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", tint = Jn.White,
            modifier = Modifier.clip(CircleShape).clickable { sendMediaKey(com.pcremote.app.data.Vk.PLAY_PAUSE) }.padding(4.dp).size(22.dp),
          )
        }
      }
      if (!open) return@Column
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = { sendMediaKey(com.pcremote.app.data.Vk.PREV_TRACK) }) {
          Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous", tint = Jn.White)
        }
        Box(
          modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(Jn.Red)
            .clickable { sendMediaKey(com.pcremote.app.data.Vk.PLAY_PAUSE) },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (playing) "Pause" else "Play",
            tint = Color.White,
          )
        }
        IconButton(onClick = { sendMediaKey(com.pcremote.app.data.Vk.NEXT_TRACK) }) {
          Icon(Icons.Filled.SkipNext, contentDescription = "Next", tint = Jn.White)
        }
      }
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
          fontFamily = com.pcremote.app.ui.dotFamily(),
          style = MaterialTheme.typography.bodySmall,
          color = Jn.Muted,
        )
      }
    }
  }
}

@Composable
private fun SpeakerCard() {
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
  NeuCard(modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Speaker, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
          Text("Phone as speaker", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          if (sub != null) {
            Text(
              sub,
              style = MaterialTheme.typography.bodySmall,
              color = if (state is SpeakerState.Error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        Switch(checked = on, onCheckedChange = ::toggle)
      }
      // v1.4 A boost
      if (on) SpeakerBoostPercent() // v1.4.1: real gain in %, see SpeakerGain.kt
      // /v1.4 A boost
    }
  }
}

/**
 * Everything about files in one card (1.4.1 merged "PC files" into it): send phone files to the PC,
 * browse the PC's folders and download from them, and how files come from the PC by themselves.
 */
@Composable
private fun ClipboardCard(onOpenHistory: (List<String>) -> Unit) {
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
          com.pcremote.app.ui.screens.files.ViewerIo.decodeImage(bytes, 2_100_000L)?.asImageBitmap()
        }
        if (bmp != null) pcPhotoPreview = bmp
        else Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
      } else {
        Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
      }
    }
  }
  var busy by remember { mutableStateOf(false) }
  var expanded by remember { mutableStateOf(false) }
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

  NeuCard(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.ContentPaste, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.size(16.dp))
        Text("Clipboard", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
      }
      AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(spring(stiffness = Spring.StiffnessMediumLow)),
        exit = shrinkVertically(spring(stiffness = Spring.StiffnessMedium)) + fadeOut(spring(stiffness = Spring.StiffnessMedium)),
      ) {
        Column {
          Spacer(Modifier.height(12.dp))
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
                  result = if (it is Streams.NotPaired) "Pair with a PC first." else "Update PC Remote on the PC or check connection"
                  null
                }
                if (list != null) {
                  if (list.isEmpty()) result = "PC clipboard history is empty" else onOpenHistory(list)
                }
                busy = false
              }
            },
          ) { Text("View PC clipboard history") }
          if (busy) {
            Spacer(Modifier.height(8.dp))
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
          }
          result?.let {
            Spacer(Modifier.height(8.dp))
            Note(it)
          }
        }
      }
    }
  }
}

@Composable
private fun ClipboardHistoryScreen(
  items: List<String>,
  onBack: () -> Unit,
  onCopy: (String) -> Unit,
  onRefresh: () -> Unit,
) {
  BackHandler(onBack = onBack)
  var expandedIdx by remember { mutableStateOf<Int?>(null) }
  var query by remember { mutableStateOf("") }
  val filtered = remember(items, query) {
    val q = query.trim()
    if (q.isEmpty()) items.withIndex().toList()
    else items.withIndex().filter { it.value.contains(q, ignoreCase = true) }
  }
  androidx.compose.runtime.DisposableEffect(Unit) {
    MoreNav.subTitle = "Clipboard"
    MoreNav.subBack = onBack
    MoreNav.subAction = {
      IconButton(onClick = onRefresh) {
        Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Jn.Red)
      }
    }
    onDispose {
      MoreNav.subTitle = null
      MoreNav.subBack = null
      MoreNav.subAction = null
    }
  }

  Column(Modifier.fillMaxSize().background(Jn.Black)) {
    if (items.isNotEmpty()) {
      OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        singleLine = true,
        placeholder = { Text("Search clipboard…") },
        leadingIcon = { Icon(Icons.Filled.Search, null, tint = Jn.Muted) },
        trailingIcon = {
          if (query.isNotEmpty()) {
            IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear", tint = Jn.Muted) }
          }
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = Ui.ScreenPadding, vertical = 6.dp),
      )
    }
    if (items.isEmpty()) {
      Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Note("PC clipboard history is empty.")
      }
    } else if (filtered.isEmpty()) {
      Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Note("No matching clipboard entries.")
      }
    } else {
      LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(Ui.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        itemsIndexed(filtered, key = { _, pair -> pair.index }) { _, (idx, entry) ->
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

package com.pairup.app.chat

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.pairup.app.ui.Jn
import com.pairup.app.ui.LeaveHandler
import com.pairup.app.ui.PageBack
import com.pairup.app.ui.PageTitle
import com.pairup.app.ui.app
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Chat with the PC and with AI tools that work at it: text, links, pictures, videos, sound and files. */
@Composable
fun ChatScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  LeaveHandler(onBack)
  DisposableEffect(Unit) {
    ChatClient.acquire(context)
    onDispose { ChatClient.release() }
  }
  val allMessages by ChatClient.messages.collectAsState()
  val hidden by ChatClient.hidden.collectAsState()
  val messages = remember(allMessages, hidden) { allMessages.filter { it.id !in hidden } }
  val outgoing by ChatClient.outgoing.collectAsState()
  val link by ChatClient.link.collectAsState()
  val problem by ChatClient.problem.collectAsState()
  val pc = app.prefs.pc.collectAsState().value?.name ?: "PC"
  val list = rememberLazyListState()
  var draft by remember { mutableStateOf("") }
  val recorder = remember { VoiceRecorder(context) }
  var recording by remember { mutableStateOf(false) }
  var seconds by remember { mutableStateOf(0) }
  DisposableEffect(Unit) { onDispose { recorder.cancel() } }

  LaunchedEffect(problem) {
    problem?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); ChatClient.clearProblem() }
  }
  val total = messages.size + outgoing.size
  LaunchedEffect(total) { if (total > 0) list.animateScrollToItem(total - 1) }
  LaunchedEffect(recording) {
    seconds = 0
    while (recording) { delay(1000); seconds++ }
  }

  val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
    uris.forEach { ChatClient.sendUri(context, it) }
  }
  fun startRecording() {
    if (recorder.start()) recording = true else Toast.makeText(context, "Can't record now", Toast.LENGTH_SHORT).show()
  }
  val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
    if (ok) startRecording() else Toast.makeText(context, "Without the microphone there are no voice messages. Allow it in Android's app settings.", Toast.LENGTH_LONG).show()
  }
  fun toggleRecording() {
    if (recording) {
      recording = false
      recorder.stop()?.let { (f, ms) -> if (ms >= 500) ChatClient.sendFile(f, "voice-message.m4a", "audio/mp4", ms) }
    } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
    else askMic.launch(Manifest.permission.RECORD_AUDIO)
  }

  Column(Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding()) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      PageBack(onBack)
      PageTitle("Chat with $pc")
      Box(Modifier.size(9.dp).clip(CircleShape).background(if (link == ChatLink.On) Jn.Red else Jn.Muted))
      Spacer(Modifier.size(8.dp))
      Text(if (link == ChatLink.On) "Connected" else "Connecting", style = MaterialTheme.typography.labelMedium, color = Jn.Muted)
    }
    if (messages.isEmpty() && outgoing.isEmpty()) {
      Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text("No messages yet", color = Jn.Muted, style = MaterialTheme.typography.bodyMedium)
      }
    } else {
      LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        itemsIndexed(messages, key = { _, m -> m.id }) { i, m ->
          val prev = messages.getOrNull(i - 1)
          val showSender = prev == null || prev.from != m.from || (m.from != "phone" && prev.who != m.who)
          Bubble(m, showSender = showSender)
        }
        items(outgoing, key = { "o${it.cid}" }) { Sending(it) }
      }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
      if (recording) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(Jn.Red))
        Text("Recording  ${seconds / 60}:${"%02d".format(seconds % 60)}", color = Jn.White, modifier = Modifier.weight(1f).padding(start = 10.dp, bottom = 12.dp))
        IconButton(onClick = { recording = false; recorder.cancel() }) { Icon(Icons.Filled.Close, "Cancel recording", tint = Jn.Muted) }
        IconButton(onClick = ::toggleRecording) { Icon(Icons.Filled.Stop, "Send recording", tint = Jn.Red) }
      } else {
        IconButton(onClick = { pick.launch("*/*") }) { Icon(Icons.Filled.AttachFile, "Send a file", tint = Jn.White) }
        Box(
          Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).background(Jn.Card).border(1.dp, Jn.Border, RoundedCornerShape(20.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
          if (draft.isEmpty()) Text("Message", color = Jn.Muted)
          BasicTextField(
            value = draft, onValueChange = { draft = it }, maxLines = 5,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Jn.White),
            cursorBrush = SolidColor(Jn.Red),
            keyboardOptions = KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Message" },
          )
        }
        if (draft.isBlank()) {
          IconButton(onClick = ::toggleRecording) { Icon(Icons.Filled.Mic, "Record a voice message", tint = Jn.White) }
        } else {
          IconButton(onClick = { ChatClient.sendText(draft); draft = "" }) { Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = Jn.Red) }
        }
      }
    }
  }
}

private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

@Composable
private fun Sending(o: Outgoing) {
  Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
    Column(
      Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp)).background(Jn.Raised).clickable(enabled = o.failed != null) { ChatClient.dismiss(o.cid) }.padding(12.dp),
    ) {
      Text(if (o.kind == "text") o.text else "${o.name}", color = Jn.White, style = MaterialTheme.typography.bodyMedium)
      if (o.failed != null) Text("Not sent: ${o.failed}. Tap to remove.", color = Jn.Red, style = MaterialTheme.typography.labelSmall)
      else if (o.kind == "text") Text("Waiting for the PC", color = Jn.Muted, style = MaterialTheme.typography.labelSmall)
      else LinearProgressIndicator(progress = { o.progress }, modifier = Modifier.padding(top = 8.dp).fillMaxWidth(), color = Jn.Red, trackColor = Jn.Card)
    }
  }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: ChatMsg, showSender: Boolean) {
  val context = LocalContext.current
  val clipboard = LocalClipboardManager.current
  val scope = rememberCoroutineScope()
  val mine = m.from == "phone"
  var menu by remember { mutableStateOf(false) }
  val timeText = timeFormat.format(Date(m.ts)) + if (m.dur > 0) "  /  ${m.dur / 60000}:${"%02d".format(m.dur / 1000 % 60)}" else ""
  Column(
    Modifier.fillMaxWidth().padding(top = if (showSender) 5.dp else 0.dp),
    horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
  ) {
    Box {
      Column(
        Modifier
          .widthIn(max = 300.dp)
          .clip(RoundedCornerShape(14.dp))
          .background(if (mine) Jn.Raised else Jn.Card)
          .border(1.dp, if (mine) Jn.Red else Jn.Border, RoundedCornerShape(14.dp))
          .combinedClickable(onClick = {}, onLongClick = { menu = true })
          .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        if (!mine && showSender) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(m.who.ifEmpty { m.from }, color = Jn.Red, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
            if (m.from == "ai") {
              Spacer(Modifier.size(6.dp))
              Text("AI", color = Jn.Red, style = MaterialTheme.typography.labelSmall, modifier = Modifier.border(1.dp, Jn.Red, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp))
            }
          }
        }
        when (m.kind) {
          "image" -> ImagePart(m)
          "video" -> FileRow(m, Icons.Filled.Videocam, "Video")
          "audio" -> AudioPart(m)
          "file" -> FileRow(m, Icons.AutoMirrored.Filled.InsertDriveFile, null)
        }
        if (m.text.isNotEmpty()) Text(linked(m.text), color = Jn.White, style = MaterialTheme.typography.bodyMedium)
        Text(
          timeText,
          color = Jn.Muted,
          style = MaterialTheme.typography.labelSmall,
          fontSize = 10.sp,
          modifier = Modifier.align(Alignment.End),
        )
      }
      DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        if (m.text.isNotEmpty()) DropdownMenuItem(text = { Text("Copy text") }, onClick = { clipboard.setText(AnnotatedString(m.text)); menu = false })
        if (m.hasFile) DropdownMenuItem(text = { Text("Save to Downloads") }, onClick = {
          menu = false
          scope.launch { ChatClient.fetch(m)?.let { saveToDownloads(context, it, m) } }
        })
        DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; ChatClient.deleteWithUndo(m.id) })
      }
    }
  }
}

/** Text with its web addresses tappable. */
private fun linked(text: String): AnnotatedString = buildAnnotatedString {
  val re = Regex("https?://[^\\s]+[^\\s.,;:!?)\\]'\"]")
  var at = 0
  for (hit in re.findAll(text)) {
    append(text.substring(at, hit.range.first))
    withLink(LinkAnnotation.Url(hit.value, TextLinkStyles(SpanStyle(color = Jn.Red, textDecoration = TextDecoration.Underline)))) { append(hit.value) }
    at = hit.range.last + 1
  }
  append(text.substring(at))
}

@Composable
private fun ImagePart(m: ChatMsg) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val progress = ChatClient.downloads.collectAsState().value[m.id]
  val bitmap by produceState<Bitmap?>(null, m.id) {
    value = withContext(Dispatchers.IO) { ChatClient.fetch(m)?.let { decode(it, 900) } }
  }
  val b = bitmap
  if (b != null) {
    Image(
      b.asImageBitmap(), m.name, contentScale = ContentScale.Fit,
      modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { scope.launch { ChatClient.fetch(m)?.let { openFile(context, it, m) } } },
    )
  } else {
    Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(10.dp)).background(Jn.Raised), contentAlignment = Alignment.Center) {
      if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.padding(24.dp).fillMaxWidth(), color = Jn.Red, trackColor = Jn.Card)
      else Text(m.name, color = Jn.Muted, style = MaterialTheme.typography.labelMedium)
    }
  }
}

private fun decode(f: File, maxSide: Int): Bitmap? {
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeFile(f.path, bounds)
  var sample = 1
  while (bounds.outWidth / sample > maxSide * 2 || bounds.outHeight / sample > maxSide * 2) sample *= 2
  return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
}

@Composable
private fun FileRow(m: ChatMsg, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String?) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val progress = ChatClient.downloads.collectAsState().value[m.id]
  Row(
    Modifier.fillMaxWidth().clickable { scope.launch { ChatClient.fetch(m)?.let { openFile(context, it, m) } } },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = Jn.Red, modifier = Modifier.size(32.dp))
    Spacer(Modifier.size(10.dp))
    Column(Modifier.weight(1f, fill = false)) {
      Text(m.name, color = Jn.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2)
      Text(
        (label?.plus("  ") ?: "") + sizeText(m.size) + if (ChatClient.cached(m) == null && progress == null) "  tap to open" else "",
        color = Jn.Muted, style = MaterialTheme.typography.labelSmall,
      )
      if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.padding(top = 6.dp).fillMaxWidth(), color = Jn.Red, trackColor = Jn.Raised)
    }
  }
}

private fun sizeText(n: Long) = if (n >= 1 shl 20) "%.1f MB".format(n / 1048576.0) else "${(n / 1024).coerceAtLeast(1)} KB"

@Composable
private fun AudioPart(m: ChatMsg) {
  val scope = rememberCoroutineScope()
  val progress = ChatClient.downloads.collectAsState().value[m.id]
  var player by remember { mutableStateOf<MediaPlayer?>(null) }
  var playing by remember { mutableStateOf(false) }
  var at by remember { mutableStateOf(0f) }
  DisposableEffect(m.id) { onDispose { runCatching { player?.release() } } }
  LaunchedEffect(playing) {
    while (playing) {
      val p = player ?: break
      at = runCatching { p.currentPosition.toFloat() / p.duration.coerceAtLeast(1) }.getOrDefault(0f)
      delay(200)
    }
  }
  Row(Modifier.fillMaxWidth().widthIn(min = 220.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(
      onClick = {
        val p = player
        if (p != null) {
          if (playing) { p.pause(); playing = false } else { p.start(); playing = true }
        } else scope.launch {
          val f = ChatClient.fetch(m) ?: return@launch
          val mp = MediaPlayer()
          runCatching {
            mp.setDataSource(f.path)
            mp.setOnCompletionListener { playing = false; at = 0f; mp.seekTo(0) }
            mp.prepare()
            mp.start()
            player = mp; playing = true
          }.onFailure { mp.release() }
        }
      },
      modifier = Modifier.size(40.dp).clip(CircleShape).background(Jn.Red),
    ) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", tint = androidx.compose.ui.graphics.Color.White) }
    Spacer(Modifier.size(10.dp))
    Column(Modifier.weight(1f)) {
      LinearProgressIndicator(progress = { progress ?: at }, modifier = Modifier.fillMaxWidth(), color = Jn.Red, trackColor = Jn.Raised)
      Text(if (m.name.startsWith("voice")) "Voice message" else m.name, color = Jn.Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
    }
  }
}

private fun mimeOf(m: ChatMsg): String =
  m.mime.ifEmpty { MimeTypeMap.getSingleton().getMimeTypeFromExtension(m.name.substringAfterLast('.', "").lowercase()) ?: "*/*" }

private fun openFile(context: Context, f: File, m: ChatMsg) {
  runCatching {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.pcfiles", f)
    context.startActivity(
      Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeOf(m)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
    )
  }.onFailure { Toast.makeText(context, "No app on this phone opens that file", Toast.LENGTH_SHORT).show() }
}

private fun saveToDownloads(context: Context, f: File, m: ChatMsg) {
  if (Build.VERSION.SDK_INT < 29) {
    // Old Android needs a storage permission for this: hand the file to a share sheet instead.
    openFile(context, f, m)
    return
  }
  runCatching {
    val cv = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, m.name)
      put(MediaStore.Downloads.MIME_TYPE, mimeOf(m))
      put(MediaStore.Downloads.RELATIVE_PATH, "Download/Pair Up")
    }
    val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: error("no uri")
    context.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
    Toast.makeText(context, "Saved in Downloads/Pair Up", Toast.LENGTH_SHORT).show()
  }.onFailure { Toast.makeText(context, "Couldn't save it", Toast.LENGTH_SHORT).show() }
}

/** Records a voice message (AAC in an m4a file). */
private class VoiceRecorder(private val context: Context) {
  private var rec: MediaRecorder? = null
  private var file: File? = null
  private var t0 = 0L

  fun start(): Boolean {
    cancel()
    val f = File(context.cacheDir, "voice-${System.currentTimeMillis()}.m4a")
    @Suppress("DEPRECATION")
    val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
    return runCatching {
      r.setAudioSource(MediaRecorder.AudioSource.MIC)
      r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
      r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
      r.setAudioEncodingBitRate(64_000)
      r.setAudioSamplingRate(44_100)
      r.setOutputFile(f.path)
      r.prepare()
      r.start()
      rec = r; file = f; t0 = System.currentTimeMillis()
      true
    }.getOrElse { runCatching { r.release() }; false }
  }

  /** The finished file and how long it is, or null. */
  fun stop(): Pair<File, Long>? {
    val r = rec ?: return null
    rec = null
    val ms = System.currentTimeMillis() - t0
    val done = file
    file = null // from now on it belongs to the upload
    return runCatching { r.stop(); r.release(); done?.let { it to ms } }.getOrElse { runCatching { r.release() }; null }
  }

  fun cancel() {
    rec?.let { runCatching { it.stop() }; runCatching { it.release() } }
    rec = null
    file?.delete()
  }
}

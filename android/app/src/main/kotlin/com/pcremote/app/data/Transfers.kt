package com.pcremote.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.pcremote.app.TransferService
import com.pcremote.app.net.FileStreams
import com.pcremote.app.net.PhoneFileError
import com.pcremote.app.net.Proto
import com.pcremote.app.net.RemoteEntry
import com.pcremote.app.net.SpeedMeter
import com.pcremote.app.net.Streams
import com.pcremote.app.net.TransferControl
import com.pcremote.app.ui.screens.files.FileKinds
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How far a transfer is. [speed] in bytes per second, 0 = not known yet. */
data class TransferInfo(val done: Long, val total: Long, val speed: Long = 0, val waiting: Boolean = false) {
  val progress: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f

  /** "12.3 MB of 40.0 MB · 31 % · 3.1 MB/s · 9 s left" */
  fun line(): String = buildList {
    add("${FileKinds.formatSize(done)} of ${FileKinds.formatSize(total)}")
    if (total > 0) add("${(progress * 100).toInt()} %")
    if (waiting) add("waiting for the PC")
    else if (speed > 0) {
      add("${FileKinds.formatSize(speed)}/s")
      add("${duration((total - done).coerceAtLeast(0) / speed)} left")
    }
  }.joinToString(" · ")

  companion object {
    fun duration(seconds: Long): String = when {
      seconds < 60 -> "${seconds.coerceAtLeast(1)} s"
      seconds < 3600 -> "${seconds / 60} min" + if (seconds < 600 && seconds % 60 > 0) " ${seconds % 60} s" else ""
      else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
    }
  }
}

/** What the transfer card shows. */
sealed interface TransferState {
  data object Idle : TransferState
  data class Sending(val name: String, val index: Int, val count: Int, val info: TransferInfo) : TransferState {
    val progress get() = info.progress
  }
  /** [info] is null for quick things without details (a screenshot). */
  data class Receiving(val name: String, val index: Int = 1, val count: Int = 1, val info: TransferInfo? = null) : TransferState {
    val progress get() = info?.progress ?: 0f
  }
  data class Done(val message: String) : TransferState
  data class Failed(val message: String) : TransferState
}

/** A whole PC folder being saved to Downloads/PC Remote/<name> (see [Transfers.downloadPcFolder]). */
data class FolderDownload(
  val name: String,
  val phase: Phase,
  val filesTotal: Int = 0,
  val bytesTotal: Long = 0,
  val filesDone: Int = 0,
  val bytesDone: Long = 0,
  val current: String = "",
  /** Items that couldn't be read, as "sub/path/name (reason)". */
  val skipped: List<String> = emptyList(),
  val message: String = "",
  /** Free space on the phone when counted (-1 unknown); not enough = only Cancel is offered. */
  val freeBytes: Long = -1,
  val speed: Long = 0,
  val waiting: Boolean = false,
) {
  enum class Phase { SCANNING, CONFIRM, DOWNLOADING, DONE, FAILED, CANCELLED }
  val active get() = phase == Phase.SCANNING || phase == Phase.CONFIRM || phase == Phase.DOWNLOADING
  val enoughSpace get() = freeBytes < 0 || bytesTotal + SPACE_MARGIN <= freeBytes
  val info get() = TransferInfo(bytesDone, bytesTotal, speed, waiting)

  companion object {
    const val SPACE_MARGIN = 64L shl 20
  }
}

/**
 * Phone and PC file transfers. They run one after the other in the background, independent of any
 * screen: [TransferService] keeps them alive with the app closed, a lost connection only pauses
 * them ([FileStreams]), and only the user cancels them.
 */
object Transfers {
  private val _state = MutableStateFlow<TransferState>(TransferState.Idle)
  val state: StateFlow<TransferState> = _state.asStateFlow()

  /** How many more transfers wait for the running one. */
  private val _queued = MutableStateFlow(0)
  val queued: StateFlow<Int> = _queued.asStateFlow()

  /** A finished transfer, for its notification. */
  class Result(val ok: Boolean, val title: String, val text: String)
  private val _results = MutableSharedFlow<Result>(extraBufferCapacity = 16)
  val results: SharedFlow<Result> = _results.asSharedFlow()

  /** The PC folder an upload just went to ("" = Downloads\PC Remote), so an open browser can reload. */
  private val _uploadedTo = MutableSharedFlow<String>(extraBufferCapacity = 16)
  val uploadedTo: SharedFlow<String> = _uploadedTo.asSharedFlow()

  private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  /** One transfer on the wire at a time (the queue below and a folder download). */
  private val wire = Mutex()

  private class Work(val run: (TransferControl) -> Unit) { val ctl = TransferControl() }
  private val waiting = ArrayDeque<Work>()
  private var current: Work? = null
  private var draining = false

  /** Something is being transferred, counted or waits for its turn. */
  val isBusy: Boolean get() = synchronized(waiting) { draining } || _folder.value?.active == true

  private fun enqueue(context: Context, uris: List<Uri> = emptyList(), run: (TransferControl) -> Unit) {
    synchronized(waiting) {
      waiting.addLast(Work(run))
      _queued.value = waiting.size
      if (!draining) {
        draining = true
        bg.launch { drain() }
      }
    }
    TransferService.start(context, uris)
  }

  private suspend fun drain() {
    while (true) {
      val w = synchronized(waiting) {
        val next = waiting.removeFirstOrNull()
        current = next
        _queued.value = waiting.size
        if (next == null) draining = false
        next
      } ?: return
      wire.withLock { runCatching { w.run(w.ctl) } }
    }
  }

  /** Stops the transfer that is running now (the next one in the queue starts). */
  fun cancel() {
    val w = synchronized(waiting) { current }
    if (w != null) w.ctl.cancel() else cancelFolder()
  }

  private fun failed(title: String, message: String) {
    _state.value = TransferState.Failed(message)
    _results.tryEmit(Result(false, title, message))
  }

  private fun done(title: String, message: String) {
    _state.value = TransferState.Done(message)
    _results.tryEmit(Result(true, title, message))
  }

  /** Limits updates to 5 a second and works out the speed. */
  private class Ticker(val show: (TransferInfo) -> Unit) {
    private val meter = SpeedMeter()
    private var shownAt = 0L
    private var last = TransferInfo(0, 0)

    @Synchronized fun at(done: Long, total: Long) {
      val now = SystemClock.elapsedRealtime()
      if (now - shownAt < 200 && done < total && !last.waiting) return
      shownAt = now
      last = TransferInfo(done, total, meter.at(now, done))
      show(last)
    }

    @Synchronized fun waiting() {
      meter.reset()
      last = last.copy(speed = 0, waiting = true)
      show(last)
    }
  }

  // Phone to PC

  private fun describe(context: Context, uri: Uri): Pair<String, Long> {
    var name = uri.lastPathSegment ?: "file"
    var size = -1L
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
      if (c.moveToFirst()) {
        c.getString(0)?.let { name = it }
        if (!c.isNull(1)) size = c.getLong(1)
      }
    }
    return name to size
  }

  /** Sends files to [destDir] on the PC (or Downloads\PC Remote when null), in the background. */
  fun send(context: Context, uris: List<Uri>, destDir: String? = null) {
    val app = context.applicationContext
    val dest = destDir.orEmpty()
    enqueue(app, uris) { ctl ->
      var ok = 0
      var name = "files"
      try {
        for ((i, uri) in uris.withIndex()) {
          val (n, known) = try { describe(app, uri) } catch (e: Exception) { throw PhoneFileError("Can't read the file on the phone", e) }
          name = n
          fun open() = app.contentResolver.openInputStream(uri) ?: throw java.io.IOException("no data")
          // The size goes first; when the provider doesn't know it, count once.
          val size = if (known >= 0) known else try { open().use { count(it) } } catch (e: Exception) { throw PhoneFileError("Can't read $n on the phone", e) }
          val tick = Ticker { _state.value = TransferState.Sending(n, i + 1, uris.size, it) }
          tick.at(0, size)
          FileStreams.upload(app, n, size, dest, ctl, ::open, onWaiting = tick::waiting) { tick.at(it, size) }
          ok++
        }
        val where = dest.ifEmpty { "Downloads\\PC Remote" }
        done("Upload complete", if (ok == 1) "Sent $name to the PC: $where" else "$ok files sent to the PC: $where")
      } catch (e: Exception) {
        if (ctl.cancelled) _state.value = TransferState.Failed(if (ok > 0) "Cancelled. $ok files were sent." else "Cancelled")
        else failed("Upload failed", failText(e, name))
      } finally {
        if (ok > 0) _uploadedTo.tryEmit(dest)
      }
    }
  }

  private fun count(s: java.io.InputStream): Long {
    val buf = ByteArray(64 * 1024)
    var n = 0L
    while (true) {
      val r = s.read(buf)
      if (r < 0) return n
      n += r
    }
  }

  // PC to phone

  /** Downloads whatever the PC queued with "Send a file to phone…". */
  fun receive(context: Context) {
    val app = context.applicationContext
    enqueue(app) { ctl ->
      var n = 0
      try {
        while (true) {
          val list = FileStreams.outbox(app)
          if (list == null) { n = receiveOld(app, ctl); break }
          val f = list.firstOrNull() ?: break
          fetchToDownloads(app, f.path, f.path.substringAfterLast('\\').substringAfterLast('/'), ctl, n + 1, n + list.size)
          runCatching { FileStreams.outboxDone(app, f.path) }.onFailure { throw it }
          n++
        }
        if (n > 0) done("Files from the PC", if (n == 1) "Received a file in Downloads/PC Remote" else "Received $n files in Downloads/PC Remote")
      } catch (e: Exception) {
        if (ctl.cancelled) _state.value = TransferState.Failed("Cancelled. The files stay ready on the PC.")
        else failed("Download failed", failText(e, "the files from the PC"))
      }
    }
  }

  /** The queue of PCs before 1.8 (kind 4). */
  private fun receiveOld(context: Context, ctl: TransferControl): Int = Streams.openAnywhere(context, Proto.STREAM_DOWNLOAD).use { s ->
    ctl.use(s)
    s.setReadTimeout(30_000)
    val count = Streams.le(s.recv()).short.toInt() and 0xFFFF
    repeat(count) { i ->
      val head = Streams.le(s.recv())
      val name = String(ByteArray(head.short.toInt() and 0xFFFF).also { head.get(it) }, Charsets.UTF_8)
      val size = head.long
      val tick = Ticker { _state.value = TransferState.Receiving(name, i + 1, count, it) }
      saveDownload(context, segment(name)) { out ->
        var got = 0L
        while (got < size) {
          val chunk = s.recv()
          out.write(chunk)
          got += chunk.size
          tick.at(got, size)
        }
      }
    }
    count
  }

  private fun fetchToDownloads(context: Context, path: String, name: String, ctl: TransferControl, index: Int, count: Int) {
    val tick = Ticker { _state.value = TransferState.Receiving(name, index, count, it) }
    _state.value = TransferState.Receiving(name, index, count, TransferInfo(0, 0))
    saveDownload(context, segment(name)) { out ->
      FileStreams.download(context, path, out, ctl, onWaiting = tick::waiting, onHead = { size ->
        val free = freeSpace(context)
        if (free in 0..<size) throw PhoneFileError("Not enough space: $name has ${FileKinds.formatSize(size)}, the phone ${FileKinds.formatSize(free)} free")
      }, onProgress = tick::at)
    }
  }

  /** Downloads one file picked in the PC file browser into Downloads/PC Remote, in the background. */
  fun downloadPcFile(context: Context, entry: RemoteEntry) {
    val app = context.applicationContext
    enqueue(app) { ctl ->
      try {
        fetchToDownloads(app, entry.path, entry.name, ctl, 1, 1)
        done("Download complete", "Saved ${entry.name} in Downloads/PC Remote")
      } catch (e: Exception) {
        if (ctl.cancelled) _state.value = TransferState.Failed("Cancelled")
        else failed("Download failed", failText(e, entry.name))
      }
    }
  }

  /** Takes a full-resolution screenshot of the PC and saves it in the phone's Pictures/PC Remote. */
  suspend fun screenshot(context: Context): Boolean = withContext(Dispatchers.IO) {
    // Never writes over a running transfer's card.
    fun show(s: TransferState) { if (synchronized(waiting) { !draining }) _state.value = s }
    val (ok, msg) = try {
      show(TransferState.Receiving("Screenshot"))
      val png = Streams.screenshot(context)
      Gallery.savePng(context, Gallery.pngName("PC"), png)
      true to "Screenshot saved in Pictures/PC Remote"
    } catch (e: Exception) {
      false to failText(e, "the screenshot")
    }
    show(if (ok) TransferState.Done(msg) else TransferState.Failed(msg))
    withContext(Dispatchers.Main) {
      android.widget.Toast.makeText(context.applicationContext, msg, android.widget.Toast.LENGTH_SHORT).show()
    }
    ok
  }

  /**
   * Saves into the public Downloads/PC Remote folder (Android 10+), or the app's own Downloads folder on older phones.
   * [subDir] ("Photos/2024", already sanitised, "/"-separated) goes below PC Remote.
   */
  private fun saveDownload(context: Context, name: String, subDir: String = "", write: (FileOutputStream) -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PC Remote" + if (subDir.isEmpty()) "" else "/$subDir")
        put(MediaStore.Downloads.IS_PENDING, 1)
      }
      val resolver = context.contentResolver
      val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw PhoneFileError("The phone can't save in Downloads")
      try {
        val fd = resolver.openFileDescriptor(uri, "rw") ?: throw PhoneFileError("The phone can't save in Downloads")
        ParcelFileDescriptor.AutoCloseOutputStream(fd).use(write)
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
      } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
      }
    } else {
      val base = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "PC Remote")
      val dir = (if (subDir.isEmpty()) base else File(base, subDir)).apply { mkdirs() }
      var f = File(dir, name)
      if (f.exists()) {
        // Never overwrite (MediaStore renames on Android 10+; do the same here).
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
        var i = 1
        while (f.exists()) f = File(dir, "$stem (${i++})$ext")
      }
      try {
        FileOutputStream(f).use(write)
      } catch (e: Exception) {
        f.delete()
        throw e
      }
    }
  }

  private fun failText(e: Exception, what: String) = when (e) {
    is Streams.NotPaired -> "Pair with a PC first."
    is Streams.BrowsingOff -> "Files are turned off on the PC (tray menu, Settings)."
    is Streams.CantOpen -> "Can't read $what on the PC."
    is Streams.PcError -> e.message ?: "The PC couldn't do that"
    is PhoneFileError -> e.message ?: "The phone couldn't save it"
    is java.net.SocketTimeoutException, is java.net.ConnectException ->
      "Couldn't reach the PC. Check it's on and PC Remote is running, then try again."
    else -> "Lost the connection during $what. Try again."
  }

  fun clear() {
    if (synchronized(waiting) { !draining }) _state.value = TransferState.Idle
  }

  // Folder download

  /** Asks before more than this many bytes or files. */
  const val FOLDER_CONFIRM_BYTES = 2L shl 30
  const val FOLDER_CONFIRM_FILES = 2000
  /** Never more than this many files in one folder download, never deeper than [FOLDER_MAX_DEPTH]. */
  const val FOLDER_MAX_FILES = 100_000
  const val FOLDER_MAX_DEPTH = 48

  private val _folder = MutableStateFlow<FolderDownload?>(null)
  val folder: StateFlow<FolderDownload?> = _folder.asStateFlow()
  private var folderJob: Job? = null
  @Volatile private var folderCtl = TransferControl()
  @Volatile private var confirm: CompletableDeferred<Boolean>? = null

  /**
   * Downloads a whole PC folder (recursively, with the list stream) into the phone's
   * Downloads/PC Remote/<folder name>/, keeping subfolders. Unreadable items are skipped and listed
   * at the end. Waits for [confirmFolder] above 2 GB, 2000 files, or when the phone is short of space.
   */
  fun downloadPcFolder(context: Context, entry: RemoteEntry) {
    if (folderJob?.isActive == true) return
    val app = context.applicationContext
    val ctl = TransferControl()
    folderCtl = ctl
    _folder.value = FolderDownload(entry.name, FolderDownload.Phase.SCANNING)
    folderJob = bg.launch { runFolder(app, entry, ctl) }
    TransferService.start(app, emptyList())
  }

  fun confirmFolder(ok: Boolean) {
    confirm?.complete(ok)
  }

  fun cancelFolder() {
    folderCtl.cancel()
    confirm?.complete(false)
  }

  /** Hides a finished folder download card. */
  fun dismissFolder() {
    if (_folder.value?.active != true) _folder.value = null
  }

  private val badChars = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

  /** One safe path segment for the phone's Downloads folder. */
  private fun segment(name: String): String {
    val clean = name.replace(badChars, "_").trim().trimEnd('.', ' ').ifBlank { "_" }
    if (clean.length <= 100) return clean
    // Too long for some phones: shorten the name, keep what kind of file it is.
    val ext = clean.substringAfterLast('.', "").takeIf { it.length in 1..10 }?.let { ".$it" }.orEmpty()
    return clean.take(100 - ext.length) + ext
  }

  private fun freeSpace(context: Context): Long = runCatching {
    @Suppress("DEPRECATION")
    val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      Environment.getExternalStorageDirectory()
    } else {
      context.getExternalFilesDir(null) ?: context.filesDir
    }
    android.os.StatFs(dir.path).availableBytes
  }.getOrDefault(-1L)

  private class Item(val entry: RemoteEntry, val relDir: String)

  private suspend fun runFolder(context: Context, root: RemoteEntry, ctl: TransferControl) {
    val rootDir = segment(root.name)
    val items = ArrayList<Item>()
    val skipped = ArrayList<String>()
    var total = 0L
    var cur = FolderDownload(root.name, FolderDownload.Phase.SCANNING)
    fun show(f: FolderDownload) {
      cur = f
      _folder.value = f
    }
    try {
      // 1. Count everything (breadth first, one list stream per folder).
      val queue = ArrayDeque<Triple<String, String, Int>>()
      queue.add(Triple(root.path, "", 0))
      var lastShown = 0L
      while (queue.isNotEmpty()) {
        ctl.check()
        val (path, rel, depth) = queue.removeFirst()
        val list = try {
          listPatiently(context, path, ctl)
        } catch (e: Streams.CantOpen) {
          if (rel.isEmpty()) throw e
          skipped.add("$rel/ (can't open folder)")
          continue
        }
        for (e in list) {
          val childRel = if (rel.isEmpty()) segment(e.name) else rel + "/" + segment(e.name)
          if (e.dir) {
            if (depth + 1 > FOLDER_MAX_DEPTH) skipped.add("$childRel/ (too deep)")
            else queue.add(Triple(e.path, childRel, depth + 1))
          } else {
            items.add(Item(e, rel))
            total += e.size.coerceAtLeast(0)
          }
        }
        if (items.size > FOLDER_MAX_FILES) {
          val msg = "More than ${FOLDER_MAX_FILES / 1000}k files: too many to download as one folder. Open it and download smaller folders."
          show(cur.copy(phase = FolderDownload.Phase.FAILED, filesTotal = items.size, bytesTotal = total, message = msg))
          return
        }
        val now = System.currentTimeMillis()
        if (now - lastShown > 200) {
          lastShown = now
          show(cur.copy(filesTotal = items.size, bytesTotal = total, current = rel))
        }
      }
      if (items.isEmpty()) {
        val msg = if (skipped.isEmpty()) "The folder is empty: nothing to download." else "Nothing in this folder could be read."
        show(cur.copy(phase = FolderDownload.Phase.DONE, skipped = skipped.toList(), current = "", message = msg))
        return
      }

      // 2. Ask when it's big or the phone is short of space.
      val counted = cur.copy(filesTotal = items.size, bytesTotal = total, freeBytes = freeSpace(context), current = "", skipped = skipped.toList())
      if (total > FOLDER_CONFIRM_BYTES || items.size > FOLDER_CONFIRM_FILES || !counted.enoughSpace) {
        val d = CompletableDeferred<Boolean>()
        confirm = d
        show(counted.copy(phase = FolderDownload.Phase.CONFIRM))
        val ok = try { d.await() } finally { confirm = null }
        if (!ok || !counted.enoughSpace) throw Streams.Stopped("not confirmed")
      }

      // 3. Download one file at a time.
      wire.withLock {
        var done = 0
        var before = 0L
        val folderSkips = skipped.size
        show(counted.copy(phase = FolderDownload.Phase.DOWNLOADING))
        var name = ""
        val tick = Ticker { i -> show(cur.copy(filesDone = done, bytesDone = i.done, current = name, speed = i.speed, waiting = i.waiting)) }
        for (item in items) {
          ctl.check()
          name = item.entry.name
          val dir = if (item.relDir.isEmpty()) rootDir else "$rootDir/${item.relDir}"
          try {
            saveDownload(context, segment(name), dir) { out ->
              FileStreams.download(context, item.entry.path, out, ctl, onWaiting = tick::waiting) { got, _ -> tick.at(before + got, total) }
            }
          } catch (e: Streams.CantOpen) {
            skipped.add((if (item.relDir.isEmpty()) name else "${item.relDir}/$name") + " (can't read)")
          }
          done++
          before += item.entry.size.coerceAtLeast(0) // skipped files count too, so the bar ends full
          show(cur.copy(filesDone = done, skipped = skipped.toList()))
        }
        val saved = done - (skipped.size - folderSkips)
        val where = "Downloads/PC Remote/$rootDir"
        val msg = buildString {
          append(if (saved == 1) "Saved 1 file in $where" else "Saved $saved files in $where")
          if (skipped.isNotEmpty()) append(". ${skipped.size} skipped.")
        }
        show(cur.copy(phase = FolderDownload.Phase.DONE, filesDone = done, bytesDone = total, current = "", skipped = skipped.toList(), message = msg))
        _results.tryEmit(Result(true, "Folder downloaded", msg))
      }
    } catch (e: Exception) {
      if (ctl.cancelled || e is Streams.Stopped) {
        val msg = if (cur.phase == FolderDownload.Phase.DOWNLOADING) "Cancelled. Files already saved stay in Downloads/PC Remote/$rootDir." else "Cancelled."
        show(cur.copy(phase = FolderDownload.Phase.CANCELLED, current = "", skipped = skipped.toList(), message = msg))
        return
      }
      val msg = failText(e, root.name)
      show(cur.copy(phase = FolderDownload.Phase.FAILED, current = "", skipped = skipped.toList(), message = msg))
      _results.tryEmit(Result(false, "Folder download failed", msg))
    }
  }

  /** Lists a folder, trying again for about a minute when the connection drops. */
  private fun listPatiently(context: Context, path: String, ctl: TransferControl): List<RemoteEntry> {
    var tries = 0
    while (true) {
      try {
        return Streams.list(context, path)
      } catch (e: Exception) {
        ctl.check()
        if (!FileStreams.isNetwork(e) || ++tries > 12) throw e
        com.pcremote.app.App.instance.prefs.pc.value?.let { pc ->
          if (pc.relayId.isNotEmpty() && pc.relayUrl.isNotEmpty()) com.pcremote.app.net.RelayClient.await(pc.relayUrl, pc.relayId, 4_000)
        }
        Thread.sleep(700)
      }
    }
  }

  // v1.4 A

  /** Result of [pcPhoto]: [png] is null when it failed; [message] is for the card or a toast. */
  class PhotoResult(val png: ByteArray?, val message: String)

  /**
   * Takes a photo with the laptop's camera (the PC also keeps a copy in its Pictures\PC Remote)
   * and saves it in the phone's Pictures/PC Remote. Never throws.
   */
  suspend fun pcPhoto(context: Context): PhotoResult = withContext(Dispatchers.IO) { pcPhotoBlocking(context) }

  /** Blocking form of [pcPhoto] for background threads (widgets, ActionRunner). */
  fun pcPhotoBlocking(context: Context): PhotoResult = try {
    val png = Streams.pcPhoto(context)
    Gallery.savePng(context, Gallery.pngName("PC camera"), png)
    PhotoResult(png, "Photo saved in Pictures/PC Remote")
  } catch (e: Streams.CameraOff) {
    PhotoResult(null, "Camera photos are turned off on the PC (tray menu).")
  } catch (e: Streams.PcError) {
    PhotoResult(null, e.message ?: "The PC couldn't take a photo")
  } catch (e: Exception) {
    PhotoResult(null, failText(e, "the photo"))
  }
  // /v1.4 A
}

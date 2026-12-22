package com.pcremote.app.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import com.pcremote.app.net.Proto
import com.pcremote.app.net.Streams
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the Files card shows. */
sealed interface TransferState {
  data object Idle : TransferState
  data class Sending(val name: String, val index: Int, val count: Int, val progress: Float) : TransferState
  data class Receiving(val name: String, val progress: Float) : TransferState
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
) {
  enum class Phase { SCANNING, CONFIRM, DOWNLOADING, DONE, FAILED, CANCELLED }
  val active get() = phase == Phase.SCANNING || phase == Phase.CONFIRM || phase == Phase.DOWNLOADING
  val enoughSpace get() = freeBytes < 0 || bytesTotal + SPACE_MARGIN <= freeBytes

  companion object {
    const val SPACE_MARGIN = 64L shl 20
  }
}

/** Phone ↔ PC file transfer over the TCP side channel. One transfer at a time. */
object Transfers {
  private val _state = MutableStateFlow<TransferState>(TransferState.Idle)
  val state: StateFlow<TransferState> = _state.asStateFlow()
  private val lock = Mutex()
  private const val NOTIF_CH = "transfers"
  private const val NOTIF_ID = 47802
  private var lastNotifAt = 0L

  private fun notifyTransfer(context: Context, upload: Boolean, title: String, text: String, pct: Int, ongoing: Boolean) {
    runCatching {
      val now = SystemClock.uptimeMillis()
      if (ongoing && now - lastNotifAt < 400L) return
      lastNotifAt = now
      val nm = context.getSystemService(NotificationManager::class.java) ?: return
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(NOTIF_CH) == null) {
        nm.createNotificationChannel(NotificationChannel(NOTIF_CH, "File transfers", NotificationManager.IMPORTANCE_LOW))
      }
      val icon = when {
        !ongoing -> android.R.drawable.stat_sys_download_done
        upload -> android.R.drawable.stat_sys_upload
        else -> android.R.drawable.stat_sys_download
      }
      val b = NotificationCompat.Builder(context, NOTIF_CH)
        .setSmallIcon(icon)
        .setContentTitle(title)
        .setContentText(text)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setOngoing(ongoing)
        .setAutoCancel(!ongoing)
      if (ongoing) b.setProgress(100, pct.coerceIn(0, 100), false) else b.setProgress(0, 0, false)
      nm.notify(NOTIF_ID, b.build())
    }
  }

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

  /** Sends files to [destDir] on the PC (or Downloads\PC Remote when null). Returns true if all arrived. */
  suspend fun send(context: Context, uris: List<Uri>, destDir: String? = null): Boolean = withContext(Dispatchers.IO) {
    lock.withLock {
      var ok = 0
      val destBytes = destDir?.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
      for ((i, uri) in uris.withIndex()) {
        val (name, knownSize) = describe(context, uri)
        try {
          // Size must be sent first; when the provider doesn't know it, count it once.
          val size = if (knownSize >= 0) knownSize else context.contentResolver.openInputStream(uri)!!.use { it.skip(Long.MAX_VALUE) }
          Streams.open(context, Proto.STREAM_UPLOAD).use { s ->
            // Frame 1: name_len u16, name, size u64[, dest_len u16, dest_dir]. Then encrypted data frames.
            val nameBytes = name.toByteArray(Charsets.UTF_8).take(400).toByteArray()
            val extra = if (destBytes != null) 2 + destBytes.size else 0
            val bb = java.nio.ByteBuffer.allocate(2 + nameBytes.size + 8 + extra).order(java.nio.ByteOrder.LITTLE_ENDIAN)
              .putShort(nameBytes.size.toShort()).put(nameBytes).putLong(size)
            if (destBytes != null) bb.putShort(destBytes.size.toShort()).put(destBytes)
            s.send(bb.array())
            var sent = 0L
            var lastShown = 0L
            context.contentResolver.openInputStream(uri)!!.use { input ->
              val buf = ByteArray(256 * 1024)
              while (sent < size) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), size - sent).toInt())
                if (n < 0) break
                s.send(buf, 0, n)
                sent += n
                if (sent - lastShown > 256 * 1024 || sent == size) {
                  lastShown = sent
                  val prog = if (size > 0) sent.toFloat() / size else 1f
                  _state.value = TransferState.Sending(name, i + 1, uris.size, prog)
                  notifyTransfer(context, true, "Sending (${i + 1}/${uris.size})", name, (prog * 100).toInt(), true)
                }
              }
            }
            val ack = s.recv().firstOrNull()?.toInt() ?: -1
            if (ack == 0xFF.toByte().toInt()) throw Streams.BrowsingOff()
            if (ack != 0) throw java.io.IOException("PC didn't confirm")
          }
          ok++
        } catch (e: Exception) {
          val msg = failText(e, name)
          _state.value = TransferState.Failed(msg)
          notifyTransfer(context, true, "Upload failed", msg, 0, false)
          return@withContext false
        }
      }
      val where = destDir?.takeIf { it.isNotEmpty() } ?: "Downloads\\PC Remote"
      val doneMsg = if (ok == 1) "Sent to the PC: $where" else "$ok files sent to the PC: $where"
      _state.value = TransferState.Done(doneMsg)
      notifyTransfer(context, true, "Upload complete", doneMsg, 100, false)
      true
    }
  }

  /** Downloads whatever the PC queued with "Send a file to the phone…". Returns the count. */
  suspend fun receive(context: Context): Int = withContext(Dispatchers.IO) {
    lock.withLock {
      try {
        Streams.open(context, Proto.STREAM_DOWNLOAD).use { s ->
          val count = Streams.le(s.recv()).short.toInt() and 0xFFFF
          repeat(count) {
            val head = Streams.le(s.recv())
            val nameLen = head.short.toInt() and 0xFFFF
            val nameBytes = ByteArray(nameLen).also { head.get(it) }
            val name = String(nameBytes, Charsets.UTF_8).replace('/', '_').replace('\\', '_').ifBlank { "file" }
            val size = head.long
            saveDownload(context, name) { out ->
              var got = 0L
              var lastShown = 0L
              while (got < size) {
                val chunk = s.recv()
                if (chunk.isEmpty()) throw java.io.IOException("connection closed")
                out.write(chunk)
                got += chunk.size
                if (got - lastShown > 256 * 1024) {
                  lastShown = got
                  _state.value = TransferState.Receiving(name, got.toFloat() / size)
                }
              }
            }
          }
          if (count > 0) {
            _state.value = TransferState.Done(
              if (count == 1) "Received a file in Downloads/PC Remote" else "Received $count files in Downloads/PC Remote",
            )
          }
          count
        }
      } catch (e: Exception) {
        _state.value = TransferState.Failed(failText(e, "files"))
        0
      }
    }
  }

  /** Downloads one file picked in the PC file browser into Downloads/PC Remote. */
  suspend fun downloadPcFile(context: Context, entry: com.pcremote.app.net.RemoteEntry): Boolean = withContext(Dispatchers.IO) {
    lock.withLock {
      try {
        _state.value = TransferState.Receiving(entry.name, 0f)
        notifyTransfer(context, false, "Downloading", entry.name, 0, true)
        saveDownload(context, entry.name) { out ->
          Streams.download(context, entry.path, write = { out.write(it) }) { p ->
            _state.value = TransferState.Receiving(entry.name, p)
            notifyTransfer(context, false, "Downloading", entry.name, (p * 100).toInt(), true)
          }
        }
        val doneMsg = "Saved ${entry.name} in Downloads/PC Remote"
        _state.value = TransferState.Done(doneMsg)
        notifyTransfer(context, false, "Download complete", doneMsg, 100, false)
        true
      } catch (e: Exception) {
        val msg = if (e is Streams.BrowsingOff) "File browsing is turned off on the PC (tray menu)." else failText(e, entry.name)
        _state.value = TransferState.Failed(msg)
        notifyTransfer(context, false, "Download failed", msg, 0, false)
        false
      }
    }
  }

  /** Takes a full-resolution screenshot of the PC and saves it in the phone's Pictures/PC Remote. */
  suspend fun screenshot(context: Context): Boolean = withContext(Dispatchers.IO) {
    try {
      _state.value = TransferState.Receiving("Screenshot", 0f)
      val png = Streams.screenshot(context)
      Gallery.savePng(context, Gallery.pngName("PC"), png)
      val msg = "Screenshot saved in Pictures/PC Remote"
      _state.value = TransferState.Done(msg)
      withContext(Dispatchers.Main) {
        android.widget.Toast.makeText(context.applicationContext, msg, android.widget.Toast.LENGTH_SHORT).show()
      }
      true
    } catch (e: Exception) {
      val msg = failText(e, "the screenshot")
      _state.value = TransferState.Failed(msg)
      withContext(Dispatchers.Main) {
        android.widget.Toast.makeText(context.applicationContext, msg, android.widget.Toast.LENGTH_SHORT).show()
      }
      false
    }
  }

  /**
   * Saves into the public Downloads/PC Remote folder (Android 10+), or the app's own Downloads folder on older phones.
   * [subDir] ("Photos/2024", already sanitised, "/"-separated) goes below PC Remote.
   */
  private fun saveDownload(context: Context, name: String, subDir: String = "", write: (OutputStream) -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PC Remote" + if (subDir.isEmpty()) "" else "/$subDir")
        put(MediaStore.Downloads.IS_PENDING, 1)
      }
      val resolver = context.contentResolver
      val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw java.io.IOException("can't save")
      try {
        resolver.openOutputStream(uri)!!.use(write)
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
    is Streams.PcError -> e.message ?: "The PC couldn't do that"
    is java.net.SocketTimeoutException, is java.net.ConnectException ->
      "Couldn't reach the PC. Check it's on and PC Remote is running, then try again."
    else -> "Sending $what stopped: ${e.message ?: "connection lost"}. Try again."
  }

  fun clear() {
    _state.value = TransferState.Idle
  }

  // Background work that outlives the file browser screen (folder downloads, viewer "Download").
  private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** Starts [downloadPcFile] in the background (keeps going after the screen closes). */
  fun downloadPcFileInBackground(context: Context, entry: com.pcremote.app.net.RemoteEntry) {
    val app = context.applicationContext
    bg.launch { downloadPcFile(app, entry) }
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
  @Volatile private var confirm: CompletableDeferred<Boolean>? = null
  @Volatile private var folderCancelled = false

  /**
   * Downloads a whole PC folder (recursively, with the list stream) into the phone's
   * Downloads/PC Remote/<folder name>/, keeping subfolders. Unreadable items are skipped and listed
   * at the end. Waits for [confirmFolder] above 2 GB, 2000 files, or when the phone is short of space.
   */
  fun downloadPcFolder(context: Context, entry: com.pcremote.app.net.RemoteEntry) {
    if (folderJob?.isActive == true) return
    val app = context.applicationContext
    folderCancelled = false
    _folder.value = FolderDownload(entry.name, FolderDownload.Phase.SCANNING)
    folderJob = bg.launch { runFolder(app, entry) }
  }

  fun confirmFolder(ok: Boolean) {
    confirm?.complete(ok)
  }

  fun cancelFolder() {
    folderCancelled = true
    confirm?.complete(false)
    folderJob?.cancel()
  }

  /** Hides a finished folder download card. */
  fun dismissFolder() {
    if (_folder.value?.active != true) _folder.value = null
  }

  /** The browser closed: drop a folder download that is still counting or waiting for an answer. */
  fun browserClosed() {
    val p = _folder.value?.phase
    if (p == FolderDownload.Phase.SCANNING || p == FolderDownload.Phase.CONFIRM) cancelFolder()
  }

  private val badChars = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

  /** One safe path segment for the phone's Downloads folder. */
  private fun segment(name: String): String =
    name.replace(badChars, "_").trim().trimEnd('.', ' ').ifBlank { "_" }.take(100)

  private fun isNetworkError(e: Throwable) =
    e is java.net.SocketException || e is java.net.SocketTimeoutException || e is java.io.EOFException ||
      e is java.net.NoRouteToHostException || e is java.net.UnknownHostException

  private fun freeSpace(context: Context): Long = runCatching {
    @Suppress("DEPRECATION")
    val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      Environment.getExternalStorageDirectory()
    } else {
      context.getExternalFilesDir(null) ?: context.filesDir
    }
    android.os.StatFs(dir.path).availableBytes
  }.getOrDefault(-1L)

  private class Item(val entry: com.pcremote.app.net.RemoteEntry, val relDir: String)

  private suspend fun runFolder(context: Context, root: com.pcremote.app.net.RemoteEntry) {
    val rootDir = segment(root.name)
    val items = ArrayList<Item>()
    val skipped = ArrayList<String>()
    var total = 0L
    var cur = FolderDownload(root.name, FolderDownload.Phase.SCANNING)
    fun show(f: FolderDownload) {
      cur = f
      _folder.value = f
    }
    fun mainState(text: String, p: Float) {
      _state.value = TransferState.Receiving(text, p.coerceIn(0f, 1f))
    }
    try {
      // 1. Count everything (breadth first, one list stream per folder).
      val queue = ArrayDeque<Triple<String, String, Int>>()
      queue.add(Triple(root.path, "", 0))
      var lastShown = 0L
      while (queue.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val (path, rel, depth) = queue.removeFirst()
        val list = try {
          listWithRetry(context, path)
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
          _state.value = TransferState.Failed(msg)
          return
        }
        val now = System.currentTimeMillis()
        if (now - lastShown > 200) {
          lastShown = now
          show(cur.copy(filesTotal = items.size, bytesTotal = total, current = rel))
          mainState("${root.name}: counting files (${items.size})", 0f)
        }
      }
      if (items.isEmpty()) {
        val msg = if (skipped.isEmpty()) "The folder is empty: nothing to download." else "Nothing in this folder could be read."
        show(cur.copy(phase = FolderDownload.Phase.DONE, skipped = skipped.toList(), current = "", message = msg))
        _state.value = TransferState.Idle
        return
      }

      // 2. Ask when it's big or the phone is short of space.
      val free = freeSpace(context)
      val counted = cur.copy(filesTotal = items.size, bytesTotal = total, freeBytes = free, current = "", skipped = skipped.toList())
      if (total > FOLDER_CONFIRM_BYTES || items.size > FOLDER_CONFIRM_FILES || !counted.enoughSpace) {
        val d = CompletableDeferred<Boolean>()
        confirm = d
        show(counted.copy(phase = FolderDownload.Phase.CONFIRM))
        _state.value = TransferState.Idle
        val ok = try { d.await() } finally { confirm = null }
        if (!ok || folderCancelled || !counted.enoughSpace) throw CancellationException("not confirmed")
      } else {
        cur = counted
      }

      // 3. Download one file at a time (holding the one-transfer lock).
      lock.withLock {
        var done = 0
        var bytes = 0L
        var netErrors = 0
        var lastShown2 = 0L
        val folderSkips = skipped.size
        show(counted.copy(phase = FolderDownload.Phase.DOWNLOADING))
        for (item in items) {
          currentCoroutineContext().ensureActive()
          val before = bytes
          val dir = if (item.relDir.isEmpty()) rootDir else "$rootDir/${item.relDir}"
          try {
            saveDownload(context, segment(item.entry.name), dir) { out ->
              Streams.download(context, item.entry.path, write = { chunk ->
                if (folderCancelled) throw Streams.Stopped("cancelled")
                out.write(chunk)
                bytes += chunk.size
                val now = System.currentTimeMillis()
                if (now - lastShown2 > 200) {
                  lastShown2 = now
                  show(cur.copy(filesDone = done, bytesDone = bytes, current = item.entry.name))
                  mainState("${root.name}: ${done + 1} of ${items.size}", if (total > 0) bytes.toFloat() / total else done.toFloat() / items.size)
                }
              }, readTimeoutMs = 30_000) {}
            }
            netErrors = 0
          } catch (e: Streams.BrowsingOff) {
            throw e
          } catch (e: Streams.NotPaired) {
            throw e
          } catch (e: Exception) {
            if (folderCancelled || e is CancellationException) throw CancellationException("cancelled")
            val where = if (item.relDir.isEmpty()) item.entry.name else "${item.relDir}/${item.entry.name}"
            if (isNetworkError(e) || e is java.net.ConnectException) {
              netErrors++
              skipped.add("$where (connection lost)")
              if (netErrors >= 3) throw java.io.IOException("lost the connection to the PC")
              delay(500)
            } else {
              skipped.add("$where (${if (e is Streams.CantOpen) "can't read" else e.message ?: "failed"})")
            }
          }
          done++
          bytes = before + item.entry.size.coerceAtLeast(0) // skipped files count too, so the bar ends full
          show(cur.copy(filesDone = done, bytesDone = bytes, current = item.entry.name, skipped = skipped.toList()))
        }
        val saved = done - (skipped.size - folderSkips)
        val where = "Downloads/PC Remote/$rootDir"
        val msg = buildString {
          append(if (saved == 1) "Saved 1 file in $where" else "Saved $saved files in $where")
          if (skipped.isNotEmpty()) append(". ${skipped.size} skipped.")
        }
        show(cur.copy(phase = FolderDownload.Phase.DONE, filesDone = done, bytesDone = bytes, current = "", skipped = skipped.toList(), message = msg))
        _state.value = TransferState.Done(msg)
      }
    } catch (e: CancellationException) {
      val msg = if (cur.phase == FolderDownload.Phase.DOWNLOADING) {
        "Cancelled. Files already saved stay in Downloads/PC Remote/$rootDir."
      } else {
        "Cancelled."
      }
      show(cur.copy(phase = FolderDownload.Phase.CANCELLED, current = "", skipped = skipped.toList(), message = msg))
      if (_state.value is TransferState.Receiving) _state.value = TransferState.Idle
      throw e
    } catch (e: Exception) {
      val msg = when (e) {
        is Streams.BrowsingOff -> "File browsing is turned off on the PC (tray menu)."
        is Streams.CantOpen -> "Can't open ${root.name} on the PC."
        else -> failText(e, root.name)
      }
      show(cur.copy(phase = FolderDownload.Phase.FAILED, current = "", skipped = skipped.toList(), message = msg))
      _state.value = TransferState.Failed(msg)
    }
  }

  /** Lists a folder, trying once more after a network hiccup. */
  private suspend fun listWithRetry(context: Context, path: String): List<com.pcremote.app.net.RemoteEntry> = try {
    Streams.list(context, path)
  } catch (e: Exception) {
    if (!isNetworkError(e)) throw e
    delay(700)
    Streams.list(context, path)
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

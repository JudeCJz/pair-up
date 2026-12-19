package com.pcremote.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.pcremote.app.net.Proto
import com.pcremote.app.net.Streams
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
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

/** Phone ↔ PC file transfer over the TCP side channel. One transfer at a time. */
object Transfers {
  private val _state = MutableStateFlow<TransferState>(TransferState.Idle)
  val state: StateFlow<TransferState> = _state.asStateFlow()
  private val lock = Mutex()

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

  /** Sends files to the PC's Downloads\PC Remote folder. Returns true if all arrived. */
  suspend fun send(context: Context, uris: List<Uri>): Boolean = withContext(Dispatchers.IO) {
    lock.withLock {
      var ok = 0
      for ((i, uri) in uris.withIndex()) {
        val (name, knownSize) = describe(context, uri)
        try {
          // Size must be sent first; when the provider doesn't know it, count it once.
          val size = if (knownSize >= 0) knownSize else context.contentResolver.openInputStream(uri)!!.use { it.skip(Long.MAX_VALUE) }
          Streams.open(context, Proto.STREAM_UPLOAD).use { s ->
            // Frame 1: name_len u16, name, size u64. Then encrypted data frames.
            val nameBytes = name.toByteArray(Charsets.UTF_8).take(400).toByteArray()
            s.send(
              java.nio.ByteBuffer.allocate(2 + nameBytes.size + 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putShort(nameBytes.size.toShort()).put(nameBytes).putLong(size).array(),
            )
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
                  _state.value = TransferState.Sending(name, i + 1, uris.size, if (size > 0) sent.toFloat() / size else 1f)
                }
              }
            }
            if (s.recv().firstOrNull()?.toInt() != 0) throw java.io.IOException("PC didn't confirm")
          }
          ok++
        } catch (e: Exception) {
          _state.value = TransferState.Failed(failText(e, name))
          return@withContext false
        }
      }
      _state.value = TransferState.Done(
        if (ok == 1) "Sent to the PC: Downloads\\PC Remote" else "$ok files sent to the PC: Downloads\\PC Remote",
      )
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
        saveDownload(context, entry.name) { out ->
          Streams.download(context, entry.path, write = { out.write(it) }) { p ->
            _state.value = TransferState.Receiving(entry.name, p)
          }
        }
        _state.value = TransferState.Done("Saved ${entry.name} in Downloads/PC Remote")
        true
      } catch (e: Exception) {
        _state.value = TransferState.Failed(
          if (e is Streams.BrowsingOff) "File browsing is turned off on the PC (tray menu)." else failText(e, entry.name),
        )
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
      _state.value = TransferState.Done("Screenshot saved in Pictures/PC Remote")
      true
    } catch (e: Exception) {
      _state.value = TransferState.Failed(failText(e, "the screenshot"))
      false
    }
  }

  /** Saves into the public Downloads/PC Remote folder (Android 10+), or the app's own Downloads folder on older phones. */
  private fun saveDownload(context: Context, name: String, write: (OutputStream) -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PC Remote")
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
      val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "PC Remote").apply { mkdirs() }
      FileOutputStream(File(dir, name)).use(write)
    }
  }

  private fun failText(e: Exception, what: String) = when (e) {
    is Streams.NotPaired -> "Pair with a PC first."
    is java.net.SocketTimeoutException, is java.net.ConnectException ->
      "Couldn't reach the PC. Check it's on and PC Remote is running, then try again."
    else -> "Sending $what stopped: ${e.message ?: "connection lost"}. Try again."
  }

  fun clear() {
    _state.value = TransferState.Idle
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

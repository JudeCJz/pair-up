package com.pcremote.app.ui.screens.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.core.content.FileProvider
import com.pcremote.app.net.RemoteEntry
import com.pcremote.app.net.Streams
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Bigger than the viewer's limit for this kind of file. */
class TooBig(val size: Long) : IOException("too big")

object ViewerIo {
  const val IMAGE_LIMIT = 80L shl 20
  const val PDF_LIMIT = 300L shl 20
  const val OPEN_WITH_LIMIT = 2L shl 30

  /**
   * The whole file (or, with [truncate], its first [limit] bytes) in memory, over the file-get
   * stream (kind 8). Returns the bytes and whether they were cut short. Stops when cancelled.
   */
  suspend fun fetchBytes(
    context: Context,
    entry: RemoteEntry,
    limit: Long,
    truncate: Boolean,
    progress: (Float) -> Unit = {},
  ): Pair<ByteArray, Boolean> = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext()[Job]
    var buf = ByteArray(0)
    var pos = 0
    var full = 0L
    var cut = false
    try {
      Streams.download(
        context, entry.path,
        onSize = { size ->
          full = size
          if (size > limit && !truncate) throw TooBig(size)
          buf = ByteArray(minOf(size, limit).toInt())
        },
        write = { chunk ->
          if (job?.isActive == false) throw Streams.Stopped("cancelled")
          val n = minOf(chunk.size, buf.size - pos)
          System.arraycopy(chunk, 0, buf, pos, n)
          pos += n
          if (pos >= buf.size && full > buf.size) {
            cut = true
            throw Streams.Stopped("enough")
          }
        },
        readTimeoutMs = 30_000,
        progress = progress,
      )
    } catch (e: Streams.Stopped) {
      if (!cut) throw e
    }
    currentCoroutineContext().ensureActive()
    (if (pos == buf.size) buf else buf.copyOf(pos)) to cut
  }

  /** Saves the whole file to [file] (deleted again on any failure or cancel). */
  suspend fun fetchToFile(
    context: Context,
    entry: RemoteEntry,
    file: File,
    limit: Long,
    progress: (Float) -> Unit = {},
  ): File = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext()[Job]
    try {
      FileOutputStream(file).use { out ->
        Streams.download(
          context, entry.path,
          onSize = { if (it > limit) throw TooBig(it) },
          write = { chunk ->
            if (job?.isActive == false) throw Streams.Stopped("cancelled")
            out.write(chunk)
          },
          readTimeoutMs = 30_000,
          progress = progress,
        )
      }
      currentCoroutineContext().ensureActive()
      file
    } catch (e: Throwable) {
      file.delete()
      throw e
    }
  }

  /**
   * Decodes a picture no bigger than [maxPixels] (power-of-two downsampling, so memory stays
   * bounded) and turns it upright from its EXIF orientation. Null if Android can't decode it.
   */
  fun decodeImage(bytes: ByteArray, maxPixels: Long): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > maxPixels) sample *= 2
    val bmp = try {
      BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: OutOfMemoryError) {
      null
    } ?: return null
    val orientation = runCatching {
      ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val m = Matrix()
    when (orientation) {
      ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
      ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
      ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
      ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
      ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
      ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
      ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
      else -> return bmp
    }
    return try {
      Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
    } catch (_: OutOfMemoryError) {
      bmp
    }
  }

  /** Text from bytes: UTF-8 / UTF-16 by BOM (Windows logs are often UTF-16), else UTF-8. */
  fun decodeText(b: ByteArray): String = when {
    b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> String(b, 3, b.size - 3, Charsets.UTF_8)
    b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, 2, (b.size - 2) and 1.inv(), Charsets.UTF_16LE)
    b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, 2, (b.size - 2) and 1.inv(), Charsets.UTF_16BE)
    else -> String(b, Charsets.UTF_8)
  }

  private const val AUTHORITY_SUFFIX = ".pcfiles"

  /**
   * Hands a cached copy to another app (FileProvider, read-only grant). Returns an error text,
   * or null when an app was offered.
   */
  fun openWith(context: Context, file: File, mime: String): String? = try {
    val uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val chooser = Intent.createChooser(view, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
    null
  } catch (_: ActivityNotFoundException) {
    "No app on this phone opens this kind of file."
  } catch (e: Exception) {
    "Couldn't open it: ${e.message ?: "unknown error"}"
  }

  /** Short text for a failed preview. */
  fun errorText(e: Throwable): String = when (e) {
    is Streams.NotPaired -> "Pair with a PC first."
    is Streams.BrowsingOff -> "File browsing is turned off on the PC (tray menu)."
    is Streams.PcTooOld -> "Update PC Remote on the PC to play files without downloading them."
    is Streams.CantOpen -> "The PC can't read this file."
    is TooBig -> "Too big to preview here (${FileKinds.formatSize(e.size)}). Download it instead."
    is java.net.ConnectException, is java.net.SocketTimeoutException, is java.net.NoRouteToHostException ->
      "Couldn't reach the PC. Check it's on and PC Remote is running."
    is OutOfMemoryError -> "Not enough memory to show this file."
    else -> "Lost the connection to the PC."
  }
}

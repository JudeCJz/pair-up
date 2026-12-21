package com.pcremote.app.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

data class GalleryItem(
  val uri: Uri,
  val name: String,
  val dateMs: Long,
  val sizeBytes: Long,
  val filePath: String? = null,
)

/** Saves and lists pictures from the PC (screenshots, laptop camera photos) in Pictures/PC Remote. */
object Gallery {
  const val FOLDER = "Pictures/PC Remote"

  /** "<prefix> 2026-12-20 14.03.11.png" */
  fun pngName(prefix: String) =
    prefix + " " + java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(java.util.Date()) + ".png"

  /**
   * Android 10+: the public Pictures/PC Remote album (no storage permission needed).
   * Older phones: the app's own Pictures/PC Remote folder (needs no permission either).
   * Blocking file IO: call off the main thread. Throws IOException if it can't be written.
   */
  fun savePng(context: Context, name: String, png: ByteArray) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val resolver = context.contentResolver
      val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/PC Remote")
        put(MediaStore.Images.Media.IS_PENDING, 1)
      }
      val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("can't save")
      try {
        (resolver.openOutputStream(uri) ?: throw IOException("can't save")).use { it.write(png) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
      } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
      }
    } else {
      val dir = legacyDir(context).apply { mkdirs() }
      File(dir, name).writeBytes(png)
    }
  }

  private fun legacyDir(context: Context) =
    File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, "PC Remote")

  /** Lists saved screenshots and PC photos, newest first. Blocking IO. */
  fun list(context: Context): List<GalleryItem> {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val out = ArrayList<GalleryItem>()
      val proj = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.DATE_ADDED,
        MediaStore.Images.Media.SIZE,
      )
      val sel = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
      val args = arrayOf("%PC Remote%")
      runCatching {
        context.contentResolver.query(
          MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
          proj,
          sel,
          args,
          "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { c ->
          val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
          val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
          val dateCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
          val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
          while (c.moveToNext()) {
            val id = c.getLong(idCol)
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            out.add(GalleryItem(uri, c.getString(nameCol) ?: "Screenshot.png", c.getLong(dateCol) * 1000L, c.getLong(sizeCol)))
          }
        }
      }
      return out
    }
    val dir = legacyDir(context)
    val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".png", ignoreCase = true) } ?: return emptyList()
    return files.sortedByDescending { it.lastModified() }.map { f ->
      val uri = runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f) }
        .getOrElse { Uri.fromFile(f) }
      GalleryItem(uri, f.name, f.lastModified(), f.length(), f.absolutePath)
    }
  }

  /** Deletes [item] from MediaStore or app storage. Returns true if deleted. */
  fun delete(context: Context, item: GalleryItem): Boolean = runCatching {
    if (item.filePath != null) File(item.filePath).delete()
    else context.contentResolver.delete(item.uri, null, null) > 0
  }.getOrDefault(false)

  /** Renames [item] in MediaStore or app storage. Returns true if renamed. */
  fun rename(context: Context, item: GalleryItem, newName: String): Boolean = runCatching {
    val clean = newName.trim().let { if (it.endsWith(".png", ignoreCase = true)) it else "$it.png" }
    if (clean.isBlank() || clean == ".png") return@runCatching false
    if (item.filePath != null) {
      val f = File(item.filePath)
      val dst = File(f.parentFile, clean)
      !dst.exists() && f.renameTo(dst)
    } else {
      val v = ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, clean) }
      context.contentResolver.update(item.uri, v, null, null) > 0
    }
  }.getOrDefault(false)

  /** Decodes a sampled bitmap with max side [maxEdge] px. */
  fun decode(context: Context, uri: Uri, maxEdge: Int): Bitmap? = runCatching {
    val cr = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val opened = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds); true } ?: false
    if (!opened || bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
    cr.openInputStream(uri)?.use {
      BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    }
  }.getOrNull()
}

package com.pcremote.app.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/** Saves pictures from the PC (screenshots, laptop camera photos) where the phone's gallery finds them. */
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
        // Hidden from the gallery until fully written, so it never shows a half image.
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
      val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, "PC Remote").apply { mkdirs() }
      File(dir, name).writeBytes(png)
    }
  }
}

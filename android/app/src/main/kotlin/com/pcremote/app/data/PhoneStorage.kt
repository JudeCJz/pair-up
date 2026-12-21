package com.pcremote.app.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File

enum class PhoneRoot(val title: String, val subtitle: String) {
  DOWNLOADS("Downloads", "Downloads/PC Remote"),
  PICTURES("Pictures", "Pictures/PC Remote"),
}

data class PhoneEntry(
  val uri: Uri,
  val name: String,
  val sizeBytes: Long,
  val dateMs: Long,
  val mime: String,
  val relFolder: String,
  val filePath: String? = null,
)

/** Lists and manages files saved by PC Remote on the phone (Downloads/PC Remote and Pictures/PC Remote). */
object PhoneStorage {
  fun list(context: Context, root: PhoneRoot): List<PhoneEntry> = when (root) {
    PhoneRoot.PICTURES -> Gallery.list(context).map { g ->
      PhoneEntry(
        uri = g.uri,
        name = g.name,
        sizeBytes = g.sizeBytes,
        dateMs = g.dateMs,
        mime = "image/png",
        relFolder = Gallery.FOLDER,
        filePath = g.filePath,
      )
    }
    PhoneRoot.DOWNLOADS -> listDownloads(context)
  }

  private fun listDownloads(context: Context): List<PhoneEntry> {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val out = ArrayList<PhoneEntry>()
      val proj = arrayOf(
        MediaStore.Downloads._ID,
        MediaStore.Downloads.DISPLAY_NAME,
        MediaStore.Downloads.SIZE,
        MediaStore.Downloads.DATE_MODIFIED,
        MediaStore.Downloads.MIME_TYPE,
        MediaStore.Downloads.RELATIVE_PATH,
      )
      val sel = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
      val args = arrayOf("%PC Remote%")
      runCatching {
        context.contentResolver.query(
          MediaStore.Downloads.EXTERNAL_CONTENT_URI,
          proj,
          sel,
          args,
          "${MediaStore.Downloads.DATE_MODIFIED} DESC",
        )?.use { c ->
          val idCol = c.getColumnIndexOrThrow(MediaStore.Downloads._ID)
          val nameCol = c.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
          val sizeCol = c.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
          val dateCol = c.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
          val mimeCol = c.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
          val pathCol = c.getColumnIndexOrThrow(MediaStore.Downloads.RELATIVE_PATH)
          while (c.moveToNext()) {
            val id = c.getLong(idCol)
            val name = c.getString(nameCol) ?: "file"
            val mime = c.getString(mimeCol) ?: guessMime(name)
            val rel = (c.getString(pathCol) ?: "Download/PC Remote/").trimEnd('/')
            out.add(
              PhoneEntry(
                uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id),
                name = name,
                sizeBytes = c.getLong(sizeCol),
                dateMs = c.getLong(dateCol) * 1000L,
                mime = mime,
                relFolder = rel,
              ),
            )
          }
        }
      }
      return out
    }
    @Suppress("DEPRECATION")
    val base = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "PC Remote")
    if (!base.exists()) return emptyList()
    val out = ArrayList<PhoneEntry>()
    base.walkTopDown().filter { it.isFile }.forEach { f ->
      val uri = runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f) }
        .getOrElse { Uri.fromFile(f) }
      val rel = f.parentFile?.relativeToOrNull(base)?.path?.takeIf { it.isNotEmpty() }
        ?.let { "Downloads/PC Remote/$it" } ?: "Downloads/PC Remote"
      out.add(PhoneEntry(uri, f.name, f.length(), f.lastModified(), guessMime(f.name), rel, f.absolutePath))
    }
    return out.sortedByDescending { it.dateMs }
  }

  fun delete(context: Context, entry: PhoneEntry): Boolean = runCatching {
    if (entry.filePath != null) File(entry.filePath).delete()
    else context.contentResolver.delete(entry.uri, null, null) > 0
  }.getOrDefault(false)

  fun rename(context: Context, entry: PhoneEntry, newName: String): Boolean = runCatching {
    val clean = newName.trim()
    if (clean.isEmpty()) return@runCatching false
    if (entry.filePath != null) {
      val f = File(entry.filePath)
      val dst = File(f.parentFile, clean)
      !dst.exists() && f.renameTo(dst)
    } else {
      val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, clean) }
      context.contentResolver.update(entry.uri, v, null, null) > 0
    }
  }.getOrDefault(false)

  fun guessMime(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
  }
}

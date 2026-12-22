package com.pcremote.app.ui.screens.files

import android.content.Context
import android.webkit.MimeTypeMap
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Storage
import androidx.compose.ui.graphics.vector.ImageVector
import com.pcremote.app.net.RemoteEntry
import java.io.File
import java.util.Locale

/** How the phone opens a PC file when it is tapped. */
enum class FileKind { IMAGE, VIDEO, AUDIO, TEXT, PDF, OTHER }

object FileKinds {
  private val images = setOf("jpg", "jpeg", "jpe", "jfif", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "ico", "wbmp")
  private val videos = setOf("mp4", "m4v", "mkv", "webm", "3gp", "3g2", "mov", "ts", "m2ts", "mts", "avi", "wmv", "flv", "mpg", "mpeg")
  private val audios = setOf("mp3", "m4a", "aac", "wav", "ogg", "oga", "opus", "flac", "mid", "midi", "amr", "wma", "3ga", "mka")
  private val texts = setOf(
    "txt", "log", "md", "markdown", "json", "csv", "tsv", "xml", "yml", "yaml", "ini", "cfg", "conf", "toml",
    "properties", "html", "htm", "css", "js", "mjs", "kt", "kts", "java", "py", "c", "cc", "cpp", "h", "hpp",
    "cs", "rs", "go", "sh", "bat", "cmd", "ps1", "psm1", "sql", "gradle", "srt", "vtt", "ass", "nfo", "reg",
    "gitignore", "env", "lua", "rb", "php", "swift", "tex", "rtf", "diff", "patch", "svg", "lrc", "m3u", "m3u8",
  )
  private val archives = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "cab")

  /** Biggest text file shown (only the start of bigger ones is read). */
  const val TEXT_LIMIT = 1L shl 20

  fun ext(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.US)

  fun kindOf(e: RemoteEntry): FileKind = kindOf(e.name, e.size)

  fun kindOf(name: String, size: Long): FileKind {
    val x = ext(name)
    return when {
      // ".ts" is MPEG-TS video or TypeScript; small ones are almost always code.
      x == "ts" -> if (size > 2L * 1024 * 1024) FileKind.VIDEO else FileKind.TEXT
      x in images -> FileKind.IMAGE
      x in videos -> FileKind.VIDEO
      x in audios -> FileKind.AUDIO
      x == "pdf" -> FileKind.PDF
      x in texts || name.equals("readme", true) || name.equals("license", true) -> FileKind.TEXT
      else -> FileKind.OTHER
    }
  }

  fun mimeOf(name: String): String {
    val x = ext(name)
    val fixed = when (x) {
      "mkv" -> "video/x-matroska"
      "mka" -> "audio/x-matroska"
      "ts", "m2ts", "mts" -> "video/mp2t"
      "mov" -> "video/quicktime"
      "opus" -> "audio/ogg"
      "flac" -> "audio/flac"
      "heic" -> "image/heic"
      "heif" -> "image/heif"
      "avif" -> "image/avif"
      "md", "markdown" -> "text/markdown"
      "log", "ini", "cfg", "conf", "nfo" -> "text/plain"
      else -> null
    }
    return fixed ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(x) ?: "application/octet-stream"
  }

  fun icon(e: RemoteEntry, isStart: Boolean): ImageVector = when {
    e.dir && isStart && e.name.startsWith("Drive ") -> Icons.Filled.Storage
    e.dir -> Icons.Filled.Folder
    else -> icon(e.name, e.size)
  }

  fun icon(name: String, size: Long): ImageVector = when (kindOf(name, size)) {
    FileKind.IMAGE -> Icons.Filled.Image
    FileKind.VIDEO -> Icons.Filled.Movie
    FileKind.AUDIO -> Icons.Filled.AudioFile
    FileKind.TEXT -> Icons.Filled.Description
    FileKind.PDF -> Icons.Filled.PictureAsPdf
    FileKind.OTHER -> if (ext(name) in archives) Icons.Filled.FolderZip else Icons.AutoMirrored.Filled.InsertDriveFile
  }

  /** Temp folders in the app cache: viewer files (deleted on close) and "Open with" copies. */
  fun viewerDir(context: Context) = File(context.cacheDir, "pc-viewer").apply { mkdirs() }
  fun shareDir(context: Context) = File(context.cacheDir, "pc-open").apply { mkdirs() }

  /** Removes viewer leftovers and "Open with" copies older than 15 minutes (other apps may still read newer ones). */
  fun sweepCache(context: Context) {
    runCatching { viewerDir(context).listFiles()?.forEach { it.delete() } }
    val old = System.currentTimeMillis() - 15 * 60_000L
    runCatching { shareDir(context).listFiles()?.forEach { if (it.lastModified() < old) it.delete() } }
  }

  fun safeName(name: String): String =
    name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimEnd('.').ifBlank { "file" }.take(120)

  fun formatSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
  }
}

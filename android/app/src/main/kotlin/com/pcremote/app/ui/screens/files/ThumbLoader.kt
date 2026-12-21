package com.pcremote.app.ui.screens.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.pcremote.app.net.RemoteEntry
import com.pcremote.app.net.Streams
import java.io.Closeable
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * List thumbnails for one browsing session.
 *
 * - One THUMB stream (kind 15), opened on the first request and kept until [close].
 * - Requests are served one at a time: callers queue on a fair [Mutex]. A row that scrolls away
 *   cancels its coroutine, which drops it from the queue; a short delay first means rows flung
 *   past never queue at all. A request already on the wire finishes (keeps the stream in step)
 *   and its result is still cached.
 * - Bitmaps live in an [LruCache] sized by bytes; paths without a thumbnail are remembered too.
 * - Browsing off, an older PC, or 3 network failures in a row turn thumbnails off for the session.
 */
class ThumbLoader(context: Context) : Closeable {
  private val app = context.applicationContext
  private val cacheBytes = (Runtime.getRuntime().maxMemory() / 16).coerceIn(4L shl 20, 16L shl 20).toInt()
  private val cache = object : LruCache<String, Bitmap>(cacheBytes) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
  }
  private val none: MutableSet<String> = Collections.synchronizedSet(HashSet())
  private val mutex = Mutex()
  @Volatile private var stream: Streams.ThumbStream? = null
  @Volatile private var disabled = false
  @Volatile private var closed = false
  private var failures = 0

  private fun key(e: RemoteEntry) = "${e.path}|${e.modified}|${e.size}"

  fun cached(e: RemoteEntry): Bitmap? = cache.get(key(e))

  /** The thumbnail, or null (none, off, or failed). Suspends while queued. */
  suspend fun load(e: RemoteEntry, maxEdge: Int): Bitmap? {
    val k = key(e)
    cache.get(k)?.let { return it }
    if (disabled || closed || k in none) return null
    delay(150)
    return mutex.withLock {
      cache.get(k)?.let { return@withLock it }
      if (disabled || closed) return@withLock null
      withContext(Dispatchers.IO) { fetch(e.path, k, maxEdge) }
    }
  }

  private fun fetch(path: String, k: String, maxEdge: Int): Bitmap? {
    val s = stream ?: try {
      Streams.ThumbStream(app).also { stream = it }
    } catch (ex: Exception) {
      fail(ex)
      return null
    }
    return try {
      val png = s.get(maxEdge, path)
      failures = 0
      if (png == null) {
        none.add(k)
        null
      } else {
        val bmp = BitmapFactory.decodeByteArray(png, 0, png.size)
        if (bmp == null) none.add(k) else cache.put(k, bmp)
        bmp
      }
    } catch (ex: Exception) {
      runCatching { s.close() }
      stream = null
      fail(ex)
      null
    }
  }

  private fun fail(ex: Exception) {
    if (ex is CancellationException) return
    failures++
    if (ex is Streams.BrowsingOff || ex is Streams.PcTooOld || ex is Streams.NotPaired || ex !is IOException || failures >= 3) {
      disabled = true
    }
  }

  override fun close() {
    closed = true
    stream?.let { runCatching { it.close() } }
    stream = null
    cache.evictAll()
    none.clear()
  }
}

/** Thumbnail for a list row; loads while the row is on screen, cancelled when it scrolls away. */
@Composable
fun rememberThumb(loader: ThumbLoader, entry: RemoteEntry, maxEdge: Int): ImageBitmap? {
  val bmp by produceState(loader.cached(entry)?.asImageBitmap(), loader, entry.path, entry.modified) {
    if (value == null) value = loader.load(entry, maxEdge)?.asImageBitmap()
  }
  return bmp
}

package com.pcremote.app.ui.screens.files

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import com.pcremote.app.ui.Jn
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * A PDF in a cache file. PdfRenderer allows one open page at a time and isn't thread-safe, so
 * every call (and the final close) runs on one private thread, in order.
 */
class PdfDoc private constructor(private val file: File, private val pfd: ParcelFileDescriptor, private val renderer: PdfRenderer) : Closeable {
  private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "pcremote-pdf").apply { isDaemon = true } }
  private val dispatcher = executor.asCoroutineDispatcher()
  @Volatile private var closed = false
  val pageCount = renderer.pageCount
  /** Width / height of every page (filled on open, so the list never jumps). */
  val aspects = FloatArray(pageCount) { 0.707f }

  private val cache = object : LruCache<Int, Bitmap>(
    (Runtime.getRuntime().maxMemory() / 8).coerceIn(8L shl 20, 48L shl 20).toInt(),
  ) {
    override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
  }

  fun cached(index: Int, width: Int): Bitmap? = cache.get(index)?.takeIf { it.width == width }

  /** Page [index] [width] px wide, white background. Null once closed or if it fails. */
  suspend fun render(index: Int, width: Int): Bitmap? {
    cached(index, width)?.let { return it }
    return try {
      withContext(dispatcher) {
        if (closed) return@withContext null
        renderer.openPage(index).use { page ->
          val h = (width.toLong() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(1, width * 8)
          val bmp = createBitmap(width, h)
          bmp.eraseColor(Color.WHITE)
          page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
          cache.put(index, bmp)
          bmp
        }
      }
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (_: Throwable) {
      null
    }
  }

  override fun close() {
    if (closed) return
    closed = true
    cache.evictAll()
    executor.execute {
      runCatching { renderer.close() }
      runCatching { pfd.close() }
      file.delete()
    }
    executor.shutdown()
  }

  companion object {
    /** Opens [file]; throws on a broken or password-protected PDF. Blocking. */
    fun open(file: File): PdfDoc {
      val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
      val renderer = try {
        PdfRenderer(pfd)
      } catch (e: Exception) {
        pfd.close()
        throw e
      }
      val doc = PdfDoc(file, pfd, renderer)
      // Page sizes up front (fast; capped so huge documents still open quickly).
      for (i in 0 until minOf(doc.pageCount, 400)) {
        runCatching { renderer.openPage(i).use { p -> doc.aspects[i] = p.width.toFloat() / p.height.coerceAtLeast(1) } }
      }
      if (doc.pageCount > 400) doc.aspects.fill(doc.aspects[0], 400, doc.pageCount)
      return doc
    }
  }
}

/** Pages one under the other; pinch to zoom, one finger scrolls (and pans sideways when zoomed). */
@Composable
fun PdfPages(doc: PdfDoc, onTap: () -> Unit, modifier: Modifier = Modifier) {
  DisposableEffect(doc) { onDispose { doc.close() } }
  BoxWithConstraints(modifier.fillMaxSize()) {
    val density = LocalDensity.current
    // A bit sharper than the screen so a little zoom still reads well; memory stays bounded.
    val widthPx = remember(maxWidth) { (with(density) { maxWidth.toPx() } * 1.5f).toInt().coerceIn(400, 2400) }
    ZoomBox(Modifier.fillMaxSize(), oneFingerPan = false, onTap = onTap) {
      LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        items(doc.pageCount) { i ->
          val page by produceState(doc.cached(i, widthPx), doc, i, widthPx) {
            if (value == null) value = doc.render(i, widthPx)
          }
          Box(
            Modifier
              .fillMaxWidth()
              .aspectRatio(doc.aspects[i].coerceIn(0.1f, 10f))
              .background(Jn.Card),
          ) {
            page?.let {
              Image(it.asImageBitmap(), contentDescription = "Page ${i + 1}", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            }
          }
        }
      }
    }
  }
}

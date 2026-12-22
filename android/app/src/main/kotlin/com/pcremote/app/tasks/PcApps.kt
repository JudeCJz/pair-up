package com.pcremote.app.tasks

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.app.net.Proto
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.app
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One entry of the PC's Start menu ("All apps"). */
data class StartApp(val name: String, val id: String)

/**
 * The PC's Start menu apps, their icons and the open windows (stream kinds 30 and 27). Icons are
 * fetched in groups, so a full page costs one round trip even over the internet, and kept in
 * memory while the app runs.
 */
class PcApps(context: Context, private val scope: CoroutineScope) : Closeable {
  private val apps = RequestClient(context, Proto.STREAM_APPS)
  private val icons = RequestClient(context, Proto.STREAM_APPS)
  private val windows = RequestClient(context, Proto.STREAM_WINDOWS)
  private val waiting = LinkedHashMap<Any, CompletableDeferred<ImageBitmap?>>()
  private var fetching = false

  /** Blocking. Best matches need no order here; see [search]. */
  fun list(): List<StartApp> = apps.call(byteArrayOf(0)) { r ->
    if (r.isNotEmpty() && r[0].toInt() == -1) throw IOException("Turned off on the PC: tray menu, Settings, \"Allow files, commands and terminal\"")
    if (r.isEmpty() || r[0].toInt() != 0) throw IOException("The PC couldn't list its apps")
    val bb = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN)
    bb.position(1)
    List(bb.short.toInt() and 0xFFFF) { StartApp(RequestClient.str(bb, r), RequestClient.str(bb, r)) }
  }

  fun open(a: StartApp): Boolean = apps.ok(byteArrayOf(2) + a.id.toByteArray())

  fun openWindows(): List<PcWindow> = windows.call(byteArrayOf(0), ::parseWindows)
  fun act(id: Long, action: Int): Boolean = windows.ok(actionRequest(id, action))

  /** [key] = an app id (String) or a window id (Long). Call on the main thread. */
  suspend fun icon(key: Any): ImageBitmap? {
    cache[cacheKey(key)]?.let { return it.image }
    val d = waiting.getOrPut(key) { CompletableDeferred() }
    if (!fetching) {
      fetching = true
      scope.launch { try { fetchAll() } finally { fetching = false } }
    }
    return d.await()
  }

  private suspend fun fetchAll() {
    delay(30) // let the whole visible page ask first
    while (waiting.isNotEmpty()) {
      val byWindow = waiting.keys.first() is Long
      val keys = waiting.keys.filter { (it is Long) == byWindow }.take(24)
      val got = runCatching { withContext(Dispatchers.IO) { fetch(keys, byWindow) } }
      if (got.exceptionOrNull() is CancellationException) throw got.exceptionOrNull()!!
      keys.forEachIndexed { i, k ->
        val img = got.getOrNull()?.getOrNull(i)
        if (got.isSuccess) cache.put(cacheKey(k), Entry(img))
        waiting.remove(k)?.complete(img)
      }
    }
  }

  private fun fetch(keys: List<Any>, byWindow: Boolean): List<ImageBitmap?> {
    val out = ByteArrayOutputStream()
    out.write(if (byWindow) 3 else 1); out.write(ICON_PX); out.write(keys.size)
    for (k in keys) {
      if (k is Long) out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(k).array())
      else (k as String).toByteArray().let { b -> out.write(b.size and 0xFF); out.write(b.size shr 8); out.write(b) }
    }
    return icons.call(out.toByteArray()) { r ->
      if (r.isEmpty() || r[0].toInt() != 0) throw IOException("no icons")
      val bb = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN)
      bb.position(1)
      List(bb.get().toInt() and 0xFF) {
        val n = bb.int
        val at = bb.position()
        bb.position(at + n)
        if (n == 0) null else BitmapFactory.decodeByteArray(r, at, n)?.asImageBitmap()
      }
    }
  }

  private fun cacheKey(k: Any) = "${app.prefs.pc.value?.token}|$k"

  override fun close() {
    apps.close(); icons.close(); windows.close()
    waiting.values.forEach { it.complete(null) }
    waiting.clear()
  }

  private class Entry(val image: ImageBitmap?)

  companion object {
    private const val ICON_PX = 96
    /** About 36 KB each. */
    private val cache = LruCache<String, Entry>(160)

    /** Names starting with the words first, then words inside, then letters anywhere. */
    fun search(all: List<StartApp>, query: String): List<StartApp> {
      val q = query.trim().lowercase()
      if (q.isEmpty()) return all
      fun rank(name: String): Int {
        val n = name.lowercase()
        return when {
          n == q -> 0
          n.startsWith(q) -> 1
          n.split(' ', '-', '.', '(').any { it.startsWith(q) } -> 2
          q.length <= 4 && n.split(' ', '-').mapNotNull { it.firstOrNull() }.joinToString("").startsWith(q) -> 3 // "vsc"
          n.contains(q) -> 4
          q.split(' ').all { it in n } -> 5
          else -> 9
        }
      }
      return all.map { it to rank(it.name) }.filter { it.second < 9 }.sortedBy { it.second }.map { it.first }
    }
  }
}

/** An app or window icon from the PC; a letter until it arrives, or when there is none. */
@Composable
fun PcIcon(source: PcApps, key: Any, name: String, size: Int, modifier: Modifier = Modifier) {
  var img by remember(key) { mutableStateOf<ImageBitmap?>(null) }
  LaunchedEffect(key) { img = source.icon(key) }
  Box(modifier.size(size.dp), contentAlignment = Alignment.Center) {
    val i = img
    if (i != null) Image(i, null, Modifier.size(size.dp))
    else Box(Modifier.size((size * 0.85f).dp).clip(RoundedCornerShape(10.dp)).background(Jn.Raised), contentAlignment = Alignment.Center) {
      Text(name.trim().take(1).uppercase(), color = Jn.Muted, fontSize = (size * 0.4f).sp)
    }
  }
}

/**
 * Search box, open windows and Start menu apps in one list. Used in the screen view (over the
 * picture) and on the Windows & apps page ([showWindows] = false there: it has its own tab).
 */
@Composable
fun AppsPanel(modifier: Modifier = Modifier, showWindows: Boolean = true, onClose: (() -> Unit)? = null, onOpened: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val keyboard = LocalSoftwareKeyboardController.current
  val source = remember { PcApps(context, scope) }
  DisposableEffect(source) { onDispose { source.close() } }
  var query by rememberSaveable { mutableStateOf("") }
  var apps by remember { mutableStateOf<List<StartApp>?>(null) }
  var wins by remember { mutableStateOf<List<PcWindow>>(emptyList()) }
  var error by remember { mutableStateOf<String?>(null) }
  var attempt by remember { mutableIntStateOf(0) }

  LaunchedEffect(attempt) {
    error = null
    try {
      apps = withContext(Dispatchers.IO) { source.list() }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Streams.NotPaired) {
      error = "Pair with a PC first."
    } catch (_: RequestClient.PcTooOld) {
      error = "Update PC Remote on the PC to see its apps."
    } catch (e: Exception) {
      error = e.message?.takeIf { it.startsWith("Turned off") } ?: "Can't reach the PC"
    }
  }
  if (showWindows) LaunchedEffect(Unit) {
    while (true) {
      runCatching { withContext(Dispatchers.IO) { source.openWindows() } }
        .onSuccess { wins = it }.onFailure { if (it is CancellationException) throw it }
      delay(3000)
    }
  }

  fun run(name: String, block: () -> Boolean) {
    keyboard?.hide()
    scope.launch {
      val ok = runCatching { withContext(Dispatchers.IO) { block() } }.getOrDefault(false)
      if (ok) onOpened(name) else Toast.makeText(context, "Couldn't open $name", Toast.LENGTH_SHORT).show()
    }
  }

  val q = query.trim()
  val shownApps = remember(apps, q) { PcApps.search(apps.orEmpty(), q) }
  val shownWins = remember(wins, q) { wins.filter { q.isEmpty() || it.title.contains(q, true) || it.app.contains(q, true) } }

  Column(modifier) {
    Row(
      Modifier.fillMaxWidth().padding(8.dp).clip(RoundedCornerShape(12.dp)).background(Jn.Card).padding(start = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(Icons.Filled.Search, null, tint = Jn.Muted, modifier = Modifier.size(20.dp))
      BasicTextField(
        value = query, onValueChange = { query = it.take(60) }, singleLine = true,
        textStyle = TextStyle(color = Jn.White, fontSize = 15.sp), cursorBrush = SolidColor(Jn.Red),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Go),
        // Like Windows search: Enter opens the first hit.
        keyboardActions = KeyboardActions(onGo = {
          val w = shownWins.firstOrNull()
          val a = shownApps.firstOrNull()
          when {
            q.isEmpty() -> keyboard?.hide()
            a != null -> run(a.name) { source.open(a) }
            w != null -> run(w.title) { source.act(w.id, WinAction.FOCUS) }
          }
        }),
        modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 13.dp),
        decorationBox = { inner ->
          if (query.isEmpty()) Text(if (showWindows) "Search apps and windows" else "Search apps", color = Jn.Muted, fontSize = 15.sp)
          inner()
        },
      )
      if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear search", tint = Jn.Muted) }
      if (onClose != null) TextButton(onClick = onClose) { Text("Close", color = Jn.Red) }
    }
    val list = apps
    LazyVerticalGrid(
      GridCells.Adaptive(84.dp), Modifier.fillMaxWidth().weight(1f),
      contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 16.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      val full: androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
      val windowRows: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit = {
      if (showWindows && shownWins.isNotEmpty()) {
        item(span = full) { Head("Open windows") }
        items(shownWins, key = { "w${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { w ->
          Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { run(w.title.take(40)) { source.act(w.id, WinAction.FOCUS) } }.padding(start = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            PcIcon(source, w.id, w.app.ifBlank { w.title }, 26)
            Text(
              w.title, color = if (w.front) Jn.Red else Jn.White, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
              overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 10.dp),
            )
            if (!w.front || !w.minimized) IconButton(onClick = {
              scope.launch {
                runCatching { withContext(Dispatchers.IO) { source.act(w.id, WinAction.MINIMIZE); source.openWindows() } }.onSuccess { wins = it }
              }
            }) { Text("–", color = Jn.Muted, fontSize = 18.sp) }
          }
        }
      }
      }
      // Searching is mostly for apps: then the windows come after them.
      if (q.isEmpty()) windowRows()
      if (list == null && error == null) item(span = full) {
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(26.dp), color = Jn.Red, strokeWidth = 2.5.dp) }
      }
      error?.let { e ->
        item(span = full) {
          Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(e, color = Jn.Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            TextButton(onClick = { attempt++ }) { Text("Retry", color = Jn.Red) }
          }
        }
      }
      if (shownApps.isNotEmpty()) {
        if (q.isEmpty()) item(span = full) { Head("Apps") }
        // While searching, the phone keyboard leaves little height: name beside the logo.
        if (q.isNotEmpty()) items(shownApps, key = { "a${it.id}" }, span = { GridItemSpan((maxLineSpan / 2).coerceAtLeast(1)) }) { a ->
          Row(
            Modifier.clip(RoundedCornerShape(10.dp)).clickable { run(a.name) { source.open(a) } }.padding(horizontal = 6.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            PcIcon(source, a.id, a.name, 30)
            Text(
              a.name, color = Jn.White, fontSize = 13.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
              modifier = Modifier.fillMaxWidth().padding(start = 9.dp),
            )
          }
        } else items(shownApps, key = { "a${it.id}" }) { a ->
          Column(
            Modifier.clip(RoundedCornerShape(12.dp)).clickable { run(a.name) { source.open(a) } }.padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            PcIcon(source, a.id, a.name, 44)
            Spacer(Modifier.height(5.dp))
            Text(
              a.name, color = Jn.White, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 2, minLines = 2,
              textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
            )
          }
        }
      } else if (list != null && shownWins.isEmpty()) item(span = full) {
        Text("Nothing matches \"$q\"", color = Jn.Muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))
      }
      if (q.isNotEmpty()) windowRows()
    }
  }
}

@Composable
private fun Head(text: String) =
  Text(text, color = Jn.Red, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 6.dp, top = 8.dp, bottom = 4.dp))

@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.tasks

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.Minimize
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pcremote.app.data.Vk
import com.pcremote.app.net.PcApp
import com.pcremote.app.net.Proto
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One open PC window (stream kind 27). */
data class PcWindow(val id: Long, val minimized: Boolean, val maximized: Boolean, val front: Boolean, val title: String, val app: String)

private object WinAction { const val FOCUS = 0; const val MINIMIZE = 1; const val MAXIMIZE = 2; const val CLOSE = 3 }

private fun parseWindows(r: ByteArray): List<PcWindow> {
  if (r.isEmpty() || r[0].toInt() != 0) throw java.io.IOException("The PC couldn't list its windows")
  val bb = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN)
  bb.position(1)
  try {
    val n = bb.short.toInt() and 0xFFFF
    return List(n) {
      val id = bb.long
      val f = bb.get().toInt()
      val title = RequestClient.str(bb, r)
      val appName = RequestClient.str(bb, r)
      PcWindow(id, f and 1 != 0, f and 2 != 0, f and 4 != 0, title, appName)
    }
  } catch (e: BufferUnderflowException) {
    throw java.io.IOException("Cut-off window list", e)
  }
}

private fun actionRequest(id: Long, action: Int): ByteArray =
  ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN).put(1).putLong(id).put(action.toByte()).array()

/**
 * v1.4.26 Windows & apps: the PC's open windows (switch to one, minimize, maximize, close) and its
 * Start menu apps (launch one). Windows refresh every 3 s while the screen is visible.
 */
@Composable
fun WindowsScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val client = remember { RequestClient(context, Proto.STREAM_WINDOWS) }
  DisposableEffect(client) { onDispose { client.close() } }

  var tab by rememberSaveable { mutableStateOf(0) } // 0 windows, 1 apps
  var windows by remember { mutableStateOf<List<PcWindow>>(emptyList()) }
  var loaded by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf<Long?>(null) }
  var confirmClose by remember { mutableStateOf<PcWindow?>(null) }
  val refresh = remember { Channel<Unit>(Channel.CONFLATED) }

  var apps by remember { mutableStateOf<List<PcApp>?>(null) }
  var appsError by remember { mutableStateOf<String?>(null) }
  var query by rememberSaveable { mutableStateOf("") }
  var appsTry by remember { mutableStateOf(0) }

  BackHandler(onBack = onBack)

  LaunchedEffect(client) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      try {
        while (true) {
          var failed = false
          try {
            windows = withContext(Dispatchers.IO) { client.call(byteArrayOf(0), ::parseWindows) }
            loaded = true
            error = null
          } catch (e: CancellationException) {
            throw e
          } catch (_: Streams.NotPaired) {
            error = "Pair with a PC first."; failed = true
          } catch (_: RequestClient.PcTooOld) {
            error = "Update PC Remote on the PC to 1.4.26 or later to switch windows."; failed = true
          } catch (_: Exception) {
            error = "Can't reach the PC"; failed = true
          }
          withTimeoutOrNull(if (failed) 4000L else 3000L) { refresh.receive() }
        }
      } finally {
        client.disconnect()
      }
    }
  }

  // Apps load once, the first time the tab is opened.
  LaunchedEffect(tab, appsTry) {
    if (tab != 1 || apps != null) return@LaunchedEffect
    try {
      val list = withContext(Dispatchers.IO) { Streams.listApps(context) }
      apps = list
      appsError = if (list.isEmpty()) "No apps listed. Turn on \"Allow phones to browse and download files\" in the PC tray menu." else null
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      appsError = "Can't reach the PC"
    }
  }

  fun act(w: PcWindow, action: Int) {
    busy = w.id
    scope.launch {
      val ok = try {
        withContext(Dispatchers.IO) { client.ok(actionRequest(w.id, action)) }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        false
      }
      busy = null
      val name = w.title.take(40)
      val msg = when {
        !ok -> "Couldn't do that. The window may have closed."
        action == WinAction.FOCUS -> "Switched to $name"
        action == WinAction.CLOSE -> "Asked $name to close"
        else -> null
      }
      msg?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
      refresh.trySend(Unit)
    }
  }

  fun launch(a: PcApp) {
    scope.launch {
      val ok = runCatching { withContext(Dispatchers.IO) { Streams.launchApp(context, a.path) } }.getOrDefault(false)
      Toast.makeText(context, if (ok) "Opening ${a.name}" else "Couldn't open ${a.name}", Toast.LENGTH_SHORT).show()
      if (ok) {
        kotlinx.coroutines.delay(1500)
        refresh.trySend(Unit)
      }
    }
  }

  Box(Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding()) {
    Column(Modifier.fillMaxSize()) {
      Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) }
        Text("Windows & apps", style = MaterialTheme.typography.titleMedium, color = Jn.White, modifier = Modifier.weight(1f))
        if (tab == 0) IconButton(onClick = { refresh.trySend(Unit) }) { Icon(Icons.Filled.Refresh, "Refresh", tint = Jn.White) }
      }
      SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = Ui.ScreenPadding, vertical = 6.dp)) {
        listOf("Open windows", "Apps").forEachIndexed { i, label ->
          SegmentedButton(
            selected = tab == i, onClick = { tab = i },
            shape = SegmentedButtonDefaults.itemShape(i, 2), icon = {},
          ) { Text(label, maxLines = 1) }
        }
      }

      if (tab == 0) {
        // Desktop-wide shortcuts, sent as key combos.
        Row(
          Modifier.fillMaxWidth().padding(horizontal = Ui.ScreenPadding, vertical = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(onClick = { app.conn.combo(listOf(Vk.WIN, Vk.letter('D'))) }, modifier = Modifier.weight(1f)) {
            Text("Show desktop", maxLines = 1)
          }
          OutlinedButton(onClick = { app.conn.combo(listOf(Vk.WIN, Vk.TAB)) }, modifier = Modifier.weight(1f)) {
            Text("Task view", maxLines = 1)
          }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
          when {
            !loaded && error == null -> CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.Center), color = Jn.Red, strokeWidth = 2.5.dp)
            error != null && windows.isEmpty() -> Message(error.orEmpty(), Modifier.align(Alignment.Center)) { refresh.trySend(Unit) }
            windows.isEmpty() -> Message("No open windows", Modifier.align(Alignment.Center)) { refresh.trySend(Unit) }
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
              items(windows, key = { it.id }) { w ->
                WindowRow(
                  w, busy = busy == w.id,
                  onFocus = { act(w, WinAction.FOCUS) },
                  onMinimize = { act(w, WinAction.MINIMIZE) },
                  onMaximize = { act(w, WinAction.MAXIMIZE) },
                  onClose = { confirmClose = w },
                )
                HorizontalDivider(Modifier.padding(horizontal = Ui.ScreenPadding), color = Jn.Border)
              }
            }
          }
        }
      } else {
        OutlinedTextField(
          value = query, onValueChange = { query = it.take(60) },
          placeholder = { Text("Search apps") },
          leadingIcon = { Icon(Icons.Filled.Search, null) },
          trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear search") } },
          singleLine = true,
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
          modifier = Modifier.fillMaxWidth().padding(horizontal = Ui.ScreenPadding, vertical = 4.dp),
        )
        val list = apps
        val shown = remember(list, query) {
          val q = query.trim()
          list.orEmpty().filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
          when {
            list == null && appsError == null -> CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.Center), color = Jn.Red, strokeWidth = 2.5.dp)
            appsError != null -> Message(appsError.orEmpty(), Modifier.align(Alignment.Center)) { apps = null; appsError = null; appsTry++ }
            shown.isEmpty() -> Text("No apps match \"${query.trim()}\"", color = Jn.Muted, modifier = Modifier.align(Alignment.Center).padding(32.dp))
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
              items(shown, key = { it.path }) { a ->
                Text(
                  a.name, color = Jn.White, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.fillMaxWidth().clickable { launch(a) }
                    .padding(horizontal = Ui.ScreenPadding, vertical = 14.dp)
                    .semantics { contentDescription = "Open ${a.name} on the PC" },
                )
                HorizontalDivider(Modifier.padding(horizontal = Ui.ScreenPadding), color = Jn.Border)
              }
            }
          }
        }
      }
    }
  }

  confirmClose?.let { w ->
    AlertDialog(
      onDismissRequest = { confirmClose = null },
      containerColor = Jn.Dialog, titleContentColor = Jn.White, textContentColor = Jn.Muted,
      title = { Text("Close this window?", maxLines = 2) },
      text = { Text("${w.title}\n\nLike its X button: the app may ask on the PC to save first.") },
      confirmButton = { TextButton(onClick = { confirmClose = null; act(w, WinAction.CLOSE) }) { Text("Close", color = Jn.Red) } },
      dismissButton = { TextButton(onClick = { confirmClose = null }) { Text("Cancel", color = Jn.Muted) } },
    )
  }
}

@Composable
private fun WindowRow(w: PcWindow, busy: Boolean, onFocus: () -> Unit, onMinimize: () -> Unit, onMaximize: () -> Unit, onClose: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().clickable(onClick = onFocus).padding(start = Ui.ScreenPadding, end = 4.dp, top = 6.dp, bottom = 6.dp)
      .semantics { contentDescription = "Switch to ${w.title}" },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(w.title, color = if (w.front) Jn.White else Jn.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyLarge,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
      val state = when {
        w.front -> "In front"
        w.minimized -> "Minimized"
        else -> null
      }
      Text(
        listOfNotNull(w.app.ifBlank { null }, state).joinToString("  ·  "),
        color = if (w.front) Jn.Red else Jn.Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1,
      )
    }
    Spacer(Modifier.width(4.dp))
    if (busy) {
      CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), color = Jn.Red, strokeWidth = 2.dp)
    } else {
      IconButton(onClick = onMinimize) { Icon(Icons.Filled.Minimize, "Minimize", tint = Jn.Muted) }
      IconButton(onClick = onMaximize) {
        Icon(if (w.maximized) Icons.Filled.FilterNone else Icons.Filled.CropSquare, if (w.maximized) "Restore" else "Maximize", tint = Jn.Muted)
      }
      IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close window", tint = Jn.Muted) }
    }
  }
}

@Composable
private fun Message(text: String, modifier: Modifier, onRetry: () -> Unit) {
  Column(modifier.padding(Ui.ScreenPadding), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Jn.Muted)
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = onRetry) { Text("Retry", color = Jn.Red) }
  }
}

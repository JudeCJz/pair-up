@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.tasks

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.Proto
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import com.pcremote.app.ui.dotFamily
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val CONTROLS_OFF = "Turn on 'Allow power controls' in the PC tray menu"

private enum class Sort(val label: String) { CPU("CPU"), RAM("RAM"), NAME("Name") }

/** JNToolz-style task manager for the PC: list every 2 s, tap a task to end it. */
@Composable
fun TaskManagerScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val client = remember { TaskClient(context) }
  DisposableEffect(client) { onDispose { client.close() } }

  var tasks by remember { mutableStateOf<List<PcTask>>(emptyList()) }
  var loaded by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var controlsOff by remember { mutableStateOf(false) }
  var refreshing by remember { mutableStateOf(false) }
  var sort by rememberSaveable { mutableStateOf(Sort.CPU) }
  var appsOnly by rememberSaveable { mutableStateOf(true) }
  var query by rememberSaveable { mutableStateOf("") }
  var confirm by remember { mutableStateOf<PcTask?>(null) }
  var ending by remember { mutableStateOf<Int?>(null) }
  val refresh = remember { Channel<Unit>(Channel.CONFLATED) }
  val state by app.conn.state.collectAsState()
  val caps by app.conn.caps.collectAsState()

  BackHandler(onBack = onBack)

  // One stream while the screen is visible: list every 2 s (or at once on refresh), closed when hidden.
  LaunchedEffect(client) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      try {
        while (true) {
          var failed = false
          try {
            tasks = withContext(Dispatchers.IO) { client.list() }
            loaded = true
            error = null
            controlsOff = false
          } catch (e: CancellationException) {
            throw e
          } catch (_: TaskClient.ControlsOff) {
            controlsOff = true
            loaded = true
          } catch (_: Streams.NotPaired) {
            error = "Pair with a PC first."
            failed = true
          } catch (_: TaskClient.PcTooOld) {
            error = "Update PC Remote on the PC to 1.4 or later to use the task manager."
            failed = true
          } catch (_: Exception) {
            error = "Can't reach the PC"
            failed = true
          }
          refreshing = false
          // Slower retries while the PC is unreachable: no point hammering it.
          withTimeoutOrNull(if (failed) 4000L else 2000L) { refresh.receive() }
        }
      } finally {
        client.disconnect()
      }
    }
  }

  fun refreshNow() {
    refreshing = true
    refresh.trySend(Unit)
  }

  fun endTask(t: PcTask) {
    ending = t.pid
    scope.launch {
      val msg = try {
        when (withContext(Dispatchers.IO) { client.end(t.pid) }) {
          EndResult.OK -> "Ended ${t.name}"
          EndResult.FAILED -> "Couldn't end ${t.name}. Windows protects some tasks."
          EndResult.CONTROLS_OFF -> CONTROLS_OFF
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        "Can't reach the PC"
      }
      ending = null
      Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
      refresh.trySend(Unit)
    }
  }

  val shown = remember(tasks, sort, appsOnly, query) {
    val q = query.trim()
    tasks.asSequence()
      .filter { !appsOnly || it.app }
      .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) || it.title.contains(q, ignoreCase = true) }
      .sortedWith(
        when (sort) {
          Sort.CPU -> compareByDescending<PcTask> { it.cpuTenths }.thenByDescending { it.memMb }
          Sort.RAM -> compareByDescending<PcTask> { it.memMb }.thenByDescending { it.cpuTenths }
          Sort.NAME -> compareBy<PcTask, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.pid }
        },
      )
      .toList()
  }
  val maxCpu = shown.maxOfOrNull { it.cpuTenths } ?: 0
  val maxMem = shown.maxOfOrNull { it.memMb } ?: 0L

  Box(Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding()) {
    Column(Modifier.fillMaxSize()) {
      Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) }
        Column(Modifier.weight(1f)) {
          Text("Task manager", style = MaterialTheme.typography.titleMedium, color = Jn.White)
          if (loaded && tasks.isNotEmpty()) {
            val cpu = tasks.sumOf { it.cpuTenths }.coerceAtMost(1000)
            val mem = tasks.sumOf { it.memMb }
            Text(
              "${tasks.size} TASKS  CPU ${cpuText(cpu)}  RAM ${memText(mem)}",
              fontFamily = dotFamily(),
              fontSize = 12.sp,
              color = Jn.Muted,
              maxLines = 1,
            )
          }
        }
        IconButton(onClick = ::refreshNow) { Icon(Icons.Filled.Refresh, "Refresh", tint = Jn.White) }
      }

      OutlinedTextField(
        value = query,
        onValueChange = { query = it.take(60) },
        placeholder = { Text("Search") },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = {
          if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear search") }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Ui.ScreenPadding),
      )

      Row(
        Modifier.fillMaxWidth().padding(horizontal = Ui.ScreenPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        SingleChoiceSegmentedButtonRow(Modifier.weight(3f)) {
          Sort.entries.forEachIndexed { i, s ->
            SegmentedButton(
              selected = sort == s,
              onClick = { sort = s },
              shape = SegmentedButtonDefaults.itemShape(i, Sort.entries.size),
              icon = {},
            ) { Text(s.label, maxLines = 1) }
          }
        }
        SingleChoiceSegmentedButtonRow(Modifier.weight(2f)) {
          listOf(true to "Apps", false to "All").forEachIndexed { i, (v, label) ->
            SegmentedButton(
              selected = appsOnly == v,
              onClick = { appsOnly = v },
              shape = SegmentedButtonDefaults.itemShape(i, 2),
              icon = {},
            ) { Text(label, maxLines = 1) }
          }
        }
      }

      val tasksOff = state is LinkState.Online && caps and Proto.CAP_TASKS == 0
      if (controlsOff || (loaded && tasksOff)) {
        Text(
          if (controlsOff) CONTROLS_OFF else "$CONTROLS_OFF to end tasks.",
          style = MaterialTheme.typography.bodySmall,
          color = Jn.Red,
          modifier = Modifier.padding(horizontal = Ui.ScreenPadding, vertical = 4.dp),
        )
      }
      if (error != null && loaded && tasks.isNotEmpty()) {
        Text(
          "Not updating. ${error.orEmpty()}",
          style = MaterialTheme.typography.bodySmall,
          color = Jn.Muted,
          modifier = Modifier.padding(horizontal = Ui.ScreenPadding, vertical = 4.dp),
        )
      }

      PullToRefreshBox(isRefreshing = refreshing, onRefresh = ::refreshNow, modifier = Modifier.weight(1f).fillMaxWidth()) {
        when {
          !loaded && error == null -> CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.Center), color = Jn.Red, strokeWidth = 2.5.dp)
          !loaded || (error != null && tasks.isEmpty()) -> CenterMessage(error ?: "Can't reach the PC", Modifier.align(Alignment.Center), ::refreshNow)
          shown.isEmpty() -> {
            val msg = when {
              query.isNotBlank() -> "No tasks match \"${query.trim()}\""
              appsOnly && tasks.isNotEmpty() -> "No apps with windows. Try All."
              controlsOff -> CONTROLS_OFF
              else -> "No tasks"
            }
            // Scrollable so pull-to-refresh still works on an empty list.
            LazyColumn(Modifier.fillMaxSize()) {
              item { Text(msg, style = MaterialTheme.typography.bodyMedium, color = Jn.Muted, modifier = Modifier.fillMaxWidth().padding(32.dp)) }
            }
          }
          else -> LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Ui.ScreenPadding, end = Ui.ScreenPadding, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            items(shown, key = { it.pid }) { t ->
              val frac = when (sort) {
                Sort.RAM -> if (maxMem > 0) t.memMb.toFloat() / maxMem else 0f
                else -> t.cpuTenths / maxOf(maxCpu, 100).toFloat()
              }
              TaskRow(t, frac, ending = ending == t.pid) { if (ending == null) confirm = t }
            }
          }
        }
      }
    }
  }

  confirm?.let { t ->
    AlertDialog(
      onDismissRequest = { confirm = null },
      containerColor = Jn.Dialog,
      titleContentColor = Jn.White,
      textContentColor = Jn.Muted,
      title = { Text("End ${t.name}?", maxLines = 2, overflow = TextOverflow.Ellipsis) },
      text = {
        Text(
          (if (t.title.isNotBlank()) "${t.title}\n\n" else "") +
            "The task closes at once. Unsaved work in it will be lost.",
        )
      },
      confirmButton = {
        TextButton(onClick = { confirm = null; endTask(t) }) { Text("End task", color = Jn.Red) }
      },
      dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel", color = Jn.Muted) } },
    )
  }
}

@Composable
private fun CenterMessage(text: String, modifier: Modifier, onRetry: () -> Unit) {
  Column(modifier.padding(Ui.ScreenPadding), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Jn.Muted)
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = onRetry) { Text("Retry", color = Jn.Red) }
  }
}

@Composable
private fun TaskRow(t: PcTask, barFraction: Float, ending: Boolean, onClick: () -> Unit) {
  val shape = RoundedCornerShape(Ui.KeyRadius)
  val hot = t.cpuTenths >= 250 || t.memMb >= 4096
  Column(
    Modifier
      .fillMaxWidth()
      .clip(shape)
      .background(Jn.Card)
      .border(1.dp, Jn.Border, shape)
      .clickable(onClick = onClick)
      .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 8.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(t.name, style = MaterialTheme.typography.bodyLarge, color = Jn.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
          t.title.ifBlank { "PID ${t.pid}" },
          style = MaterialTheme.typography.labelSmall,
          color = Jn.Muted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Spacer(Modifier.width(12.dp))
      if (ending) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Jn.Red, strokeWidth = 2.dp)
      } else {
        Column(horizontalAlignment = Alignment.End) {
          Text(cpuText(t.cpuTenths), fontFamily = dotFamily(), fontSize = 16.sp, color = if (t.cpuTenths >= 250) Jn.Red else Jn.White, maxLines = 1)
          Text("${t.memMb} MB", fontFamily = dotFamily(), fontSize = 12.sp, color = Jn.Muted, maxLines = 1)
        }
      }
    }
    Spacer(Modifier.height(8.dp))
    Box(Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)).background(Jn.Border)) {
      Box(
        Modifier
          .fillMaxWidth(barFraction.coerceIn(0f, 1f))
          .height(2.dp)
          .background(if (hot) Jn.Red else Color(0xFFBDBDBD)),
      )
    }
  }
}

private fun cpuText(tenths: Int) = "${tenths / 10}.${tenths % 10}%"

private fun memText(mb: Long) = if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024.0) else "$mb MB"

package com.pairup.app.tasks

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pairup.app.net.Proto
import com.pairup.app.net.Streams
import com.pairup.app.ui.LeaveHandler
import com.pairup.app.ui.PageBack
import com.pairup.app.ui.PageTitle
import com.pairup.app.ui.Jn
import com.pairup.app.ui.Ui
import com.pairup.app.ui.dotFamily
import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class MixerApp(val pid: Int, val volume: Int, val muted: Boolean, val name: String)
data class MixerDevice(val default: Boolean, val id: String, val name: String)
data class Mixer(val master: Int, val masterMuted: Boolean, val apps: List<MixerApp>, val devices: List<MixerDevice>)

private fun parseMixer(r: ByteArray): Mixer {
  if (r.isEmpty() || r[0].toInt() != 0) throw IOException("The PC couldn't read its sound")
  val bb = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN)
  bb.position(1)
  try {
    val master = bb.get().toInt() and 0xFF
    val mute = bb.get().toInt() != 0
    val apps = List(bb.short.toInt() and 0xFFFF) {
      val pid = bb.int
      val vol = bb.get().toInt() and 0xFF
      val m = bb.get().toInt() != 0
      MixerApp(pid, vol, m, RequestClient.str(bb, r))
    }
    val devices = List(bb.get().toInt() and 0xFF) {
      val def = bb.get().toInt() != 0
      val id = RequestClient.str(bb, r)
      MixerDevice(def, id, RequestClient.str(bb, r))
    }
    return Mixer(master, mute, apps, devices)
  } catch (e: BufferUnderflowException) {
    throw IOException("Cut-off mixer answer", e)
  }
}

private fun req(vararg head: Byte, pid: Int? = null, tail: ByteArray = ByteArray(0)): ByteArray {
  val bb = ByteBuffer.allocate(head.size + (if (pid != null) 4 else 0) + tail.size).order(ByteOrder.LITTLE_ENDIAN)
  bb.put(head[0])
  if (pid != null) bb.putInt(pid)
  for (i in 1 until head.size) bb.put(head[i])
  bb.put(tail)
  return bb.array()
}

/**
 * v1.4.26 Volume mixer: master volume, each app playing sound, and the playback device, like the
 * Windows mixer. Refreshes every 2 s while visible (not while a slider is being dragged).
 */
@Composable
fun MixerScreen(onBack: () -> Unit, embedded: Boolean = false) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val client = remember { RequestClient(context, Proto.STREAM_MIXER) }
  DisposableEffect(client) { onDispose { client.close() } }

  var mixer by remember { mutableStateOf<Mixer?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  // Key of the slider being dragged ("master" or a pid): its value is ours until released.
  var dragging by remember { mutableStateOf<String?>(null) }
  val refresh = remember { Channel<Unit>(Channel.CONFLATED) }

  if (!embedded) LeaveHandler(onBack)

  LaunchedEffect(client) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      try {
        while (true) {
          var failed = false
          if (dragging == null) {
            try {
              mixer = withContext(Dispatchers.IO) { client.call(byteArrayOf(0), ::parseMixer) }
              error = null
            } catch (e: CancellationException) {
              throw e
            } catch (_: Streams.NotPaired) {
              error = "Pair with a PC first."; failed = true
            } catch (_: RequestClient.PcTooOld) {
              error = "Update Pair Up on the PC to 1.4.26 or later to use the mixer."; failed = true
            } catch (_: Exception) {
              error = "Can't reach the PC"; failed = true
            }
          }
          withTimeoutOrNull(if (failed) 4000L else 2000L) { refresh.receive() }
        }
      } finally {
        client.disconnect()
      }
    }
  }

  /** Sends one change; latest wins while dragging (the stream is synchronous, so they queue in order). */
  fun send(request: ByteArray, refreshAfter: Boolean = false) {
    scope.launch {
      val ok = runCatching { withContext(Dispatchers.IO) { client.ok(request) } }.getOrDefault(false)
      if (!ok) Toast.makeText(context, "The PC didn't take that change", Toast.LENGTH_SHORT).show()
      if (refreshAfter || !ok) refresh.trySend(Unit)
    }
  }

  fun update(f: (Mixer) -> Mixer) { mixer = mixer?.let(f) }

  Box(
    Modifier
      .fillMaxSize()
      .background(if (embedded) Jn.Card else Jn.Black)
      .then(if (embedded) Modifier else Modifier.safeDrawingPadding()),
  ) {
    Column(Modifier.fillMaxSize()) {
      Row(Modifier.fillMaxWidth().padding(top = if (embedded) 0.dp else 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!embedded) {
          PageBack(onBack)
          PageTitle("Volume mixer")
        } else {
          Spacer(Modifier.weight(1f))
        }
        IconButton(onClick = { refresh.trySend(Unit) }) { Icon(Icons.Filled.Refresh, "Refresh", tint = Jn.White) }
      }
      val m = mixer
      when {
        m == null && error == null -> Box(Modifier.fillMaxSize()) {
          CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.Center), color = Jn.Red, strokeWidth = 2.5.dp)
        }
        m == null -> Column(Modifier.fillMaxSize().padding(Ui.ScreenPadding), horizontalAlignment = Alignment.CenterHorizontally) {
          Spacer(Modifier.height(48.dp))
          Text(error.orEmpty(), color = Jn.Muted)
          TextButton(onClick = { refresh.trySend(Unit) }) { Text("Retry", color = Jn.Red) }
        }
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
          if (error != null) item {
            Text("Not updating. ${error.orEmpty()}", color = Jn.Muted, style = MaterialTheme.typography.bodySmall,
              modifier = Modifier.padding(horizontal = Ui.ScreenPadding, vertical = 4.dp))
          }
          item { Header("PC volume") }
          item {
            VolumeRow(
              name = "Master", volume = m.master, muted = m.masterMuted, strong = true,
              onMute = {
                update { it.copy(masterMuted = !it.masterMuted) }
                send(req(4, (if (!m.masterMuted) 1 else 0).toByte()))
              },
              onDrag = { v -> dragging = "master"; update { it.copy(master = v, masterMuted = if (v > 0) false else it.masterMuted) }; send(req(3, v.toByte())) },
              // Drag updates can overtake each other: settle on the final value.
              onDone = { v -> send(req(3, v.toByte())); dragging = null; refresh.trySend(Unit) },
            )
          }
          item { Header("Apps") }
          if (m.apps.isEmpty()) item {
            Text("No app is making sound right now.", color = Jn.Muted, style = MaterialTheme.typography.bodyMedium,
              modifier = Modifier.padding(horizontal = Ui.ScreenPadding, vertical = 8.dp))
          }
          items(m.apps, key = { "app-${it.pid}" }) { a ->
            VolumeRow(
              name = a.name, volume = a.volume, muted = a.muted,
              onMute = {
                update { mx -> mx.copy(apps = mx.apps.map { if (it.pid == a.pid) it.copy(muted = !it.muted) else it }) }
                send(req(2, (if (!a.muted) 1 else 0).toByte(), pid = a.pid))
              },
              onDrag = { v ->
                dragging = "app-${a.pid}"
                update { mx -> mx.copy(apps = mx.apps.map { if (it.pid == a.pid) it.copy(volume = v, muted = if (v > 0) false else it.muted) else it }) }
                send(req(1, v.toByte(), pid = a.pid))
              },
              onDone = { v -> send(req(1, v.toByte(), pid = a.pid)); dragging = null; refresh.trySend(Unit) },
            )
          }
          if (m.devices.isNotEmpty()) {
            item { Header("Play sound on") }
            items(m.devices, key = { "dev-${it.id}" }) { d ->
              Row(
                Modifier.fillMaxWidth().clickable(enabled = !d.default) {
                  update { mx -> mx.copy(devices = mx.devices.map { it.copy(default = it.id == d.id) }) }
                  send(req(5, tail = d.id.toByteArray(Charsets.UTF_8)), refreshAfter = true)
                }.padding(horizontal = Ui.ScreenPadding, vertical = 14.dp)
                  .semantics { contentDescription = if (d.default) "${d.name}, in use" else "Play PC sound on ${d.name}" },
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Box(
                  Modifier.size(10.dp).background(if (d.default) Jn.Red else Color.Transparent, CircleShape)
                    .border(1.dp, if (d.default) Jn.Red else Jn.Muted, CircleShape),
                )
                Spacer(Modifier.width(14.dp))
                Text(d.name, color = if (d.default) Jn.White else Jn.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun Header(text: String) {
  Text(
    text.uppercase(), style = MaterialTheme.typography.labelSmall, color = Jn.Muted,
    modifier = Modifier.padding(start = Ui.ScreenPadding, end = Ui.ScreenPadding, top = 18.dp, bottom = 2.dp),
  )
  HorizontalDivider(Modifier.padding(horizontal = Ui.ScreenPadding), color = Jn.Border)
}

@Composable
private fun VolumeRow(
  name: String,
  volume: Int,
  muted: Boolean,
  strong: Boolean = false,
  onMute: () -> Unit,
  onDrag: (Int) -> Unit,
  onDone: (Int) -> Unit,
) {
  Column(Modifier.fillMaxWidth().padding(start = Ui.ScreenPadding, end = 4.dp, top = 6.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(name, color = Jn.White, style = if (strong) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      Text(if (muted) "MUTED" else "$volume", fontFamily = dotFamily(), fontSize = 14.sp, color = if (muted) Jn.Red else Jn.Muted)
      IconButton(onClick = onMute) {
        Icon(
          if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
          if (muted) "Unmute $name" else "Mute $name",
          tint = if (muted) Jn.Red else Jn.White,
        )
      }
    }
    Slider(
      value = volume.toFloat(),
      onValueChange = { v -> v.toInt().coerceIn(0, 100).let { if (it != volume) onDrag(it) } },
      onValueChangeFinished = { onDone(volume) },
      valueRange = 0f..100f,
      colors = SliderDefaults.colors(thumbColor = Jn.Red, activeTrackColor = if (muted) Jn.Muted else Jn.Red),
      modifier = Modifier.padding(end = 12.dp).semantics { contentDescription = "$name volume" },
    )
  }
}

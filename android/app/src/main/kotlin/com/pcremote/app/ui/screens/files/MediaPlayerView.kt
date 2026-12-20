package com.pcremote.app.ui.screens.files

import android.media.MediaPlayer
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import com.pcremote.app.net.LocalMediaServer
import com.pcremote.app.net.RemoteEntry
import com.pcremote.app.net.Streams
import com.pcremote.app.ui.Jn
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Plays a PC video or song without saving it: a [LocalMediaServer] on 127.0.0.1 turns the
 * player's HTTP range requests into READ requests (kind 14), and a [VideoView] plays its URL.
 * Everything (player, server, READ streams) is released when this leaves the screen.
 */
@Composable
fun MediaPlayerView(
  entry: RemoteEntry,
  audio: Boolean,
  controlsVisible: Boolean,
  onToggleControls: () -> Unit,
  onHideControls: () -> Unit,
  onFailed: (String) -> Unit,
) {
  val context = LocalContext.current
  var server by remember { mutableStateOf<LocalMediaServer?>(null) }
  var view by remember { mutableStateOf<VideoView?>(null) }
  var prepared by remember { mutableStateOf(false) }
  var buffering by remember { mutableStateOf(false) }
  var playing by remember { mutableStateOf(false) }
  var duration by remember { mutableIntStateOf(0) }
  var position by remember { mutableIntStateOf(0) }
  var aspect by remember { mutableFloatStateOf(0f) }
  var dragging by remember { mutableStateOf(false) }
  var dragValue by remember { mutableFloatStateOf(0f) }
  var interaction by remember { mutableIntStateOf(0) }
  val failed by rememberUpdatedState(onFailed)
  val visibleNow by rememberUpdatedState(controlsVisible)
  val toggleNow by rememberUpdatedState(onToggleControls)

  // Open the READ stream (shows "can't read" / "browsing off" before any player starts), then the server.
  LaunchedEffect(entry.path) {
    val holder = AtomicReference<LocalMediaServer?>(null)
    try {
      withContext(Dispatchers.IO) {
        val rf = Streams.RemoteFile.open(context, entry.path)
        try {
          holder.set(LocalMediaServer(context.applicationContext, rf, entry.name, FileKinds.mimeOf(entry.name)))
        } catch (e: Exception) {
          rf.close()
          throw e
        }
      }
      server = holder.get()
    } catch (e: CancellationException) {
      holder.get()?.close()
      throw e
    } catch (e: Exception) {
      holder.get()?.close()
      failed(ViewerIo.errorText(e))
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      view?.let { v -> runCatching { v.stopPlayback() } }
      server?.close()
      view = null
      server = null
    }
  }

  // Position / state polling while the player exists.
  LaunchedEffect(view, prepared) {
    val v = view ?: return@LaunchedEffect
    if (!prepared) return@LaunchedEffect
    while (true) {
      runCatching {
        if (!dragging) position = v.currentPosition
        playing = v.isPlaying
        if (duration <= 0) duration = v.duration.coerceAtLeast(0)
      }
      delay(250)
    }
  }

  // Video controls hide themselves after 3 s of playing untouched.
  LaunchedEffect(controlsVisible, playing, interaction) {
    if (!audio && controlsVisible && playing) {
      delay(3000)
      onHideControls()
    }
  }

  Box(Modifier.fillMaxSize().background(Jn.Black), contentAlignment = Alignment.Center) {
    server?.let { srv ->
      Box(
        when {
          audio -> Modifier.size(1.dp) // sound only: no picture to show
          aspect > 0f -> Modifier.aspectRatio(aspect)
          else -> Modifier.fillMaxSize()
        },
      ) {
        AndroidView(
          factory = { ctx ->
            VideoView(ctx).apply {
              keepScreenOn = true
              setOnPreparedListener { mp ->
                prepared = true
                duration = mp.duration.coerceAtLeast(0)
                if (mp.videoWidth > 0 && mp.videoHeight > 0) aspect = mp.videoWidth.toFloat() / mp.videoHeight
                mp.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) aspect = w.toFloat() / h }
                start()
                playing = true
              }
              setOnInfoListener { _, what, _ ->
                when (what) {
                  MediaPlayer.MEDIA_INFO_BUFFERING_START -> buffering = true
                  MediaPlayer.MEDIA_INFO_BUFFERING_END, MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> buffering = false
                }
                false
              }
              setOnCompletionListener {
                playing = false
                if (!visibleNow) toggleNow()
              }
              setOnErrorListener { _, what, _ ->
                val lost = srv.lastError != null
                failed(
                  when {
                    lost -> ViewerIo.errorText(srv.lastError!!)
                    what == MediaPlayer.MEDIA_ERROR_SERVER_DIED -> "The phone's media player stopped. Try again."
                    else -> if (audio) "This phone can't play this audio file." else "This phone can't play this video."
                  },
                )
                true
              }
              setVideoURI(srv.url.toUri())
              post { view = this }
            }
          },
          modifier = Modifier.fillMaxSize(),
          onRelease = { v -> runCatching { v.stopPlayback() } },
        )
      }
    }

    if (audio) {
      Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
        Icon(Icons.Filled.MusicNote, null, tint = Jn.White, modifier = Modifier.size(96.dp))
        Spacer(Modifier.height(16.dp))
        Text(entry.name, color = Jn.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
      }
    }

    // Tap anywhere (over the video surface too) to show / hide the controls.
    Box(
      Modifier
        .fillMaxSize()
        .pointerInput(Unit) { detectTapGestures(onTap = { onToggleControls() }) },
    )

    if (!prepared || buffering) {
      CircularProgressIndicator(Modifier.size(36.dp), color = Jn.Red, strokeWidth = 2.5.dp)
    }

    if (controlsVisible || audio) {
      Column(
        Modifier
          .align(Alignment.BottomCenter)
          .fillMaxWidth()
          .background(Color(0xCC000000))
          .navigationBarsPadding()
          .padding(horizontal = 16.dp, vertical = 8.dp),
      ) {
        if (duration > 0) {
          val frac = if (dragging) dragValue else (position.toFloat() / duration).coerceIn(0f, 1f)
          Slider(
            value = frac,
            onValueChange = { dragging = true; dragValue = it; interaction++ },
            onValueChangeFinished = {
              view?.let { v -> runCatching { v.seekTo((dragValue * duration).toInt()) } }
              position = (dragValue * duration).toInt()
              dragging = false
            },
            colors = SliderDefaults.colors(
              thumbColor = Jn.Red,
              activeTrackColor = Jn.Red,
              inactiveTrackColor = Jn.Border,
            ),
            enabled = prepared,
          )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = {
            interaction++
            view?.let { v -> runCatching { v.seekTo((v.currentPosition - 10_000).coerceAtLeast(0)) } }
          }, enabled = prepared) { Icon(Icons.Filled.Replay10, "Back 10 seconds", tint = Jn.White) }
          IconButton(onClick = {
            interaction++
            view?.let { v ->
              runCatching { if (v.isPlaying) v.pause() else v.start() }
              playing = runCatching { v.isPlaying }.getOrDefault(false)
            }
          }, enabled = prepared) {
            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", tint = Jn.White, modifier = Modifier.size(32.dp))
          }
          IconButton(onClick = {
            interaction++
            view?.let { v -> runCatching { v.seekTo((v.currentPosition + 10_000).let { if (duration > 0) it.coerceAtMost(duration) else it }) } }
          }, enabled = prepared) { Icon(Icons.Filled.Forward10, "Forward 10 seconds", tint = Jn.White) }
          Spacer(Modifier.width(8.dp))
          val shown = if (dragging) (dragValue * duration).toInt() else position
          Text(
            if (duration > 0) "${clock(shown)} / ${clock(duration)}" else clock(shown),
            color = Jn.Muted,
            style = MaterialTheme.typography.labelMedium,
          )
        }
      }
    }
  }
}

private fun clock(ms: Int): String {
  val s = (ms / 1000).coerceAtLeast(0)
  return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
  else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

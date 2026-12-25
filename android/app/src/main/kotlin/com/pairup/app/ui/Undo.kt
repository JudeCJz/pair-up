package com.pairup.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * "Closed. Undo" for anything the user closes or deletes. The caller hides the thing at once and
 * calls [offer]; the real closing ([Item.commit]) happens when the time is up, even when the
 * screen is gone by then, and never when the user taps Undo. A second close finishes the first
 * one straight away, so at most one thing waits at a time.
 */
object Undo {
  class Item(val message: String, val millis: Long, val onUndo: () -> Unit, val commit: () -> Unit)

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val _current = MutableStateFlow<Item?>(null)
  val current: StateFlow<Item?> = _current.asStateFlow()
  private var job: Job? = null

  /** [commit] runs on the main thread: it must move slow work (network) off it itself. */
  fun offer(message: String, millis: Long = 7000, onUndo: () -> Unit, commit: () -> Unit) {
    finishNow()
    val item = Item(message, millis, onUndo, commit)
    _current.value = item
    job = scope.launch {
      delay(millis)
      if (_current.value === item) { _current.value = null; item.commit() }
    }
  }

  fun undo() {
    val item = _current.value ?: return
    job?.cancel()
    _current.value = null
    item.onUndo()
  }

  /** Does the pending close now (a new one is coming, or the app is going away). */
  fun finishNow() {
    val item = _current.value ?: return
    job?.cancel()
    _current.value = null
    item.commit()
  }
}

/** The bar at the bottom of the screen that belongs to [Undo]. */
@Composable
fun UndoHost(modifier: Modifier = Modifier) {
  val item by Undo.current.collectAsState()
  val it = item ?: return
  val left = remember(it) { Animatable(1f) }
  LaunchedEffect(it) { left.animateTo(0f, tween(it.millis.toInt(), easing = LinearEasing)) }
  Box(modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 12.dp), contentAlignment = Alignment.BottomCenter) {
    Column(Modifier.clip(RoundedCornerShape(14.dp)).background(Jn.Dialog).border(1.dp, Jn.Border, RoundedCornerShape(14.dp))) {
      Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(it.message, color = Jn.White, style = MaterialTheme.typography.bodyMedium, maxLines = 2, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
        TextButton(onClick = Undo::undo) { Text("Undo", color = Jn.Red) }
      }
      LinearProgressIndicator(progress = { left.value }, modifier = Modifier.fillMaxWidth(), color = Jn.Red, trackColor = Jn.Dialog, gapSize = 0.dp, drawStopIndicator = {})
    }
  }
}

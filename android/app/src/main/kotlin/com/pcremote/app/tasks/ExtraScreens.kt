package com.pcremote.app.tasks

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.ui.graphics.vector.ImageVector
import com.pcremote.app.projector.ProjectorScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Full-screen pages added in 1.4 (Task manager, Show on PC), opened from the More tab or a widget. */
enum class ExtraScreen { TASKS, PROJECTOR, WINDOWS, MIXER }

/**
 * Which extra page is open. Process-wide (not rememberSaveable) so MainActivity can open the task
 * manager from the widget's intent extra "open" = "tasks" without knowing the Compose tree.
 */
object ExtraScreens {
  private val _open = MutableStateFlow<ExtraScreen?>(null)
  val open: StateFlow<ExtraScreen?> = _open.asStateFlow()

  /** More-tab card icons (kept here so MoreScreen needs no extra imports). */
  val TasksIcon: ImageVector get() = Icons.AutoMirrored.Filled.ListAlt
  val ProjectorIcon: ImageVector get() = Icons.Filled.CastConnected
  val WindowsIcon: ImageVector get() = Icons.Filled.ViewQuilt
  val MixerIcon: ImageVector get() = Icons.Filled.Tune

  fun show(screen: ExtraScreen) { _open.value = screen }
  fun close() { _open.value = null }

  /** Handles MainActivity's intent: extra "open" = "tasks" (TASK_MANAGER widget action). */
  fun handleIntent(intent: Intent?) {
    if (intent?.getStringExtra("open") == "tasks") {
      intent.removeExtra("open") // don't reopen it on recreation
      show(ExtraScreen.TASKS)
    }
  }

  /** Draws the open page and returns true, or returns false when none is open. */
  @Composable
  fun drawOpen(): Boolean {
    val screen by open.collectAsState()
    when (screen) {
      ExtraScreen.TASKS -> TaskManagerScreen(onBack = ::close)
      ExtraScreen.PROJECTOR -> ProjectorScreen(onBack = ::close)
      ExtraScreen.WINDOWS -> WindowsScreen(onBack = ::close)
      ExtraScreen.MIXER -> MixerScreen(onBack = ::close)
      null -> return false
    }
    return true
  }
}

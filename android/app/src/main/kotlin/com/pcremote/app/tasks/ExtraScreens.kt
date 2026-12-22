package com.pcremote.app.tasks

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.automirrored.filled.ViewQuilt
import androidx.compose.ui.graphics.vector.ImageVector
import com.pcremote.app.projector.ProjectorScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Full-screen pages added in 1.4 (Task manager, Show on PC), opened from the More tab or a widget. */
enum class ExtraScreen { TASKS, PROJECTOR, WINDOWS, MIXER, TERMINAL, NOTIFICATIONS, VOICE }

/**
 * Which extra page is open. Process-wide (not rememberSaveable) so MainActivity can open the task
 * manager from the widget's intent extra "open" = "tasks" without knowing the Compose tree.
 */
object ExtraScreens {
  private val _open = MutableStateFlow<ExtraScreen?>(null)
  val open: StateFlow<ExtraScreen?> = _open.asStateFlow()

  /** More-tab card icons (kept here so MoreScreen needs no extra imports). */
  val TasksIcon: ImageVector get() = Icons.AutoMirrored.Filled.ListAlt
  val ProjectorIcon: ImageVector get() = Icons.Filled.Videocam
  val WindowsIcon: ImageVector get() = Icons.AutoMirrored.Filled.ViewQuilt
  val MixerIcon: ImageVector get() = Icons.Filled.Tune
  val TerminalIcon: ImageVector get() = Icons.Filled.Terminal
  val NotificationsIcon: ImageVector get() = Icons.Filled.Notifications
  val VoiceIcon: ImageVector get() = Icons.Filled.Mic

  fun show(screen: ExtraScreen) { _open.value = screen }
  fun close() { _open.value = null }

  /** Handles MainActivity's intent: extra "open" = "tasks" (TASK_MANAGER widget action). */
  fun handleIntent(intent: Intent?) {
    val screen = when (intent?.getStringExtra("open")) {
      "tasks" -> ExtraScreen.TASKS
      "voice" -> ExtraScreen.VOICE
      else -> return
    }
    intent.removeExtra("open") // don't reopen it on recreation
    show(screen)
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
      ExtraScreen.TERMINAL -> TerminalScreen(onBack = ::close)
      ExtraScreen.NOTIFICATIONS -> com.pcremote.app.notify.NotificationsScreen(onBack = ::close)
      ExtraScreen.VOICE -> com.pcremote.app.ui.screens.VoiceScreen(onBack = ::close)
      null -> return false
    }
    return true
  }
}

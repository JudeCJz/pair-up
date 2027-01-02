package com.pairup.app.tasks

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.automirrored.filled.ViewQuilt
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import com.pairup.app.projector.ProjectorScreen
import com.pairup.app.ui.screens.AppNav
import com.pairup.app.ui.screens.Go
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Full-screen pages added in 1.4 (Task manager, Show on PC), opened from the More tab or a widget. */
enum class ExtraScreen { TASKS, PROJECTOR, WINDOWS, MIXER, TERMINAL, VOICE, CHAT }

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
  val VoiceIcon: ImageVector get() = Icons.Filled.Mic
  val ChatIcon: ImageVector get() = Icons.AutoMirrored.Filled.Chat

  fun show(screen: ExtraScreen) { _open.value = screen }
  fun close() { _open.value = null }

  /** Handles MainActivity's intent: extra "open" = "tasks" (TASK_MANAGER widget action). */
  fun handleIntent(intent: Intent?) {
    val page = intent?.getStringExtra("open")
    // The page widgets.
    when (page) {
      "touchpad", "keyboard" -> Go.Page(page)
      "screen" -> Go.Watch
      "files" -> intent.getStringExtra("folder")?.let { Go.Folder(it) } ?: Go.Page(page)
      else -> null
    }?.let {
      intent?.removeExtra("open")
      AppNav.open(it)
      return
    }
    val screen = when (page) {
      "tasks" -> ExtraScreen.TASKS
      "voice" -> ExtraScreen.VOICE
      "chat" -> ExtraScreen.CHAT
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
      ExtraScreen.VOICE -> com.pairup.app.ui.screens.VoiceScreen(onBack = ::close)
      ExtraScreen.CHAT -> com.pairup.app.chat.ChatScreen(onBack = ::close)
      null -> return false
    }
    return true
  }

  /** Renders the active full-screen tool on top of the app with a smooth growing animation. */
  @Composable
  fun DrawOverlay() {
    val screen by open.collectAsState()
    var lastScreen by remember { mutableStateOf<ExtraScreen?>(null) }
    if (screen != null) lastScreen = screen
    val origin = com.pairup.app.ui.screens.MoreNav.tapOrigin
    AnimatedVisibility(
      visible = screen != null,
      enter = scaleIn(tween(240, easing = FastOutSlowInEasing), initialScale = 0.82f, transformOrigin = origin) +
        fadeIn(tween(180)),
      exit = scaleOut(tween(180, easing = FastOutSlowInEasing), targetScale = 0.86f, transformOrigin = origin) +
        fadeOut(tween(140)),
      modifier = Modifier.fillMaxSize(),
    ) {
      when (lastScreen) {
        ExtraScreen.TASKS -> TaskManagerScreen(onBack = ::close)
        ExtraScreen.PROJECTOR -> ProjectorScreen(onBack = ::close)
        ExtraScreen.WINDOWS -> WindowsScreen(onBack = ::close)
        ExtraScreen.MIXER -> MixerScreen(onBack = ::close)
        ExtraScreen.TERMINAL -> TerminalScreen(onBack = ::close)
        ExtraScreen.VOICE -> com.pairup.app.ui.screens.VoiceScreen(onBack = ::close)
        ExtraScreen.CHAT -> com.pairup.app.chat.ChatScreen(onBack = ::close)
        null -> Unit
      }
    }
  }
}

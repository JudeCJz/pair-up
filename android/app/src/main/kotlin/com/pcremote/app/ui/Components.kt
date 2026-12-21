package com.pcremote.app.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.app.App
import com.pcremote.app.data.Settings
import com.pcremote.app.net.LinkState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

val app get() = App.instance

/** Shared sizes so every screen looks the same. */
object Ui {
  val KeyRadius = 14.dp
  val SurfaceRadius = 20.dp
  val Gap = 8.dp
  val ScreenPadding = 16.dp
}

@Composable
fun settings(): Settings = app.prefs.settings.collectAsState().value

/** Short vibration on press, if the user has haptics turned on. */
@Composable
fun rememberHaptic(tone: ClickTone = ClickTone.KEY): () -> Unit {
  val h = LocalHapticFeedback.current
  val on = settings().haptics
  return remember(h, on, tone) {
    {
      ClickSound.play(tone)
      if (on) h.performHapticFeedback(HapticFeedbackType.VirtualKey)
    }
  }
}

/**
 * A button that reports press and release separately (holding mouse buttons, gamepad buttons,
 * auto-repeat). Several can be held at once with different fingers.
 *
 * - [onUp] gets `completed = false` when the touch was taken over (e.g. the list scrolled) or
 *   the button left the screen mid-press. It is ALWAYS called after [onDown], so nothing can
 *   stay held on the PC.
 * - With [releaseOnExit] = false the button stays pressed while the finger is anywhere on the
 *   screen (gamepad and mouse buttons, so a drifting thumb doesn't let go).
 */
@Composable
fun HoldButton(
  onDown: () -> Unit,
  onUp: (completed: Boolean) -> Unit,
  modifier: Modifier = Modifier,
  description: String,
  enabled: Boolean = true,
  releaseOnExit: Boolean = true,
  consumeTouch: Boolean = false,
  tone: ClickTone = ClickTone.KEY,
  shape: Shape = RoundedCornerShape(Ui.KeyRadius),
  color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
  pressedColor: Color = MaterialTheme.colorScheme.primary,
  content: @Composable (pressed: Boolean) -> Unit,
) {
  var pressed by remember { mutableStateOf(false) }
  val scale by animateFloatAsState(
    targetValue = if (pressed) 0.95f else 1f,
    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
    label = "btn-press",
  )
  val down by rememberUpdatedState(onDown)
  val up by rememberUpdatedState(onUp)
  val isEnabled by rememberUpdatedState(enabled)
  val haptic by rememberUpdatedState(rememberHaptic(tone))
  val scope = rememberCoroutineScope()
  Box(
    modifier
      .graphicsLayer { scaleX = scale; scaleY = scale }
      .then(
        when {
          !enabled -> Modifier.background(color, shape).border(1.dp, Jn.Border, shape)
          pressed -> Modifier.neuPressed(Ui.KeyRadius, pressedColor)
          else -> Modifier.neuRaised(Ui.KeyRadius, elevation = 4.dp, color = color)
        },
      )
      .clip(shape)
      .clearAndSetSemantics {
        role = Role.Button
        contentDescription = description
        if (!enabled) disabled()
        // TalkBack double-tap: hold briefly so the gamepad sender (60 Hz) sees the press.
        onClick {
          if (isEnabled) scope.launch { down(); delay(120); up(true) }
          true
        }
      }
      .pointerInput(Unit) {
        awaitEachGesture {
          val first = awaitFirstDown(requireUnconsumed = false)
          if (consumeTouch) first.consume()
          if (!isEnabled) {
            waitForUpOrCancellation()
            return@awaitEachGesture
          }
          pressed = true
          haptic()
          down()
          var completed = false
          try {
            if (releaseOnExit) {
              completed = waitForUpOrCancellation() != null
            } else {
              while (true) {
                val e = awaitPointerEvent()
                val c = e.changes.firstOrNull { it.id == first.id }
                if (c == null || !c.pressed) break
                c.consume()
              }
              completed = true
            }
          } finally {
            pressed = false
            up(completed)
          }
        }
      },
    contentAlignment = Alignment.Center,
  ) { content(pressed) }
}

/**
 * Standard remote key: icon and/or label, with an optional hint line such as "Ctrl+C".
 * It fires on release, so starting a scroll on a key never sends it. With [repeat], holding
 * it repeats like a real keyboard key.
 */
@Composable
fun KeyButton(
  label: String,
  onTap: () -> Unit,
  modifier: Modifier = Modifier,
  icon: ImageVector? = null,
  hint: String? = null,
  repeat: Boolean = false,
  height: Int = 56,
  emphasized: Boolean = false,
  enabled: Boolean = true,
  description: String? = null,
) {
  var held by remember { mutableStateOf(false) }
  var repeated by remember { mutableStateOf(false) }
  val tap by rememberUpdatedState(onTap)
  if (repeat) {
    LaunchedEffect(held) {
      if (held) {
        delay(450)
        repeated = true
        while (true) {
          tap()
          delay(55)
        }
      }
    }
  }
  val cs = MaterialTheme.colorScheme
  HoldButton(
    onDown = { held = true; repeated = false },
    onUp = { completed ->
      held = false
      if (completed && !repeated) tap()
    },
    modifier = modifier.height(height.dp),
    description = description ?: listOfNotNull(label.ifEmpty { null }, hint).joinToString(", "),
    enabled = enabled,
    color = when {
      !enabled -> cs.surfaceContainerLow
      emphasized -> cs.primary
      else -> cs.surfaceContainerHigh
    },
    pressedColor = if (emphasized) cs.primary.copy(alpha = 0.7f) else cs.primary,
  ) { pressed ->
    val fg = when {
      !enabled -> cs.onSurface.copy(alpha = 0.38f)
      emphasized || pressed -> cs.onPrimary
      else -> cs.onSurface
    }
    val hintColor = when {
      !enabled -> fg
      emphasized || pressed -> cs.onPrimary.copy(alpha = 0.88f)
      else -> cs.onSurfaceVariant
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 6.dp)) {
      if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(if (label.isEmpty()) 28.dp else 22.dp))
      if (label.isNotEmpty()) {
        // Shrinks long labels ("Page Down", "Task Manager") to fit instead of cutting them off.
        BasicText(
          label,
          style = TextStyle(color = fg, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
          maxLines = if (hint == null && icon == null) 2 else 1,
          autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = if (icon != null) 13.sp else 15.sp, stepSize = 0.5.sp),
        )
      }
      if (hint != null) {
        Text(hint, color = hintColor, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

@Composable
fun KeyRow(content: @Composable RowScope.() -> Unit) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Ui.Gap), content = content)
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
  Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = modifier.padding(top = 16.dp, bottom = 8.dp),
  )
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
  Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

@Composable
fun statusColor(state: LinkState): Color {
  val c = LocalStatusColors.current
  return when (state) {
    is LinkState.Online -> c.ok
    LinkState.Connecting, LinkState.Idle -> c.busy
    else -> c.bad
  }
}

fun statusText(state: LinkState, @Suppress("UNUSED_PARAMETER") caps: Int = 0): String = when (state) {
  // v1.4 B: " · USB" while the saved PC is reached over the USB cable.
  is LinkState.Online -> "Connected · ${state.rttMs} ms" +
    (if (com.pcremote.app.net.Discovery.viaUsb) " · USB" else "")
  LinkState.Connecting, LinkState.Idle -> "Connecting…"
  LinkState.Lost -> "Not reachable"
  LinkState.Unauthorized -> "Needs pairing"
}

@Composable
fun StatusDot(state: LinkState, size: Dp = 10.dp) {
  Box(Modifier.size(size).background(statusColor(state), CircleShape))
}

@Composable
fun Gap(h: Int = 8) = Spacer(Modifier.height(h.dp))

/** Dark neumorphic raised card container (flat inside, no nested card borders). */
@Composable
fun NeuCard(
  modifier: Modifier = Modifier,
  onClick: (() -> Unit)? = null,
  radius: Dp = Ui.KeyRadius,
  color: Color = Jn.Card,
  content: @Composable ColumnScope.() -> Unit,
) {
  val shape = RoundedCornerShape(radius)
  Column(
    modifier = modifier
      .neuRaised(radius, elevation = 4.dp, color = color)
      .clip(shape)
      .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    content = content,
  )
}

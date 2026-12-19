package com.pcremote.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.app.App
import com.pcremote.app.data.Settings
import kotlinx.coroutines.delay

val app get() = App.instance

@Composable
fun settings(): Settings = app.prefs.settings.collectAsState().value

/** Short vibration on press, if the user has haptics turned on. */
@Composable
fun rememberHaptic(): () -> Unit {
  val h = LocalHapticFeedback.current
  val on = settings().haptics
  return remember(h, on) { { if (on) h.performHapticFeedback(HapticFeedbackType.VirtualKey) } }
}

/**
 * A button that reports press and release separately (needed for holding mouse buttons,
 * gamepad buttons and auto-repeat). Several can be held at once with different fingers.
 */
@Composable
fun HoldButton(
  onDown: () -> Unit,
  onUp: () -> Unit,
  modifier: Modifier = Modifier,
  description: String,
  shape: Shape = RoundedCornerShape(14.dp),
  color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
  pressedColor: Color = MaterialTheme.colorScheme.primaryContainer,
  content: @Composable (pressed: Boolean) -> Unit,
) {
  var pressed by remember { mutableStateOf(false) }
  val down by rememberUpdatedState(onDown)
  val up by rememberUpdatedState(onUp)
  val haptic = rememberHaptic()
  Box(
    modifier
      .clip(shape)
      .background(if (pressed) pressedColor else color)
      .semantics {
        role = Role.Button
        contentDescription = description
        onClick { down(); up(); true }
      }
      .pointerInput(Unit) {
        awaitEachGesture {
          awaitFirstDown(requireUnconsumed = false)
          pressed = true
          haptic()
          down()
          waitForUpOrCancellation()
          pressed = false
          up()
        }
      },
    contentAlignment = Alignment.Center,
  ) { content(pressed) }
}

/**
 * Standard remote key: icon and/or label, with an optional hint line such as "Ctrl+C".
 * With [repeat], holding it repeats like a real keyboard key.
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
) {
  var held by remember { mutableStateOf(false) }
  val tap by rememberUpdatedState(onTap)
  if (repeat) {
    LaunchedEffect(held) {
      if (held) {
        delay(450)
        while (true) {
          tap()
          delay(55)
        }
      }
    }
  }
  val cs = MaterialTheme.colorScheme
  val base = if (emphasized) cs.primary else cs.surfaceContainerHigh
  val fg = when {
    !enabled -> cs.onSurface.copy(alpha = 0.38f)
    emphasized -> cs.onPrimary
    else -> cs.onSurface
  }
  HoldButton(
    onDown = { if (enabled) { held = true; tap() } },
    onUp = { held = false },
    modifier = modifier.height(height.dp),
    description = listOfNotNull(label, hint).joinToString(", "),
    color = if (enabled) base else cs.surfaceContainerLow,
    pressedColor = if (!enabled) cs.surfaceContainerLow else if (emphasized) cs.primary.copy(alpha = 0.75f) else cs.primaryContainer,
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 6.dp)) {
      if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(if (label.isEmpty()) 28.dp else 22.dp))
      if (label.isNotEmpty()) {
        Text(
          label,
          color = fg,
          fontSize = if (icon != null) 12.sp else 15.sp,
          fontWeight = FontWeight.Medium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          textAlign = TextAlign.Center,
        )
      }
      if (hint != null) {
        Text(hint, color = fg.copy(alpha = 0.65f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

@Composable
fun KeyRow(content: @Composable RowScope.() -> Unit) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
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
fun Gap(h: Int = 8) = Spacer(Modifier.height(h.dp))

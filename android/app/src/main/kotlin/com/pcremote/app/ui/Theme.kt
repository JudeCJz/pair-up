package com.pcremote.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Same blue / green / red as the PC tray icon, so both apps read as one product. */
object Brand {
  val Blue = Color(0xFF2563EB)
  val Green = Color(0xFF16A34A)
  val Amber = Color(0xFFD97706)
  val Red = Color(0xFFDC2626)
}

/** Status colours tuned per theme so the dot is visible on both light and dark bars. */
data class StatusColors(val ok: Color, val busy: Color, val bad: Color)

private val LightStatus = StatusColors(Brand.Green, Brand.Amber, Brand.Red)
private val DarkStatus = StatusColors(Color(0xFF4ADE80), Color(0xFFFBBF24), Color(0xFFF87171))

val LocalStatusColors = androidx.compose.runtime.staticCompositionLocalOf { LightStatus }

private val Light = lightColorScheme(
  primary = Brand.Blue,
  onPrimary = Color.White,
  primaryContainer = Color(0xFFDBE6FE),
  onPrimaryContainer = Color(0xFF0B2A6F),
  secondary = Color(0xFF475569),
  // Used for the selected bottom-tab pill and selected chips: must stand out from the surfaces.
  secondaryContainer = Color(0xFFC7D7FE),
  onSecondaryContainer = Color(0xFF0B2A6F),
  background = Color(0xFFF8FAFC),
  surface = Color(0xFFF8FAFC),
  surfaceVariant = Color(0xFFE2E8F0),
  surfaceContainerLowest = Color.White,
  surfaceContainerLow = Color(0xFFF1F5F9),
  surfaceContainer = Color(0xFFE9EEF5),
  surfaceContainerHigh = Color(0xFFE2E8F0),
  surfaceContainerHighest = Color(0xFFD8DEE8),
  // Slate ink instead of Material's default purple-grey, so text matches the blue/slate surfaces.
  onBackground = Color(0xFF0F172A),
  onSurface = Color(0xFF0F172A),
  onSurfaceVariant = Color(0xFF475569),
  outline = Color(0xFF64748B),
  outlineVariant = Color(0xFFCBD5E1),
  error = Brand.Red,
  onError = Color.White,
  errorContainer = Color(0xFFFEE2E2),
  onErrorContainer = Color(0xFF7F1D1D),
)

private val Dark = darkColorScheme(
  primary = Color(0xFF7FA6FA),
  onPrimary = Color(0xFF0B2A6F),
  primaryContainer = Color(0xFF1E3A8A),
  onPrimaryContainer = Color(0xFFDBE6FE),
  secondary = Color(0xFF94A3B8),
  secondaryContainer = Color(0xFF1E3A8A),
  onSecondaryContainer = Color(0xFFDBE6FE),
  background = Color(0xFF0B1120),
  surface = Color(0xFF0B1120),
  surfaceVariant = Color(0xFF1E293B),
  surfaceContainerLowest = Color(0xFF070C17),
  surfaceContainerLow = Color(0xFF111827),
  surfaceContainer = Color(0xFF162033),
  surfaceContainerHigh = Color(0xFF1E293B),
  surfaceContainerHighest = Color(0xFF27354A),
  onBackground = Color(0xFFF1F5F9),
  onSurface = Color(0xFFF1F5F9),
  onSurfaceVariant = Color(0xFF94A3B8),
  outline = Color(0xFF64748B),
  outlineVariant = Color(0xFF334155),
  error = Color(0xFFF87171),
  onError = Color(0xFF450A0A),
  errorContainer = Color(0xFF450A0A),
  onErrorContainer = Color(0xFFFECACA),
)

@Composable
fun PcRemoteTheme(theme: Int, content: @Composable () -> Unit) {
  val dark = when (theme) {
    1 -> false
    2 -> true
    else -> isSystemInDarkTheme()
  }
  androidx.compose.runtime.CompositionLocalProvider(LocalStatusColors provides if (dark) DarkStatus else LightStatus) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
  }
}

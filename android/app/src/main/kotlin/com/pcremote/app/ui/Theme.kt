package com.pcremote.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * JNToolz look (Nothing OS): pure AMOLED black, #141414 cards with a #222222 hairline,
 * white ink, #8E8E8E muted grey and ONE red accent. Same values as JNToolz's UiColors.
 */
object Jn {
  val Black = Color(0xFF000000)
  val Card = Color(0xFF141414)
  val Dialog = Color(0xFF161616)
  val Raised = Color(0xFF1C1C1C)
  val Border = Color(0xFF222222)
  val White = Color(0xFFFFFFFF)
  val Muted = Color(0xFF8E8E8E)
  val Red = Color(0xFFFF2E2E)
  /** Default widget card (JNToolz WidgetTheme.DEFAULT_CARD). */
  val WidgetCard = Color(0xFF202121)
}

/** Kept for older call sites: the accent everywhere is JNToolz red. */
object Brand {
  val Blue = Jn.Red
  val Green = Jn.White
  val Amber = Jn.Muted
  val Red = Jn.Red
}

/** Connection dot: white = connected, grey = connecting, red = problem (Nothing-style, no traffic lights). */
data class StatusColors(val ok: Color, val busy: Color, val bad: Color)

val LocalStatusColors = staticCompositionLocalOf { StatusColors(Jn.White, Jn.Muted, Jn.Red) }

private val Amoled = darkColorScheme(
  primary = Jn.Red,
  onPrimary = Jn.White,
  primaryContainer = Color(0xFF3A0D0D),
  onPrimaryContainer = Color(0xFFFFD2D2),
  secondary = Jn.Muted,
  onSecondary = Jn.Black,
  secondaryContainer = Color(0xFF2A2A2A),
  onSecondaryContainer = Jn.White,
  tertiary = Jn.White,
  background = Jn.Black,
  onBackground = Jn.White,
  surface = Jn.Black,
  onSurface = Jn.White,
  surfaceVariant = Jn.Card,
  onSurfaceVariant = Jn.Muted,
  surfaceContainerLowest = Jn.Black,
  surfaceContainerLow = Color(0xFF0B0B0B),
  surfaceContainer = Color(0xFF101010),
  surfaceContainerHigh = Jn.Card,
  surfaceContainerHighest = Jn.Raised,
  surfaceBright = Jn.Raised,
  outline = Color(0xFF3A3A3A),
  outlineVariant = Jn.Border,
  error = Color(0xFFFF5A5A),
  onError = Jn.White,
  errorContainer = Color(0xFF2A0B0B),
  onErrorContainer = Color(0xFFFFC2C2),
  inverseSurface = Jn.White,
  inverseOnSurface = Jn.Black,
  scrim = Jn.Black,
)

/** Titles in NType (Nothing's headline face) when the phone has it, else a monospace like JNToolz. */
private fun typography(): Typography {
  val head = if (NothingFonts.available(NothingFont.NTYPE_HEADLINE)) NothingFonts.family(NothingFont.NTYPE_HEADLINE) else FontFamily.Monospace
  val base = Typography()
  fun TextStyle.h(spacing: Float = 0.5f) = copy(fontFamily = head, letterSpacing = spacing.sp)
  return base.copy(
    headlineSmall = base.headlineSmall.h(),
    titleLarge = base.titleLarge.h().copy(fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.h(),
    titleSmall = base.titleSmall.h(1.5f).copy(fontWeight = FontWeight.Bold),
    labelLarge = base.labelLarge.h(),
  )
}

/** Dot-matrix numbers (Ndot 57) for stats and big values; falls back to a light system face. */
fun dotFamily(): FontFamily = NothingFonts.family(NothingFont.NDOT_57)

@Composable
fun PcRemoteTheme(@Suppress("UNUSED_PARAMETER") theme: Int = 0, content: @Composable () -> Unit) {
  // JNToolz is AMOLED-only; the old light/dark choice no longer applies.
  val typo = remember { typography() }
  CompositionLocalProvider(LocalStatusColors provides StatusColors(Jn.White, Jn.Muted, Jn.Red)) {
    MaterialTheme(colorScheme = Amoled, typography = typo, content = content)
  }
}

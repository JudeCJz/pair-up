package com.pcremote.app.ui

import android.graphics.BlurMaskFilter
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Dark Neumorphic palette: soft charcoal base (#1A1B1E), extruded surfaces (#1F2126) with
 * top-left light (#292C33) and bottom-right dark (#0E0F12) shadows, crisp white ink, muted
 * grey, and ONE red accent.
 */
object Jn {
  val Black = Color(0xFF1A1B1E)
  val Card = Color(0xFF1F2126)
  val Dialog = Color(0xFF212328)
  val Raised = Color(0xFF25282E)
  val Border = Color(0xFF2B2E36)
  val LightShadow = Color(0xFF2B2E36)
  val DarkShadow = Color(0xFF0E0F12)
  val White = Color(0xFFF2F3F5)
  val Muted = Color(0xFF8E9299)
  val Red = Color(0xFFFF2E2E)
  /** Default widget card (kept for home-screen widgets). */
  val WidgetCard = Color(0xFF202121)
}

/** Kept for older call sites: the accent everywhere is red. */
object Brand {
  val Blue = Jn.Red
  val Green = Jn.White
  val Amber = Jn.Muted
  val Red = Jn.Red
}

/** Connection dot: white = connected, grey = connecting, red = problem. */
data class StatusColors(val ok: Color, val busy: Color, val bad: Color)

val LocalStatusColors = staticCompositionLocalOf { StatusColors(Jn.White, Jn.Muted, Jn.Red) }

private val DarkNeumorphic = darkColorScheme(
  primary = Jn.Red,
  onPrimary = Jn.White,
  primaryContainer = Color(0xFF3E1416),
  onPrimaryContainer = Color(0xFFFFD6D6),
  secondary = Jn.Muted,
  onSecondary = Jn.Black,
  secondaryContainer = Jn.Raised,
  onSecondaryContainer = Jn.White,
  tertiary = Jn.White,
  background = Jn.Black,
  onBackground = Jn.White,
  surface = Jn.Black,
  onSurface = Jn.White,
  surfaceVariant = Jn.Card,
  onSurfaceVariant = Jn.Muted,
  surfaceContainerLowest = Jn.DarkShadow,
  surfaceContainerLow = Color(0xFF17181B),
  surfaceContainer = Jn.Black,
  surfaceContainerHigh = Jn.Card,
  surfaceContainerHighest = Jn.Raised,
  surfaceBright = Jn.Raised,
  outline = Color(0xFF3B3F4A),
  outlineVariant = Jn.Border,
  error = Color(0xFFFF5A5A),
  onError = Jn.White,
  errorContainer = Color(0xFF361214),
  onErrorContainer = Color(0xFFFFC2C2),
  inverseSurface = Jn.White,
  inverseOnSurface = Jn.Black,
  scrim = Color(0xFF0A0B0D),
)

/** Soft extruded dark neumorphic surface: top-left highlight shadow + bottom-right drop shadow. */
fun Modifier.neuRaised(
  cornerRadius: Dp = 14.dp,
  elevation: Dp = 5.dp,
  color: Color = Jn.Card,
): Modifier = drawBehind {
  val r = cornerRadius.toPx()
  val d = elevation.toPx()
  val blur = (d * 1.6f).coerceAtLeast(1f)
  drawIntoCanvas { canvas ->
    val p = Paint().asFrameworkPaint().apply {
      isAntiAlias = true
      maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
    }
    p.color = Jn.LightShadow.copy(alpha = 0.75f).toArgb()
    canvas.nativeCanvas.drawRoundRect(-d * 0.7f, -d * 0.7f, size.width - d * 0.7f, size.height - d * 0.7f, r, r, p)
    p.color = Jn.DarkShadow.copy(alpha = 0.92f).toArgb()
    canvas.nativeCanvas.drawRoundRect(d, d, size.width + d, size.height + d, r, r, p)
  }
  drawRoundRect(color = color, cornerRadius = CornerRadius(r, r))
  drawRoundRect(
    brush = Brush.linearGradient(
      colors = listOf(Color.White.copy(alpha = 0.06f), Color.Transparent, Color.Black.copy(alpha = 0.16f)),
      start = Offset.Zero,
      end = Offset(size.width, size.height),
    ),
    cornerRadius = CornerRadius(r, r),
    style = Stroke(width = 1.dp.toPx()),
  )
}

/** Soft recessed/inset dark neumorphic surface (tactile pressed state or concave pad/well). */
fun Modifier.neuPressed(
  cornerRadius: Dp = 14.dp,
  color: Color = Color(0xFF151619),
): Modifier = drawWithContent {
  val r = cornerRadius.toPx()
  drawRoundRect(color = color, cornerRadius = CornerRadius(r, r))
  drawRoundRect(
    brush = Brush.linearGradient(
      colors = listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent, Color.White.copy(alpha = 0.04f)),
      start = Offset.Zero,
      end = Offset(size.width, size.height),
    ),
    cornerRadius = CornerRadius(r, r),
  )
  drawRoundRect(
    brush = Brush.linearGradient(
      colors = listOf(Jn.DarkShadow.copy(alpha = 0.9f), Color.Transparent, Jn.LightShadow.copy(alpha = 0.45f)),
      start = Offset.Zero,
      end = Offset(size.width, size.height),
    ),
    cornerRadius = CornerRadius(r, r),
    style = Stroke(width = 1.5.dp.toPx()),
  )
  drawContent()
}

/** Switches cleanly between [neuRaised] and [neuPressed]. */
fun Modifier.neuSurface(
  pressed: Boolean,
  cornerRadius: Dp = 14.dp,
  color: Color = Jn.Card,
  pressedColor: Color = Color(0xFF151619),
): Modifier = if (pressed) neuPressed(cornerRadius, pressedColor) else neuRaised(cornerRadius, color = color)

/** Titles in NType (Nothing's headline face) when the phone has it, else a monospace face. */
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
  val typo = remember { typography() }
  CompositionLocalProvider(LocalStatusColors provides StatusColors(Jn.White, Jn.Muted, Jn.Red)) {
    MaterialTheme(colorScheme = DarkNeumorphic, typography = typo, content = content)
  }
}

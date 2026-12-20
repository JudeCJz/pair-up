package com.pcremote.app.ui

import android.graphics.BlurMaskFilter
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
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

data class AppThemeSpec(
  val id: Int,
  val name: String,
  val base: Color,
  val card: Color,
  val dialog: Color,
  val raised: Color,
  val pressed: Color,
  val border: Color,
  val lightShadow: Color,
  val darkShadow: Color,
  val ink: Color,
  val muted: Color,
  val accent: Color,
  val isLight: Boolean = false,
)

val AppThemes = listOf(
  AppThemeSpec(
    id = 0, name = "Obsidian Red",
    base = Color(0xFF1A1B1E), card = Color(0xFF1F2126), dialog = Color(0xFF212328),
    raised = Color(0xFF25282E), pressed = Color(0xFF141518), border = Color(0xFF2B2E36),
    lightShadow = Color(0xFF2B2E36), darkShadow = Color(0xFF0E0F12),
    ink = Color(0xFFF2F3F5), muted = Color(0xFF8E9299), accent = Color(0xFFFF2E2E),
  ),
  AppThemeSpec(
    id = 1, name = "Midnight Blue",
    base = Color(0xFF151922), card = Color(0xFF1A202B), dialog = Color(0xFF1C222E),
    raised = Color(0xFF212836), pressed = Color(0xFF10131A), border = Color(0xFF283040),
    lightShadow = Color(0xFF262E3E), darkShadow = Color(0xFF0A0D13),
    ink = Color(0xFFF0F4FA), muted = Color(0xFF8892A6), accent = Color(0xFF3B82F6),
  ),
  AppThemeSpec(
    id = 2, name = "Forest Emerald",
    base = Color(0xFF151D1A), card = Color(0xFF1A2420), dialog = Color(0xFF1C2622),
    raised = Color(0xFF212D28), pressed = Color(0xFF101614), border = Color(0xFF283630),
    lightShadow = Color(0xFF273630), darkShadow = Color(0xFF0A0F0D),
    ink = Color(0xFFF0F6F4), muted = Color(0xFF889B93), accent = Color(0xFF10B981),
  ),
  AppThemeSpec(
    id = 3, name = "Amber Gold",
    base = Color(0xFF1D1A16), card = Color(0xFF231F1A), dialog = Color(0xFF25211C),
    raised = Color(0xFF2B2620), pressed = Color(0xFF161310), border = Color(0xFF363028),
    lightShadow = Color(0xFF352F27), darkShadow = Color(0xFF0F0D0A),
    ink = Color(0xFFF7F3EE), muted = Color(0xFFA19688), accent = Color(0xFFF59E0B),
  ),
  AppThemeSpec(
    id = 4, name = "Soft Light",
    base = Color(0xFFE3E6EC), card = Color(0xFFE8EBF0), dialog = Color(0xFFECEFF4),
    raised = Color(0xFFF1F3F7), pressed = Color(0xFFD5D9E1), border = Color(0xFFC8CDD7),
    lightShadow = Color(0xFFFFFFFF), darkShadow = Color(0xFFB8BEC9),
    ink = Color(0xFF181A1F), muted = Color(0xFF646B78), accent = Color(0xFFE52525),
    isLight = true,
  ),
)

/** Active Neumorphic palette (updated live when the user switches color themes in Settings). */
object Jn {
  var Black by mutableStateOf(AppThemes[0].base)
  var Card by mutableStateOf(AppThemes[0].card)
  var Dialog by mutableStateOf(AppThemes[0].dialog)
  var Raised by mutableStateOf(AppThemes[0].raised)
  var Pressed by mutableStateOf(AppThemes[0].pressed)
  var Border by mutableStateOf(AppThemes[0].border)
  var LightShadow by mutableStateOf(AppThemes[0].lightShadow)
  var DarkShadow by mutableStateOf(AppThemes[0].darkShadow)
  var White by mutableStateOf(AppThemes[0].ink)
  var Muted by mutableStateOf(AppThemes[0].muted)
  var Red by mutableStateOf(AppThemes[0].accent)
  var IsLight by mutableStateOf(false)
  /** Default widget card (kept for home-screen widgets). */
  val WidgetCard = Color(0xFF202121)

  internal fun apply(spec: AppThemeSpec) {
    Black = spec.base
    Card = spec.card
    Dialog = spec.dialog
    Raised = spec.raised
    Pressed = spec.pressed
    Border = spec.border
    LightShadow = spec.lightShadow
    DarkShadow = spec.darkShadow
    White = spec.ink
    Muted = spec.muted
    Red = spec.accent
    IsLight = spec.isLight
  }
}

/** Kept for older call sites: points to active theme accent/ink. */
object Brand {
  val Blue get() = Jn.Red
  val Green get() = Jn.White
  val Amber get() = Jn.Muted
  val Red get() = Jn.Red
}

/** Connection dot: ink = connected, grey = connecting, accent = problem. */
data class StatusColors(val ok: Color, val busy: Color, val bad: Color)

val LocalStatusColors = staticCompositionLocalOf { StatusColors(Jn.White, Jn.Muted, Jn.Red) }

private fun buildColorScheme(s: AppThemeSpec) = if (s.isLight) {
  lightColorScheme(
    primary = s.accent,
    onPrimary = Color.White,
    primaryContainer = s.accent.copy(alpha = 0.14f),
    onPrimaryContainer = s.accent,
    secondary = s.muted,
    onSecondary = Color.White,
    secondaryContainer = s.raised,
    onSecondaryContainer = s.ink,
    tertiary = s.ink,
    background = s.base,
    onBackground = s.ink,
    surface = s.base,
    onSurface = s.ink,
    surfaceVariant = s.card,
    onSurfaceVariant = s.muted,
    surfaceContainerLowest = s.pressed,
    surfaceContainerLow = s.base,
    surfaceContainer = s.card,
    surfaceContainerHigh = s.card,
    surfaceContainerHighest = s.raised,
    surfaceBright = s.raised,
    outline = s.border,
    outlineVariant = s.border,
    error = Color(0xFFD92D20),
    onError = Color.White,
    errorContainer = Color(0xFFFEE4E2),
    onErrorContainer = Color(0xFF912018),
    inverseSurface = s.ink,
    inverseOnSurface = s.base,
    scrim = Color.Black,
  )
} else {
  darkColorScheme(
    primary = s.accent,
    onPrimary = Color.White,
    primaryContainer = s.accent.copy(alpha = 0.22f),
    onPrimaryContainer = Color.White,
    secondary = s.muted,
    onSecondary = s.base,
    secondaryContainer = s.raised,
    onSecondaryContainer = s.ink,
    tertiary = s.ink,
    background = s.base,
    onBackground = s.ink,
    surface = s.base,
    onSurface = s.ink,
    surfaceVariant = s.card,
    onSurfaceVariant = s.muted,
    surfaceContainerLowest = s.darkShadow,
    surfaceContainerLow = s.pressed,
    surfaceContainer = s.base,
    surfaceContainerHigh = s.card,
    surfaceContainerHighest = s.raised,
    surfaceBright = s.raised,
    outline = s.border,
    outlineVariant = s.border,
    error = Color(0xFFFF5A5A),
    onError = Color.White,
    errorContainer = Color(0xFF361214),
    onErrorContainer = Color(0xFFFFC2C2),
    inverseSurface = s.ink,
    inverseOnSurface = s.base,
    scrim = Color(0xFF0A0B0D),
  )
}

/** Soft extruded neumorphic surface: top-left highlight shadow + bottom-right drop shadow. */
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
    p.color = Jn.LightShadow.copy(alpha = if (Jn.IsLight) 0.9f else 0.75f).toArgb()
    canvas.nativeCanvas.drawRoundRect(-d * 0.7f, -d * 0.7f, size.width - d * 0.7f, size.height - d * 0.7f, r, r, p)
    p.color = Jn.DarkShadow.copy(alpha = if (Jn.IsLight) 0.7f else 0.92f).toArgb()
    canvas.nativeCanvas.drawRoundRect(d, d, size.width + d, size.height + d, r, r, p)
  }
  drawRoundRect(color = color, cornerRadius = CornerRadius(r, r))
  drawRoundRect(
    brush = Brush.linearGradient(
      colors = listOf(Color.White.copy(alpha = if (Jn.IsLight) 0.55f else 0.06f), Color.Transparent, Color.Black.copy(alpha = 0.14f)),
      start = Offset.Zero,
      end = Offset(size.width, size.height),
    ),
    cornerRadius = CornerRadius(r, r),
    style = Stroke(width = 1.dp.toPx()),
  )
}

/** Soft recessed/inset neumorphic surface (tactile pressed state or concave pad/well). */
fun Modifier.neuPressed(
  cornerRadius: Dp = 14.dp,
  color: Color = Jn.Pressed,
): Modifier = drawWithContent {
  val r = cornerRadius.toPx()
  drawRoundRect(color = color, cornerRadius = CornerRadius(r, r))
  drawRoundRect(
    brush = Brush.linearGradient(
      colors = listOf(Color.Black.copy(alpha = if (Jn.IsLight) 0.18f else 0.45f), Color.Transparent, Color.White.copy(alpha = if (Jn.IsLight) 0.45f else 0.04f)),
      start = Offset.Zero,
      end = Offset(size.width, size.height),
    ),
    cornerRadius = CornerRadius(r, r),
  )
  drawRoundRect(
    brush = Brush.linearGradient(
      colors = listOf(Jn.DarkShadow.copy(alpha = 0.85f), Color.Transparent, Jn.LightShadow.copy(alpha = 0.55f)),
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
  pressedColor: Color = Jn.Pressed,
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
fun PcRemoteTheme(theme: Int = 0, content: @Composable () -> Unit) {
  val spec = AppThemes.getOrElse(theme) { AppThemes[0] }
  Jn.apply(spec)
  val scheme = remember(spec) { buildColorScheme(spec) }
  val typo = remember { typography() }
  CompositionLocalProvider(LocalStatusColors provides StatusColors(Jn.White, Jn.Muted, Jn.Red)) {
    MaterialTheme(colorScheme = scheme, typography = typo, content = content)
  }
}

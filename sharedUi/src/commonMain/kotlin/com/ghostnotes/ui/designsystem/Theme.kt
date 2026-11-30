package com.ghostnotes.ui.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Raw palette. Screens use semantic tokens (MaterialTheme.colorScheme / [GhostTheme.colors]), not these. */
object GhostPalette {
    val Background = Color(0xFF0D1216)
    val BackgroundSecondary = Color(0xFF141B20)
    val SurfaceElevated = Color(0xFF1B242C)
    val SurfaceHighest = Color(0xFF222D36)
    val TextPrimary = Color(0xFFEDF2F4)
    val TextSecondary = Color(0xFF8C9FA8)
    val TextTertiary = Color(0xFF5E707A)
    val Accent = Color(0xFF8EB89D)
    val GlowMoss = Color(0xFF4A6354)
    val GlowDeep = Color(0xFF284635)
    val GlowSlate = Color(0xFF344552)
    val Outline = Color(0xFF26323B)
    val OutlineStrong = Color(0xFF3A4852)
    val Warning = Color(0xFFD8B46C)
    val Danger = Color(0xFFE0877C)
    val Info = Color(0xFF8FB3C9)
}

/** Ghost Notes tokens that Material3's scheme has no slot for. */
@Immutable
data class GhostColors(
    val glowMoss: Color = GhostPalette.GlowMoss,
    val glowDeep: Color = GhostPalette.GlowDeep,
    val glowSlate: Color = GhostPalette.GlowSlate,
    val textTertiary: Color = GhostPalette.TextTertiary,
    val positive: Color = GhostPalette.Accent,
    val warning: Color = GhostPalette.Warning,
    val danger: Color = GhostPalette.Danger,
    val info: Color = GhostPalette.Info,
    val outlineStrong: Color = GhostPalette.OutlineStrong,
)

@Immutable
data class GhostSpacing(
    val xxs: androidx.compose.ui.unit.Dp = 2.dp,
    val xs: androidx.compose.ui.unit.Dp = 4.dp,
    val sm: androidx.compose.ui.unit.Dp = 8.dp,
    val md: androidx.compose.ui.unit.Dp = 12.dp,
    val lg: androidx.compose.ui.unit.Dp = 16.dp,
    val xl: androidx.compose.ui.unit.Dp = 24.dp,
    val xxl: androidx.compose.ui.unit.Dp = 32.dp,
    /** Horizontal page margin for top-level screens. */
    val page: androidx.compose.ui.unit.Dp = 20.dp,
    /** Readable maximum content width on tablets and in landscape. */
    val maxContentWidth: androidx.compose.ui.unit.Dp = 720.dp,
)

/** Text styles beyond the Material type scale, such as mono for coordinates and identifiers. */
@Immutable
data class GhostTextStyles(
    val mono: TextStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.2.sp),
    val overline: TextStyle = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 1.6.sp),
)

val LocalGhostColors = staticCompositionLocalOf { GhostColors() }
val LocalGhostSpacing = staticCompositionLocalOf { GhostSpacing() }
val LocalGhostTextStyles = staticCompositionLocalOf { GhostTextStyles() }

/** Turns off decorative motion. Comes from the user's Reduce motion setting. */
val LocalReduceMotion = staticCompositionLocalOf { false }

private val GhostColorScheme = darkColorScheme(
    primary = GhostPalette.Accent,
    onPrimary = GhostPalette.Background,
    primaryContainer = GhostPalette.GlowDeep,
    onPrimaryContainer = GhostPalette.TextPrimary,
    secondary = GhostPalette.GlowMoss,
    onSecondary = GhostPalette.TextPrimary,
    secondaryContainer = GhostPalette.GlowSlate,
    onSecondaryContainer = GhostPalette.TextPrimary,
    tertiary = GhostPalette.Info,
    onTertiary = GhostPalette.Background,
    background = GhostPalette.Background,
    onBackground = GhostPalette.TextPrimary,
    surface = GhostPalette.Background,
    onSurface = GhostPalette.TextPrimary,
    surfaceVariant = GhostPalette.SurfaceElevated,
    onSurfaceVariant = GhostPalette.TextSecondary,
    surfaceContainerLowest = GhostPalette.Background,
    surfaceContainerLow = GhostPalette.BackgroundSecondary,
    surfaceContainer = GhostPalette.BackgroundSecondary,
    surfaceContainerHigh = GhostPalette.SurfaceElevated,
    surfaceContainerHighest = GhostPalette.SurfaceHighest,
    inverseSurface = GhostPalette.TextPrimary,
    inverseOnSurface = GhostPalette.Background,
    outline = GhostPalette.OutlineStrong,
    outlineVariant = GhostPalette.Outline,
    error = GhostPalette.Danger,
    onError = GhostPalette.Background,
    errorContainer = Color(0xFF3A2220),
    onErrorContainer = GhostPalette.TextPrimary,
    scrim = Color(0xCC05080A),
)

private val GhostTypography = Typography().let { base ->
    base.copy(
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Light, letterSpacing = (-0.5).sp),
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Light, letterSpacing = (-0.4).sp),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Light, letterSpacing = (-0.3).sp),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Normal),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Medium),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp),
        labelSmall = base.labelSmall.copy(letterSpacing = 0.6.sp),
    )
}

private val GhostShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun GhostTheme(reduceMotion: Boolean = false, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalGhostColors provides GhostColors(),
        LocalGhostSpacing provides GhostSpacing(),
        LocalGhostTextStyles provides GhostTextStyles(),
        LocalReduceMotion provides reduceMotion,
    ) {
        MaterialTheme(colorScheme = GhostColorScheme, typography = GhostTypography, shapes = GhostShapes) {
            // Text drawn outside a Surface would otherwise get the default content colour (black).
            CompositionLocalProvider(LocalContentColor provides GhostColorScheme.onSurface, content = content)
        }
    }
}

/** Shortcut accessors, e.g. `GhostTheme.spacing.lg`. */
object GhostTheme {
    val colors: GhostColors @Composable get() = LocalGhostColors.current
    val spacing: GhostSpacing @Composable get() = LocalGhostSpacing.current
    val text: GhostTextStyles @Composable get() = LocalGhostTextStyles.current
}

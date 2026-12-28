package org.librecut.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Unslop + Material 3 Expressive (1.5.0) Studio design tokens.
 * - Neutral graphite tonal surfaces (zero neon glow, zero glassmorphism, zero gradients).
 * - Film Amber marks playhead, selection, and active focus.
 * - Studio Emerald marks zero-reencode lossless stream copy eligibility.
 */
@Immutable
data class StudioColors(
    val playhead: Color,
    val onPlayhead: Color,
    val lossless: Color,
    val losslessContainer: Color,
    val onLosslessContainer: Color,
    val hairline: Color,
    val monitorSurface: Color,
)

private val DarkStudioColors = StudioColors(
    playhead = Color(0xFFE59A3C),
    onPlayhead = Color(0xFF1F1304),
    lossless = Color(0xFF47CE90),
    losslessContainer = Color(0xFF122C21),
    onLosslessContainer = Color(0xFF9FEAC6),
    hairline = Color(0x14FFFFFF),
    monitorSurface = Color(0xFF070709),
)

private val LightStudioColors = StudioColors(
    playhead = Color(0xFFA86411),
    onPlayhead = Color(0xFFFFFFFF),
    lossless = Color(0xFF1B7A4F),
    losslessContainer = Color(0xFFD2F2E2),
    onLosslessContainer = Color(0xFF093622),
    hairline = Color(0x14000000),
    monitorSurface = Color(0xFF101013),
)

val LocalStudioColors = staticCompositionLocalOf { DarkStudioColors }

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFF3F3F6),
    onPrimary = Color(0xFF121216),
    primaryContainer = Color(0xFF2B2B33),
    onPrimaryContainer = Color(0xFFF3F3F6),
    secondary = Color(0xFFE59A3C),
    onSecondary = Color(0xFF231504),
    secondaryContainer = Color(0xFF332616),
    onSecondaryContainer = Color(0xFFF8D09E),
    tertiary = Color(0xFF47CE90),
    onTertiary = Color(0xFF072316),
    tertiaryContainer = Color(0xFF122C21),
    onTertiaryContainer = Color(0xFF9FEAC6),
    background = Color(0xFF0F0F12),
    onBackground = Color(0xFFF2F2F5),
    surface = Color(0xFF0F0F12),
    onSurface = Color(0xFFF2F2F5),
    onSurfaceVariant = Color(0xFFA6A6B2),
    surfaceContainerLowest = Color(0xFF0A0A0D),
    surfaceContainerLow = Color(0xFF16161B),
    surfaceContainer = Color(0xFF1B1B21),
    surfaceContainerHigh = Color(0xFF23232A),
    surfaceContainerHighest = Color(0xFF2C2C35),
    outline = Color(0xFF42424E),
    outlineVariant = Color(0xFF272730),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF54161A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF151519),
    onPrimary = Color(0xFFF8F8FB),
    primaryContainer = Color(0xFFE2E2EA),
    onPrimaryContainer = Color(0xFF151519),
    secondary = Color(0xFF9E5A0C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFE4C4),
    onSecondaryContainer = Color(0xFF341A00),
    tertiary = Color(0xFF1B7A4F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD2F2E2),
    onTertiaryContainer = Color(0xFF093622),
    background = Color(0xFFF6F6F9),
    onBackground = Color(0xFF141418),
    surface = Color(0xFFF6F6F9),
    onSurface = Color(0xFF141418),
    onSurfaceVariant = Color(0xFF585865),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F0F4),
    surfaceContainer = Color(0xFFEAEAEF),
    surfaceContainerHigh = Color(0xFFE2E2E8),
    surfaceContainerHighest = Color(0xFFD8D8E0),
    outline = Color(0xFF8B8B98),
    outlineVariant = Color(0xFFD0D0DA),
)

private fun ColorScheme.toAmoledBlack(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = lerp(surfaceContainerLow, Color.Black, 0.55f),
    surfaceContainer = lerp(surfaceContainer, Color.Black, 0.35f),
    scrim = Color.Black,
)

val TabularMonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 12.sp,
    lineHeight = 16.sp,
    fontFeatureSettings = "tnum",
)

val EyebrowMonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 11.sp,
    lineHeight = 14.sp,
    letterSpacing = 0.8.sp,
)

private val ExpressiveTypography = Typography(
    displaySmall = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
    headlineSmallEmphasized = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleLargeEmphasized = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    titleMediumEmphasized = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.1.sp),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    labelLargeEmphasized = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
)

private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    largeIncreased = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
    extraLargeIncreased = RoundedCornerShape(32.dp),
    extraExtraLarge = RoundedCornerShape(48.dp),
)

@Composable
fun LibreCutTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    amoledBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val base = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    val useAmoled = darkTheme && amoledBlack
    val colorScheme = remember(base, useAmoled) { if (useAmoled) base.toAmoledBlack() else base }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(
        LocalStudioColors provides if (darkTheme) DarkStudioColors else LightStudioColors,
        LocalTonalElevationEnabled provides !useAmoled,
    ) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            shapes = ExpressiveShapes,
            typography = ExpressiveTypography,
            content = content,
        )
    }
}

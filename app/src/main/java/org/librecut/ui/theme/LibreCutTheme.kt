package org.librecut.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Unslop + Material 3 Studio palette:
 * Neutral graphite surfaces carry zero color bias; Film Amber marks active selection & razor playhead;
 * Studio Emerald marks clips/exports eligible for zero-reencode lossless stream copy.
 */
object LibreCutPalette {
    val Background = Color(0xFF0D0D0F)
    val Surface = Color(0xFF141417)
    val SurfaceContainerLow = Color(0xFF17171B)
    val SurfaceContainer = Color(0xFF1C1C21)
    val SurfaceContainerHigh = Color(0xFF232329)
    val SurfaceContainerHighest = Color(0xFF2B2B32)

    val OnSurface = Color(0xFFF2F2F5)
    val OnSurfaceVariant = Color(0xFFA0A0AC)
    val Outline = Color(0xFF34343D)
    val OutlineHairline = Color(0x14FFFFFF) // ~8% white

    val Primary = Color(0xFFF2F2F5)
    val OnPrimary = Color(0xFF111114)
    val FilmAmber = Color(0xFFE59A3C)
    val OnFilmAmber = Color(0xFF1E1305)
    val LosslessEmerald = Color(0xFF3BC485)
    val LosslessContainer = Color(0xFF132A20)
    val Error = Color(0xFFE06464)
}

@Immutable
data class StudioColors(
    val playhead: Color = LibreCutPalette.FilmAmber,
    val onPlayhead: Color = LibreCutPalette.OnFilmAmber,
    val lossless: Color = LibreCutPalette.LosslessEmerald,
    val losslessContainer: Color = LibreCutPalette.LosslessContainer,
    val hairline: Color = LibreCutPalette.OutlineHairline,
)

val LocalStudioColors = staticCompositionLocalOf { StudioColors() }

private val DarkColorScheme = darkColorScheme(
    primary = LibreCutPalette.Primary,
    onPrimary = LibreCutPalette.OnPrimary,
    primaryContainer = LibreCutPalette.SurfaceContainerHigh,
    onPrimaryContainer = LibreCutPalette.OnSurface,
    secondary = LibreCutPalette.FilmAmber,
    onSecondary = LibreCutPalette.OnFilmAmber,
    secondaryContainer = Color(0xFF2B2115),
    onSecondaryContainer = Color(0xFFF4C88F),
    tertiary = LibreCutPalette.LosslessEmerald,
    onTertiary = Color(0xFF072115),
    tertiaryContainer = LibreCutPalette.LosslessContainer,
    onTertiaryContainer = Color(0xFF9DE6C3),
    background = LibreCutPalette.Background,
    onBackground = LibreCutPalette.OnSurface,
    surface = LibreCutPalette.Surface,
    onSurface = LibreCutPalette.OnSurface,
    onSurfaceVariant = LibreCutPalette.OnSurfaceVariant,
    surfaceContainerLowest = LibreCutPalette.Background,
    surfaceContainerLow = LibreCutPalette.SurfaceContainerLow,
    surfaceContainer = LibreCutPalette.SurfaceContainer,
    surfaceContainerHigh = LibreCutPalette.SurfaceContainerHigh,
    surfaceContainerHighest = LibreCutPalette.SurfaceContainerHighest,
    outline = LibreCutPalette.Outline,
    outlineVariant = Color(0xFF26262D),
    error = LibreCutPalette.Error,
    onError = Color(0xFF240909),
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF141417),
    onPrimary = Color(0xFFF7F7FA),
    secondary = Color(0xFFA86411),
    onSecondary = Color(0xFFFFFFFF),
    tertiary = Color(0xFF1B7A4F),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F6F8),
    onBackground = Color(0xFF141417),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF141417),
    onSurfaceVariant = Color(0xFF5A5A66),
    surfaceContainerLow = Color(0xFFF1F1F4),
    surfaceContainer = Color(0xFFECECF0),
    surfaceContainerHigh = Color(0xFFE4E4EA),
    outline = Color(0xFFC8C8D2),
    outlineVariant = Color(0xFFE0E0E8),
)

val TabularMonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 12.sp,
    lineHeight = 16.sp,
    fontFeatureSettings = "tnum",
)

private val LibreCutTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Normal,
    ),
)

private val LibreCutShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

@Composable
fun LibreCutTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && darkTheme -> dynamicDarkColorScheme(context)
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicLightColorScheme(context)
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalStudioColors provides StudioColors()) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            typography = LibreCutTypography,
            shapes = LibreCutShapes,
            motionScheme = MotionScheme.standard(),
            content = content,
        )
    }
}

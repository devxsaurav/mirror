package com.personal.mirror.tv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.data.api.Ott

/**
 * Warm Obsidian Cinema — 10-foot TV edition.
 * High-contrast alabaster typography on deep obsidian surfaces with warm amber reserved
 * strictly for D-pad focus rings, active navigation indicators, and playback progress.
 */
object TvColors {
    val Canvas = Color(0xFF0B0B0D)
    val RailBg = Color(0xFF0F0F13)
    val Surface1 = Color(0xFF141419)
    val Surface2 = Color(0xFF1C1C23)
    val Surface3 = Color(0xFF272731)
    val Hairline = Color(0xFF2B2B36)

    val TextPrimary = Color(0xFFF3F2EE)
    val TextSecondary = Color(0xFFA7A6B0)
    val TextTertiary = Color(0xFF72717C)

    val ActionPrimaryBg = Color(0xFFF3F2EE)
    val ActionPrimaryFg = Color(0xFF0B0B0D)

    val Accent = Color(0xFFE5A93C)
    val AccentMuted = Color(0x33E5A93C)
    val Success = Color(0xFF4CAF7D)
    val Danger = Color(0xFFD9534F)

    val OttNetflix = Color(0xFFD93B3B)
    val OttPrime = Color(0xFF3A9BD5)
    val OttHotstar = Color(0xFF4F82E2)

    fun ottDot(ott: Ott): Color = when (ott) {
        Ott.NF -> OttNetflix
        Ott.PV -> OttPrime
        Ott.HS -> OttHotstar
    }
}

object TvDimens {
    val OverscanHorizontal = 32.dp
    val OverscanVertical = 22.dp
    val RailWidth = 84.dp
    val SectionGap = 24.dp
    val CardGap = 14.dp
    val CardRadius = 10.dp
    val FocusBorderWidth = 2.5.dp

    val PortraitWidth = 132.dp
    val PortraitHeight = 198.dp
    val LandscapeWidth = 224.dp
    val LandscapeHeight = 126.dp
}

private val TvDarkScheme = darkColorScheme(
    primary = TvColors.ActionPrimaryBg,
    onPrimary = TvColors.ActionPrimaryFg,
    secondary = TvColors.Accent,
    onSecondary = TvColors.Canvas,
    background = TvColors.Canvas,
    onBackground = TvColors.TextPrimary,
    surface = TvColors.Surface1,
    onSurface = TvColors.TextPrimary,
    surfaceVariant = TvColors.Surface2,
    onSurfaceVariant = TvColors.TextSecondary,
    outline = TvColors.Hairline,
    error = TvColors.Danger,
)

val TvTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.5).sp,
        color = TvColors.TextPrimary,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp,
        color = TvColors.TextPrimary,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        color = TvColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 21.sp,
        color = TvColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        color = TvColors.TextSecondary,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = TvColors.TextSecondary,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 19.sp,
        color = TvColors.TextPrimary,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        color = TvColors.TextSecondary,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 15.sp,
        color = TvColors.TextTertiary,
    ),
)

@Composable
fun TvMirrorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TvDarkScheme,
        typography = TvTypography,
        content = content,
    )
}

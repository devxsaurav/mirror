package com.personal.mirror.ui.theme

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
 * Warm Obsidian Cinema palette.
 * Deliberately restrained: low-saturation obsidian surfaces, warm alabaster typography,
 * 1dp structural hairlines, and warm amber reserved for playback progress and focus signals.
 */
object MirrorColors {
    val Canvas = Color(0xFF0B0B0D)
    val Surface1 = Color(0xFF131317)
    val Surface2 = Color(0xFF1B1B21)
    val Surface3 = Color(0xFF25252D)
    val Hairline = Color(0xFF272730)

    val TextPrimary = Color(0xFFF4F4F6)
    val TextSecondary = Color(0xFFA6A5AE)
    // Passes WCAG 2.1 AA >= 4.5:1 across Canvas (5.9:1), Surface1 (5.6:1), Surface2 (5.2:1)
    val TextTertiary = Color(0xFF8D8C96)

    val ActionPrimaryBg = Color(0xFFF4F4F6)
    val ActionPrimaryFg = Color(0xFF0B0B0D)

    val Accent = Color(0xFFE5A93B)
    val AccentMuted = Color(0x33E5A93B)
    val Success = Color(0xFF4CAF7D)
    // Lightened slightly so danger text/icons pass WCAG AA >= 4.5:1 even on Surface2
    val Danger = Color(0xFFE56460)
    // Dark text on Danger solid buttons achieves 5.92:1 contrast (WCAG AA)
    val DangerFg = Color(0xFF0B0B0D)
    val DangerMuted = Color(0x26E56460)

    // Restrained platform indicator dots (used at 6dp, never loud neon fills).
    val OttNetflix = Color(0xFFD93B3B)
    val OttPrime = Color(0xFF3A9BD5)
    val OttHotstar = Color(0xFF4F82E2)
    val OttAnime = Color(0xFFD86BA0)
    val OttVega = Color(0xFF4FAE86)

    fun ottDot(ott: Ott): Color = when (ott) {
        Ott.NF -> OttNetflix
        Ott.PV -> OttPrime
        Ott.HS -> OttHotstar
        Ott.ANIME -> OttAnime
        Ott.VEGA -> OttVega
    }
}

object MirrorDimens {
    val ScreenHorizontal = 16.dp
    val SectionGap = 24.dp
    val CardGap = 10.dp
    val PosterRadius = 6.dp
    val ControlRadius = 10.dp
    val SheetRadius = 14.dp
    val LandscapePosterWidth = 172.dp
    val LandscapePosterHeight = 97.dp
    val PortraitPosterWidth = 114.dp
    val PortraitPosterHeight = 171.dp
}

private val MirrorDarkScheme = darkColorScheme(
    primary = MirrorColors.ActionPrimaryBg,
    onPrimary = MirrorColors.ActionPrimaryFg,
    secondary = MirrorColors.Accent,
    onSecondary = MirrorColors.Canvas,
    background = MirrorColors.Canvas,
    onBackground = MirrorColors.TextPrimary,
    surface = MirrorColors.Surface1,
    onSurface = MirrorColors.TextPrimary,
    surfaceVariant = MirrorColors.Surface2,
    onSurfaceVariant = MirrorColors.TextSecondary,
    outline = MirrorColors.Hairline,
    error = MirrorColors.Danger,
)

val MirrorTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp,
        color = MirrorColors.TextPrimary,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.25).sp,
        color = MirrorColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
        color = MirrorColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = MirrorColors.TextSecondary,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = MirrorColors.TextSecondary,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = MirrorColors.TextSecondary,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
        color = MirrorColors.TextTertiary,
    ),
)

val TabularNumberStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontFeatureSettings = "tnum",
)

@Composable
fun MirrorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MirrorDarkScheme,
        typography = MirrorTypography,
        content = {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides MirrorColors.TextPrimary,
            ) { MirrorAppearance(content) }
        },
    )
}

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
 * Obsidian Cinema — 10-foot Android TV design system.
 *
 * Visual restraint rules:
 * - Surfaces shift quietly in lightness (#09090B -> #111115 -> #18181E -> #23232C)
 * - Unfocused borders are whisper-quiet translucent white (rgba 7%), never heavy solid lines
 * - Pure alabaster (#F3F2EE) is reserved for the active D-pad focus ring & primary CTA
 * - Warm amber (#E5A93C) is reserved strictly for the Mirror aperture mark, active rail indicator,
 *   and playback progress bars — never duplicated across unfocused boxes.
 */
object TvColors {
    val Canvas = Color(0xFF09090B)
    val RailBg = Color(0xFF0B0B0E)
    val RailExpandedBg = Color(0xF50D0D12)
    val Surface1 = Color(0xFF121217)
    val Surface2 = Color(0xFF1A1A22)
    val Surface3 = Color(0xFF252530)

    // Translucent edges blend cleanly on dark surfaces without boxy harshness
    val Hairline = Color(0x14FFFFFF)       // ~8% white
    val HairlineSubtle = Color(0x0DFFFFFF) // ~5% white
    val GlassBg = Color(0xB80E0E13)

    val TextPrimary = Color(0xFFF3F2EE)
    val TextSecondary = Color(0xFFB0AFB8)
    val TextTertiary = Color(0xFF72717C)
    val TextMuted = Color(0xFF4B4A54)

    // High-contrast D-pad focus & primary action surface
    val FocusRing = Color(0xFFF3F2EE)
    val ActionPrimaryBg = Color(0xFFF3F2EE)
    val ActionPrimaryFg = Color(0xFF09090B)

    val Accent = Color(0xFFE5A93C)
    val AccentMuted = Color(0x26E5A93C)
    val Success = Color(0xFF4CAF7D)
    val Danger = Color(0xFFE05A56)
    val DangerMuted = Color(0x26E05A56)

    val OttNetflix = Color(0xFFE50914)
    val OttPrime = Color(0xFF00A8E1)
    val OttHotstar = Color(0xFF3E7BFA)

    fun ottDot(ott: Ott): Color = when (ott) {
        Ott.NF -> OttNetflix
        Ott.PV -> OttPrime
        Ott.HS -> OttHotstar
    }
}

val TvTabularStyle = TextStyle(fontFeatureSettings = "tnum")

object TvDimens {
    val OverscanHorizontal = 36.dp
    val OverscanVertical = 24.dp
    val RailCollapsedWidth = 76.dp
    val RailExpandedWidth = 208.dp
    val SectionGap = 28.dp
    val CardGap = 16.dp
    val CardRadius = 10.dp
    val FocusBorderWidth = 2.5.dp

    val PortraitWidth = 136.dp
    val PortraitHeight = 204.dp
    val LandscapeWidth = 232.dp
    val LandscapeHeight = 130.dp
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
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.6).sp,
        color = TvColors.TextPrimary,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp,
        color = TvColors.TextPrimary,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.2).sp,
        color = TvColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
        color = TvColors.TextPrimary,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        color = TvColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 21.sp,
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
        fontSize = 14.sp,
        lineHeight = 18.sp,
        color = TvColors.TextPrimary,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 16.sp,
        color = TvColors.TextSecondary,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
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

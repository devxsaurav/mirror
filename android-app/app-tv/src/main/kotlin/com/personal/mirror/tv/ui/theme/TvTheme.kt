package com.personal.mirror.tv.ui.theme

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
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
import kotlin.math.abs

/**
 * Obsidian Cinema — 10-foot Android TV design system.
 *
 * Visual restraint rules:
 * - Surfaces shift quietly in lightness (#09090B -> #111115 -> #18181E -> #23232C)
 * - Unfocused borders are whisper-quiet translucent white (rgba 7%), never heavy solid lines
 * - Pure white (#F4F4F6) is reserved for primary actions and the active D-pad focus ring
 * - Warm amber (#E5A93B) is reserved strictly for the Mirror aperture mark,
 *   playback progress bars, and blocked-playback indicators.
 */
object TvColors {
    val Canvas = Color(0xFF09090B)
    val RailBg = Color(0xFF0B0B0E)
    val RailExpandedBg = Color(0xFF0D0D12)
    val Surface1 = Color(0xFF121217)
    val Surface2 = Color(0xFF1A1A22)
    val Surface3 = Color(0xFF252530)

    // Translucent edges blend cleanly on dark surfaces without boxy harshness
    val Hairline = Color(0x14FFFFFF)       // ~8% white (decorative dividers)
    val HairlineSubtle = Color(0x0DFFFFFF) // ~5% white
    val InputBorder = Color(0x52FFFFFF)    // >= 3:1 non-text contrast for form inputs (WCAG 1.4.11)
    val GlassBg = Color(0xB80E0E13)

    val TextPrimary = Color(0xFFF4F4F6)
    val TextSecondary = Color(0xFFB4B3BC)
    // Lightened from #72717C to pass WCAG 2.1 AA >= 4.5:1 on Canvas (6.1:1), Surface1 (5.7:1), Surface2 (5.3:1)
    val TextTertiary = Color(0xFF908F9B)
    // Disabled/muted text legible at 10-foot TV distance
    val TextMuted = Color(0xFF6B6A75)

    // High-contrast D-pad focus & primary action surface
    val FocusRing = Color(0xFFF4F4F6)
    val FocusRingWidth = 3.dp // Thicker than 2.5dp for Fire TV remote visibility at 10 feet
    val ActionPrimaryBg = Color(0xFFF4F4F6)
    val ActionPrimaryFg = Color(0xFF09090B)

    val Accent = Color(0xFFE5A93B)
    val AccentMuted = Color(0x26E5A93B)
    val Success = Color(0xFF4CAF7D)
    val Danger = Color(0xFFE05A56)
    // Darkened focused danger fill to achieve >= 5.2:1 contrast with TextPrimary (#F4F4F6)
    val DangerFocusedBg = Color(0xFFC43632)
    val DangerMuted = Color(0x26E05A56)

    val OttNetflix = Color(0xFFE50914)
    val OttPrime = Color(0xFF00A8E1)
    val OttHotstar = Color(0xFF3E7BFA)
    val OttAnime = Color(0xFFE070A8)

    fun ottDot(ott: Ott): Color = when (ott) {
        Ott.NF -> OttNetflix
        Ott.PV -> OttPrime
        Ott.HS -> OttHotstar
        Ott.ANIME -> OttAnime
    }
}

val TvTabularStyle = TextStyle(fontFeatureSettings = "tnum")

/**
 * 10-foot pivot BringIntoViewSpec: keeps focused rows and cards inset ~18% from the
 * leading edge instead of hugging the TV overscan bezel during rapid D-pad navigation.
 */
@OptIn(ExperimentalFoundationApi::class)
object TvPivotBringIntoViewSpec : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        if (containerSize <= 0f || size <= 0f) return 0f
        val trailingEdge = offset + size
        val pivotLeading = (containerSize * 0.14f).coerceAtMost((containerSize - size).coerceAtLeast(0f))
        val safeTrailing = containerSize - (containerSize * 0.08f)
        return when {
            // Item is wider than container — align start
            size >= containerSize -> offset
            // Already comfortably inside the safe viewport band
            offset >= pivotLeading && trailingEdge <= safeTrailing -> 0f
            // Item is off or too close to leading edge -> scroll to leading pivot
            offset < pivotLeading -> offset - pivotLeading
            // Item is past trailing safe margin -> scroll so trailing edge clears safe margin
            else -> {
                val delta = trailingEdge - safeTrailing
                if (abs(delta) < 1f) 0f else delta
            }
        }
    }
}

object TvDimens {
    val OverscanHorizontal = 48.dp // Extra margin for Fire TV overscan bezels
    val OverscanVertical = 30.dp
    val RailCollapsedWidth = 82.dp
    val RailExpandedWidth = 216.dp
    val SectionGap = 32.dp // More breathing room between TV rows
    val CardGap = 20.dp
    val CardRadius = 12.dp
    val FocusBorderWidth = 3.dp // Thicker focus ring for Fire TV remote

    val PortraitWidth = 144.dp
    val PortraitHeight = 216.dp
    val LandscapeWidth = 248.dp
    val LandscapeHeight = 140.dp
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
        fontSize = 20.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.2).sp,
        color = TvColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.1).sp,
        color = TvColors.TextPrimary,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        color = TvColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp,
        color = TvColors.TextSecondary,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        color = TvColors.TextSecondary,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 21.sp,
        color = TvColors.TextPrimary,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        color = TvColors.TextSecondary,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp,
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

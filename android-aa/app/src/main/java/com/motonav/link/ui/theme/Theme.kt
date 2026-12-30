package com.motonav.link.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.motonav.link.R

/** App colours, iOS-inspired, in a light and a dark variant. */
@Immutable
data class Palette(
    val dark: Boolean,
    val Background: Color,
    /** Floating cards and sheets over the map. */
    val Surface: Color,
    /** Fields and rows inside a sheet. */
    val SurfaceHigh: Color,
    val Outline: Color,
    val Text: Color,
    val TextMuted: Color,
    /** iOS system blue: buttons, links, the route. */
    val Accent: Color,
    val OnAccent: Color,
    /** "Go" and positive states. */
    val Good: Color,
    val Warn: Color,
    val Bad: Color,
)

val LightPalette = Palette(
    dark = false,
    Background = Color(0xFFFFFFFF),
    Surface = Color(0xFFEDEDED),
    SurfaceHigh = Color(0xFFDCDCDC),
    Outline = Color(0x40000000),
    Text = Color(0xFF000000),
    TextMuted = Color(0xFF6B6B6B),
    Accent = Color(0xFF1BA1E2),
    OnAccent = Color.White,
    Good = Color(0xFF34C759),
    Warn = Color(0xFFFF9500),
    Bad = Color(0xFFFF3B30),
)

val DarkPalette = Palette(
    dark = true,
    Background = Color(0xFF000000),
    Surface = Color(0xFF1C1C1E),
    SurfaceHigh = Color(0xFF2C2C2E),
    Outline = Color(0x33FFFFFF),
    Text = Color(0xFFF5F5F7),
    TextMuted = Color(0xFF98989F),
    Accent = Color(0xFF0A84FF),
    OnAccent = Color.White,
    Good = Color(0xFF30D158),
    Warn = Color(0xFFFF9F0A),
    Bad = Color(0xFFFF453A),
)

/** Metro (Windows Phone / Lumia): pure black, flat dark tiles, one Lumia-blue accent. */
val NightPalette = DarkPalette.copy(
    Background = Color(0xFF000000),
    Surface = Color(0xFF1B1B1B),
    SurfaceHigh = Color(0xFF1F1F1F),
    Outline = Color(0x40FFFFFF),
    Text = Color(0xFFFFFFFF),
    TextMuted = Color(0xFF999999),
    Accent = Color(0xFF1BA1E2),
    OnAccent = Color.White,
    Good = Color(0xFF60A917),
    Warn = Color(0xFFF0A30A),
    Bad = Color(0xFFE51400),
)

private val LocalPalette = staticCompositionLocalOf { LightPalette }

/** The current palette; use like a colour object: `NavColors.Accent`. */
val NavColors: Palette
    @Composable @ReadOnlyComposable get() = LocalPalette.current

@OptIn(ExperimentalTextApi::class)
private fun inter(weight: Int, opticalSize: Float) = Font(
    R.font.inter, FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("opsz", opticalSize)),
)

/** Inter, cut for text sizes. */
val Inter = FontFamily(inter(400, 14f), inter(500, 14f), inter(600, 14f))
/** Inter, cut for the very large, thin page titles. */
val InterThin = FontFamily(inter(200, 32f))

private val typography = Typography(
    bodyLarge = TextStyle(fontFamily = Inter, fontSize = 15.5.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 20.sp),
)

@Composable
fun MotoNavTheme(dark: Boolean, accent: Color? = null, content: @Composable () -> Unit) {
    val base = if (dark) NightPalette else LightPalette
    val palette = if (accent != null) base.copy(Accent = accent) else base
    val scheme = if (dark) {
        darkColorScheme(
            primary = palette.Accent, onPrimary = palette.OnAccent, background = palette.Background,
            surface = palette.Surface, onSurface = palette.Text, onBackground = palette.Text,
            surfaceVariant = palette.SurfaceHigh, onSurfaceVariant = palette.TextMuted, error = palette.Bad,
        )
    } else {
        lightColorScheme(
            primary = palette.Accent, onPrimary = palette.OnAccent, background = palette.Background,
            surface = palette.Surface, onSurface = palette.Text, onBackground = palette.Text,
            surfaceVariant = palette.SurfaceHigh, onSurfaceVariant = palette.TextMuted, error = palette.Bad,
        )
    }
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}

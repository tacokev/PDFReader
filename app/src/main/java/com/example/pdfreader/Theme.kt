package com.example.pdfreader

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalTextApi::class)
val Inter = FontFamily(listOf(400, 500, 600, 700).map {
    Font(R.font.inter, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
})

class Palette(
    val page: Color, val card: Color, val chip: Color, val ink: Color, val muted: Color, val track: Color,
    val sentence: Color, val word: Color, val shadow: Color,
)

private val LightPalette = Palette(Color(0xFFF5F4F2), Color.White, Color(0xFFEDECEA), Color(0xFF0B0B0B), Color(0xFF7A7976),
    Color(0xFFD9D7D4), Color(0xFFDDFBD9), Color(0xFF25EE6C), Color(0x33000000))
private val DarkPalette = Palette(Color(0xFF0C0C0D), Color(0xFF1B1B1D), Color(0xFF29292C), Color(0xFFF6F5F3), Color(0xFF9B9A98),
    Color(0xFF3A3A3D), Color(0xFF143A20), Color(0xFF16914A), Color(0xFF000000))

private val LocalPalette = staticCompositionLocalOf { LightPalette }
val palette @Composable get() = LocalPalette.current

/** "system", "light" or "dark". */
object Appearance {
    var mode by mutableStateOf("system"); private set
    fun init(ctx: Context) { mode = ctx.getSharedPreferences("reader", Context.MODE_PRIVATE).getString("theme", "system")!! }
    fun set(ctx: Context, value: String) {
        mode = value
        ctx.getSharedPreferences("reader", Context.MODE_PRIVATE).edit().putString("theme", value).apply()
    }
    val dark @Composable get() = when (mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
}

private fun style(size: Int, weight: Int, line: Int, tracking: Float) =
    TextStyle(fontFamily = Inter, fontSize = size.sp, fontWeight = FontWeight(weight), lineHeight = line.sp, letterSpacing = tracking.em)

private val Type = Typography(
    headlineLarge = style(36, 600, 40, -0.045f), headlineMedium = style(28, 600, 32, -0.04f), headlineSmall = style(24, 600, 28, -0.035f),
    titleLarge = style(20, 600, 26, -0.03f), titleMedium = style(16, 600, 21, -0.02f), titleSmall = style(14, 600, 18, -0.015f),
    bodyLarge = style(16, 400, 23, -0.015f), bodyMedium = style(14, 400, 20, -0.01f), bodySmall = style(12, 500, 16, 0f),
    labelLarge = style(15, 600, 20, -0.015f), labelMedium = style(13, 500, 16, -0.01f), labelSmall = style(11, 500, 14, 0f),
)

@Composable
fun ReaderTheme(content: @Composable () -> Unit) {
    val dark = Appearance.dark
    val p = if (dark) DarkPalette else LightPalette
    val base = if (dark) darkColorScheme() else lightColorScheme()
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(base.copy(
            primary = p.ink, onPrimary = p.page, background = p.page, onBackground = p.ink, surface = p.page, onSurface = p.ink,
            surfaceVariant = p.chip, onSurfaceVariant = p.muted, surfaceContainer = p.card, surfaceContainerLow = p.card,
            surfaceContainerHigh = p.card, surfaceContainerHighest = p.chip, secondaryContainer = p.chip, onSecondaryContainer = p.ink,
            outline = p.track, outlineVariant = p.track,
        ), typography = Type, content = content)
    }
}

package com.aicryptotrader.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Semantic trading colours: green = up, red = down, blue = neutral info. */
@Immutable
data class TradingColors(
    val up: Color,
    val down: Color,
    val neutral: Color,
    val warning: Color,
    val grid: Color,
    val axisText: Color,
    val ema20: Color,
    val ema50: Color,
    val ema200: Color,
    val bollinger: Color,
)

private val DarkTrading = TradingColors(
    up = Color(0xFF16C784),
    down = Color(0xFFEA3943),
    neutral = Color(0xFF3B82F6),
    warning = Color(0xFFF5A524),
    grid = Color(0x22FFFFFF),
    axisText = Color(0xFF8A94A6),
    ema20 = Color(0xFFF5C542),
    ema50 = Color(0xFF3B82F6),
    ema200 = Color(0xFFC084FC),
    bollinger = Color(0xFF64D2FF),
)

private val LightTrading = DarkTrading.copy(
    up = Color(0xFF0E9F6E),
    down = Color(0xFFD92D3A),
    neutral = Color(0xFF2563EB),
    grid = Color(0x1F000000),
    axisText = Color(0xFF5B6475),
    ema20 = Color(0xFFD99A00),
    ema200 = Color(0xFF9333EA),
    bollinger = Color(0xFF0891B2),
)

val LocalTradingColors = staticCompositionLocalOf { DarkTrading }

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF3B82F6),
    onPrimary = Color.White,
    secondary = Color(0xFF16C784),
    background = Color(0xFF0B0E14),
    onBackground = Color(0xFFE6E9EF),
    surface = Color(0xFF0B0E14),
    onSurface = Color(0xFFE6E9EF),
    surfaceVariant = Color(0xFF1A1F2B),
    onSurfaceVariant = Color(0xFF9AA3B2),
    surfaceContainer = Color(0xFF131824),
    surfaceContainerHigh = Color(0xFF1A2030),
    surfaceContainerLow = Color(0xFF10141E),
    outline = Color(0xFF2A3142),
    outlineVariant = Color(0xFF222838),
    error = Color(0xFFEA3943),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF2563EB),
    secondary = Color(0xFF0E9F6E),
    background = Color(0xFFF5F7FA),
    surface = Color(0xFFF5F7FA),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEFF2F6),
    error = Color(0xFFD92D3A),
)

private val AppTypography = Typography().let {
    it.copy(
        titleLarge = it.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = it.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** Tabular numbers keep prices from jumping horizontally while refreshing. */
val NumberStyle = TextStyle(fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum")

@Composable
fun AiCryptoTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalTradingColors provides if (darkTheme) DarkTrading else LightTrading) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            typography = AppTypography,
            content = content,
        )
    }
}

object TradingTheme {
    val colors: TradingColors
        @Composable get() = LocalTradingColors.current
}

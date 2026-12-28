package me.shedaniel.nicochannel.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import me.shedaniel.nicochannel.R

internal val LightColors = lightColorScheme(
    primary = Color(0xFF5D54C0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFECEAFF),
    onPrimaryContainer = Color(0xFF322A82),
    secondary = Color(0xFF50479F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEFEDFF),
    onSecondaryContainer = Color(0xFF3E358E),
    tertiary = Color(0xFFBC235C),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFE2EF),
    onTertiaryContainer = Color(0xFF730A35),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF111111),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111111),
    surfaceVariant = Color(0xFFEFF0F4),
    onSurfaceVariant = Color(0xFF5E6070),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFEFF0F4),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F8FD),
    surfaceContainer = Color(0xFFF7F8FD),
    surfaceContainerHigh = Color(0xFFEFF0F4),
    surfaceContainerHighest = Color(0xFFECEAFF),
    outline = Color(0xFF767685),
    outlineVariant = Color(0xFFE2E4EC),
    inverseSurface = Color(0xFF161619),
    inverseOnSurface = Color(0xFFF7F8FD),
    inversePrimary = Color(0xFFA69EFF),
    surfaceTint = Color(0xFF5D54C0),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFFA69EFF),
    onPrimary = Color(0xFF1E1863),
    primaryContainer = Color(0xFF37308F),
    onPrimaryContainer = Color(0xFFEAE8FF),
    secondary = Color(0xFFC2BCFF),
    onSecondary = Color(0xFF231E58),
    secondaryContainer = Color(0xFF322D59),
    onSecondaryContainer = Color(0xFFEAE8FF),
    tertiary = Color(0xFFFF95C6),
    onTertiary = Color(0xFF60002D),
    tertiaryContainer = Color(0xFF6F1743),
    onTertiaryContainer = Color(0xFFFFE2EF),
    background = Color(0xFF111116),
    onBackground = Color(0xFFF3F4F8),
    surface = Color(0xFF111116),
    onSurface = Color(0xFFF3F4F8),
    surfaceVariant = Color(0xFF262635),
    onSurfaceVariant = Color(0xFFA5A7B8),
    surfaceBright = Color(0xFF30303C),
    surfaceDim = Color(0xFF111116),
    surfaceContainerLowest = Color(0xFF111116),
    surfaceContainerLow = Color(0xFF181820),
    surfaceContainer = Color(0xFF1E1E29),
    surfaceContainerHigh = Color(0xFF262635),
    surfaceContainerHighest = Color(0xFF302D49),
    outline = Color(0xFF9394A5),
    outlineVariant = Color(0xFF2E2E3F),
    inverseSurface = Color(0xFFF3F4F8),
    inverseOnSurface = Color(0xFF161619),
    inversePrimary = Color(0xFF5D54C0),
    surfaceTint = Color(0xFFA69EFF),
)

val LiveRed = Color(0xFFC20D40)
val MemberAmber = Color(0xFFFFD578)

internal fun contrast(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
}

fun ColorScheme.withChannelAccent(hex: String?): ColorScheme {
    val rgb = hex?.removePrefix("#")?.takeIf { it.length == 6 && it.all { c -> c.digitToIntOrNull(16) != null } }?.toIntOrNull(16) ?: return this
    val accent = Color(rgb or 0xFF000000.toInt())
    val tint = lerp(surface, accent, .22f)
    val ink = when {
        contrast(tint, onSurface) >= 4.5f -> onSurface
        contrast(tint, Color.White) >= 4.5f -> Color.White
        else -> Color.Black
    }
    return copy(primaryContainer = tint, onPrimaryContainer = ink,
        secondaryContainer = tint, onSecondaryContainer = ink)
}

private val lineSeed = FontFamily(
    Font(R.font.line_seed_jp_regular, FontWeight.Normal),
    Font(R.font.line_seed_jp_bold, FontWeight.Bold),
)

private val typography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = lineSeed),
        displayMedium = displayMedium.copy(fontFamily = lineSeed),
        displaySmall = displaySmall.copy(fontFamily = lineSeed),
        headlineLarge = headlineLarge.copy(fontFamily = lineSeed, fontWeight = FontWeight.Bold),
        headlineMedium = headlineMedium.copy(fontFamily = lineSeed, fontWeight = FontWeight.Bold),
        headlineSmall = headlineSmall.copy(fontFamily = lineSeed, fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontFamily = lineSeed, fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontFamily = lineSeed, fontWeight = FontWeight.Bold),
        titleSmall = titleSmall.copy(fontFamily = lineSeed, fontWeight = FontWeight.Bold),
        bodyLarge = bodyLarge.copy(fontFamily = lineSeed),
        bodyMedium = bodyMedium.copy(fontFamily = lineSeed),
        bodySmall = bodySmall.copy(fontFamily = lineSeed),
        labelLarge = labelLarge.copy(fontFamily = lineSeed),
        labelMedium = labelMedium.copy(fontFamily = lineSeed),
        labelSmall = labelSmall.copy(fontFamily = lineSeed),
    )
}

@Composable
fun NicoChannelTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    channelAccentHex: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    MaterialTheme(colorScheme = colors.withChannelAccent(channelAccentHex), typography = typography, content = content)
}

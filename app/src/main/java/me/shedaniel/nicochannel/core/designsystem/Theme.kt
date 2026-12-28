package me.shedaniel.nicochannel.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

private val LightColors = lightColorScheme(
    primary = Color(0xFF006B60),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF9FF4E6),
    onPrimaryContainer = Color(0xFF003C35),
    secondary = Color(0xFF21546A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC5EAFE),
    onSecondaryContainer = Color(0xFF103341),
    tertiary = Color(0xFFA73834),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDAD4),
    onTertiaryContainer = Color(0xFF68120E),
    background = Color(0xFFFFFAF4),
    onBackground = Color(0xFF103341),
    surface = Color(0xFFFFFAF4),
    onSurface = Color(0xFF103341),
    surfaceVariant = Color(0xFFDAE8E5),
    onSurfaceVariant = Color(0xFF3A4D50),
    surfaceBright = Color(0xFFFFFAF4),
    surfaceDim = Color(0xFFE1DCD6),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBF5EE),
    surfaceContainer = Color(0xFFF6F0E9),
    surfaceContainerHigh = Color(0xFFF0EAE3),
    surfaceContainerHighest = Color(0xFFEAE4DD),
    outline = Color(0xFF65797C),
    outlineVariant = Color(0xFFBCCDCB),
    inverseSurface = Color(0xFF193740),
    inverseOnSurface = Color(0xFFE3EFF2),
    inversePrimary = Color(0xFF62E6D4),
    surfaceTint = Color(0xFF006B60),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF62E6D4),
    onPrimary = Color(0xFF003730),
    primaryContainer = Color(0xFF005048),
    onPrimaryContainer = Color(0xFFA1F6E7),
    secondary = Color(0xFF9ED0E8),
    onSecondary = Color(0xFF003546),
    secondaryContainer = Color(0xFF144C60),
    onSecondaryContainer = Color(0xFFC5EAFE),
    tertiary = Color(0xFFFFABA1),
    onTertiary = Color(0xFF650C11),
    tertiaryContainer = Color(0xFF882723),
    onTertiaryContainer = Color(0xFFFFDAD4),
    background = Color(0xFF101B20),
    onBackground = Color(0xFFE3EFF2),
    surface = Color(0xFF101B20),
    onSurface = Color(0xFFE3EFF2),
    surfaceVariant = Color(0xFF374B50),
    onSurfaceVariant = Color(0xFFB9CCCF),
    surfaceBright = Color(0xFF354549),
    surfaceDim = Color(0xFF101B20),
    surfaceContainerLowest = Color(0xFF091418),
    surfaceContainerLow = Color(0xFF152329),
    surfaceContainer = Color(0xFF19282E),
    surfaceContainerHigh = Color(0xFF233339),
    surfaceContainerHighest = Color(0xFF2E3E44),
    outline = Color(0xFF899C9F),
    outlineVariant = Color(0xFF3A4D50),
    inverseSurface = Color(0xFFE3EFF2),
    inverseOnSurface = Color(0xFF193740),
    inversePrimary = Color(0xFF006B60),
    surfaceTint = Color(0xFF62E6D4),
)

fun ColorScheme.withChannelAccent(hex: String?): ColorScheme {
    val rgb = hex?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16) ?: return this
    val accent = Color(rgb or 0xFF000000.toInt())
    return copy(primaryContainer = lerp(primaryContainer, accent, 0.12f))
}

@Composable
fun NicoChannelTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    channelAccentHex: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    MaterialTheme(colorScheme = colors.withChannelAccent(channelAccentHex), content = content)
}

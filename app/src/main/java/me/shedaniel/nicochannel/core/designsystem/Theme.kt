package me.shedaniel.nicochannel.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

internal val LightColors = lightColorScheme(
    primary = Color(0xFF006C75),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF9FF4E6),
    onPrimaryContainer = Color(0xFF003C35),
    secondary = Color(0xFF21546A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC5EAFE),
    onSecondaryContainer = Color(0xFF142731),
    tertiary = Color(0xFFA73834),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDAD4),
    onTertiaryContainer = Color(0xFF68120E),
    background = Color(0xFFF7FAFC),
    onBackground = Color(0xFF142731),
    surface = Color(0xFFF7FAFC),
    onSurface = Color(0xFF142731),
    surfaceVariant = Color(0xFFDAE8E5),
    onSurfaceVariant = Color(0xFF3A4D50),
    surfaceBright = Color(0xFFF7FAFC),
    surfaceDim = Color(0xFFE1DCD6),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F5F8),
    surfaceContainer = Color(0xFFEAF0F4),
    surfaceContainerHigh = Color(0xFFE3EBF0),
    surfaceContainerHighest = Color(0xFFDCE5EA),
    outline = Color(0xFF65797C),
    outlineVariant = Color(0xFFBCCDCB),
    inverseSurface = Color(0xFF193740),
    inverseOnSurface = Color(0xFFE3EFF2),
    inversePrimary = Color(0xFF4BE4E5),
    surfaceTint = Color(0xFF006C75),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFF4BE4E5),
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
    background = Color(0xFF10161D),
    onBackground = Color(0xFFE3EFF2),
    surface = Color(0xFF10161D),
    onSurface = Color(0xFFE3EFF2),
    surfaceVariant = Color(0xFF374B50),
    onSurfaceVariant = Color(0xFFB9CCCF),
    surfaceBright = Color(0xFF354549),
    surfaceDim = Color(0xFF10161D),
    surfaceContainerLowest = Color(0xFF091418),
    surfaceContainerLow = Color(0xFF151D26),
    surfaceContainer = Color(0xFF19232E),
    surfaceContainerHigh = Color(0xFF222F3C),
    surfaceContainerHighest = Color(0xFF2D3C49),
    outline = Color(0xFF899C9F),
    outlineVariant = Color(0xFF3A4D50),
    inverseSurface = Color(0xFFE3EFF2),
    inverseOnSurface = Color(0xFF193740),
    inversePrimary = Color(0xFF006C75),
    surfaceTint = Color(0xFF4BE4E5),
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

@Composable
fun NicoChannelTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    channelAccentHex: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    MaterialTheme(colorScheme = colors.withChannelAccent(channelAccentHex), content = content)
}

package me.shedaniel.nicochannel.feature.ui

import me.shedaniel.nicochannel.core.designsystem.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import me.shedaniel.nicochannel.feature.player.CONTROL_SCRIM_ALPHA
import org.junit.Assert.*
import org.junit.Test

class ColorContrastTest {
    @Test fun statusAndPlayerControlsMeetContrastThreshold() {
        for (theme in listOf(LightColors, DarkColors)) {
            for (color in listOf(pendingColor(theme.surface), theme.error, theme.onSurfaceVariant, theme.primary)) {
                assertTrue(contrast(theme.surface, color) >= 4.5f)
            }
        }
        val brightestFrame = Color.Black.copy(alpha = CONTROL_SCRIM_ALPHA).compositeOver(Color.White)
        assertTrue(contrast(Color.White, brightestFrame) >= 4.5f)
    }

    @Test fun channelContainersPassNormalTextContrastInBothThemes() {
        for (base in listOf(LightColors, DarkColors)) {
            for (hex in listOf("#000000", "ffffff", "FF0000", "#00FF00", "#0000FF", "#777777", "#FFFF00")) {
                val scheme = base.withChannelAccent(hex)
                assertTrue(contrast(scheme.primaryContainer, scheme.onPrimaryContainer) >= 4.5f)
                assertTrue(contrast(scheme.secondaryContainer, scheme.onSecondaryContainer) >= 4.5f)
                assertNotEquals(base.primaryContainer, scheme.primaryContainer)
            }
            assertSame(base, base.withChannelAccent("invalid"))
        }
    }
}

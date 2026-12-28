package me.shedaniel.nicochannel.feature.ui

import me.shedaniel.nicochannel.core.designsystem.*
import org.junit.Assert.*
import org.junit.Test

class ColorContrastTest {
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

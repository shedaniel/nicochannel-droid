package me.shedaniel.nicochannel.feature.player

import org.junit.Assert.*
import org.junit.Test

class PlayerSwipeTest {
    @Test fun minimizingClosesTheMembershipPrompt() {
        assertEquals(LockedPlayerAction.SHOW, lockedPlayerAction(minimized = false))
        assertEquals(LockedPlayerAction.CLOSE, lockedPlayerAction(minimized = true))
    }

    @Test fun verticalGesturesDependOnMode() {
        assertEquals(PlayerSwipe.ENTER_FULLSCREEN, classifySwipe(4f, -56f, 56f, false, false))
        assertEquals(PlayerSwipe.EXIT_FULLSCREEN, classifySwipe(0f, 80f, 56f, true, false))
        assertEquals(PlayerSwipe.MINIMIZE, classifySwipe(-10f, 60f, 56f, false, false))
        assertNull(classifySwipe(0f, -80f, 56f, true, false))
    }

    @Test fun ignoresTapsShortDragsHorizontalDragsAndPip() {
        for ((x, y) in listOf(0f to 0f, 0f to -55f, 100f to 60f, 60f to 61f)) {
            assertNull(classifySwipe(x, y, 56f, false, false))
        }
        assertNull(classifySwipe(0f, 100f, 56f, true, true))
        assertNull(classifySwipe(0f, -100f, 56f, false, true))
    }
}

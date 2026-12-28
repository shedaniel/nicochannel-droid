package me.shedaniel.nicochannel.feature.player

import android.view.KeyEvent.*
import me.shedaniel.nicochannel.feature.player.PlayerKeyHandler.Action.*
import org.junit.Assert.*
import org.junit.Test

class PlayerKeyHandlerTest {
    @Test fun dispatchesShortcutsAndLeavesOtherKeysAlone() {
        for ((key, expected) in mapOf(KEYCODE_SPACE to PLAY_PAUSE, KEYCODE_K to PLAY_PAUSE,
            KEYCODE_DPAD_LEFT to REWIND, KEYCODE_J to REWIND, KEYCODE_DPAD_RIGHT to FORWARD,
            KEYCODE_L to FORWARD, KEYCODE_F to FULLSCREEN, KEYCODE_C to DANMAKU, KEYCODE_M to MUTE)) {
            val received = mutableListOf<PlayerKeyHandler.Action>()
            assertTrue(PlayerKeyHandler.dispatch(key) { received.add(it) })
            assertEquals(listOf(expected), received)
        }
        assertFalse(PlayerKeyHandler.dispatch(KEYCODE_BACK) { fail() })
    }
}

package me.shedaniel.nicochannel.feature.player

import android.view.KeyEvent

object PlayerKeyHandler {
    enum class Action { PLAY_PAUSE, REWIND, FORWARD, FULLSCREEN, DANMAKU, MUTE }

    fun dispatch(keyCode: Int, handle: (Action) -> Unit): Boolean {
        val action = when (keyCode) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_K -> Action.PLAY_PAUSE
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_J -> Action.REWIND
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_L -> Action.FORWARD
            KeyEvent.KEYCODE_F -> Action.FULLSCREEN
            KeyEvent.KEYCODE_C -> Action.DANMAKU
            KeyEvent.KEYCODE_M -> Action.MUTE
            else -> return false
        }
        handle(action)
        return true
    }
}

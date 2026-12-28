package me.shedaniel.nicochannel.feature.player

import android.content.Intent
import android.os.Binder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import me.shedaniel.nicochannel.NicoChannelApplication

class NicoPlaybackService : MediaSessionService() {
    private lateinit var controller: PlayerController
    private lateinit var session: MediaSession

    inner class LocalBinder : Binder() {
        val playback get() = controller
    }

    override fun onCreate() {
        super.onCreate()
        controller = PlayerController(this, (application as NicoChannelApplication).container)
        session = MediaSession.Builder(this, controller.player).build()
        addSession(session)
    }

    override fun onBind(intent: Intent?) =
        if (intent?.action == LOCAL) LocalBinder() else super.onBind(intent)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        session.release()
        controller.release()
        super.onDestroy()
    }

    companion object {
        const val LOCAL = "me.shedaniel.nicochannel.BIND_PLAYBACK"
    }
}

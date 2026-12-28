package me.shedaniel.nicochannel

import android.app.Application
import me.shedaniel.nicochannel.core.data.NicoChannelRepository
import me.shedaniel.nicochannel.core.data.SettingsRepository
import me.shedaniel.nicochannel.core.data.SyncEngine
import me.shedaniel.nicochannel.core.network.AuthSessionManager
import me.shedaniel.nicochannel.core.network.NetworkMonitor
import me.shedaniel.nicochannel.core.network.NetworkTelemetry
import me.shedaniel.nicochannel.feature.player.PlaybackRepository

interface AppContainer {
    val repository: NicoChannelRepository?
    val settings: SettingsRepository?
    val syncEngine: SyncEngine?
    val session: AuthSessionManager?
    val networkMonitor: NetworkMonitor?
    val telemetry: NetworkTelemetry?
    val playback: PlaybackRepository?
}

private object PlaceholderContainer : AppContainer {
    override val repository = null
    override val settings = null
    override val syncEngine = null
    override val session = null
    override val networkMonitor = null
    override val telemetry = null
    override val playback = null
}

class NicoChannelApplication : Application() {
    val container: AppContainer = PlaceholderContainer
}

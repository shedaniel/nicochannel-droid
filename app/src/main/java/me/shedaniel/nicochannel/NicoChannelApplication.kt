package me.shedaniel.nicochannel

import android.app.Application
import me.shedaniel.nicochannel.feature.downloads.OfflineDownloadRepository
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import me.shedaniel.nicochannel.core.data.NicoChannelData
import me.shedaniel.nicochannel.core.data.NicoChannelRepository
import me.shedaniel.nicochannel.core.data.SettingsRepository
import me.shedaniel.nicochannel.core.data.SyncEngine
import me.shedaniel.nicochannel.core.network.AndroidNetworkMonitor
import me.shedaniel.nicochannel.core.network.Auth0PkceHelper
import me.shedaniel.nicochannel.core.network.AuthSessionManager
import me.shedaniel.nicochannel.core.network.DefaultAuthSessionManager
import me.shedaniel.nicochannel.core.network.DefaultNetworkTelemetry
import me.shedaniel.nicochannel.core.network.DefaultNicoChannelApiClient
import me.shedaniel.nicochannel.core.network.EncryptedAuthTokenStore
import me.shedaniel.nicochannel.core.network.NetworkMonitor
import me.shedaniel.nicochannel.core.network.NetworkTelemetry
import me.shedaniel.nicochannel.core.network.networkHttpClient
import me.shedaniel.nicochannel.feature.player.DefaultPlaybackRepository
import me.shedaniel.nicochannel.feature.player.PlaybackRepository
import okhttp3.OkHttpClient

interface AppContainer {
    val downloads: OfflineDownloadRepository? get() = null
    val repository: NicoChannelRepository?
    val settings: SettingsRepository?
    val syncEngine: SyncEngine?
    val session: AuthSessionManager?
    val networkMonitor: NetworkMonitor?
    val telemetry: NetworkTelemetry?
    val playback: PlaybackRepository?
    val pkce: Auth0PkceHelper?
}

private class ProductionAppContainer(context: Context) : AppContainer {
    private val appContext = context.applicationContext
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val telemetry: DefaultNetworkTelemetry = DefaultNetworkTelemetry()
    val httpClient: OkHttpClient = networkHttpClient(appContext.cacheDir, telemetry)
    override val pkce: Auth0PkceHelper = Auth0PkceHelper(httpClient)
    private val tokenStore = EncryptedAuthTokenStore(appContext)
    private val auth = DefaultAuthSessionManager(tokenStore, pkce)
    override val networkMonitor: NetworkMonitor = AndroidNetworkMonitor(appContext)
    private val api = DefaultNicoChannelApiClient(httpClient, auth)
    private val data = NicoChannelData(appContext, api, networkMonitor, applicationScope)

    override val downloads = OfflineDownloadRepository(appContext, data.database, data.repository,
        api, data.settings, networkMonitor, telemetry, applicationScope, httpClient)
    override val session: AuthSessionManager = data.accountSession(auth) { downloads.deleteAll() }
    override val repository: NicoChannelRepository = data.repository
    override val settings: SettingsRepository = data.settings
    override val syncEngine: SyncEngine = data.syncEngine
    override val playback: PlaybackRepository = DefaultPlaybackRepository(appContext, api, data.repository, session)
}

class NicoChannelApplication : Application(), SingletonImageLoader.Factory {
    private val prodContainer: ProductionAppContainer by lazy { ProductionAppContainer(this) }
    val container: AppContainer get() = prodContainer

    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { prodContainer.httpClient }))
        }
        .build()
}

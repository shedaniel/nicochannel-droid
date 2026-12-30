package me.shedaniel.nicochannel.core.network

import kotlinx.coroutines.flow.StateFlow
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.feature.player.DanmakuComment

internal interface ContentRoutes {
    suspend fun videoSite(code: String): Long?
    suspend fun articleSummary(code: String): ArticleSummary?
}

interface NicoChannelApiClient {
    suspend fun banners(): List<PortalBanner>
    suspend fun headlines(): List<PortalHeadline>
    suspend fun channels(page: Int): List<ChannelSummary>
    suspend fun channel(siteId: Long): ChannelDetail
    suspend fun videos(siteId: Long?, page: Int): List<VideoSummary>
    suspend fun video(contentCode: String): VideoDetail
    suspend fun playbackStream(contentCode: String, beforeSession: suspend () -> Unit = {}): PlaybackStream
    suspend fun videoComments(contentCode: String, fromMs: Long, toMs: Long): List<DanmakuComment>
    suspend fun articles(siteId: Long?, page: Int): List<ArticleSummary>
    suspend fun article(articleCode: String): ArticleDetail
    suspend fun articleComments(articleCode: String, page: Int): List<ArticleComment>
    suspend fun search(query: String, page: Int): SearchResults
    suspend fun notifications(page: Int): List<NotificationItem>
    suspend fun profile(): UserProfile
    suspend fun submit(mutation: PendingMutation)
}

class AuthTokens(val accessToken: String, val refreshToken: String?, val expiresAtEpochMs: Long?)

interface AuthTokenStore {
    suspend fun read(): AuthTokens?
    suspend fun save(tokens: AuthTokens)
    suspend fun clear()
}

interface AuthSessionManager {
    val isSignedIn: StateFlow<Boolean>
    suspend fun signIn(tokens: AuthTokens)
    suspend fun accessToken(forceRefresh: Boolean = false): String?
    suspend fun signOut()
}

interface NetworkTelemetry {
    val snapshot: StateFlow<TelemetrySnapshot>
    fun record(category: TelemetryCategory, bytes: Long)
    fun reset()
}

interface NetworkMonitor {
    val isDataSaverActive: StateFlow<Boolean> get() = kotlinx.coroutines.flow.MutableStateFlow(false)
    val connectionState: StateFlow<ConnectionState>
}

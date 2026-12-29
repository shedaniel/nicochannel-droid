package me.shedaniel.nicochannel.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import me.shedaniel.nicochannel.core.model.*

interface NicoChannelRepository {
    fun banners(): Flow<List<PortalBanner>>
    fun headlines(): Flow<List<PortalHeadline>>
    fun channels(): Flow<List<ChannelSummary>>
    fun channel(siteId: Long): Flow<ChannelDetail?>
    fun videos(siteId: Long? = null): Flow<List<VideoSummary>>
    fun portalVideos(): Flow<List<VideoSummary>> = videos()
    fun video(contentCode: String): Flow<VideoDetail?>
    fun articles(siteId: Long? = null): Flow<List<ArticleSummary>>
    fun article(articleCode: String): Flow<ArticleDetail?>
    fun articleComments(articleCode: String): Flow<List<ArticleComment>>
    fun notifications(): Flow<List<NotificationItem>>
    fun profile(): Flow<UserProfile?>
    suspend fun search(query: String, page: Int = 1): SearchResults
    suspend fun refreshPortal(force: Boolean = false)
    suspend fun refreshNotifications(force: Boolean = false)
    suspend fun clearCache()
    suspend fun refreshChannel(siteId: Long, force: Boolean = false)
    suspend fun refreshVideo(contentCode: String, force: Boolean = false)
    suspend fun refreshArticle(articleCode: String, force: Boolean = false)
    suspend fun setFollowing(siteId: Long, following: Boolean)
    suspend fun setLiked(contentCode: String, liked: Boolean)
    suspend fun setBookmarked(articleCode: String, bookmarked: Boolean)
    suspend fun postArticleComment(articleCode: String, body: String)
}

interface SyncEngine {
    val status: StateFlow<SyncStatus>
    suspend fun sync()
}

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings)
}

interface MutationQueue {
    val pendingCount: Flow<Int>
    suspend fun enqueue(mutation: PendingMutation)
    suspend fun isPending(id: String): Boolean = true
    suspend fun due(nowEpochMs: Long, limit: Int): List<PendingMutation>
    suspend fun remove(id: String)
    suspend fun reject(id: String) = remove(id)
    suspend fun reschedule(id: String, nextAttemptAtEpochMs: Long, error: String?)
}

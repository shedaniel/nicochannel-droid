package me.shedaniel.nicochannel.core.data

import androidx.room.withTransaction
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.model.MutationType.*
import me.shedaniel.nicochannel.core.network.ContentRoutes
import me.shedaniel.nicochannel.core.network.DefaultNicoChannelApiClient
import me.shedaniel.nicochannel.core.network.NetworkMonitor
import me.shedaniel.nicochannel.core.network.NicoChannelApiClient
import me.shedaniel.nicochannel.feature.player.DanmakuComment
import java.io.IOException
import java.util.UUID

class CachePolicy(
    val portalMs: Long = 300_000,
    val channelMs: Long = 300_000,
    val detailMs: Long = 600_000,
) {
    fun fresh(last: Long?, now: Long, ttl: Long) = last != null && now - last in 0 until ttl

    fun canPrefetch(connection: ConnectionState, settings: AppSettings) = when (connection) {
        ConnectionState.WIFI -> true
        ConnectionState.CELLULAR -> settings.prefetchThumbnailsOnCellular
        ConnectionState.ROAMING -> settings.allowPlaybackOnRoaming && settings.prefetchThumbnailsOnCellular
        ConnectionState.OFFLINE -> false
    }
}

private class Overrides(rows: List<LocalState>) {
    private val values = rows.associate { (it.type to it.targetId) to it.value }
    fun channel(s: ChannelSummary) = s.copy(
        isFollowing = values[FOLLOW_CHANNEL to s.id.toString()]?.let { it != 0L } ?: s.isFollowing)
    fun video(s: VideoSummary) = s.copy(
        isLiked = values[LIKE_VIDEO to s.contentCode]?.let { it != 0L } ?: s.isLiked,
        resumePositionMs = values[WATCH_PROGRESS to s.contentCode] ?: s.resumePositionMs)
    fun article(s: ArticleSummary) = s.copy(
        isBookmarked = values[BOOKMARK_ARTICLE to s.articleCode]?.let { it != 0L } ?: s.isBookmarked)
    fun apply(results: SearchResults) = SearchResults(
        results.channels.map(::channel), results.videos.map(::video), results.articles.map(::article))
}

class LocalFirstNicoChannelRepository internal constructor(
    private val cache: CacheDao,
    private val transaction: TransactionRunner,
    private val api: NicoChannelApiClient,
    private val queue: RoomMutationQueue,
    private val network: NetworkMonitor,
    private val settings: SettingsRepository,
    private val policy: CachePolicy,
    private val clock: () -> Long,
) : NicoChannelRepository {
    constructor(
        database: NicoChannelDatabase, api: NicoChannelApiClient, queue: RoomMutationQueue,
        network: NetworkMonitor, settings: SettingsRepository,
        policy: CachePolicy = CachePolicy(), clock: () -> Long = System::currentTimeMillis,
    ) : this(database.cache(), TransactionRunner { database.withTransaction(it) },
        api, queue, network, settings, policy, clock)

    init {
        // The player can request a session before the detail refresh completes.
        (api as? DefaultNicoChannelApiClient)?.routes = object : ContentRoutes {
            override suspend fun videoSite(code: String) = cache.videoSite(code)
            override suspend fun articleSummary(code: String) = cache.articleData(code)?.decode<ArticleSummary>()
        }
    }

    internal suspend fun resolveLink(link: NicoChannelDeepLink): Long? {
        val slug = when (link) {
            NicoChannelDeepLink.Home -> return null
            is NicoChannelDeepLink.Channel -> link.slug
            is NicoChannelDeepLink.Video -> link.slug
            is NicoChannelDeepLink.Article -> link.slug
        }
        val cached = channels().first().firstOrNull { it.slug?.trim('/') == slug }?.id
        return (api as? DefaultNicoChannelApiClient)?.resolveLink(link, slug, cached, online) ?: cached
    }

    internal val accountGeneration get() = queue.generation
    private val states = queue.dao.states().map(::Overrides)
    private val online get() = network.connectionState.value != ConnectionState.OFFLINE
    private val locks = Array(32) { Mutex() }

    override fun banners() = cache.banners().map { it.map { row -> row.decode<PortalBanner>() } }
    override fun headlines() = cache.headlines().map { it.map { row -> row.decode<PortalHeadline>() } }
    override fun channels() = combine(cache.channels(), states) { rows, local ->
        rows.map { local.channel(it.decode()) }
    }
    override fun channel(siteId: Long) = combine(cache.channel(siteId), states) { row, local ->
        row?.detail?.decode<ChannelDetail>()?.copy(summary = local.channel(row.summary.decode()))
    }
    // Older cache versions persisted LIVE indefinitely. Only promote recently confirmed broadcasts.
    private fun VideoSummary.withFreshLiveStatus(now: Long): VideoSummary =
        if (isLiveNow && !policy.fresh(liveObservedAtEpochMs, now, policy.portalMs)) {
            copy(type = ContentType.LIVE, isLiveNow = false)
        } else this

    override fun videos(siteId: Long?) = combine(cache.videos(siteId), states) { rows, local ->
        // Dates are stored inside the serialized summary, including on pre-upgrade rows.
        val now = clock()
        rows.map { local.video(it.decode()).withFreshLiveStatus(now) }.sortedByDescending { it.displayDate }
    }
    override fun portalVideos() = combine(cache.portalVideos(), states) { rows, local ->
        val now = clock()
        rows.map { row ->
            val video = local.video(row.data.decode()).withFreshLiveStatus(now)
            if (row.stream) video.copy(type = ContentType.LIVE) else video
        }.sortedByDescending { it.displayDate }
    }
    override fun video(contentCode: String) = combine(cache.video(contentCode), states) { row, local ->
        row?.detail?.decode<VideoDetail>()?.copy(summary = local.video(row.summary.decode()))
    }
    override fun articles(siteId: Long?) = combine(cache.articles(siteId), states) { rows, local ->
        rows.map { local.article(it.decode()) }.sortedByDescending { it.publishedAt }
    }
    override fun article(articleCode: String) = combine(cache.article(articleCode), states) { row, local ->
        row?.detail?.decode<ArticleDetail>()?.copy(summary = local.article(row.summary.decode()))
    }
    override fun articleComments(articleCode: String) = cache.comments(articleCode).map { rows ->
        rows.map { it.data.decode<ArticleComment>().copy(isPending = it.isPending) }
    }
    fun videoComments(contentCode: String, fromMs: Long, toMs: Long) =
        cache.danmaku(contentCode, fromMs, toMs).map { rows ->
            rows.map { it.data.decode<DanmakuComment>().copy(isPending = it.isPending) }
        }
    override fun notifications() = cache.notifications().map { it.map { row -> row.decode<NotificationItem>() } }
    override fun profile() = cache.profile().map { it?.decode<UserProfile>() }

    suspend fun searchLocal(query: String): SearchResults {
        val pattern = "%" + query.trim().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
        return states.first().apply(SearchResults(
            cache.findChannels(pattern).map { it.decode() },
            cache.findVideos(pattern).map { it.decode() },
            cache.findArticles(pattern).map { it.decode() },
        ))
    }

    override suspend fun search(query: String, page: Int): SearchResults {
        val local = searchLocal(query)
        if (!online || query.isBlank()) return local
        val started = clock()
        val account = queue.generation
        val remote = try {
            api.search(query, page)
        } catch (_: IOException) {
            return local
        }
        var merged = remote
        transaction.run { if (!queue.changingAccount && account == queue.generation) merged = save(remote, started) }
        if (queue.changingAccount || account != queue.generation) return searchLocal(query)
        return states.first().apply(merged)
    }

    private suspend fun save(results: SearchResults, started: Long): SearchResults {
        // Directory, search and page_base_info share a row but may supply different fields.
        val cachedChannels = results.channels.map { it.id }.chunked(900)
            .flatMap { cache.channelDataFor(it) }.map { it.decode<ChannelSummary>() }.associateBy { it.id }
        val channels = results.channels.map { row ->
            val cached = cachedChannels[row.id] ?: return@map row
            row.copy(
                isFollowing = if (row.followStateKnown) row.isFollowing else cached.isFollowing,
                isMember = if (row.membershipStateKnown) row.isMember else cached.isMember,
                name = row.name.ifBlank { cached.name },
                description = row.description.ifBlank { cached.description },
                slug = row.slug?.takeIf { it.isNotBlank() } ?: cached.slug,
                iconUrl = row.iconUrl?.takeIf { it.isNotBlank() } ?: cached.iconUrl,
                coverUrl = row.coverUrl?.takeIf { it.isNotBlank() } ?: cached.coverUrl,
                accentColorHex = row.accentColorHex?.takeIf { it.isNotBlank() } ?: cached.accentColorHex,
            )
        }
        // Preserve cached preferences when the server omits a field or returns null.
        val incompleteVideos = results.videos.filter { !it.likeStateKnown || it.siteName.isNullOrBlank() }.map { it.contentCode }
        val unknownBookmarks = results.articles.filterNot { it.bookmarkStateKnown }.map { it.articleCode }
        val cachedVideos = if (incompleteVideos.isEmpty()) emptyMap() else cache.videoDataFor(incompleteVideos)
            .map { it.decode<VideoSummary>() }.associateBy { it.contentCode }
        val cachedBookmarks = if (unknownBookmarks.isEmpty()) emptyMap() else cache.articleDataFor(unknownBookmarks)
            .map { it.decode<ArticleSummary>() }.associate { it.articleCode to it.isBookmarked }
        val videos = results.videos.map { row ->
            val cached = cachedVideos[row.contentCode] ?: return@map row
            row.copy(
                isLiked = if (row.likeStateKnown) row.isLiked else cached.isLiked,
                siteName = row.siteName?.takeIf { it.isNotBlank() } ?: cached.siteName,
            )
        }
        val articles = results.articles.map { row ->
            cachedBookmarks[row.articleCode]?.let { row.copy(isBookmarked = it) } ?: row
        }
        cache.saveChannels(channels.map { ChannelEntity(it.id, "${it.name} ${it.description}", it.json()) })
        cache.saveVideos(videos.map {
            val summary = if (it.isLiveNow) it.copy(liveObservedAtEpochMs = started) else it
            VideoEntity(it.contentCode, it.siteId, it.title, summary.json())
        })
        cache.saveArticles(articles.map { ArticleEntity(it.articleCode, it.siteId, "${it.title} ${it.excerpt.orEmpty()}", it.json()) })
        // Retire only fields acknowledged before the request started. Pending writes always win.
        queue.dao.retire(FOLLOW_CHANNEL, channels.filter { it.followStateKnown }.map { it.id.toString() }, started)
        val codes = videos.map { it.contentCode }
        queue.dao.retire(WATCH_PROGRESS, codes, started)
        return SearchResults(channels, videos, articles)
    }

    private suspend fun <T> refresh(
        key: String, ttl: Long, force: Boolean, fetch: suspend () -> T, persist: suspend (T, Long) -> Unit,
    ) = locks[key.hashCode().mod(locks.size)].withLock {
        if (!online) return@withLock
        val started = clock()
        if (!force && policy.fresh(cache.fetchedAt(key), started, ttl)) return@withLock
        val account = queue.generation
        val data = fetch()
        transaction.run {
            if (queue.changingAccount || account != queue.generation) return@run
            persist(data, started)
            if (!key.startsWith("danmaku/") || !force) cache.stamp(SyncMetadataEntity(key, clock()))
        }
    }

    suspend fun prefetchPortal() {
        if (policy.canPrefetch(network.connectionState.value, settings.settings.first())) refreshPortal()
    }

    private suspend fun sections(vararg jobs: suspend () -> Unit) = supervisorScope {
        val results = jobs.map { job -> async { runCatching { job() } } }.awaitAll()
        // Report failure to the UI only after all successful sections have committed.
        results.forEach { it.getOrThrow() }
    }

    override suspend fun refreshPortal(force: Boolean) = sections(
        {
            refresh("banners", policy.portalMs, force, api::banners) { rows, _ ->
                cache.clearBanners()
                cache.insertBanners(rows.map { PortalBannerEntity(it.id, it.json()) })
            }
        },
        {
            refresh("headlines", policy.portalMs, force, api::headlines) { rows, _ ->
                cache.clearHeadlines()
                cache.insertHeadlines(rows.map { PortalHeadlineEntity(it.id, it.json()) })
            }
        },
        {
            try {
                refresh("channels", policy.portalMs, force, { api.channels(1) }) { rows, start ->
                    save(SearchResults(rows, emptyList(), emptyList()), start)
                }
            } finally {
                if (online && currentCoroutineContext().isActive) refreshFollowedVideos(force)
            }
        },
        { refreshVideos(null, force) },
        { refreshArticles(null, force) },
    )

    private suspend fun refreshFollowedVideos(force: Boolean) {
        val follows = channels().first().filter { it.isFollowing }.sortedByDescending { it.isLiveNow }.take(6)
        val permits = Semaphore(3)
        supervisorScope {
            follows.map { channel ->
                async {
                    permits.withPermit {
                        try {
                            refreshVideos(channel.id, force)
                        } catch (_: IOException) {
                            // Keep this channel's cached cards and retry on the next refresh.
                        }
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun refreshVideos(siteId: Long?, force: Boolean) =
        refresh("videos/$siteId", if (siteId == null) policy.portalMs else policy.channelMs, force,
            { api.videos(siteId, 1) }) { rows, start ->
            save(SearchResults(emptyList(), rows, emptyList()), start)
            if (siteId == null) {
                cache.clearPortalVideos()
                cache.insertPortalVideos(rows.distinctBy { it.contentCode }.mapIndexed { index, video ->
                    PortalVideoEntity(video.contentCode, index, video.type == ContentType.LIVE)
                })
            }
        }

    private suspend fun refreshArticles(siteId: Long?, force: Boolean) =
        refresh("articles/$siteId", if (siteId == null) policy.portalMs else policy.channelMs, force,
            { api.articles(siteId, 1) }) { rows, start ->
            save(SearchResults(emptyList(), emptyList(), rows), start)
        }

    internal suspend fun refreshChannelInfo(siteId: Long, force: Boolean = false) =
        refresh("channel/$siteId", policy.channelMs, force, { api.channel(siteId) }) { row, start ->
            save(SearchResults(listOf(row.summary), emptyList(), emptyList()), start)
            cache.saveChannel(ChannelDetailEntity(siteId, row.json()))
        }

    override suspend fun refreshChannel(siteId: Long, force: Boolean) = sections(
        { refreshChannelInfo(siteId, force) },
        { refreshVideos(siteId, force) },
        { refreshArticles(siteId, force) },
    )

    override suspend fun refreshVideo(contentCode: String, force: Boolean) =
        refresh("video/$contentCode", policy.detailMs, force, { api.video(contentCode) }) { row, start ->
            save(SearchResults(emptyList(), listOf(row.summary), emptyList()), start)
            cache.saveVideo(VideoDetailEntity(contentCode, row.json()))
        }

    override suspend fun refreshArticle(articleCode: String, force: Boolean) {
        refresh("article/$articleCode", policy.detailMs, force, { api.article(articleCode) }) { row, start ->
            save(SearchResults(emptyList(), emptyList(), listOf(row.summary)), start)
            cache.saveArticle(ArticleDetailEntity(articleCode, row.json()))
        }
        refresh("comments/$articleCode", policy.detailMs, force, { api.articleComments(articleCode, 1) }) { rows, _ ->
            cache.addComments(rows.map { ArticleCommentEntity(articleCode, it.id, it.json(), false) })
        }
    }

    internal suspend fun receiveComment(code: String, comment: DanmakuComment) = transaction.run {
        saveComments(code, listOf(comment))
    }

    private suspend fun saveComments(code: String, rows: List<DanmakuComment>) {
        for (row in rows) {
            // Some servers assign a new ID instead of echoing our idempotency key.
            if (row.isSelf) {
                cache.localEchoes(code, row.playbackTimeMs, row.id)
                    .firstOrNull { it.data.decode<DanmakuComment>().message == row.message }
                    ?.let { cache.removeEcho(code, it.id) }
            }
        }
        cache.addDanmaku(rows.map { DanmakuCommentEntity(code, it.id, it.playbackTimeMs, it.json(), false) })
    }

    suspend fun refreshVideoComments(code: String, fromMs: Long, toMs: Long, force: Boolean = false): Boolean {
        // A skipped refresh (offline or changing accounts) is different from an empty history page.
        var saved = false
        refresh("danmaku/$code/$fromMs/$toMs", policy.detailMs, force,
            { api.videoComments(code, fromMs, toMs) }) { rows, _ ->
            saveComments(code, rows)
            saved = true
        }
        return saved
    }

    override suspend fun refreshNotifications(force: Boolean) =
        refresh("notifications", policy.portalMs, force, { api.notifications(1) }) { rows, _ ->
            cache.clearNotifications()
            cache.insertNotifications(rows.map { NotificationEntity(it.id, it.json()) })
        }

    suspend fun refreshProfile(force: Boolean = false) =
        refresh("profile", policy.portalMs, force, api::profile) { row, _ ->
            cache.saveProfile(UserProfileEntity(row.json()))
        }

    private suspend fun write(type: MutationType, target: String, payload: String, key: String = UUID.randomUUID().toString()) =
        queue.enqueue(PendingMutation(key, key, type, target, payload, clock()))

    override suspend fun setFollowing(siteId: Long, following: Boolean) =
        write(FOLLOW_CHANNEL, siteId.toString(), mapOf("following" to following).json())
    override suspend fun setLiked(contentCode: String, liked: Boolean) =
        write(LIKE_VIDEO, contentCode, mapOf("liked" to liked).json())
    override suspend fun setBookmarked(articleCode: String, bookmarked: Boolean) =
        write(BOOKMARK_ARTICLE, articleCode, mapOf("bookmarked" to bookmarked).json())
    suspend fun saveWatchProgress(contentCode: String, positionMs: Long) =
        write(WATCH_PROGRESS, contentCode, mapOf("positionMs" to positionMs).json())
    override suspend fun postArticleComment(articleCode: String, body: String) =
        write(POST_ARTICLE_COMMENT, articleCode, ArticlePayload(body).json())
    suspend fun postVideoComment(contentCode: String, comment: DanmakuComment) =
        write(POST_VIDEO_COMMENT, contentCode, comment.json(), comment.id.ifBlank { UUID.randomUUID().toString() })

    override suspend fun clearCache() = clear(accountChange = false)

    internal suspend fun resetAccount() {
        clear(accountChange = true)
        (api as? DefaultNicoChannelApiClient)?.resetAccount()
    }

    private suspend fun clear(accountChange: Boolean) = transaction.run {
        if (accountChange) {
            queue.resetAccount()
            cache.clearPendingComments()
            cache.clearPendingDanmaku()
        }
        with(cache) {
            clearBanners()
            clearHeadlines()
            clearChannels()
            clearChannelDetails()
            clearPortalVideos()
            clearVideos()
            clearVideoDetails()
            clearArticles()
            clearArticleDetails()
            clearComments()
            clearDanmaku()
            clearProfile()
            clearNotifications()
            clearMetadata()
        }
        if (!accountChange) queue.dao.clearSynced()
    }
}

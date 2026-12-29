package me.shedaniel.nicochannel.core.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.model.MutationType.*
import me.shedaniel.nicochannel.core.network.*
import me.shedaniel.nicochannel.feature.player.*
import me.shedaniel.nicochannel.feature.ui.directory
import me.shedaniel.nicochannel.feature.ui.homeFeed
import me.shedaniel.nicochannel.feature.ui.sortLiveStreams
import java.time.Instant
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.lang.reflect.Proxy

// Fail on any unplanned API/DAO call, including reads triggered by collecting UI flows.
private inline fun <reified T> stub(crossinline handle: (String, Array<out Any?>) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        handle(method.name, args ?: emptyArray())
    } as T

private class MemoryMutations : MutationDao {
    val rows = linkedMapOf<String, PendingMutation>()
    val receipts = mutableSetOf<String>()
    val overlays = MutableStateFlow<List<LocalState>>(emptyList())
    val pending = MutableStateFlow(0)
    val confirmed = mutableSetOf<String>()
    override suspend fun clearPending() { rows.clear(); pending.value = 0 }
    override suspend fun clearStates() { overlays.value = emptyList() }
    override suspend fun clearReceipts() = receipts.clear()
    override fun count() = pending
    override fun states() = overlays
    override suspend fun claim(receipt: MutationReceipt) = if (receipts.add(receipt.idempotencyKey)) 1L else -1L
    override suspend fun insert(row: PendingMutationEntity) {
        rows[row.mutation.id] = row.mutation
        pending.value = rows.size
    }
    override suspend fun get(id: String) = rows[id]?.let(::PendingMutationEntity)
    override suspend fun nextDue() = rows.values.minOfOrNull { it.nextAttemptAtEpochMs }
    override suspend fun due(now: Long, limit: Int) = rows.values.filter { it.nextAttemptAtEpochMs <= now }
        .sortedBy { it.nextAttemptAtEpochMs }.take(limit).map(::PendingMutationEntity)
    override suspend fun delete(id: String) {
        rows.remove(id)
        pending.value = rows.size
    }
    override suspend fun supersede(type: MutationType, target: String) {
        rows.values.removeAll { it.type == type && it.targetId == target }
        pending.value = rows.size
    }
    override suspend fun state(type: MutationType, target: String) =
        overlays.value.find { it.type == type && it.targetId == target }
    override suspend fun saveState(row: LocalState) {
        retireRejected(row.type, row.targetId)
        overlays.value += row
    }
    override suspend fun retireRejected(type: MutationType, target: String) {
        overlays.value = overlays.value.filterNot { it.type == type && it.targetId == target }
    }
    override suspend fun retire(type: MutationType, targets: List<String>, started: Long) {
        overlays.value = overlays.value.filterNot {
            it.type == type && it.targetId in targets && (it.acknowledgedAtEpochMs ?: Long.MAX_VALUE) < started
        }
    }
    override suspend fun clearSynced() {
        overlays.value = overlays.value.filter { it.acknowledgedAtEpochMs == null }
    }
    override suspend fun retry(id: String, next: Long, error: String?) {
        val old = rows[id] ?: return
        rows[id] = old.copy(attemptCount = old.attemptCount + 1, nextAttemptAtEpochMs = next, lastError = error)
    }
    override suspend fun confirmArticle(code: String, key: String) { confirmed += key }
    override suspend fun confirmVideo(code: String, key: String) { confirmed += key }
    override suspend fun rejectArticle(code: String, key: String) = Unit
    override suspend fun rejectVideo(code: String, key: String) = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class LocalFirstTest {
    @get:Rule val temp = TemporaryFolder()
    private var now = 10_000L
    private val monitor = object : NetworkMonitor {
        override val connectionState = MutableStateFlow(ConnectionState.OFFLINE)
    }
    private val settings = object : SettingsRepository {
        override val settings = MutableStateFlow(AppSettings())
        override suspend fun update(transform: (AppSettings) -> AppSettings) { settings.update(transform) }
    }
    private val channel = ChannelSummary(7, name = "Music", description = "", isFollowing = false,
        isMember = false, isLiveNow = false, isNew = false, hashtags = emptyList())
    private val video = VideoSummary("v", 7, title = "Music", durationSeconds = 10, type = ContentType.VOD,
        isLiveNow = false, isScheduled = false, isMemberOnly = false, hasFreePreview = true,
        viewCount = null, commentCount = null, resumePositionMs = 0, isLiked = false, tags = emptyList())
    private val article = ArticleSummary(55, "post", 7, themeRelativeUrl = "blog", title = "Music",
        isMemberOnly = false, commentCount = 0, categories = emptyList(), isBookmarked = false)
    private val calls = mutableListOf<String>()
    private val sent = mutableListOf<PendingMutation>()
    private var submit: suspend (PendingMutation) -> Unit = {}
    private val reads = stub<NicoChannelApiClient> { name, _ ->
        calls += name
        when (name) {
            "channels" -> listOf(channel)
            "videos" -> listOf(video)
            "articles" -> listOf(article)
            "banners", "headlines", "notifications", "videoComments" -> emptyList<Any>()
            else -> error("Unexpected API call $name")
        }
    }
    private val api = object : NicoChannelApiClient by reads {
        override suspend fun submit(mutation: PendingMutation) {
            calls += "submit"
            sent += mutation
            this@LocalFirstTest.submit(mutation)
        }
    }
    private val dao = MemoryMutations()
    private val stamps = mutableMapOf<String, Long>()
    private val comments = mutableListOf<ArticleCommentEntity>()
    private val danmaku = mutableListOf<DanmakuCommentEntity>()
    private val cleared = mutableSetOf<String>()
    private val videoRows = MutableStateFlow(listOf(video.json()))
    private val channelRows = MutableStateFlow(listOf(channel.json()))
    private val cache = stub<CacheDao> { name, args ->
        when (name) {
            "videoDataFor" -> listOf(video.copy(isLiked = true).json())
            "articleDataFor" -> listOf(article.copy(isBookmarked = true).json())
            "videoSite" -> video.siteId
            "articleData" -> article.json()
            "articles" -> flowOf(listOf(article.json()))
            "channels" -> channelRows
            "channelDataFor" -> channelRows.value
            "saveChannels" -> (args[0] as List<*>).filterIsInstance<ChannelEntity>().forEach { row ->
                channelRows.value = listOf(row.data)
            }
            "videos" -> videoRows
            "findChannels" -> listOf(channel.json())
            "findVideos" -> listOf(video.json())
            "findArticles" -> emptyList<String>()
            "fetchedAt" -> stamps[args[0]]
            "stamp" -> (args[0] as SyncMetadataEntity).let { stamps[it.cacheKey] = it.lastFetchedAtEpochMs }
            "addComments" -> comments.addAll((args[0] as List<*>).filterIsInstance<ArticleCommentEntity>())
            "addDanmaku" -> (args[0] as List<*>).filterIsInstance<DanmakuCommentEntity>().forEach { row ->
                danmaku.removeAll { it.id == row.id }
                danmaku += row
            }
            "comments" -> flowOf(comments.map { it.copy(isPending = it.isPending && it.id !in dao.confirmed) })
            "danmaku" -> flowOf(danmaku.map { it.copy(isPending = it.isPending && it.id !in dao.confirmed) })
            "clearPortalVideos", "insertPortalVideos", "saveChannel", "saveVideos", "saveArticles", "clearBanners", "clearHeadlines",
            "insertBanners", "insertHeadlines", "insertNotifications", "saveVideo", "saveArticle" -> Unit
            "clearPendingComments" -> comments.removeAll { it.isPending }
            "clearPendingDanmaku" -> danmaku.removeAll { it.isPending }
            "clearComments" -> comments.removeAll { !it.isPending }
            "clearDanmaku" -> danmaku.removeAll { !it.isPending }
            "clearChannels", "clearChannelDetails", "clearArticles", "clearArticleDetails", "clearVideos",
            "clearVideoDetails", "clearProfile", "clearNotifications", "clearMetadata" -> cleared.add(name)
            else -> error("Unexpected cache call $name")
        }
    }
    private val transaction = TransactionRunner { it() }
    private val scheduled = mutableListOf<Long>()
    private val queue = RoomMutationQueue(dao, cache, transaction, { scheduled += it }, { now }, "自分")
    private val repo = LocalFirstNicoChannelRepository(cache, transaction, api, queue, monitor, settings, CachePolicy()) { now }
    private fun TestScope.engine() = DefaultSyncEngine(queue, api, monitor, backgroundScope,
        { now }, BackoffPolicyCalculator(jitterFactor = 0.0))
    private fun online() { monitor.connectionState.value = ConnectionState.WIFI }

    @Test fun freshClientUsesRoomForPlaybackDetailsAndArticleComments() = runTest {
        online()
        MockWebServer().use { server ->
            val cold = DefaultNicoChannelApiClient(baseUrl = server.url("/fc").toString())
            val repository = LocalFirstNicoChannelRepository(cache, transaction, cold, queue, monitor, settings, CachePolicy()) { now }
            fun reply(json: String) = server.enqueue(MockResponse().setBody(json))
            reply("""{"video_page":{}}""")
            reply("""{"content_url":"https://cdn.example/v.m3u8"}""")
            cold.playbackStream("v")
            assertEquals("7", server.takeRequest().getHeader("fc_site_id"))
            assertEquals("7", server.takeRequest().getHeader("fc_site_id"))
            reply("""{"video_page":{"title":"video"}}""")
            repository.refreshVideo("v")
            assertEquals("7", server.takeRequest().getHeader("fc_site_id"))
            reply("""{"article":{"title":"article"}}""")
            reply("""{"article_comments":[]}""")
            repository.refreshArticle("post")
            assertEquals("/fc/fanclub_sites/7/article_themes/blog/articles/post", server.takeRequest().path)
            assertTrue(server.takeRequest().path!!.startsWith("/fc/articles/55/article_comments?"))
            repository.refreshVideo("v")
            repository.refreshArticle("post")
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun cacheClearKeepsPendingWritesButLogoutRemovesAllAccountState() = runTest {
        repo.setFollowing(7, true)
        repo.setLiked("v", true)
        repo.setBookmarked("post", true)
        repo.postArticleComment("post", "hello")
        repo.postVideoComment("v", DanmakuComment("mine", 10, "hello", now,
            position = DanmakuPosition.TOP, colorHex = "#FFFFFF"))
        repo.clearCache()
        assertEquals(5, dao.rows.size)
        assertEquals("自分", repo.articleComments("post").first().single().authorName)
        assertTrue(danmaku.single().isPending)
        cleared.clear()
        val engine = engine()
        engine.changeAccount { repo.resetAccount() }
        assertTrue(cleared.containsAll(listOf("clearProfile", "clearNotifications", "clearMetadata")))
        assertTrue(dao.rows.isEmpty() && dao.receipts.isEmpty() && dao.overlays.value.isEmpty())
        assertTrue(comments.isEmpty() && danmaku.isEmpty())
        online()
        engine.sync()
        assertTrue(sent.isEmpty())
    }

    @Test fun accountChangeWaitsForActiveUploadAndDiscardsRetries() = runTest {
        repo.setFollowing(7, true)
        val gate = CompletableDeferred<Unit>()
        submit = { gate.await(); throw IOException() }
        online()
        val engine = engine()
        runCurrent()
        val logout = launch { engine.changeAccount { repo.resetAccount() } }
        runCurrent()
        assertFalse(logout.isCompleted)
        gate.complete(Unit)
        logout.join()
        now += 60000
        engine.sync()
        assertEquals(1, sent.size)
        assertTrue(dao.rows.isEmpty())
    }

    @Test fun pageBaseInfoWithoutFollowStateKeepsFollowedChannelOnHome() = runTest {
        val directory = Json.parseToJsonElement("""
            {"id":7,"fanclub_site_name":"Music","is_following":true,"fanclub_membership":{},
             "description":"Concerts","relative_url":"music","fanclub_design":{"app_icon_url":"icon"}}
        """).jsonObject.channelSummary()
        val partial = Json.parseToJsonElement("""{"fanclub_site_name":"Music updated"}""").jsonObject.channelDetail(7)
        val client = object : NicoChannelApiClient by api {
            override suspend fun channels(page: Int) = listOf(directory)
            override suspend fun channel(siteId: Long) = partial
            override suspend fun search(query: String, page: Int) =
                SearchResults(listOf(partial.summary), emptyList(), emptyList())
        }
        val repository = LocalFirstNicoChannelRepository(cache, transaction, client, queue, monitor, settings, CachePolicy()) { now }
        online()
        repository.refreshPortal()
        assertTrue(repository.channels().first().single().isFollowing)
        repository.refreshChannel(7)
        val home = repository.channels().first().single()
        assertTrue(home.isFollowing)
        assertTrue(home.isMember)
        assertEquals("Music updated", home.name)
        assertEquals("Concerts", home.description)
        assertEquals("music", home.slug)
        assertEquals("icon", home.iconUrl)
        assertEquals(home, repository.search("Music").channels.single())
    }

    @Test fun onlyExplicitFollowStatusRetiresAcknowledgedFollow() = runTest {
        var response = """{"id":7,"is_following":null}"""
        val client = object : NicoChannelApiClient by api {
            override suspend fun channels(page: Int) = listOf(Json.parseToJsonElement(response).jsonObject.channelSummary())
        }
        val repository = LocalFirstNicoChannelRepository(cache, transaction, client, queue, monitor, settings, CachePolicy()) { now }
        repository.setFollowing(7, true)
        queue.remove(dao.rows.keys.single())
        now++
        online()
        repository.refreshPortal()
        assertTrue(repository.channels().first().single().isFollowing)
        response = """{"id":7,"is_following":false}"""
        repository.refreshPortal(true)
        assertFalse(repository.channels().first().single().isFollowing)
    }

    @Test fun omittedFlagsKeepPreviouslyCachedValuesInSearch() = runTest {
        val incomplete = object : NicoChannelApiClient by api {
            override suspend fun search(query: String, page: Int) = SearchResults(emptyList(),
                listOf(video.copy(likeStateKnown = false)), listOf(article.copy(bookmarkStateKnown = false)))
        }
        val repository = LocalFirstNicoChannelRepository(cache, transaction, incomplete, queue, monitor, settings, CachePolicy()) { now }
        online()
        val results = repository.search("Music")
        assertTrue(results.videos.single().isLiked)
        assertTrue(results.articles.single().isBookmarked)
    }

    @Test fun acknowledgedPreferencesSurviveMissingServerFields() = runTest {
        repo.setLiked("v", true)
        repo.setBookmarked("post", true)
        dao.rows.keys.toList().forEach { queue.remove(it) }
        now++
        online()
        repo.refreshPortal()
        assertTrue(repo.videos().first().single().isLiked)
        assertTrue(repo.articles().first().single().isBookmarked)
    }

    @Test fun partialFailuresCommitOtherSectionsAndRetryOnlyFailures() = runTest {
        val broken = object : NicoChannelApiClient by api {
            override suspend fun banners(): List<PortalBanner> = throw IOException()
            override suspend fun channel(siteId: Long): ChannelDetail = throw IOException()
        }
        val repository = LocalFirstNicoChannelRepository(cache, transaction, broken, queue, monitor, settings, CachePolicy()) { now }
        online()
        assertTrue(runCatching { repository.refreshPortal() }.exceptionOrNull() is IOException)
        assertTrue(runCatching { repository.refreshChannel(7) }.exceptionOrNull() is IOException)
        assertTrue(stamps.keys.containsAll(listOf("channels", "headlines", "articles/null", "videos/null", "videos/7", "articles/7")))
        assertFalse("banners" in stamps)
        calls.clear()
        repo.refreshPortal()
        assertEquals(listOf("banners"), calls)
    }

    @Test fun notificationRetryForcesFetchWithinTtl() = runTest {
        online()
        repeat(2) { repo.refreshNotifications() }
        repo.refreshNotifications(force = true)
        assertEquals(listOf("notifications", "notifications"), calls)
    }

    @Test fun liveEchoReplacesPendingAndPollingStopsOnCancellation() = runTest {
        val comment = DanmakuComment("mine", 10, "hi", now, position = DanmakuPosition.TOP, colorHex = "#FFFFFF")
        repo.postVideoComment("v", comment)
        online()
        val job = backgroundScope.launch {
            observeComments(repo, "v", 0, 100, { 100L }) {
                flow { emit(comment); throw IOException("socket unavailable") }
            }.collect()
        }
        runCurrent()
        assertFalse(repo.videoComments("v", 0, 100).first().single().isPending)
        advanceTimeBy(5100)
        assertEquals(2, calls.count { it == "videoComments" })
        job.cancelAndJoin()
        advanceTimeBy(10000)
        assertEquals(2, calls.count { it == "videoComments" })
    }

    @Test fun offlineReadsAndSearchUseOnlyCache() = runTest {
        repo.refreshPortal()
        assertEquals(channel, repo.channels().first().single())
        assertEquals(video, repo.videos().first().single())
        assertEquals(listOf(channel), repo.search("Music").channels)
        assertEquals(listOf(video), repo.search("Music").videos)
        assertTrue(calls.isEmpty())
    }

    @Test fun rapidChangesAndStaleServerSnapshotsPreserveEachField() = runTest {
        repo.setFollowing(7, true)
        val obsolete = dao.rows.keys.single()
        repo.setFollowing(7, false)
        repo.setFollowing(7, true)
        queue.remove(obsolete)
        assertEquals(1, queue.pendingCount.first())
        repo.setLiked("v", true)
        repo.saveWatchProgress("v", 123)
        repo.saveWatchProgress("v", 456)
        assertEquals(3, queue.pendingCount.first())
        online()
        repo.refreshPortal(true)
        assertTrue(repo.channels().first().single().isFollowing)
        val cached = repo.videos().first().single()
        assertTrue(cached.isLiked)
        assertEquals(456L, cached.resumePositionMs)
        assertEquals(cached, repo.searchLocal("Music").videos.single())
    }

    @Test fun duplicateCommentsAreRejectedEvenAfterAcknowledgement() = runTest {
        repeat(2) { repo.postArticleComment("a", "same body") }
        val first = dao.rows.values.first()
        queue.enqueue(first.copy(id = "redelivered"))
        assertEquals(2, repo.articleComments("a").first().count { it.isPending })
        val comment = DanmakuComment("local", 33, "hi", now, position = DanmakuPosition.TOP, colorHex = "#FFFFFF")
        repeat(2) { repo.postVideoComment("v", comment) }
        assertTrue(repo.videoComments("v", 0, 100).first().single().isPending)
        online()
        val engine = engine()
        engine.sync()
        queue.enqueue(first)
        engine.sync()
        assertEquals(3, sent.size)
        assertEquals(3, sent.map { it.idempotencyKey }.distinct().size)
        assertFalse(repo.articleComments("a").first().any { it.isPending })
        assertFalse(repo.videoComments("v", 0, 100).first().single().isPending)
    }

    @Test fun backoffCapsBeforeJitterAndDoesNotOverflow() {
        val plain = BackoffPolicyCalculator(random = { 0.5 })
        assertEquals(listOf(2000L, 4000L, 8000L, 16000L), (1..4).map(plain::delayMs))
        assertEquals(600000L, plain.delayMs(Int.MAX_VALUE))
        assertEquals(1500L, BackoffPolicyCalculator(random = { 0.0 }).delayMs(1))
        assertEquals(750000L, BackoffPolicyCalculator(random = { 1.0 }).delayMs(100))
    }

    @Test fun transientFailureDoesNotStopBatchAndRetriesOnlyWhenDue() = runTest {
        (1L..3L).forEach { repo.setFollowing(it, true) }
        submit = { if (it.targetId == "2" && it.attemptCount == 0) throw IOException("HTTP 500") }
        online()
        val engine = engine()
        runCurrent()
        assertEquals(listOf("1", "2", "3"), sent.map { it.targetId })
        assertEquals(SyncStatus.ERROR, engine.status.value)
        assertEquals(1, dao.rows.values.single().attemptCount)
        assertEquals(now + 2000, scheduled.last())
        now += 1999
        engine.sync()
        assertEquals(3, sent.size)
        now++
        engine.sync()
        runCurrent()
        assertEquals("2", sent.last().targetId)
        assertEquals(4, sent.size)
        assertEquals(SyncStatus.IDLE, engine.status.value)
    }

    @Test fun permanentFailureRollsBackButAuthTimeoutAndRateLimitRetry() = runTest {
        listOf(400L, 401L, 408L, 429L).forEach { repo.setFollowing(it, true) }
        submit = { throw IOException("HTTP ${it.targetId}") }
        online()
        engine().sync()
        assertEquals(listOf("401", "408", "429"), dao.rows.values.map { it.targetId })
        assertNull(dao.state(FOLLOW_CHANNEL, "400"))
    }

    @Test fun reconnectDrainsWithoutPolling() = runTest {
        val engine = engine()
        repo.setFollowing(7, true)
        repo.setLiked("v", true)
        runCurrent()
        assertEquals(SyncStatus.OFFLINE, engine.status.value)
        assertTrue(calls.isEmpty())
        val gate = CompletableDeferred<Unit>()
        submit = { gate.await() }
        online()
        runCurrent()
        assertEquals(SyncStatus.SYNCING, engine.status.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(2, sent.size)
        assertEquals(SyncStatus.IDLE, engine.status.value)
        advanceTimeBy(86_400_000)
        assertEquals(2, calls.size)
    }

    @Test fun liveDirectoriesOrderCachedBroadcastsByProximity() = runTest {
        val base = Instant.now()
        fun stream(code: String, hours: Long) = video.copy(contentCode = code, type = ContentType.LIVE,
            displayDate = base.plusSeconds(hours * 3600).toString(), isScheduled = hours > 0)
        val active = stream("Live Now", -1).copy(isLiveNow = true, liveObservedAtEpochMs = now)
        val rows = listOf(stream("+2w", 14 * 24), stream("Last Year", -365 * 24), active,
            stream("Yesterday", -24), stream("+1h", 1))
        videoRows.value = rows.map { it.json() }
        val cached = repo.videos(7).first()
        val expected = listOf("Live Now", "+1h", "+2w", "Yesterday", "Last Year")
        assertEquals(expected, cached.directory(live = true).map { it.contentCode })
        assertEquals(expected, homeFeed(emptyList(), emptyList(), cached).streams.map { it.contentCode })
    }

    @Test fun liveOrderUsesUtcDatesAndBreaksTiesByCode() {
        fun stream(code: String, date: String?) = video.copy(contentCode = code, type = ContentType.LIVE, displayDate = date)
        val rows = listOf(
            stream("later", "2026-12-30 04:00:00"),
            stream("b", "2026-12-30T12:00:00+09:00"),
            stream("a", "2026-12-30 03:00:00"),
            stream("older", "2026-12-29 23:00:00").copy(isLiveNow = true),
            stream("newer", "2026-12-30 00:30:00").copy(isLiveNow = true),
            stream("unknown", null),
            stream("archive", "2026-12-29"),
        )
        val sorted = sortLiveStreams(rows, Instant.parse("2026-12-30T01:00:00Z"))
        assertEquals(listOf("newer", "older", "a", "b", "later", "archive", "unknown"),
            sorted.map { it.contentCode })
    }

    @Test fun oldCachedLiveFlagsCannotOutrankNewerStreams() = runTest {
        val legacy = video.copy(type = ContentType.LIVE, isLiveNow = true, displayDate = "2022-01-01")
        val active = legacy.copy(contentCode = "now", displayDate = "2026-12-01", liveObservedAtEpochMs = now)
        val scheduled = legacy.copy(contentCode = "next", displayDate = "2026-12-02", isLiveNow = false, isScheduled = true)
        videoRows.value = listOf(legacy.json(), active.json(), scheduled.json())
        val cached = repo.videos().first()
        assertEquals(listOf("next", "now", "v"), cached.map { it.contentCode })
        assertEquals(listOf("now", "next", "v"), homeFeed(emptyList(), emptyList(), cached).streams.map { it.contentCode })
        now += 300_000
        assertFalse(repo.videos().first().any { it.isLiveNow })
    }

    @Test fun followedRefreshIsBoundedAndRetriesOnlyMissingChannels() = runTest {
        val follows = (1L..8L).map { channel.copy(id = it, isFollowing = true).json() }
        channelRows.value = follows
        stamps["channels"] = now
        val fetched = mutableListOf<Long>()
        var active = 0
        var peak = 0
        val client = object : NicoChannelApiClient by api {
            override suspend fun videos(siteId: Long?, page: Int): List<VideoSummary> {
                if (siteId == null) return emptyList()
                fetched += siteId
                peak = maxOf(peak, ++active)
                delay(20)
                active--
                if (siteId == 1L) throw IOException()
                return emptyList()
            }
        }
        val repository = LocalFirstNicoChannelRepository(cache, transaction, client, queue, monitor, settings, CachePolicy()) { now }
        online()
        repository.refreshPortal()
        assertEquals((1L..6L).toList(), fetched.sorted())
        assertEquals(3, peak)
        fetched.clear()
        repository.refreshPortal()
        assertEquals(listOf(1L), fetched)
    }

    @Test fun homeSeparatesFollowsFromPortalAndPrioritizesLive() {
        val follows = (1..7).map { video.copy(contentCode = "v$it", displayDate = "2026-12-0$it") }
        val other = video.copy(siteId = 8, contentCode = "other", displayDate = "2026-12-08")
        val older = other.copy(contentCode = "old", displayDate = "2022-01-01")
        val live = other.copy(contentCode = "now", type = ContentType.LIVE, isLiveNow = true)
        val scheduled = live.copy(contentCode = "next", isLiveNow = false, isScheduled = true, displayDate = "2026-12-09")
        val feed = homeFeed(listOf(channel.copy(isFollowing = true)), follows + other,
            listOf(older, follows.last(), scheduled, other, live))
        assertEquals((7 downTo 2).map { "v$it" }, feed.recent.map { it.contentCode })
        assertEquals(listOf(other, older), feed.discovery)
        assertEquals(listOf(live, scheduled), feed.streams)
    }

    @Test fun ttlForceAndMeteredPrefetch() = runTest {
        monitor.connectionState.value = ConnectionState.CELLULAR
        repo.prefetchPortal()
        monitor.connectionState.value = ConnectionState.ROAMING
        repo.prefetchPortal()
        assertTrue(calls.isEmpty())
        online()
        engine()
        runCurrent()
        advanceTimeBy(600_000)
        assertTrue(calls.isEmpty())
        repo.refreshPortal()
        assertEquals(5, calls.size)
        now += 299_999
        repeat(4) { repo.refreshPortal() }
        assertEquals(5, calls.size)
        now++
        repo.refreshPortal()
        assertEquals(10, calls.size)
        repo.refreshPortal(true)
        assertEquals(15, calls.size)
    }

    @Test fun coldStartWithDeferredWorkStaysPendingUntilDue() = runTest {
        repo.setLiked("v", true)
        queue.reschedule(dao.rows.keys.single(), now + 2000, "IOException")
        online()
        val engine = engine()
        runCurrent()
        assertEquals(SyncStatus.PENDING_UPLOADS, engine.status.value)
        assertTrue(sent.isEmpty())
        now += 2000
        engine.sync()
        runCurrent()
        assertEquals(SyncStatus.IDLE, engine.status.value)
        assertEquals(1, sent.size)
    }

    @Test fun concurrentDrainsAndSupersededUploadDoNotAcknowledgeNewerWrite() = runTest {
        repo.setFollowing(7, true)
        val gate = CompletableDeferred<Unit>()
        submit = { gate.await() }
        online()
        val engine = engine()
        runCurrent()
        assertEquals(1, sent.size)
        now++
        repo.setFollowing(7, false)
        val replacement = dao.rows.keys.single()
        val workers = List(3) { launch { engine.sync() } }
        gate.complete(Unit)
        workers.joinAll()
        runCurrent()
        assertEquals(2, sent.size)
        assertEquals(replacement, sent.last().id)
        assertEquals(0, queue.pendingCount.first())
        assertFalse(repo.channels().first().single().isFollowing)
    }

    @Test fun legacySettingsDoNotReenableBackgroundAudio() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            temp.root.resolve("old.preferences_pb")
        }
        store.edit { it[stringPreferencesKey("app_settings")] = "{}" }
        val previous = DataStoreSettingsRepository(store).settings.first()
        assertFalse(previous.backgroundAudioEnabled)
        assertEquals(VideoQuality.P480, previous.cellularMaxQuality)
    }

    @Test fun settingsDefaultsAndRoundTrip() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            temp.root.resolve("settings.preferences_pb")
        }
        val settings = DataStoreSettingsRepository(store)
        val defaults = AppSettings(cellularMaxQuality = VideoQuality.P720, danmakuOpacity = .85f,
            backgroundAudioEnabled = true)
        assertEquals(defaults, settings.settings.first())
        settings.update { it.copy(themeMode = ThemeMode.DARK, danmakuEnabled = false,
            downloadQuality = VideoQuality.AUDIO_ONLY, downloadOnWifiOnly = false, downloadAllowRoaming = true, downloadDanmaku = false) }
        assertEquals(defaults.copy(themeMode = ThemeMode.DARK, danmakuEnabled = false,
            downloadQuality = VideoQuality.AUDIO_ONLY, downloadOnWifiOnly = false, downloadAllowRoaming = true, downloadDanmaku = false),
            DataStoreSettingsRepository(store).settings.first())
    }
}

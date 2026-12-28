package me.shedaniel.nicochannel.core.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.model.MutationType.*
import me.shedaniel.nicochannel.core.network.*
import me.shedaniel.nicochannel.feature.player.*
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
    private val calls = mutableListOf<String>()
    private val sent = mutableListOf<PendingMutation>()
    private var submit: suspend (PendingMutation) -> Unit = {}
    private val reads = stub<NicoChannelApiClient> { name, _ ->
        calls += name
        when (name) {
            "channels" -> listOf(channel)
            "videos" -> listOf(video)
            "articles", "banners", "headlines" -> emptyList<Any>()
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
    private val cache = stub<CacheDao> { name, args ->
        when (name) {
            "channels" -> flowOf(listOf(channel.json()))
            "videos" -> flowOf(listOf(video.json()))
            "findChannels" -> listOf(channel.json())
            "findVideos" -> listOf(video.json())
            "findArticles" -> emptyList<String>()
            "fetchedAt" -> stamps[args[0]]
            "stamp" -> (args[0] as SyncMetadataEntity).let { stamps[it.cacheKey] = it.lastFetchedAtEpochMs }
            "addComments" -> comments.addAll((args[0] as List<*>).filterIsInstance<ArticleCommentEntity>())
            "addDanmaku" -> danmaku.addAll((args[0] as List<*>).filterIsInstance<DanmakuCommentEntity>())
            "comments" -> flowOf(comments.map { it.copy(isPending = it.id !in dao.confirmed) })
            "danmaku" -> flowOf(danmaku.map { it.copy(isPending = it.id !in dao.confirmed) })
            "saveChannels", "saveVideos", "saveArticles", "clearBanners", "clearHeadlines",
            "insertBanners", "insertHeadlines" -> Unit
            else -> error("Unexpected cache call $name")
        }
    }
    private val transaction = TransactionRunner { it() }
    private val scheduled = mutableListOf<Long>()
    private val queue = RoomMutationQueue(dao, cache, transaction, { scheduled += it }, { now })
    private val repo = LocalFirstNicoChannelRepository(cache, transaction, api, queue, monitor, settings, CachePolicy()) { now }
    private fun TestScope.engine() = DefaultSyncEngine(queue, api, monitor, backgroundScope,
        { now }, BackoffPolicyCalculator(jitterFactor = 0.0))
    private fun online() { monitor.connectionState.value = ConnectionState.WIFI }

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

    @Test fun settingsDefaultsAndRoundTrip() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            temp.root.resolve("settings.preferences_pb")
        }
        val settings = DataStoreSettingsRepository(store)
        val defaults = AppSettings(cellularMaxQuality = VideoQuality.P720, danmakuOpacity = .85f,
            backgroundAudioEnabled = true)
        assertEquals(defaults, settings.settings.first())
        settings.update { it.copy(themeMode = ThemeMode.DARK, danmakuEnabled = false) }
        assertEquals(defaults.copy(themeMode = ThemeMode.DARK, danmakuEnabled = false),
            DataStoreSettingsRepository(store).settings.first())
    }
}

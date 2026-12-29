@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package me.shedaniel.nicochannel.feature.ui

import app.cash.turbine.test
import kotlinx.coroutines.*
import me.shedaniel.nicochannel.feature.player.observeVideoDetail
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import me.shedaniel.nicochannel.core.data.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.*
import org.junit.*
import org.junit.Assert.*

private val channel = ChannelSummary(1, name = "Studio", description = "", isFollowing = false,
    isMember = false, isLiveNow = true, isNew = false, hashtags = listOf("music"))
private val video = VideoSummary("vod", 1, title = "Studio VOD", durationSeconds = 90, type = ContentType.VOD,
    isLiveNow = false, isScheduled = false, isMemberOnly = false, hasFreePreview = false,
    viewCount = 0, commentCount = 0, resumePositionMs = 0, isLiked = false, tags = emptyList())
private val article = ArticleSummary(2, "post", 1, themeRelativeUrl = "", title = "Studio blog",
    isMemberOnly = false, commentCount = 0, categories = emptyList(), isBookmarked = false)

internal class FakeRepo : NicoChannelRepository, NetworkMonitor {
    override val connectionState = MutableStateFlow(ConnectionState.OFFLINE)
    val channelRows = MutableStateFlow(listOf(channel))
    val videoRows = MutableStateFlow(listOf(video))
    val articleRows = MutableStateFlow(listOf(article))
    var calls = 0
    var refreshes = 0
    override fun channels() = channelRows
    override fun videos(siteId: Long?) = videoRows
    override fun articles(siteId: Long?) = articleRows
    override fun banners() = flowOf(emptyList<PortalBanner>())
    override fun headlines() = flowOf(emptyList<PortalHeadline>())
    val notificationRows = MutableStateFlow(emptyList<NotificationItem>())
    override fun notifications() = notificationRows
    override fun profile() = flowOf<UserProfile?>(null)
    override fun channel(siteId: Long) = channelRows.map { ChannelDetail(it.single(), emptyList(), emptyList()) }
    override fun video(contentCode: String) = flowOf<VideoDetail?>(null)
    override fun article(articleCode: String) = articleRows.map { ArticleDetail(it.single(), "", true) }
    override fun articleComments(articleCode: String) = flowOf(emptyList<ArticleComment>())
    override suspend fun search(query: String, page: Int): SearchResults {
        calls++
        return emptyResults.copy(videos = listOf(video, video.copy(contentCode = "live", type = ContentType.LIVE)))
    }
    override suspend fun refreshPortal(force: Boolean) { refreshes++; portalForces += force }
    val portalForces = mutableListOf<Boolean>()
    val notificationForces = mutableListOf<Boolean>()
    override suspend fun refreshNotifications(force: Boolean) { notificationForces += force }
    override suspend fun clearCache() = Unit
    override suspend fun refreshChannel(siteId: Long, force: Boolean) = Unit
    override suspend fun refreshVideo(contentCode: String, force: Boolean) = Unit
    override suspend fun refreshArticle(articleCode: String, force: Boolean) = Unit
    override suspend fun setFollowing(siteId: Long, following: Boolean) {
        channelRows.update { rows -> rows.map { if (it.id == siteId) it.copy(isFollowing = following) else it } }
    }
    override suspend fun setLiked(contentCode: String, liked: Boolean) {
        videoRows.update { rows -> rows.map { if (it.contentCode == contentCode) it.copy(isLiked = liked) else it } }
    }
    override suspend fun setBookmarked(articleCode: String, bookmarked: Boolean) {
        articleRows.update { rows -> rows.map { if (it.articleCode == articleCode) it.copy(isBookmarked = bookmarked) else it } }
    }
    override suspend fun postArticleComment(articleCode: String, body: String) = Unit
}

abstract class ModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()
}

class HomeViewModelTest : ModelTest() {
    @Test fun detailRefreshRunsAlongsideObservationUntilPlayerDetaches() = runTest {
        val details = MutableStateFlow<VideoDetail?>(null)
        val requests = mutableListOf<Pair<String, Boolean>>()
        val repository = object : NicoChannelRepository by FakeRepo() {
            override fun video(contentCode: String) = details
            override suspend fun refreshVideo(contentCode: String, force: Boolean) {
                requests += contentCode to force
                awaitCancellation()
            }
        }
        val displayed = MutableStateFlow<VideoDetail?>(null)
        for (force in listOf(false, true)) {
            val observer = launch { observeVideoDetail(repository, "vod", force, displayed) { fail() } }
            runCurrent()
            assertEquals("vod" to force, requests.last())
            assertEquals(1, details.subscriptionCount.value)
            details.value = VideoDetail(video, "description", allowComments = true, videoVendorId = 2,
                commentServerSendFlag = true, audioOnly = false)
            runCurrent()
            assertEquals(details.value?.copy(summary = video.copy(siteName = "Studio")), displayed.value)
            observer.cancelAndJoin()
            assertEquals(0, details.subscriptionCount.value)
        }
    }

    @Test fun reconnectRespectsTtlAndExplicitRetriesBypassIt() = runTest {
        val repo = FakeRepo()
        val model = HomeViewModel(repo, repo)
        runCurrent()
        repo.connectionState.value = ConnectionState.WIFI
        runCurrent()
        repo.connectionState.value = ConnectionState.CELLULAR
        runCurrent()
        model.refresh()
        model.refreshNotifications()
        model.refreshNotifications(force = true)
        runCurrent()
        assertEquals(listOf(false, true), repo.portalForces)
        assertEquals(listOf(false, true), repo.notificationForces)
    }

    @Test fun offlineRowsRemainReactiveAndRefreshIsCoalesced() = runTest {
        val repo = FakeRepo()
        val model = HomeViewModel(repo, repo)
        assertEquals(ConnectionState.OFFLINE, model.connection.value)
        model.videos.test {
            assertEquals(listOf(video), awaitItem())
            repo.videoRows.value = emptyList()
            assertTrue(awaitItem().isEmpty())
        }
        model.refresh()
        model.refresh()
        assertTrue(model.refreshing.value)
        advanceUntilIdle()
        assertEquals(1, repo.refreshes)
        assertFalse(model.refreshing.value)
    }
}

class ChannelsViewModelTest : ModelTest() {
    @Test fun optimisticMutationsAreVisibleOffline() = runTest {
        val repo = FakeRepo()
        val model = ChannelsViewModel(repo)
        model.filter.value = ChannelFilter.FOLLOWING
        model.channels.test {
            assertTrue(awaitItem().isEmpty())
            model.follow(channel).join()
            assertTrue(awaitItem().single().isFollowing)
            model.hashtag.value = "other"
            assertTrue(awaitItem().isEmpty())
        }
        model.like(video).join()
        model.bookmark(article).join()
        assertTrue(repo.videos().first().single().isLiked)
        assertTrue(repo.article("post").first().summary.isBookmarked)
    }
}

class SearchViewModelTest : ModelTest() {
    @Test fun offlineSearchMergesOnReconnectWithoutLosingLocalLikes() = runTest {
        val repo = FakeRepo()
        val model = SearchViewModel(repo, repo)
        model.query.value = "studio"
        model.results.test {
            val local = awaitItem()
            assertEquals(listOf(channel), local.channels)
            assertEquals(listOf(article), local.articles)
            assertEquals(listOf(video), local.videos)
            repo.setLiked("vod", true)
            assertTrue(awaitItem().videos.single().isLiked)
            assertEquals(0, repo.calls)
            repo.connectionState.value = ConnectionState.WIFI
            runCurrent()
            advanceTimeBy(301)
            val merged = expectMostRecentItem()
            assertEquals(2, merged.videos.size)
            assertTrue(merged.videos.first().isLiked)
            model.filter.value = SearchFilter.LIVES
            assertEquals("live", awaitItem().videos.single().contentCode)
            model.filter.value = SearchFilter.ARTICLES
            assertEquals(emptyResults.copy(articles = listOf(article)), awaitItem())
            assertEquals(1, repo.calls)
        }
    }
}

internal class FakeSettings : SettingsRepository, AuthSessionManager, NetworkTelemetry {
    override val settings = MutableStateFlow(AppSettings())
    override suspend fun update(transform: (AppSettings) -> AppSettings) = settings.update(transform)
    override val isSignedIn = MutableStateFlow(true)
    override suspend fun signIn(tokens: AuthTokens) { isSignedIn.value = true }
    override suspend fun accessToken(forceRefresh: Boolean): String? = null
    override suspend fun signOut() { isSignedIn.value = false }
    override val snapshot = MutableStateFlow(TelemetrySnapshot())
    override fun record(category: TelemetryCategory, bytes: Long) = Unit
    override fun reset() { snapshot.value = TelemetrySnapshot() }
}

class SettingsViewModelTest : ModelTest() {
    @Test fun updatesPreserveUnrelatedSettingsAndLogoutIsReactive() = runTest {
        val fake = FakeSettings()
        val model = SettingsViewModel(fake, fake, fake, FakeRepo())
        model.settings.test {
            assertEquals(AppSettings(), awaitItem())
            model.update { it.copy(themeMode = ThemeMode.DARK) }.join()
            assertEquals(ThemeMode.DARK, awaitItem().themeMode)
            model.update { it.copy(danmakuEnabled = false) }.join()
            assertEquals(AppSettings(themeMode = ThemeMode.DARK, danmakuEnabled = false), awaitItem())
        }
        model.logout().join()
        assertFalse(model.session.isSignedIn.value)
    }
}

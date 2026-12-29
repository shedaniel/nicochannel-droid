package me.shedaniel.nicochannel.feature.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import me.shedaniel.nicochannel.core.data.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.*
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

abstract class ScreenModel : ViewModel() {
    val failed = MutableStateFlow(false)
    fun runAction(block: suspend () -> Unit) = viewModelScope.launch {
        failed.value = false
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed.value = true
        }
    }
}

private val broadcastTime = DateTimeFormatter.ISO_DATE_TIME.withZone(ZoneOffset.UTC)

private fun String.broadcastInstant(): Instant? = try {
    // API timestamps are UTC without a suffix. Cached entries may include an offset.
    Instant.from(broadcastTime.parse(if (length == 10) "${this}T00:00" else replace(' ', 'T')))
} catch (_: DateTimeParseException) {
    null
}

internal fun sortLiveStreams(streams: List<VideoSummary>, now: Instant = Instant.now()): List<VideoSummary> {
    data class Broadcast(val video: VideoSummary, val date: Instant?, val group: Int)

    return streams.map { video ->
        val date = video.displayDate?.broadcastInstant()
        val group = when {
            video.isLiveNow -> 0
            video.isScheduled || date?.isAfter(now) == true -> 1
            else -> 2
        }
        Broadcast(video, date, group)
    }.sortedWith(compareBy<Broadcast> { it.group }
        .thenBy { it.date == null }
        .thenBy { if (it.group == 1) it.date else null }
        .thenByDescending { it.date }
        .thenBy { it.video.contentCode })
        .map { it.video }
}

internal fun List<VideoSummary>.directory(live: Boolean): List<VideoSummary> {
    // Room stores one summary per code even when both feeds include the same archive.
    val items = filter { it.isLiveArchive || (it.type == ContentType.LIVE || it.isLiveNow || it.isScheduled) == live }
    return if (live) sortLiveStreams(items) else items.sortedByDescending { it.displayDate }
}

internal data class HomeFeed(
    val following: List<ChannelSummary>,
    val recent: List<VideoSummary>,
    val streams: List<VideoSummary>,
    val discovery: List<VideoSummary>,
)

internal fun homeFeed(channels: List<ChannelSummary>, cached: List<VideoSummary>, portal: List<VideoSummary>): HomeFeed {
    val streams = portal.directory(live = true)
    val broadcasting = streams.filter { it.isLiveNow }.mapTo(hashSetOf()) { it.siteId }
    val following = channels.filter { it.isFollowing }.map {
        if (it.id in broadcasting) it.copy(isLiveNow = true) else it
    }.sortedByDescending { it.isLiveNow }
    val ids = following.mapTo(hashSetOf()) { it.id }
    val recent = cached.filter { it.siteId in ids }.sortedByDescending { it.displayDate }.take(6)
    val featured = recent.mapTo(hashSetOf()) { it.contentCode }
    return HomeFeed(following, recent, streams, portal.directory(live = false).filterNot { it.contentCode in featured })
}

class HomeViewModel(val repo: NicoChannelRepository, monitor: NetworkMonitor) : ScreenModel() {
    val connection = monitor.connectionState
    val videos = repo.portalVideos()
    val cachedVideos = repo.videos()
    val headlines = repo.headlines()
    val banners = repo.banners()
    val notifications = repo.notifications()
    val refreshing = MutableStateFlow(false)
    init {
        viewModelScope.launch {
            connection.map { it != ConnectionState.OFFLINE }.distinctUntilChanged().drop(1)
                .filter { it }.collect { refresh(force = false) }
        }
    }

    val refreshingNotifications = MutableStateFlow(false)

    fun refreshNotifications(force: Boolean = false) = runAction {
        refreshingNotifications.value = true
        try { repo.refreshNotifications(force) } finally { refreshingNotifications.value = false }
    }

    fun refresh(force: Boolean = true) {
        if (!refreshing.compareAndSet(false, true)) return
        runAction {
            try { repo.refreshPortal(force) } finally { refreshing.value = false }
        }
    }
}

enum class ChannelFilter { ALL, FOLLOWING, LIVE }

class ChannelsViewModel(val repo: NicoChannelRepository) : ScreenModel() {
    val filter = MutableStateFlow(ChannelFilter.ALL)
    val hashtag = MutableStateFlow<String?>(null)
    val all = repo.channels()
    val channels = combine(all, filter, hashtag) { list, mode, tag ->
        list.filter {
            (tag == null || tag in it.hashtags) && when (mode) {
                ChannelFilter.ALL -> true
                ChannelFilter.FOLLOWING -> it.isFollowing
                ChannelFilter.LIVE -> it.isLiveNow
            }
        }
    }
    // Repository mutations write through to Room before the upload is attempted.
    fun follow(item: ChannelSummary) = runAction { repo.setFollowing(item.id, !item.isFollowing) }
    fun like(item: VideoSummary) = runAction { repo.setLiked(item.contentCode, !item.isLiked) }
    fun bookmark(item: ArticleSummary) = runAction { repo.setBookmarked(item.articleCode, !item.isBookmarked) }
}

enum class SearchFilter { ALL, VIDEOS, LIVES, ARTICLES, CHANNELS }

val emptyResults = SearchResults(emptyList(), emptyList(), emptyList())

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModel(repo: NicoChannelRepository, monitor: NetworkMonitor) : ScreenModel() {
    val query = MutableStateFlow("")
    val filter = MutableStateFlow(SearchFilter.ALL)
    val retry = MutableStateFlow(0)
    private val matches = combine(query, monitor.connectionState, retry) { q, network, attempt ->
        Triple(q.trim(), network, attempt)
    }.flatMapLatest { (q, network) ->
        failed.value = false
        if (q.isEmpty()) return@flatMapLatest flowOf(emptyResults)
        val remote = flow {
            emit(emptyResults)
            if (network != ConnectionState.OFFLINE) {
                delay(300)
                emit(repo.search(q))
            }
        }.catch { failed.value = true }
        combine(repo.channels(), repo.videos(), repo.articles(), remote) { channels, videos, articles, result ->
            fun String.matchesQuery() = contains(q, ignoreCase = true)
            val channelIds = result.channels.map { it.id }.toSet()
            val videoIds = result.videos.map { it.contentCode }.toSet()
            val articleIds = result.articles.map { it.articleCode }.toSet()
            SearchResults(
                (channels.filter { it.id in channelIds || it.name.matchesQuery() || it.hashtags.any { tag -> tag.matchesQuery() } } + result.channels).distinctBy { it.id },
                (videos.filter { it.contentCode in videoIds || it.title.matchesQuery() } + result.videos).distinctBy { it.contentCode },
                (articles.filter { it.articleCode in articleIds || it.title.matchesQuery() } + result.articles).distinctBy { it.articleCode },
            )
        }
    }
    val results = combine(matches, filter) { data, mode ->
        when (mode) {
            SearchFilter.ALL -> data
            SearchFilter.CHANNELS -> emptyResults.copy(channels = data.channels)
            SearchFilter.ARTICLES -> emptyResults.copy(articles = data.articles)
            SearchFilter.VIDEOS -> emptyResults.copy(videos = data.videos.directory(live = false))
            SearchFilter.LIVES -> emptyResults.copy(videos = data.videos.directory(live = true))
        }
    }
}

class SettingsViewModel(private val store: SettingsRepository, val session: AuthSessionManager,
    val telemetry: NetworkTelemetry, val repo: NicoChannelRepository) : ScreenModel() {
    val settings = store.settings
    fun update(change: (AppSettings) -> AppSettings) = runAction { store.update(change) }
    fun logout() = runAction { session.signOut() }
}

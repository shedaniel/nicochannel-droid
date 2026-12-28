package me.shedaniel.nicochannel.feature.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import me.shedaniel.nicochannel.core.data.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.*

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

class HomeViewModel(val repo: NicoChannelRepository, monitor: NetworkMonitor) : ScreenModel() {
    val connection = monitor.connectionState
    val videos = repo.videos()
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

    fun refreshNotifications(force: Boolean = false) = runAction { repo.refreshNotifications(force) }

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
            SearchFilter.VIDEOS -> emptyResults.copy(videos = data.videos.filter { it.type != ContentType.LIVE })
            SearchFilter.LIVES -> emptyResults.copy(videos = data.videos.filter { it.type == ContentType.LIVE })
        }
    }
}

class SettingsViewModel(private val store: SettingsRepository, val session: AuthSessionManager,
    val telemetry: NetworkTelemetry, val repo: NicoChannelRepository) : ScreenModel() {
    val settings = store.settings
    fun update(change: (AppSettings) -> AppSettings) = runAction { store.update(change) }
    fun logout() = runAction { session.signOut() }
}

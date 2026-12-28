package me.shedaniel.nicochannel.feature.player

import me.shedaniel.nicochannel.R
import android.app.Application
import android.content.*
import android.os.IBinder
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import me.shedaniel.nicochannel.NicoChannelApplication
import me.shedaniel.nicochannel.core.data.NicoChannelRepository
import me.shedaniel.nicochannel.core.data.LocalFirstNicoChannelRepository
import me.shedaniel.nicochannel.core.model.VideoDetail
import me.shedaniel.nicochannel.core.model.VideoSummary

class PlayerViewModel(application: Application) : AndroidViewModel(application), ServiceConnection {
    private val app = application as NicoChannelApplication
    private val container = app.container
    private val connection = MutableStateFlow<PlayerController?>(null)
    val controller = connection.asStateFlow()
    val offlinePlayback = MutableStateFlow(false)
    val detail = MutableStateFlow<VideoDetail?>(null)
    val comments = MutableStateFlow<List<DanmakuComment>>(emptyList())
    val message = MutableStateFlow<String?>(null)
    private var request: PlayerLaunchRequest? = null
    private var observing: Job? = null
    private var visible = false
    private val bound = app.bindService(
        Intent(app, NicoPlaybackService::class.java).setAction(NicoPlaybackService.LOCAL),
        this, Context.BIND_AUTO_CREATE,
    )

    init {
        if (!bound) message.value = app.getString(R.string.player_service_error)
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        connection.value = (service as NicoPlaybackService.LocalBinder).playback.also { playback ->
            playback.setVisible(visible)
            request?.let(playback::open)
        }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        connection.value = null
    }

    fun visible(value: Boolean) {
        visible = value
        controller.value?.setVisible(value)
    }

    fun detachUi() {
        observing?.cancel()
        observing = null
        request = null
        visible(false)
    }

    fun open(next: PlayerLaunchRequest, force: Boolean = false) {
        controller.value?.open(next)
        if (request == next && !force) return
        request = next
        observing?.cancel()
        comments.value = emptyList()
        detail.value = null
        val code = next.contentCode
        observing = viewModelScope.launch {
            val offline = container.downloads?.completed(code)
            offlinePlayback.value = offline != null
            container.repository?.let { repo ->
                launch {
                    combine(controller, detail, repo.channels()) { ctrl, video, channels ->
                        val summary = video?.summary ?: return@combine null
                        val name = summary.siteName?.takeIf { it.isNotBlank() }
                            ?: channels.firstOrNull { it.id == summary.siteId }?.name
                        ctrl to summary.copy(siteName = name)
                    }.filterNotNull().distinctUntilChanged().collect { (ctrl, summary) ->
                        ctrl?.updateMetadata(summary)
                    }
                }
                if (offline != null) {
                    launch {
                        repo.video(code).collect { video ->
                            detail.value = video?.copy(allowComments = false, summary = video.summary.copy(
                                commentCount = offline.danmakuCount.toLong(), siteName = offline.siteName))
                        }
                    }
                    return@let
                }
                if (repo is LocalFirstNicoChannelRepository) launch {
                    val site = detail.filterNotNull().first().summary.siteId
                    if (repo.channels().first().none { it.id == site }) {
                        try {
                            repo.refreshChannelInfo(site)
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            // The cached video title and channel monogram remain available offline.
                        }
                    }
                }
                observeVideoDetail(repo, code, force, detail) {
                    message.value = app.getString(R.string.player_detail_error)
                }
            }
            val playback = container.playback ?: return@launch
            controller.filterNotNull().collectLatest { ctrl ->
                ctrl.state.map {
                    val state = it.player
                    val ready = state.isLive || state.durationMs != null || state.isPlaying
                    // Change windows on seeks and minute boundaries, with overlap for moving comments.
                    val minute = if (state.isLive) 0L else state.positionMs / 60_000
                    Triple(it.confirmation || !ready || state.contentCode != code, state.isLive, minute)
                }.distinctUntilChanged()
                    .collectLatest { (blocked, live, minute) ->
                        if (blocked) return@collectLatest
                        val position = ctrl.player.currentPosition
                        val from = if (live) (position - 60_000).coerceAtLeast(0) else
                            (minute * 60_000 - 15_000).coerceAtLeast(0)
                        val to = if (live) position + 5_000 else minute * 60_000 + 90_000
                        val history = when {
                            offline == null -> playback.comments(code, from, to, if (live) ({ ctrl.player.currentPosition }) else null)
                            offline.saveComments -> (container.repository as LocalFirstNicoChannelRepository).videoComments(code, from, to)
                            else -> flowOf(emptyList())
                        }
                        history.catch { message.value = app.getString(R.string.player_load_error) }
                            .collect { comments.value = it }
                    }
            }
        }
    }

    suspend fun videoPageUrl(summary: VideoSummary): String =
        requireNotNull(container.playback).videoPageUrl(summary.siteId, summary.contentCode)

    fun send(body: String) {
        val code = request?.contentCode ?: return
        val playback = container.playback ?: return
        val position = controller.value?.player?.currentPosition ?: return
        val comment = DanmakuComment(UUID.randomUUID().toString(), position, body.trim(),
            System.currentTimeMillis(), position = DanmakuPosition.SCROLL, colorHex = "#FFFFFF",
            isSelf = true, isPending = true)
        viewModelScope.launch {
            try {
                playback.postComment(code, comment)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message.value = app.getString(R.string.player_send_error)
            }
        }
    }

    override fun onCleared() {
        detachUi()
        if (bound) app.unbindService(this)
    }
}

internal fun CoroutineScope.observeVideoDetail(
    repository: NicoChannelRepository, code: String, force: Boolean,
    detail: MutableStateFlow<VideoDetail?>, onFailure: () -> Unit,
) {
    launch {
        combine(repository.video(code), repository.channels()) { video, channels ->
            val summary = video?.summary ?: return@combine null
            val name = summary.siteName?.takeIf { it.isNotBlank() } ?: channels.find { it.id == summary.siteId }?.name
            video.copy(summary = summary.copy(siteName = name))
        }.collect { detail.value = it }
    }
    launch {
        try {
            repository.refreshVideo(code, force)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            onFailure()
        }
    }
}

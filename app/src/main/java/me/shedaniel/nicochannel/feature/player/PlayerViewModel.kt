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
import me.shedaniel.nicochannel.core.model.VideoDetail

class PlayerViewModel(application: Application) : AndroidViewModel(application), ServiceConnection {
    private val app = application as NicoChannelApplication
    private val container = app.container
    private val connection = MutableStateFlow<PlayerController?>(null)
    val controller = connection.asStateFlow()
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
            container.repository?.let { repo ->
                observeVideoDetail(repo, code, force, detail) {
                    message.value = app.getString(R.string.player_detail_error)
                }
            }
            val playback = container.playback ?: return@launch
            controller.filterNotNull().collectLatest { ctrl ->
                ctrl.state.map {
                    val state = it.player
                    val ready = state.isLive || state.durationMs != null || state.isPlaying
                    (it.confirmation || !ready || state.contentCode != code) to state.isLive
                }.distinctUntilChanged()
                    .collectLatest { (blocked, live) ->
                        if (blocked) return@collectLatest
                        val position = ctrl.player.currentPosition
                        val from = if (live) (position - 60_000).coerceAtLeast(0) else 0
                        val to = if (live) position + 5_000 else ctrl.state.value.player.durationMs ?: 86_400_000L
                        playback.comments(code, from, to, if (live) ({ ctrl.player.currentPosition }) else null)
                            .catch { message.value = app.getString(R.string.player_load_error) }
                            .collect { comments.value = it }
                    }
            }
        }
    }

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
    launch { repository.video(code).collect { detail.value = it } }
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

package me.shedaniel.nicochannel.feature.player

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import me.shedaniel.nicochannel.core.data.LocalFirstNicoChannelRepository
import me.shedaniel.nicochannel.core.model.PlaybackStream
import me.shedaniel.nicochannel.core.network.DefaultNicoChannelApiClient
import me.shedaniel.nicochannel.core.network.AuthSessionManager

class DefaultPlaybackRepository(
    context: Context,
    private val api: DefaultNicoChannelApiClient,
    private val repository: LocalFirstNicoChannelRepository,
    private val session: AuthSessionManager,
) : PlaybackRepository {
    private val progress = context.applicationContext.getSharedPreferences("playback", Context.MODE_PRIVATE)

    @Volatile private var playbackAccount = -1L

    override suspend fun stream(contentCode: String): PlaybackStream {
        val account = repository.accountGeneration
        val stream = api.playbackStream(contentCode)
        check(account == repository.accountGeneration)
        playbackAccount = account
        return stream
    }

    override suspend fun videoPageUrl(siteId: Long, code: String) = api.videoPageUrl(siteId, code)

    override fun comments(
        contentCode: String, fromMs: Long, toMs: Long, livePosition: (() -> Long)?,
    ) = observeComments(repository, contentCode, fromMs, toMs, livePosition) {
        api.liveDanmaku.comments(contentCode)
    }

    override suspend fun postComment(contentCode: String, comment: DanmakuComment) =
        repository.postVideoComment(contentCode, comment)

    fun resumePosition(contentCode: String): Long? =
        progress.getLong(contentCode, -1).takeIf { it >= 0 }

    fun saveLocalProgress(contentCode: String, positionMs: Long) {
        progress.edit().putLong(contentCode, positionMs).apply()
    }

    override suspend fun saveProgress(contentCode: String, positionMs: Long) {
        if (playbackAccount != repository.accountGeneration) return
        saveLocalProgress(contentCode, positionMs)
        if (session.isSignedIn.value) repository.saveWatchProgress(contentCode, positionMs)
    }
}

internal fun observeComments(
    repository: LocalFirstNicoChannelRepository, code: String, from: Long, to: Long,
    livePosition: (() -> Long)?, socket: () -> Flow<DanmakuComment>,
): Flow<List<DanmakuComment>> = channelFlow {
    val window = MutableStateFlow(from..to)
    launch {
        window.collectLatest { range ->
            repository.videoComments(code, range.first, range.last).collect { send(it) }
        }
    }
    if (livePosition != null) launch {
        // Keep a single socket across window changes. HTTP fills gaps during reconnects.
        socket().catch { /* History remains available if the server refuses streaming. */ }
            .collect { repository.receiveComment(code, it) }
    }
    do {
        val range = window.value
        try {
            repository.refreshVideoComments(code, range.first, range.last, force = livePosition != null)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Keep cached and pending comments visible while history is unavailable.
        }
        if (livePosition == null) break
        delay(5000)
        val now = livePosition()
        window.value = (now - 60_000).coerceAtLeast(0)..(now + 5_000)
    } while (isActive)
}.distinctUntilChanged()

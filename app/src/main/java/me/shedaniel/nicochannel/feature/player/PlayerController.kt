package me.shedaniel.nicochannel.feature.player

import me.shedaniel.nicochannel.R
import android.content.Context
import androidx.media3.common.*
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.offline.DownloadRequest
import me.shedaniel.nicochannel.core.data.DownloadStatus
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.shedaniel.nicochannel.AppContainer
import me.shedaniel.nicochannel.core.data.OfflineDownload
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.MemberLockedException

internal fun playbackMetadata(title: String, siteName: String?, thumbnailUrl: String?,
    audioOnly: Boolean, cacheOnly: Boolean = false, artwork: ByteArray? = null) =
    MediaMetadata.Builder()
        .setTitle(title).setDisplayTitle(title)
        .setArtist(siteName).setSubtitle(siteName)
        .setArtworkUri(thumbnailUrl?.takeIf { !cacheOnly && it.isNotBlank() }?.let(android.net.Uri::parse))
        .apply { if (cacheOnly && artwork != null) setArtworkData(artwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER) }
        .setMediaType(if (audioOnly) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_VIDEO)
        .build()

enum class PlaybackBlockReason { MEMBER_LOCKED }

internal fun PlaybackUi.failed(cause: Exception, message: String) = copy(
    player = player.copy(isBuffering = false, isPlaying = false),
    lockedVideo = (cause as? MemberLockedException)?.summary,
    error = if (cause is MemberLockedException) null else message,
)

data class PlaybackUi(
    val lockedVideo: VideoSummary? = null,
    val player: PlayerState = PlayerState(),
    val confirmation: Boolean = false,
    val error: String? = null,
    val speed: Float = 1f,
    val quality: VideoQuality = VideoQuality.AUTO,
    val audioOnly: Boolean = false,
) {
    val blockReason get() = lockedVideo?.let { PlaybackBlockReason.MEMBER_LOCKED }
}

/** Lives with the service so notification actions and background playback share the same clock. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerController(private val context: Context, private val container: AppContainer) : Player.Listener {
    val player = ExoPlayer.Builder(context).build().apply {
        setAudioAttributes(AudioAttributes.DEFAULT, true)
        setHandleAudioBecomingNoisy(true)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val writeLock = Mutex()
    private val ui = MutableStateFlow(PlaybackUi())
    val state = ui.asStateFlow()
    private var settings = AppSettings()
    private var network = ConnectionState.OFFLINE
    private var request: PlayerLaunchRequest? = null
    private var sessionJob: Job? = null
    private var load: Job? = null
    private var previewSource: (() -> HlsMediaSource)? = null
    private var visible = true
    private var summary: VideoSummary? = null
    private var offline: OfflineDownload? = null
    private var offlineArtwork: ByteArray? = null
    private var allowedOnce = false
    private var resumeAfterGuard = true
    private var guardedPosition: Long? = null
    private var lastSave: Pair<String, Long>? = null

    init {
        player.addListener(this)
        scope.launch {
            while (true) {
                delay(250)
                if (player.isPlaying || player.isLoading) snapshot()
            }
        }
        scope.launch {
            while (true) {
                delay(5000)
                if (player.isPlaying) save()
            }
        }
    }

    fun open(next: PlayerLaunchRequest) {
        if (request == next && ui.value.error == null && ui.value.blockReason == null) return
        val continueAt = player.currentPosition.takeIf {
            request?.contentCode == next.contentCode && player.mediaItemCount > 0 && !player.isCurrentMediaItemLive
        }
        sessionJob?.cancel()
        load?.cancel()
        save()
        player.stop()
        player.clearMediaItems()
        previewSource = null
        if (request?.contentCode != next.contentCode) summary = null
        offline = null
        offlineArtwork = null
        request = next
        allowedOnce = false
        guardedPosition = continueAt
        resumeAfterGuard = true
        ui.value = PlaybackUi(player = PlayerState(contentCode = next.contentCode, isBuffering = true))
        sessionJob = scope.launch {
            val store = container.downloads
            offline = store?.completed(next.contentCode)
            offlineArtwork = offline?.let { store?.thumbnails?.artwork(it.contentCode, it.thumbnailUrl) }
            var first = true
            combine(container.settings?.settings ?: flowOf(AppSettings()),
                container.networkMonitor?.connectionState ?: flowOf(ConnectionState.CELLULAR)) { s, n -> s to n }
                .collect { (s, n) ->
                    if (first || settings.defaultPlaybackSpeed != s.defaultPlaybackSpeed)
                        speed(s.defaultPlaybackSpeed)
                    if (first || settings.danmakuEnabled != s.danmakuEnabled ||
                        settings.danmakuOpacity != s.danmakuOpacity || settings.danmakuSpeed != s.danmakuSpeed ||
                        settings.danmakuFontScale != s.danmakuFontScale) {
                        ui.update { it.copy(player = it.player.copy(danmaku = DanmakuSettings(
                            s.danmakuEnabled, s.danmakuOpacity, s.danmakuSpeed, s.danmakuFontScale))) }
                    }
                    first = false
                    settings = s
                    network = n
                    applyPolicy()
                }
        }
    }

    fun confirmRoaming() {
        allowedOnce = true
        applyPolicy()
    }

    private fun applyPolicy() {
        if (ui.value.blockReason != null) return
        val next = request ?: return
        if (offline == null && QualityCapPolicy.requiresConfirmation(network, settings, allowedOnce)) {
            if (!ui.value.confirmation) {
                resumeAfterGuard = player.mediaItemCount == 0 || player.playWhenReady
                guardedPosition = player.currentPosition.takeIf {
                    player.mediaItemCount > 0 && !player.isCurrentMediaItemLive
                }
                save()
                load?.cancel()
                player.stop()
                player.clearMediaItems()
                ui.update { it.copy(confirmation = true) }
            }
            return
        }
        val guarded = ui.value.confirmation
        ui.update { it.copy(confirmation = false) }
        quality(ui.value.quality, ui.value.audioOnly)
        if (!visible && !settings.backgroundAudioEnabled) player.pause()
        if (player.mediaItemCount > 0 || load?.isActive == true) return
        load = scope.launch {
            try {
                val repo = requireNotNull(container.playback)
                val createSource = playbackSource(next.contentCode, offline, {
                    val store = requireNotNull(container.downloads)
                    store.localRequest(next.contentCode) to store.media.localSource()
                }, repo::stream)
                ensureActive()
                previewSource = createSource
                val source = createSource()
                val start = guardedPosition ?: next.startPositionMs ?: (repo as? DefaultPlaybackRepository)?.resumePosition(next.contentCode)
                if (start != null && start > 0) player.setMediaSource(source, start)
                else player.setMediaSource(source)
                publishMetadata()
                player.prepare()
                player.playWhenReady = (visible || settings.backgroundAudioEnabled) &&
                    (!guarded || resumeAfterGuard)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                ensureActive()
                failed(e)
            }
        }
    }

    fun quality(value: VideoQuality, audioOnly: Boolean) {
        val audio = audioOnly || offline?.quality == VideoQuality.AUDIO_ONLY
        val (width, height) = QualityCapPolicy.maxSize(network, settings, value)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(width, height).setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audio).build()
        ui.update { it.copy(quality = value, audioOnly = audio) }
        publishMetadata()
    }

    fun updateMetadata(video: VideoSummary) {
        if (video.contentCode != request?.contentCode) return
        summary = video
        publishMetadata()
    }

    private fun publishMetadata() {
        val item = player.currentMediaItem ?: return
        if (item.mediaId != request?.contentCode) return
        val metadata = playbackMetadata(
            summary?.title ?: offline?.title ?: return,
            summary?.siteName ?: offline?.siteName,
            summary?.thumbnailUrl,
            ui.value.audioOnly,
            cacheOnly = offline != null,
            artwork = offlineArtwork,
        )
        if (item.mediaMetadata != metadata) {
            // Keep the same HLS URI, stream keys and data source when details arrive late.
            player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon().setMediaMetadata(metadata).build())
        }
    }

    // A paused, low-resolution decoder leaves the active player and audio clock untouched.
    fun preview(position: Long): ExoPlayer? {
        if (network != ConnectionState.WIFI || ui.value.audioOnly || ui.value.confirmation) return null
        val source = previewSource?.invoke() ?: return null
        return ExoPlayer.Builder(context).build().apply {
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).setForceLowestBitrate(true).build()
            setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
            setMediaSource(source, position)
            prepare()
        }
    }

    fun speed(value: Float) {
        player.setPlaybackSpeed(value.coerceIn(.5f, 2f))
        ui.update { it.copy(speed = player.playbackParameters.speed) }
    }

    fun toggleDanmaku() {
        ui.update { it.copy(player = it.player.copy(danmaku = it.player.danmaku.run { copy(enabled = !enabled) })) }
    }

    fun togglePlay() {
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause()
        else {
            if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
            player.play()
        }
    }

    fun skip(delta: Long) {
        if (player.isCurrentMediaItemSeekable)
            player.seekTo((player.currentPosition + delta).coerceIn(0, player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE))
    }

    fun setVisible(value: Boolean) {
        visible = value
        if (!value) {
            save()
            if (!settings.backgroundAudioEnabled) player.pause()
        }
    }

    private fun save() {
        val code = player.currentMediaItem?.mediaId ?: return
        if (player.isCurrentMediaItemLive || player.isCurrentMediaItemDynamic) return
        val position = player.currentPosition
        if (player.playbackState == Player.STATE_IDLE || lastSave == (code to position)) return
        lastSave = code to position
        val local = offline != null
        writes.launch {
            writeLock.withLock {
                try {
                    withContext(Dispatchers.IO) {
                        val repo = container.playback
                        if (local) (repo as? DefaultPlaybackRepository)?.saveLocalProgress(code, position)
                        else repo?.saveProgress(code, position)
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { if (lastSave == (code to position)) lastSave = null }
                }
            }
        }
    }

    private fun snapshot() {
        ui.update { it.copy(player = it.player.copy(
            positionMs = player.currentPosition.coerceAtLeast(0),
            bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { d -> d > 0 },
            isPlaying = player.isPlaying,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            isLive = player.isCurrentMediaItemLive,
        )) }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (!visible && !settings.backgroundAudioEnabled && player.playWhenReady) player.pause()
        snapshot()
        if ((events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) && !player.playWhenReady) ||
            player.playbackState == Player.STATE_ENDED) save()
    }

    override fun onPlayerError(error: PlaybackException) = failed(error)
    private fun failed(error: Exception) {
        ui.update { it.failed(error, context.getString(R.string.player_playback_error)) }
    }

    fun release() {
        save()
        scope.cancel()
        player.removeListener(this)
        player.release()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun playbackSource(
    code: String, offline: OfflineDownload?,
    local: suspend () -> Pair<DownloadRequest, CacheDataSource.Factory>,
    online: suspend (String) -> PlaybackStream,
): () -> HlsMediaSource {
    if (offline?.status == DownloadStatus.COMPLETED) {
        val (request, cache) = local()
        val item = request.toMediaItem().buildUpon().setMediaId(code).build()
        return { HlsMediaSource.Factory(cache).createMediaSource(item) }
    }
    val stream = online(code)
    val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(stream.headers)
    val item = MediaItem.Builder().setMediaId(code).setUri(stream.hlsUrl)
        .setMimeType(MimeTypes.APPLICATION_M3U8).build()
    return { HlsMediaSource.Factory(http).createMediaSource(item) }
}

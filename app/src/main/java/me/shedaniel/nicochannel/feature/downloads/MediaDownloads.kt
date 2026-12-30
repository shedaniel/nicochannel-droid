@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package me.shedaniel.nicochannel.feature.downloads

import android.app.Service
import android.content.Context
import androidx.media3.common.*
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.*
import androidx.media3.datasource.cache.*
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.offline.*
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import me.shedaniel.nicochannel.NicoChannelApplication
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.data.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.NetworkTelemetry
import me.shedaniel.nicochannel.feature.player.QualityCapPolicy
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun VideoQuality.downloadTracks(): TrackSelectionParameters {
    val (width, height) = QualityCapPolicy.maxSize(ConnectionState.WIFI, AppSettings(), this)
    return TrackSelectionParameters.Builder()
        .setMaxVideoSize(width, height)
        .setForceHighestSupportedBitrate(true)
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, this == VideoQuality.AUDIO_ONLY)
        .build()
}

internal fun cacheOnly(cache: Cache) = CacheDataSource.Factory().setCache(cache)
    .setCacheWriteDataSinkFactory(null).setUpstreamDataSourceFactory(null)

internal fun downloadHttp(headers: Map<String, String>, telemetry: NetworkTelemetry) = DataSource.Factory {
    DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers)
        .setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(30_000).setReadTimeoutMs(30_000)
        .createDataSource().apply {
            addTransferListener(object : TransferListener {
                private var bytes = 0L
                override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) = Unit
                override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) { bytes = 0 }
                override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, count: Int) {
                    bytes += count
                }
                override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) {
                    telemetry.record(TelemetryCategory.DOWNLOADS, bytes)
                }
            })
        }
}

internal class MediaDownloads(private val context: Context, private val telemetry: NetworkTelemetry) {
    private val provider = StandaloneDatabaseProvider(context)
    private val cache = SimpleCache(File(context.filesDir, "offline_media"), NoOpCacheEvictor(), provider)
    private val executor = Executors.newFixedThreadPool(4)
    private val index = DefaultDownloadIndex(provider)
    val manager = DownloadManager(context, index) { request ->
        // Each Domand session has its own cookie, including after a service restart.
        val headers = request.data.decodeToString().decode<Map<String, String>>()
        val source = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(downloadHttp(headers, telemetry))
        DefaultDownloaderFactory(source, executor).createDownloader(request)
    }.apply { maxParallelDownloads = 1 }

    fun localSource() = cacheOnly(cache)
    val storedBytes get() = cache.cacheSpace

    fun indexed(code: String): Download? = index.getDownload(code)

    suspend fun request(stream: PlaybackStream, quality: VideoQuality): DownloadRequest = withContext(Dispatchers.Main.immediate) {
        val item = MediaItem.Builder().setMediaId(stream.contentCode).setUri(stream.hlsUrl)
            .setMimeType(MimeTypes.APPLICATION_M3U8).build()
        val helper = DownloadHelper.forMediaItem(item, quality.downloadTracks(),
            DefaultRenderersFactory(context), downloadHttp(stream.headers, telemetry))
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                helper.prepare(object : DownloadHelper.Callback {
                    override fun onPrepared(helper: DownloadHelper) = continuation.resume(Unit)
                    override fun onPrepareError(helper: DownloadHelper, error: IOException) =
                        continuation.resumeWithException(error)
                })
            }
            val request = helper.getDownloadRequest(stream.contentCode, stream.headers.json().encodeToByteArray())
            // Empty keys mean every rendition. Never silently download the entire master for audio-only.
            if (quality == VideoQuality.AUDIO_ONLY) {
                val master = (helper.manifest as HlsManifest).multivariantPlaylist
                request.requireAudioOnly(master)
            }
            request
        } finally {
            helper.release()
        }
    }
}

// Media3 may select the lowest muxed video variant to carry embedded audio.
internal fun DownloadRequest.requireAudioOnly(master: HlsMultivariantPlaylist) {
    if (streamKeys.isEmpty() || streamKeys.any { key ->
        key.groupIndex == HlsMultivariantPlaylist.GROUP_INDEX_VARIANT &&
            master.variants[key.streamIndex].format.let { it.height > 0 || MimeTypes.getVideoMediaMimeType(it.codecs) != null }
    }) throw AudioOnlyUnsupportedException()
}

private const val CHANNEL = "offline_media"

class NicoDownloadService : DownloadService(202, 1000, CHANNEL, R.string.downloads, 0) {
    private val notifications by lazy { DownloadNotificationHelper(this, CHANNEL) }
    private val repository get() = requireNotNull((application as NicoChannelApplication).container.downloads)
    override fun getDownloadManager() = repository.media.manager

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopTimedOutDownloads(startId, repository::onServiceTimeout)
    }

    override fun getScheduler() = null

    override fun getForegroundNotification(downloads: List<Download>, notMetRequirements: Int) =
        notifications.buildProgressNotification(this, R.drawable.ic_download, null,
            getString(R.string.download_active), downloads, notMetRequirements)
}

internal fun Service.stopTimedOutDownloads(startId: Int, pause: () -> Unit) {
    try {
        pause()
    } finally {
        stopForeground(Service.STOP_FOREGROUND_DETACH)
        stopSelf(startId)
    }
}

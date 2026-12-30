@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package me.shedaniel.nicochannel.feature.downloads

import android.content.Context
import androidx.media3.exoplayer.offline.*
import androidx.media3.exoplayer.scheduler.Requirements
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.data.*
import me.shedaniel.nicochannel.core.data.DownloadStatus.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.*

// Snapshot preparation and connectivity callbacks can finish after the app backgrounds.
internal inline fun dispatchDownload(startService: () -> Unit, updateManager: () -> Unit) {
    try {
        startService()
    } catch (error: IllegalStateException) {
        if (android.os.Build.VERSION.SDK_INT < 31) throw error
        // Includes ForegroundServiceStartNotAllowedException on Android 12+.
        updateManager()
    }
}

internal data class DownloadPolicy(val requirements: Int, val allowed: Boolean)

internal fun downloadPolicy(settings: AppSettings, connection: ConnectionState, saver: Boolean) =
    DownloadPolicy(if (settings.downloadOnWifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK,
        when (connection) {
            ConnectionState.OFFLINE -> false
            ConnectionState.WIFI -> true
            ConnectionState.CELLULAR -> !settings.downloadOnWifiOnly && !saver
            ConnectionState.ROAMING -> !settings.downloadOnWifiOnly && settings.downloadAllowRoaming && !saver
        })

internal suspend fun captureComments(
    row: OfflineDownload, repository: LocalFirstNicoChannelRepository, onPage: suspend () -> Unit,
): Boolean {
    if (!row.saveComments) return true
    val code = row.contentCode
    val account = repository.accountGeneration
    val detail = requireNotNull(repository.video(code).first())
    val end = maxOf(detail.summary.durationSeconds, row.durationSeconds) * 1000
    var complete = true
    for (start in 0L..end step 300_000L) {
        if (start > 0) delay(150)
        val last = minOf(start + 299_999, end)
        var retries = 0
        while (true) {
            check(account == repository.accountGeneration)
            try {
                if (!repository.refreshVideoComments(code, start, last, force = true)) return false
                onPage()
                break
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (error is ApiException && error.status == 429 && retries < 2) {
                    delay(1000L shl retries++)
                    continue
                }
                android.util.Log.w("OfflineDownload", "Comment page $start..$last failed for $code", error)
                complete = false
                // A persistent rate limit applies to subsequent pages too.
                if (error is ApiException && error.status == 429) return false
                break
            }
        }
    }
    return complete
}

internal suspend fun captureSnapshot(
    row: OfflineDownload, repository: LocalFirstNicoChannelRepository, api: NicoChannelApiClient,
    onIncomplete: () -> Unit = {}, onPage: suspend () -> Unit,
): PlaybackStream {
    val code = row.contentCode
    repository.refreshVideo(code, force = true)
    val account = repository.accountGeneration
    val stream = api.playbackStream(code) {
        if (!captureComments(row, repository, onPage)) onIncomplete()
        check(account == repository.accountGeneration)
    }
    check(account == repository.accountGeneration)
    return stream
}

class OfflineDownloadRepository(
    private val context: Context, db: NicoChannelDatabase,
    private val repository: LocalFirstNicoChannelRepository, private val api: NicoChannelApiClient,
    private val settings: SettingsRepository, network: NetworkMonitor, telemetry: NetworkTelemetry,
    appScope: CoroutineScope, private val httpClient: okhttp3.OkHttpClient,
) {
    private val scope = CoroutineScope(appScope.coroutineContext + Dispatchers.Main.immediate)
    internal val thumbnails = OfflineThumbnails(context)
    private val dao = db.downloads()
    val downloads = dao.observe()
    internal val media = MediaDownloads(context, telemetry)
    private val removals = MutableStateFlow(0)
    val storageBytes = combine(downloads, removals) { _, _ -> media.storedBytes }
        .distinctUntilChanged().flowOn(Dispatchers.IO)
    private val manager get() = media.manager
    private val service = NicoDownloadService::class.java
    private val refreshing = MutableStateFlow<Set<String>>(emptySet())
    val refreshingComments = refreshing.asStateFlow()
    private val preparing = mutableMapOf<String, Job>()
    // Keep FIFO snapshot work separate so pause/delete can still cancel a waiting or active job.
    private val preparationLock = Mutex()
    private val lock = Mutex()
    private var allowed = false
    private val timedOut = MutableStateFlow(false)

    internal fun onServiceTimeout() {
        timedOut.value = true
        manager.pauseDownloads()
    }

    internal fun onAppForeground() {
        timedOut.value = false
    }

    init {
        scope.launch {
            val unmet = MutableStateFlow(manager.notMetRequirements)
            manager.addListener(object : DownloadManager.Listener {
                override fun onRequirementsStateChanged(manager: DownloadManager, requirements: Requirements,
                    notMetRequirements: Int) {
                    unmet.value = notMetRequirements
                }

                override fun onDownloadRemoved(manager: DownloadManager, download: Download) {
                    removals.value++
                }

                override fun onDownloadChanged(manager: DownloadManager, download: Download, finalException: Exception?) {
                    scope.launch { record(download, finalException) }
                }
            })
            combine(settings.settings, network.connectionState, network.isDataSaverActive) { s, n, saver ->
                downloadPolicy(s, n, saver)
            }.distinctUntilChanged().onEach { policy ->
                manager.requirements = Requirements(policy.requirements)
                unmet.value = manager.notMetRequirements
            }.combine(unmet) { policy, missing ->
                // Apply Media3's metering and connectivity checks to the snapshot phase too.
                policy.allowed && missing == 0 && manager.notMetRequirements == 0
            }.combine(timedOut) { permitted, expired ->
                permitted && !expired
            }.distinctUntilChanged().collect { canRun ->
                lock.withLock {
                    allowed = canRun
                    if (!allowed) {
                        manager.pauseDownloads()
                        refreshing.value.forEach { preparing[it]?.cancel() }
                    }
                    downloads.first().asReversed().filter { it.status != COMPLETED && it.status != FAILED }.forEach { row ->
                        reconcile(row)
                    }
                    // Reconciliation suspends for database work and can outlive a service timeout.
                    if (allowed && !timedOut.value) manager.resumeDownloads()
                }
            }
        }
        scope.launch {
            // Media3 reports state transitions, but byte counters change in place.
            downloads.map { rows -> rows.any { it.status == DOWNLOADING } }.distinctUntilChanged()
                .collectLatest { active ->
                    while (active) {
                        delay(1000)
                        manager.currentDownloads.filter { it.state == Download.STATE_DOWNLOADING }.forEach { record(it) }
                    }
                }
        }
    }

    suspend fun completed(code: String) = dao.get(code)?.takeIf { it.status == COMPLETED }

    internal suspend fun localRequest(code: String) = withContext(Dispatchers.IO) {
        requireNotNull(media.indexed(code)).request
    }

    fun enqueue(video: VideoSummary) = scope.launch {
        lock.withLock {
            val row = OfflineDownload.queued(video, settings.settings.first())
            if (dao.get(row.contentCode) == null) {
                dao.insert(row)
                reconcile(row)
            }
        }
    }

    fun pause(code: String, paused: Boolean) = scope.launch {
        lock.withLock {
            val row = dao.get(code) ?: return@withLock
            if (row.status != COMPLETED && row.status != FAILED) reconcile(row.copy(manualPause = paused))
        }
    }

    fun retry(code: String) = scope.launch {
        lock.withLock {
            val row = dao.get(code)?.takeIf { it.status == FAILED } ?: return@withLock
            // A retry can receive a fresh signed URL. Retire resources keyed by the previous URL first.
            if (row.mediaUri != null) removeMedia(code)
            reconcile(row.copy(status = QUEUED, mediaUri = null, errorMessage = null, manualPause = false,
                bytesDownloaded = 0, progressPercent = 0f, totalBytes = -1))
        }
    }

    fun refreshComments(code: String) = scope.launch {
        lock.withLock {
            val row = dao.get(code)?.takeIf { it.status == COMPLETED && it.saveComments } ?: return@withLock
            if (preparing[code]?.isActive == true) return@withLock
            if (!allowed || timedOut.value) {
                dao.update(row.copy(errorMessage = context.getString(R.string.download_comments_unavailable)))
                return@withLock
            }
            refreshing.value += code
            preparing[code] = scope.launch {
                try {
                    val complete = preparationLock.withLock {
                        withContext(DownloadTraffic) {
                            repository.refreshVideo(code, force = true)
                            captureComments(row, repository) { dao.recount(code) }
                        }
                    }
                    dao.update(row.copy(errorMessage = if (complete) null else
                        context.getString(R.string.download_comments_failed)))
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    dao.update(row.copy(errorMessage = describeDownloadError(context, error)))
                } finally {
                    refreshing.value -= code
                    preparing.remove(code, currentCoroutineContext().job)
                }
            }
        }
    }

    fun delete(code: String) = scope.launch { lock.withLock { remove(code) } }

    suspend fun deleteAll() = withContext(Dispatchers.Main.immediate) {
        lock.withLock {
            downloads.first().forEach { remove(it.contentCode) }
            thumbnails.clear()
        }
        Unit
    }

    private suspend fun remove(code: String) {
        preparing.remove(code)?.cancelAndJoin()
        dao.delete(code)
        thumbnails.remove(code)
        removeMedia(code)
    }

    private fun removeMedia(code: String) = dispatchDownload(
        { DownloadService.sendRemoveDownload(context, service, code, true) },
        { manager.removeDownload(code) },
    )

    private suspend fun reconcile(row: OfflineDownload) {
        val code = row.contentCode
        val indexed = if (row.mediaUri == null) null else withContext(Dispatchers.IO) { media.indexed(code) }
        if (indexed?.state == Download.STATE_COMPLETED || indexed?.state == Download.STATE_FAILED) {
            dao.persist(context, row, indexed, allowed)
            return
        }
        if (!allowed || row.manualPause) {
            preparing.remove(code)?.cancel()
            dao.update(row.copy(status = PAUSED))
            if (row.mediaUri != null) manager.setStopReason(code, 1)
            return
        }
        dao.update(row.copy(status = QUEUED))
        if (indexed != null) {
            dispatchDownload(
                { DownloadService.sendSetStopReason(context, service, code, Download.STOP_REASON_NONE, true) },
                { manager.setStopReason(code, Download.STOP_REASON_NONE) },
            )
        } else if (preparing[code]?.isActive != true) {
            preparing[code] = scope.launch {
                preparationLock.withLock { prepare(row) }
            }
        }
    }

    private suspend fun prepare(row: OfflineDownload) {
        val code = row.contentCode
        try {
            thumbnails.save(code, row.thumbnailUrl, httpClient)
            var warning: String? = null
            val stream = withContext(DownloadTraffic) {
                captureSnapshot(row, repository, api, onIncomplete = {
                    warning = context.getString(R.string.download_comments_failed)
                }) { dao.recount(code) }
            }
            val request = media.request(stream, row.quality)
            lock.withLock {
                if (!dao.savePrepared(code, stream.hlsUrl, warning)) return
                dispatchDownload(
                    { DownloadService.sendAddDownload(context, service, request, true) },
                    { manager.addDownload(request) },
                )
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            lock.withLock {
                val message = describeDownloadError(context, error)
                dao.get(code)?.let { dao.update(it.copy(status = FAILED, errorMessage = message)) }
            }
        } finally {
            preparing.remove(code, currentCoroutineContext().job)
        }
    }

    private suspend fun record(download: Download, finalException: Exception? = null) = lock.withLock {
        val row = dao.get(download.request.id) ?: return@withLock
        if (row.mediaUri != download.request.uri.toString() || row.status == COMPLETED) return@withLock
        // Index reconciliation can observe failure before the listener supplies its cause.
        if (row.status == FAILED && (download.state != Download.STATE_FAILED || finalException == null)) return@withLock
        if ((!allowed || row.manualPause) && download.state in listOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING)) {
            manager.setStopReason(row.contentCode, 1)
        }
        dao.persist(context, row, download, allowed, finalException)
    }
}

internal suspend fun OfflineDownloadDao.savePrepared(code: String, uri: String, warning: String?): Boolean {
    val current = get(code) ?: return false
    update(current.copy(mediaUri = uri, errorMessage = warning))
    return true
}

internal suspend fun OfflineDownloadDao.persist(
    context: Context, row: OfflineDownload, download: Download, allowed: Boolean, finalException: Exception? = null,
) {
    val status = when (download.state) {
        Download.STATE_COMPLETED -> COMPLETED
        Download.STATE_FAILED -> FAILED
        Download.STATE_DOWNLOADING -> if (allowed && !row.manualPause) DOWNLOADING else PAUSED
        Download.STATE_QUEUED, Download.STATE_STOPPED -> if (allowed && !row.manualPause) QUEUED else PAUSED
        else -> return
    }
    val bytes = download.bytesDownloaded
    update(row.copy(status = status, bytesDownloaded = bytes,
        totalBytes = if (status == COMPLETED) bytes else download.contentLength,
        progressPercent = if (status == COMPLETED) 100f else download.percentDownloaded.coerceIn(0f, 100f),
        downloadedAtEpochMs = if (status == COMPLETED) System.currentTimeMillis() else null,
        errorMessage = if (status == FAILED) describeDownloadError(context, finalException, download.failureReason) else row.errorMessage))
}

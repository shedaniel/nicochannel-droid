@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package me.shedaniel.nicochannel.feature.downloads

import android.net.Uri
import androidx.media3.common.StreamKey
import androidx.media3.exoplayer.hls.playlist.*
import androidx.media3.common.MediaMetadata
import coil3.SingletonImageLoader
import java.io.File
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.*
import androidx.media3.datasource.cache.*
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.room.Room
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.shedaniel.nicochannel.core.data.*
import me.shedaniel.nicochannel.core.data.DownloadStatus.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.model.ConnectionState.*
import me.shedaniel.nicochannel.core.model.VideoQuality.*
import me.shedaniel.nicochannel.core.network.*
import me.shedaniel.nicochannel.feature.player.*
import me.shedaniel.nicochannel.feature.ui.CardDownloadAction.*
import me.shedaniel.nicochannel.feature.ui.cardDownloadActions
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val row = OfflineDownload("v", 7, "動画", "放送局", null, null, 601, P720, true)
    private val video = VideoSummary("v", 7, title = "動画", durationSeconds = 601, type = ContentType.VOD,
        isLiveNow = false, isScheduled = false, isMemberOnly = false, hasFreePreview = true,
        viewCount = null, commentCount = 3, resumePositionMs = 0, isLiked = false, tags = emptyList())

    @Test fun downloadedArtworkIsLocalUntilRemovedOrCleared() = runBlocking {
        val thumbnails = OfflineThumbnails(app)
        val telemetry = DefaultNetworkTelemetry()
        val client = networkHttpClient(telemetry = telemetry)
        MockWebServer().use { server ->
            val url = server.url("/cover").toString()
            val bytes = "image".toByteArray()
            repeat(2) { server.enqueue(MockResponse().setBody("image")) }
            thumbnails.save("v", url, client)
            thumbnails.save("../other", url, client)
            val file = File(app.filesDir, "offline_thumbs/v.img")
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(file, thumbnails.localModel("v", url))
            assertEquals(10L, telemetry.snapshot.value.bytes[TelemetryCategory.DOWNLOADS])
            telemetry.reset()
            for (audioOnly in listOf(true, false)) {
                val metadata = playbackMetadata("Saved", "Channel", url, audioOnly,
                    cacheOnly = true, artwork = thumbnails.artwork("v", url))
                assertArrayEquals(bytes, metadata.artworkData)
                assertEquals(MediaMetadata.PICTURE_TYPE_FRONT_COVER, metadata.artworkDataType)
                assertNull(metadata.artworkUri)
            }
            thumbnails.remove("v")
            assertFalse(file.exists())
            val other = thumbnails.localModel("../other", url) as File
            assertEquals(file.parentFile, other.parentFile)
            assertTrue(other.isFile)
            thumbnails.clear()
            assertFalse(other.exists())
            assertEquals(2, server.requestCount)
            assertTrue(telemetry.snapshot.value.bytes.isEmpty())
        }
    }

    @Test fun missingArtworkOnlyReadsCoilDiskCache() = runBlocking {
        val thumbnails = OfflineThumbnails(app)
        MockWebServer().use { server ->
            val url = server.url("/legacy").toString()
            val cache = requireNotNull(SingletonImageLoader.get(app).diskCache)
            assertNull(thumbnails.artwork("legacy", url))
            val editor = requireNotNull(cache.openEditor(url))
            editor.metadata.toFile().writeText("")
            editor.data.toFile().writeText("cached")
            editor.commit()
            try {
                assertArrayEquals("cached".toByteArray(), thumbnails.artwork("legacy", url))
                assertArrayEquals("cached".toByteArray(), thumbnails.localModel("legacy", url) as ByteArray)
                assertEquals(0, server.requestCount)
            } finally {
                cache.remove(url)
            }
        }
    }

    @Test fun failedThumbnailIsNonFatalAndLeavesNoFile() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            OfflineThumbnails(app).save("missing", server.url("/missing").toString(), networkHttpClient())
            assertFalse(File(app.filesDir, "offline_thumbs/missing.img").exists())
        }
    }

    @Test fun onlyOneMediaDownloadRunsAtATime() {
        val media = MediaDownloads(app, DefaultNetworkTelemetry())
        try {
            assertEquals(1, media.manager.maxParallelDownloads)
        } finally {
            media.manager.release()
        }
    }

    @Test fun longPressActionsFollowDownloadState() {
        assertEquals(listOf(DOWNLOAD), cardDownloadActions(null, video))
        for (status in listOf(QUEUED, DOWNLOADING, PAUSED)) {
            assertEquals(listOf(CANCEL), cardDownloadActions(status, video))
        }
        assertEquals(listOf(PLAY, DELETE), cardDownloadActions(COMPLETED, video))
        assertEquals(listOf(RETRY, DELETE), cardDownloadActions(FAILED, video))
        assertTrue(cardDownloadActions(null, video.copy(isLiveNow = true)).isEmpty())
        assertTrue(cardDownloadActions(null, video.copy(isScheduled = true)).isEmpty())
    }

    @Test fun restrictedForegroundStartFallsBackOnce() {
        var directUpdates = 0
        dispatchDownload({ throw android.app.ForegroundServiceStartNotAllowedException("background") },
            { directUpdates++ })
        assertEquals(1, directUpdates)
        dispatchDownload({}, { directUpdates++ })
        assertEquals(1, directUpdates)
    }

    @Test fun timeoutPausesAndStopsTheService() {
        val service = org.robolectric.Robolectric.buildService(NicoDownloadService::class.java).get()
        val shadow = org.robolectric.Shadows.shadowOf(service)
        var paused = false
        service.stopTimedOutDownloads(42) { paused = true }
        assertTrue(paused)
        assertTrue(shadow.isForegroundStopped)
        assertEquals(42, shadow.stopSelfId)
    }

    @Test fun trackCapsAndAudio() {
        for ((quality, size) in mapOf(P1080 to (1920 to 1080), P720 to (1280 to 720),
            P480 to (854 to 480), P360 to (640 to 360), AUTO to (Int.MAX_VALUE to Int.MAX_VALUE))) {
            val tracks = quality.downloadTracks()
            assertEquals(size, tracks.maxVideoWidth to tracks.maxVideoHeight)
            assertFalse(C.TRACK_TYPE_VIDEO in tracks.disabledTrackTypes)
            assertTrue(tracks.forceHighestSupportedBitrate)
        }
        assertTrue(C.TRACK_TYPE_VIDEO in AUDIO_ONLY.downloadTracks().disabledTrackTypes)
        assertFalse(C.TRACK_TYPE_AUDIO in AUDIO_ONLY.downloadTracks().disabledTrackTypes)
    }

    @Test fun wifiRoamingAndSaver() {
        val wifi = AppSettings()
        val cell = wifi.copy(downloadOnWifiOnly = false)
        val roaming = cell.copy(downloadAllowRoaming = true)
        assertEquals(Requirements.NETWORK_UNMETERED, downloadPolicy(wifi, WIFI, false).requirements)
        assertEquals(Requirements.NETWORK, downloadPolicy(cell, CELLULAR, false).requirements)
        assertTrue(downloadPolicy(wifi, WIFI, true).allowed)
        assertFalse(downloadPolicy(wifi, CELLULAR, false).allowed)
        assertTrue(downloadPolicy(cell, CELLULAR, false).allowed)
        assertFalse(downloadPolicy(cell, ROAMING, false).allowed)
        assertTrue(downloadPolicy(roaming, ROAMING, false).allowed)
        for (state in listOf(CELLULAR, ROAMING, OFFLINE)) assertFalse(downloadPolicy(roaming, state, true).allowed)
        assertFalse(downloadPolicy(roaming, OFFLINE, false).allowed)
    }

    private suspend fun withDatabase(test: suspend (NicoChannelDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(app, NicoChannelDatabase::class.java).build()
        try { test(db) } finally { db.close() }
    }

    @Test fun migrationKeepsVersionOneContent() = runBlocking {
        // Recreate the v1 schema, before downloads and portal page membership.
        val before = NicoChannelDatabase.create(app)
        before.cache().saveVideos(listOf(VideoEntity("v", 7, video.title, video.json())))
        before.openHelper.writableDatabase.apply {
            execSQL("DROP TABLE PortalVideoEntity")
            execSQL("DROP TABLE OfflineDownloadEntity")
            version = 1
        }
        before.close()
        val after = NicoChannelDatabase.create(app)
        try {
            assertEquals(7L, after.cache().videoSite("v"))
            after.downloads().insert(row)
            assertEquals(row, after.downloads().get("v"))
        } finally {
            after.close()
        }
    }

    @Test fun lifecycleRetryAndLateEventAfterDeletion() = runBlocking {
        withDatabase { db ->
            val dao = db.downloads()
            dao.insert(row)
            assertEquals(QUEUED, dao.observe().first().single().status)
            for (status in listOf(DOWNLOADING, PAUSED, DOWNLOADING, FAILED, QUEUED, DOWNLOADING, COMPLETED)) {
                dao.update(row.copy(status = status, errorMessage = if (status == FAILED) "失敗" else null))
                assertEquals(status, dao.observe().first().single().status)
            }
            assertNull(dao.get("v")?.errorMessage)
            dao.delete("v")
            dao.update(row)
            assertTrue(dao.observe().first().isEmpty())
        }
    }

    private fun repo(db: NicoChannelDatabase, api: NicoChannelApiClient) =
        LocalFirstNicoChannelRepository(db, api, RoomMutationQueue(db, "自分", {}), object : NetworkMonitor {
            override val connectionState = MutableStateFlow(WIFI)
        }, DataStoreSettingsRepository(app))

    @Test fun fullSnapshotIncludingLastMillisecondSurvivesCacheClear() = runBlocking {
        val pages = mutableListOf<LongRange>()
        val api = object : NicoChannelApiClient by DefaultNicoChannelApiClient() {
            override suspend fun video(contentCode: String) = VideoDetail(video, "説明", allowComments = true,
                videoVendorId = 2, commentServerSendFlag = true, audioOnly = false)
            override suspend fun playbackStream(contentCode: String, beforeSession: suspend () -> Unit): PlaybackStream {
                beforeSession()
                return PlaybackStream("v", "local", emptyMap(), null)
            }
            override suspend fun videoComments(contentCode: String, fromMs: Long, toMs: Long): List<DanmakuComment> {
                pages += fromMs..toMs
                return listOf(DanmakuComment("$toMs", toMs, "コメント", 0, position = DanmakuPosition.TOP,
                    colorHex = "#FFFFFF", isSelf = false))
            }
        }
        withDatabase { db ->
            val repo = repo(db, api)
            val dao = db.downloads()
            dao.insert(row)
            captureSnapshot(row, repo, api) { dao.recount("v") }
            assertEquals(listOf(0L..299999L, 300000L..599999L, 600000L..601000L), pages)
            assertEquals(3, dao.get("v")!!.danmakuCount)
            repo.clearCache()
            assertEquals("説明", repo.video("v").first()?.description)
            assertEquals(3, repo.videoComments("v", 0, 601000).first().size)
            captureSnapshot(row.copy(saveComments = false), repo, api) { fail() }
            assertEquals(3, pages.size)
        }
    }

    @Test fun lockedContentStopsBeforeCommentOrMediaRequests() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"data":{"video_page":{"video_delivery_target":{"id":1}}}}"""))
            val api = DefaultNicoChannelApiClient(baseUrl = server.url("/fc").toString())
            withDatabase { db ->
                val result = runCatching { captureSnapshot(row, repo(db, api), api) { fail() } }
                assertTrue(result.exceptionOrNull().toString(), result.exceptionOrNull() is MemberLockedException)
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun rateLimitedPageIsRetriedBeforeIssuingFreshSession() = runBlocking {
        val code = "smC7zMAmJMGD3htAuvqrnLja"
        var pages = 0
        var saved = 0
        val api = object : NicoChannelApiClient by DefaultNicoChannelApiClient() {
            override suspend fun video(contentCode: String) = VideoDetail(
                video.copy(contentCode = code, siteId = 763, durationSeconds = 77 * 60L), "説明",
                allowComments = true, videoVendorId = 1, commentServerSendFlag = true, audioOnly = false)
            override suspend fun videoComments(contentCode: String, fromMs: Long, toMs: Long): List<DanmakuComment> {
                if (++pages == 5) throw ApiException(429)
                return emptyList()
            }
            override suspend fun playbackStream(contentCode: String, beforeSession: suspend () -> Unit): PlaybackStream {
                beforeSession()
                assertEquals(17, pages)
                return PlaybackStream(code, "fresh", emptyMap(), null)
            }
        }
        withDatabase { db ->
            val stream = captureSnapshot(row.copy(contentCode = code, siteId = 763), repo(db, api), api) { saved++ }
            assertEquals("fresh", stream.hlsUrl)
            assertEquals(16, saved)
        }
    }

    @Test fun downloadErrorsIncludeSpecificCauseAndBoundedFallback() {
        fun message(error: Throwable) = describeDownloadError(app, error)
        assertEquals("会員限定コンテンツのためダウンロードできません", message(MemberLockedException(video)))
        assertEquals("アクセスが拒否されました (HTTP 403)", message(ApiException(403)))
        assertEquals("動画が見つかりません (HTTP 404)", message(ApiException(404)))
        assertEquals("接続がタイムアウトしました", message(IOException(java.net.SocketTimeoutException())))
        for (error in listOf(java.net.UnknownHostException(), java.net.ConnectException()))
            assertEquals("ネットワークに接続できませんでした", message(error))
        assertEquals("ストレージの空き容量が不足しています", message(IOException("ENOSPC")))
        assertEquals("この動画は音声のみのダウンロードに対応していません", message(AudioOnlyUnsupportedException()))
        assertTrue(describeDownloadError(app, null, 1).contains("Media3 エラー 1"))
        val fallback = message(IOException("bad https://example.org/?session_id=private " + "a".repeat(300)))
        assertFalse(fallback.contains("private"))
        assertTrue(fallback.contains("IOException: bad") && fallback.endsWith("…)"))
    }

    @Test fun mediaHttpFailureKeepsFinalResponseCode() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            val manager = MediaDownloads(app, DefaultNetworkTelemetry()).manager
            try {
                manager.requirements = Requirements(0)
                manager.minRetryCount = 0
                var message: String? = null
                manager.addListener(object : DownloadManager.Listener {
                    override fun onDownloadChanged(manager: DownloadManager, download: Download, finalException: Exception?) {
                        if (download.state == Download.STATE_FAILED)
                            message = describeDownloadError(app, finalException, download.failureReason)
                    }
                })
                val request = DownloadRequest.Builder("v", Uri.parse(server.url("/vod.m3u8").toString()))
                    .setMimeType(MimeTypes.APPLICATION_M3U8).setData("{}".encodeToByteArray()).build()
                manager.resumeDownloads()
                manager.addDownload(request)
                val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                val deadline = System.nanoTime() + 5_000_000_000L
                while (message == null && System.nanoTime() < deadline) {
                    main.idle()
                    Thread.sleep(5)
                }
                assertEquals("アクセスが拒否されました (HTTP 403)", message)
            } finally {
                manager.release()
            }
        }
    }

    @Test fun rotatingMasterUsesDownloadedViewForOfflinePlaylistKeyAndSegment() = runBlocking {
        val cache = SimpleCache(app.cacheDir.resolve("rotating"), NoOpCacheEvictor(), StandaloneDatabaseProvider(app))
        try {
            MockWebServer().use { server ->
                fun master(view: String) = """#EXTM3U
                    |#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2"
                    |video.m3u8?media_view_id=$view
                    |#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2"
                    |hd.m3u8?media_view_id=$view
                """.trimMargin()
                val playlist = """#EXTM3U
                    |#EXT-X-TARGETDURATION:4
                    |#EXT-X-KEY:METHOD=AES-128,URI="key?media_view_id=B",IV=0x00000000000000000000000000000000
                    |#EXTINF:4,
                    |clip.ts?media_view_id=B
                    |#EXT-X-ENDLIST
                """.trimMargin()
                val key = ByteArray(16) { it.toByte() }
                fun cipher(mode: Int, bytes: ByteArray) = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                    init(mode, javax.crypto.spec.SecretKeySpec(bytes, "AES"), javax.crypto.spec.IvParameterSpec(ByteArray(16)))
                }
                val segment = "fixture".toByteArray()
                val encrypted = cipher(javax.crypto.Cipher.ENCRYPT_MODE, key).doFinal(segment)
                server.enqueue(MockResponse().setBody(master("A")))
                server.enqueue(MockResponse().setBody(master("B")))
                server.enqueue(MockResponse().setBody(playlist))
                server.enqueue(MockResponse().setBody(okio.Buffer().write(key)))
                server.enqueue(MockResponse().setBody(okio.Buffer().write(encrypted)))
                val uri = Uri.parse(server.url("/index.m3u8?session_id=test").toString())
                val http = downloadHttp(emptyMap(), DefaultNetworkTelemetry())
                val first = DataSourceInputStream(http.createDataSource(), DataSpec(uri)).use {
                    HlsPlaylistParser().parse(uri, it) as HlsMultivariantPlaylist
                }
                val index = first.variants.indexOfFirst { it.format.height == 720 }
                assertTrue(first.variants[index].url.toString().endsWith("=A"))
                val request = DownloadRequest.Builder("v", uri).setMimeType(MimeTypes.APPLICATION_M3U8)
                    .setStreamKeys(listOf(StreamKey(0, HlsMultivariantPlaylist.GROUP_INDEX_VARIANT, index))).build()
                assertThrows(AudioOnlyUnsupportedException::class.java) { request.requireAudioOnly(first) }
                val writer = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(http)
                DefaultDownloaderFactory(writer, java.util.concurrent.Executor { it.run() }).createDownloader(request).download(null)
                val reader = cacheOnly(cache)
                val source = playbackSource("v", row.copy(status = COMPLETED), { request to reader }) {
                    error("unexpected online session")
                }.invoke()
                val item = requireNotNull(source.mediaItem.localConfiguration)
                fun read(url: Uri) = DataSourceInputStream(reader.createDataSource(), DataSpec(url)).use { it.readBytes() }
                val cached = HlsPlaylistParser().parse(item.uri, read(item.uri).inputStream()) as HlsMultivariantPlaylist
                val variant = cached.copy(item.streamKeys).variants.single().url
                assertTrue(variant.toString().endsWith("=B"))
                val media = HlsPlaylistParser().parse(variant, read(variant).inputStream()) as HlsMediaPlaylist
                val clip = media.segments.single()
                fun resource(path: String) = read(androidx.media3.common.util.UriUtil.resolveToUri(media.baseUri, path))
                val decoder = cipher(javax.crypto.Cipher.DECRYPT_MODE, resource(requireNotNull(clip.fullSegmentEncryptionKeyUri)))
                assertArrayEquals(segment, decoder.doFinal(resource(clip.url)))
                assertEquals(5, server.requestCount)
            }
        } finally {
            cache.release()
        }
    }

    @Test fun completedHlsReopensFromCacheWithoutNetworkEvenOnMiss() = runBlocking {
        val cache = SimpleCache(app.cacheDir.resolve("fixture"), NoOpCacheEvictor(), StandaloneDatabaseProvider(app))
        try {
            MockWebServer().use { server ->
                val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nclip.ts\n#EXT-X-ENDLIST\n"
                server.enqueue(MockResponse().setBody(manifest))
                server.enqueue(MockResponse().setBody("segment"))
                val uri = Uri.parse(server.url("/vod.m3u8").toString())
                val request = DownloadRequest.Builder("v", uri).setMimeType(MimeTypes.APPLICATION_M3U8).build()
                val telemetry = DefaultNetworkTelemetry()
                val headers = mapOf("Cookie" to "session=fixture", "Origin" to "https://example.org", "Referer" to "https://example.org/")
                val writer = CacheDataSource.Factory().setCache(cache)
                    .setUpstreamDataSourceFactory(downloadHttp(headers, telemetry))
                DefaultDownloaderFactory(writer, java.util.concurrent.Executor { it.run() }).createDownloader(request).download(null)
                assertEquals(2, server.requestCount)
                repeat(2) {
                    val sent = server.takeRequest()
                    headers.forEach { (name, value) -> assertEquals(value, sent.getHeader(name)) }
                }
                assertEquals(2L, telemetry.snapshot.value.counts[TelemetryCategory.DOWNLOADS])
                assertEquals((manifest.length + 7).toLong(), telemetry.snapshot.value.bytes[TelemetryCategory.DOWNLOADS])
                val reader = cacheOnly(cache)
                val source = playbackSource("v", row.copy(status = COMPLETED), { request to reader }) {
                    error("unexpected playback session")
                }.invoke()
                assertEquals("v", source.mediaItem.mediaId)
                fun read(path: String) = DataSourceInputStream(reader.createDataSource(),
                    DataSpec(Uri.parse(server.url(path).toString()))).use { it.readBytes().decodeToString() }
                assertEquals(manifest, read("/vod.m3u8"))
                assertEquals("segment", read("/clip.ts"))
                assertTrue(runCatching { read("/missing") }.exceptionOrNull() is IOException)
                assertEquals(2, server.requestCount)
            }
        } finally {
            cache.release()
        }
    }

    @Test fun failedSnapshotCanBeRepairedWithoutAnotherMediaSession() = runBlocking {
        var failHistory = true
        var sessions = 0
        val api = object : NicoChannelApiClient by DefaultNicoChannelApiClient() {
            override suspend fun video(contentCode: String) = VideoDetail(video.copy(durationSeconds = 12),
                "説明", allowComments = true, videoVendorId = 1, commentServerSendFlag = true, audioOnly = false)
            override suspend fun videoComments(contentCode: String, fromMs: Long, toMs: Long): List<DanmakuComment> {
                if (failHistory) throw IOException("offline")
                return listOf(DanmakuComment("id", 1000, "コメント", 0, position = DanmakuPosition.TOP, colorHex = "#FFFFFF"))
            }
            override suspend fun playbackStream(contentCode: String, beforeSession: suspend () -> Unit): PlaybackStream {
                sessions++
                beforeSession()
                return PlaybackStream("v", "local", emptyMap(), null)
            }
        }
        withDatabase { db ->
            val repository = repo(db, api)
            val dao = db.downloads()
            val item = row.copy(durationSeconds = 12)
            dao.insert(item)
            var incomplete = false
            captureSnapshot(item, repository, api, { incomplete = true }) { dao.recount("v") }
            assertTrue(incomplete)
            val saved = item.copy(status = COMPLETED, mediaUri = "local")
            dao.update(saved)
            assertEquals(0, dao.get("v")!!.danmakuCount)
            failHistory = false
            assertTrue(captureComments(saved, repository) { dao.recount("v") })
            assertEquals(saved.copy(danmakuCount = 1), dao.get("v"))
            assertEquals(1, sessions)
        }
    }

    @Test fun archiveSnapshotKeepsRoomCommentsThroughStaleMediaUpdates() = runBlocking {
        val code = "smC7zMAmJMGD3htAuvqrnLja"
        val group = "74bd8f31-cfa4-4a61-8367-f44d74a2c30c"
        val id = "b372c5bc-46ab-4b93-a063-08e8c74f9d34"
        val claims = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"exp":4102444800}""".toByteArray())
        MockWebServer().use { server ->
            val root = server.url("/").toString()
            val api = DefaultNicoChannelApiClient(baseUrl = root + "fc", messagingBaseUrl = root)
            fun reply(body: String) = server.enqueue(MockResponse().setBody(body))
            reply("""{"data":{"video_page":{"video_vendor_id":1,"active_video_filename":{"length":4625},
                "video_comment_setting":{"comment_group_id":"$group"},"comment_server_destination":{"send_flag":true}}}}""")
            reply("""{"data":{"access_token":"header.$claims.signature"}}""")
            reply("""[{"id":"$id","message":"！？","playback_time":299,"created_at":"2026-11-25T10:02:02.214Z"}]""")
            repeat(15) { reply("[]") }
            reply("""{"data":{"session_id":"test"}}""")
            withDatabase { db ->
                val repository = repo(db, api)
                val dao = db.downloads()
                val queued = OfflineDownload.queued(video.copy(contentCode = code, siteId = 763), AppSettings())
                assertTrue(queued.saveComments)
                dao.insert(queued)
                val stream = captureSnapshot(queued, repository, api) { dao.recount(code) }
                assertEquals("763", server.takeRequest().getHeader("fc_site_id"))
                assertTrue(server.takeRequest().path!!.endsWith("/comments_user_token"))
                repeat(16) {
                    val request = server.takeRequest()
                    assertTrue(request.path!!.startsWith("/messages.history?"))
                    assertTrue(request.body.readUtf8().contains(group))
                }
                assertTrue(server.takeRequest().path!!.endsWith("/session_ids"))
                assertEquals(19, server.requestCount)
                assertTrue(dao.savePrepared(code, stream.hlsUrl, null))
                val request = DownloadRequest.Builder(code, Uri.parse(stream.hlsUrl)).build()
                val stale = queued.copy(mediaUri = stream.hlsUrl)
                dao.update(stale.copy(status = PAUSED))
                for (state in listOf(Download.STATE_DOWNLOADING, Download.STATE_COMPLETED)) {
                    dao.persist(app, stale, Download(request, state, 0, 1, 42, 0, 0), allowed = true)
                    assertEquals(1, dao.observe().first().single().danmakuCount)
                }
                assertEquals(COMPLETED, dao.get(code)!!.status)
                // PlayerViewModel's minute 4 window includes 299s, even after clearing online caches.
                repository.clearCache()
                val comment = repository.videoComments(code, 225_000, 330_000).first().single()
                assertEquals(id, comment.id)
                assertEquals("！？", comment.message)
                assertEquals(299_000L, comment.playbackTimeMs)
                assertEquals(java.time.Instant.parse("2026-11-25T10:02:02.214Z").toEpochMilli(), comment.createdAtEpochMs)
            }
        }
    }
}

package me.shedaniel.nicochannel.core.network

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.model.TelemetryCategory.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.*
import me.shedaniel.nicochannel.feature.player.PlaybackUi
import me.shedaniel.nicochannel.feature.player.PlaybackBlockReason
import me.shedaniel.nicochannel.feature.player.failed
import me.shedaniel.nicochannel.feature.ui.directory
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class NetworkTest {
    @get:Rule val cache = TemporaryFolder()
    private val server = MockWebServer()
    private val telemetry = DefaultNetworkTelemetry()
    private val root = server.url("/").toString()
    private val client by lazy { networkHttpClient(cache.root, telemetry) }
    private val oauth by lazy { Auth0PkceHelper(client, root) }
    private val api by lazy { DefaultNicoChannelApiClient(client, baseUrl = root + "fc", messagingBaseUrl = root, webSocketUrl = root) }

    @After fun shutdown() {
        client.cache?.close()
        server.shutdown()
    }

    private fun reply(fields: String) = server.enqueue(MockResponse().setBody("""{"data":{$fields}}"""))
    private fun next() = requireNotNull(server.takeRequest(3, TimeUnit.SECONDS))

    @Test fun playbackCookiesStayWithTheirSessionAndPreserveEqualsSigns() = runBlocking {
        reply(""""video_page":{}""")
        server.enqueue(MockResponse().addHeader("Set-Cookie", "auth=abc==; Path=/; Secure; HttpOnly")
            .addHeader("Set-Cookie", "edge=node; SameSite=None")
            .setBody("""{"content_url":"https://cdn.example/live.m3u8"}"""))
        assertEquals(mapOf("Origin" to ORIGIN, "Referer" to "$ORIGIN/", "Cookie" to "auth=abc==; edge=node"),
            api.playbackStream("live").headers)
        reply(""""video_page":{}""")
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().addHeader("Set-Cookie", "cloud=xyz; Max-Age=20")
            .setBody("""{"session_id":"abc"}"""))
        assertEquals("cloud=xyz", api.playbackStream("vod").headers["Cookie"])
        reply(""""video_page":{}""")
        reply(""""content_url":"https://cdn.example/public.m3u8" """)
        assertNull(api.playbackStream("public").headers["Cookie"])
    }

    @Test fun memberLockPrecedesDomandForGuestsAndSignedInNonMembers() = runBlocking {
        for (signedIn in listOf(false, true)) {
            val session = DefaultAuthSessionManager(InMemoryAuthTokenStore(), oauth)
            if (signedIn) session.signIn(AuthTokens("user", null, null))
            val playback = DefaultNicoChannelApiClient(client, session, root + "fc")
            reply(""""video_page":{"fanclub_site":{"id":748,"fanclub_site_name":"CC.STATION"},
                "display_date":"2026-12-28 09:00:00","video_delivery_target":{"id":3},
                "video_custom_targets":[{"fanclub_billing_plan":null,"video_custom_delivery_target":{"id":2}}],
                "start_with_free_part_flg":false,"video_free_periods":[]}""")
            if (signedIn) reply(""""nfc_fanclub_sites":{"list":[{"id":748,"fanclub_membership":null}]}""")
            val error = try {
                playback.playbackStream("locked")
                error("Expected a lock")
            } catch (e: MemberLockedException) { e }
            val state = PlaybackUi().failed(error, "network")
            assertEquals(PlaybackBlockReason.MEMBER_LOCKED, state.blockReason)
            assertEquals("2026/12/28", state.lockedVideo?.formattedDate())
            assertFalse(state.confirmation)
            assertNull(state.error)
            assertEquals("/fc/video_pages/locked", next().path)
            if (signedIn) assertEquals("Bearer user", next().getHeader("Authorization"))
        }
    }

    @Test fun membershipRetryAndForbiddenStream() = runBlocking {
        val session = DefaultAuthSessionManager(InMemoryAuthTokenStore(), oauth)
        session.signIn(AuthTokens("user", null, null))
        val playback = DefaultNicoChannelApiClient(client, session, root + "fc")
        reply(""""video_page":{"fanclub_site":{"id":748,"fanclub_site_name":"Channel"},"video_delivery_target":{"id":1}}""")
        repeat(2) { attempt ->
            reply(""""nfc_fanclub_sites":{"list":[{"id":748,"fanclub_membership":{}}]}""")
            if (attempt == 0) {
                server.enqueue(MockResponse().setResponseCode(403))
                assertTrue(runCatching { playback.playbackStream("video") }.exceptionOrNull() is MemberLockedException)
            } else {
                reply(""""content_url":"https://cdn.example/member.m3u8" """)
                assertEquals("https://cdn.example/member.m3u8", playback.playbackStream("video").hlsUrl)
            }
        }
        val state = PlaybackUi().failed(ApiException(500), "network")
        assertNull(state.blockReason)
        assertEquals("network", state.error)
        reply(""""content_providers":[{"domain":"https://nicochannel.jp/ccstation","fanclub_site":{"id":748}}]""")
        assertEquals("https://nicochannel.jp/ccstation/video/video", playback.videoPageUrl(748, "video"))
    }

    @Test fun missingDirectoryMatchStillResolvesJcloudSessionForBothArchives() = runBlocking {
        val session = DefaultAuthSessionManager(InMemoryAuthTokenStore(), oauth)
        session.signIn(AuthTokens("user", null, null))
        val playback = DefaultNicoChannelApiClient(client, session, root + "fc")
        for (code in listOf("smC7zMAmJMGD3htAuvqrnLja", "smJQYPM54Xbq57SchF2XvXYD")) {
            reply(""""video_page":{"fanclub_site":{"id":763,"fanclub_site_name":"長月あおい"},
                "video_vendor_id":1,"video_delivery_target":{"id":1}}""")
            reply(""""nfc_fanclub_sites":{"list":[]}""")
            reply(""""session_id":"fresh" """)
            val start = server.requestCount
            val stream = playback.playbackStream(code) { assertEquals(start + 2, server.requestCount) }
            assertEquals("https://hls-auth.cloud.stream.co.jp/auth/index.m3u8?session_id=fresh", stream.hlsUrl)
            assertEquals("/fc/video_pages/$code", next().path)
            assertEquals("Bearer user", next().getHeader("Authorization"))
            assertEquals("/fc/video_pages/$code/session_ids", next().path)
        }
    }

    @Test fun customTargetCanAllowViewersWithoutAPlan() = runBlocking {
        reply(""""video_page":{"video_delivery_target":{"id":3},"video_custom_targets":[
            {"fanclub_billing_plan":null,"video_custom_delivery_target":{"id":1}}]}""")
        reply(""""content_url":"https://cdn.example/free.m3u8" """)
        assertEquals("https://cdn.example/free.m3u8", api.playbackStream("free").hlsUrl)
    }

    @Test fun membershipTargets() = runBlocking {
        for ((target, restricted) in listOf(1 to true, 2 to false, 3 to true)) {
            reply(""""video_page":{"video_delivery_target":{"id":$target}}""")
            assertEquals(restricted, api.video("v$target").summary.isMemberOnly)
        }
    }

    @Test fun corruptStoreCanBeClearedAndSignedInAgain() = runBlocking {
        var cleared = false
        val store = object : AuthTokenStore by InMemoryAuthTokenStore() {
            override suspend fun read(): AuthTokens? = error("corrupt")
            override suspend fun clear() { cleared = true }
        }
        val session = DefaultAuthSessionManager(store, oauth)
        assertNull(session.accessToken())
        assertTrue(cleared)
        assertFalse(session.isSignedIn.value)
        session.signIn(AuthTokens("new", null, null))
        assertEquals("new", session.accessToken())
    }

    @Test fun portalAndChannel() = runBlocking {
        reply(""""portal_banners":[{"id":2,"image_url":"image","link_url":"link","title":"banner"}]""")
        reply(""""portal_headlines":[{"id":1,"title":"headline"}]""")
        reply(""""nfc_fanclub_sites":{"list":[{"id":748,"fanclub_site_name":"CC.STATION","fanclub_design":{"app_icon_url":"icon"},"fanclub_membership":null,"site_hashtags":[{"hashtag_name":"お笑い"}]}]}""")
        reply(""""fanclub_site":{"current_fanclub_design":{"fanclub_menus":[{"menu_item_header":"Plan","menu_item_link_url":"url"}],"design_color_theme":{"design_color_theme_details":[{"color_code":"#5D54C0"}]}}}""")
        assertEquals("link", api.banners().single().url)
        val request = next()
        assertEquals("/fc/fanclub_groups/1/portal_banners", request.path)
        assertEquals("null", request.getHeader("fc_use_device"))
        assertEquals(ORIGIN, request.getHeader("Origin"))
        assertEquals("$ORIGIN/", request.getHeader("Referer"))
        assertEquals("headline", api.headlines().single().title)
        val channel = api.channels(1).single()
        assertEquals("icon", channel.iconUrl)
        assertEquals("お笑い", channel.hashtags.single())
        assertFalse(channel.isMember)
        val detail = api.channel(channel.id)
        assertEquals(748L, detail.summary.id)
        assertEquals("#5D54C0", detail.customAccentHex)
        assertEquals("Plan", detail.menus.single().title)
    }

    @Test fun sortedPortalFeedsAndDomand() = runBlocking {
        reply(""""nfc_contents_list":{"list":[{"content_code":"sm1","fanclub_site":{"id":748},"active_video_filename":{"length":2425}}]}""")
        reply(""""nfc_contents_list":{"list":[]}""")
        reply(""""video_page":{"content_code":"sm1","video_vendor_id":2,"video_media_type":{"status":"movie"},"video_delivery_target":{"id":3},"start_with_free_part_flg":true,"video":{"video_output_resolution":{"display_name":"1080p"}}}""")
        reply(""""content_url":"https://cdn.example/test.m3u8?Expires=123&Signature=abc%2Fdef" """)
        assertEquals(2425L, api.videos(null, 1).single().durationSeconds)
        val path = "/fc/fanclub_groups/1/all_contents?per_page=24&page=1"
        assertEquals("$path&content_type=0&filter=0A&sort_type=-released_at", next().path)
        assertEquals("$path&content_type=1&filter=1A&sort_type=-live_started_at", next().path)
        val detail = api.video("sm1")
        assertEquals("748", next().getHeader("fc_site_id"))
        assertTrue(detail.summary.isMemberOnly)
        assertEquals("1080p", detail.resolution)
        assertNull(detail.summary.copy(displayDate = "bad").formattedDate())
        val stream = api.playbackStream("sm1")
        assertEquals("https://cdn.example/test.m3u8?Expires=123&Signature=abc%2Fdef", stream.hlsUrl)
        assertEquals(123000L, stream.expiresAtEpochMs)
        assertEquals("/fc/video_pages/sm1/domand_content_access", next().path)
    }

    @Test fun siteVideosAndJcloud() = runBlocking {
        reply(""""video_pages":{"list":[{"content_code":"vod"},{"content_code":"past","live_finished_at":"yesterday"}]}""")
        reply(""""video_pages":{"list":[{"content_code":"live","live_started_at":"today"}]}""")
        reply(""""video_pages":{"list":[{"content_code":"next","live_scheduled_start_at":"tomorrow"}]}""")
        reply(""""video_pages":{"list":[{"content_code":"past","live_started_at":"yesterday","live_finished_at":"yesterday"}]}""")
        reply(""""video_page":{"video_vendor_id":1,"video_stream":{"authenticated_url":"https://cdn.example/index.m3u8?session_id={session_id}"}}""")
        reply(""""session_id":"abc" """)
        val videos = api.videos(42, 1)
        assertTrue(videos.single { it.contentCode == "live" }.isLiveNow)
        assertTrue(videos.single { it.contentCode == "next" }.isScheduled)
        val archive = videos.single { it.contentCode == "past" }
        assertTrue(archive in videos.directory(live = true))
        assertTrue(archive in videos.directory(live = false))
        assertEquals("42", next().getHeader("fc_site_id"))
        for (type in 1..3) {
            val request = next()
            assertEquals("42", request.getHeader("fc_site_id"))
            assertEquals("/fc/fanclub_sites/42/live_pages?page=1&per_page=24&live_type=$type", request.path)
        }
        api.video("vod")
        assertEquals("https://cdn.example/index.m3u8?session_id=abc", api.playbackStream("vod").hlsUrl)
        assertEquals("42", next().getHeader("fc_site_id"))
        val post = next()
        assertEquals("POST", post.method)
        assertEquals("{}", post.body.readUtf8())
    }

    @Test fun nestedArticleAndComments() = runBlocking {
        reply(""""article_theme":{"articles":{"list":[{"id":12,"article_title":"News","article_code":"ar1","article_authorization_type":{"id":3}}]}}""")
        reply(""""article":{"article":{"id":12,"contents":"<p>hello</p>","comment_acceptance":true}}""")
        reply(""""article_comments":{"list":[{"id":45,"comment":"text","fanclub_member":{"nickname":"author"}}]}""")
        assertTrue(api.articles(748, 2).single().isMemberOnly)
        val detail = api.article("ar1")
        assertEquals("ar1", detail.summary.articleCode)
        assertEquals("<p>hello</p>", detail.htmlContent)
        assertEquals("author", api.articleComments("ar1", 1).single().authorName)
        next()
        assertEquals("/fc/fanclub_sites/748/article_themes/news/articles/ar1", next().path)
        assertTrue(next().path!!.startsWith("/fc/articles/12/article_comments"))
    }

    @Test fun searchSplitsContentAndRemembersTheme() = runBlocking {
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = when {
                    request.requestUrl!!.queryParameter("content_type") == "2" -> """"nfc_contents_list":{"list":[{"content_code":"ar1","content_type":2,"article_theme":{"theme_relative_url":"blog"},"fanclub_site":{"id":8}}]}"""
                    request.requestUrl!!.queryParameter("content_type") == "0" -> """"nfc_contents_list":{"list":[{"content_code":"sm1","content_type":0}]}"""
                    request.path!!.contains("all_contents") -> """"nfc_contents_list":{"list":[]}"""
                    request.path!!.contains("all_fanclub_sites") -> """"nfc_fanclub_sites":{"list":[{"id":8}]}"""
                    else -> """"article":{"id":12}"""
                }
                return MockResponse().setBody("""{"data":{$body}}""")
            }
        }
        val result = api.search("新 & +", 1)
        assertEquals(8L, result.channels.single().id)
        assertEquals("sm1", result.videos.single().contentCode)
        assertEquals(12L, api.article(result.articles.single().articleCode).summary.id)
        repeat(4) { assertEquals("新 & +", next().requestUrl!!.queryParameter("keyword")) }
        assertEquals("/fc/fanclub_sites/8/article_themes/blog/articles/ar1", next().path)
    }

    @Test fun signedInDirectoryIncludesFollowsBeyondTheFirstPage() = runBlocking {
        val auth = object : AuthSessionManager {
            override val isSignedIn = kotlinx.coroutines.flow.MutableStateFlow(true)
            override suspend fun accessToken(forceRefresh: Boolean) = "signed"
            override suspend fun signIn(tokens: AuthTokens) = Unit
            override suspend fun signOut() = Unit
        }
        val signed = DefaultNicoChannelApiClient(client, auth, baseUrl = root + "fc")
        reply(""""nfc_fanclub_sites":{"list":[{"id":1}],"total":101}""")
        reply(""""nfc_fanclub_sites":{"list":[{"id":839,"is_following":true}],"total":101}""")
        assertEquals(839L, signed.channels(1).single { it.isFollowing }.id)
        assertTrue(next().path!!.endsWith("page=1"))
        assertTrue(next().path!!.endsWith("page=2"))
    }

    @Test fun uncachedArticleLinkResolvesSiteAndTheme() = runBlocking {
        reply(""""content_providers":[{"domain":"https://nicochannel.jp/studio","fanclub_site":{"id":839}}]""")
        reply(""""article":{"id":42,"title":"Report"}""")
        val link = NicoChannelDeepLink.Article("ar123", "reports", "studio")
        assertEquals(839L, api.resolveLink(link, link.slug, null, true))
        assertEquals(839L, api.article(link.articleCode).summary.siteId)
        assertEquals("/fc/content_providers/channels", next().path)
        assertEquals("/fc/fanclub_sites/839/article_themes/reports/articles/ar123", next().path)
    }

    @Test fun pastedVideoLinkResolvesItsChannelBeforeFetchingDetail() = runBlocking {
        reply(""""content_providers":[{"domain":"https://nicochannel.jp/studio","fanclub_site":{"id":839}}]""")
        reply(""""video_page":{"title":"Archive","content_code":"sm123"}""")
        val result = api.search("https://nicochannel.jp/studio/video/sm123", 1).videos.single()
        assertEquals(839L, result.siteId)
        assertEquals("/fc/content_providers/channels", next().path)
        assertEquals("839", next().getHeader("fc_site_id"))
    }

    @Test fun historyAcceptsTopLevelArray() = runBlocking {
        val messaging = Messaging(client, root, null) { CommentAccess("token", "group", true) }
        server.enqueue(MockResponse().setBody("""[{"message":"hi","playback_time":1.25}]"""))
        assertEquals(1250L, messaging.history("sm1", 0, 2000).single().playbackTimeMs)
    }

    @Test fun denseHistorySplitsFullPagesAndPreservesBoundaryMessages() = runBlocking {
        val messaging = Messaging(client, root, null) { CommentAccess("token", "group", true) }
        val messages = (1..120).joinToString(",", "[", "]") { """{"id":"$it","message":"hi","playback_time":1}""" }
        server.enqueue(MockResponse().setBody(messages))
        server.enqueue(MockResponse().setBody("""[{"message":"start","playback_time":0}]"""))
        server.enqueue(MockResponse().setBody(messages))
        val result = messaging.history("video", 0, 1000)
        assertEquals(121, result.size)
        assertEquals("start", result.first().message)
        assertEquals(3, server.requestCount)
    }

    @Test fun nearExpiryAndAccountResetRequireFreshCommentAccess() = runBlocking {
        fun token(exp: Long) {
            val payload = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("""{"exp":$exp,"video_id":"group"}""".toByteArray())
            reply(""""access_token":"header.$payload.signature" """)
            reply(""""messages":[]""")
        }
        reply(""""video_page":{}""")
        token(System.currentTimeMillis() / 1000 + 30)
        api.videoComments("v", 0, 1000)
        token(4102444800)
        api.videoComments("v", 1000, 2000)
        api.resetAccount()
        reply(""""video_page":{}""")
        token(4102444800)
        api.videoComments("v", 2000, 3000)
        assertEquals(8, server.requestCount)
    }

    @Test fun historyAndSend() = runBlocking {
        reply(""""video_page":{"video_comment_setting":{"comment_group_id":"g","allow_comment_flg":true},"comment_server_destination":{"send_flag":true}}""")
        reply(""""access_token":"comment-token" """)
        reply(""""messages":[{"id":"1","message":"hi","playback_time":1.25},{"bad":true}]""")
        val comment = api.videoComments("sm1", 1000, 2000).single()
        assertEquals(1250L, comment.playbackTimeMs)
        next()
        assertTrue(next().path!!.endsWith("/comments_user_token"))
        val history = next()
        assertEquals("/messages.history?limit=120&oldest_playback_time=1&latest_playback_time=2&inclusive=true", history.path)
        assertEquals("""{"token":"comment-token","group_id":"g"}""", history.body.readUtf8())
        reply(""""access_token":"send-token" """)
        reply("")
        api.submit(PendingMutation("id", "once", MutationType.POST_VIDEO_COMMENT, "sm1",
            """{"message":"hello","playbackTimeMs":500}""", 0))
        next()
        val sent = next()
        assertEquals("/messages.send", sent.path)
        assertEquals("once", sent.getHeader("Idempotency-Key"))
        assertEquals("""{"token":"send-token","group_id":"g","message":"hello","playback_time":0.5}""", sent.body.readUtf8())
    }

    @Test fun socketStartsOnlyOnCollection() = runBlocking {
        val flow = api.liveDanmaku.comments("sm1")
        assertEquals(0, server.requestCount)
        reply(""""video_page":{"video_comment_setting":{"comment_group_id":"g"}}""")
        reply(""""access_token":"token" """)
        reply(""""ws_token":"ticket" """)
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"data":{"message":"live","playback_time":2}}""")
            }
        }))
        assertEquals("live", withTimeout(5000) { flow.first() }.message)
        assertEquals(3L, telemetry.snapshot.value.counts[COMMENTS])
    }

    @Test fun pkceRoundTrip() = runBlocking {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            oauth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val login = oauth.authorize()
        assertEquals(43, login.verifier.length)
        val url = login.url.toHttpUrl()
        assertEquals("api.nicochannel.jp", url.queryParameter("audience"))
        assertEquals("$ORIGIN/login/login-redirect", url.queryParameter("redirect_uri"))
        assertEquals(oauth.challenge(login.verifier), url.queryParameter("code_challenge"))
        val callback = "$ORIGIN/login/login-redirect?code=ok&state=${login.state}"
        assertThrows(IllegalArgumentException::class.java) { oauth.parseCallback(callback, "wrong") }
        assertThrows(IllegalArgumentException::class.java) { oauth.parseCallback(callback.replace("nicochannel.jp", "example.org"), login.state) }
        server.enqueue(MockResponse().setBody("""{"access_token":"signed","refresh_token":"refresh","expires_in":60}"""))
        assertEquals("signed", oauth.exchange(callback, login).accessToken)
        val post = next()
        assertEquals("/oauth/token", post.path)
        assertTrue(post.body.readUtf8().contains("code_verifier=${login.verifier}"))
    }

    @Test fun concurrentUnauthorizedRequestsRefreshOnce() = runBlocking {
        val oldRequests = CountDownLatch(2)
        val refreshes = AtomicInteger()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/oauth/token") {
                    refreshes.incrementAndGet()
                    return MockResponse().setBody("""{"access_token":"new"}""")
                }
                return when (request.getHeader("Authorization")) {
                    "Bearer old" -> {
                        oldRequests.countDown()
                        oldRequests.await(3, TimeUnit.SECONDS)
                        MockResponse().setResponseCode(401)
                    }
                    "Bearer new" -> MockResponse().setBody("{}")
                    else -> MockResponse().setResponseCode(403)
                }
            }
        }
        val store = InMemoryAuthTokenStore(AuthTokens("old", "refresh", null))
        val auth = DefaultAuthSessionManager(store, oauth)
        val signed = DefaultNicoChannelApiClient(client, auth, root)
        awaitAll(async { signed.banners() }, async { signed.headlines() })
        assertEquals(0L, oldRequests.count)
        assertEquals(1, refreshes.get())
        assertEquals(5, server.requestCount)
        assertEquals("refresh", store.read()?.refreshToken)
        auth.signOut()
        assertEquals(5, server.requestCount)
    }

    @Test fun concurrentGetsShareOneCall() = runBlocking {
        server.enqueue(MockResponse().setBody("{}").setBodyDelay(150, TimeUnit.MILLISECONDS))
        withTimeout(4000) { List(20) { async { api.channels(1) } }.awaitAll() }
        assertEquals(1, server.requestCount)
        reply("")
        api.channels(1)
        assertEquals(2, server.requestCount)
    }

    @Test fun conditionalCacheAndBodyBytes() = runBlocking {
        val bytes = """{"data":{"portal_banners":[],"text":"日本語"}}"""
        server.enqueue(MockResponse().setHeader("ETag", "abc").setHeader("Cache-Control", "max-age=0").setBody(bytes))
        server.enqueue(MockResponse().setResponseCode(304).setHeader("Cache-Control", "max-age=600"))
        repeat(3) { api.banners() }
        next()
        assertEquals("abc", next().getHeader("If-None-Match"))
        assertEquals(2, server.requestCount)
        val response = """{"access_token":"ok"}"""
        server.enqueue(MockResponse().setChunkedBody(response, 3))
        oauth.refresh("refresh")
        val sent = next().bodySize
        val snapshot = telemetry.snapshot.value
        assertEquals(2L, snapshot.counts[PORTAL])
        assertEquals(bytes.toByteArray().size.toLong(), snapshot.bytes[PORTAL])
        assertEquals(sent + response.length, snapshot.bytes[AUTH])
        assertEquals(3L, snapshot.totalRequests)
    }

    @Test fun signedOutNewsAndArticles() = runBlocking {
        reply(""""platform_news":{"total":41,"list":[{"id":570,"public_start_at":"2026-12-10 05:05:00","title":"News","platform_news_category":{"category_name":"運営からのお知らせ"},"fanclub_site":null}]}""")
        val notice = api.notifications(2).single()
        val request = next()
        assertEquals("/fc/platform_news?page=2&per_page=20", request.path)
        assertEquals("1", request.getHeader("fc_site_id"))
        assertNull(request.getHeader("Authorization"))
        assertEquals("570", notice.id)
        assertEquals("News", notice.title)
        assertEquals("運営からのお知らせ", notice.body)
        assertEquals("2026-12-10 05:05:00", notice.createdAt)
        assertEquals("https://nicochannel.jp/portal/notification_detail?id=570", notice.url)
        reply(""""nfc_contents_list":{"list":[]}""")
        api.articles(null, 2)
        assertEquals("/fc/fanclub_groups/1/all_contents?per_page=24&page=2&content_type=2&filter=2A&sort_type=-released_at", next().path)
    }

    @Test fun idleIsFree() = runBlocking {
        api.liveDanmaku.comments("ignored")
        delay(150)
        assertEquals(0, server.requestCount)
        assertEquals(0L, telemetry.snapshot.value.totalBytes)
        assertEquals(0L, telemetry.snapshot.value.totalRequests)
    }
    @Test fun signedMutationsAndNotifications() = runBlocking {
        val auth = DefaultAuthSessionManager(InMemoryAuthTokenStore(AuthTokens("signed", null, null)), oauth)
        val signed = DefaultNicoChannelApiClient(client, auth, root)
        reply(""""fanclub_member_detail":{"fanclub_member":{"id":7,"nickname":"User"}}""")
        reply(""""platform_news":{"list":[{"id":"notice","title":"Public"}]}""")
        reply(""""alert_badges":[{"id":"notice","title":"News","is_read":true}]""")
        assertEquals("User", signed.profile().displayName)
        val notices = signed.notifications(1)
        assertEquals(listOf("Public", "News"), notices.map { it.title })
        assertTrue(notices.last().isRead)
        assertEquals("/fanclub_groups/1/fanclub_member_detail", next().path)
        assertEquals("/platform_news?page=1&per_page=20", next().path)
        assertEquals("/v2/fanclub_groups/1/fanclub_members/7/alert_badges", next().path)
        suspend fun submit(type: MutationType, target: String, payload: String, status: Int = 204): RecordedRequest {
            server.enqueue(MockResponse().setResponseCode(status))
            signed.submit(PendingMutation("id", "key", type, target, payload, 0))
            return next().also {
                assertEquals("Bearer signed", it.getHeader("Authorization"))
                assertEquals("key", it.getHeader("Idempotency-Key"))
            }
        }
        val follow = submit(MutationType.FOLLOW_CHANNEL, "748", """{"following":true}""")
        assertEquals("/fanclub_sites/748/fanclub_members/7/fanclub_member_follows", follow.path)
        assertEquals("PUT", follow.method)
        val progress = submit(MutationType.WATCH_PROGRESS, "sm1", """{"positionMs":1500}""")
        assertEquals("""{"playback_time":1.5}""", progress.body.readUtf8())
        reply(""""article":{"id":8}""")
        signed.article("ar1")
        next()
        val post = submit(MutationType.POST_ARTICLE_COMMENT, "ar1", """{"body":"hello"}""")
        assertEquals("/articles/8/fanclub_members/7/article_comments", post.path)
        assertEquals("POST", post.method)
        submit(MutationType.LIKE_VIDEO, "sm1", """{"liked":true}""", 404)
        submit(MutationType.BOOKMARK_ARTICLE, "ar1", """{"bookmarked":true}""", 405)
        assertEquals(5L, telemetry.snapshot.value.counts[MUTATIONS])
    }

    @Test fun invalidGrantClearsSession() = runBlocking {
        val store = InMemoryAuthTokenStore(AuthTokens("expired", "invalid", 1L))
        val auth = DefaultAuthSessionManager(store, oauth)
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        assertNull(auth.accessToken())
        assertNull(store.read())
        assertFalse(auth.isSignedIn.value)
        assertNull(auth.accessToken())
        assertEquals(1, server.requestCount)
    }

    @Test fun failedCoalescedCallCanRetry() = runBlocking {
        val calls = RequestCoalescer<Int>()
        val gate = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { calls.execute("key") { gate.await(); throw ApiException(503) } }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { calls.execute("key") { 2 } }
        }
        gate.complete(Unit)
        assertSame(first.await().exceptionOrNull(), second.await().exceptionOrNull())
        assertEquals(3, calls.execute("key") { 3 })
    }
}

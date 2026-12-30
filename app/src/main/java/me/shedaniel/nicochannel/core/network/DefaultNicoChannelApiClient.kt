package me.shedaniel.nicochannel.core.network

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.model.TelemetryCategory.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Collections

class MemberLockedException(val summary: VideoSummary) : IOException("Membership required")

private const val GROUP = "fanclub_groups/1"
internal const val ORIGIN = "https://nicochannel.jp"
internal fun JsonObject.body() = toString().toRequestBody("application/json".toMediaType())
private fun <T> recent() = Collections.synchronizedMap(object : LinkedHashMap<String, T>(256, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?) = size > 256
})

class DefaultNicoChannelApiClient(
    private val client: OkHttpClient = networkHttpClient(),
    private val auth: AuthSessionManager? = null,
    baseUrl: String = "https://api.nicochannel.jp/fc",
    messagingBaseUrl: String? = null,
    webSocketUrl: String? = null,
) : NicoChannelApiClient {
    private val base = baseUrl.trimEnd('/')
    private val requests = RequestCoalescer<JsonObject>()
    private val sites = recent<Long>()
    private val articleLinks = recent<Pair<Long, String>>()
    private val articles = recent<ArticleSummary>()
    private val videos = recent<VideoDetail>()
    private val templates = recent<String>()
    @Volatile private var commentTokens = recent<CommentAccess>()
    private val messaging = Messaging(client, messagingBaseUrl, webSocketUrl, ::commentAccess)
    val liveDanmaku = LiveDanmakuClient(messaging)
    @Volatile private var member: Pair<String, String>? = null

    internal var routes: ContentRoutes? = null

    private suspend fun site(code: String) = sites[code] ?: routes?.videoSite(code) ?: 1L
    private suspend fun knownArticle(code: String) = articles[code] ?: routes?.articleSummary(code)

    internal fun resetAccount() {
        commentTokens = recent()
        member = null
        sites.clear()
        articleLinks.clear()
        articles.clear()
        videos.clear()
        templates.clear()
    }

    private suspend fun api(
        path: String, category: TelemetryCategory, site: Long? = null,
        method: String = "GET", payload: JsonObject? = null, key: String? = null,
        cookies: MutableList<String>? = null,
    ): JsonObject {
        val url = "$base/$path".toHttpUrl()
        suspend fun send(token: String?): JsonObject {
            val request = Request.Builder().url(url).category(category)
                .header("fc_use_device", "null").header("Origin", ORIGIN).header("Referer", "$ORIGIN/")
                .apply {
                    site?.let { header("fc_site_id", it.toString()) }
                    token?.let { header("Authorization", "Bearer $it") }
                    key?.let { header("Idempotency-Key", it) }
                    if (token != null || category == PLAYBACK_SESSION || path.endsWith("comments_user_token")) {
                        cacheControl(CacheControl.Builder().noCache().noStore().build())
                    }
                }.method(method, payload?.body()).build()
            return if (method == "GET" && cookies == null) requests.execute("$url|$site|$token") { client.json(request) }
            else client.json(request, cookies)
        }
        val token = auth?.accessToken()
        try {
            return send(token)
        } catch (e: ApiException) {
            if (e.status != 401 || token == null) throw e
            val refreshed = if (auth is DefaultAuthSessionManager) auth.refreshRejected(token)
                else auth?.accessToken(true)
            return send(refreshed ?: throw e)
        }
    }

    override suspend fun banners() = api("$GROUP/portal_banners", PORTAL).rows("portal_banners").map { it.banner() }

    override suspend fun headlines() = api("$GROUP/portal_headlines", PORTAL).rows("portal_headlines").map {
        PortalHeadline(it.str("id").orEmpty(), it.str("title", "headline_title").orEmpty(),
            it.str("url", "link_url").orEmpty(), it.str("published_at"))
    }

    override suspend fun channels(page: Int): List<ChannelSummary> {
        // Follows are attached to individual directory entries, including those past page one.
        val includeFollows = page == 1 && auth?.isSignedIn?.value == true
        val size = if (includeFollows) 100 else 24
        suspend fun directory(index: Int) =
            api("$GROUP/all_fanclub_sites?per_page=$size&page=$index", CHANNEL)
        val first = directory(page)
        val rows = first.rows("nfc_fanclub_sites").toMutableList()
        val total = first.obj("nfc_fanclub_sites").num("total") ?: rows.size.toLong()
        var index = page
        while (includeFollows && index * size < total) {
            val next = directory(++index).rows("nfc_fanclub_sites")
            if (next.isEmpty()) break
            rows.addAll(next)
        }
        return rows.map { it.channelSummary() }.distinctBy { it.id }
    }

    override suspend fun channel(siteId: Long) =
        api("fanclub_sites/$siteId/page_base_info", CHANNEL, siteId).obj("fanclub_site").channelDetail(siteId)

    private suspend fun contents(page: Int, type: Int, keyword: String? = null): List<JsonObject> {
        val params = keyword?.let { "keyword=$it&page=$page&per_page=20" } ?: "per_page=24&page=$page"
        val sort = if (type == 1) "-live_started_at" else "-released_at"
        val path = "$GROUP/all_contents?$params&content_type=$type&filter=${type}A&sort_type=$sort"
        return api(path, if (keyword == null) PORTAL else SEARCH)
            .rows("nfc_contents_list", "nfc_contents", "contents", "all_contents")
    }

    private fun rememberVideo(row: JsonObject, siteId: Long? = null, live: Boolean = false): VideoSummary {
        val summary = row.videoSummary(siteId ?: 1, live)
        sites[summary.contentCode] = summary.siteId
        return summary
    }

    suspend fun liveVideos(siteId: Long?, page: Int): List<VideoSummary> {
        val rows = if (siteId == null) contents(page, 1) else {
            // Channel live_pages separates current, scheduled and archived broadcasts.
            (1..3).flatMap { type ->
                api("fanclub_sites/$siteId/live_pages?page=$page&per_page=24&live_type=$type", CHANNEL, siteId)
                    .rows("video_pages", "live_pages")
            }
        }
        return rows.map { rememberVideo(it, siteId, true) }
    }

    override suspend fun videos(siteId: Long?, page: Int): List<VideoSummary> {
        val rows = if (siteId == null) contents(page, 0) else
            api("v2/fanclub_sites/$siteId/video_pages?page=$page&per_page=24&sort=-display_date&vod_type=0", CHANNEL, siteId)
                .rows("video_pages")
        val list = rows.map { rememberVideo(it, siteId) }
        val streams = liveVideos(siteId, page)
        val streamCodes = streams.mapTo(hashSetOf()) { it.contentCode }
        return (list.filterNot { it.contentCode in streamCodes } + streams).distinctBy { it.contentCode }
    }

    override suspend fun video(contentCode: String): VideoDetail {
        val id = site(contentCode)
        val row = api("video_pages/$contentCode", VIDEO_DETAIL, id).obj("video_page")
        val detail = row.videoDetail(id, contentCode)
        sites[contentCode] = detail.summary.siteId
        videos[contentCode] = detail
        (row.obj("video_stream").str("authenticated_url") ?: row.str("authenticated_url"))?.let {
            templates[contentCode] = it
        }
        return detail
    }

    override suspend fun playbackStream(contentCode: String, beforeSession: suspend () -> Unit): PlaybackStream {
        // Detail loading in the UI races playback, and Room may already have a fresh copy.
        val detail = videos[contentCode] ?: video(contentCode)
        if (detail.requiresMembership) {
            if (auth?.accessToken() == null) throw MemberLockedException(detail.summary)
            val siteId = detail.summary.siteId
            // page_base_info omits membership. Query the signed-in directory on each retry.
            val name = detail.summary.siteName ?: channel(siteId).summary.name
            val query = base.toHttpUrl().newBuilder().addQueryParameter("keyword", name).build().encodedQuery
            val entry = api("$GROUP/all_fanclub_sites?$query&page=1&per_page=20", CHANNEL)
                .rows("nfc_fanclub_sites").find { it.num("id") == siteId }
            if (entry != null && "fanclub_membership" in entry && !entry.channelSummary().isMember)
                throw MemberLockedException(detail.summary)
        }
        // Finish optional offline work after access checks, before issuing a short-lived URL.
        beforeSession()
        return try {
            requestStream(contentCode, detail.videoVendorId)
        } catch (e: ApiException) {
            if (detail.requiresMembership && e.status == 403) throw MemberLockedException(detail.summary)
            throw e
        }
    }

    internal suspend fun videoPageUrl(siteId: Long, code: String): String {
        val domain = api("content_providers/channels", CHANNEL).rows("content_providers")
            .find { it.obj("fanclub_site").num("id") == siteId }?.str("domain")?.toHttpUrlOrNull()
        require(domain != null && domain.scheme == "https" && domain.host == "nicochannel.jp")
        return domain.newBuilder().addPathSegment("video").addPathSegment(code).build().toString()
    }

    private suspend fun requestStream(contentCode: String, vendor: Int): PlaybackStream {
        val path = "video_pages/$contentCode"
        val id = site(contentCode)
        val cookies = mutableListOf<String>()
        val domand = if (vendor == 1) null else try {
            api("$path/domand_content_access", PLAYBACK_SESSION, id, cookies = cookies).str("content_url")
        } catch (e: ApiException) {
            if (e.status !in setOf(400, 404, 405, 422)) throw e
            null
        }
        val url = domand ?: run {
            val session = api("$path/session_ids", PLAYBACK_SESSION, id, "POST", buildJsonObject {}, cookies = cookies)
            val template = session.str("authenticated_url") ?: templates[contentCode]
            val sid = session.str("session_id")
            if (template != null) template.replace("{session_id}", sid.orEmpty())
            else "https://hls-auth.cloud.stream.co.jp/auth/index.m3u8?session_id=${requireNotNull(sid)}"
        }
        val expiry = url.toHttpUrl().queryParameter("Expires")?.toLongOrNull()?.times(1000)
        val headers = mutableMapOf("Origin" to ORIGIN, "Referer" to "$ORIGIN/")
        if (cookies.isNotEmpty()) headers["Cookie"] = cookies.joinToString("; ")
        return PlaybackStream(contentCode, url, headers, expiry)
    }

    private suspend fun commentAccess(code: String): CommentAccess {
        // Keep in-flight requests from populating a new account's cache after reset.
        val cache = commentTokens
        cache[code]?.takeIf { it.expiresAtSeconds > System.currentTimeMillis() / 1000 + 60 }?.let { return it }
        val detail = videos[code] ?: video(code)
        val token = api("video_pages/$code/comments_user_token", COMMENTS, site(code))
        return CommentAccess(requireNotNull(token.str("access_token")), detail.commentGroupId,
            detail.commentServerSendFlag).also { cache[code] = it }
    }

    override suspend fun videoComments(contentCode: String, fromMs: Long, toMs: Long) =
        messaging.history(contentCode, fromMs, toMs)

    private fun rememberArticle(row: JsonObject, siteId: Long? = null): ArticleSummary {
        val item = row.articleSummary(siteId ?: 1)
        articles[item.articleCode] = item
        return item
    }

    override suspend fun articles(siteId: Long?, page: Int): List<ArticleSummary> {
        val rows = if (siteId == null) contents(page, 2) else {
            val data = api("fanclub_sites/$siteId/article_themes/news/articles?page=$page&per_page=24", ARTICLES, siteId)
            (data["article_theme"] as? JsonObject ?: data).rows("articles")
        }
        return rows.map { rememberArticle(it, siteId) }
    }

    override suspend fun article(articleCode: String): ArticleDetail {
        val known = knownArticle(articleCode)
        val link = articleLinks[articleCode]
        val site = known?.siteId ?: link?.first ?: 1
        val theme = link?.second ?: known?.themeRelativeUrl ?: "news"
        val data = api("fanclub_sites/$site/article_themes/$theme/articles/$articleCode", ARTICLES, site).obj("article")
        val row = data["article"] as? JsonObject ?: data
        val item = row.articleSummary(site, known).copy(articleCode = articleCode)
        articles[articleCode] = item
        return ArticleDetail(item, row.str("contents", "html_content").orEmpty(), row.flag("comment_acceptance", "allow_comments"))
    }

    private suspend fun resolveArticle(code: String): ArticleSummary =
        knownArticle(code)?.takeIf { it.id > 0 } ?: article(code).summary.also {
            if (it.id <= 0) throw IOException("Article ID missing")
        }

    override suspend fun articleComments(articleCode: String, page: Int): List<ArticleComment> {
        val item = resolveArticle(articleCode)
        return api("articles/${item.id}/article_comments?page=$page&per_page=24", ARTICLES, item.siteId)
            .rows("article_comments").map {
                ArticleComment(it.str("id").orEmpty(), it.obj("fanclub_member").str("nickname", "name")
                    ?: it.str("author_name").orEmpty(), it.str("comment", "body", "message").orEmpty(),
                    it.str("created_at").orEmpty())
            }
    }

    private suspend fun provider(slug: String) = api("content_providers/channels", SEARCH)
        .rows("content_providers").find { it.str("domain")?.trimEnd('/') == "$ORIGIN/$slug" }
        ?.obj("fanclub_site")

    internal suspend fun resolveLink(link: NicoChannelDeepLink, slug: String, cachedId: Long?, online: Boolean): Long? {
        val id = cachedId ?: if (online) provider(slug)?.num("id") else null
        if (id != null) when (link) {
            is NicoChannelDeepLink.Video -> sites[link.contentCode] = id
            is NicoChannelDeepLink.Article -> articleLinks[link.articleCode] = id to link.theme
            else -> Unit
        }
        return id
    }

    override suspend fun search(query: String, page: Int): SearchResults = coroutineScope {
        val link = query.toHttpUrlOrNull()
        if (link != null && link.scheme == "https" && link.host == "nicochannel.jp") {
            val parts = link.pathSegments
            if (parts.size == 3 && parts[1] == "video" && parts[2].matches(Regex("[A-Za-z0-9_-]+"))) {
                val channel = provider(parts[0])
                val id = channel?.num("id") ?: return@coroutineScope SearchResults(emptyList(), emptyList(), emptyList())
                val code = parts[2]
                sites[code] = id
                val summary = video(code).summary.copy(siteName = channel.str("fanclub_site_name"))
                return@coroutineScope SearchResults(emptyList(), listOf(summary), emptyList())
            }
        }
        val keyword = base.toHttpUrl().newBuilder().addQueryParameter("keyword", query).build().encodedQuery!!.substringAfter('=')
        val channels = async {
            api("$GROUP/all_fanclub_sites?keyword=$keyword&page=$page&per_page=20", SEARCH)
                .rows("nfc_fanclub_sites").map { it.channelSummary() }
        }
        val news = async { contents(page, 2, keyword) }
        val streams = async { contents(page, 1, keyword).map { rememberVideo(it, live = true) } }
        val videos = contents(page, 0, keyword).map { rememberVideo(it) }
        SearchResults(channels.await(), (streams.await() + videos).distinctBy { it.contentCode },
            news.await().map { rememberArticle(it) })
    }

    override suspend fun profile(): UserProfile {
        val token = auth?.accessToken()
        val data = api("$GROUP/fanclub_member_detail", AUTH)
        val detail = data["fanclub_member_detail"] as? JsonObject ?: data
        val row = detail["fanclub_member"] as? JsonObject ?: detail
        val id = requireNotNull(row.str("id", "fanclub_member_id"))
        if (token != null) member = token to id
        return UserProfile(id, row.str("nickname", "display_name", "name").orEmpty(), row.str("icon_url", "avatar_url"))
    }

    private suspend fun memberId(): String {
        val token = auth?.accessToken() ?: throw ApiException(401)
        return member?.takeIf { it.first == token }?.second ?: profile().id
    }

    override suspend fun notifications(page: Int): List<NotificationItem> {
        val news = api("platform_news?page=$page&per_page=20", PORTAL, 1L).rows("platform_news").mapNotNull {
            val id = it.str("id") ?: return@mapNotNull null
            NotificationItem(id, it.str("title").orEmpty(), it.obj("platform_news_category").str("category_name").orEmpty(),
                "$ORIGIN/portal/notification_detail?id=$id", it.str("public_start_at").orEmpty(), isRead = true)
        }.distinctBy { it.id }
        if (page != 1 || auth?.isSignedIn?.value != true) return news
        val alerts = try {
            api("v2/$GROUP/fanclub_members/${memberId()}/alert_badges", PORTAL)
                .rows("alert_badges", "notifications").mapNotNull {
                    val id = it.str("id") ?: return@mapNotNull null
                    NotificationItem("alert/$id", it.str("title").orEmpty(), it.str("body", "message").orEmpty(),
                        it.str("url"), it.str("created_at").orEmpty(), it.flag("is_read"))
                }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // A member endpoint failure must not hide public notices.
            emptyList()
        }
        return (news + alerts).distinctBy { it.id }.sortedByDescending { it.createdAt }
    }

    override suspend fun submit(mutation: PendingMutation) {
        val target = mutation.targetId
        val body = Json.parseToJsonElement(mutation.payloadJson).jsonObject
        suspend fun put(path: String, id: Long, payload: JsonObject = body, method: String = "PUT") {
            api(path, MUTATIONS, id, method, payload, mutation.idempotencyKey)
        }
        when (mutation.type) {
            MutationType.FOLLOW_CHANNEL -> put("fanclub_sites/$target/fanclub_members/${memberId()}/fanclub_member_follows", target.toLong())
            MutationType.WATCH_PROGRESS -> put("video_pages/$target/fanclub_member/${memberId()}/user_video_play_histories",
                site(target), buildJsonObject { put("playback_time", requireNotNull(body.num("positionMs")) / 1000.0) })
            MutationType.POST_VIDEO_COMMENT -> messaging.send(target, requireNotNull(body.str("message")),
                body.num("playbackTimeMs", "playback_time_ms") ?: 0, mutation.idempotencyKey)
            MutationType.POST_ARTICLE_COMMENT -> {
                val item = resolveArticle(target)
                put("articles/${item.id}/fanclub_members/${memberId()}/article_comments", item.siteId,
                    buildJsonObject { put("comment", requireNotNull(body.str("body", "comment"))) }, "POST")
            }
            MutationType.LIKE_VIDEO, MutationType.BOOKMARK_ARTICLE -> {
                if (auth?.accessToken() == null) return
                try {
                    if (mutation.type == MutationType.LIKE_VIDEO) put("video_pages/$target/likes", site(target))
                    else put("articles/$target/bookmarks", knownArticle(target)?.siteId ?: 1)
                } catch (e: ApiException) {
                    if (e.status !in setOf(400, 404, 405, 422, 501)) throw e
                }
            }
        }
    }
}

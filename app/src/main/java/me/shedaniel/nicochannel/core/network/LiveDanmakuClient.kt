package me.shedaniel.nicochannel.core.network

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import me.shedaniel.nicochannel.core.model.TelemetryCategory
import me.shedaniel.nicochannel.feature.player.*
import okhttp3.*
import java.io.IOException
import java.time.Instant
import java.util.Base64

internal class CommentAccess(val token: String, group: String?, val modern: Boolean) {
    // The group is routing metadata only. Sheeta validates the token on every request.
    private val claims = runCatching {
        val payload = Base64.getUrlDecoder().decode(token.split('.')[1]).decodeToString()
        Json.parseToJsonElement(payload).jsonObject
    }.getOrNull()
    val groupId = group ?: requireNotNull(claims?.str("video_id"))
    val expiresAtSeconds = claims?.num("exp") ?: 0L
}

internal class Messaging(
    val client: OkHttpClient,
    private val httpBase: String?,
    private val socketBase: String?,
    private val access: suspend (String) -> CommentAccess,
) {
    private suspend fun request(
        credentials: CommentAccess, path: String, key: String? = null,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): JsonElement {
        val host = httpBase ?: if (credentials.modern) "https://api.messaging.sheeta.com" else "https://comm-api.sheeta.com"
        val payload = buildJsonObject {
            put(if (path == "ws-token") "access_token" else "token", credentials.token)
            put("group_id", credentials.groupId)
            fields()
        }
        return client.jsonElement(Request.Builder().url(host.trimEnd('/') + "/" + path)
            .category(if (key == null) TelemetryCategory.COMMENTS else TelemetryCategory.MUTATIONS)
            .header("Origin", ORIGIN).header("Referer", "$ORIGIN/")
            .apply { key?.let { header("Idempotency-Key", it) } }
            .post(payload.body()).build())
    }

    suspend fun history(code: String, fromMs: Long, toMs: Long): List<DanmakuComment> {
        val credentials = access(code)
        // Sheeta rejects decimal query values. Inclusive integer bounds also keep comments at 0s.
        suspend fun page(first: Long, last: Long): List<DanmakuComment> {
            val path = "messages.history?limit=120&oldest_playback_time=$first" +
                "&latest_playback_time=$last&inclusive=true"
            val rows = when (val result = request(credentials, path)) {
                is JsonArray -> result.filterIsInstance<JsonObject>()
                else -> result.jsonObject.rows("messages", "comments", "list", "data")
            }
            // A full page can silently omit earlier messages. Split only dense ranges.
            if (rows.size == 120 && first < last) {
                val middle = first + (last - first) / 2
                return page(first, middle) + page(middle + 1, last)
            }
            return rows.mapNotNull { it.comment() }
        }
        return page(fromMs / 1000, (toMs + 999) / 1000)
            .filter { it.playbackTimeMs in fromMs..toMs }.distinctBy { it.id }.sortedBy { it.playbackTimeMs }
    }

    suspend fun send(code: String, message: String, timeMs: Long, key: String) {
        request(access(code), "messages.send", key) {
            put("message", message)
            put("playback_time", timeMs / 1000.0)
        }
    }

    suspend fun socketRequest(code: String): Request {
        val credentials = access(code)
        val host = socketBase ?: if (credentials.modern) "wss://api.messaging.sheeta.com" else "wss://comm-ws.sheeta.com"
        val token = try {
            request(credentials, "ws-token").jsonObject.str("ws_token", "token", "access_token")
        } catch (e: ApiException) {
            if (e.status != 404 && e.status != 405) throw e
            null
        }
        return Request.Builder().url(host).category(TelemetryCategory.COMMENTS)
            .header("Origin", ORIGIN).header("Authorization", "Bearer ${token ?: credentials.token}")
            .header("X-Group-Id", credentials.groupId).build()
    }
}

private fun JsonObject.comment(): DanmakuComment? {
    val text = str("message", "text", "body") ?: return null
    val time = num("playback_time_ms") ?: ((str("playback_time")?.toDoubleOrNull() ?: 0.0) * 1000).toLong()
    val date = num("created_at_ms") ?: num("created_at")?.let { if (it < 10_000_000_000L) it * 1000 else it }
        ?: str("created_at")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0
    val position = when (str("position")?.lowercase()) {
        "top", "ue" -> DanmakuPosition.TOP
        "bottom", "shita" -> DanmakuPosition.BOTTOM
        else -> DanmakuPosition.SCROLL
    }
    return DanmakuComment(str("idempotency_key", "id", "message_id") ?: "$date-$time-$text", time, text, date,
        str("user_id", "sender_id"), position, str("color_hex", "color") ?: "#FFFFFF", flag("is_self"))
}

class LiveDanmakuClient internal constructor(private val messaging: Messaging) {
    fun comments(contentCode: String): Flow<DanmakuComment> = callbackFlow {
        val request = messaging.socketRequest(contentCode)
        // OkHttp skips network interceptors when upgrading to a WebSocket.
        val telemetry = messaging.client.networkInterceptors.filterIsInstance<TelemetryInterceptor>()
            .firstOrNull()?.telemetry
        telemetry?.record(TelemetryCategory.COMMENTS, 0)
        val socket = messaging.client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                telemetry?.add(TelemetryCategory.COMMENTS, 0, text.toByteArray().size.toLong())
                val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                val data = root["data"] as? JsonObject ?: root
                val items = data.rows("messages").ifEmpty { listOf(data["message"] as? JsonObject ?: data) }
                items.mapNotNull { it.comment() }.forEach { trySend(it) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                close(IOException("Comment socket closed ($code)"))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close(t) }
        })
        awaitClose { socket.cancel() }
    }.retryWhen { cause, attempt ->
        if (cause !is IOException || cause is ApiException && cause.status in listOf(401, 403, 404)) false
        else {
            delay((1000L shl attempt.coerceAtMost(5).toInt()).coerceAtMost(30_000))
            true
        }
    }
}

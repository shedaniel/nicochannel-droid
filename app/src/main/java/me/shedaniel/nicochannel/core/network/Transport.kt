package me.shedaniel.nicochannel.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import me.shedaniel.nicochannel.core.model.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.*
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resumeWithException

class DefaultNetworkTelemetry : NetworkTelemetry {
    private val state = MutableStateFlow(TelemetrySnapshot())
    override val snapshot = state.asStateFlow()

    override fun record(category: TelemetryCategory, bytes: Long) = add(category, 1, bytes)

    internal fun add(category: TelemetryCategory, count: Long, bytes: Long) {
        state.update {
            TelemetrySnapshot(
                it.counts + (category to (it.counts.getOrDefault(category, 0) + count)),
                it.bytes + (category to (it.bytes.getOrDefault(category, 0) + bytes)),
            )
        }
    }

    override fun reset() { state.value = TelemetrySnapshot() }
}

// Install as a network interceptor so cache hits cost nothing and gzip is measured on the wire.
class TelemetryInterceptor(internal val telemetry: DefaultNetworkTelemetry) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val category = request.tag(TelemetryCategory::class.java) ?: TelemetryCategory.IMAGES
        telemetry.record(category, 0)
        val counted = request.body?.let { body ->
            request.newBuilder().method(request.method, object : RequestBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun isOneShot() = body.isOneShot()
                override fun writeTo(sink: BufferedSink) {
                    val counter = object : ForwardingSink(sink) {
                        override fun write(source: Buffer, byteCount: Long) {
                            super.write(source, byteCount)
                            telemetry.add(category, 0, byteCount)
                        }
                    }.buffer()
                    body.writeTo(counter)
                    counter.emit()
                }
            }).build()
        } ?: request
        val response = chain.proceed(counted)
        val body = response.body ?: return response
        val source = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long =
                super.read(sink, byteCount).also { if (it > 0) telemetry.add(category, 0, it) }
        }.buffer()
        return response.newBuilder().body(source.asResponseBody(body.contentType(), body.contentLength())).build()
    }
}

fun networkHttpClient(
    cacheDir: File? = null,
    telemetry: DefaultNetworkTelemetry = DefaultNetworkTelemetry(),
): OkHttpClient = OkHttpClient.Builder()
    .apply { cacheDir?.let { cache(Cache(File(it, "nico-http"), 25L * 1024 * 1024)) } }
    .addInterceptor { chain ->
        val request = chain.request()
        val tagged = if (request.tag(TelemetryCategory::class.java) != null) request
            else request.newBuilder().category(TelemetryCategory.IMAGES).build()
        chain.proceed(tagged)
    }
    .addNetworkInterceptor(TelemetryInterceptor(telemetry))
    .build()

class RequestCoalescer<T> {
    private val active = ConcurrentHashMap<String, CompletableDeferred<T>>()

    suspend fun execute(key: String, fetch: suspend () -> T): T {
        val result = CompletableDeferred<T>()
        active.putIfAbsent(key, result)?.let { return it.await() }
        try {
            return fetch().also { result.complete(it) }
        } catch (failure: Throwable) {
            result.completeExceptionally(failure)
            throw failure
        } finally {
            active.remove(key, result)
        }
    }
}

class ApiException(val status: Int, val errorCode: String? = null) : IOException("HTTP $status")

internal fun Request.Builder.category(value: TelemetryCategory) = tag(TelemetryCategory::class.java, value)

internal suspend fun OkHttpClient.json(request: Request, cookies: MutableList<String>? = null): JsonObject =
    jsonElement(request, cookies).jsonObject

// Propagate the download category across detail, membership, session and comment requests.
internal object DownloadTraffic : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    object Key : kotlin.coroutines.CoroutineContext.Key<DownloadTraffic>
}

internal suspend fun OkHttpClient.jsonElement(request: Request, cookies: MutableList<String>? = null): JsonElement = suspendCancellableCoroutine { pending ->
    val call = newCall(if (pending.context[DownloadTraffic.Key] != null)
        request.newBuilder().category(TelemetryCategory.DOWNLOADS).build() else request)
    pending.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = pending.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) {
            pending.resumeWith(runCatching {
                response.use {
                    val text = it.body?.string().orEmpty()
                    if (!it.isSuccessful) {
                        val error = runCatching { Json.parseToJsonElement(text).jsonObject.str("error") }.getOrNull()
                        throw ApiException(it.code, error)
                    }
                    it.headers("Set-Cookie").forEach { header ->
                        val pair = header.substringBefore(';').trim()
                        if (pair.indexOf('=') > 0) cookies?.add(pair)
                    }
                    val root = if (text.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(text)
                    (root as? JsonObject)?.get("data") as? JsonObject ?: root
                }
            })
        }
    })
}

internal fun JsonObject.str(vararg keys: String) =
    keys.firstNotNullOfOrNull { (get(it) as? JsonPrimitive)?.contentOrNull }
internal fun JsonObject.num(vararg keys: String) = str(*keys)?.toLongOrNull()
internal fun JsonObject.flag(vararg keys: String) = str(*keys) in listOf("true", "1")
internal fun JsonObject.obj(vararg keys: String) =
    keys.firstNotNullOfOrNull { get(it) as? JsonObject } ?: JsonObject(emptyMap())
internal fun JsonObject.rows(vararg keys: String): List<JsonObject> {
    val value = keys.firstNotNullOfOrNull { get(it)?.takeUnless { v -> v is JsonNull } }
    return ((value as? JsonObject)?.get("list") ?: value)
        .let { it as? JsonArray }?.filterIsInstance<JsonObject>().orEmpty()
}

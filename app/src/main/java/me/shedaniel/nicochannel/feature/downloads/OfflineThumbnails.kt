package me.shedaniel.nicochannel.feature.downloads

import android.content.Context
import android.net.Uri
import coil3.SingletonImageLoader
import kotlinx.coroutines.*
import me.shedaniel.nicochannel.core.model.TelemetryCategory
import me.shedaniel.nicochannel.core.network.category
import okhttp3.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import kotlin.coroutines.resume

internal class OfflineThumbnails(private val context: Context) {
    private val directory get() = File(context.filesDir, "offline_thumbs")
    private fun file(code: String) = File(directory, "${Uri.encode(code)}.img")

    suspend fun save(code: String, url: String?, client: OkHttpClient) = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank() || file(code).isFile) return@withContext
        try {
            val request = Request.Builder().url(url).category(TelemetryCategory.DOWNLOADS).build()
            val bytes = suspendCancellableCoroutine<ByteArray?> { pending ->
                val call = client.newCall(request)
                pending.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = pending.resume(null)
                    override fun onResponse(call: Call, response: Response) {
                        val data = try {
                            response.use {
                                val source = it.body?.source()
                                if (it.isSuccessful && source != null && !source.request(MAX_BYTES + 1))
                                    source.readByteArray() else null
                            }
                        } catch (_: IOException) { null }
                        pending.resume(data)
                    }
                })
            }
            if (bytes == null || bytes.isEmpty()) return@withContext
            directory.mkdirs()
            val temp = File.createTempFile("thumb", ".tmp", directory)
            try {
                temp.writeBytes(bytes)
                ensureActive()
                Files.move(temp.toPath(), file(code).toPath(), ATOMIC_MOVE)
            } finally {
                temp.delete()
            }
        } catch (_: IOException) {
            // Artwork is optional, even if storage is full.
        } catch (_: IllegalArgumentException) {
            // Ignore malformed thumbnail URLs.
        }
        Unit
    }

    suspend fun remove(code: String) = withContext(Dispatchers.IO) { file(code).delete() }
    suspend fun clear() = withContext(Dispatchers.IO) { directory.deleteRecursively() }

    // Older downloads only have Coil's URL-keyed cache entry. Never enqueue an image request.
    suspend fun localModel(code: String, url: String?): Any? = withContext(Dispatchers.IO) {
        file(code).takeIf { it.isFile } ?: cachedBytes(url)
    }

    suspend fun artwork(code: String, url: String?): ByteArray? = withContext(Dispatchers.IO) {
        read(file(code)) ?: cachedBytes(url)
    }

    private fun cachedBytes(url: String?): ByteArray? {
        if (url.isNullOrBlank()) return null
        return try {
            SingletonImageLoader.get(context).diskCache?.openSnapshot(url)?.use { read(it.data.toFile()) }
        } catch (_: IOException) { null }
    }

    private fun read(file: File) = try {
        if (file.length() in 1..MAX_BYTES) file.readBytes() else null
    } catch (_: IOException) { null }

    private companion object {
        const val MAX_BYTES = 5L * 1024 * 1024
    }
}

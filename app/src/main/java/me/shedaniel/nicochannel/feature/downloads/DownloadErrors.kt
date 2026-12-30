@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package me.shedaniel.nicochannel.feature.downloads

import android.content.Context
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.offline.Download
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.network.ApiException
import me.shedaniel.nicochannel.core.network.MemberLockedException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

internal class AudioOnlyUnsupportedException : IOException()

internal fun describeDownloadError(
    context: Context, error: Throwable?, failureReason: Int = Download.FAILURE_REASON_NONE,
): String {
    if (error == null) return context.getString(R.string.download_error_reason, failureReason)
    val causes = generateSequence(error) { it.cause }.take(16).toList()
    for (cause in causes) {
        val message = when (cause) {
            is MemberLockedException -> R.string.download_error_member
            is AudioOnlyUnsupportedException -> R.string.download_error_audio
            is SocketTimeoutException -> R.string.download_error_timeout
            is UnknownHostException, is ConnectException -> R.string.download_error_network
            is HttpDataSource.InvalidResponseCodeException, is ApiException -> {
                val status = if (cause is ApiException) cause.status
                    else (cause as HttpDataSource.InvalidResponseCodeException).responseCode
                return context.getString(when (status) {
                    401, 403 -> R.string.download_error_denied
                    404 -> R.string.download_error_missing
                    429 -> R.string.download_error_limit
                    else -> R.string.download_error_http
                }, status)
            }
            is IOException -> if (cause.message.orEmpty().contains("ENOSPC", true) ||
                cause.message.orEmpty().contains("no space", true)) R.string.download_error_storage else continue
            else -> continue
        }
        return context.getString(message)
    }
    val cause = causes.last()
    // Signed playlist URLs must not be persisted in UI diagnostics.
    val detail = cause.message.orEmpty().replace(Regex("""https?://\S+"""), "[URL]")
        .replace(Regex("""\s+"""), " ").trim()
    val name = cause.javaClass.simpleName.ifBlank { cause.javaClass.name }
    val text = if (detail.isEmpty()) name else "$name: $detail"
    return context.getString(R.string.download_failed, if (text.length > 160) text.take(159) + "…" else text)
}

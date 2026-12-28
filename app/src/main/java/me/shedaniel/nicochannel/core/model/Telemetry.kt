package me.shedaniel.nicochannel.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class TelemetryCategory {
    PORTAL, CHANNEL, VIDEO_DETAIL, PLAYBACK_SESSION, COMMENTS, ARTICLES, SEARCH, AUTH, MUTATIONS, IMAGES, DOWNLOADS,
}

@Serializable
data class TelemetrySnapshot(
    val counts: Map<TelemetryCategory, Long> = emptyMap(),
    val bytes: Map<TelemetryCategory, Long> = emptyMap(),
) {
    val totalRequests: Long get() = counts.values.sum()
    val totalBytes: Long get() = bytes.values.sum()
}

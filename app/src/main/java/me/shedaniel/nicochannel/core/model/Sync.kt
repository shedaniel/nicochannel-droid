package me.shedaniel.nicochannel.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class SyncStatus {
    IDLE, SYNCING, OFFLINE, PENDING_UPLOADS, ERROR,
}

@Serializable
enum class ConnectionState {
    WIFI, CELLULAR, ROAMING, OFFLINE,
}

@Serializable
enum class MutationType {
    FOLLOW_CHANNEL, LIKE_VIDEO, BOOKMARK_ARTICLE, WATCH_PROGRESS, POST_VIDEO_COMMENT, POST_ARTICLE_COMMENT,
}

@Serializable
data class PendingMutation(
    val id: String,
    val idempotencyKey: String,
    val type: MutationType,
    val targetId: String,
    val payloadJson: String,
    val createdAtEpochMs: Long,
    val attemptCount: Int = 0,
    val nextAttemptAtEpochMs: Long = createdAtEpochMs,
    val lastError: String? = null,
)

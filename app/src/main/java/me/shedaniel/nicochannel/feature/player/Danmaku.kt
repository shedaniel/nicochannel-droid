package me.shedaniel.nicochannel.feature.player

import kotlinx.serialization.Serializable

@Serializable
enum class DanmakuPosition {
    SCROLL, TOP, BOTTOM,
}

@Serializable
data class DanmakuComment(
    val id: String,
    val playbackTimeMs: Long,
    val message: String,
    val createdAtEpochMs: Long,
    val userId: String? = null,
    val position: DanmakuPosition,
    val colorHex: String,
    val isSelf: Boolean = false,
    val isPending: Boolean = false,
)

@Serializable
data class DanmakuSettings(
    val enabled: Boolean = true,
    val opacity: Float = 0.9f,
    val speed: Float = 1f,
    val fontScale: Float = 1f,
)

@Serializable
data class PlayerLaunchRequest(
    val contentCode: String,
    val startPositionMs: Long? = null,
    val downloadEpochMs: Long? = null,
)

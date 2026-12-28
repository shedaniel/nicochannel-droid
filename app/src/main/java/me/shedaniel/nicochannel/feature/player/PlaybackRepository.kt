package me.shedaniel.nicochannel.feature.player

import kotlinx.coroutines.flow.Flow
import me.shedaniel.nicochannel.core.model.PlaybackStream

data class PlayerState(
    val contentCode: String? = null,
    val positionMs: Long = 0,
    val bufferedPositionMs: Long = 0,
    val durationMs: Long? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isLive: Boolean = false,
    val danmaku: DanmakuSettings = DanmakuSettings(),
)

interface PlaybackRepository {
    suspend fun videoPageUrl(siteId: Long, code: String): String
    suspend fun stream(contentCode: String): PlaybackStream
    fun comments(contentCode: String, fromMs: Long, toMs: Long, livePosition: (() -> Long)? = null): Flow<List<DanmakuComment>>
    suspend fun postComment(contentCode: String, comment: DanmakuComment)
    suspend fun saveProgress(contentCode: String, positionMs: Long)
}

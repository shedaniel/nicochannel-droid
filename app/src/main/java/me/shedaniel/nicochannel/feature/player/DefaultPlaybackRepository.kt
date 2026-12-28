package me.shedaniel.nicochannel.feature.player

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.shedaniel.nicochannel.core.data.MutationQueue
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.NicoChannelApiClient

class DefaultPlaybackRepository(
    context: Context,
    private val api: NicoChannelApiClient,
    private val queue: MutationQueue,
    private val updateLocalProgress: (suspend (String, Long) -> Unit)? = null,
) : PlaybackRepository {
    private val progress = context.applicationContext.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val pending = MutableStateFlow<Map<String, List<DanmakuComment>>>(emptyMap())

    override suspend fun stream(contentCode: String) = api.playbackStream(contentCode)

    override fun comments(contentCode: String, fromMs: Long, toMs: Long): Flow<List<DanmakuComment>> {
        val remote = flow {
            val result = api.videoComments(contentCode, fromMs, toMs)
            val ids = result.mapTo(hashSetOf()) { it.id }
            pending.update { all ->
                all + (contentCode to all[contentCode].orEmpty().filterNot { it.id in ids })
            }
            emit(result.distinctBy { it.id })
        }
        return combine(remote, pending) { received, all ->
            (received + all[contentCode].orEmpty().filter { it.playbackTimeMs in fromMs..toMs })
                .distinctBy { it.id }.sortedBy { it.playbackTimeMs }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    override suspend fun postComment(contentCode: String, comment: DanmakuComment) {
        val optimistic = comment.copy(isSelf = true, isPending = true)
        pending.update { it + (contentCode to (it[contentCode].orEmpty() + optimistic)) }
        try {
            enqueue(contentCode, MutationType.POST_VIDEO_COMMENT, Json.encodeToString(optimistic), comment.id)
        } catch (failure: Exception) {
            pending.update { it + (contentCode to (it[contentCode].orEmpty() - optimistic)) }
            throw failure
        }
    }

    fun resumePosition(contentCode: String): Long? =
        progress.getLong(contentCode, -1).takeIf { it >= 0 }

    override suspend fun saveProgress(contentCode: String, positionMs: Long) {
        progress.edit().putLong(contentCode, positionMs).apply()
        updateLocalProgress?.invoke(contentCode, positionMs)
        enqueue(contentCode, MutationType.WATCH_PROGRESS, Json.encodeToString(mapOf("positionMs" to positionMs)))
    }

    private suspend fun enqueue(
        code: String, type: MutationType, payload: String, id: String = UUID.randomUUID().toString(),
    ) = queue.enqueue(PendingMutation(id, id, type, code, payload, System.currentTimeMillis()))
}

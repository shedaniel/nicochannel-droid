package me.shedaniel.nicochannel.core.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.model.MutationType.*
import me.shedaniel.nicochannel.feature.player.DanmakuComment
import java.time.Instant

@Entity(primaryKeys = ["id"], indices = [Index("nextAttemptAtEpochMs"), Index("type", "targetId")])
data class PendingMutationEntity(@Embedded val mutation: PendingMutation)

// Keep keys after completion, without retaining comment text or other payloads.
@Entity data class MutationReceipt(@PrimaryKey val idempotencyKey: String)

// An overlay is shared by detail, feed and search results, even for writes before the first fetch.
@Entity(primaryKeys = ["type", "targetId"])
data class LocalState(
    val type: MutationType,
    val targetId: String,
    val value: Long,
    val localUpdatedAtEpochMs: Long,
    val acknowledgedAtEpochMs: Long? = null,
)

@Dao
interface MutationDao {
    @Query("DELETE FROM PendingMutationEntity") suspend fun clearPending()
    @Query("DELETE FROM LocalState") suspend fun clearStates()
    @Query("DELETE FROM MutationReceipt") suspend fun clearReceipts()
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun claim(receipt: MutationReceipt): Long
    @Insert suspend fun insert(row: PendingMutationEntity)
    @Upsert suspend fun saveState(row: LocalState)
    @Query("SELECT * FROM LocalState") fun states(): Flow<List<LocalState>>
    @Query("SELECT * FROM LocalState WHERE type=:type AND targetId=:target")
    suspend fun state(type: MutationType, target: String): LocalState?
    @Query("DELETE FROM LocalState WHERE type=:type AND targetId IN (:targets) AND acknowledgedAtEpochMs < :started")
    suspend fun retire(type: MutationType, targets: List<String>, started: Long)
    @Query("DELETE FROM LocalState WHERE type=:type AND targetId=:target")
    suspend fun retireRejected(type: MutationType, target: String)
    @Query("DELETE FROM LocalState WHERE acknowledgedAtEpochMs IS NOT NULL") suspend fun clearSynced()
    @Query("DELETE FROM PendingMutationEntity WHERE type=:type AND targetId=:target")
    suspend fun supersede(type: MutationType, target: String)
    @Query("SELECT * FROM PendingMutationEntity WHERE id=:id") suspend fun get(id: String): PendingMutationEntity?
    @Query("SELECT COUNT(*) FROM PendingMutationEntity") fun count(): Flow<Int>
    @Query("SELECT MIN(nextAttemptAtEpochMs) FROM PendingMutationEntity") suspend fun nextDue(): Long?
    @Query("SELECT * FROM PendingMutationEntity WHERE nextAttemptAtEpochMs<=:now ORDER BY nextAttemptAtEpochMs,rowid LIMIT :limit")
    suspend fun due(now: Long, limit: Int): List<PendingMutationEntity>
    @Query("DELETE FROM PendingMutationEntity WHERE id=:id") suspend fun delete(id: String)
    @Query("UPDATE PendingMutationEntity SET attemptCount=attemptCount+1,nextAttemptAtEpochMs=:next,lastError=:error WHERE id=:id")
    suspend fun retry(id: String, next: Long, error: String?)
    @Query("UPDATE ArticleCommentEntity SET isPending=0 WHERE code=:code AND id=:key")
    suspend fun confirmArticle(code: String, key: String)
    @Query("UPDATE DanmakuCommentEntity SET isPending=0 WHERE code=:code AND id=:key")
    suspend fun confirmVideo(code: String, key: String)
    @Query("DELETE FROM ArticleCommentEntity WHERE code=:code AND id=:key AND isPending=1")
    suspend fun rejectArticle(code: String, key: String)
    @Query("DELETE FROM DanmakuCommentEntity WHERE code=:code AND id=:key AND isPending=1")
    suspend fun rejectVideo(code: String, key: String)
}

internal fun interface TransactionRunner {
    suspend fun run(block: suspend () -> Unit)
}

class RoomMutationQueue internal constructor(
    internal val dao: MutationDao,
    private val cache: CacheDao,
    private val transaction: TransactionRunner,
    private val schedule: (Long) -> Unit,
    private val clock: () -> Long,
    private val selfLabel: String,
) : MutationQueue {
    constructor(database: NicoChannelDatabase, selfLabel: String, schedule: (Long) -> Unit, clock: () -> Long = System::currentTimeMillis) :
        this(database.mutations(), database.cache(), TransactionRunner { database.withTransaction(it) }, schedule, clock, selfLabel)

    @Volatile internal var generation = 0L
        private set

    @Volatile internal var changingAccount = false
        private set

    internal suspend fun changeAccount(block: suspend () -> Unit) {
        changingAccount = true
        generation++
        try {
            block()
        } finally {
            generation++
            changingAccount = false
        }
    }

    internal suspend fun resetAccount() {
        dao.clearPending()
        dao.clearStates()
        dao.clearReceipts()
    }

    override val pendingCount = dao.count().distinctUntilChanged()

    override suspend fun enqueue(mutation: PendingMutation) {
        val account = generation
        var inserted = false
        transaction.run {
            if (changingAccount || account != generation) return@run
            val key = mutation.idempotencyKey
            if (dao.claim(MutationReceipt(key)) == -1L) return@run
            val target = mutation.targetId
            when (mutation.type) {
                POST_ARTICLE_COMMENT -> {
                    val comment = ArticleComment(key, selfLabel, mutation.payloadJson.decode<ArticlePayload>().body,
                        Instant.ofEpochMilli(mutation.createdAtEpochMs).toString())
                    cache.addComments(listOf(ArticleCommentEntity(target, key, comment.json(), true)))
                }
                POST_VIDEO_COMMENT -> {
                    val comment = mutation.payloadJson.decode<DanmakuComment>().copy(id = key, isSelf = true, isPending = false)
                    cache.addDanmaku(listOf(DanmakuCommentEntity(target, key, comment.playbackTimeMs, comment.json(), true)))
                }
                else -> {
                    val state = mutation.localState()
                    val previous = dao.state(mutation.type, target)
                    if (previous != null && previous.localUpdatedAtEpochMs > state.localUpdatedAtEpochMs) return@run
                    dao.supersede(mutation.type, target)
                    dao.saveState(state)
                }
            }
            dao.insert(PendingMutationEntity(mutation))
            inserted = true
        }
        if (inserted) schedule(mutation.nextAttemptAtEpochMs)
    }

    override suspend fun isPending(id: String) = dao.get(id) != null
    override suspend fun due(nowEpochMs: Long, limit: Int) = dao.due(nowEpochMs, limit).map { it.mutation }

    override suspend fun remove(id: String) = finish(id, true)
    override suspend fun reject(id: String) = finish(id, false)

    private suspend fun finish(id: String, success: Boolean) = transaction.run {
        // A newer write may have superseded this request while it was in flight.
        val mutation = dao.get(id)?.mutation ?: return@run
        val target = mutation.targetId
        val key = mutation.idempotencyKey
        when (mutation.type) {
            POST_ARTICLE_COMMENT -> if (success) dao.confirmArticle(target, key) else dao.rejectArticle(target, key)
            POST_VIDEO_COMMENT -> if (success) dao.confirmVideo(target, key) else dao.rejectVideo(target, key)
            else -> if (success) {
                dao.saveState(mutation.localState().copy(acknowledgedAtEpochMs = clock()))
            } else dao.retireRejected(mutation.type, target)
        }
        dao.delete(id)
    }

    override suspend fun reschedule(id: String, nextAttemptAtEpochMs: Long, error: String?) {
        dao.retry(id, nextAttemptAtEpochMs, error)
        schedule(nextAttemptAtEpochMs)
    }
}

@kotlinx.serialization.Serializable
internal data class ArticlePayload(val body: String)

private fun PendingMutation.localState(): LocalState {
    val fields = payloadJson.decode<kotlinx.serialization.json.JsonObject>()
    val field = when (type) {
        FOLLOW_CHANNEL -> "following"
        LIKE_VIDEO -> "liked"
        BOOKMARK_ARTICLE -> "bookmarked"
        WATCH_PROGRESS -> "positionMs"
        else -> error("Append mutations have no state")
    }
    val raw = fields.getValue(field).toString()
    val value = if (type == WATCH_PROGRESS) raw.toLong() else if (raw.toBooleanStrict()) 1L else 0L
    return LocalState(type, targetId, value, createdAtEpochMs)
}

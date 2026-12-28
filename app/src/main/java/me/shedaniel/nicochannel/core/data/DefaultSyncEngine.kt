package me.shedaniel.nicochannel.core.data

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.NetworkMonitor
import me.shedaniel.nicochannel.core.network.NicoChannelApiClient
import kotlin.random.Random
import java.util.logging.Logger

class BackoffPolicyCalculator(
    private val baseDelayMs: Long = 2_000,
    private val maxDelayMs: Long = 600_000,
    private val jitterFactor: Double = 0.25,
    private val random: () -> Double = Random.Default::nextDouble,
) {
    init {
        require(baseDelayMs in 1..maxDelayMs && jitterFactor >= 0 && jitterFactor < 1)
    }

    fun delayMs(attempt: Int): Long {
        require(attempt > 0)
        val capped = Math.scalb(baseDelayMs.toDouble(), attempt - 1).coerceAtMost(maxDelayMs.toDouble())
        return (capped * (1 + (2 * random() - 1) * jitterFactor)).toLong().coerceAtLeast(1)
    }
}

class DefaultSyncEngine(
    private val queue: MutationQueue,
    private val api: NicoChannelApiClient,
    private val network: NetworkMonitor,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val backoff: BackoffPolicyCalculator = BackoffPolicyCalculator(),
    private val httpStatus: (Exception) -> Int? = { it.message?.removePrefix("HTTP ")?.toIntOrNull() },
) : SyncEngine {
    private val lock = Mutex()
    private val active = MutableStateFlow(false)
    private val lastError = MutableStateFlow<String?>(null)
    internal val online get() = network.connectionState.value != ConnectionState.OFFLINE

    override val status = combine(network.connectionState, active, queue.pendingCount, lastError) {
        connection, syncing, pending, error ->
        when {
            connection == ConnectionState.OFFLINE -> SyncStatus.OFFLINE
            syncing -> SyncStatus.SYNCING
            error != null -> SyncStatus.ERROR
            pending > 0 -> SyncStatus.PENDING_UPLOADS
            else -> SyncStatus.IDLE
        }
    }.stateIn(scope, SharingStarted.Eagerly, if (online) SyncStatus.IDLE else SyncStatus.OFFLINE)

    init {
        // A persisted backlog also drains on a cold start. No timers or idle network work.
        scope.launch {
            combine(network.connectionState, queue.pendingCount) { state, count ->
                state != ConnectionState.OFFLINE && count > 0
            }.distinctUntilChanged().filter { it }.collect { sync() }
        }
    }

    internal suspend fun changeAccount(block: suspend () -> Unit) = lock.withLock {
        block()
        lastError.value = null
    }

    override suspend fun sync() = lock.withLock {
        if (!online) return@withLock
        val cutoff = clock()
        var batch = queue.due(cutoff, 50)
        if (batch.isEmpty()) return@withLock
        active.value = true
        lastError.value = null
        try {
            while (online && batch.isNotEmpty()) {
                for (mutation in batch) {
                    if (!online) break
                    if (!queue.isPending(mutation.id)) continue
                    try {
                        api.submit(mutation)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        val code = httpStatus(failure)
                        val reason = code?.let { "HTTP $it" } ?: failure.javaClass.simpleName
                        lastError.value = reason
                        if (code != null && code in 400..499 && code !in listOf(401, 408, 429)) {
                            Logger.getLogger("NicoChannel").warning("Rejected ${mutation.type} ($reason)")
                            queue.reject(mutation.id)
                        } else {
                            val next = clock() + backoff.delayMs(mutation.attemptCount + 1)
                            queue.reschedule(mutation.id, next, reason)
                        }
                        continue
                    }
                    queue.remove(mutation.id)
                }
                batch = queue.due(cutoff, 50)
            }
        } finally {
            active.value = false
        }
    }
}

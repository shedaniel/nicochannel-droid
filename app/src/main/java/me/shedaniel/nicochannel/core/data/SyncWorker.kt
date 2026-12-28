package me.shedaniel.nicochannel.core.data

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import me.shedaniel.nicochannel.NicoChannelApplication
import me.shedaniel.nicochannel.core.model.SyncStatus
import java.util.concurrent.TimeUnit

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val engine = (applicationContext as NicoChannelApplication).container.syncEngine ?: return Result.retry()
        return try {
            engine.sync()
            val offline = if (engine is DefaultSyncEngine) !engine.online else engine.status.value == SyncStatus.OFFLINE
            if (offline) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun schedule(context: Context, dueAtEpochMs: Long) {
            val delay = (dueAtEpochMs - System.currentTimeMillis()).coerceAtLeast(0)
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()
            // Fresh uploads must never wait behind a long retry.
            val name = if (delay == 0L) "nico-upload" else "nico-retry-$dueAtEpochMs"
            val policy = if (delay == 0L) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork(name, policy, request)
        }
    }
}

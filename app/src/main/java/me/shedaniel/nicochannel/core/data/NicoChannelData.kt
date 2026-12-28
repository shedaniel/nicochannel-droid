package me.shedaniel.nicochannel.core.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.shedaniel.nicochannel.core.network.NetworkMonitor
import me.shedaniel.nicochannel.core.network.NicoChannelApiClient

/** Create once in the application container. Expose the same engine to SyncWorker and the UI. */
class NicoChannelData(
    context: Context,
    api: NicoChannelApiClient,
    network: NetworkMonitor,
    applicationScope: CoroutineScope,
) {
    private val app = context.applicationContext
    val database = NicoChannelDatabase.create(app)
    val settings = DataStoreSettingsRepository(app)
    val queue = RoomMutationQueue(database, schedule = { SyncWorker.schedule(app, it) })
    val repository = LocalFirstNicoChannelRepository(database, api, queue, network, settings)
    val syncEngine = DefaultSyncEngine(queue, api, network, applicationScope)

    init {
        // Recover a process death between committing a mutation and scheduling its work.
        applicationScope.launch {
            database.mutations().nextDue()?.let { SyncWorker.schedule(app, it) }
        }
    }
}

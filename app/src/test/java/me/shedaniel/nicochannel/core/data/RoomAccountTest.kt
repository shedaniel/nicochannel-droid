package me.shedaniel.nicochannel.core.data

import androidx.room.Room
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.DefaultNicoChannelApiClient
import me.shedaniel.nicochannel.core.network.NetworkMonitor
import me.shedaniel.nicochannel.feature.player.DanmakuComment
import me.shedaniel.nicochannel.feature.player.DanmakuPosition
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomAccountTest {
    @Test fun differentServerIdsReconcileOnceAndAccountResetPurgesPrivateRows() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(app, NicoChannelDatabase::class.java).build()
        try {
            val queue = RoomMutationQueue(db, "自分", {})
            val monitor = object : NetworkMonitor {
                override val connectionState = MutableStateFlow(ConnectionState.OFFLINE)
            }
            val repo = LocalFirstNicoChannelRepository(db, DefaultNicoChannelApiClient(), queue,
                monitor, DataStoreSettingsRepository(app))
            val comment = DanmakuComment("local", 123, "hello", 0, position = DanmakuPosition.TOP,
                colorHex = "#FFFFFF", isSelf = true)
            repo.postVideoComment("v", comment)
            repo.clearCache()
            assertTrue(repo.videoComments("v", 0, 200).first().single().isPending)
            queue.remove("local")
            repeat(2) { repo.receiveComment("v", comment.copy(id = "remote")) }
            val received = repo.videoComments("v", 0, 200).first().single()
            assertFalse(received.isPending)
            assertEquals("remote", received.id)
            repo.postArticleComment("article", "private")
            repo.setLiked("v", true)
            db.cache().saveProfile(UserProfileEntity(UserProfile("1", "name", null).json()))
            db.cache().insertNotifications(listOf(NotificationEntity("n", "{}")))
            queue.changeAccount { repo.resetAccount() }
            assertEquals(0, queue.pendingCount.first())
            assertTrue(db.mutations().states().first().isEmpty())
            assertNull(repo.profile().first())
            assertTrue(repo.notifications().first().isEmpty())
            assertTrue(repo.articleComments("article").first().isEmpty())
            assertTrue(repo.videoComments("v", 0, 200).first().isEmpty())
        } finally {
            db.close()
        }
    }
}

package me.shedaniel.nicochannel.core.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import me.shedaniel.nicochannel.core.model.*

enum class DownloadStatus { QUEUED, DOWNLOADING, PAUSED, COMPLETED, FAILED }

@Entity
data class OfflineDownloadEntity(
    @PrimaryKey val contentCode: String,
    val siteId: Long,
    val title: String,
    val siteName: String?,
    val thumbnailUrl: String?,
    val displayDate: String?,
    val durationSeconds: Long,
    val quality: VideoQuality,
    val saveComments: Boolean,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progressPercent: Float = 0f,
    val bytesDownloaded: Long = 0,
    val totalBytes: Long = -1,
    val danmakuCount: Int = 0,
    val downloadedAtEpochMs: Long? = null,
    val errorMessage: String? = null,
    val mediaUri: String? = null,
    val manualPause: Boolean = false,
) {
    companion object {
        fun queued(video: VideoSummary, settings: AppSettings) = with(video) {
            OfflineDownloadEntity(contentCode, siteId, title, siteName, thumbnailUrl, displayDate,
                durationSeconds, settings.downloadQuality, settings.downloadDanmaku)
        }
    }
}

typealias OfflineDownload = OfflineDownloadEntity

@Dao
interface OfflineDownloadDao {
    @Query("SELECT * FROM OfflineDownloadEntity ORDER BY rowid DESC")
    fun observe(): Flow<List<OfflineDownload>>

    @Query("SELECT * FROM OfflineDownloadEntity WHERE contentCode=:code")
    suspend fun get(code: String): OfflineDownload?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: OfflineDownloadEntity)

    // Lifecycle writes may use an older snapshot of the row. Only recount owns danmakuCount.
    @Query("""UPDATE OfflineDownloadEntity SET status=:status, progressPercent=:progress,
        bytesDownloaded=:bytes, totalBytes=:total, downloadedAtEpochMs=:completedAt,
        errorMessage=:error, mediaUri=:uri, manualPause=:paused WHERE contentCode=:code""")
    suspend fun updateState(code: String, status: DownloadStatus, progress: Float, bytes: Long,
        total: Long, completedAt: Long?, error: String?, uri: String?, paused: Boolean)

    suspend fun update(row: OfflineDownloadEntity) = with(row) {
        updateState(contentCode, status, progressPercent, bytesDownloaded, totalBytes,
            downloadedAtEpochMs, errorMessage, mediaUri, manualPause)
    }

    @Query("""UPDATE OfflineDownloadEntity SET danmakuCount=(
        SELECT COUNT(*) FROM DanmakuCommentEntity WHERE code=:code AND isPending=0
    ) WHERE contentCode=:code AND saveComments=1""")
    suspend fun recount(code: String)

    @Query("DELETE FROM OfflineDownloadEntity WHERE contentCode=:code")
    suspend fun delete(code: String)
}

internal val offlineMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE OfflineDownloadEntity (
            contentCode TEXT NOT NULL PRIMARY KEY, siteId INTEGER NOT NULL, title TEXT NOT NULL,
            siteName TEXT, thumbnailUrl TEXT, displayDate TEXT, durationSeconds INTEGER NOT NULL,
            quality TEXT NOT NULL, saveComments INTEGER NOT NULL, status TEXT NOT NULL,
            progressPercent REAL NOT NULL, bytesDownloaded INTEGER NOT NULL, totalBytes INTEGER NOT NULL,
            danmakuCount INTEGER NOT NULL, downloadedAtEpochMs INTEGER, errorMessage TEXT, mediaUri TEXT,
            manualPause INTEGER NOT NULL)""")
    }
}

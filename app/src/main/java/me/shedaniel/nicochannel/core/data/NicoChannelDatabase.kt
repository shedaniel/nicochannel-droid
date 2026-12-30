package me.shedaniel.nicochannel.core.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal inline fun <reified T> T.json() = Json.encodeToString(this)
internal inline fun <reified T> String.decode(): T = Json.decodeFromString(this)

@Entity data class PortalBannerEntity(@PrimaryKey val id: String, val data: String)
@Entity data class PortalHeadlineEntity(@PrimaryKey val id: String, val data: String)
@Entity data class ChannelEntity(@PrimaryKey val id: Long, val searchable: String, val data: String)
@Entity data class ChannelDetailEntity(@PrimaryKey val id: Long, val data: String)
@Entity(indices = [Index("siteId")])
data class VideoEntity(@PrimaryKey val code: String, val siteId: Long, val searchable: String, val data: String)
@Entity data class PortalVideoEntity(@PrimaryKey val code: String, val position: Int, val stream: Boolean)
data class PortalVideoRow(val data: String, val stream: Boolean)
@Entity data class VideoDetailEntity(@PrimaryKey val code: String, val data: String)
@Entity(indices = [Index("siteId")])
data class ArticleEntity(@PrimaryKey val code: String, val siteId: Long, val searchable: String, val data: String)
@Entity data class ArticleDetailEntity(@PrimaryKey val code: String, val data: String)

@Entity(primaryKeys = ["code", "id"])
data class ArticleCommentEntity(val code: String, val id: String, val data: String, val isPending: Boolean)
@Entity(primaryKeys = ["code", "id"], indices = [Index("code", "timeMs")])
data class DanmakuCommentEntity(val code: String, val id: String, val timeMs: Long, val data: String, val isPending: Boolean)

@Entity data class NotificationEntity(@PrimaryKey val id: String, val data: String)
@Entity data class UserProfileEntity(val data: String, @PrimaryKey val slot: Int = 1)
@Entity data class SyncMetadataEntity(@PrimaryKey val cacheKey: String, val lastFetchedAtEpochMs: Long)

data class DetailRow(val detail: String, val summary: String)

@Dao
interface CacheDao {
    @Query("SELECT data FROM ChannelEntity WHERE id IN (:ids)") suspend fun channelDataFor(ids: List<Long>): List<String>
    @Query("SELECT data FROM VideoEntity WHERE code IN (:codes)") suspend fun videoDataFor(codes: List<String>): List<String>
    @Query("SELECT data FROM ArticleEntity WHERE code IN (:codes)") suspend fun articleDataFor(codes: List<String>): List<String>
    @Query("""SELECT siteId FROM VideoEntity WHERE code=:code
        UNION ALL SELECT siteId FROM OfflineDownloadEntity WHERE contentCode=:code LIMIT 1""") suspend fun videoSite(code: String): Long?
    @Query("SELECT data FROM ArticleEntity WHERE code=:code") suspend fun articleData(code: String): String?
    @Query("DELETE FROM ArticleCommentEntity WHERE isPending=1") suspend fun clearPendingComments()
    @Query("DELETE FROM DanmakuCommentEntity WHERE isPending=1") suspend fun clearPendingDanmaku()
    @Query("SELECT data FROM PortalBannerEntity ORDER BY rowid") fun banners(): Flow<List<String>>
    @Query("SELECT data FROM PortalHeadlineEntity ORDER BY rowid") fun headlines(): Flow<List<String>>
    @Query("SELECT data FROM ChannelEntity ORDER BY rowid") fun channels(): Flow<List<String>>
    @Query("SELECT d.data AS detail, s.data AS summary FROM ChannelDetailEntity d JOIN ChannelEntity s USING(id) WHERE d.id=:id") fun channel(id: Long): Flow<DetailRow?>
    @Query("SELECT v.data, p.stream FROM PortalVideoEntity p JOIN VideoEntity v USING(code) ORDER BY p.position")
    fun portalVideos(): Flow<List<PortalVideoRow>>
    @Query("SELECT data FROM VideoEntity WHERE :site IS NULL OR siteId=:site")
    fun videos(site: Long?): Flow<List<String>>
    @Query("SELECT d.data AS detail, s.data AS summary FROM VideoDetailEntity d JOIN VideoEntity s USING(code) WHERE d.code=:code") fun video(code: String): Flow<DetailRow?>
    @Query("SELECT data FROM ArticleEntity WHERE :site IS NULL OR siteId=:site ORDER BY rowid")
    fun articles(site: Long?): Flow<List<String>>
    @Query("SELECT d.data AS detail, s.data AS summary FROM ArticleDetailEntity d JOIN ArticleEntity s USING(code) WHERE d.code=:code") fun article(code: String): Flow<DetailRow?>
    @Query("SELECT * FROM ArticleCommentEntity WHERE code=:code ORDER BY isPending DESC, rowid")
    fun comments(code: String): Flow<List<ArticleCommentEntity>>
    @Query("SELECT * FROM DanmakuCommentEntity WHERE code=:code AND timeMs BETWEEN :start AND :end ORDER BY timeMs")
    fun danmaku(code: String, start: Long, end: Long): Flow<List<DanmakuCommentEntity>>
    @Query("SELECT data FROM NotificationEntity ORDER BY rowid") fun notifications(): Flow<List<String>>
    @Query("SELECT data FROM UserProfileEntity WHERE slot=1") fun profile(): Flow<String?>

    @Query("SELECT data FROM ChannelEntity WHERE searchable LIKE :pattern ESCAPE '!'")
    suspend fun findChannels(pattern: String): List<String>
    @Query("SELECT data FROM VideoEntity WHERE searchable LIKE :pattern ESCAPE '!'")
    suspend fun findVideos(pattern: String): List<String>
    @Query("SELECT data FROM ArticleEntity WHERE searchable LIKE :pattern ESCAPE '!'")
    suspend fun findArticles(pattern: String): List<String>
    @Query("SELECT lastFetchedAtEpochMs FROM SyncMetadataEntity WHERE cacheKey=:key")
    suspend fun fetchedAt(key: String): Long?

    @Upsert suspend fun stamp(row: SyncMetadataEntity)
    @Insert suspend fun insertBanners(rows: List<PortalBannerEntity>)
    @Insert suspend fun insertHeadlines(rows: List<PortalHeadlineEntity>)
    @Upsert suspend fun saveChannels(rows: List<ChannelEntity>)
    @Query("DELETE FROM PortalVideoEntity") suspend fun clearPortalVideos()
    @Insert suspend fun insertPortalVideos(rows: List<PortalVideoEntity>)
    @Upsert suspend fun saveVideos(rows: List<VideoEntity>)
    @Upsert suspend fun saveArticles(rows: List<ArticleEntity>)
    @Upsert suspend fun saveChannel(row: ChannelDetailEntity)
    @Upsert suspend fun saveVideo(row: VideoDetailEntity)
    @Upsert suspend fun saveArticle(row: ArticleDetailEntity)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addComments(rows: List<ArticleCommentEntity>)
    @Query("""SELECT d.* FROM DanmakuCommentEntity d JOIN MutationReceipt r ON r.idempotencyKey=d.id
        WHERE d.code=:code AND d.timeMs=:time AND NOT EXISTS
        (SELECT 1 FROM DanmakuCommentEntity WHERE code=:code AND id=:remoteId)""")
    suspend fun localEchoes(code: String, time: Long, remoteId: String): List<DanmakuCommentEntity>
    @Query("DELETE FROM DanmakuCommentEntity WHERE code=:code AND id=:id")
    suspend fun removeEcho(code: String, id: String)
    @Upsert suspend fun addDanmaku(rows: List<DanmakuCommentEntity>)
    @Insert suspend fun insertNotifications(rows: List<NotificationEntity>)
    @Upsert suspend fun saveProfile(row: UserProfileEntity)

    @Query("DELETE FROM PortalBannerEntity") suspend fun clearBanners()
    @Query("DELETE FROM PortalHeadlineEntity") suspend fun clearHeadlines()
    @Query("DELETE FROM NotificationEntity") suspend fun clearNotifications()
    @Query("DELETE FROM UserProfileEntity") suspend fun clearProfile()
    @Query("DELETE FROM SyncMetadataEntity") suspend fun clearMetadata()
    @Query("DELETE FROM ChannelEntity") suspend fun clearChannels()
    @Query("DELETE FROM ChannelDetailEntity") suspend fun clearChannelDetails()
    @Query("DELETE FROM VideoEntity WHERE code NOT IN (SELECT contentCode FROM OfflineDownloadEntity)") suspend fun clearVideos()
    @Query("DELETE FROM VideoDetailEntity WHERE code NOT IN (SELECT contentCode FROM OfflineDownloadEntity)") suspend fun clearVideoDetails()
    @Query("DELETE FROM ArticleEntity") suspend fun clearArticles()
    @Query("DELETE FROM ArticleDetailEntity") suspend fun clearArticleDetails()
    @Query("DELETE FROM ArticleCommentEntity WHERE isPending=0") suspend fun clearComments()
    @Query("DELETE FROM DanmakuCommentEntity WHERE isPending=0 AND code NOT IN (SELECT contentCode FROM OfflineDownloadEntity WHERE saveComments=1)") suspend fun clearDanmaku()
}

@Database(
    entities = [
        OfflineDownloadEntity::class, PortalBannerEntity::class, PortalHeadlineEntity::class, ChannelEntity::class,
        ChannelDetailEntity::class, VideoEntity::class, PortalVideoEntity::class, VideoDetailEntity::class,
        ArticleEntity::class, ArticleDetailEntity::class, ArticleCommentEntity::class,
        DanmakuCommentEntity::class, NotificationEntity::class, UserProfileEntity::class,
        SyncMetadataEntity::class, PendingMutationEntity::class, MutationReceipt::class, LocalState::class,
    ], version = 3, exportSchema = false,
)
abstract class NicoChannelDatabase : RoomDatabase() {
    abstract fun downloads(): OfflineDownloadDao
    abstract fun cache(): CacheDao
    abstract fun mutations(): MutationDao

    companion object {
        private val portalMigration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE PortalVideoEntity (
                    code TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, stream INTEGER NOT NULL)""")
                db.execSQL("DELETE FROM SyncMetadataEntity WHERE cacheKey IN ('videos/null', 'articles/null', 'notifications')")
            }
        }

        fun create(context: Context) = Room.databaseBuilder(
            context.applicationContext, NicoChannelDatabase::class.java, "nicochannel.db"
        ).addMigrations(offlineMigration, portalMigration).build()
    }
}

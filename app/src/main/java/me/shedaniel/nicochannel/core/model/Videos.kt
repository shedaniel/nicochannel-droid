package me.shedaniel.nicochannel.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ContentType {
    VOD, LIVE, AUDIO,
}

@Serializable
data class VideoSummary(
    val contentCode: String,
    val siteId: Long,
    val siteName: String? = null,
    val title: String,
    val thumbnailUrl: String? = null,
    val displayDate: String? = null,
    val durationSeconds: Long,
    val type: ContentType,
    val isLiveNow: Boolean,
    val isScheduled: Boolean,
    val isMemberOnly: Boolean,
    val hasFreePreview: Boolean,
    val viewCount: Long?,
    val commentCount: Long?,
    val resumePositionMs: Long,
    val isLiked: Boolean,
    val tags: List<String>,
    val likeStateKnown: Boolean = true,
    val liveObservedAtEpochMs: Long? = null,
    val isLiveArchive: Boolean = false,
)

fun VideoSummary.formattedDate(): String? {
    val date = displayDate?.take(10) ?: return null
    return runCatching { java.time.LocalDate.parse(date).toString().replace('-', '/') }.getOrNull()
}

@Serializable
data class VideoDetail(
    val summary: VideoSummary,
    val description: String,
    val commentGroupId: String? = null,
    val allowComments: Boolean,
    /** 1 = JCLOUD, 2 = DMS/Domand. */
    val videoVendorId: Int,
    val commentServerSendFlag: Boolean,
    val scheduledStartAt: String? = null,
    val liveStartedAt: String? = null,
    val liveFinishedAt: String? = null,
    val resolution: String? = null,
    val audioOnly: Boolean,
    val requiresMembership: Boolean = summary.isMemberOnly && !summary.hasFreePreview,
)

@Serializable
data class PlaybackStream(
    val contentCode: String,
    val hlsUrl: String,
    val headers: Map<String, String>,
    val expiresAtEpochMs: Long?,
)

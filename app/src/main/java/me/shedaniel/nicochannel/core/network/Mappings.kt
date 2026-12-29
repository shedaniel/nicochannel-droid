package me.shedaniel.nicochannel.core.network

import kotlinx.serialization.json.JsonObject
import me.shedaniel.nicochannel.core.model.*

internal fun JsonObject.banner() = PortalBanner(
    str("id").orEmpty(), str("title", "banner_title").orEmpty(),
    str("image_url", "banner_image_url").orEmpty(), str("url", "link_url").orEmpty(),
)

private fun JsonObject.channelFlag(key: String): Boolean? = when (str(key)) {
    "true", "1" -> true
    "false", "0" -> false
    else -> null
}

internal fun JsonObject.channelSummary(id: Long = 1): ChannelSummary {
    val design = obj("current_fanclub_design", "fanclub_design")
    val colors = design.obj("design_color_theme").rows("design_color_theme_details")
    val following = channelFlag("is_following")
    val member = if (get("fanclub_membership") is JsonObject) true else channelFlag("fanclub_membership")
    return ChannelSummary(
        num("id") ?: id, str("slug", "relative_url"), str("fanclub_site_name").orEmpty(),
        str("description").orEmpty(), design.str("app_icon_url"), design.str("app_cover_image_url"),
        (colors.find { it.obj("design_color_type").num("id") == 2L } ?: colors.firstOrNull())?.str("color_code"),
        following == true, member == true,
        flag("is_live_now"), flag("is_new_site"), rows("site_hashtags").mapNotNull { it.str("hashtag_name") },
        str("last_published_at"),
        followStateKnown = following != null, membershipStateKnown = member != null,
    )
}

internal fun JsonObject.channelDetail(siteId: Long): ChannelDetail {
    val design = obj("current_fanclub_design")
    val summary = channelSummary(siteId)
    val menus = design.rows("fanclub_menus").mapNotNull {
        val article = it.obj("article_theme")
        val title = it.str("menu_item_header", "title") ?: article.str("theme_name") ?: return@mapNotNull null
        val url = it.str("menu_item_link_url", "url") ?: article.str("theme_relative_url")?.let { theme -> "articles/$theme" }
            ?: when (it.obj("fanclub_menu_item_type").num("id")) {
                2L -> "videos"
                4L -> "live"
                else -> return@mapNotNull null
            }
        ChannelMenuItem(title, url)
    }
    return ChannelDetail(summary, menus, rows("fanclub_banners").map { it.banner() }, summary.accentColorHex)
}

internal fun JsonObject.videoSummary(defaultSite: Long, live: Boolean = false, code: String = ""): VideoSummary {
    val site = obj("fanclub_site")
    val aggregate = obj("video_aggregate_info")
    val deliveryTargetId = obj("video_delivery_target").num("id")
    val finished = str("live_finished_at") != null
    val started = str("live_started_at") != null
    val type = when {
        obj("video_media_type").str("status") in listOf("audio", "sound") -> ContentType.AUDIO
        live || str("type", "content_type") in listOf("live", "1") || !finished && str("live_scheduled_start_at") != null -> ContentType.LIVE
        else -> ContentType.VOD
    }
    return VideoSummary(
        str("content_code") ?: code, site.num("id") ?: num("fanclub_site_id", "site_id") ?: defaultSite,
        site.str("fanclub_site_name") ?: str("fanclub_site_name"), str("title").orEmpty(),
        str("thumbnail_url"), if (type == ContentType.LIVE) str("live_started_at", "live_scheduled_start_at", "display_date", "released_at")
        else str("display_date", "released_at"), obj("active_video_filename").num("length") ?: 0,
        type, flag("is_live_now") || started && !finished,
        flag("is_scheduled") || !started && !finished && str("live_scheduled_start_at") != null,
        deliveryTargetId == 1L || deliveryTargetId == 3L, flag("start_with_free_part_flg") || rows("video_free_periods").isNotEmpty(),
        aggregate.num("total_views"), aggregate.num("number_of_comments"),
        (obj("user_video_play_history").num("playback_time", "play_time") ?: 0) * 1000,
        flag("is_liked"), rows("video_tags").mapNotNull { it.str("tag") }, str("is_liked") != null,
        isLiveArchive = finished,
    )
}

internal fun JsonObject.videoDetail(siteId: Long, code: String): VideoDetail {
    val settings = obj("video_comment_setting")
    val summary = videoSummary(siteId, code = code)
    val defaultTarget = rows("video_custom_targets").firstOrNull {
        it["fanclub_billing_plan"] is kotlinx.serialization.json.JsonNull
    }?.obj("video_custom_delivery_target")?.num("id")
    return VideoDetail(
        summary, str("description").orEmpty(), settings.str("comment_group_id"), settings.flag("allow_comment_flg"),
        num("video_vendor_id")?.toInt() ?: 2, obj("comment_server_destination").flag("send_flag"),
        str("live_scheduled_start_at"), str("live_started_at"), str("live_finished_at"),
        obj("video").obj("video_output_resolution").str("display_name"), summary.type == ContentType.AUDIO,
        requiresMembership = summary.isMemberOnly && !summary.hasFreePreview &&
            (obj("video_delivery_target").num("id") != 3L || defaultTarget != 1L),
    )
}

internal fun JsonObject.articleSummary(defaultSite: Long, fallback: ArticleSummary? = null): ArticleSummary {
    val site = obj("fanclub_site")
    return ArticleSummary(
        num("id", "article_id") ?: fallback?.id ?: 0,
        str("article_code", "content_code") ?: fallback?.articleCode.orEmpty(),
        site.num("id") ?: num("fanclub_site_id", "site_id") ?: defaultSite,
        site.str("fanclub_site_name") ?: fallback?.siteName,
        obj("article_theme").str("theme_relative_url") ?: str("theme_relative_url") ?: fallback?.themeRelativeUrl ?: "news",
        str("article_title", "title").orEmpty(), str("thumbnail_url"), str("excerpt"), str("publish_at", "published_at", "released_at"),
        obj("article_authorization_type").num("id") == 3L, num("count_article_comments") ?: 0,
        rows("article_article_categories").mapNotNull { it.obj("article_category").str("category_name") },
        flag("is_bookmarked"), str("is_bookmarked") != null,
    )
}

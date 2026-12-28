package me.shedaniel.nicochannel.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ChannelSummary(
    val id: Long,
    val slug: String? = null,
    val name: String,
    val description: String,
    val iconUrl: String? = null,
    val coverUrl: String? = null,
    val accentColorHex: String? = null,
    val isFollowing: Boolean,
    val isMember: Boolean,
    val isLiveNow: Boolean,
    val isNew: Boolean,
    val hashtags: List<String>,
    val lastPublishedAt: String? = null,
    val followStateKnown: Boolean = true,
    val membershipStateKnown: Boolean = true,
)

@Serializable
data class ChannelDetail(
    val summary: ChannelSummary,
    val menus: List<ChannelMenuItem>,
    val banners: List<PortalBanner>,
    val customAccentHex: String? = null,
)

@Serializable
data class ChannelMenuItem(
    val title: String,
    val url: String,
)

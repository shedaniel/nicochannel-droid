package me.shedaniel.nicochannel.core.model

import kotlinx.serialization.Serializable

@Serializable
data class PortalBanner(
    val id: String,
    val title: String,
    val imageUrl: String,
    val url: String,
)

@Serializable
data class PortalHeadline(
    val id: String,
    val title: String,
    val url: String,
    val publishedAt: String? = null,
)

@Serializable
data class NotificationItem(
    val id: String,
    val title: String,
    val body: String,
    val url: String? = null,
    val createdAt: String,
    val isRead: Boolean,
)

@Serializable
data class UserProfile(
    val id: String,
    val displayName: String,
    val avatarUrl: String? = null,
)

@Serializable
data class SearchResults(
    val channels: List<ChannelSummary>,
    val videos: List<VideoSummary>,
    val articles: List<ArticleSummary>,
)

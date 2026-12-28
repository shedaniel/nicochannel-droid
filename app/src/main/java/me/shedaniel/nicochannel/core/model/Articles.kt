package me.shedaniel.nicochannel.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ArticleSummary(
    val id: Long,
    val articleCode: String,
    val siteId: Long,
    val siteName: String? = null,
    val themeRelativeUrl: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val excerpt: String? = null,
    val publishedAt: String? = null,
    val isMemberOnly: Boolean,
    val commentCount: Long,
    val categories: List<String>,
    val isBookmarked: Boolean,
    val bookmarkStateKnown: Boolean = true,
)

@Serializable
data class ArticleDetail(
    val summary: ArticleSummary,
    val htmlContent: String,
    val allowComments: Boolean,
)

@Serializable
data class ArticleComment(
    val id: String,
    val authorName: String,
    val body: String,
    val createdAt: String,
    val isPending: Boolean = false,
)

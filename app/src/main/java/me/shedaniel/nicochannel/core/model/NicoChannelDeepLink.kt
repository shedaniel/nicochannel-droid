package me.shedaniel.nicochannel.core.model

import java.net.URI

sealed interface NicoChannelDeepLink {
    data object Home : NicoChannelDeepLink
    data class Video(val contentCode: String, val slug: String) : NicoChannelDeepLink
    data class Article(val articleCode: String, val theme: String, val slug: String) : NicoChannelDeepLink
    data class Channel(val slug: String) : NicoChannelDeepLink

    companion object {
        private val reserved = setOf(
            "portal", "login", "logout", "my", "join", "free_member_signup", "site", "terms",
            "privacy", "help", "faq", "contact", "search", "videos", "lives", "notification",
            "application_forms", "simple_page", "welcome", "billing", "settings", "subscription",
            "subscribe", "subscribing", "membership-plan", "memberships", "account", "payment",
        )
        private val segment = Regex("[a-zA-Z0-9_-]+")

        fun parse(url: String): NicoChannelDeepLink? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", true) || !uri.rawAuthority.equals("nicochannel.jp", true)) return null
            val path = uri.rawPath
            if (path in listOf("", "/", "/portal", "/portal/")) return Home
            val parts = path.removePrefix("/").removeSuffix("/").split('/')
            val slug = parts.first()
            if (slug.lowercase() in reserved || parts.any { !segment.matches(it) }) return null
            return when {
                parts.size == 1 -> Channel(slug)
                parts.size == 3 && parts[1] in listOf("video", "live") -> Video(parts[2], slug)
                parts.size == 4 && parts[1] == "articles" -> Article(parts[3], parts[2], slug)
                else -> null
            }
        }
    }
}

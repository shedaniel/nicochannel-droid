package me.shedaniel.nicochannel.feature.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.style.TextDecoration
import me.shedaniel.nicochannel.core.model.NicoChannelDeepLink as Link
import org.junit.Assert.*
import org.junit.Test

class DeepLinkTest {
    private val base = "https://nicochannel.jp"

    @Test fun sameArticleSharesTransitionAndSavedStateIdentityAcrossSources() {
        val current = Page.Article("a1", null)
        val linked = Page.Article("a1", 7L)
        assertNotEquals(current, linked)
        assertEquals(current.key, linked.key)
        assertNotEquals(current.key, Page.Article("a2", 7L).key)
    }

    @Test fun homeAndChannel() {
        for (path in listOf("", "/", "/portal", "/portal/?from=app")) assertEquals(Link.Home, Link.parse(base + path))
        assertEquals(Link.Channel("my-show_2"), Link.parse("$base/my-show_2/"))
    }

    @Test fun videoAndLive() {
        for (kind in listOf("video", "live")) {
            assertEquals(Link.Video("sm123", "demo"), Link.parse("$base/demo/$kind/sm123?from=home#t=3"))
        }
    }

    @Test fun articleKeepsTheme() {
        assertEquals(Link.Article("a1", "reports", "demo"), Link.parse("$base/demo/articles/reports/a1/"))
    }

    @Test fun unsupportedRoutesGoToBrowser() {
        for (path in listOf("join/membership-plan", "my/memberships", "demo/join", "demo/application_forms/1",
            "demo/simple_page/info", "billing", "settings", "login", "welcome", "demo/video/", "demo/live/a/b",
            "demo//video/code", "demo%2Fvideo%2Fcode", "portal/video/x")) {
            assertNull(path, Link.parse("$base/$path"))
        }
    }

    @Test fun rejectsOtherOrigins() {
        for (url in listOf("http://nicochannel.jp/demo", "https://example.com/demo", "$base.evil.org/demo",
            "$base@evil.org/demo", "https://example.org@nicochannel.jp/demo", "not a URL")) assertNull(url, Link.parse(url))
    }

    @Test fun descriptionsPreservePunctuationAndDispatchExactUrls() {
        val input = "動画「$base/demo/video/v1」 (http://example.com/a_(b)?x=1&y=2). ftp://ignored"
        val clicked = mutableListOf<String>()
        val text = annotateDescription(input, Color.Blue) { clicked.add(it) }
        assertEquals(input, text.text)
        val links = text.getLinkAnnotations(0, text.length)
        assertEquals(2, links.size)
        for (range in links) {
            val link = range.item as LinkAnnotation.Url
            assertEquals(link.url, input.substring(range.start, range.end))
            assertEquals(Color.Blue, link.styles?.style?.color)
            assertEquals(TextDecoration.Underline, link.styles?.style?.textDecoration)
            link.linkInteractionListener!!.onClick(link)
        }
        assertEquals(listOf("$base/demo/video/v1", "http://example.com/a_(b)?x=1&y=2"), clicked)
    }
}

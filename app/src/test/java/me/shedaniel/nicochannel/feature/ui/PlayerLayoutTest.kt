package me.shedaniel.nicochannel.feature.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import me.shedaniel.nicochannel.feature.player.PlayerSwipe
import me.shedaniel.nicochannel.feature.player.playerSwipes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import me.shedaniel.nicochannel.feature.player.MemberLockedScreen
import org.junit.Assert.assertEquals
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.feature.player.PlayerState
import me.shedaniel.nicochannel.feature.player.SeekBar
import me.shedaniel.nicochannel.feature.player.playerInsets
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import kotlinx.coroutines.flow.MutableStateFlow
import me.shedaniel.nicochannel.core.data.SyncEngine
import me.shedaniel.nicochannel.core.model.NotificationItem
import me.shedaniel.nicochannel.core.model.SyncStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerLayoutTest {
    @get:Rule val compose = createComposeRule()

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun downloadErrorWrapsAtDoubleFontScale() {
        val message = "この動画は音声のみのダウンロードに対応していません"
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(240.dp)) { DownloadErrorText(message) }
            }
        }
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithText(message).assertIsDisplayed().performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        org.junit.Assert.assertTrue(layout.lineCount > 1)
        org.junit.Assert.assertFalse(layout.hasVisualOverflow)
    }

    @Test fun swipesCancelSurfaceTaps() {
        var taps = 0
        val swipes = mutableListOf<PlayerSwipe>()
        compose.setContent {
            Box(Modifier.size(240.dp).testTag("video")
                .pointerInput(Unit) { detectTapGestures(onTap = { taps++ }, onDoubleTap = { taps += 2 }) }
                .playerSwipes(false, {}) { swipes.add(it) })
        }
        val video = compose.onNodeWithTag("video")
        video.performTouchInput { swipeUp() }
        video.performTouchInput { swipeDown() }
        video.performTouchInput { swipeLeft() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(0, taps)
        assertEquals(listOf(PlayerSwipe.ENTER_FULLSCREEN, PlayerSwipe.MINIMIZE), swipes)
        video.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(1, taps)
        video.performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(3, taps)
    }

    @Test fun lockedPlayerActionsScrollWhileBackStaysVisibleAtDoubleFontScale() {
        val signedIn = mutableStateOf(false)
        val video = FakeRepo().videoRows.value.single().copy(isMemberOnly = true)
        val actions = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) { actions.add(uri) }
        }
        lateinit var login: String
        lateinit var browser: String
        lateinit var retry: String
        lateinit var back: String
        compose.setContent {
            login = stringResource(R.string.login)
            browser = stringResource(R.string.open_browser)
            retry = stringResource(R.string.player_retry)
            back = stringResource(R.string.back)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f),
                LocalUriHandler provides handler) {
                MemberLockedScreen(video, signedIn.value, { signedIn.value = true }, { actions.add("back") },
                    { actions.add("retry") }, { "https://nicochannel.jp/studio/video/${it.contentCode}" },
                    Modifier.size(320.dp, 360.dp))
            }
        }
        compose.onNodeWithText(retry).assertDoesNotExist()
        compose.onNodeWithText(browser).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(back).assertIsDisplayed()
        compose.onNodeWithText(login).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(login).assertDoesNotExist()
        compose.onNodeWithText(browser).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(retry).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(back).assertIsDisplayed().performClick()
        val url = "https://nicochannel.jp/studio/video/vod"
        compose.runOnIdle { assertEquals(listOf(url, url, "retry", "back"), actions) }
    }

    @Test fun controlsAndPanelRespectCutoutsWithoutShrinkingVideo() {
        compose.setContent {
            Box(Modifier.size(300.dp).testTag("surface")) {
                Box(Modifier.fillMaxSize().playerInsets(WindowInsets(20.dp, 24.dp, 12.dp, 16.dp))) {
                    Box(Modifier.fillMaxSize().testTag("interactive"))
                }
            }
        }
        compose.onNodeWithTag("surface").assertWidthIsEqualTo(300.dp)
        compose.onNodeWithTag("interactive").assertWidthIsEqualTo(268.dp).assertHeightIsEqualTo(260.dp)
    }

    @Test fun horizontalSeekStaysWithSlider() {
        lateinit var label: String
        var dragged = false
        var surfaceActions = 0
        compose.setContent {
            label = stringResource(R.string.player_position)
            Box(Modifier.width(300.dp)
                .pointerInput(Unit) { detectTapGestures { surfaceActions++ } }
                .playerSwipes(false, {}) { surfaceActions++ }) {
                SeekBar(PlayerState(positionMs = 30000, durationMs = 60000), null,
                    { if (it != null && it > 30000) dragged = true }, {})
            }
        }
        val slider = compose.onNodeWithContentDescription(label)
        slider.performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(0, surfaceActions)
        dragged = false
        // Drag the playhead from the middle of the timeline.
        slider.performTouchInput { swipeRight(startX = centerX, endX = width * .9f) }
        compose.waitForIdle()
        assertEquals(true, dragged)
        assertEquals(0, surfaceActions)
    }

    @Test fun longTimestampsAtDoubleFontScaleLeaveFullSliderWidth() {
        lateinit var label: String
        compose.setContent {
            label = stringResource(R.string.player_position)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(300.dp)) {
                    SeekBar(PlayerState(positionMs = 36000000, durationMs = 72000000), null, {}, {})
                }
            }
        }
        compose.onNodeWithContentDescription(label).assertWidthIsAtLeast(276.dp)
        compose.onNodeWithText("10:00:00").assertIsDisplayed()
        compose.onNodeWithText("20:00:00").assertIsDisplayed()
    }

    @Test fun announcementsTabShowsPlatformNewsWithEmptyPortalHeadlines() {
        val repo = FakeRepo()
        val prefs = FakeSettings()
        val sync = object : SyncEngine {
            override val status = MutableStateFlow(SyncStatus.IDLE)
            override suspend fun sync() = Unit
        }
        lateinit var tab: String
        lateinit var retry: String
        compose.setContent {
            tab = stringResource(R.string.headlines)
            retry = stringResource(R.string.retry)
            NicoChannelApp(repo, prefs, sync, prefs, repo, prefs, loginContent = {}) { _, _, _ -> }
        }
        compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange))
            .performScrollToNode(hasText(tab))
        compose.onNodeWithText(tab).performClick()
        compose.onNodeWithText(retry).performClick()
        compose.runOnIdle { assertEquals(listOf(false, true), repo.notificationForces) }
        repo.notificationRows.value = listOf(NotificationItem("42", "Platform maintenance", "Maintenance",
            "https://nicochannel.jp/portal/notification_detail?id=42", "2026-12-01", isRead = true))
        compose.onNodeWithText("Platform maintenance").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText(retry).assertDoesNotExist()
    }

    @Test fun homeShowsFollowedChannelsAndReactsToUnfollow() {
        val repo = FakeRepo()
        val prefs = FakeSettings()
        val sync = object : SyncEngine {
            override val status = MutableStateFlow(SyncStatus.IDLE)
            override suspend fun sync() = Unit
        }
        repo.channelRows.value = repo.channelRows.value.map { it.copy(isFollowing = true) }
        lateinit var heading: String
        compose.setContent {
            heading = stringResource(R.string.followed_channels)
            NicoChannelApp(repo, prefs, sync, prefs, repo, prefs, loginContent = {}) { _, _, _ -> }
        }
        compose.onNodeWithText(heading).assertIsDisplayed()
        compose.onNode(hasText("Studio") and hasText("S")).assertHasClickAction()
        repo.channelRows.value = repo.channelRows.value.map { it.copy(isFollowing = false) }
        compose.onNodeWithText(heading).assertDoesNotExist()
    }

    @Test fun playerSettingsActionOpensSettingsTab() {
        val repo = FakeRepo()
        val prefs = FakeSettings()
        val sync = object : SyncEngine {
            override val status = MutableStateFlow(SyncStatus.IDLE)
            override suspend fun sync() = Unit
        }
        lateinit var account: String
        compose.setContent {
            account = stringResource(R.string.account)
            NicoChannelApp(repo, prefs, sync, prefs, repo, prefs, loginContent = {}) { _, _, settings ->
                Button(settings) { Text("player settings") }
            }
        }
        compose.onNodeWithText("Studio VOD").performClick()
        compose.onNodeWithText("player settings").performClick()
        compose.onNodeWithText(account).assertIsDisplayed()
    }

    @Test fun settingsAnnounceLabelAndFormattedValue() {
        lateinit var label: String
        lateinit var value: String
        compose.setContent {
            label = stringResource(R.string.opacity)
            value = stringResource(R.string.percent, 80)
            Adjustment(R.string.opacity, .8f, .1f..1f, 9) {}
        }
        compose.onNodeWithContentDescription(label).assert(hasStateDescription(value))
    }
}

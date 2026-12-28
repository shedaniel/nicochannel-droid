package me.shedaniel.nicochannel.feature.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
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

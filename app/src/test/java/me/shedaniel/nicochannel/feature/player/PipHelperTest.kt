package me.shedaniel.nicochannel.feature.player

import android.content.pm.ActivityInfo.*
import android.content.res.Configuration
import android.graphics.Rect
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PipHelperTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val full = mutableStateOf(false)

    private fun startPlayer() {
        // Robolectric 4.13 leaves the maximum bounds empty even with size qualifiers.
        val activity = compose.activity
        val config = activity.resources.configuration
        val display = Rect(0, 0, config.screenWidthDp, config.screenHeightDp)
        val windowConfig = ReflectionHelpers.getField<Any>(config, "windowConfiguration")
        ReflectionHelpers.callInstanceMethod<Unit>(windowConfig, "setMaxBounds",
            ReflectionHelpers.ClassParameter.from(Rect::class.java, display))
        assertEquals(display, activity.windowManager.maximumWindowMetrics.bounds)
        val helper = PipHelper(compose.activity)
        compose.setContent { helper.observe(playing = false, fullscreen = full.value) }
    }

    private fun expectOrientation(expected: Int) {
        compose.runOnIdle { assertEquals(expected, compose.activity.requestedOrientation) }
    }

    @Suppress("DEPRECATION")
    private fun resize(width: Int, height: Int) = compose.runOnIdle {
        with(compose.activity) {
            val config = Configuration(resources.configuration).apply {
                screenWidthDp = width
                screenHeightDp = height
                smallestScreenWidthDp = minOf(width, height)
            }
            resources.updateConfiguration(config, null)
            onConfigurationChanged(config)
        }
    }

    @Suppress("DEPRECATION")
    private fun pip(active: Boolean) = compose.runOnIdle {
        compose.activity.onPictureInPictureModeChanged(active)
    }

    @Test
    @Config(qualifiers = "sw800dp-w1280dp-h800dp-land-mdpi")
    fun tabletRemainsUnlockedWhenPipResizesBeforeEntryAndAfterExit() {
        startPlayer()
        expectOrientation(SCREEN_ORIENTATION_UNSPECIFIED)
        full.value = true
        expectOrientation(SCREEN_ORIENTATION_UNSPECIFIED)
        resize(250, 140)
        expectOrientation(SCREEN_ORIENTATION_UNSPECIFIED)
        pip(true)
        expectOrientation(SCREEN_ORIENTATION_UNSPECIFIED)
        full.value = false
        pip(false)
        expectOrientation(SCREEN_ORIENTATION_UNSPECIFIED)
        resize(1280, 800)
        expectOrientation(SCREEN_ORIENTATION_UNSPECIFIED)
    }

    @Test
    @Config(qualifiers = "sw400dp-w400dp-h800dp-port-mdpi")
    fun phoneLocksLandscapeOnlyForFullscreenOutsidePip() {
        startPlayer()
        expectOrientation(SCREEN_ORIENTATION_PORTRAIT)
        full.value = true
        expectOrientation(SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        pip(true)
        resize(250, 140)
        expectOrientation(SCREEN_ORIENTATION_PORTRAIT)
        resize(800, 400)
        pip(false)
        expectOrientation(SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        full.value = false
        expectOrientation(SCREEN_ORIENTATION_PORTRAIT)
        pip(true)
        pip(false)
        expectOrientation(SCREEN_ORIENTATION_PORTRAIT)
    }
}

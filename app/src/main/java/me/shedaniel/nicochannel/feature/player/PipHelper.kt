package me.shedaniel.nicochannel.feature.player

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.util.DisplayMetrics
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

internal fun ComponentActivity.applyPlayerOrientation(fullscreen: Boolean) {
    // The current window can be as small as the PiP frame, even on a tablet.
    val shortestSide = if (Build.VERSION.SDK_INT >= 30) {
        val bounds = windowManager.maximumWindowMetrics.bounds
        minOf(bounds.width(), bounds.height())
    } else {
        @Suppress("DEPRECATION")
        val display = DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }
        minOf(display.widthPixels, display.heightPixels)
    }
    val orientation = when {
        shortestSide >= 600 * resources.displayMetrics.density -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        fullscreen -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    if (requestedOrientation != orientation) requestedOrientation = orientation
}

class PipHelper(private val activity: ComponentActivity) {
    val supported = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    private fun params(auto: Boolean) = PictureInPictureParams.Builder().apply {
        setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(auto)
    }.build()

    fun enter() = supported && !activity.isInPictureInPictureMode &&
        activity.enterPictureInPictureMode(params(false))

    @Composable
    fun observe(playing: Boolean, fullscreen: Boolean): Boolean {
        var pip by remember(activity) { mutableStateOf(activity.isInPictureInPictureMode) }
        val bars = remember(activity) {
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        }
        val originalBehavior = remember(bars) { bars.systemBarsBehavior }
        fun updateWindow(immersive: Boolean) {
            activity.applyPlayerOrientation(immersive)
            if (immersive) {
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                bars.systemBarsBehavior = originalBehavior
                bars.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        DisposableEffect(activity, fullscreen) {
            // PiP and resize callbacks can arrive in either order on expansion.
            val listener = Consumer<PictureInPictureModeChangedInfo> {
                pip = it.isInPictureInPictureMode
                updateWindow(fullscreen && !pip)
            }
            val resize = Consumer<Configuration> { updateWindow(fullscreen && !pip) }
            activity.addOnPictureInPictureModeChangedListener(listener)
            activity.addOnConfigurationChangedListener(resize)
            updateWindow(fullscreen && !pip)
            onDispose {
                activity.removeOnPictureInPictureModeChangedListener(listener)
                activity.removeOnConfigurationChangedListener(resize)
            }
        }
        DisposableEffect(activity) {
            onDispose {
                updateWindow(false)
                if (supported && Build.VERSION.SDK_INT >= 31) activity.setPictureInPictureParams(params(false))
            }
        }
        DisposableEffect(playing, pip) {
            val onLeave = Runnable { if (playing && !pip) enter() }
            if (supported && Build.VERSION.SDK_INT < 31) activity.addOnUserLeaveHintListener(onLeave)
            onDispose {
                if (supported && Build.VERSION.SDK_INT < 31) activity.removeOnUserLeaveHintListener(onLeave)
            }
        }
        LaunchedEffect(playing, pip) {
            if (supported && Build.VERSION.SDK_INT >= 31) activity.setPictureInPictureParams(params(playing))
        }
        return pip
    }
}

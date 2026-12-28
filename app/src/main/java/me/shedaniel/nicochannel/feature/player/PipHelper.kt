package me.shedaniel.nicochannel.feature.player

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class PipHelper(private val activity: ComponentActivity) {
    val supported = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    private fun params(auto: Boolean) = PictureInPictureParams.Builder().apply {
        setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(auto)
    }.build()

    fun enter() = supported && activity.enterPictureInPictureMode(params(true))

    @Composable
    fun observe(playing: Boolean, fullscreen: Boolean): Boolean {
        var pip by remember { mutableStateOf(activity.isInPictureInPictureMode) }
        DisposableEffect(activity) {
            val listener = Consumer<PictureInPictureModeChangedInfo> { pip = it.isInPictureInPictureMode }
            activity.addOnPictureInPictureModeChangedListener(listener)
            onDispose {
                activity.removeOnPictureInPictureModeChangedListener(listener)
                if (supported && Build.VERSION.SDK_INT >= 31) activity.setPictureInPictureParams(params(false))
            }
        }
        LaunchedEffect(playing) {
            if (supported && Build.VERSION.SDK_INT >= 31) activity.setPictureInPictureParams(params(playing))
        }
        DisposableEffect(fullscreen, pip) {
            val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            val old = bars.systemBarsBehavior
            if (fullscreen && !pip) {
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
            }
            onDispose {
                if (fullscreen && !pip) {
                    bars.systemBarsBehavior = old
                    bars.show(WindowInsetsCompat.Type.systemBars())
                }
            }
        }
        return pip
    }
}

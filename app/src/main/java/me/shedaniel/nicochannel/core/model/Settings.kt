package me.shedaniel.nicochannel.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode {
    SYSTEM, LIGHT, DARK,
}

@Serializable
enum class VideoQuality {
    AUTO, P144, P240, P360, P480, P720, P1080,
}

@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val wifiMaxQuality: VideoQuality = VideoQuality.AUTO,
    val cellularMaxQuality: VideoQuality = VideoQuality.P480,
    val allowPlaybackOnRoaming: Boolean = false,
    val prefetchThumbnailsOnCellular: Boolean = false,
    val danmakuEnabled: Boolean = true,
    val danmakuOpacity: Float = 0.9f,
    val danmakuSpeed: Float = 1f,
    val danmakuFontScale: Float = 1f,
    val backgroundAudioEnabled: Boolean = false,
    val defaultPlaybackSpeed: Float = 1f,
)

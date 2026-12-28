package me.shedaniel.nicochannel.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode {
    SYSTEM, LIGHT, DARK,
}

@Serializable
enum class VideoQuality {
    AUTO, P144, P240, P360, P480, P720, P1080, AUDIO_ONLY,
}

@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val wifiMaxQuality: VideoQuality = VideoQuality.AUTO,
    val cellularMaxQuality: VideoQuality = VideoQuality.P720,
    val allowPlaybackOnRoaming: Boolean = false,
    val prefetchThumbnailsOnCellular: Boolean = false,
    val danmakuEnabled: Boolean = true,
    val danmakuOpacity: Float = 0.85f,
    val danmakuSpeed: Float = 1f,
    val danmakuFontScale: Float = 1f,
    val backgroundAudioEnabled: Boolean = true,
    val defaultPlaybackSpeed: Float = 1f,
    val downloadQuality: VideoQuality = VideoQuality.P720,
    val downloadOnWifiOnly: Boolean = true,
    val downloadAllowRoaming: Boolean = false,
    val downloadDanmaku: Boolean = true,
)

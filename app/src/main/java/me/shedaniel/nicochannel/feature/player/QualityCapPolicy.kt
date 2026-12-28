package me.shedaniel.nicochannel.feature.player

import me.shedaniel.nicochannel.core.model.*

object QualityCapPolicy {
    fun requiresConfirmation(network: ConnectionState, settings: AppSettings, allowedOnce: Boolean = false) =
        network == ConnectionState.ROAMING && !settings.allowPlaybackOnRoaming && !allowedOnce

    fun maxSize(network: ConnectionState, settings: AppSettings, selected: VideoQuality = VideoQuality.AUTO): Pair<Int, Int> {
        val cap = if (network == ConnectionState.WIFI) settings.wifiMaxQuality else settings.cellularMaxQuality
        return when (if (selected == VideoQuality.AUTO) cap else selected) {
            VideoQuality.AUTO, VideoQuality.AUDIO_ONLY -> Int.MAX_VALUE to Int.MAX_VALUE
            VideoQuality.P1080 -> 1920 to 1080
            VideoQuality.P720 -> 1280 to 720
            VideoQuality.P480 -> 854 to 480
            VideoQuality.P360 -> 640 to 360
            VideoQuality.P240 -> 426 to 240
            VideoQuality.P144 -> 256 to 144
        }
    }
}

package me.shedaniel.nicochannel.feature.player

import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.model.ConnectionState.*
import org.junit.Assert.*
import org.junit.Test

class QualityCapPolicyTest {
    private val settings = AppSettings(wifiMaxQuality = VideoQuality.P1080)

    @Test fun autoFollowsConnection() {
        assertEquals(1920 to 1080, QualityCapPolicy.maxSize(WIFI, settings))
        assertEquals(1280 to 720, QualityCapPolicy.maxSize(CELLULAR, settings))
        assertEquals(1280 to 720, QualityCapPolicy.maxSize(ROAMING, settings))
        assertEquals(Int.MAX_VALUE to Int.MAX_VALUE, QualityCapPolicy.maxSize(WIFI, AppSettings()))
        assertEquals(1280 to 720, QualityCapPolicy.maxSize(WIFI, settings, VideoQuality.P720))
    }

    @Test fun roamingRequiresPermissionOrSessionOverride() {
        assertTrue(QualityCapPolicy.requiresConfirmation(ROAMING, settings))
        assertFalse(QualityCapPolicy.requiresConfirmation(CELLULAR, settings))
        assertFalse(QualityCapPolicy.requiresConfirmation(ROAMING, settings, allowedOnce = true))
        assertFalse(QualityCapPolicy.requiresConfirmation(ROAMING, settings.copy(allowPlaybackOnRoaming = true)))
    }
}

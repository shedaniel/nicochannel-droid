package me.shedaniel.nicochannel.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelTest {
    @Test
    fun partialSettingsPreserveDefaults() {
        val settings = Json.decodeFromString<AppSettings>("""{"themeMode":"DARK"}""")
        assertEquals(AppSettings(themeMode = ThemeMode.DARK), settings)
    }

    @Test
    fun newMutationIsDueAtCreationAndSurvivesSerialization() {
        val mutation = PendingMutation(
            id = "1",
            idempotencyKey = "key",
            type = MutationType.FOLLOW_CHANNEL,
            targetId = "42",
            payloadJson = """{"following":true}""",
            createdAtEpochMs = 1234L,
        )
        val restored = Json.decodeFromString<PendingMutation>(Json.encodeToString(mutation))
        assertEquals(mutation, restored)
        assertEquals(1234L, restored.nextAttemptAtEpochMs)
    }

    @Test
    fun totalsAreDerivedFromAllCategories() {
        val snapshot = TelemetrySnapshot(
            counts = mapOf(TelemetryCategory.PORTAL to 1L, TelemetryCategory.IMAGES to 2L),
            bytes = mapOf(TelemetryCategory.PORTAL to 100L, TelemetryCategory.IMAGES to 500L),
        )
        assertEquals(3L, snapshot.totalRequests)
        assertEquals(600L, snapshot.totalBytes)
    }
}

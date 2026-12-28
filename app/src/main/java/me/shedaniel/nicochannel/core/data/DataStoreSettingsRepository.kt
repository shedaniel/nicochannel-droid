package me.shedaniel.nicochannel.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.*
import me.shedaniel.nicochannel.core.model.*
import java.io.IOException

private val Context.settingsStore by preferencesDataStore("nico_settings")

class DataStoreSettingsRepository(private val store: DataStore<Preferences>) : SettingsRepository {
    constructor(context: Context) : this(context.applicationContext.settingsStore)

    private val key = stringPreferencesKey("app_settings")
    private val defaults = AppSettings()
    private val legacyDefaults = buildJsonObject {
        put("cellularMaxQuality", VideoQuality.P480.name)
        put("backgroundAudioEnabled", false)
        put("danmakuOpacity", .9f)
    }
    private val codec = Json { encodeDefaults = true }

    private fun read(prefs: Preferences): AppSettings = try {
        prefs[key]?.let { raw ->
            // Older JSON omitted values equal to the old Kotlin defaults, including an explicit opt-out.
            val fields = Json.parseToJsonElement(raw).jsonObject
            Json.decodeFromJsonElement(AppSettings.serializer(), JsonObject(legacyDefaults + fields))
        } ?: defaults
    } catch (_: IllegalArgumentException) {
        defaults
    }

    override val settings = store.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map(::read).distinctUntilChanged()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { it[key] = codec.encodeToString(AppSettings.serializer(), transform(read(it))) }
    }
}

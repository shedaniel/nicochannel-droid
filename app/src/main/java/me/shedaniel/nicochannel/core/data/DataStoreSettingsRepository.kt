package me.shedaniel.nicochannel.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import me.shedaniel.nicochannel.core.model.*
import java.io.IOException

private val Context.settingsStore by preferencesDataStore("nico_settings")

class DataStoreSettingsRepository(private val store: DataStore<Preferences>) : SettingsRepository {
    constructor(context: Context) : this(context.applicationContext.settingsStore)

    private val key = stringPreferencesKey("app_settings")
    private val defaults = AppSettings(
        cellularMaxQuality = VideoQuality.P720, danmakuOpacity = 0.85f, backgroundAudioEnabled = true,
    )

    private fun read(prefs: Preferences): AppSettings = try {
        prefs[key]?.decode<AppSettings>() ?: defaults
    } catch (_: SerializationException) {
        defaults
    }

    override val settings = store.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map(::read).distinctUntilChanged()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { it[key] = transform(read(it)).json() }
    }
}

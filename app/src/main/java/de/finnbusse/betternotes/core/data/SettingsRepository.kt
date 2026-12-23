package de.finnbusse.betternotes.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ToolState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json

/**
 * A settings file that cannot be parsed is replaced by empty settings (the defaults) instead of
 * failing every read and write from then on. Settings are not notes: losing them costs the user
 * a few choices, never content.
 */
internal val settingsCorruptionHandler = ReplaceFileCorruptionHandler<Preferences> { emptyPreferences() }

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = settingsCorruptionHandler,
)

/**
 * App preferences and the persisted tool state. Both are exposed as hot [StateFlow]s so UI and
 * the canvas can read the current value synchronously.
 */
class SettingsRepository(
    private val store: DataStore<Preferences>,
    scope: CoroutineScope,
) {
    constructor(context: Context, scope: CoroutineScope) : this(context.applicationContext.settingsStore, scope)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    val settings: StateFlow<AppSettings> = store.data
        .map { decode(it[KEY_SETTINGS]) { AppSettings() } }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, AppSettings())

    val toolState: StateFlow<ToolState> = store.data
        .map { decode(it[KEY_TOOLS]) { ToolState() } }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, ToolState())

    /**
     * The stored settings, read from disk. Unlike [settings], which starts with the defaults until
     * DataStore has been read, this suspends until the real values are known.
     */
    suspend fun loaded(): AppSettings = store.data.map { decode(it[KEY_SETTINGS]) { AppSettings() } }.first()

    /** Settings and tool state as they are on disk, for a copy of them; see [loaded]. */
    suspend fun stored(): Pair<AppSettings, ToolState> = store.data.first().let { prefs ->
        decode(prefs[KEY_SETTINGS]) { AppSettings() } to decode(prefs[KEY_TOOLS]) { ToolState() }
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs ->
            val current = decode(prefs[KEY_SETTINGS]) { AppSettings() }
            prefs[KEY_SETTINGS] = json.encodeToString(transform(current))
        }
    }

    suspend fun updateToolState(transform: (ToolState) -> ToolState) {
        store.edit { prefs ->
            val current = decode(prefs[KEY_TOOLS]) { ToolState() }
            prefs[KEY_TOOLS] = json.encodeToString(transform(current))
        }
    }

    private inline fun <reified T> decode(raw: String?, default: () -> T): T {
        if (raw.isNullOrEmpty()) return default()
        return try {
            json.decodeFromString<T>(raw)
        } catch (e: Exception) {
            default()
        }
    }

    private companion object {
        val KEY_SETTINGS = stringPreferencesKey("app_settings")
        val KEY_TOOLS = stringPreferencesKey("tool_state")
    }
}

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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    private val currentSettings = MutableStateFlow(AppSettings())
    private val currentTools = MutableStateFlow(ToolState())
    private val hasRead = MutableStateFlow(false)

    // What the file says, while a rehearsal shows something else.
    private var kept = AppSettings() to ToolState()
    private var isRehearsing = false
    private val turn = Mutex()

    val settings: StateFlow<AppSettings> = currentSettings.asStateFlow()
    val toolState: StateFlow<ToolState> = currentTools.asStateFlow()

    /** Whether [settings] and [toolState] are what is stored. Until the file has been read they are the defaults. */
    val isRead: StateFlow<Boolean> = hasRead.asStateFlow()

    init {
        scope.launch {
            try {
                store.data.collect {
                    turn.withLock {
                        kept = decode(it[KEY_SETTINGS]) { AppSettings() } to decode(it[KEY_TOOLS]) { ToolState() }
                        if (!isRehearsing) show()
                    }
                    hasRead.value = true
                }
            } finally {
                // A file that cannot be read leaves the defaults, and keeps nobody waiting.
                hasRead.value = true
            }
        }
    }

    /**
     * The stored settings, read from disk. Unlike [settings], which starts with the defaults
     * ([isRead]), this suspends until the real values are known.
     */
    suspend fun loaded(): AppSettings = store.data.map { decode(it[KEY_SETTINGS]) { AppSettings() } }.first()

    /** Settings and tool state as they are on disk, for a copy of them; see [loaded]. */
    suspend fun stored(): Pair<AppSettings, ToolState> = store.data.first().let { prefs ->
        decode(prefs[KEY_SETTINGS]) { AppSettings() } to decode(prefs[KEY_TOOLS]) { ToolState() }
    }

    /**
     * From now on [update] and [updateToolState] change only what the app shows, nothing that is stored: somebody goes
     * through the first steps of the app once more. [endRehearsal] shows again what is stored; so does the next start of
     * the app, if it does not come to that.
     */
    suspend fun rehearse() = turn.withLock { isRehearsing = true }

    suspend fun endRehearsal() = turn.withLock {
        isRehearsing = false
        show()
    }

    private fun show() {
        currentSettings.value = kept.first
        currentTools.value = kept.second
    }

    /** Whether there is a rehearsal, in which case [change] has been made there. */
    private suspend fun rehearsed(change: () -> Unit): Boolean = turn.withLock { isRehearsing.also { if (it) change() } }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        // With a chosen paper also in the fields that an earlier version of the app reads. Without
        // one these fields are the truth themselves, and what is stored is exactly what was asked.
        fun changed(current: AppSettings) = transform(current).let { s -> s.storedPaper?.let(s::withPaper) ?: s }
        if (rehearsed { currentSettings.value = changed(currentSettings.value) }) return
        store.edit { prefs -> prefs[KEY_SETTINGS] = json.encodeToString(changed(decode(prefs[KEY_SETTINGS]) { AppSettings() })) }
    }

    suspend fun updateToolState(transform: (ToolState) -> ToolState) {
        if (rehearsed { currentTools.value = transform(currentTools.value) }) return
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

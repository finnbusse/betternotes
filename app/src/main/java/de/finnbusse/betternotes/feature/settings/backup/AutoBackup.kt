package de.finnbusse.betternotes.feature.settings.backup

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.DatabaseUtils
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.UpkeepState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Why the last automatic backup did not happen. */
enum class AutoBackupError {
    /** The chosen folder is gone or the permission for it was revoked. */
    FOLDER_UNAVAILABLE,

    /** Writing the archive failed (disk full, provider error). */
    WRITE_FAILED,
}

/** Settings and outcome of automatic backups. */
data class AutoBackupState(
    val enabled: Boolean = false,
    /** Tree URI from `ACTION_OPEN_DOCUMENT_TREE` (persisted permission). */
    val folderUri: String? = null,
    val folderName: String? = null,
    val lastSuccessAt: Long? = null,
    val lastAttemptAt: Long? = null,
    /** Outcome of the last attempt; null = it succeeded (or none was made yet). */
    val lastError: AutoBackupError? = null,
    /** Library fingerprint at the last successful backup. */
    val lastFingerprint: String? = null,
    /** Notebooks with pages the last backup could not read ([BackupContent.incomplete]). */
    val incomplete: List<String> = emptyList(),
    /** File name of the newest backup that lacks nothing; null when none is known. */
    val lastComplete: String? = null,
    val running: Boolean = false,
)

/** The rules behind automatic backups. Pure, for tests. */
object AutoBackupRules {
    /** At most one automatic backup per day. */
    const val INTERVAL_MS = 24L * 60 * 60 * 1000

    /** After a failure, try again at the earliest after an hour (going to the background is frequent). */
    const val RETRY_MS = 60L * 60 * 1000

    /** When the last one is this old, the next goes on beside the user: it would not come to its end otherwise. */
    const val LATEST_MS = 36L * 60 * 60 * 1000

    /** On the charger so much time after the last one is enough: whoever charges every evening gets one every evening. */
    const val EARLY_MS = 18L * 60 * 60 * 1000

    /** Automatic backups kept in the folder; older ones are deleted. */
    const val KEEP = 3

    const val PREFIX = "BetterNotes-Auto-"
    private const val SUFFIX = ".zip"

    /** An archive being written carries this suffix until it is complete; only then it is renamed. */
    const val PARTIAL = ".part"

    /**
     * True when a backup should be written now: switched on with a folder, the library changed
     * since the last backup ([fingerprint] differs), the last backup is at least a day old ([interval],
     * or the clock went backwards), and no failed attempt was made within the last hour.
     */
    fun isDue(state: AutoBackupState, now: Long, fingerprint: String, interval: Long = INTERVAL_MS): Boolean {
        if (!state.enabled || state.folderUri == null) return false
        if (fingerprint == state.lastFingerprint) return false
        val sinceSuccess = state.lastSuccessAt?.let { now - it }
        if (sinceSuccess != null && sinceSuccess in 0 until interval) return false
        val sinceAttempt = state.lastAttemptAt?.let { now - it }
        if (state.lastError != null && sinceAttempt != null && sinceAttempt in 0 until RETRY_MS) return false
        return true
    }

    /**
     * From when on a backup is worth it; null when the library did not change. The first one into a
     * folder is made at once, after that there is one a day. It holds the whole library each time:
     * whoever charges in the evening gets it then, a little earlier.
     */
    fun dueAt(state: AutoBackupState, now: Long, changed: Boolean, charging: Boolean): Long? {
        if (!changed) return null
        val failed = state.lastAttemptAt?.takeIf { state.lastError != null && now - it in 0 until RETRY_MS }
        if (failed != null) return failed + RETRY_MS
        val last = state.lastSuccessAt?.takeIf { it <= now } ?: return now
        return last + if (charging) EARLY_MS else INTERVAL_MS
    }

    /** True when there is no backup in the folder yet, the last one is older than [LATEST_MS], or the clock went back. */
    fun isLate(state: AutoBackupState, now: Long): Boolean = state.lastSuccessAt?.let { now - it !in 0 until LATEST_MS } ?: true

    /** `BetterNotes-Auto-2026-12-07-1530.zip`: sorts by name in time order. */
    fun fileName(now: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        PREFIX + DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm").format(Instant.ofEpochMilli(now).atZone(zone)) + SUFFIX

    /** Name of the archive [fileName] while it is being written. */
    fun partialName(now: Long, zone: ZoneId = ZoneId.systemDefault()): String = fileName(now, zone) + PARTIAL

    /**
     * The automatic backups among [names] that are beyond the newest [keep], and every archive an
     * interrupted backup left half-written (those never count as backups). Files the user put
     * there (manual backups, anything else) are never touched, nor are those in [needed].
     */
    fun toDelete(names: List<String>, keep: Int = KEEP, needed: Set<String> = emptySet()): List<String> {
        val ours = names.filter { it.startsWith(PREFIX) }
        val partial = ours.filter { it.endsWith(SUFFIX + PARTIAL, ignoreCase = true) }
        val complete = ours.filter { it.endsWith(SUFFIX, ignoreCase = true) }.sortedDescending()
        return complete.drop(keep) - needed + partial
    }

    /**
     * The newest backup that lacks nothing once [written] is among [names]: [written] itself when
     * it is [whole], else the [known] one. Before the first incomplete backup every one was whole.
     */
    fun lastComplete(names: List<String>, written: String, whole: Boolean, known: String?): String? {
        if (whole) return written
        return known ?: names.filter { it.startsWith(PREFIX) && it.endsWith(SUFFIX, ignoreCase = true) && it != written }.maxOrNull()
    }
}

/**
 * Automatic backups into a folder the user chose: when [AutoBackupRules.dueAt] says so
 * ([de.finnbusse.betternotes.app.Upkeep]), a backup is written with [BackupManager] and older automatic
 * backups beyond the newest three are removed. While pages of a notebook cannot be read, the last
 * backup that still holds them all stays, however old it gets. Never blocks or crashes the app; the
 * outcome is shown in settings ([state]).
 */
class AutoBackup(
    private val app: AppContainer,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val prefs: SharedPreferences by lazy { app.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val _state by lazy { MutableStateFlow(load()) }

    /** Current settings and outcome (hot). */
    val state: StateFlow<AutoBackupState> get() = _state.asStateFlow()

    private val running = Mutex()

    @Volatile
    private var heldOff = false

    /** See [holdOff]. */
    val isHeldOff: Boolean get() = heldOff

    /**
     * Holds automatic backups off (true) while the user picks a backup to restore: opening the
     * file picker sends the app to the background, which must not start a backup then.
     */
    fun holdOff(held: Boolean) {
        heldOff = held
    }

    /** Switches automatic backups on or off; on requires a folder. */
    fun setEnabled(enabled: Boolean) {
        save { it.copy(enabled = enabled && it.folderUri != null) }
    }

    /**
     * Stores the folder picked with `ACTION_OPEN_DOCUMENT_TREE`, keeps the permission across
     * restarts and switches automatic backups on.
     */
    suspend fun setFolder(treeUri: Uri) {
        val resolver = app.context.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val taken = runCatching { resolver.takePersistableUriPermission(treeUri, flags) }.isSuccess
        val previous = _state.value.folderUri
        if (previous != null && previous != treeUri.toString()) {
            runCatching { resolver.releasePersistableUriPermission(Uri.parse(previous), flags) }
        }
        val name = withContext(io) { displayName(treeUri) }
        save {
            it.copy(
                enabled = true,
                folderUri = treeUri.toString(),
                folderName = name,
                lastError = if (taken) null else AutoBackupError.FOLDER_UNAVAILABLE,
                lastAttemptAt = null,
                // A new folder holds none of our backups yet: the next background write one.
                lastFingerprint = null,
                lastSuccessAt = null,
                incomplete = emptyList(),
                lastComplete = null,
            )
        }
    }

    /** What [Upkeep] decides by; null while there are no backups into a folder. [library] is what it is like now ([fingerprint]). */
    internal fun need(library: String?): UpkeepState.Folder? =
        _state.value.takeIf { it.enabled && it.folderUri != null }?.let { UpkeepState.Folder(it, changed = library != null && library != it.lastFingerprint) }

    /**
     * Writes a backup when one is due, [interval] after the last one. Returns true when one was
     * written. When [mayGoOn] says no (the user is back), it stops and begins anew the next time,
     * unless the last backup is older than [AutoBackupRules.LATEST_MS]: on a tablet that is never left
     * alone for long it would otherwise never come to its end.
     */
    suspend fun runIfDue(now: Long = System.currentTimeMillis(), interval: Long = AutoBackupRules.INTERVAL_MS, mayGoOn: () -> Boolean = { true }): Boolean {
        if (heldOff || !running.tryLock()) return false
        try {
            val current = _state.value
            if (!current.enabled || current.folderUri == null) return false
            val late = AutoBackupRules.isLate(current, now)
            return app.upkeep.inTurn { runInTurn(current, now, interval) { late || mayGoOn() } }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "automatic backup failed: ${e.javaClass.simpleName}")
            return false
        } finally {
            running.unlock()
        }
    }

    private suspend fun runInTurn(current: AutoBackupState, now: Long, interval: Long, mayGoOn: () -> Boolean): Boolean {
        if (!mayGoOn()) return false
        // The whole backup holds the restore lock: a restore waits for it (or it skips while
        // a restore runs), so the archive never mixes two libraries and pages are never
        // saved and closed at the same time.
        if (!app.restoreLock.tryLock()) return false
        try {
            // A library left between two states by a restore must not push out good backups.
            if (!BackupManager(app, io).settleRestore()) return false
            // Neither must one whose lost database could not be rebuilt yet.
            if (!app.librarySafety.isComplete) return false
            val fingerprint = withContext(io) { runCatching { fingerprint() }.getOrNull() } ?: return false
            if (!AutoBackupRules.isDue(current, now, fingerprint, interval)) return false
            val library = app.files.notes.libraryName
            // The lock is free while the pen writes: a restore may have exchanged the library then.
            return backUp(Uri.parse(current.folderUri), now, fingerprint) { mayGoOn() && (!app.upkeep.letThePenGoFirst(locked = true) || app.files.notes.libraryName == library) }
        } finally {
            app.restoreLock.unlock()
        }
    }

    private suspend fun backUp(tree: Uri, now: Long, fingerprint: String, mayGoOn: () -> Boolean): Boolean {
        _state.update { it.copy(running = true) }
        val outcome = withContext(io) { write(tree, now, mayGoOn) }
        _state.update { it.copy(running = false) }
        save {
            when (outcome) {
                is Outcome.Written -> it.copy(
                    lastSuccessAt = now,
                    lastAttemptAt = now,
                    lastError = null,
                    lastFingerprint = fingerprint,
                    incomplete = outcome.incomplete,
                    lastComplete = outcome.lastComplete,
                )
                is Outcome.Failed -> it.copy(lastAttemptAt = now, lastError = outcome.error)
                // Nothing went wrong, and nothing is there: due as before.
                Outcome.Stopped -> it
            }
        }
        return outcome is Outcome.Written
    }

    private sealed interface Outcome {
        class Written(val incomplete: List<String>, val lastComplete: String?) : Outcome
        class Failed(val error: AutoBackupError) : Outcome
        data object Stopped : Outcome
    }

    /** Writes the archive and prunes old ones. Runs on [io]. */
    private suspend fun write(tree: Uri, now: Long, mayGoOn: () -> Boolean): Outcome {
        val resolver = app.context.contentResolver
        val parent = try {
            DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        } catch (e: IllegalArgumentException) {
            return Outcome.Failed(AutoBackupError.FOLDER_UNAVAILABLE)
        }
        // Written under a temporary name and renamed once complete: a backup cut short (the
        // process frozen or killed in the background) never looks like a backup and never
        // pushes a good one out; prune() clears what it left.
        val target = try {
            DocumentsContract.createDocument(resolver, parent, PARTIAL_MIME_TYPE, AutoBackupRules.partialName(now))
        } catch (e: Exception) {
            null
        } ?: return Outcome.Failed(AutoBackupError.FOLDER_UNAVAILABLE)
        val name = AutoBackupRules.fileName(now)
        val content = try {
            val output = resolver.openOutputStream(target, "w") ?: throw java.io.IOException("no stream")
            val content = output.use { BackupManager(app, io).exportTo(it, mayGoOn) }
            DocumentsContract.renameDocument(resolver, target, name) ?: throw java.io.IOException("not renamed")
            content
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, target) }
            if (e is ExportStopped) return Outcome.Stopped
            return Outcome.Failed(if (e is SecurityException) AutoBackupError.FOLDER_UNAVAILABLE else AutoBackupError.WRITE_FAILED)
        }
        return Outcome.Written(content.incomplete, prune(tree, name, whole = content.incomplete.isEmpty()))
    }

    /**
     * Deletes automatic backups beyond the newest [AutoBackupRules.KEEP]; failures are ignored.
     * [written] is the one just made, [whole] whether it lacks nothing. Returns the name of the
     * newest one that lacks nothing; that one stays.
     */
    private fun prune(tree: Uri, written: String, whole: Boolean): String? {
        val resolver = app.context.contentResolver
        var lastComplete = if (whole) written else _state.value.lastComplete
        runCatching {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val found = mutableMapOf<String, String>()
            resolver.query(
                children,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) found[cursor.getString(1) ?: continue] = cursor.getString(0) ?: continue
            }
            val names = found.keys.toList()
            lastComplete = AutoBackupRules.lastComplete(names, written, whole, lastComplete)
            AutoBackupRules.toDelete(names, needed = setOfNotNull(written, lastComplete)).forEach { name ->
                val id = found[name] ?: return@forEach
                runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
            }
        }
        return lastComplete
    }

    private fun displayName(tree: Uri): String? = runCatching {
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        app.context.contentResolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: tree.lastPathSegment?.substringAfterLast(':')?.takeIf { it.isNotBlank() }

    /**
     * Changes whenever the library content changes: documents, pages, folders, tags, recordings,
     * stickers and own papers (counts and newest modification times). What is in the notebooks [without] does
     * not count.
     */
    internal fun fingerprint(without: Set<String> = emptySet()): String {
        val ids = without.sorted().joinToString { DatabaseUtils.sqlEscapeString(it) }
        fun of(table: String, notebook: String = "docId") = if (without.isEmpty()) table else "$table WHERE $notebook NOT IN ($ids)"
        val documents = of("documents", "id")
        val sql = "SELECT " + listOf(
            "(SELECT COUNT(*) FROM $documents)",
            "(SELECT IFNULL(MAX(modifiedAt), 0) FROM $documents)",
            "(SELECT IFNULL(SUM(IFNULL(trashedAt, 0)), 0) FROM $documents)",
            "(SELECT COUNT(*) FROM ${of("pages")})",
            "(SELECT IFNULL(MAX(modifiedAt), 0) FROM ${of("pages")})",
            "(SELECT COUNT(*) FROM folders)",
            "(SELECT IFNULL(MAX(modifiedAt), 0) FROM folders)",
            "(SELECT COUNT(*) FROM tags)",
            "(SELECT COUNT(*) FROM ${of("document_tags")})",
            "(SELECT COUNT(*) FROM ${of("recordings")})",
        ).joinToString(" || ':' || ")
        val database = app.db.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
        }
        val stickers = BackupFiles.select(app.files.stickersDir).let { files -> "${files.size}:${files.maxOfOrNull { it.lastModified() } ?: 0}" }
        return "$database:$stickers"
    }

    // ------------------------------------------------------------------ persistence

    private fun load(): AutoBackupState = AutoBackupState(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        folderUri = prefs.getString(KEY_FOLDER, null),
        folderName = prefs.getString(KEY_FOLDER_NAME, null),
        lastSuccessAt = prefs.getLong(KEY_SUCCESS, -1).takeIf { it >= 0 },
        lastAttemptAt = prefs.getLong(KEY_ATTEMPT, -1).takeIf { it >= 0 },
        lastError = prefs.getString(KEY_ERROR, null)?.let { name -> AutoBackupError.entries.firstOrNull { it.name == name } },
        lastFingerprint = prefs.getString(KEY_FINGERPRINT, null),
        incomplete = prefs.getStringSet(KEY_INCOMPLETE, null).orEmpty().sorted(),
        lastComplete = prefs.getString(KEY_COMPLETE, null),
    )

    private fun save(transform: (AutoBackupState) -> AutoBackupState) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putString(KEY_FOLDER, next.folderUri)
            .putString(KEY_FOLDER_NAME, next.folderName)
            .putLong(KEY_SUCCESS, next.lastSuccessAt ?: -1)
            .putLong(KEY_ATTEMPT, next.lastAttemptAt ?: -1)
            .putString(KEY_ERROR, next.lastError?.name)
            .putString(KEY_FINGERPRINT, next.lastFingerprint)
            .putStringSet(KEY_INCOMPLETE, next.incomplete.toSet())
            .putString(KEY_COMPLETE, next.lastComplete)
            .apply()
    }

    private companion object {
        const val TAG = "AutoBackup"

        /** Generic type while writing, so providers do not append ".zip" to the temporary name. */
        const val PARTIAL_MIME_TYPE = "application/octet-stream"
        const val PREFS = "auto_backup"
        const val KEY_ENABLED = "enabled"
        const val KEY_FOLDER = "folder"
        const val KEY_FOLDER_NAME = "folder_name"
        const val KEY_SUCCESS = "last_success"
        const val KEY_ATTEMPT = "last_attempt"
        const val KEY_ERROR = "last_error"
        const val KEY_FINGERPRINT = "last_fingerprint"
        const val KEY_INCOMPLETE = "last_incomplete"
        const val KEY_COMPLETE = "last_complete"
    }
}

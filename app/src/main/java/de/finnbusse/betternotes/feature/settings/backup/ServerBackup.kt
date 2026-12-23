package de.finnbusse.betternotes.feature.settings.backup

import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.Base64
import android.util.Log
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.db.SearchKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** How a sync ended. */
sealed interface SyncOutcome {
    /** The server now holds the current library. */
    data object Done : SyncOutcome

    /**
     * The server holds the library as it is on disk, but [waiting] notebooks have ink that could
     * not be saved yet, or could not be archived this time; they are tried again.
     */
    data class Partial(val waiting: Int) : SyncOutcome

    /** Switched off, not set up, or another sync is running. */
    data object Skipped : SyncOutcome

    /** A restore got in between, or the folder changed meanwhile; try again later. */
    data object Busy : SyncOutcome
    data class Failed(val problem: ServerProblem) : SyncOutcome
}

/**
 * What the server holds, for the restore list: [index] names only archives that are there.
 * [lost] are notebooks whose newest archive is missing; [index] has an older version of them,
 * or none.
 */
data class RemoteBackup(val index: RemoteIndex, val lost: List<RemoteDocument> = emptyList())

/** Titles of notebooks a full restore could not bring back as they were. */
data class RestoreGaps(
    /** No complete archive of them is left on the server. */
    val missing: List<String> = emptyList(),
    /** They came back in an older version, because the newest archive is missing or damaged. */
    val older: List<String> = emptyList(),
)

/**
 * Incremental backup of the library to a WebDAV server (IServ, Nextcloud, …).
 *
 * Remote layout below the chosen folder:
 * ```
 * index.json                    library structure, every document with its archive (written last)
 * library-<fingerprint>.zip     folders, tags, stickers, settings
 * docs/<docId>-<fingerprint>.zip one document: its rows and files, a backup archive of its own
 * ```
 * Archive names carry their content fingerprint, so an upload never replaces anything the current
 * index refers to. Every upload goes to `<name>.part` first and is moved into place; the index is
 * written after all archives, and only then are archives nobody refers to any more deleted. A
 * sync cut short at any point therefore leaves the previous index with all its archives intact.
 * A library that a restore left between two states is never looked at: a sync brings the restore
 * to its end first ([BackupManager.recoverInterruptedRestore]) or does nothing.
 *
 * The index decides what survives. What a sync makes of it is [ServerMerge]: uploads over
 * anything but this device's own last version are conflicts that keep both versions, a notebook
 * that disappears here stays restorable for 30 days of the server's clock, and many missing at
 * once are left alone until the user answers ([SyncState.missing]) while everything else is
 * backed up. Around it:
 *
 * - A missing or unreadable index next to archives, or where this device wrote one, is never a
 *   new folder ([ServerProblem.INDEX_LOST]); it can be made again from the archives.
 * - Archives of this app that no index names (another device's unfinished sync, a lost index) are
 *   taken into the index, never deleted on sight; the restore list shows them too.
 * - An archive that is missing or damaged costs a restore that one version, not everything
 *   ([assemble]).
 * - On a full server, versions whose time is over make room first, and a notebook that still
 *   does not fit keeps no other from being backed up ([uploadChanges]).
 * - Only archives an index named or this device uploaded, and unfinished uploads of this app
 *   (`…-<fingerprint>.zip.part`), are ever deleted. Foreign files are not touched.
 *
 * Never blocks the main thread and never throws; the outcome is in [status].
 */
class ServerBackup(
    private val app: AppContainer,
    private val cipher: SecretCipher = KeystoreCipher(),
    private val httpClient: OkHttpClient = WebDavClient.defaultHttpClient,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val manager by lazy { BackupManager(app, io) }

    private val configFile: File get() = File(app.files.docsRoot.parentFile, CONFIG_FILE)
    private val stateFile: File get() = File(app.context.noBackupFilesDir, STATE_FILE)
    private val recordsFile: File get() = File(app.context.noBackupFilesDir, RECORDS_FILE)
    private val workDir: File get() = File(app.context.cacheDir, "server-backup")

    private val fileLock = Any()
    private val _status by lazy { MutableStateFlow(statusOf(loadConfig(), loadState())) }

    /** Settings, last outcome and progress (hot). */
    val status: StateFlow<ServerBackupStatus> get() = _status.asStateFlow()

    /** One sync or server restore at a time. */
    private val busy = Mutex()

    /** Called for every library file a sync reads (tests count them). */
    internal var onFileRead: ((String) -> Unit)? = null

    // ------------------------------------------------------------------ settings

    /** Stores address, user and folder; [password] null keeps the stored one. */
    fun saveAccount(address: String, user: String, folder: String, password: String?) {
        val encrypted = password?.let { plain ->
            runCatching { Base64.encodeToString(cipher.encrypt(plain.toByteArray()), Base64.NO_WRAP) }.getOrNull()
        }
        updateConfig {
            it.copy(
                address = address.trim(),
                user = user.trim(),
                folder = folder.trim().trim('/').ifEmpty { ServerConfig.DEFAULT_FOLDER },
                passwordData = if (password != null) encrypted else it.passwordData,
                enabled = true,
            )
        }
        updateState { state -> state.copy(lastProblem = null) }
    }

    fun setEnabled(enabled: Boolean) = updateConfig { it.copy(enabled = enabled && it.configured) }

    fun setWifiOnly(wifiOnly: Boolean) = updateConfig { it.copy(wifiOnly = wifiOnly) }

    /** Forgets address, user and password (the server copy stays where it is). */
    fun signOut() {
        updateConfig { ServerConfig(wifiOnly = it.wifiOnly) }
        updateState { it.fresh(target = null) }
    }

    /**
     * After [ServerProblem.OTHER_DEVICE]: this device takes over the folder. Its next sync merges:
     * notebooks only the other device has stay on the server unchanged; where a notebook differs,
     * the newer version is the current one and both stay restorable ([ServerMerge]).
     */
    suspend fun takeOver(): ServerProblem? = withContext(io) {
        val config = loadConfig()
        val client = client(config) ?: return@withContext ServerProblem.PASSWORD_NEEDED
        try {
            val remote = readIndex(client, config.folderPath).index
            updateState { it.forTarget(config.target).copy(indexWriteId = remote?.writeId, lastProblem = null) }
            null
        } catch (e: SyncProblem) {
            e.problem
        } catch (e: WebDavException) {
            ServerProblem.of(e.failure)
        }
    }

    /** After [ServerProblem.INDEX_LOST]: the next sync makes a new index from the archives on the server. */
    fun rebuildIndex() = updateState { it.copy(rebuildIndex = true, lastProblem = null) }

    /** The user deleted the notebooks asked about ([ServerBackupStatus.missing]): the next sync marks them. */
    fun confirmMissing() = updateState { it.copy(missing = emptySet(), missingConfirmed = it.missingConfirmed + it.missing) }

    /**
     * The library was replaced by a restore: nothing on the server is this device's last version
     * any more. Notebooks the restored library lacks were not deleted by the user and are carried
     * over; those that differ are conflicts; what an interrupted sync left on the server is taken
     * into the index. A sync running right now notices the new generation and writes no index.
     */
    fun onLibraryReplaced() = updateState {
        it.copy(
            libraryGeneration = it.libraryGeneration + 1,
            uploaded = emptyMap(),
            base = emptyMap(),
            libraryBase = null,
            missing = emptySet(),
            missingConfirmed = emptySet(),
        )
    }

    /**
     * The app went to the background: queue a sync when switched on and the library changed.
     * Main-safe: reading the settings waits for a running sync's lock, so it runs on [io].
     */
    suspend fun onAppBackground() = withContext(io) {
        val config = loadConfig()
        if (config.enabled && config.configured && libraryChanged()) ServerBackupWorker.schedule(app.context, config.wifiOnly)
    }

    /** "Back up now": queues a sync that waits only for any network. */
    fun backUpNow() {
        val config = loadConfig()
        if (!config.enabled || !config.configured || _status.value.running) return
        ServerBackupWorker.schedule(app.context, config.wifiOnly, now = true)
    }

    /** True when the library changed since the last successful sync (cheap). */
    internal fun libraryChanged(): Boolean {
        val fingerprint = runCatching { app.autoBackup.fingerprint() }.getOrNull() ?: return true
        return fingerprint != loadState().libraryFingerprint
    }

    // ---------------------------------------------------------------- connection

    /**
     * Checks [address] with [user] and [password]: reachable, WebDAV, credentials, and that the
     * folder can be created and written. With [iservDomain] both IServ address forms are tried.
     */
    suspend fun testConnection(address: String, user: String, password: String?, folder: String, iservDomain: String? = null): ConnectionResult =
        withContext(io) {
            val secret = password ?: loadConfig().passwordData?.let(::decryptPassword) ?: return@withContext ConnectionResult(ServerProblem.PASSWORD_NEEDED, address)
            val candidates = iservDomain?.let(IServ::candidates)?.takeIf { it.isNotEmpty() } ?: listOf(address)
            val path = ServerConfig(folder = folder).folderPath
            val results = ArrayList<ConnectionResult>()
            for (candidate in candidates) {
                val problem = check(candidate, user, secret, path)
                if (problem == null) return@withContext ConnectionResult(null, candidate)
                results += ConnectionResult(problem, candidate)
            }
            // Of the forms tried, report the one that got furthest (a server that answered).
            results.firstOrNull { it.problem != ServerProblem.ADDRESS_NOT_FOUND && it.problem != ServerProblem.NO_WEBDAV }
                ?: results.firstOrNull { it.problem == ServerProblem.NO_WEBDAV }
                ?: results.firstOrNull()
                ?: ConnectionResult(ServerProblem.ADDRESS_NOT_FOUND, address)
        }

    private fun check(address: String, user: String, password: String, folder: List<String>): ServerProblem? {
        val client = try {
            WebDavClient(address, user, password, httpClient)
        } catch (e: WebDavException) {
            return ServerProblem.of(e.failure)
        }
        try {
            client.propfind(emptyList(), depth = 0)
        } catch (e: WebDavException) {
            return ServerProblem.of(e.failure)
        }
        return try {
            client.mkcolRecursive(folder)
            val probe = folder + PROBE
            client.put(probe, "BetterNotes".toByteArray())
            client.delete(probe)
            null
        } catch (e: WebDavException) {
            ServerProblem.of(e.failure, writing = true)
        }
    }

    // ---------------------------------------------------------------------- sync

    /** Brings the server up to date. Never throws. */
    suspend fun sync(): SyncOutcome {
        val config = loadConfig()
        if (!config.enabled || !config.configured) return SyncOutcome.Skipped
        if (!busy.tryLock()) return SyncOutcome.Skipped
        val now = clock()
        try {
            val client = client(config) ?: return fail(ServerProblem.PASSWORD_NEEDED, now)
            _status.update { it.copy(running = true, progress = null) }
            // The worker may be what started this process after it was killed during a restore.
            if (!manager.recoverInterruptedRestore()) return SyncOutcome.Busy
            val quick = withContext(io) { runCatching { app.autoBackup.fingerprint() }.getOrNull() }
            val result = withContext(io) { syncBlocking(client, config) }
                ?: return SyncOutcome.Busy
            updateState {
                it.copy(
                    lastSuccessAt = if (result.full) it.lastSuccessAt else now,
                    lastAttemptAt = now,
                    lastProblem = if (result.full) ServerProblem.QUOTA else null,
                    // Something is still to do: the next background sync must not be skipped.
                    libraryFingerprint = if (result.waiting.isEmpty() && !result.full) quick else null,
                    documents = result.index.liveDocuments.size,
                    bytes = result.index.size,
                    waiting = result.waiting,
                    damaged = result.damaged,
                )
            }
            return when {
                result.full -> SyncOutcome.Failed(ServerProblem.QUOTA)
                result.waiting.isEmpty() -> SyncOutcome.Done
                else -> SyncOutcome.Partial(result.waiting.size)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: SyncProblem) {
            return fail(e.problem, now)
        } catch (e: WebDavException) {
            return fail(ServerProblem.of(e.failure, writing = true), now)
        } catch (e: Exception) {
            Log.w(TAG, "server backup failed: ${e.javaClass.simpleName}")
            return fail(ServerProblem.LOCAL_STORAGE, now)
        } finally {
            _status.update { it.copy(running = false, progress = null) }
            workDir.deleteRecursively()
            busy.unlock()
        }
    }

    private fun fail(problem: ServerProblem, now: Long): SyncOutcome {
        updateState { it.copy(lastAttemptAt = now, lastProblem = problem) }
        return SyncOutcome.Failed(problem)
    }

    private class SyncProblem(val problem: ServerProblem) : Exception(problem.name)

    /** The library, or the index on the server, was replaced while a sync was running. */
    private class Busy : Exception()

    /** [full]: the server had no room for everything; [index] says what it holds now. */
    private class SyncResult(val index: RemoteIndex, val waiting: List<String>, val damaged: List<String>, val full: Boolean)

    /** The sync itself; null when a restore or another writer got in the way. */
    private suspend fun syncBlocking(client: WebDavClient, config: ServerConfig): SyncResult? {
        updateState { it.forTarget(config.target) }
        val state = loadState()
        client.mkcolRecursive(config.folderPath + DOCS)
        val folder = lookAt(client, config.folderPath, ownUploads = state.uploaded.keys)
        if (folder.index != null && folder.index.deviceId != state.deviceId && folder.index.writeId != state.indexWriteId) {
            throw SyncProblem(ServerProblem.OTHER_DEVICE)
        }

        workDir.apply { deleteRecursively(); mkdirs() }
        val scan = LibraryScan(loadRecords(), clock(), empty = File(workDir, "empty").apply { createNewFile() }, onRead = { onFileRead?.invoke(it.path) })
        try {
            val plan = withLibrary(state) { saved -> localPlan(scan, saved) }
            var before = startingIndex(client, folder, state, plan)
            val mine = uploadChanges(client, folder, state, before, plan, scan) {
                makeRoom(client, folder, state, before, plan)?.also { before = it } != null
            }
            if (mine.full && !mine.arrived) throw SyncProblem(ServerProblem.QUOTA)
            val merged = merge(client, folder, state, before, plan, mine)
            writeIndex(client, folder, state, before, merged)
            return SyncResult(
                index = merged.index,
                waiting = plan.notebooks.filter { it.id in mine.waiting || it.id in plan.unsaved }.map { it.title },
                damaged = mine.notebooks.values.filter { it.damaged.isNotEmpty() }.map { it.title },
                full = mine.full,
            )
        } catch (e: Busy) {
            return null
        } finally {
            saveRecords(scan.records)
        }
    }

    /** What the folder on the server holds. */
    private class Folder(
        val root: List<String>,
        /** Null when there is no readable one. */
        val index: RemoteIndex?,
        /** There is an `index.json`, but it is damaged or not ours. */
        val unreadable: Boolean,
        val docs: List<DavEntry>,
        val top: List<DavEntry>,
        ownUploads: Set<String>,
    ) {
        /** Id of the index that has to be in the folder still when this sync writes its own. */
        var writeId: String? = index?.writeId

        /** Names of all notebook archives in the folder. */
        val docNames = docs.filter { !it.isCollection }.mapTo(HashSet()) { it.name }

        /** Complete archives of this app that the index does not name and this device did not leave there. */
        private val known = index?.archives.orEmpty() + ownUploads
        val strayNotebooks = docs.filter { !it.isCollection && ARCHIVE_NAME.matches(it.name) && it.name !in known }
        val strayLibraries = top.filter { !it.isCollection && it.name.startsWith(LIBRARY_PREFIX) && ARCHIVE_NAME.matches(it.name) && it.name !in known }
        val hasStrays = strayNotebooks.isNotEmpty() || strayLibraries.isNotEmpty()
    }

    private fun lookAt(client: WebDavClient, root: List<String>, ownUploads: Set<String>): Folder {
        val file = readIndex(client, root)
        return Folder(root, file.index, file.unreadable, client.list(root + DOCS).orEmpty(), client.list(root).orEmpty(), ownUploads)
    }

    /**
     * The index this sync goes on from: the one in the folder, or none for a new folder. An index
     * that must have been there and is not is only made anew when the user asked for it.
     */
    private suspend fun startingIndex(client: WebDavClient, folder: Folder, state: SyncState, plan: Plan): RemoteIndex {
        if (plan.notebooks.isEmpty() && (folder.hasStrays || folder.index?.liveDocuments.orEmpty().isNotEmpty())) {
            throw SyncProblem(ServerProblem.EMPTY_LIBRARY)
        }
        val lost = folder.index == null && (folder.unreadable || folder.hasStrays || state.indexWriteId != null)
        if (lost && !state.rebuildIndex) throw SyncProblem(ServerProblem.INDEX_LOST)
        val index = adoptStrays(client, folder)
        // Of this device's notebooks only versions that are there count: it brings the newest one
        // again, and that must not lose against an archive nobody has any more.
        val here = plan.notebooks.mapTo(HashSet()) { it.id }
        return index.copy(
            documents = index.documents.mapNotNull { doc ->
                if (doc.id !in here || doc.archive in folder.docNames) doc else ServerMerge.present(doc) { it.archive in folder.docNames }
            },
        )
    }

    /** The index with every archive in the folder accounted for ([ServerMerge.adopt]). */
    private suspend fun adoptStrays(client: WebDavClient, folder: Folder): RemoteIndex {
        val index = folder.index ?: RemoteIndex()
        if (!folder.hasStrays) return index
        val notebooks = folder.strayNotebooks.sortedByDescending { it.lastModified ?: 0 }.mapNotNull { entry ->
            currentCoroutineContext().ensureActive()
            describe(client, folder.root, entry)
        }
        val libraries = folder.strayLibraries.sortedByDescending { it.lastModified ?: 0 }
            .map { RemoteArchive(archive = it.name, fingerprint = ARCHIVE_NAME.matchEntire(it.name)!!.groupValues[2], size = it.size.coerceAtLeast(0)) }
        return ServerMerge.adopt(index, notebooks, libraries, client.serverTime)
    }

    /** What the notebook archive [entry] holds, read from its first few kilobytes; null when it is damaged. */
    private fun describe(client: WebDavClient, root: List<String>, entry: DavEntry): RemoteDocument? {
        val row = try {
            client.stream(root + DOCS + entry.name, ::documentRow)
        } catch (e: WebDavException) {
            if (e.failure == WebDavFailure.NOT_FOUND) null else throw e
        } ?: return null
        val (id, fingerprint) = ARCHIVE_NAME.matchEntire(entry.name)!!.destructured
        return notebookOf(row, fingerprint, size = entry.size.coerceAtLeast(0)).takeIf { it.id == id }
    }

    private fun documentRow(archive: InputStream): JsonObject? = try {
        val zip = ZipInputStream(BufferedInputStream(archive))
        generateSequence { zip.nextEntry }.firstOrNull { it.name == BackupManager.DB_DIR + "documents.json" }
            ?.let { json.decodeToSequence<JsonObject>(zip, DecodeSequenceMode.ARRAY_WRAPPED).firstOrNull() }
    } catch (e: ZipException) {
        null
    } catch (e: EOFException) {
        null
    } catch (e: IllegalArgumentException) { // SerializationException included
        null
    }

    /**
     * This device's versions as they are on the server after the uploads, by notebook. [waiting]
     * are those that could not be archived or did not fit, [gone] those that were deleted
     * meanwhile. [library] is null when it did not fit. [full]: the server had no room for
     * something; [arrived]: something new is there.
     */
    private class Uploaded(
        val notebooks: Map<String, RemoteDocument>,
        val library: RemoteArchive?,
        val waiting: Set<String>,
        val gone: Set<String>,
        val full: Boolean,
        val arrived: Boolean,
    )

    /**
     * Uploads what the server does not have yet, one archive at a time (built, uploaded, deleted
     * locally). When the server is full, [makeRoom] is asked once; what still does not fit waits,
     * and smaller archives are tried.
     */
    private suspend fun uploadChanges(
        client: WebDavClient,
        folder: Folder,
        state: SyncState,
        before: RemoteIndex,
        plan: Plan,
        scan: LibraryScan,
        makeRoom: suspend () -> Boolean,
    ): Uploaded {
        val documents = before.documents.associateBy { it.id }
        val present = (folder.docs + folder.top).associate { it.name to it.size }
        val notebooks = HashMap<String, RemoteDocument>()
        val waiting = HashSet<String>()
        val gone = HashSet<String>()

        val changed = plan.notebooks.filter { notebook ->
            val there = documents[notebook.id]?.versions?.firstOrNull { it.archive == notebook.archive && present.has(it) }
            if (there != null) notebooks[notebook.id] = notebook.copy(size = there.size)
            there == null
        }
        val sameLibrary = before.library.current.takeIf { it.archive == plan.library.archive && present.has(it) }
        val steps = changed.size + (if (sameLibrary == null) 1 else 0)
        val file = File(workDir, "archive$ZIP")
        fun progress(step: Int) = { part: Float -> _status.update { it.copy(progress = (step + part) / steps) } }
        var tooLarge = Long.MAX_VALUE
        var askedForRoom = false
        var arrived = false

        /** The size of the archive in [file] on the server as [name]; null when there is no room for it. */
        suspend fun send(dir: List<String>, name: String, step: Int): Long? {
            while (true) {
                if (file.length() >= tooLarge) return null
                try {
                    return upload(client, dir, name, file, present, state, progress(step)).also { arrived = true }
                } catch (e: WebDavException) {
                    if (e.failure != WebDavFailure.QUOTA) throw e
                }
                if (askedForRoom || !makeRoom()) tooLarge = file.length()
                askedForRoom = true
            }
        }

        changed.forEachIndexed { step, notebook ->
            currentCoroutineContext().ensureActive()
            val built = try {
                withLibrary(state) { buildNotebook(notebook.id, file, scan) }
            } catch (e: IOException) {
                Log.w(TAG, "a notebook could not be archived: ${e.javaClass.simpleName}")
                waiting += notebook.id
                return@forEachIndexed
            }
            if (built == null) {
                gone += notebook.id
            } else {
                val size = send(folder.root + DOCS, built.archive, step)
                if (size != null) notebooks[notebook.id] = built.copy(size = size) else waiting += notebook.id
            }
        }
        val library = if (sameLibrary != null) {
            plan.library.copy(size = sameLibrary.size)
        } else {
            val built = withLibrary(state) { buildLibrary(file, scan) }
            send(folder.root, built.archive, changed.size)?.let { built.copy(size = it) }
        }
        file.delete()
        _status.update { it.copy(progress = 1f) }
        return Uploaded(notebooks, library, waiting, gone, full = tooLarge != Long.MAX_VALUE, arrived)
    }

    /**
     * The server is full: takes out of the index what may leave it anyway ([ServerMerge.expire])
     * and deletes those archives. Returns the index that is in the folder now, or null when
     * nothing was to be gained. The rest of the index stays the other sync's, so what this one
     * makes of it is the same as before.
     */
    private suspend fun makeRoom(client: WebDavClient, folder: Folder, state: SyncState, before: RemoteIndex, plan: Plan): RemoteIndex? {
        if (folder.index == null) return null
        val now = client.serverTime
        val writtenAt = clock()
        val slim = ServerMerge.expire(
            ServerMerge.onClock(before, now, writtenAt),
            needed = state.base.values.toSet() + loadState().uploaded.keys,
            held = plan.notebooks.filter { it.damaged.isNotEmpty() }.mapTo(HashSet()) { it.id } + state.missing,
            holdLibrary = plan.library.damaged.isNotEmpty() || state.missing.isNotEmpty(),
            now = now,
        ).copy(writeId = UUID.randomUUID().toString(), createdAt = writtenAt)
        val spare = before.archives - slim.archives
        if (spare.isEmpty()) return null
        checkUntouched(client, folder, state)
        try {
            putIndex(client, folder.root, slim)
        } catch (e: WebDavException) {
            if (e.failure != WebDavFailure.QUOTA) throw e
            // Not even room for the index. Their time is over, and a restore copes with their absence.
            cleanUp(client, folder, spare)
            putIndex(client, folder.root, slim)
        }
        folder.writeId = slim.writeId
        updateState { if (it.libraryGeneration == state.libraryGeneration) it.copy(indexWriteId = slim.writeId) else it }
        cleanUp(client, folder, spare)
        return slim
    }

    /** True when [version] is completely in the folder listing this is (sizes by name). */
    private fun Map<String, Long>.has(version: RemoteVersion): Boolean = this[version.archive].let { it != null && (it < 0 || it == version.size) }

    /**
     * Uploads [file] as [name], unless exactly that archive already reached the server in a run
     * that was interrupted; returns its size there. The name is noted before anything is sent, so
     * a later sync knows whose file it is; not when a restore replaced the library since [state]
     * was read: then the archive holds what the restore took away, and belongs to the index.
     */
    private fun upload(client: WebDavClient, dir: List<String>, name: String, file: File, present: Map<String, Long>, state: SyncState, progress: (Float) -> Unit): Long {
        fun note(size: Long) = updateState { if (it.libraryGeneration == state.libraryGeneration) it.copy(uploaded = it.uploaded + (name to size)) else it }
        val done = loadState().uploaded[name] ?: 0
        if (done > 0 && present[name] == done) return done
        note(0)
        val size = file.length()
        try {
            client.put(dir + (name + PART), file) { sent -> progress(sent.toFloat() / size.coerceAtLeast(1)) }
            client.move(dir + (name + PART), dir + name, overwrite = true)
        } catch (e: WebDavException) {
            // On a full server, what did arrive of it takes the room of others.
            if (e.failure == WebDavFailure.QUOTA) runCatching { client.delete(dir + (name + PART)) }
            throw e
        }
        note(size)
        return size
    }

    /** The new index and what this device has to remember about it. */
    private class Merged(val index: RemoteIndex, val base: Map<String, String>, val libraryBase: String?, val asked: Set<String>)

    private fun merge(client: WebDavClient, folder: Folder, state: SyncState, found: RemoteIndex, plan: Plan, mine: Uploaded): Merged {
        val serverNow = client.serverTime
        val writtenAt = clock()
        val before = ServerMerge.onClock(found, serverNow, writtenAt)
        val ownIndex = before.deviceId == state.deviceId
        val entries = before.documents.associateBy { it.id }
        val here = plan.notebooks.map { it.id }.filter { it !in mine.gone }
        val local = here.mapNotNull { id ->
            val entry = entries[id]
            val version = mine.notebooks[id] ?: return@mapNotNull entry
            val newlyDamaged = version.damaged.any { it !in entry?.damaged.orEmpty() }
            val unnamed = if (newlyDamaged) unnamedVersions(client, folder, id, named = before.archives + version.archive) else emptyList()
            ServerMerge.notebook(entry, version, state.base[id], ownIndex, serverNow, unnamed)
        }
        val elsewhere = ServerMerge.elsewhere(before.documents, here.toSet(), state.base, asked = state.missing, confirmed = state.missingConfirmed, now = serverNow)
        val library = ServerMerge.library(
            before.library,
            mine.library ?: before.library,
            base = if (mine.library == null) before.library.archive else state.libraryBase,
            now = serverNow,
            asked = elsewhere.asked.isNotEmpty(),
            wasAsked = state.missing.isNotEmpty(),
        )
        val index = RemoteIndex(
            writeId = UUID.randomUUID().toString(),
            deviceId = state.deviceId,
            deviceName = Build.MODEL.orEmpty(),
            createdAt = writtenAt,
            serverTime = before.serverTime,
            appVersion = BuildConfig.VERSION_NAME,
            dbVersion = app.db.openHelper.readableDatabase.version,
            library = library,
            folders = if (mine.library == null) before.folders else plan.folders,
            tags = if (mine.library == null) before.tags else plan.tags,
            documents = local + elsewhere.documents,
        )
        // What could not be archived now, and what the user is asked about, still descends from the old version.
        val base = (here + elsewhere.asked).mapNotNull { id -> (mine.notebooks[id]?.archive ?: state.base[id])?.let { id to it } }.toMap()
        return Merged(index, base, libraryBase = mine.library?.archive ?: state.libraryBase, elsewhere.asked)
    }

    /**
     * Complete archives of the notebook [id] that an interrupted sync of this device brought to
     * the server and that are not [named] by any index.
     */
    private fun unnamedVersions(client: WebDavClient, folder: Folder, id: String, named: Set<String>): List<RemoteVersion> {
        val own = loadState().uploaded.keys
        return folder.docs.filter { it.name in own && it.name !in named && ARCHIVE_NAME.matchEntire(it.name)?.groupValues?.get(1) == id }
            .mapNotNull { describe(client, folder.root, it)?.current }
    }

    /** Another device may have written meanwhile, or the library was replaced: then this sync starts over. */
    private suspend fun checkUntouched(client: WebDavClient, folder: Folder, state: SyncState) {
        currentCoroutineContext().ensureActive()
        if (readIndex(client, folder.root).index?.writeId != folder.writeId) throw Busy()
        if (loadState().libraryGeneration != state.libraryGeneration) throw Busy()
    }

    private fun putIndex(client: WebDavClient, root: List<String>, index: RemoteIndex, setAside: Boolean = false) {
        client.put(root + INDEX_PART, File(workDir, INDEX).apply { writeText(json.encodeToString(index)) })
        // A file we could not read is set aside, never overwritten.
        if (setAside) client.move(root + INDEX, root + "$INDEX.damaged-${clock()}", overwrite = false)
        client.move(root + INDEX_PART, root + INDEX, overwrite = true)
    }

    /** Writes the index, remembers it, and then deletes what no index names any more. */
    private suspend fun writeIndex(client: WebDavClient, folder: Folder, state: SyncState, before: RemoteIndex, merged: Merged) {
        checkUntouched(client, folder, state)
        val spare = before.archives + loadState().uploaded.keys - merged.index.archives
        updateState { it.copy(uploaded = it.uploaded + spare.associateWith { 0L }) }
        putIndex(client, folder.root, merged.index, setAside = folder.unreadable)
        updateState {
            val written = it.copy(indexWriteId = merged.index.writeId, rebuildIndex = false, uploaded = spare.associateWith { 0L })
            // Replaced while the index was being written: what it says is not about this library.
            if (it.libraryGeneration != state.libraryGeneration) return@updateState written
            written.copy(base = merged.base, libraryBase = merged.libraryBase, missing = merged.asked, missingConfirmed = emptySet())
        }

        val left = cleanUp(client, folder, spare)
        if (left != spare) updateState { it.copy(uploaded = it.uploaded.filterKeys { name -> name in left }) }
    }

    /** Deletes the archives [spare] and unfinished uploads of this app; returns the names that are still to be deleted. */
    private fun cleanUp(client: WebDavClient, folder: Folder, spare: Set<String>): Set<String> {
        val left = HashSet(spare)
        try {
            for (name in spare) {
                if (name.endsWith(ZIP) && '/' !in name) client.delete((if (name.startsWith(LIBRARY_PREFIX)) folder.root else folder.root + DOCS) + name)
                left -= name
            }
            folder.docs.filter { UNFINISHED_NAME.matches(it.name) }.forEach { client.delete(folder.root + DOCS + it.name) }
            folder.top.filter { it.name.startsWith(LIBRARY_PREFIX) && UNFINISHED_NAME.matches(it.name) }.forEach { client.delete(folder.root + it.name) }
        } catch (e: WebDavException) {
            Log.w(TAG, "clean-up on the server stopped: ${e.failure}")
        }
        return left
    }

    /**
     * Runs [block] while no restore can replace the library, after saving the latest ink; it is
     * told whether that worked for every page. Throws [Busy] when the library was replaced since
     * [state] was read, or when a restore could not bring it to a whole state.
     */
    private suspend fun <T> withLibrary(state: SyncState, block: suspend (saved: Boolean) -> T): T = app.restoreLock.withLock {
        if (manager.restorePending || loadState().libraryGeneration != state.libraryGeneration) throw Busy()
        block(app.pageStore.flushAll())
    }

    // ------------------------------------------------------------ local content

    /** The library as it would be on the server. [unsaved] are notebooks with ink that is only in memory. */
    private class Plan(
        val notebooks: List<RemoteDocument>,
        val library: RemoteArchive,
        val folders: List<RemoteFolder>,
        val tags: List<RemoteTag>,
        val unsaved: Set<String>,
    )

    /** Fingerprints of every notebook and of the library part; only files that changed are read ([LibraryScan]). */
    private fun localPlan(scan: LibraryScan, saved: Boolean): Plan {
        val db = app.db.openHelper.readableDatabase
        val ids = ArrayList<String>()
        db.query("SELECT id FROM documents ORDER BY id").use { c -> while (c.moveToNext()) ids += c.getString(0) }
        val folders = ArrayList<RemoteFolder>()
        db.query("SELECT id, parentId, name FROM folders ORDER BY id").use { c -> while (c.moveToNext()) folders += RemoteFolder(c.getString(0), c.getString(1), c.getString(2)) }
        val tags = ArrayList<RemoteTag>()
        db.query("SELECT id, name FROM tags ORDER BY id").use { c -> while (c.moveToNext()) tags += RemoteTag(c.getString(0), c.getString(1)) }

        val notebooks = ids.mapNotNull { id ->
            val fingerprinter = Fingerprinter()
            manager.observeRows(documentSelection(id, emptyList()), fingerprinter)
            val content = lookAtNotebook(scan, id)
            content.items.forEach { fingerprinter.addFile(it.name, it.hash) }
            fingerprinter.document?.let { notebookOf(it, fingerprinter.finish(), damaged = content.damaged) }
        }
        val library = Fingerprinter()
        manager.observeRows(librarySelection(emptyList()), library)
        val stickers = scan.look(app.files.stickersDir, STICKER_FILES)
        stickers.items.forEach { library.addFile(it.name, it.hash) }
        scan.retainSeen()
        val unsaved = if (saved) emptySet() else ids.filterTo(HashSet(), app.pageStore::hasUnsavedChanges)
        return Plan(notebooks, libraryOf(library.finish(manager.settingsJson()), stickers.damaged), folders, tags, unsaved)
    }

    private fun lookAtNotebook(scan: LibraryScan, id: String) = scan.look(File(app.files.docsRoot, id), "$DOCUMENT_FILES/$id")

    /** Writes the archive of one notebook to [target]. Returns null when the notebook is gone. */
    private fun buildNotebook(id: String, target: File, scan: LibraryScan): RemoteDocument? {
        val built = build(target, scan, look = { lookAtNotebook(scan, id) }) { files -> documentSelection(id, files) }
        return built.row?.let { notebookOf(it, built.fingerprint, damaged = built.damaged) }
    }

    private fun buildLibrary(target: File, scan: LibraryScan): RemoteArchive {
        val settings = manager.settingsJson()
        val built = build(target, scan, look = { scan.look(app.files.stickersDir, STICKER_FILES) }, settings, ::librarySelection)
        return libraryOf(built.fingerprint, built.damaged)
    }

    private class Built(val fingerprint: String, val row: JsonObject?, val damaged: List<String>)

    /**
     * Writes an archive of what [look] finds. When a file cannot be read, or its bytes are not
     * those that were seen before, everything is looked at again and the archive is built once more.
     */
    private fun build(
        target: File,
        scan: LibraryScan,
        look: () -> LibraryScan.Content,
        settings: String? = null,
        select: (List<Pair<String, File>>) -> BackupManager.ArchiveSelection,
    ): Built {
        var failure: IOException? = null
        repeat(2) {
            val content = look()
            val fingerprinter = Fingerprinter { onFileRead?.invoke(it) }
            try {
                target.outputStream().use { manager.writeArchive(it, select(content.files), fingerprinter) }
                val fingerprint = fingerprinter.finish(settings)
                if (scan.agrees(content, fingerprinter.fileHashes)) return Built(fingerprint, fingerprinter.document, content.damaged)
            } catch (e: IOException) {
                failure = e
            }
            scan.distrust(content)
        }
        throw failure ?: IOException("files keep changing")
    }

    /** The version of a notebook that its database [row] and [fingerprint] describe. */
    private fun notebookOf(row: JsonObject, fingerprint: String, size: Long = 0, damaged: List<String> = emptyList()): RemoteDocument {
        fun text(name: String) = (row[name] as? JsonPrimitive)?.contentOrNull
        val id = text("id").orEmpty()
        return RemoteDocument(
            id = id,
            title = text("title").orEmpty(),
            type = text("type").orEmpty(),
            folderId = text("folderId"),
            trashed = text("trashedAt") != null,
            modifiedAt = text("modifiedAt")?.toLongOrNull() ?: 0,
            fingerprint = fingerprint,
            size = size,
            archive = "$id-$fingerprint$ZIP",
            damaged = damaged,
        )
    }

    private fun libraryOf(fingerprint: String, damaged: List<String>) =
        RemoteArchive(archive = "$LIBRARY_PREFIX$fingerprint$ZIP", fingerprint = fingerprint, damaged = damaged)

    // ------------------------------------------------------------------ restore

    /**
     * Reads what the server holds; nothing is written. Archives the index does not name yet (a
     * sync that was cut short on a device that is gone now) are in the list as the next sync
     * would take them in; without a readable index it is made from the archives alone.
     */
    suspend fun loadRemote(): Result<RemoteBackup> = withContext(io) {
        val config = loadConfig()
        try {
            val client = client(config) ?: throw SyncProblem(ServerProblem.PASSWORD_NEEDED)
            val folder = lookAt(client, config.folderPath, ownUploads = emptySet())
            val found = adoptStrays(client, folder)
            if (folder.index == null && found.documents.isEmpty()) throw SyncProblem(if (folder.unreadable) ServerProblem.DAMAGED else ServerProblem.NO_BACKUP)
            val libraries = folder.top.mapTo(HashSet()) { it.name }
            val index = ServerMerge.present(found) { it.archive in folder.docNames || it.archive in libraries }
            Result.success(
                RemoteBackup(
                    if (folder.index == null) index.copy(createdAt = index.documents.maxOf { it.modifiedAt }) else index,
                    lost = found.liveDocuments.filter { it.archive !in folder.docNames },
                ),
            )
        } catch (e: WebDavException) {
            Result.failure(SyncProblem(ServerProblem.of(e.failure)))
        } catch (e: SyncProblem) {
            Result.failure(e)
        }
    }

    /** The problem behind a failed [loadRemote]. */
    fun problemOf(error: Throwable): ServerProblem = (error as? SyncProblem)?.problem ?: ServerProblem.SERVER_ERROR

    /**
     * Replaces the whole library with the backup on the server, with the same checks and safety
     * net as restoring a backup file ([BackupManager.restoreFrom]): everything is downloaded and
     * assembled first; the library is only swapped once that is complete. Cancelling before the
     * swap leaves everything as it was. Returns null on success; [onGaps] is told about notebooks
     * that could not come back as they were. When one of those is in the library here, nothing is
     * replaced: this may be the last place that has it.
     */
    suspend fun restoreAll(remote: RemoteBackup, onProgress: (Float) -> Unit, onSwapping: () -> Unit = {}, onGaps: (RestoreGaps) -> Unit = {}): ServerProblem? {
        busy.lock()
        try {
            val config = loadConfig()
            val client = client(config) ?: return ServerProblem.PASSWORD_NEEDED
            val work = workDir.apply { deleteRecursively(); mkdirs() }
            try {
                val full = File(work, "full$ZIP")
                val index = withContext(io) {
                    val found = assemble(client, config.folderPath, remote.index, work, full) { onProgress(it * 0.6f) }
                    // As listed, or as it was before its newest archive went missing.
                    val wanted = remote.index.liveDocuments.associateBy { it.id } + remote.lost.associateBy { it.id }
                    val restored = found.liveDocuments.associateBy { it.id }
                    val gaps = wanted.values.filter { restored[it.id]?.archive != it.archive }
                    if (restored.isEmpty() && gaps.isNotEmpty()) throw SyncProblem(ServerProblem.DAMAGED)
                    val here = app.db.safetyDao().getDocumentIds().toSet()
                    if (gaps.any { it.id in here }) throw SyncProblem(ServerProblem.DAMAGED)
                    val (older, missing) = gaps.partition { it.id in restored }
                    onGaps(RestoreGaps(missing.map { it.title }, older.map { it.title }))
                    found
                }
                onSwapping()
                val result = withContext(NonCancellable) {
                    full.inputStream().use { manager.restoreFrom(it, full.length()) { p -> onProgress(0.6f + p * 0.4f) } }
                }
                return when (result) {
                    is RestoreResult.Success -> {
                        // This device now continues the backup in that folder.
                        updateState {
                            it.fresh(config.target).copy(
                                lastSuccessAt = it.lastSuccessAt.takeIf { _ -> it.target == config.target },
                                indexWriteId = index.writeId.ifEmpty { null },
                                base = index.liveDocuments.associate { d -> d.id to d.archive },
                                libraryBase = index.library.archive,
                                documents = index.liveDocuments.size,
                                bytes = index.size,
                            )
                        }
                        null
                    }
                    is RestoreResult.Failed -> if (result.reason == RestoreFailure.IO) ServerProblem.LOCAL_STORAGE else ServerProblem.DAMAGED
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: SyncProblem) {
                return e.problem
            } catch (e: WebDavException) {
                return ServerProblem.of(e.failure)
            } catch (e: IOException) {
                return ServerProblem.LOCAL_STORAGE
            } catch (e: Exception) {
                Log.w(TAG, "server restore failed: ${e.javaClass.simpleName}")
                return ServerProblem.DAMAGED
            } finally {
                work.deleteRecursively()
            }
        } finally {
            busy.unlock()
        }
    }


    /**
     * Downloads the archives of [index] one by one and merges them into one backup archive
     * [target]: manifest and settings of the library part first, then the files of every archive,
     * then the tables (library tables from the library part, document tables from each document).
     *
     * An archive that is missing or damaged is replaced by the version before it, and a notebook
     * or library part without any is left out; returns the index as it was really assembled.
     * Folders and tags of a notebook that the library part does not have (they were lost with a
     * database, or are another device's) come from older library parts and from the notebook's
     * own archive.
     */
    private suspend fun assemble(client: WebDavClient, root: List<String>, index: RemoteIndex, work: File, target: File, onProgress: (Float) -> Unit): RemoteIndex {
        val total = index.size.coerceAtLeast(1)
        var done = 0L
        val tables = File(work, "tables").apply { mkdirs() }
        val rows = HashMap<String, Int>()
        val writers = LinkedHashMap<String, java.io.Writer>()
        fun writer(table: String) = writers.getOrPut(table) { File(tables, "$table.json").bufferedWriter().also { it.write("[") } }
        fun append(table: String, row: JsonObject) {
            val writer = writer(table)
            val count = rows[table] ?: 0
            if (count > 0) writer.write(",")
            rows[table] = count + 1
            writer.write(row.toString())
        }

        var library: RemoteVersion? = null
        val documents = ArrayList<RemoteDocument>()
        val folderIds = HashSet<String>()
        // By name, which only one tag can have; and by the id it has in some archive.
        val tagNames = HashMap<String, String>()
        val tagIds = HashMap<String, String>()
        fun addTag(row: JsonObject) {
            val id = row.text("id") ?: return
            if (id in tagIds) return
            tagIds[id] = tagNames.getOrPut(row.text("name").orEmpty()) {
                append("tags", row)
                id
            }
        }

        // Folders of older library parts, latest first; most restores never need them.
        val olderFolders by lazy {
            val found = LinkedHashMap<String, JsonObject>()
            val file = File(work, "older$ZIP")
            for (version in index.library.versions.filter { it.archive != library?.archive }) {
                if (fetch(client, root + version.archive, file, version.size) == null) continue
                readArchive(file) { name, input ->
                    if (name == BackupManager.DB_DIR + "folders.json") eachRow(input) { row -> row.text("id")?.let { id -> found.getOrPut(id) { row } } }
                }
            }
            file.delete()
            found
        }

        /** True when the folder [id] is in the library that is restored, or can be with the folders around it. */
        fun hasFolder(id: String): Boolean {
            if (id in folderIds) return true
            val row = olderFolders[id] ?: return false
            folderIds += id
            val parent = row.text("parentId")
            append("folders", if (parent == null || hasFolder(parent)) row else JsonObject(row + ("parentId" to JsonNull)))
            return true
        }

        try {
            ZipOutputStream(BufferedOutputStream(target.outputStream())).use { out ->
                out.setLevel(Deflater.NO_COMPRESSION)
                val allTables = ArrayList<String>()

                /** The manifest is the first entry; it comes from the first archive there is. */
                fun begin(manifest: BackupManifest) {
                    if (allTables.isNotEmpty()) return
                    // Every table of this app version; tables no archive holds are written empty.
                    allTables += (manifest.tables + manager.userTables(app.db.openHelper.readableDatabase)).distinct()
                    out.putNextEntry(ZipEntry(BackupManager.MANIFEST))
                    out.write(json.encodeToString(manifest.copy(documents = index.liveDocuments.size, createdAt = index.createdAt, tables = allTables)).toByteArray())
                    out.closeEntry()
                }

                val libraryTables = hashSetOf("tags")
                val libraryFile = File(work, "library$ZIP")
                for (version in index.library.versions) {
                    begin(fetch(client, root + version.archive, libraryFile, version.size) ?: continue)
                    library = version
                    readArchive(libraryFile) { name, input ->
                        when {
                            name == BackupManager.MANIFEST -> Unit
                            name.startsWith(BackupManager.DB_DIR) -> {
                                val table = name.removePrefix(BackupManager.DB_DIR).removeSuffix(".json")
                                libraryTables += table
                                writer(table)
                                eachRow(input) { row ->
                                    if (table == "folders") row.text("id")?.let(folderIds::add)
                                    if (table == "tags") addTag(row) else append(table, row)
                                }
                            }
                            else -> out.copyEntry(name, input)
                        }
                    }
                    break
                }
                libraryFile.delete()
                done += index.library.size
                onProgress((done.toFloat() / total).coerceAtMost(1f))

                val file = File(work, "doc$ZIP")
                for (doc in index.liveDocuments) {
                    for (version in doc.versions) {
                        currentCoroutineContext().ensureActive()
                        begin(fetch(client, root + DOCS + version.archive, file, version.size) ?: continue)
                        documents += if (version.archive == doc.archive) doc else ServerMerge.present(doc) { it.archive == version.archive }!!
                        val links = ArrayList<JsonObject>()
                        readArchive(file) { name, input ->
                            when {
                                name.startsWith(BackupManager.DB_DIR) -> {
                                    val table = name.removePrefix(BackupManager.DB_DIR).removeSuffix(".json")
                                    when {
                                        table == "tags" -> eachRow(input, ::addTag)
                                        table == "document_tags" -> eachRow(input) { links += it }
                                        table !in libraryTables -> {
                                            writer(table)
                                            eachRow(input) { row ->
                                                val folder = if (table == "documents") row.text("folderId") else null
                                                append(table, if (folder == null || hasFolder(folder)) row else JsonObject(row + ("folderId" to JsonNull)))
                                            }
                                        }
                                    }
                                }
                                name.startsWith("files/docs/${doc.id}/") -> out.copyEntry(name, input)
                            }
                        }
                        for (row in links) tagIds[row.text("tagId")]?.let { append("document_tags", JsonObject(row + ("tagId" to JsonPrimitive(it)))) }
                        break
                    }
                    file.delete()
                    done += doc.size
                    onProgress((done.toFloat() / total).coerceAtMost(1f))
                }
                if (allTables.isEmpty()) throw SyncProblem(ServerProblem.DAMAGED)
                allTables.forEach { writer(it) }
                writers.values.forEach { it.write("]"); it.close() }
                writers.clear()
                for (table in tables.listFiles().orEmpty().sortedBy { it.name }) {
                    table.inputStream().use { out.copyEntry(BackupManager.DB_DIR + table.name, it) }
                }
            }
        } finally {
            writers.values.forEach { runCatching { it.close() } }
        }
        return index.copy(
            library = library?.let { RemoteArchive(it.archive, it.fingerprint, it.size) } ?: RemoteArchive(),
            documents = documents,
        )
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    /** Downloads a complete archive of this app to [target] and returns its manifest; null when it is missing or damaged. */
    private fun fetch(client: WebDavClient, path: List<String>, target: File, expected: Long): BackupManifest? = try {
        download(client, path, target, expected)
        var manifest: BackupManifest? = null
        val buffer = ByteArray(64 * 1024)
        // Read to its end once, so that nothing of a damaged one gets into the library.
        readArchive(target) { name, input ->
            if (name == BackupManager.MANIFEST) {
                manifest = runCatching { json.decodeFromString<BackupManifest>(input.readBytes().decodeToString()) }.getOrNull()
            } else {
                do { val read = input.read(buffer) } while (read >= 0)
            }
        }
        manifest?.takeIf { it.app == BackupManager.APP_ID }
    } catch (e: SyncProblem) {
        if (e.problem != ServerProblem.DAMAGED) throw e
        null
    }

    /** Throws [ServerProblem.DAMAGED] when the archive is not there any more, or not complete. */
    private fun download(client: WebDavClient, path: List<String>, target: File, expected: Long) {
        val size = try {
            client.get(path, target)
        } catch (e: WebDavException) {
            throw if (e.failure == WebDavFailure.NOT_FOUND) SyncProblem(ServerProblem.DAMAGED) else e
        }
        if (expected > 0 && size != expected) throw SyncProblem(ServerProblem.DAMAGED)
    }

    /**
     * Calls [onEntry] for every entry of the ZIP [file]; the stream ends with the entry. An
     * archive that was cut off is damaged, also when it ends between two entries ([ArchiveInput]).
     */
    private inline fun readArchive(file: File, onEntry: (String, java.io.InputStream) -> Unit) {
        try {
            val archive = ArchiveInput(file.inputStream())
            ZipInputStream(BufferedInputStream(archive)).use { zip ->
                val entryStream = object : java.io.FilterInputStream(zip) {
                    override fun close() = Unit
                }
                var entries = 0L
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    if (entry.isDirectory) continue
                    onEntry(entry.name, entryStream)
                }
                if (archive.declaredEntries() != entries) throw SyncProblem(ServerProblem.DAMAGED)
            }
        } catch (e: ZipException) {
            throw SyncProblem(ServerProblem.DAMAGED)
        } catch (e: EOFException) {
            throw SyncProblem(ServerProblem.DAMAGED)
        }
    }

    private inline fun eachRow(input: java.io.InputStream, onRow: (JsonObject) -> Unit) {
        try {
            for (row in json.decodeToSequence<JsonObject>(input, kotlinx.serialization.json.DecodeSequenceMode.ARRAY_WRAPPED)) onRow(row)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw SyncProblem(ServerProblem.DAMAGED)
        } catch (e: IllegalArgumentException) {
            throw SyncProblem(ServerProblem.DAMAGED)
        }
    }

    private fun ZipOutputStream.copyEntry(name: String, input: java.io.InputStream) {
        putNextEntry(ZipEntry(name))
        input.copyTo(this, 64 * 1024)
        closeEntry()
    }

    /**
     * Restores one notebook from the server as a new copy next to the current library, from
     * [version] (one of [RemoteDocument.versions]). Returns the new id, or the problem.
     */
    suspend fun restoreCopy(version: RemoteVersion): Result<String> {
        busy.lock()
        val work = File(workDir, "copy-${UUID.randomUUID()}")
        try {
            val config = loadConfig()
            val client = client(config) ?: return Result.failure(SyncProblem(ServerProblem.PASSWORD_NEEDED))
            return withContext(io) {
                work.mkdirs()
                val file = File(work, "doc$ZIP")
                download(client, config.folderPath + DOCS + version.archive, file, version.size)
                Result.success(importCopy(file, work))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: SyncProblem) {
            return Result.failure(e)
        } catch (e: WebDavException) {
            return Result.failure(SyncProblem(ServerProblem.of(e.failure)))
        } catch (e: IOException) {
            return Result.failure(SyncProblem(ServerProblem.LOCAL_STORAGE))
        } catch (e: Exception) {
            Log.w(TAG, "notebook restore failed: ${e.javaClass.simpleName}")
            return Result.failure(SyncProblem(ServerProblem.DAMAGED))
        } finally {
            work.deleteRecursively()
            busy.unlock()
        }
    }

    /**
     * Adds the document in the archive [file] to the library with new ids (document, pages,
     * recordings), so it never collides with the notebook it was copied from.
     */
    internal suspend fun importCopy(file: File, work: File): String {
        val tables = LinkedHashMap<String, MutableList<JsonObject>>()
        val unpacked = File(work, "files").apply { mkdirs() }
        val root = unpacked.canonicalFile
        var manifest: BackupManifest? = null
        readArchive(file) { name, input ->
            when {
                name == BackupManager.MANIFEST -> manifest = runCatching { json.decodeFromString<BackupManifest>(input.readBytes().decodeToString()) }.getOrNull()
                name.startsWith(BackupManager.DB_DIR) -> {
                    val list = tables.getOrPut(name.removePrefix(BackupManager.DB_DIR).removeSuffix(".json")) { ArrayList() }
                    eachRow(input) { list += it }
                }
                name.startsWith("files/docs/") -> {
                    val out = File(root, name.removePrefix("files/docs/")).canonicalFile
                    if (!out.path.startsWith(root.path + File.separator)) throw SyncProblem(ServerProblem.DAMAGED)
                    out.parentFile?.mkdirs()
                    out.outputStream().use { input.copyTo(it) }
                }
            }
        }
        val found = manifest?.takeIf { it.app == BackupManager.APP_ID } ?: throw SyncProblem(ServerProblem.DAMAGED)
        if (found.dbVersion > app.db.openHelper.readableDatabase.version) throw SyncProblem(ServerProblem.DAMAGED)
        val document = tables["documents"]?.singleOrNull() ?: throw SyncProblem(ServerProblem.DAMAGED)
        val oldId = document["id"]?.jsonPrimitive?.content ?: throw SyncProblem(ServerProblem.DAMAGED)
        val newId = UUID.randomUUID().toString()
        val ids = HashMap<String, String>()
        ids[oldId] = newId
        tables["pages"].orEmpty().forEach { row -> row["id"]?.jsonPrimitive?.content?.let { ids[it] = UUID.randomUUID().toString() } }
        tables["recordings"].orEmpty().forEach { row -> row["id"]?.jsonPrimitive?.content?.let { ids[it] = UUID.randomUUID().toString() } }

        // Files first: docs/<new>/…, page files renamed after their new page ids.
        val source = File(root, oldId)
        val destination = File(app.files.docsRoot, newId)
        try {
            if (source.isDirectory) {
                source.walkTopDown().filter { it.isFile }.forEach { f ->
                    val relative = f.relativeTo(source).invariantSeparatorsPath
                    // Every file of a page (the page, its previous generation, a kept damaged
                    // file) follows the page to its new id and keeps its suffix.
                    val name = relative.removePrefix("pages/")
                    val pageId = if (relative.startsWith("pages/") && '/' !in name) DocumentFiles.pageIdOf(name) else null
                    val newPageId = pageId?.let { ids[it] }
                    val mapped = if (pageId != null && newPageId != null) "pages/$newPageId${name.substring(pageId.length)}" else relative
                    val out = File(destination, mapped)
                    out.parentFile?.mkdirs()
                    f.copyTo(out, overwrite = true)
                }
            } else {
                destination.mkdirs()
            }
            // On disk before the rows: a page that is there has its ink, whatever happens next.
            DurableFiles.syncTree(destination)
            val title = document["title"]?.jsonPrimitive?.content.orEmpty()
            insertCopy(tables, ids, newId, app.context.getString(R.string.settings_server_copy_title, title))
        } catch (e: Exception) {
            destination.deleteRecursively()
            throw e
        }
        return newId
    }

    private fun insertCopy(tables: Map<String, List<JsonObject>>, ids: Map<String, String>, newId: String, title: String) {
        val now = System.currentTimeMillis()
        app.db.runInTransaction {
            val db = app.db.openHelper.writableDatabase
            // Links may come before the rows they point to; references are checked at the end.
            db.execSQL("PRAGMA defer_foreign_keys = ON")
            val current = manager.userTables(db).toSet()
            val folders = HashSet<String>()
            db.query("SELECT id FROM folders").use { c -> while (c.moveToNext()) folders += c.getString(0) }
            // Tags: the local tag with the same id or name, else the archived one is added.
            val tagIds = HashMap<String, String>()
            for (tag in tables["tags"].orEmpty()) {
                val id = tag["id"]?.jsonPrimitive?.content ?: continue
                val name = tag["name"]?.jsonPrimitive?.content ?: continue
                val existing = db.query("SELECT id FROM tags WHERE id = ? OR name = ? LIMIT 1", arrayOf<Any?>(id, name)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                if (existing != null) {
                    tagIds[id] = existing
                } else {
                    db.insert("tags", SQLiteDatabase.CONFLICT_ABORT, manager.contentValues(tag, manager.columnsOf(db, "tags")))
                    tagIds[id] = id
                }
            }
            for ((table, rows) in tables) {
                if (table == "tags" || table == "open_tabs" || table !in current) continue
                val columns = manager.columnsOf(db, table)
                for (row in rows) {
                    val mapped = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(row.size)
                    for ((name, value) in row) {
                        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                        mapped[name] = when {
                            name == "tagId" && text != null -> JsonPrimitive(tagIds[text] ?: text)
                            text != null && text in ids -> JsonPrimitive(ids.getValue(text))
                            else -> value
                        }
                    }
                    if (table == "documents") {
                        mapped["title"] = JsonPrimitive(title)
                        mapped["trashedAt"] = kotlinx.serialization.json.JsonNull
                        mapped["lastOpenedAt"] = kotlinx.serialization.json.JsonNull
                        mapped["favorite"] = JsonPrimitive(0)
                        mapped["createdAt"] = JsonPrimitive(now)
                        val folder = (row["folderId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (folder != null && folder !in folders) mapped["folderId"] = kotlinx.serialization.json.JsonNull
                    }
                    if (table == "search_index" && (row["kind"] as? JsonPrimitive)?.content == "title") {
                        mapped["text"] = JsonPrimitive(title)
                    }
                    if (db.insert("`$table`", SQLiteDatabase.CONFLICT_ABORT, manager.contentValues(mapped, columns)) < 0) {
                        throw SyncProblem(ServerProblem.DAMAGED)
                    }
                }
            }
            db.query("PRAGMA foreign_key_check").use { if (it.moveToFirst()) throw SyncProblem(ServerProblem.DAMAGED) }
        }
        app.db.invalidationTracker.refreshVersionsAsync()
        check(newId.isNotEmpty())
    }

    // --------------------------------------------------------------- remote index

    /** The [index] of a folder, null when there is no readable one; [unreadable]: there is an `index.json` that is damaged or not ours. */
    private class IndexFile(val index: RemoteIndex?, val unreadable: Boolean)

    private fun readIndex(client: WebDavClient, root: List<String>): IndexFile {
        // A replaced index.json can be briefly missing on some servers; the complete upload
        // waiting next to it (index.json.part) describes the newest state then.
        val main = client.getBytes(root + INDEX)
        val index = main?.let(::parseIndex)
        return IndexFile(index ?: client.getBytes(root + INDEX_PART)?.let(::parseIndex), unreadable = main != null && index == null)
    }

    private fun parseIndex(bytes: ByteArray): RemoteIndex? {
        val index = runCatching { json.decodeFromString<RemoteIndex>(bytes.decodeToString()) }.getOrNull() ?: return null
        if (index.app != BackupManager.APP_ID || index.writeId.isEmpty()) return null
        if (index.format > RemoteIndex.FORMAT) throw SyncProblem(ServerProblem.DAMAGED)
        return index
    }

    // ------------------------------------------------------------- credentials

    private fun client(config: ServerConfig): WebDavClient? {
        val password = config.passwordData?.let(::decryptPassword) ?: return null
        return try {
            WebDavClient(config.address, config.user, password, httpClient)
        } catch (e: WebDavException) {
            throw SyncProblem(ServerProblem.of(e.failure))
        }
    }

    private fun decryptPassword(data: String): String? = runCatching {
        cipher.decrypt(Base64.decode(data, Base64.NO_WRAP))?.decodeToString()
    }.getOrNull()

    // --------------------------------------------------------------- persistence

    private fun loadConfig(): ServerConfig = synchronized(fileLock) {
        runCatching { json.decodeFromString<ServerConfig>(configFile.readText()) }.getOrNull() ?: ServerConfig()
    }

    private fun loadState(): SyncState = synchronized(fileLock) {
        val stored = runCatching { json.decodeFromString<SyncState>(stateFile.readText()) }.getOrNull()
        if (stored != null && stored.deviceId.isNotEmpty()) return stored
        val fresh = (stored ?: SyncState()).copy(deviceId = UUID.randomUUID().toString())
        saveState(fresh)
        fresh
    }

    /**
     * On disk when this returns: a restore ends only after [onLibraryReplaced], and a power cut
     * must not bring back what was known about the library before it.
     */
    private fun saveState(state: SyncState) = synchronized(fileLock) { DurableFiles.write(stateFile, json.encodeToString(state)) }

    /** This state for a new [target]: nothing is known about what that folder holds. */
    private fun SyncState.fresh(target: String?) = SyncState(deviceId = deviceId, target = target, libraryGeneration = libraryGeneration)

    private fun SyncState.forTarget(target: String) = if (this.target == target) this else fresh(target)

    private fun loadRecords(): Map<String, FileRecord> =
        runCatching { json.decodeFromString<Map<String, FileRecord>>(recordsFile.readText()) }.getOrNull().orEmpty()

    /** Only a cache: losing it costs reading the files again. */
    private fun saveRecords(records: Map<String, FileRecord>) {
        runCatching { writeAtomically(recordsFile, json.encodeToString(records)) }
    }

    private fun updateConfig(transform: (ServerConfig) -> ServerConfig) {
        synchronized(fileLock) {
            val next = transform(loadConfig())
            writeAtomically(configFile, json.encodeToString(next))
        }
        refreshStatus()
    }

    private fun updateState(transform: (SyncState) -> SyncState) {
        synchronized(fileLock) { saveState(transform(loadState())) }
        refreshStatus()
    }

    private fun refreshStatus() {
        val next = statusOf(loadConfig(), loadState())
        _status.update { next.copy(running = it.running, progress = it.progress) }
    }

    private fun statusOf(config: ServerConfig, state: SyncState) = ServerBackupStatus(
        config = config,
        passwordUnreadable = config.passwordData != null && decryptPassword(config.passwordData) == null,
        lastSuccessAt = state.lastSuccessAt.takeIf { state.target == config.target },
        problem = state.lastProblem,
        documents = state.documents,
        bytes = state.bytes,
        missing = state.missing.size,
        waiting = state.waiting,
        damaged = state.damaged,
    )

    /** Writes [text] to a temporary file and renames it: the old content survives a crash or a full disk. */
    private fun writeAtomically(file: File, text: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(text)
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) throw IOException("could not replace ${file.name}")
        }
    }

    /** Sees an archive being written (or its rows and cached file hashes) and condenses it to a fingerprint. */
    private class Fingerprinter(private val onFile: (String) -> Unit = {}) : BackupManager.ArchiveObserver {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var file: MessageDigest? = null
        private var fileName: String? = null

        /** Hashes of the files that went into the archive. */
        val fileHashes = HashMap<String, String>()

        /** The row of the notebook itself. */
        var document: JsonObject? = null
            private set

        override fun row(table: String, row: JsonObject) {
            if (table == "documents") document = row
            if (table in SKIP_TABLES || isMadeFromPages(table, row)) return
            val content = if (table == "documents") JsonObject(row - VOLATILE_COLUMNS) else row
            digest.update("R:$table:$content\n".toByteArray())
        }

        override fun fileStart(name: String) {
            endFile()
            onFile(name)
            fileName = name
            file = MessageDigest.getInstance("SHA-256")
        }

        override fun fileBytes(buffer: ByteArray, length: Int) {
            file?.update(buffer, 0, length)
        }

        fun addFile(name: String, hash: String) {
            endFile()
            digest.update("F:$name:$hash\n".toByteArray())
        }

        private fun endFile() {
            val current = file ?: return
            val name = fileName.orEmpty()
            val hex = current.digest().toHex()
            fileHashes[name] = hex
            digest.update("F:$name:$hex\n".toByteArray())
            file = null
        }

        /** Ends the archive and returns its fingerprint. */
        fun finish(extra: String? = null): String {
            endFile()
            if (extra != null) digest.update("S:$extra".toByteArray())
            return digest.digest().toHex().take(24)
        }
    }

    internal companion object {
        const val TAG = "ServerBackup"
        const val CONFIG_FILE = "server_backup.json"
        const val STATE_FILE = "server_backup_state.json"
        const val RECORDS_FILE = "server_backup_files.json"
        const val INDEX = "index.json"
        const val PART = ".part"
        const val INDEX_PART = INDEX + PART
        const val DOCS = "docs"

        /** Where documents and stickers are inside an archive (see [BackupManager]). */
        const val DOCUMENT_FILES = "files/docs"
        const val STICKER_FILES = "files/stickers"
        const val ZIP = ".zip"
        const val LIBRARY_PREFIX = "library-"
        const val PROBE = ".betternotes-check"

        /** Names only this app gives: `<document id>-<fingerprint>.zip`, `library-<fingerprint>.zip`. */
        val ARCHIVE_NAME = Regex("(.+)-([0-9a-f]{24})\\.zip")

        /** An archive that is not completely uploaded. */
        val UNFINISHED_NAME = Regex(".+-[0-9a-f]{24}\\.zip\\.part")

        /** View state that changes by just opening a notebook; it travels with the next real change. */
        val VOLATILE_COLUMNS = setOf("lastOpenedAt", "viewState", "lastPageIndex")

        /** Open tabs, tag names (they belong to the library part; the links count), and what the indexer notes for itself. */
        val SKIP_TABLES = setOf("open_tabs", "tags", "page_index_state")

        /**
         * The search index is made from the pages, mostly after a notebook was closed, and does
         * not make a notebook another one that would have to be uploaded again. Except for the
         * text of a PDF: it is only read during the import, and nothing makes it a second time.
         */
        fun isMadeFromPages(table: String, row: JsonObject): Boolean =
            table == "search_index" && (row["kind"] as? JsonPrimitive)?.contentOrNull != SearchKind.PDF

        /** Which rows of [table] belong to the document [docId]. */
        fun documentRows(table: String, columns: Set<String>, docId: String): BackupManager.RowFilter? = when {
            table == "documents" -> BackupManager.RowFilter("id = ?", arrayOf(docId))
            "docId" in columns -> BackupManager.RowFilter("docId = ?", arrayOf(docId))
            "doc_id" in columns -> BackupManager.RowFilter("doc_id = ?", arrayOf(docId))
            // So the archive restores on its own: the tags its links point to.
            table == "tags" -> BackupManager.RowFilter("id IN (SELECT tagId FROM document_tags WHERE docId = ?)", arrayOf(docId))
            else -> null
        }

        /** Tables of the library part: everything not tied to one document. */
        fun libraryRows(table: String, columns: Set<String>): BackupManager.RowFilter? =
            if (table == "documents" || "docId" in columns || "doc_id" in columns) null else BackupManager.RowFilter.ALL
    }

    private fun documentSelection(docId: String, files: List<Pair<String, File>>) =
        BackupManager.ArchiveSelection(tables = { table, columns -> documentRows(table, columns, docId) }, files = files, settings = false)

    private fun librarySelection(files: List<Pair<String, File>>) =
        BackupManager.ArchiveSelection(tables = ::libraryRows, files = files, settings = true)
}

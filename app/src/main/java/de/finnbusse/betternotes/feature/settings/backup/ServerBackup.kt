package de.finnbusse.betternotes.feature.settings.backup

import android.os.Build
import android.util.Base64
import android.util.Log
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.UpkeepRules
import de.finnbusse.betternotes.app.UpkeepState
import de.finnbusse.betternotes.core.data.DurableFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID

/** How a sync ended. */
sealed interface SyncOutcome {
    /** The server now holds the current library. */
    data object Done : SyncOutcome

    /**
     * The server holds the library as it is on disk, but [waiting] notebooks have ink that could
     * not be saved yet, or could not be archived this time; they are tried again.
     */
    data class Partial(val waiting: Int) : SyncOutcome

    /** The same, but for large notebooks whose next version has a little time ([ServerBackup.sync]). */
    data object Resting : SyncOutcome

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
 *   ([ArchiveRestore.assemble]).
 * - On a full server, versions whose time is over make room first, and a notebook that still
 *   does not fit keeps no other from being backed up ([uploadChanges]); nor does one that is large
 *   and was there a moment ago ([sync]).
 * - Only archives an index named or this device uploaded, and unfinished uploads of this app
 *   (`…-<fingerprint>.zip.part`), are ever deleted. Foreign files are not touched.
 *
 * Never blocks the main thread and never throws; the outcome is in [status].
 */
class ServerBackup internal constructor(
    private val app: AppContainer,
    private val cipher: SecretCipher = KeystoreCipher(),
    private val httpClient: OkHttpClient = WebDavClient.defaultHttpClient,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Archives that are there already: those of the copy on this tablet. */
    private val ready: suspend () -> Map<String, ReadyArchive> = { app.tabletCopy.archives() },
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val manager by lazy { BackupManager(app, io) }
    private val archives by lazy { LibraryArchives(app, manager, onFileRead = { onFileRead?.invoke(it) }, onBytes = { check() }) }
    private val restorer by lazy { ArchiveRestore(app, manager) }

    private val configFile: File get() = File(app.files.docsRoot.parentFile, CONFIG_FILE)
    private val stateFile: File get() = File(app.context.noBackupFilesDir, STATE_FILE)
    private val workDir: File get() = File(app.context.cacheDir, "server-backup")

    private val fileLock = Any()
    private val _status by lazy { MutableStateFlow(statusOf(loadConfig(), loadState())) }

    /** Settings, last outcome and progress (hot). */
    val status: StateFlow<ServerBackupStatus> get() = _status.asStateFlow()

    /** One sync or server restore at a time. */
    private val busy = Mutex()

    /** Lets the pen go first in what costs the processor; set for the time of a sync. */
    @Volatile
    private var check: () -> Unit = {}

    /** The sync holds the restore lock at the moment ([withLibrary]). */
    @Volatile
    private var holding = false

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
        updateState { it.answered() }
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
            updateState { it.forTarget(config.target).answered().copy(indexWriteId = remote?.writeId) }
            null
        } catch (e: SyncProblem) {
            e.problem
        } catch (e: WebDavException) {
            ServerProblem.of(e.failure)
        }
    }

    /** After [ServerProblem.INDEX_LOST]: the next sync makes a new index from the archives on the server. */
    fun rebuildIndex() = updateState { it.answered().copy(rebuildIndex = true) }

    /** The user did something about the last problem: nothing the server said before counts any more. */
    private fun SyncState.answered() = copy(lastProblem = null, refusedAt = null, noRoom = null)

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
            libraryBeside = null,
            missing = emptySet(),
            missingConfirmed = emptySet(),
            rebuilt = emptySet(),
        )
    }

    /**
     * The notebooks [ids] are about to come back into a database that had lost them
     * (`LibraryRebuild`). They are what they were as far as that could be told; the versions from
     * before stay their 30 days next to them.
     */
    fun onNotebooksRebuilt(ids: Set<String>) = updateState { it.copy(rebuilt = it.rebuilt + ids) }

    /** True while the server may still have [notebook] as one of this device's: until then it has to be told a deletion. */
    fun knows(notebook: String): Boolean = loadState().let { notebook in it.base }

    /** What `Upkeep` decides by; null while there is no server backup. [library] is what it is like now ([AutoBackup.fingerprint]). */
    internal fun need(library: String?): UpkeepState.Server? {
        val config = loadConfig()
        if (!config.enabled || !config.configured) return null
        // What was done for another server or folder does not count for this one.
        val state = loadState().takeIf { it.target == config.target } ?: SyncState()
        val onlyLeftBehind = library != null && state.libraryBeside != null &&
            state.libraryBeside == runCatching { app.autoBackup.fingerprint(without = state.leftBehind) }.getOrNull()
        return UpkeepState.Server(
            state.endedAt,
            changed = library == null || library != state.libraryFingerprint,
            config.wifiOnly,
            restsUntil = state.restsUntil.takeIf { onlyLeftBehind },
            refusedAt = state.refusedAt ?: state.noRoom?.at.takeIf { onlyLeftBehind && state.restsUntil == null },
            failing = state.lastProblem != null,
        )
    }

    /** "Back up now": queues a sync that waits only for any network. */
    fun backUpNow() {
        val config = loadConfig()
        if (!config.enabled || !config.configured || _status.value.running) return
        app.upkeep.backUpNow()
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

    /**
     * Brings the server up to date. [sparing] (on battery): a large notebook that arrived there not
     * long ago rests ([UpkeepRules.restOf]), and what had no room is not sent again for a while, nor
     * anything as large; both keep nothing else from going. Never throws.
     */
    suspend fun sync(sparing: Boolean = false): SyncOutcome {
        val config = loadConfig()
        if (!config.enabled || !config.configured) return SyncOutcome.Skipped
        if (!busy.tryLock()) return SyncOutcome.Skipped
        val now = clock()
        try {
            val client = client(config) ?: return fail(ServerProblem.PASSWORD_NEEDED, now)
            _status.update { it.copy(running = true, progress = null) }
            // The worker may be what started this process after it was killed during a restore.
            if (!manager.recoverInterruptedRestore()) return SyncOutcome.Busy
            // Nor may a library whose lost database could not be rebuilt yet push out what the server has.
            if (!app.librarySafety.isComplete) return SyncOutcome.Busy
            val quick = withContext(io) { runCatching { app.autoBackup.fingerprint() }.getOrNull() }
            val generation = loadState().libraryGeneration
            val job = currentCoroutineContext().job
            check = { if (app.upkeep.letThePenGoFirst(locked = holding, going = job::ensureActive) && holding && isReplaced(generation)) throw Busy() }
            val result = withContext(io) { app.libraryRecords.use { syncBlocking(client, config, sparing) } }
                ?: return SyncOutcome.Busy
            val whole = !result.full && result.restsUntil == null
            // What was changed while this went on is new for the next one.
            val beside = if (whole || result.unsaved) null else withContext(io) {
                runCatching { app.autoBackup.run { if (fingerprint() == quick) fingerprint(without = result.leftBehind) else null } }.getOrNull()
            }
            updateState {
                it.copy(
                    lastSuccessAt = if (whole) now else it.lastSuccessAt,
                    lastAttemptAt = now,
                    endedAt = now,
                    lastProblem = if (result.full) ServerProblem.QUOTA else null,
                    refusedAt = null,
                    noRoom = if (result.full) it.noRoom else null,
                    // Something is still to do: the next background sync must not be skipped.
                    libraryFingerprint = if (whole && result.waiting.isEmpty()) quick else null,
                    leftBehind = result.leftBehind,
                    libraryBeside = beside,
                    restsUntil = result.restsUntil,
                    documents = result.index.liveDocuments.size,
                    bytes = result.index.size,
                    waiting = result.waiting,
                    damaged = result.damaged,
                )
            }
            return when {
                result.full -> SyncOutcome.Failed(ServerProblem.QUOTA)
                result.waiting.isNotEmpty() -> SyncOutcome.Partial(result.waiting.size)
                result.restsUntil != null -> SyncOutcome.Resting
                else -> SyncOutcome.Done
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
            check = {}
            _status.update { it.copy(running = false, progress = null) }
            workDir.deleteRecursively()
            busy.unlock()
        }
    }

    private fun fail(problem: ServerProblem, now: Long): SyncOutcome {
        updateState {
            // Whoever asks with a wrong password again and again is locked out by some servers.
            it.copy(lastAttemptAt = now, lastProblem = problem, refusedAt = if (problem == ServerProblem.WRONG_PASSWORD) now else it.refusedAt)
        }
        return SyncOutcome.Failed(problem)
    }

    /** The library, or the index on the server, was replaced while a sync was running. */
    private class Busy : Exception()

    /**
     * [index] says what the server holds now. [waiting] and [damaged] are titles; [unsaved]: some wait
     * for another reason than room. [full]: the server has no room for everything. [leftBehind] are
     * the notebooks that have none, and those that rest; [restsUntil] is when the first of these goes.
     */
    private class SyncResult(
        val index: RemoteIndex,
        val waiting: List<String>,
        val damaged: List<String>,
        val unsaved: Boolean,
        val full: Boolean,
        val leftBehind: Set<String>,
        val restsUntil: Long?,
    )

    /** The sync itself; null when a restore or another writer got in the way. */
    private suspend fun syncBlocking(client: WebDavClient, config: ServerConfig, sparing: Boolean): SyncResult? {
        updateState { it.forTarget(config.target) }
        val state = loadState()
        client.mkcolRecursive(config.folderPath + DOCS)
        val folder = lookAt(client, config.folderPath, ownUploads = state.uploaded.keys)
        if (folder.index != null && folder.index.deviceId != state.deviceId && folder.index.writeId != state.indexWriteId) {
            throw SyncProblem(ServerProblem.OTHER_DEVICE)
        }

        workDir.apply { deleteRecursively(); mkdirs() }
        val scan = LibraryScan(app.libraryRecords, clock(), File(workDir, "empty").apply { createNewFile() }, onRead = { onFileRead?.invoke(it.path) }, onBytes = { check() })
        try {
            val plan = withLibrary(state, scan) { saved -> archives.localPlan(scan, saved) }
            // What was read is remembered whatever happens on the way to the server.
            app.libraryRecords.save()
            var before = startingIndex(client, folder, state, plan)
            val mine = uploadChanges(client, folder, state, before, plan, scan, sparing) {
                makeRoom(client, folder, state, before, plan)?.also { before = it } != null
            }
            // On a full server where nothing new arrived everything stays as it is.
            val index = if (mine.full && !mine.arrived) before else merge(client, folder, state, before, plan, mine).also { writeIndex(client, folder, state, before, it) }.index
            val unsaved = mine.waiting + plan.unsaved
            return SyncResult(
                index = index,
                waiting = plan.notebooks.filter { it.id in unsaved || it.id in mine.noRoom }.map { it.title },
                damaged = mine.notebooks.values.filter { it.damaged.isNotEmpty() }.map { it.title },
                unsaved = unsaved.isNotEmpty(),
                full = mine.full,
                leftBehind = mine.noRoom + mine.resting.keys,
                restsUntil = mine.resting.values.minOrNull(),
            )
        } catch (e: Busy) {
            return null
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
    private suspend fun startingIndex(client: WebDavClient, folder: Folder, state: SyncState, plan: LibraryArchives.Plan): RemoteIndex {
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
            client.stream(root + DOCS + entry.name, restorer::documentRow)
        } catch (e: WebDavException) {
            if (e.failure == WebDavFailure.NOT_FOUND) null else throw e
        } ?: return null
        val (id, fingerprint) = ARCHIVE_NAME.matchEntire(entry.name)!!.destructured
        return archives.notebookOf(row, fingerprint, size = entry.size.coerceAtLeast(0)).takeIf { it.id == id }
    }

    /**
     * This device's versions as they are on the server after the uploads, by notebook. [waiting]
     * are those that could not be archived, [noRoom] those that did not fit, [resting] those that
     * go later, with the time, and [gone] those that were deleted meanwhile. [library] is null when
     * it did not fit. [largeAt]: when large ones arrived; [arrived]: something new is there.
     */
    private class Uploaded(
        val notebooks: Map<String, RemoteDocument>,
        val library: RemoteArchive?,
        val waiting: Set<String>,
        val noRoom: Set<String>,
        val resting: Map<String, Long>,
        val gone: Set<String>,
        val largeAt: Map<String, Long>,
        val arrived: Boolean,
    ) {
        /** The server had no room for something. */
        val full: Boolean get() = library == null || noRoom.isNotEmpty()
    }

    /**
     * Uploads what the server does not have yet, one archive at a time: as the copy on this tablet has
     * it already ([ready]), otherwise built, uploaded and deleted locally. When the server is full,
     * [makeRoom] is asked once; what still does not fit waits, and smaller archives are tried.
     * [sparing]: see [sync].
     */
    private suspend fun uploadChanges(
        client: WebDavClient,
        folder: Folder,
        state: SyncState,
        before: RemoteIndex,
        plan: LibraryArchives.Plan,
        scan: LibraryScan,
        sparing: Boolean,
        makeRoom: suspend () -> Boolean,
    ): Uploaded {
        val now = clock()
        val documents = before.documents.associateBy { it.id }
        val present = (folder.docs + folder.top).associate { it.name to it.size }
        val notebooks = HashMap<String, RemoteDocument>()
        val waiting = HashSet<String>()
        val gone = HashSet<String>()
        val noRoom = HashSet<String>()
        val resting = HashMap<String, Long>()
        val largeAt = HashMap<String, Long>()

        /** What had no room not long ago has none now, and is not even packed. */
        val refused = state.noRoom?.takeIf { sparing && now - it.at in 0 until UpkeepRules.REFUSED_PAUSE_MS }
        fun isTooLarge(archive: String) = refused != null && plan.bytes.getValue(archive) >= refused.bytes

        /** Until when [notebook] rests, because its version on the server is large and new; null when it does not. */
        fun restsUntil(notebook: RemoteDocument): Long? {
            val there = documents[notebook.id]?.takeIf { sparing && it.archive == state.base[notebook.id] } ?: return null
            val arrivedAt = state.largeAt[notebook.id]?.takeIf { it <= now } ?: return null
            return (arrivedAt + UpkeepRules.restOf(minOf(there.size, plan.bytes.getValue(notebook.archive)))).takeIf { it > now }
        }

        val changed = plan.notebooks.filter { notebook ->
            val there = documents[notebook.id]?.versions?.firstOrNull { it.archive == notebook.archive && present.has(it) }
            if (there != null) notebooks[notebook.id] = notebook.copy(size = there.size)
            there == null
        }.filter { notebook ->
            val until = restsUntil(notebook)
            when {
                until != null -> resting[notebook.id] = until
                isTooLarge(notebook.archive) -> noRoom += notebook.id
                else -> return@filter true
            }
            false
        }
        val sameLibrary = before.library.current.takeIf { it.archive == plan.library.archive && present.has(it) }
        val steps = changed.size + (if (sameLibrary == null) 1 else 0)
        val file = File(workDir, "archive$ZIP")
        fun progress(step: Int) = { part: Float -> _status.update { it.copy(progress = (step + part) / steps) } }
        var tooLarge = Long.MAX_VALUE
        var askedForRoom = false
        var arrived = false

        /** The size of the archive [parcel] of what is planned as [planned] on the server, as [name]; null when there is no room for it. */
        suspend fun send(dir: List<String>, name: String, parcel: Parcel, step: Int, planned: String = name): Long? {
            while (true) {
                if (parcel.size >= tooLarge) return null
                try {
                    return upload(client, dir, name, parcel, present, state, progress(step)).also { arrived = true }
                } catch (e: WebDavException) {
                    if (e.failure != WebDavFailure.QUOTA) throw e
                }
                if (askedForRoom || !makeRoom()) {
                    tooLarge = parcel.size
                    // On disk at once: whatever ends this sync, it is not sent again soon.
                    updateState { it.copy(noRoom = NoRoom(plan.bytes.getValue(planned), now)) }
                }
                askedForRoom = true
            }
        }

        /** [notebook] is there with this [size], or there was no room for it. */
        fun settle(notebook: RemoteDocument, size: Long?) {
            if (size == null) {
                noRoom += notebook.id
                return
            }
            notebooks[notebook.id] = notebook.copy(size = size)
            if (UpkeepRules.restOf(size) > UpkeepRules.SERVER_PAUSE_MS) largeAt[notebook.id] = clock()
        }

        val ready = if (steps == 0) emptyMap() else ready()

        /** Sends [name] as it is there already; false when it is not, or not whole. [size] gets what [send] returns. */
        suspend fun sendReady(dir: List<String>, name: String, step: Int, size: (Long?) -> Unit): Boolean {
            val archive = ready[name] ?: return false
            try {
                size(send(dir, name, Parcel(archive.size, archive.sha256, archive.open), step))
                return true
            } catch (e: UnreadableException) {
                Log.w(TAG, "an archive of the copy on this tablet cannot be used")
                archive.onDamaged()
                return false
            }
        }

        changed.forEachIndexed { step, notebook ->
            currentCoroutineContext().ensureActive()
            if (sendReady(folder.root + DOCS, notebook.archive, step) { settle(notebook, it) }) return@forEachIndexed
            val built = try {
                withLibrary(state, scan) { archives.buildNotebook(notebook.id, file, scan) }
            } catch (e: IOException) {
                Log.w(TAG, "a notebook could not be archived: ${e.javaClass.simpleName}")
                waiting += notebook.id
                return@forEachIndexed
            }
            if (built == null) gone += notebook.id else settle(built, send(folder.root + DOCS, built.archive, Parcel(file), step, notebook.archive))
        }
        var library = sameLibrary?.let { plan.library.copy(size = it.size) }
        if (sameLibrary == null && !isTooLarge(plan.library.archive) && !sendReady(folder.root, plan.library.archive, changed.size) { size -> library = size?.let { plan.library.copy(size = it) } }) {
            val built = withLibrary(state, scan) { archives.buildLibrary(file, scan) }
            library = send(folder.root, built.archive, Parcel(file), changed.size, plan.library.archive)?.let { built.copy(size = it) }
        }
        file.delete()
        _status.update { it.copy(progress = 1f) }
        return Uploaded(notebooks, library, waiting, noRoom, resting, gone, largeAt, arrived)
    }

    /**
     * The server is full: takes out of the index what may leave it anyway ([ServerMerge.expire])
     * and deletes those archives. Returns the index that is in the folder now, or null when
     * nothing was to be gained. The rest of the index stays the other sync's, so what this one
     * makes of it is the same as before.
     */
    private suspend fun makeRoom(client: WebDavClient, folder: Folder, state: SyncState, before: RemoteIndex, plan: LibraryArchives.Plan): RemoteIndex? {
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
     * Uploads [parcel] as [name], unless exactly that archive already reached the server in a run
     * that was interrupted; returns its size there. The name is noted before anything is sent, so
     * a later sync knows whose file it is; not when a restore replaced the library since [state]
     * was read: then the archive holds what the restore took away, and belongs to the index.
     * It gets its name only when what was sent is what it should be.
     */
    private fun upload(client: WebDavClient, dir: List<String>, name: String, parcel: Parcel, present: Map<String, Long>, state: SyncState, progress: (Float) -> Unit): Long {
        fun note(size: Long) = updateState { if (it.libraryGeneration == state.libraryGeneration) it.copy(uploaded = it.uploaded + (name to size)) else it }
        val done = loadState().uploaded[name] ?: 0
        if (done > 0 && present[name] == done) return done
        note(0)
        val size = parcel.size
        try {
            client.put(dir + (name + PART), size, parcel::open) { sent -> progress(sent.toFloat() / size.coerceAtLeast(1)) }
            if (!parcel.isWhole()) throw UnreadableException()
            client.move(dir + (name + PART), dir + name, overwrite = true)
        } catch (e: WebDavException) {
            // On a full server, what did arrive of it takes the room of others.
            if (e.failure == WebDavFailure.QUOTA) runCatching { client.delete(dir + (name + PART)) }
            // Sent for nothing, and that does not change by itself.
            if (e.failure == WebDavFailure.FORBIDDEN) updateState { it.copy(refusedAt = clock()) }
            throw e
        }
        note(size)
        return size
    }

    /** An archive on its way; with [sha256] it is compared with that while it is read. */
    private class Parcel(val size: Long, private val sha256: String?, private val source: () -> InputStream) {
        constructor(file: File) : this(file.length(), null, file::inputStream)

        private val digest = sha256?.let { MessageDigest.getInstance("SHA-256") }

        fun open(): InputStream = source().let { input ->
            digest?.run {
                reset()
                DigestInputStream(input, this)
            } ?: input
        }

        /** After it was read to its end. */
        fun isWhole(): Boolean = digest == null || digest.digest().toHex() == sha256
    }

    /** The new index and what this device has to remember about it. */
    private class Merged(
        val index: RemoteIndex,
        val base: Map<String, String>,
        val libraryBase: String?,
        val asked: Set<String>,
        val current: Set<String>,
        val largeAt: Map<String, Long>,
    )

    private fun merge(client: WebDavClient, folder: Folder, state: SyncState, found: RemoteIndex, plan: LibraryArchives.Plan, mine: Uploaded): Merged {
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
            // What was made out of a lost database may say less than the version before: that one stays its 30 days.
            val replaced = if (id in state.rebuilt && entry != null && entry.archive != version.archive) listOf(entry.current) else emptyList()
            val unnamed = replaced + if (newlyDamaged) unnamedVersions(client, folder, id, named = before.archives + version.archive) else emptyList()
            ServerMerge.notebook(entry, version, state.base[id], ownIndex, serverNow, unnamed)
        }
        val elsewhere = ServerMerge.elsewhere(before.documents, here.toSet(), state.base, asked = state.missing, confirmed = state.missingConfirmed, now = serverNow, noted = app.files.notes.read().documents.keys)
        val library = ServerMerge.library(
            before.library,
            mine.library ?: before.library,
            base = if (mine.library == null) before.library.archive else state.libraryBase.takeIf { state.rebuilt.isEmpty() },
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
        return Merged(index, base, libraryBase = mine.library?.archive ?: state.libraryBase, elsewhere.asked, current = mine.notebooks.keys, mine.largeAt)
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
            written.copy(
                base = merged.base,
                libraryBase = merged.libraryBase,
                missing = merged.asked,
                missingConfirmed = emptySet(),
                rebuilt = it.rebuilt - merged.current.intersect(state.rebuilt),
                largeAt = it.largeAt.filterValues { at -> clock() - at in 0 until UpkeepRules.SERVER_LATEST_MS } + merged.largeAt,
            )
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
     * Runs [block] while no restore can replace the library, after saving the latest ink and making
     * files with the texts that are open for [scan]; it is told whether that worked for every page. Throws [Busy] when the library was replaced since
     * [state] was read, or when a restore could not bring it to a whole state.
     */
    private suspend fun <T> withLibrary(state: SyncState, scan: LibraryScan, block: suspend (saved: Boolean) -> T): T = app.upkeep.inTurn {
        app.restoreLock.withLock {
            if (isReplaced(state.libraryGeneration)) throw Busy()
            holding = true
            try {
                val saved = app.pageStore.flushAll()
                scan.openTexts = app.pageStore.openTexts(File(workDir, OPEN_TEXTS))
                block(saved)
            } finally {
                holding = false
            }
        }
    }

    /** True when a restore exchanged the library since it was [generation], or is about to. */
    private fun isReplaced(generation: Int) = manager.restorePending || loadState().libraryGeneration != generation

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
     * replaced: this may be the last place that has it. [keepReplaced] as in [BackupManager.restoreFrom].
     */
    suspend fun restoreAll(remote: RemoteBackup, onProgress: (Float) -> Unit, onSwapping: () -> Unit = {}, onGaps: (RestoreGaps) -> Unit = {}, keepReplaced: Boolean = true): ServerProblem? {
        busy.lock()
        try {
            val config = loadConfig()
            val client = client(config) ?: return ServerProblem.PASSWORD_NEEDED
            val work = workDir.apply { deleteRecursively(); mkdirs() }
            try {
                val full = File(work, "full$ZIP")
                val index = withContext(io) {
                    restorer.assembleAll(sourceOf(client, config.folderPath), remote, work, full, onGaps) { onProgress(it * 0.6f) }
                }
                onSwapping()
                val result = withContext(NonCancellable) {
                    full.inputStream().use { manager.restoreFrom(it, full.length(), keepReplaced) { p -> onProgress(0.6f + p * 0.4f) } }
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

    private fun sourceOf(client: WebDavClient, root: List<String>) = ArchiveSource { notebook, version, target ->
        download(client, (if (notebook) root + DOCS else root) + version.archive, target, version.size)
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
                Result.success(restorer.importCopy(file, work))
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

    /** See [ArchiveRestore.importCopy]. */
    internal suspend fun importCopy(file: File, work: File): String = restorer.importCopy(file, work)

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

    internal companion object {
        const val TAG = "ServerBackup"
        const val CONFIG_FILE = "server_backup.json"
        const val STATE_FILE = "server_backup_state.json"
        const val INDEX = "index.json"
        const val PART = ".part"
        const val INDEX_PART = INDEX + PART
        const val DOCS = "docs"

        /** Where documents and stickers are inside an archive (see [BackupManager]). */
        const val DOCUMENT_FILES = "files/docs"
        const val TRASH_FILES = "files/trash"
        const val STICKER_FILES = "files/stickers"
        const val ZIP = ".zip"
        const val LIBRARY_PREFIX = "library-"
        const val PROBE = ".betternotes-check"

        /** Folder in the one a run works in, for the pages with a text that is open just now. */
        const val OPEN_TEXTS = "open-texts"

        /** Names only this app gives: `<document id>-<fingerprint>.zip`, `library-<fingerprint>.zip`. */
        val ARCHIVE_NAME = Regex("(.+)-([0-9a-f]{24})\\.zip")

        /** An archive that is not completely uploaded. */
        val UNFINISHED_NAME = Regex(".+-[0-9a-f]{24}\\.zip\\.part")

        /** View state that changes by just opening a notebook; it travels with the next real change. */
        val VOLATILE_COLUMNS = setOf("lastOpenedAt", "viewState", "lastPageIndex")

        /** Open tabs, tag names (they belong to the library part; the links count), and what the indexer notes for itself. */
        val SKIP_TABLES = setOf("open_tabs", "tags", "page_index_state")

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
}

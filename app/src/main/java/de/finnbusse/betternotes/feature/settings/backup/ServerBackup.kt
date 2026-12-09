package de.finnbusse.betternotes.feature.settings.backup

import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.Base64
import android.util.Log
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DocumentFiles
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** How a sync ended. */
sealed interface SyncOutcome {
    /** The server now holds the current library. */
    data object Done : SyncOutcome

    /**
     * The server holds the library except [heldBack] notebooks whose files could not be read or
     * saved completely; their older server copy stays and they are tried again.
     */
    data class Partial(val heldBack: Int) : SyncOutcome

    /** Switched off, not set up, or another sync is running. */
    data object Skipped : SyncOutcome

    /** A restore is running; try again later. */
    data object Busy : SyncOutcome
    data class Failed(val problem: ServerProblem) : SyncOutcome
}

/** What the server holds, for the restore list. */
data class RemoteBackup(val index: RemoteIndex)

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
 * Each changed document keeps its previous archive as one extra generation.
 *
 * A notebook that disappears from this device is never removed from the server in the same sync:
 * it stays in the index as deleted, with its archives, for [TOMBSTONE_RETENTION_MS] measured by
 * the server's clock. Notebooks this device never had (another device's, before a take-over or
 * restore) are carried over unchanged. When many notebooks disappear at once, nothing is changed
 * until the user confirms ([ServerProblem.MANY_MISSING]).
 *
 * Never blocks the main thread and never throws; the outcome is in [status].
 */
class ServerBackup(
    private val app: AppContainer,
    private val cipher: SecretCipher = KeystoreCipher(),
    private val httpClient: OkHttpClient = WebDavClient.defaultHttpClient,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val manager by lazy { BackupManager(app, io) }

    private val configFile: File get() = File(app.files.docsRoot.parentFile, CONFIG_FILE)
    private val stateFile: File get() = File(app.context.noBackupFilesDir, STATE_FILE)
    private val workDir: File get() = File(app.context.cacheDir, "server-backup")

    private val fileLock = Any()
    private val _status by lazy { MutableStateFlow(statusOf(loadConfig(), loadState())) }

    /** Settings, last outcome and progress (hot). */
    val status: StateFlow<ServerBackupStatus> get() = _status.asStateFlow()

    /** One sync or server restore at a time. */
    private val busy = Mutex()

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
        updateState { it.copy(lastProblem = null, lastSuccessAt = null, indexWriteId = null, target = null, uploaded = emptyMap()) }
    }

    /**
     * After [ServerProblem.OTHER_DEVICE]: this device takes over the folder. Its next sync merges:
     * notebooks only the other device has stay on the server unchanged; where a notebook exists on
     * both, this device's copy becomes current and the other one the previous generation.
     */
    suspend fun takeOver(): ServerProblem? = withContext(io) {
        val config = loadConfig()
        val client = client(config) ?: return@withContext ServerProblem.PASSWORD_NEEDED
        try {
            val remote = readIndex(client, config.folderPath)
            updateState { it.copy(indexWriteId = remote?.writeId, target = config.target, lastProblem = null) }
            null
        } catch (e: WebDavException) {
            ServerProblem.of(e.failure)
        }
    }

    /** After [ServerProblem.MANY_MISSING]: the user confirms the missing notebooks are meant to go. */
    fun allowMissing() = updateState { it.copy(allowMissing = true, lastProblem = null) }

    /**
     * The library was replaced by a restore: notebooks the server holds but the restored library
     * lacks were not deleted by the user, so they are carried over instead of being marked deleted.
     */
    fun onLibraryReplaced() = updateState { it.copy(knownDocs = emptySet()) }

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
        val now = System.currentTimeMillis()
        try {
            val client = client(config) ?: return fail(ServerProblem.PASSWORD_NEEDED, now)
            _status.update { it.copy(running = true, progress = null) }
            val quick = withContext(io) { runCatching { app.autoBackup.fingerprint() }.getOrNull() }
            val result = withContext(io) { syncBlocking(client, config) }
                ?: return SyncOutcome.Busy
            val stats = result.index
            updateState {
                it.copy(
                    lastSuccessAt = now,
                    lastAttemptAt = now,
                    lastProblem = null,
                    // Held-back notebooks are still to do: the next background sync must not skip them.
                    libraryFingerprint = if (result.heldBack == 0) quick else null,
                    documents = stats.liveDocuments.size,
                    bytes = stats.size,
                    heldBack = result.heldBack,
                )
            }
            return if (result.heldBack == 0) SyncOutcome.Done else SyncOutcome.Partial(result.heldBack)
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

    private class Busy : Exception()

    private class SyncResult(val index: RemoteIndex, val heldBack: Int)

    /** The sync itself; returns the index written, or null when a restore got in the way. */
    private suspend fun syncBlocking(client: WebDavClient, config: ServerConfig): SyncResult? {
        var state = loadState()
        if (state.target != config.target) {
            state = state.copy(target = config.target, uploaded = emptyMap(), indexWriteId = null)
            saveState(state)
        }
        val root = config.folderPath
        val docsPath = root + DOCS

        client.mkcolRecursive(docsPath)
        val remote = readIndex(client, root)
        if (remote != null && remote.deviceId != state.deviceId && remote.writeId != state.indexWriteId) {
            throw SyncProblem(ServerProblem.OTHER_DEVICE)
        }

        val work = workDir.apply { deleteRecursively(); mkdirs() }
        val plan = try {
            withRestoreLock { localPlan(state) }
        } catch (e: Busy) {
            return null
        }
        state = loadState()
        if (plan.documents.isEmpty() && remote != null && remote.liveDocuments.isNotEmpty()) throw SyncProblem(ServerProblem.EMPTY_LIBRARY)

        // Notebooks this device had and no longer has. Many at once is more likely a damaged
        // database or an old backup restored than the user's wish: ask before marking them.
        val localIds = plan.documents.mapTo(HashSet()) { it.id }
        val known = state.knownDocs
            ?: if (remote != null && remote.deviceId == state.deviceId) remote.documents.mapTo(HashSet()) { it.id } else emptySet()
        val live = remote?.liveDocuments.orEmpty()
        val missing = live.count { it.id !in localIds && it.id in known }
        if (!state.allowMissing && missing >= 2 && (missing * 2 > live.size || missing >= MANY_MISSING_ABSOLUTE)) {
            throw SyncProblem(ServerProblem.MANY_MISSING)
        }

        val remoteDocs = remote?.documents.orEmpty().associateBy { it.id }
        val existing = client.list(docsPath).orEmpty().associate { it.name to it.size }
        val existingRoot = client.list(root).orEmpty().associate { it.name to it.size }

        // A document whose latest ink is not on disk yet, or with a page file that cannot be
        // read, keeps the copy the server already holds; it is uploaded once it is whole again.
        val outdated = plan.documents.filter { remoteDocs[it.id]?.fingerprint != it.fingerprint }
        val held = outdated.filter { it.id in remoteDocs && holdBack(it.id) }.mapTo(HashSet()) { it.id }
        val changed = outdated.filter { it.id !in held }
        val libraryChanged = remote?.library?.fingerprint != plan.libraryFingerprint
        val steps = (changed.size + (if (libraryChanged) 1 else 0)).coerceAtLeast(1)
        var step = 0

        // 1. Changed documents, one at a time (built, uploaded, deleted locally).
        val written = HashMap<String, RemoteArchive>()
        for (doc in changed) {
            currentCoroutineContext().ensureActive()
            val base = step.toFloat() / steps
            val archive = upload(client, docsPath, work, state, existing, "${doc.id}-", { base + it / steps }) { target ->
                buildDocument(doc.id, target)
            } ?: return null
            written[doc.id] = archive
            state = loadState()
            step++
        }
        val library = if (libraryChanged) {
            val base = step.toFloat() / steps
            upload(client, root, work, state, existingRoot, LIBRARY_PREFIX, { base + it / steps }) { target -> buildLibrary(target) } ?: return null
        } else {
            remote!!.library
        }
        _status.update { it.copy(progress = 1f) }

        // 2. The index, last. Another device may have written meanwhile: never overwrite it.
        currentCoroutineContext().ensureActive()
        val latest = readIndex(client, root)
        if (latest?.writeId != remote?.writeId) throw SyncProblem(ServerProblem.OTHER_DEVICE)
        val serverNow = client.serverTime
        val local = plan.documents.map { doc ->
            val before = remoteDocs[doc.id]
            val now = written[doc.id]
            if (now == null) {
                before!!.copy(title = doc.title, type = doc.type, folderId = doc.folderId, trashed = doc.trashed, modifiedAt = doc.modifiedAt, deleted = false, deletedAt = null)
            } else {
                val previous = if (before != null && before.archive != now.archive) before else null
                RemoteDocument(
                    id = doc.id,
                    title = doc.title,
                    type = doc.type,
                    folderId = doc.folderId,
                    trashed = doc.trashed,
                    modifiedAt = doc.modifiedAt,
                    fingerprint = now.fingerprint,
                    size = now.size,
                    archive = now.archive,
                    previous = previous?.archive ?: before?.previous,
                    previousSize = previous?.size ?: before?.previousSize ?: 0,
                    previousModifiedAt = previous?.modifiedAt ?: before?.previousModifiedAt,
                )
            }
        }
        // What the server has and this device lacks: kept. Deleted here: marked, and only dropped
        // once the server's clock says the retention time is over (never in the sync that marks it).
        val elsewhere = remote?.documents.orEmpty().filter { it.id !in localIds }.mapNotNull { doc ->
            when {
                doc.deleted -> when {
                    doc.deletedAt == null -> doc.copy(deletedAt = serverNow)
                    serverNow != null && serverNow - doc.deletedAt >= TOMBSTONE_RETENTION_MS -> null
                    else -> doc
                }
                doc.id in known -> doc.copy(deleted = true, deletedAt = serverNow)
                else -> doc
            }
        }
        val documents = local + elsewhere
        val libraryEntry = if (libraryChanged && remote != null && remote.library.archive.isNotEmpty() && remote.library.archive != library.archive) {
            library.copy(previous = remote.library.archive, previousSize = remote.library.size)
        } else if (libraryChanged) {
            library.copy(previous = remote?.library?.previous, previousSize = remote?.library?.previousSize ?: 0)
        } else {
            library
        }
        val index = RemoteIndex(
            writeId = UUID.randomUUID().toString(),
            deviceId = state.deviceId,
            deviceName = Build.MODEL.orEmpty(),
            createdAt = System.currentTimeMillis(),
            appVersion = BuildConfig.VERSION_NAME,
            dbVersion = app.db.openHelper.readableDatabase.version,
            library = libraryEntry,
            folders = plan.folders,
            tags = plan.tags,
            documents = documents,
        )
        val indexFile = File(work, INDEX).apply { writeText(json.encodeToString(index)) }
        client.put(root + INDEX_PART, indexFile)
        client.move(root + INDEX_PART, root + INDEX, overwrite = true)
        updateState { it.copy(indexWriteId = index.writeId, knownDocs = localIds, allowMissing = false) }

        // 3. Clean up: archives no index refers to any more, and leftovers of interrupted runs.
        val keepDocs = documents.flatMap { listOfNotNull(it.archive, it.previous) }.toSet()
        val keepRoot = setOfNotNull(INDEX, libraryEntry.archive, libraryEntry.previous)
        runCatching {
            client.list(docsPath).orEmpty().filter { !it.isCollection && it.name !in keepDocs && isOurs(it.name) }.forEach { client.delete(docsPath + it.name) }
            client.list(root).orEmpty().filter {
                !it.isCollection && it.name !in keepRoot && (it.name.startsWith(LIBRARY_PREFIX) || it.name == INDEX_PART)
            }.forEach { client.delete(root + it.name) }
        }
        updateState { it.copy(uploaded = it.uploaded.filterKeys { name -> name in keepDocs || name in keepRoot }) }
        return SyncResult(index, held.size)
    }

    private fun isOurs(name: String) = name.endsWith(ZIP) || name.endsWith(ZIP + PART)

    /**
     * Builds one archive (under the restore lock) and uploads it under its fingerprinted name,
     * unless that exact archive already reached the server (an interrupted run).
     */
    private suspend fun upload(
        client: WebDavClient,
        dir: List<String>,
        work: File,
        state: SyncState,
        existing: Map<String, Long>,
        prefix: String,
        progress: (Float) -> Unit,
        build: (File) -> String,
    ): RemoteArchive? {
        val file = File(work, "$prefix${UUID.randomUUID()}$ZIP")
        try {
            val fingerprint = try {
                withRestoreLock { build(file) }
            } catch (e: Busy) {
                return null
            }
            val name = "$prefix$fingerprint$ZIP"
            val size = file.length()
            val done = loadState().uploaded[name]
            if (done == null || existing[name] != done) {
                client.put(dir + (name + PART), file) { sent -> progress(sent.toFloat() / size.coerceAtLeast(1)) }
                client.move(dir + (name + PART), dir + name, overwrite = true)
                updateState { it.copy(uploaded = it.uploaded + (name to size)) }
            }
            return RemoteArchive(archive = name, fingerprint = fingerprint, size = loadState().uploaded[name] ?: size)
        } finally {
            file.delete()
        }
    }

    private suspend fun <T> withRestoreLock(block: suspend () -> T): T {
        // A restore replaces the library: never read it half-way through one.
        if (!app.restoreLock.tryLock()) throw Busy()
        try {
            app.pageStore.flushAll()
            return block()
        } finally {
            app.restoreLock.unlock()
        }
    }

    // ------------------------------------------------------------ local content

    private class PlannedDocument(
        val id: String,
        val title: String,
        val type: String,
        val folderId: String?,
        val trashed: Boolean,
        val modifiedAt: Long,
        val fingerprint: String,
    )

    private class Plan(
        val documents: List<PlannedDocument>,
        val libraryFingerprint: String,
        val folders: List<RemoteFolder>,
        val tags: List<RemoteTag>,
    )

    /** Fingerprints of every document and of the library part, from cached file hashes. */
    private fun localPlan(state: SyncState): Plan {
        val db = app.db.openHelper.readableDatabase
        val docs = ArrayList<Array<Any?>>()
        db.query("SELECT id, title, type, folderId, trashedAt, modifiedAt FROM documents ORDER BY id").use { c ->
            while (c.moveToNext()) docs += arrayOf(c.getString(0), c.getString(1), c.getString(2), c.getString(3), if (c.isNull(4)) null else c.getLong(4), c.getLong(5))
        }
        val folders = ArrayList<RemoteFolder>()
        db.query("SELECT id, parentId, name FROM folders ORDER BY id").use { c -> while (c.moveToNext()) folders += RemoteFolder(c.getString(0), c.getString(1), c.getString(2)) }
        val tags = ArrayList<RemoteTag>()
        db.query("SELECT id, name FROM tags ORDER BY id").use { c -> while (c.moveToNext()) tags += RemoteTag(c.getString(0), c.getString(1)) }

        val hashes = HashMap(state.fileHashes)
        val seen = HashSet<String>()
        val planned = docs.map { row ->
            val id = row[0] as String
            val fingerprinter = Fingerprinter()
            manager.observeRows(documentSelection(id, emptyList()), fingerprinter)
            for ((name, file) in documentFiles(id)) {
                seen += name
                fingerprinter.addFile(name, cachedHash(hashes, name, file))
            }
            PlannedDocument(id, row[1] as String? ?: "", row[2] as String? ?: "", row[3] as String?, row[4] != null, row[5] as Long, fingerprinter.finish())
        }
        val library = Fingerprinter()
        manager.observeRows(librarySelection(emptyList()), library)
        for ((name, file) in libraryFiles()) {
            seen += name
            library.addFile(name, cachedHash(hashes, name, file))
        }
        val libraryFingerprint = library.finish(manager.settingsJson())
        updateState { it.copy(fileHashes = hashes.filterKeys { name -> name in seen }) }
        return Plan(planned, libraryFingerprint, folders, tags)
    }

    private fun cachedHash(hashes: MutableMap<String, String>, name: String, file: File): String {
        val stamp = "${file.length()}:${file.lastModified()}:"
        hashes[name]?.takeIf { it.startsWith(stamp) }?.let { return it.removePrefix(stamp) }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val hex = digest.digest().toHex()
        hashes[name] = stamp + hex
        return hex
    }

    /** Writes the archive of one document to [target]; returns the fingerprint of what it holds. */
    private fun buildDocument(docId: String, target: File): String {
        val files = documentFiles(docId)
        val stamps = files.associate { (name, file) -> name to "${file.length()}:${file.lastModified()}:" }
        val fingerprinter = Fingerprinter()
        target.outputStream().use { manager.writeArchive(it, documentSelection(docId, files), fingerprinter) }
        val fingerprint = fingerprinter.finish()
        rememberHashes(fingerprinter, files, stamps)
        return fingerprint
    }

    private fun buildLibrary(target: File): String {
        val files = libraryFiles()
        val stamps = files.associate { (name, file) -> name to "${file.length()}:${file.lastModified()}:" }
        val settings = manager.settingsJson()
        val fingerprinter = Fingerprinter()
        target.outputStream().use { manager.writeArchive(it, librarySelection(files), fingerprinter) }
        rememberHashes(fingerprinter, files, stamps)
        return fingerprinter.finish(settings)
    }

    /** Keeps the hashes computed while archiving, for files that did not change meanwhile. */
    private fun rememberHashes(fingerprinter: Fingerprinter, files: List<Pair<String, File>>, stamps: Map<String, String>) {
        val fresh = HashMap<String, String>()
        for ((name, file) in files) {
            val stamp = stamps[name] ?: continue
            val hash = fingerprinter.fileHashes[name] ?: continue
            if (stamp == "${file.length()}:${file.lastModified()}:") fresh[name] = stamp + hash
        }
        if (fresh.isNotEmpty()) updateState { it.copy(fileHashes = it.fileHashes + fresh) }
    }

    private fun documentFiles(docId: String): List<Pair<String, File>> {
        val dir = File(app.files.docsRoot, docId)
        if (!dir.isDirectory) return emptyList()
        return BackupFiles.select(dir).map { "files/docs/$docId/${it.relativeTo(dir).invariantSeparatorsPath}" to it }.sortedBy { it.first }
    }

    /**
     * True when [docId] must not replace its server copy now: changes of an open page could not
     * be saved (the files hold an older state), or a page file is damaged (it would push the
     * last good copy out).
     */
    private fun holdBack(docId: String): Boolean {
        if (app.pageStore.hasUnsavedChanges(docId)) return true
        val pages = File(File(app.files.docsRoot, docId), "pages")
        return pages.listFiles { f -> f.name.endsWith(DocumentFiles.PAGE_EXTENSION) }.orEmpty().any(BackupFiles::isDamagedPage)
    }

    private fun libraryFiles(): List<Pair<String, File>> {
        val dir = app.files.stickersDir
        return BackupFiles.select(dir).map { "files/stickers/${it.relativeTo(dir).invariantSeparatorsPath}" to it }.sortedBy { it.first }
    }

    // ------------------------------------------------------------------ restore

    /** Reads what the server holds. */
    suspend fun loadRemote(): Result<RemoteBackup> = withContext(io) {
        val config = loadConfig()
        val client = client(config) ?: return@withContext Result.failure(SyncProblem(ServerProblem.PASSWORD_NEEDED))
        try {
            val index = readIndex(client, config.folderPath) ?: return@withContext Result.failure(SyncProblem(ServerProblem.NO_BACKUP))
            Result.success(RemoteBackup(index))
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
     * swap leaves everything as it was. Returns null on success.
     */
    suspend fun restoreAll(remote: RemoteBackup, onProgress: (Float) -> Unit, onSwapping: () -> Unit = {}): ServerProblem? {
        busy.lock()
        try {
            val config = loadConfig()
            val client = client(config) ?: return ServerProblem.PASSWORD_NEEDED
            val index = remote.index
            val work = workDir.apply { deleteRecursively(); mkdirs() }
            try {
                val full = File(work, "full$ZIP")
                withContext(io) { assemble(client, config.folderPath, index, work, full) { onProgress(it * 0.6f) } }
                onSwapping()
                val result = withContext(NonCancellable) {
                    full.inputStream().use { manager.restoreFrom(it, full.length()) { p -> onProgress(0.6f + p * 0.4f) } }
                }
                return when (result) {
                    is RestoreResult.Success -> {
                        // This device now continues the backup in that folder.
                        updateState {
                            it.copy(
                                target = config.target,
                                indexWriteId = index.writeId,
                                uploaded = (index.documents.map { d -> d.archive to d.size } + (index.library.archive to index.library.size)).toMap(),
                                libraryFingerprint = null,
                                knownDocs = index.liveDocuments.mapTo(HashSet()) { d -> d.id },
                                allowMissing = false,
                                lastProblem = null,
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
     */
    private suspend fun assemble(client: WebDavClient, root: List<String>, index: RemoteIndex, work: File, target: File, onProgress: (Float) -> Unit) {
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

        try {
            ZipOutputStream(BufferedOutputStream(target.outputStream())).use { out ->
                out.setLevel(Deflater.NO_COMPRESSION)
                val libraryFile = File(work, "library$ZIP")
                download(client, root + index.library.archive, libraryFile, index.library.size)
                val libraryTables = HashSet<String>()
                val allTables = ArrayList<String>()
                val tagIds = HashSet<String>()
                var manifest: BackupManifest? = null
                readArchive(libraryFile) { name, input ->
                    when {
                        name == BackupManager.MANIFEST -> {
                            val parsed = runCatching { json.decodeFromString<BackupManifest>(input.readBytes().decodeToString()) }.getOrNull()
                                ?.takeIf { it.app == BackupManager.APP_ID } ?: throw SyncProblem(ServerProblem.DAMAGED)
                            manifest = parsed
                            // Every table of this app version; tables no archive holds are written empty.
                            allTables += (parsed.tables + manager.userTables(app.db.openHelper.readableDatabase)).distinct()
                            out.putNextEntry(ZipEntry(BackupManager.MANIFEST))
                            out.write(json.encodeToString(parsed.copy(documents = index.liveDocuments.size, createdAt = index.createdAt, tables = allTables)).toByteArray())
                            out.closeEntry()
                        }
                        manifest == null -> throw SyncProblem(ServerProblem.DAMAGED)
                        name.startsWith(BackupManager.DB_DIR) -> {
                            val table = name.removePrefix(BackupManager.DB_DIR).removeSuffix(".json")
                            libraryTables += table
                            writer(table)
                            eachRow(input) { row ->
                                if (table == "tags") row["id"]?.jsonPrimitive?.content?.let(tagIds::add)
                                append(table, row)
                            }
                        }
                        else -> out.copyEntry(name, input)
                    }
                }
                libraryFile.delete()
                done += index.library.size
                onProgress(done.toFloat() / total)

                for (doc in index.liveDocuments) {
                    currentCoroutineContext().ensureActive()
                    val file = File(work, "doc$ZIP")
                    download(client, root + DOCS + doc.archive, file, doc.size)
                    readArchive(file) { name, input ->
                        when {
                            name.startsWith(BackupManager.DB_DIR) -> {
                                val table = name.removePrefix(BackupManager.DB_DIR).removeSuffix(".json")
                                // Library tables (folders, tags) come from the library part only.
                                if (table !in libraryTables) {
                                    writer(table)
                                    eachRow(input) { row ->
                                        val tag = (row["tagId"] as? JsonPrimitive)?.content
                                        if (table != "document_tags" || tag == null || tag in tagIds) append(table, row)
                                    }
                                }
                            }
                            name.startsWith("files/docs/${doc.id}/") -> out.copyEntry(name, input)
                        }
                    }
                    file.delete()
                    done += doc.size
                    onProgress(done.toFloat() / total)
                }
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
    }

    private fun download(client: WebDavClient, path: List<String>, target: File, expected: Long) {
        val size = client.get(path, target)
        if (expected > 0 && size != expected) throw SyncProblem(ServerProblem.DAMAGED)
    }

    /** Calls [onEntry] for every entry of the ZIP [file]; the stream ends with the entry. */
    private inline fun readArchive(file: File, onEntry: (String, java.io.InputStream) -> Unit) {
        try {
            ZipInputStream(BufferedInputStream(file.inputStream())).use { zip ->
                val entryStream = object : java.io.FilterInputStream(zip) {
                    override fun close() = Unit
                }
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    onEntry(entry.name, entryStream)
                }
            }
        } catch (e: java.util.zip.ZipException) {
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
     * Restores one notebook from the server as a new copy next to the current library, from its
     * current archive or, with [previous], from the generation before. Returns the new id, or the
     * problem.
     */
    suspend fun restoreCopy(doc: RemoteDocument, previous: Boolean): Result<String> {
        val archive = (if (previous) doc.previous else doc.archive) ?: return Result.failure(SyncProblem(ServerProblem.NO_BACKUP))
        val expected = if (previous) doc.previousSize else doc.size
        busy.lock()
        val work = File(workDir, "copy-${UUID.randomUUID()}")
        try {
            val config = loadConfig()
            val client = client(config) ?: return Result.failure(SyncProblem(ServerProblem.PASSWORD_NEEDED))
            return withContext(io) {
                work.mkdirs()
                val file = File(work, "doc$ZIP")
                download(client, config.folderPath + DOCS + archive, file, expected)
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

    private fun readIndex(client: WebDavClient, root: List<String>): RemoteIndex? {
        // A replaced index.json can be briefly missing on some servers; the complete upload
        // waiting next to it (index.json.part) describes the newest state then.
        val main = client.getBytes(root + INDEX)?.let(::parseIndex)
        if (main != null) return main
        return client.getBytes(root + INDEX_PART)?.let(::parseIndex)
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
        writeAtomically(stateFile, json.encodeToString(fresh))
        fresh
    }

    private fun saveState(state: SyncState) = synchronized(fileLock) { writeAtomically(stateFile, json.encodeToString(state)) }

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
        heldBack = state.heldBack,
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
    private class Fingerprinter : BackupManager.ArchiveObserver {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var file: MessageDigest? = null
        private var fileName: String? = null

        /** Hashes of the files seen while archiving. */
        val fileHashes = HashMap<String, String>()

        override fun row(table: String, row: JsonObject) {
            if (table in SKIP_TABLES) return
            val content = if (table == "documents") JsonObject(row - VOLATILE_COLUMNS) else row
            digest.update("R:$table:$content\n".toByteArray())
        }

        override fun fileStart(name: String) {
            endFile()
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
        const val INDEX = "index.json"
        const val PART = ".part"
        const val INDEX_PART = INDEX + PART
        const val DOCS = "docs"
        const val ZIP = ".zip"
        const val LIBRARY_PREFIX = "library-"
        const val PROBE = ".betternotes-check"

        /** How long a notebook deleted on this device stays restorable on the server (server time). */
        const val TOMBSTONE_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

        /** This many notebooks missing at once always needs the user's confirmation. */
        const val MANY_MISSING_ABSOLUTE = 10

        /** View state that changes by just opening a notebook; it travels with the next real change. */
        val VOLATILE_COLUMNS = setOf("lastOpenedAt", "viewState", "lastPageIndex")

        /** Open tabs, and tag names (they belong to the library part; the links count). */
        val SKIP_TABLES = setOf("open_tabs", "tags")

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

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

package de.finnbusse.betternotes.feature.settings.backup

import android.os.Build
import android.util.Log
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.Upkeep
import de.finnbusse.betternotes.app.UpkeepState
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.ARCHIVE_NAME
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.INDEX
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.INDEX_PART
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.LIBRARY_PREFIX
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.OPEN_TEXTS
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.ZIP
import de.finnbusse.betternotes.feature.settings.backup.SharedFolderException.Reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * A complete, current copy of the library in the tablet's own shared storage, below
 * `Documents/BetterNotes`, without anything to set up: "clear storage", an uninstall or an app
 * that no longer starts do not take it along (docs/DATA-SAFETY.md, section 17).
 *
 * Every installation has a folder of its own there, laid out like the one on a server
 * ([ServerBackup]): `index.json`, `library-<fingerprint>.zip` and `docs/<id>-<fingerprint>.zip`.
 * What survives in it is decided by the same rules ([ServerMerge]); only this installation writes
 * there. Around that:
 *
 * - **Nothing goes before its successor is there.** An archive is written under a name of its
 *   own, read back and compared; the index is exchanged after all archives, and only then do
 *   archives go that no index names. The index is exchanged by way of a second complete one
 *   ([INDEX_PART]), so there is a readable one at every moment ([putIndex]).
 * - **Two versions of every notebook** are kept, deleted notebooks for 30 days of [UsageClock]
 *   time. An empty library is never copied, and many missing notebooks are asked about.
 * - **It never fills the tablet.** [reserveOf] stays free. For that, older versions go, the
 *   oldest first, but only those whose current one was read back; what still does not fit waits
 *   and is told about ([CopyProblem.SPACE]).
 * - **It never disturbs writing.** Runs happen in the background ([Upkeep]) and stop as
 *   soon as the user is back; the next one goes on from there. There is a pause between two of
 *   them ([dueAt]), also after one that was cut short in a large notebook, and on battery
 *   only a part of the old archives is checked ([CHECK_BYTES]). When none gets to its end, one waits
 *   for the charger, and after some days the user is told.
 * - **Every archive is compared with its checksum once a week**; one that is damaged, or that the
 *   storage does not give back, is made again.
 *
 * Never blocks the main thread and never throws; the outcome is in [status].
 */
class TabletCopy internal constructor(
    private val app: AppContainer,
    private val folder: SharedFolder,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val checkBytes: Long = CHECK_BYTES,
) {
    constructor(app: AppContainer) : this(app, SharedFolder.of(app.context))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val manager by lazy { BackupManager(app, io) }

    /** Gives up on what is being read or written when the run has to stop; set for the time of a run. */
    @Volatile
    private var check: () -> Unit = {}

    /** The run holds the restore lock at the moment ([withLibrary]). */
    @Volatile
    private var holding = false
    private val archives by lazy { LibraryArchives(app, manager, onFileRead = { onFileRead?.invoke(it) }, onBytes = { check() }) }
    private val restorer by lazy { ArchiveRestore(app, manager) }
    internal val reader by lazy { TabletCopyReader(archives, restorer) }

    private val stateFile: File get() = File(app.context.noBackupFilesDir, STATE_FILE)
    private val workDir: File get() = File(app.context.cacheDir, "tablet-copy")

    private val fileLock = Any()
    private val _status by lazy { MutableStateFlow(statusOf(loadState())) }

    /** Switch, last outcome and what is in the folder (hot). */
    val status: StateFlow<TabletCopyStatus> get() = _status.asStateFlow()

    /** One run, or one restore from a copy, at a time. */
    private val busy = Mutex()

    /** Called for every library file a run reads (tests count them). */
    internal var onFileRead: ((String) -> Unit)? = null

    // ------------------------------------------------------------------ settings

    private fun isOn(state: TabletCopyState) = state.enabled ?: folder.allowed

    /** The switch in the settings. What is in the folder stays there when it goes off. */
    suspend fun setEnabled(enabled: Boolean) = withContext(io) {
        updateState { it.copy(enabled = enabled, problem = null) }
    }

    /** The app was allowed to use the shared storage, or the permission was taken away again. */
    suspend fun refresh() = withContext(io) { refreshStatus() }

    /** The user deleted the notebooks asked about ([TabletCopyStatus.missing]): the next run marks them. */
    suspend fun confirmMissing() = withContext(io) {
        // Nothing is known to be current any more, so the next time the app is left it runs.
        updateState { it.copy(missing = emptySet(), missingConfirmed = it.missingConfirmed + it.missing, libraryFingerprint = null) }
    }

    /**
     * A restore replaced the library. What the copy holds of the one before stays for 30 days,
     * and what an interrupted run left is taken into the index. On disk when this returns.
     */
    fun onLibraryReplaced() {
        app.libraryRecords.clear()
        updateState {
            it.copy(
                libraryGeneration = it.libraryGeneration + 1,
                libraryReplaced = true,
                libraryFingerprint = null,
                notes = it.notes.filterValues { note -> note.indexed },
                missing = emptySet(),
                missingConfirmed = emptySet(),
                rebuilt = emptySet(),
            )
        }
    }

    /** See [ServerBackup.onNotebooksRebuilt]. */
    fun onNotebooksRebuilt(ids: Set<String>) = updateState { it.copy(rebuilt = it.rebuilt + ids) }

    /** See [ServerBackup.knows]. */
    fun knows(notebook: String): Boolean = loadState().notes.keys.any { it.startsWith("$notebook-") }

    /** Whether the copy has every one of [notebooks], complete and read back: deleted for good, they can still be brought back. */
    suspend fun holds(notebooks: Collection<String>): Boolean = withContext(io) {
        val state = loadState()
        if (notebooks.isEmpty() || !isOn(state) || !folder.allowed) return@withContext false
        val sound = state.notes.filterValues { it.indexed && !it.damaged }.keys
        notebooks.all { id -> sound.any { it.startsWith("$id-") } }
    }

    /** What [Upkeep] decides by; null while the copy is switched off. [library] is what it is like now ([AutoBackup.fingerprint]). */
    internal fun need(library: String?): UpkeepState.Copy? = loadState().takeIf(::isOn)?.let { UpkeepState.Copy(it, changed = library == null || library != it.libraryFingerprint) }

    /**
     * The archives in the folder that came back whole when they were read, by name, for whoever
     * needs the very same ones ([ServerBackup]): an archive is named after what is in it. Whoever
     * takes one compares it with its checksum.
     */
    internal suspend fun archives(): Map<String, ReadyArchive> = withContext(io) {
        val state = loadState()
        if (state.folder == null || !isOn(state) || !folder.allowed) return@withContext emptyMap()
        val there = look { reader.place(folder, state.folder, folder.list()).archives } ?: return@withContext emptyMap()
        state.notes.mapNotNull { (name, note) ->
            val file = there[name]?.takeIf { !note.damaged && note.sha256.isNotEmpty() && (it.size == null || it.size == note.size) } ?: return@mapNotNull null
            name to ReadyArchive(note.size, note.sha256, open = { folder.open(file) }, onDamaged = { distrust(name) })
        }.toMap()
    }

    /** The archive [name] is not what it was: the next run reads it and makes it again. */
    private fun distrust(name: String) = updateState { state ->
        state.notes[name]?.let { state.copy(notes = state.notes + (name to it.copy(verifiedAt = 0)), checksWaiting = true) } ?: state
    }

    /**
     * The app is on the screen again. A copy that has stopped is told once, not only shown in the
     * settings: at once when the tablet is full, otherwise when it has not worked for days.
     */
    suspend fun onAppForeground() = withContext(io) {
        val state = loadState()
        if (!isOn(state)) return@withContext
        if (state.problem == null && !state.toldCut && state.cutRuns >= CUT_RUNS && state.cutSince != null && (state.clock.time - state.cutSince) / DAY_MS >= TELL_AFTER_DAYS) {
            updateState { it.copy(toldCut = true) }
            app.integrity.report(IntegrityEvent.CopyStopped(noSpace = false))
        }
        if (state.problem == null || state.problem == state.toldProblem) return@withContext
        val days = state.problemSince?.let { (clock() - it) / DAY_MS } ?: 0
        if (state.problem != CopyProblem.SPACE && days < TELL_AFTER_DAYS) return@withContext
        updateState { it.copy(toldProblem = state.problem) }
        app.integrity.report(IntegrityEvent.CopyStopped(noSpace = state.problem == CopyProblem.SPACE))
    }

    // ----------------------------------------------------------------------- run

    /** Another run stops before anything is lost by it: the user came back, or the work was cancelled. */
    private class Stopped : Exception()

    /** A restore replaced the library, or it is between two states. */
    private class Replaced : Exception()

    /**
     * Brings the copy up to date: one bounded piece of work that any owner of background work can
     * start. [mayGoOn] is asked all the time; once it says no, the run ends within a moment, with
     * everything it finished in the index. [sparing] (on battery): of the archives that are due
     * for their weekly check only about [CHECK_BYTES] are read; [checksWaiting] tells whether
     * there are more. [guest]: the system started this for something else and may stop it for a
     * reason of that, a network that is gone. Such an end says nothing about the copy and does not
     * count as one that was cut short. Never throws.
     */
    suspend fun run(mayGoOn: () -> Boolean = { true }, sparing: Boolean = false, guest: Boolean = false): CopyOutcome {
        if (!busy.tryLock()) return CopyOutcome.Skipped
        var before: TabletCopyState? = null
        try {
            before = withContext(io) { loadState() }
            if (!isOn(before)) return CopyOutcome.Skipped
            if (!folder.allowed) return fail(CopyProblem.NOT_ALLOWED)
            _status.update { it.copy(running = true) }
            return app.upkeep.inTurn { runInTurn(mayGoOn, sparing) }
        } catch (e: CancellationException) {
            if (guest) before?.let { withContext(NonCancellable + io) { updateState { now -> now.copy(cutRuns = it.cutRuns, cutSince = it.cutSince, cutAt = it.cutAt, cutBytes = it.cutBytes) } } }
            throw e
        } catch (e: Stopped) {
            return CopyOutcome.Interrupted
        } catch (e: Replaced) {
            return CopyOutcome.Interrupted
        } catch (e: SharedFolderException) {
            if (e.reason == Reason.NAME_TAKEN) leaveFolder()
            return fail(copyProblemOf(e))
        } catch (e: Exception) {
            Log.w(TAG, "copy on this tablet failed: ${e.javaClass.simpleName}")
            return fail(CopyProblem.FAILED)
        } finally {
            check = {}
            withContext(NonCancellable + io) { workDir.deleteRecursively() }
            _status.update { it.copy(running = false) }
            busy.unlock()
        }
    }

    private suspend fun runInTurn(mayGoOn: () -> Boolean, sparing: Boolean): CopyOutcome {
        // The worker may be what started this process after it was killed during a restore.
        if (!manager.recoverInterruptedRestore()) return CopyOutcome.Interrupted
        // Nor may a library whose lost database could not be rebuilt yet be taken for the user's.
        if (!app.librarySafety.isComplete) return CopyOutcome.Interrupted
        val job = currentCoroutineContext().job
        val generation = loadState().libraryGeneration
        val going = {
            if (!job.isActive) throw CancellationException()
            if (!mayGoOn()) throw Stopped()
        }
        check = { if (app.upkeep.letThePenGoFirst(locked = holding, going) && holding && isReplaced(generation)) throw Replaced() }
        return withContext(io) { copyLibrary(if (sparing) checkBytes else Long.MAX_VALUE) }
    }

    private suspend fun fail(problem: CopyProblem): CopyOutcome = withContext(io) {
        updateState { it.uncut().copy(problem = problem, problemSince = it.problemSince ?: clock()) }
        CopyOutcome.Failed(problem)
    }

    private fun copyProblemOf(error: SharedFolderException) = when (error.reason) {
        Reason.UNAVAILABLE -> CopyProblem.UNAVAILABLE
        Reason.FULL -> CopyProblem.SPACE
        else -> CopyProblem.FAILED
    }

    /** Whether the last run left archives that are due for their weekly check. */
    internal fun checksWaiting(): Boolean = loadState().let { isOn(it) && it.checksWaiting }

    private suspend fun copyLibrary(mayCheck: Long): CopyOutcome = app.libraryRecords.use { copyWithRecords(mayCheck) }

    private suspend fun copyWithRecords(mayCheck: Long): CopyOutcome {
        updateState {
            val now = it.clock.at(clock())
            it.copy(clock = now, cutRuns = it.cutRuns + 1, cutSince = it.cutSince ?: now.time, cutAt = now.seen, cutBytes = 0)
        }
        val quick = runCatching { app.autoBackup.fingerprint() }.getOrNull()
        workDir.apply { deleteRecursively(); mkdirs() }
        val generation = loadState().libraryGeneration
        val scan = LibraryScan(app.libraryRecords, clock(), empty = File(workDir, "empty").apply { createNewFile() }, onRead = { onFileRead?.invoke(it.path) }, onBytes = { check() })
        val plan = withLibrary(generation, scan) { saved -> archives.localPlan(scan, saved) }
        // What was read is remembered whatever happens to the rest.
        app.libraryRecords.save()
        // Empty after "clear storage" or with a new database: nothing to copy, and nothing good is touched.
        if (plan.notebooks.isEmpty()) {
            updateState { it.uncut() }
            return CopyOutcome.Skipped
        }

        val run = Run(generation, plan, scan, place = ownPlace())
        // What changed comes first, checking what is there already afterwards.
        run.compare(onlyUnknown = true)
        var written = run.write()
        var index = run.index(written)
        run.leaveReadMe()
        if (!written.stopped && run.compare(mayCheck)) {
            written = run.write()
            index = run.index(written)
        }
        return run.finish(written, index, quick)
    }

    /** What the folder of this installation holds; a new folder when there is none, or it is out of reach. */
    private fun ownPlace(): CopyPlace {
        val state = loadState()
        val files = folder.list()
        state.folder?.let { name ->
            val place = reader.place(folder, name, files)
            val foreign = place.index != null && place.index.deviceId != state.deviceId
            // Written once and not to be seen any more: deleted by the user, or no longer this app's.
            val gone = state.indexWritten && place.index == null && place.archives.isEmpty()
            if (!foreign && !gone) {
                folder.clearUnfinished(name)
                return place
            }
        }
        val taken = files.mapTo(HashSet()) { it.dir.substringBefore('/') }
        val date = DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(clock()).atZone(ZoneId.systemDefault()))
        val name = generateSequence { "$date-${UUID.randomUUID().toString().take(6)}" }.first { it !in taken }
        updateState { it.fresh().copy(folder = name) }
        return CopyPlace(name, null, emptyList())
    }

    /** The folder holds files this app cannot see: the next run begins a new one and leaves this as it is. */
    private suspend fun leaveFolder() = withContext(io) { updateState { it.fresh() } }

    /** The last run came to its end, however it was. */
    private fun TabletCopyState.uncut() = copy(cutRuns = 0, cutSince = null, cutAt = null, cutBytes = 0)

    /** This state without anything about a folder. */
    private fun TabletCopyState.fresh() = copy(
        folder = null, indexWritten = false, notes = emptyMap(), libraryFingerprint = null, libraryReplaced = false,
        verified = false, copied = 0, bytes = 0, missing = emptySet(), missingConfirmed = emptySet(),
    )

    /** This installation's versions after writing. [full]: something had no room; [stopped]: the run was asked to stop. */
    private class Written(
        val notebooks: Map<String, RemoteDocument>,
        val library: RemoteArchive?,
        val waiting: Set<String>,
        val gone: Set<String>,
        val full: Boolean,
        val stopped: Boolean,
    )

    /** One run over the folder [place]. */
    private inner class Run(val generation: Int, val plan: LibraryArchives.Plan, val scan: LibraryScan, val place: CopyPlace) {
        val now: Long = loadState().clock.time
        val dir = place.dir

        /** What is there now, by archive name; changes as the run goes on. */
        val there = place.archives.toMutableMap()

        /** The index this run goes on from: the one in the folder with whatever else was found there. */
        var before: RemoteIndex = loadState().let { state ->
            // Written by this app and not named yet: known already, and used if it is still wanted.
            reader.indexOf(folder, place, own = state.notes.filterValues { !it.indexed }.keys, now).copy(serverTime = now)
        }

        /** The index that is in the folder. */
        private var stored: RemoteIndex? = place.index

        /** Bytes of the archives this run made. */
        private var bytesWritten = 0L

        /** Those of them that took the place of an earlier version: the next stroke makes them again. */
        private var bytesReplaced = 0L

        private fun note(archive: String, note: ArchiveNote?) = updateState {
            if (it.libraryGeneration != generation) return@updateState it
            it.copy(notes = if (note == null) it.notes - archive else it.notes + (archive to note))
        }

        // ------------------------------------------------------------- checking

        /**
         * Reads archives completely that were not compared with their checksum for a week, the
         * oldest first, until about [bytes] are read; with [onlyUnknown] just those this app
         * knows nothing about. Returns whether one was found damaged: [write] makes it again. The
         * same goes for one the storage lists but does not give back, asked twice ([unreadable]).
         */
        fun compare(bytes: Long = Long.MAX_VALUE, onlyUnknown: Boolean = false): Boolean {
            val notes = loadState().notes
            val due = before.archives.filter { it in there }
                .filter { archive -> notes[archive].let { if (onlyUnknown || it == null) it == null else now - it.verifiedAt !in 0 until VERIFY_MS } }
                .sortedBy { notes[it]?.verifiedAt ?: 0 }
            var left = bytes
            var done = 0
            var damaged = false
            try {
                for (archive in due) {
                    if (left <= 0) break
                    val file = there.getValue(archive)
                    val expected = notes[archive]?.sha256 ?: before.checksums[archive]
                    val found = try {
                        sum(file)
                    } catch (e: IOException) {
                        if (expected != null && unreadable(file)) {
                            Log.w(TAG, "an archive cannot be read any more")
                            note(archive, ArchiveNote(notes[archive]?.size ?: 0, expected, now, damaged = true, indexed = notes[archive]?.indexed ?: true))
                            damaged = true
                        }
                        continue
                    } finally {
                        done++
                    }
                    left -= found.size
                    val sound = if (expected != null) found.sha256 == expected else isWhole(file)
                    note(archive, ArchiveNote(found.size, expected ?: found.sha256, now, damaged = !sound, indexed = notes[archive]?.indexed ?: true))
                    if (!sound) damaged = true
                }
            } catch (e: Stopped) {
                // Whatever comes next stops at once, too, and what was found is noted.
            }
            if (!onlyUnknown) updateState { it.copy(checksWaiting = done < due.size) }
            return damaged
        }

        /**
         * True when [file] is in the folder and cannot be read once more, while the folder answers.
         * A storage that is not there says nothing about its files: the run ends with that.
         */
        private fun unreadable(file: SharedFile): Boolean {
            if (folder.list().none { it.key == file.key }) return true
            return try {
                sum(file)
                false
            } catch (e: IOException) {
                folder.list()
                true
            }
        }

        private inner class Sum(val size: Long, val sha256: String)

        private fun sum(file: SharedFile): Sum {
            var size = 0L
            val counted = object : java.io.OutputStream() {
                override fun write(b: Int) { size++ }
                override fun write(b: ByteArray, off: Int, len: Int) { size += len }
            }
            val sha256 = folder.open(file).use { copyAndHash(it, counted, check) }
            return Sum(size, sha256)
        }

        /** For an archive whose checksum nobody knows (the bookkeeping was lost): whether it is complete. */
        private fun isWhole(file: SharedFile): Boolean {
            val copy = File(workDir, "check$ZIP")
            return try {
                folder.open(file).use { input -> copy.outputStream().use { copyAndHash(input, it, check) } }
                restorer.manifestOf(copy) != null
            } catch (e: SyncProblem) {
                false
            } finally {
                copy.delete()
            }
        }

        // -------------------------------------------------------------- writing

        /** Writes what the folder does not hold as it is now, one archive at a time. Can be repeated. */
        suspend fun write(): Written {
            val notes = loadState().notes
            fun sizeOf(archive: String): Long? {
                val note = notes[archive]?.takeIf { !it.damaged } ?: return null
                val file = there[archive] ?: return null
                return note.size.takeIf { file.size == null || file.size == it }
            }

            val notebooks = HashMap<String, RemoteDocument>()
            val waiting = HashSet<String>()
            val gone = HashSet<String>()
            var full = false
            var stopped = false
            for (notebook in plan.notebooks) {
                val size = sizeOf(notebook.archive)
                if (size != null) notebooks[notebook.id] = notebook.copy(size = size) else waiting += notebook.id
            }
            // The notebooks used last come first: the ones that would be missed most.
            val changed = plan.notebooks.filter { it.id in waiting }.sortedByDescending { it.modifiedAt }
            var library: RemoteArchive? = sizeOf(plan.library.archive)?.let { plan.library.copy(size = it) }
            val file = File(workDir, "archive$ZIP")
            try {
                if (room() < 0) makeRoom(0)
                for (notebook in changed) {
                    check()
                    val earlier = before.documents.any { it.id == notebook.id && it.archive in there }
                    try {
                        // The archive is made in the app first: room for it twice.
                        val size = estimate(File(app.files.docsRoot, notebook.id))
                        if (!hasRoom(2 * size)) throw SharedFolderException(Reason.FULL)
                        writing(size)
                        val built = withLibrary(generation, scan) { archives.buildNotebook(notebook.id, file, scan) }
                        if (built == null) {
                            gone += notebook.id
                        } else {
                            put(CopyPlace.docsOf(dir), built.archive, file)
                            notebooks[notebook.id] = built.copy(size = file.length())
                            if (earlier) bytesReplaced += file.length()
                        }
                        waiting -= notebook.id
                        writing(0)
                    } catch (e: IOException) {
                        full = failed(e) || full
                    }
                }
                if (library == null) {
                    check()
                    try {
                        if (!hasRoom(2 * estimate(app.files.stickersDir))) throw SharedFolderException(Reason.FULL)
                        val built = withLibrary(generation, scan) { archives.buildLibrary(file, scan) }
                        put(dir, built.archive, file)
                        library = built.copy(size = file.length())
                    } catch (e: IOException) {
                        full = failed(e) || full
                    }
                }
            } catch (e: Stopped) {
                stopped = true
            } finally {
                file.delete()
            }
            return Written(notebooks, library, waiting, gone, full, stopped)
        }

        /**
         * Notes what it costs when the run is cut short while it writes an archive of [bytes]: that
         * one is written from the start again, and so may be those that took the place of an earlier
         * one. New ones are there for good. Little is not worth a note.
         */
        private fun writing(bytes: Long) {
            val lost = (bytes + bytesReplaced).let { if (it > SMALL_LOSS) it else 0 }
            if (loadState().cutBytes != lost) updateState { it.copy(cutBytes = lost) }
        }

        /** One archive could not be written: true when there is no room for it. Throws [error] when no other would fare better. */
        private fun failed(error: IOException): Boolean {
            val reason = SharedFolderException.of(error).reason
            if (reason == Reason.UNAVAILABLE || reason == Reason.NAME_TAKEN) throw error
            if (reason != Reason.FULL) Log.w(TAG, "an archive could not be copied: ${error.javaClass.simpleName}")
            return reason == Reason.FULL
        }

        /**
         * Brings the archive in [file] into the folder as [name] and reads it back.
         *
         * When the very archive is there but damaged, cut off or not to be read, it goes only after
         * the new one is in the folder and came back whole, under a name of its own: the storage
         * may have had a bad moment, and the old file be the good one. Whoever finds both after a
         * kill takes the second for another version of the notebook.
         */
        private fun put(into: String, name: String, file: File) {
            val expected = hashOf(file)
            if (!hasRoom(file.length())) throw SharedFolderException(Reason.FULL)
            val old = there[name] ?: return make(into, name, file, expected)
            val beside = ARCHIVE_NAME.matchEntire(name)!!.groupValues[1] + "-" + expected.take(24) + ZIP
            there[beside]?.let { if (sumOrNull(it) != expected) folder.delete(it) else return replace(into, name, file, expected, old, beside) }
            make(into, beside, file, expected)
            replace(into, name, file, expected, old, beside)
        }

        private fun replace(into: String, name: String, file: File, expected: String, old: SharedFile, beside: String) {
            folder.delete(old)
            there -= name
            make(into, name, file, expected)
            cleanUp(setOf(beside))
        }

        private fun sumOrNull(file: SharedFile): String? = try {
            sum(file).sha256
        } catch (e: IOException) {
            null
        }

        private fun make(into: String, name: String, file: File, expected: String) {
            val made = folder.create(into, name) { output -> file.inputStream().use { copyAndHash(it, output, check) } }
            val back = try {
                // Stopped in the middle of this, the next run finds a file nobody checked, and checks it.
                sum(made)
            } catch (e: IOException) {
                runCatching { folder.delete(made) }
                throw e
            }
            if (back.sha256 != expected) {
                runCatching { folder.delete(made) }
                throw SharedFolderException(Reason.FAILED)
            }
            there[name] = made
            note(name, ArchiveNote(back.size, expected, now))
            bytesWritten += back.size
        }

        private fun estimate(dir: File): Long = dir.walk().filter { it.isFile }.sumOf { it.length() } + SMALL_ARCHIVE

        private fun hasRoom(bytes: Long): Boolean = (bytes + INDEX_ROOM).let { room() >= it || makeRoom(it) }

        /**
         * Lets older versions go, the oldest first, until [bytes] fit: only versions a user went
         * on from ([RemoteDocument.previous]), only when the current one is there and was read
         * back, and none of a notebook with damaged pages. Returns whether there is room now.
         */
        private fun makeRoom(bytes: Long): Boolean {
            val notes = loadState().notes
            fun sound(archive: String) = archive in there && notes[archive]?.damaged == false
            val damagedHere = plan.notebooks.filter { it.damaged.isNotEmpty() }.mapTo(HashSet()) { it.id }
            val spare = before.documents
                .filter { doc -> doc.previous != null && doc.damaged.isEmpty() && doc.id !in damagedHere && sound(doc.archive) && doc.kept.none { it.archive == doc.previous } }
                .sortedBy { it.previousModifiedAt ?: 0 }
            var missing = bytes - room()
            val leave = HashSet<String>()
            for (doc in spare) {
                if (missing <= 0) break
                leave += doc.id
                missing -= doc.previousSize
            }
            if (leave.isEmpty()) return room() >= bytes
            val slim = before.copy(
                documents = before.documents.map { if (it.id in leave) it.copy(previous = null, previousSize = 0, previousModifiedAt = null) else it },
            )
            if (loadState().indexWritten) {
                putIndex(slim)
                cleanUp(before.archives - slim.archives)
                before = slim
            }
            return room() >= bytes
        }

        // ---------------------------------------------------------------- index

        private fun stamped(index: RemoteIndex): RemoteIndex {
            val state = loadState()
            val named = index.archives
            return index.copy(
                app = BackupManager.APP_ID,
                format = RemoteIndex.FORMAT,
                writeId = UUID.randomUUID().toString(),
                deviceId = state.deviceId,
                deviceName = Build.MODEL.orEmpty(),
                createdAt = clock(),
                serverTime = now,
                appVersion = BuildConfig.VERSION_NAME,
                dbVersion = app.db.openHelper.readableDatabase.version,
                checksums = (before.checksums + state.notes.mapValues { it.value.sha256 }).filterKeys { it in named },
            )
        }

        /** The folder as it is after [written], as an index; writes it when anything changed. */
        fun index(written: Written): RemoteIndex {
            val state = loadState()
            if (state.libraryGeneration != generation) throw Replaced()
            val entries = before.documents.associateBy { it.id }
            val here = plan.notebooks.map { it.id }.filter { it !in written.gone }
            // Of a notebook that is here, versions that vanished from the folder do not count.
            fun entry(id: String) = entries[id]?.let { ServerMerge.present(it) { version -> version.archive in there } }
            val local = here.mapNotNull { id ->
                val entry = entry(id)
                val mine = written.notebooks[id] ?: return@mapNotNull entry
                // Only this installation writes here, so its version always follows the one before.
                // After a restore the one before is of another library: it stays its 30 days.
                // So is one that was made out of a lost database: it may have said more.
                val replaced = if ((state.libraryReplaced || id in state.rebuilt) && entry != null && entry.archive != mine.archive) listOf(entry.current) else emptyList()
                ServerMerge.notebook(entry, mine, base = entry?.archive, ownIndex = true, now, unnamed = replaced)
            }
            val live = before.liveDocuments
            val elsewhere = ServerMerge.elsewhere(
                before.documents,
                here.toSet(),
                base = live.associate { it.id to it.archive },
                asked = state.missing,
                confirmed = if (state.libraryReplaced) live.mapTo(HashSet()) { it.id } else state.missingConfirmed,
                now = now,
                noted = app.files.notes.read().documents.keys,
            )
            val library = ServerMerge.library(
                before.library,
                written.library ?: before.library,
                base = before.library.archive.takeIf { (!state.libraryReplaced && state.rebuilt.isEmpty()) || written.library == null },
                now = now,
                asked = elsewhere.asked.isNotEmpty(),
                wasAsked = state.missing.isNotEmpty(),
            )
            val index = before.copy(
                library = library,
                folders = if (written.library == null) before.folders else plan.folders,
                tags = if (written.library == null) before.tags else plan.tags,
                documents = local + elsewhere.documents,
            )
            // An index without the library part or without a notebook restores less, not nothing.
            if (index.documents.isEmpty()) return before
            if (!state.indexWritten || !place.top.containsKey(INDEX) || !index.saysTheSameAs(stored)) putIndex(index)
            updateState {
                if (it.libraryGeneration != generation) return@updateState it
                it.copy(libraryReplaced = it.libraryReplaced && (written.waiting.isNotEmpty() || written.library == null), missing = elsewhere.asked, missingConfirmed = emptySet(), rebuilt = it.rebuilt - written.notebooks.keys.intersect(state.rebuilt))
            }
            cleanUp(place.index?.archives.orEmpty() + loadState().notes.keys - index.archives)
            before = index
            return index
        }

        private fun RemoteIndex.saysTheSameAs(other: RemoteIndex?): Boolean =
            other != null && library == other.library && folders == other.folders && tags == other.tags && documents == other.documents &&
                loadState().notes.let { notes -> archives.all { (notes[it]?.sha256 ?: before.checksums[it]) == other.checksums[it] } }

        /**
         * Exchanges the index without a moment in which there is no complete one: the new one is
         * written next to the old and read back before the old goes, and the second name goes
         * last. An index that cannot be read counts as none, and the other name as the index.
         */
        private fun putIndex(content: RemoteIndex) {
            val index = stamped(content)
            val text = json.encodeToString(index)
            val files = folder.list().filter { it.dir == dir }.associateBy { it.name }
            val current = files[INDEX]
            val waiting = files[INDEX_PART]
            fun write(name: String) {
                val made = folder.create(dir, name) { it.write(text.toByteArray()) }
                if (folder.open(made).use { it.readBytes() }.decodeToString() != text) {
                    runCatching { folder.delete(made) }
                    throw SharedFolderException(Reason.FAILED)
                }
            }
            val currentIsRead = current != null && reader.place(folder, dir, listOf(current)).index != null
            var second = waiting
            if (currentIsRead || waiting == null) {
                waiting?.let(folder::delete)
                write(INDEX_PART)
                second = folder.list().firstOrNull { it.dir == dir && it.name == INDEX_PART }
            }
            current?.let(folder::delete)
            write(INDEX)
            second?.let(folder::delete)
            stored = index
            updateState {
                if (it.libraryGeneration != generation) return@updateState it.copy(indexWritten = true)
                val named = index.archives
                it.copy(indexWritten = true, notes = it.notes.mapValues { (name, note) -> note.copy(indexed = name in named) })
            }
        }

        /** Deletes the archives [spare]: this app wrote them here, and no index names them any more. */
        private fun cleanUp(spare: Set<String>) {
            if (loadState().libraryGeneration != generation) return
            for (name in spare) {
                val file = there[name]
                try {
                    if (file != null) folder.delete(file)
                } catch (e: SharedFolderException) {
                    Log.w(TAG, "an old archive stays: ${e.reason}")
                    continue
                }
                there -= name
                note(name, null)
            }
        }

        fun leaveReadMe() {
            if (place.top.containsKey(READ_ME) || stored == null || room() < INDEX_ROOM) return
            runCatching { folder.create(dir, READ_ME) { it.write(TabletCopyReadMe.TEXT.toByteArray()) } }
        }

        // --------------------------------------------------------------- outcome

        fun finish(written: Written, index: RemoteIndex, quick: String?): CopyOutcome {
            val waiting = plan.notebooks.filter { it.id in written.waiting || it.id in plan.unsaved }
            val complete = waiting.isEmpty() && written.library != null
            val current = index.liveDocuments.map { it.archive } + index.library.archive
            updateState {
                val verified = current.all { name -> it.notes[name]?.let { note -> !note.damaged && now - note.verifiedAt < 2 * VERIFY_MS } == true }
                val problem = when {
                    written.full -> CopyProblem.SPACE
                    complete || written.stopped -> null
                    waiting.any { doc -> doc.id in written.waiting } -> CopyProblem.FAILED
                    else -> null
                }
                (if (written.stopped) it else it.uncut()).copy(
                    toldCut = it.toldCut && !complete,
                    lastSuccessAt = if (complete) clock() else it.lastSuccessAt,
                    problem = problem,
                    problemSince = if (complete) null else it.problemSince ?: problem?.let { _ -> clock() },
                    // A run that was only cut short says nothing about whether it works again.
                    toldProblem = it.toldProblem.takeIf { !complete },
                    lastBytes = bytesWritten,
                    wroteAt = if (bytesWritten > 0 && !written.stopped) clock() else it.wroteAt,
                    libraryFingerprint = if (complete) quick else null,
                    notebooks = plan.notebooks.size - written.gone.size,
                    copied = written.notebooks.size,
                    bytes = index.archives.sumOf { name -> it.notes[name]?.size ?: 0 },
                    verified = verified,
                    waiting = waiting.map { doc -> doc.title },
                    damaged = written.notebooks.values.filter { doc -> doc.damaged.isNotEmpty() }.map { doc -> doc.title },
                )
            }
            return when {
                written.stopped -> CopyOutcome.Interrupted
                written.full -> CopyOutcome.Failed(CopyProblem.SPACE)
                complete -> CopyOutcome.Done
                else -> CopyOutcome.Partial(waiting.size)
            }
        }

        /** See [TabletCopy.makeRoomNow]. */
        fun giveWay() {
            if (room() < 0) makeRoom(0)
        }
    }

    // ------------------------------------------------------------------- restore

    /** The copy of this installation; null while there is none. */
    internal suspend fun ownCopy(): FoundCopy? = withContext(io) {
        val dir = loadState().folder ?: return@withContext null
        look { reader.copyAt(folder, reader.place(folder, dir, folder.list())) }
    }

    /**
     * Copies of installations before this one that the app can see without asking. After "clear
     * storage" some Android versions still count them as its own; otherwise, and always after an
     * uninstall, only the folder picker leads to them ([copiesBelow]).
     */
    internal suspend fun earlierCopies(): List<FoundCopy> = withContext(io) {
        if (!folder.allowed) return@withContext emptyList()
        val own = loadState().folder
        look { reader.copiesIn(folder).filter { it.dir != own } }.orEmpty()
    }

    /**
     * The copies in the folder the user picked, without the very one that [ownCopy] shows; null
     * when it cannot be read. One of this installation that was moved or copied elsewhere counts.
     */
    internal suspend fun copiesBelow(picked: ReadableFolder): List<FoundCopy>? = withContext(io) {
        val own = ownCopy()?.index?.let { it.deviceId to it.writeId }
        look { reader.copiesIn(picked).filter { it.index.deviceId to it.index.writeId != own } }
    }

    private inline fun <T> look(block: () -> T): T? = try {
        block()
    } catch (e: IOException) {
        Log.w(TAG, "a copy cannot be looked at: ${e.javaClass.simpleName}")
        null
    }

    /**
     * Replaces the whole library with [copy], with the same checks and safety net as restoring a
     * backup file ([BackupManager.restoreFrom]). Cancelling before [onSwapping] leaves everything
     * as it was. Returns null on success; [onGaps] as in [ServerBackup.restoreAll]. The copy
     * itself is only read, and it stays.
     */
    internal suspend fun restoreAll(
        copy: FoundCopy,
        onProgress: (Float) -> Unit,
        onSwapping: () -> Unit = {},
        onGaps: (RestoreGaps) -> Unit = {},
        keepReplaced: Boolean = true,
    ): ServerProblem? =
        restoring { work ->
            val full = File(work, "full$ZIP")
            withContext(io) {
                // Put together, then unpacked, next to the library that is there.
                if (app.files.freeBytes() < 2 * copy.index.size) throw SyncProblem(ServerProblem.LOCAL_STORAGE)
                restorer.assembleAll(copy.source(), copy.backup, work, full, onGaps) { onProgress(it * 0.6f) }
            }
            onSwapping()
            val result = withContext(NonCancellable) {
                full.inputStream().use { manager.restoreFrom(it, full.length(), keepReplaced) { p -> onProgress(0.6f + p * 0.4f) } }
            }
            if (result is RestoreResult.Failed) throw SyncProblem(if (result.reason == RestoreFailure.IO) ServerProblem.LOCAL_STORAGE else ServerProblem.DAMAGED)
        }.exceptionOrNull()?.let { problemOf(it) }

    /** Brings one notebook back from [copy] as a new one next to the library that is there. Returns its id. */
    internal suspend fun restoreNotebook(copy: FoundCopy, version: RemoteVersion): Result<String> = restoring { work ->
        withContext(io) {
            val file = File(work, "doc$ZIP")
            copy.source().fetch(true, version, file)
            restorer.importCopy(file, work)
        }
    }

    /** The problem behind a failed [restoreNotebook]. */
    internal fun problemOf(error: Throwable): ServerProblem = (error as? SyncProblem)?.problem ?: ServerProblem.DAMAGED

    private suspend fun <T> restoring(block: suspend (work: File) -> T): Result<T> {
        busy.lock()
        val work = File(workDir, "restore-${UUID.randomUUID()}")
        try {
            withContext(io) { work.mkdirs() }
            return Result.success(block(work))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncProblem) {
            return Result.failure(e)
        } catch (e: IOException) {
            return Result.failure(SyncProblem(ServerProblem.LOCAL_STORAGE))
        } catch (e: Exception) {
            Log.w(TAG, "restore from a copy failed: ${e.javaClass.simpleName}")
            return Result.failure(SyncProblem(ServerProblem.DAMAGED))
        } finally {
            withContext(NonCancellable + io) { work.deleteRecursively() }
            busy.unlock()
        }
    }

    /**
     * The user wants the copy of an earlier installation gone. Only files of this app in the
     * folder of that copy go, and never the copy this installation writes. False when it is still
     * there.
     */
    internal suspend fun deleteEarlier(copy: FoundCopy): Boolean = withContext(io) {
        if (copy.folder !== folder || copy.dir.isEmpty() || copy.dir == loadState().folder) return@withContext false
        busy.withLock {
            look {
                val place = reader.place(folder, copy.dir, folder.list())
                val files = listOf(READ_ME, INDEX_PART, INDEX).mapNotNull { place.top[it] } + place.archives.values
                files.forEach(folder::delete)
            } != null
        }
    }

    /**
     * Runs [block] while no restore can replace the library, after saving the latest ink and making
     * files with the texts that are open for [scan]; it is told whether that worked for every page.
     */
    private suspend fun <T> withLibrary(generation: Int, scan: LibraryScan, block: suspend (saved: Boolean) -> T): T = app.restoreLock.withLock {
        if (isReplaced(generation)) throw Replaced()
        holding = true
        try {
            val saved = app.pageStore.flushAll()
            scan.openTexts = app.pageStore.openTexts(File(workDir, OPEN_TEXTS))
            block(saved)
        } finally {
            holding = false
        }
    }

    /** True when a restore exchanged the library since it was [generation], or is about to. */
    private fun isReplaced(generation: Int) = manager.restorePending || loadState().libraryGeneration != generation

    // -------------------------------------------------------------------- storage

    /** Bytes that may still be written before [reserveOf] the storage is touched; negative when it is. */
    private fun room(): Long = folder.space().let { it.free - reserveOf(it.total) }

    /**
     * A page could not be saved because the tablet is full: the older versions here are the last
     * to give way (`StorageOrder`), only as far as this copy keeps away from the last storage anyway.
     */
    suspend fun giveWay() = withContext(io) {
        if (isOn(loadState()) && runCatching { room() < 0 }.getOrDefault(false)) makeRoomNow()
    }

    /** The tablet runs low while the app is not copying: old versions go now, and the settings say what is the matter. */
    private suspend fun makeRoomNow() {
        if (!busy.tryLock()) return
        try {
            val state = loadState()
            if (state.folder == null || !state.indexWritten) {
                updateState { it.copy(problem = CopyProblem.SPACE) }
                return
            }
            val place = reader.place(folder, state.folder, folder.list())
            if (place.index == null || place.index.deviceId != state.deviceId) return
            val none = LibraryArchives.Plan(emptyList(), RemoteArchive(), emptyList(), emptyList(), emptySet(), emptyMap())
            Run(state.libraryGeneration, none, LibraryScan(app.libraryRecords, clock(), File("")), place).giveWay()
            if (room() < 0) updateState { it.copy(problem = CopyProblem.SPACE) }
        } catch (e: IOException) {
            Log.w(TAG, "no room could be made: ${e.javaClass.simpleName}")
        } finally {
            busy.unlock()
        }
    }

    // ---------------------------------------------------------------- persistence

    internal fun loadState(): TabletCopyState = synchronized(fileLock) {
        val stored = runCatching { json.decodeFromString<TabletCopyState>(stateFile.readText()) }.getOrNull() ?: TabletCopyState()
        if (stored.deviceId.isNotEmpty()) stored else stored.copy(deviceId = UUID.randomUUID().toString()).also(::saveState)
    }

    private fun saveState(state: TabletCopyState) = synchronized(fileLock) { DurableFiles.write(stateFile, json.encodeToString(state)) }

    private fun updateState(transform: (TabletCopyState) -> TabletCopyState) {
        synchronized(fileLock) {
            val state = loadState()
            val next = transform(state)
            if (next != state) saveState(next)
        }
        refreshStatus()
    }

    private fun refreshStatus() {
        val next = statusOf(loadState())
        _status.update { next.copy(running = it.running) }
    }

    private fun statusOf(state: TabletCopyState) = TabletCopyStatus(
        enabled = isOn(state),
        allowed = folder.allowed,
        lastSuccessAt = state.lastSuccessAt,
        problem = state.problem,
        notebooks = state.notebooks,
        copied = state.copied,
        bytes = state.bytes,
        verified = state.verified,
        missing = state.missing.size,
        waiting = state.waiting,
        damaged = state.damaged,
    )

    internal companion object {
        const val TAG = "TabletCopy"
        const val STATE_FILE = "tablet_copy.json"
        const val READ_ME = "Lies mich - Read me.txt"
        const val DAY_MS = 24L * 60 * 60 * 1000

        /** Every archive is compared with its checksum after this much [UsageClock] time. */
        const val VERIFY_MS = 7 * DAY_MS

        /** On battery about this much is read for the weekly check in one run. */
        const val CHECK_BYTES = 200L * 1024 * 1024

        /** How long after the app left the screen a copy starts. */
        const val DELAY_MINUTES = 3L

        /** On battery so many minutes pass between two copies, */
        const val PAUSE_MINUTES = 60L

        /**
         * and so many after one that wrote more than [LARGE_RUN]: a notebook with recordings is
         * written as a whole. On the charger that takes an hour's pause, too, for the storage's sake.
         */
        const val LONG_PAUSE_MINUTES = 240L
        const val LARGE_RUN = 100L * 1024 * 1024

        /** Runs in a row that were cut short before one waits for the charger. */
        const val CUT_RUNS = 2

        /** An archive below this size is soon written again. */
        private const val SMALL_LOSS = 8L * 1024 * 1024

        /** A copy that has not worked for so long, for whatever reason, is told in the library. */
        private const val TELL_AFTER_DAYS = 3

        /**
         * From when on a run is worth it, for an app that left the screen at [leftAt]; null when
         * there is nothing to do. At once when the last complete copy is a day old (or none, or the
         * clock went back), so there is one on every day the tablet is used. When one notebook has no
         * room, no copy is complete: then the pause counts from the last run that wrote the others.
         * A problem is looked at again even if nothing changed: there may be room by now.
         *
         * A run that was cut short in a large notebook writes it from the start the next time, so
         * the pause counts from there: otherwise every short look at something else would cost
         * hundreds of megabytes, and the copy would never get further. For somebody who is always
         * back before it is done there is time at night, on the charger.
         */
        fun dueAt(state: TabletCopyState, now: Long, leftAt: Long, changed: Boolean, charging: Boolean): Long? {
            fun today(at: Long?) = at?.takeIf { now - it in 0 until DAY_MS }
            val last = today(state.lastSuccessAt)
            if (last != null && !changed && state.problem == null) return leftAt.takeIf { charging && state.checksWaiting }
            if (charging && state.cutRuns >= CUT_RUNS) return leftAt
            fun pause(bytes: Long) = 60_000 * when {
                bytes > LARGE_RUN -> if (charging) PAUSE_MINUTES else LONG_PAUSE_MINUTES
                else -> if (charging) DELAY_MINUTES else PAUSE_MINUTES
            }
            val soon = leftAt + DELAY_MINUTES * 60_000
            cutAt(state, now)?.let { return maxOf(soon, it + pause(state.cutBytes)) }
            val wrote = listOfNotNull(last, today(state.wroteAt)).maxOrNull()?.let { it + pause(state.lastBytes) } ?: leftAt
            return maxOf(if (last == null) leftAt else soon, wrote)
        }

        /** When a large archive was written for nothing the last time, if that was within a day. */
        private fun cutAt(state: TabletCopyState, now: Long): Long? = state.cutAt?.takeIf { state.cutBytes > 0 && now - it in 0 until DAY_MS }

        /** True after a run that wrote so much that the next one had better wait, whoever wants it. */
        fun restsLonger(state: TabletCopyState, now: Long): Boolean = state.lastBytes > LARGE_RUN || cutAt(state, now) != null

        /** What an archive takes beside its files: tables, names. */
        private const val SMALL_ARCHIVE = 256L * 1024

        /** What the index and the text file may take. */
        private const val INDEX_ROOM = 4L * 1024 * 1024

        /** How much of a storage of [total] bytes the copy never touches: a tenth, 2 GB at most. */
        fun reserveOf(total: Long): Long = minOf(total / 10, 2L * 1024 * 1024 * 1024)
    }
}

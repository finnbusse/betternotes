package de.finnbusse.betternotes.app

import android.util.Log
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DatabaseSafety
import de.finnbusse.betternotes.core.data.db.LibraryReading
import de.finnbusse.betternotes.core.data.db.ReopeningHelper
import de.finnbusse.betternotes.core.data.safety.DatabaseCopies
import de.finnbusse.betternotes.core.data.safety.HalfwayLines
import de.finnbusse.betternotes.core.data.safety.LibraryDescriber
import de.finnbusse.betternotes.core.data.safety.LibraryDescription
import de.finnbusse.betternotes.core.data.safety.LibraryRebuild
import de.finnbusse.betternotes.core.data.safety.LostAndFound
import de.finnbusse.betternotes.core.data.safety.NotebookDescription
import de.finnbusse.betternotes.core.data.safety.SafetyFile
import de.finnbusse.betternotes.core.data.safety.StorageOrder
import de.finnbusse.betternotes.core.data.safety.StorageReserve
import de.finnbusse.betternotes.feature.audio.LeftoverRecordings
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import de.finnbusse.betternotes.feature.pdf.NativePdfToolkit
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.time.LocalDate

/**
 * Keeps the library from standing on the database alone (`docs/DATA-SAFETY.md`, "The library can be
 * rebuilt"). It puts the parts in `core/data/safety` in their order:
 *
 * 1. [beforeOpen], before anything opens the database: one that was found damaged is set aside, a
 *    new version of the app has it copied, and a full tablet makes a little room.
 * 2. [ensureComplete], before the library is shown: what the database misses is rebuilt. A normal
 *    start costs one listing of the `docs` folder and the few rows the library shows anyway.
 *    `BackupManager.settleRestore` calls both, and between them brings an interrupted restore to
 *    its end, so nobody can see or back up a library that is not whole.
 * 3. [afterStart], in the background: lost and found pages, then the descriptions follow the database.
 * 4. [describe], when the app leaves the screen: what is not described yet is.
 * 5. [upkeep], once a day of use: the database is checked and copied.
 *
 * Whatever fails here is tried again at the next occasion. It keeps the library closed only when
 * the database cannot be read at all, or was lost and could not be filled again: an empty library
 * would look as if everything were gone, and the app could not even show it.
 */
class LibrarySafety(
    private val app: AppContainer,
    /** False for a database that is not a file (tests): there is nothing to copy or to check. */
    private val hasFile: Boolean = true,
    private val appVersion: Int = BuildConfig.VERSION_CODE,
    private val today: () -> LocalDate = LocalDate::now,
) {
    @Serializable
    internal data class State(
        /** The version of the app that opened the database last. */
        val appVersion: Int = 0,
        /** The day the database was copied last. */
        val day: String = "",
        /** The day it was checked last; the same, unless no copy could be made. */
        val checked: String = "",
        /** A check found the database damaged: it is replaced at the next start. */
        val damaged: Boolean = false,
        /** The library's database was lost; the one in its place is not complete yet. */
        val rebuild: Boolean = false,
        /** What the user has not been told yet. */
        val notice: Notice? = null,
    )

    @Serializable
    internal data class Notice(val documents: Int = 0, val found: Int = 0, val wholeLibrary: Boolean = false, val pages: Int = 0)

    private val directory: File get() = DatabaseSafety.directory(app.context)
    private val stateFile: File get() = File(directory, STATE)

    val copies: DatabaseCopies by lazy { DatabaseCopies(app.context, app.files) }
    val describer: LibraryDescriber by lazy {
        LibraryDescriber(app.db, app.files, app.restoreLock, File(directory, DESCRIBED), floor = { copies.list().maxOfOrNull { it.info.described } ?: 0 })
    }

    private val reserve: StorageReserve by lazy { StorageReserve(File(directory, StorageReserve.FILE_NAME)) }

    private val stateLock = Any()
    private val upkeep = Mutex()

    /** [beforeOpen] has been here. */
    @Volatile
    private var prepared = false

    /** The database was compared with the files; until then it is not described or copied. */
    @Volatile
    private var complete = false

    /** The library is open to the user, see [open]. */
    @Volatile
    private var started = false

    /** The database was damaged beyond reading in this process; an empty one has taken its place. */
    @Volatile
    private var replaced = false

    internal fun state(): State = synchronized(stateLock) { SafetyFile.read(stateFile, State.serializer()) ?: State() }

    private fun update(change: (State) -> State) = synchronized(stateLock) {
        val before = state()
        val after = change(before)
        if (after == before) return@synchronized
        try {
            SafetyFile.write(stateFile, State.serializer(), after)
        } catch (e: IOException) {
            Log.w(TAG, "the state could not be saved: ${e.javaClass.simpleName}")
        }
    }

    // --------------------------------------------------------------------- start

    /** Once per process, before anybody opens the database. Best effort. */
    suspend fun beforeOpen() = withContext(Dispatchers.IO) {
        if (prepared) return@withContext
        prepared = true
        if (!hasFile) return@withContext
        makeRoom(MIN_FREE_BYTES)
        // An interrupted restore comes first; it knows which files and rows belong together.
        if (BackupManager.restorePending(app.context.filesDir)) return@withContext
        try {
            val live = app.context.getDatabasePath(AppDatabase.NAME)
            val state = state()
            if (state.damaged) replaceDamaged(live)
            if (!live.exists() || live.length() == 0L && File(live.path + "-wal").length() == 0L) {
                if (libraryIsThere()) update { it.copy(rebuild = true) }
            } else if (state.appVersion != appVersion) {
                copies.take(DatabaseCopies.Kind.UPDATE, describer::lastRevision)
            }
            if (state.appVersion != appVersion) update { it.copy(appVersion = appVersion) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "preparing the database failed: ${e.javaClass.simpleName}")
        }
    }

    /** Caches, earlier states, older versions: see [StorageOrder]. */
    internal val order: List<StorageOrder.Step> by lazy {
        listOf(
            StorageOrder.Step("pictures and exports") { app.files.clearCaches() },
            StorageOrder.Step("earlier states") { app.earlierStates.giveWayUntil(it) },
            StorageOrder.Step("older copies of the database") { copies.relieve(it) },
        )
    }

    /**
     * When less than [below] bytes are free, the parts give way in their one order ([StorageOrder]),
     * and at the very end the [StorageReserve]: SQLite cannot open a database on a full tablet, and
     * ink could not be saved. Never touches a note, nor the only copy of anything. The older
     * versions in the copy on the tablet come after that ([de.finnbusse.betternotes.feature.settings.backup.TabletCopy.giveWay]); they lie in the
     * shared storage, and to reach them takes a while. Blocking.
     */
    internal fun makeRoom(below: Long) {
        val last = StorageOrder.Step("the storage put aside") { reserve.giveWay() }
        StorageOrder(app.files::freeBytes, order + last).makeRoom(below)
    }

    /** The same while nothing is in danger yet: the storage put aside stays for the moment that is. */
    private fun makeRoomForCopies() {
        StorageOrder(app.files::freeBytes, order).makeRoom(copies.needs())
    }

    /**
     * A background check found the database damaged. It gives way only when it is still damaged and
     * everything it lists can be told from elsewhere; it is kept next to the copies.
     */
    private fun replaceDamaged(live: File) {
        if (!live.isFile || !isDamaged(live)) {
            update { it.copy(damaged = false) }
            return
        }
        val known = copies.documentsIn(live)
        val described = known.orEmpty().all { id ->
            SafetyFile.read(app.files.descriptionFile(id), NotebookDescription.serializer())?.id == id
        }
        if (!described) {
            Log.w(TAG, "the damaged database stays in use until all documents are described")
            return
        }
        update { it.copy(rebuild = true) }
        if (DatabaseSafety.setAside(app.context, live) != null) update { it.copy(damaged = false) }
    }

    /** SQLite finds something wrong with it, or the app does. */
    private fun isDamaged(live: File): Boolean = copies.isIntact(live) == false || LibraryReading.isBroken(app.context, live)

    /** Whether files tell of a library although there is no database. */
    private fun libraryIsThere(): Boolean =
        app.files.libraryDescriptionFile.isFile || app.files.documentDirs().orEmpty().isNotEmpty()

    /** The database cannot be read: from here on what it says is not the library any more. */
    fun beforeDatabaseIsReplaced() {
        replaced = true
        complete = false
        describer.trusted = false
    }

    /** An empty database has taken the place of the one that could not be read (on the thread that opened it). */
    fun onDatabaseReplaced() {
        update { it.copy(rebuild = true) }
        // While the library is open nobody else would look: it closes until it is whole again.
        if (started) closeAndRebuild()
    }

    private fun closeAndRebuild() {
        app.libraryState.value = LibraryState.RECOVERING
        app.scope.launch {
            app.pageStore.flushAll()
            BackupManager(app).recoverInterruptedRestore()
            describer.trusted = complete
            describer.flush()
        }
    }

    /**
     * The library is shown from here on: [ensureComplete] said yes. From now on an empty database
     * that takes the place of a damaged one is noticed by [onDatabaseReplaced], also in the first
     * seconds, when only the background has looked at the pages.
     */
    fun open() {
        started = true
        app.libraryState.value = LibraryState.READY
        // Damaged by the look of somebody else a moment ago, before the line above.
        if (replaced) closeAndRebuild()
    }

    /** A restore put another library in place: the copies of the database are of the one before. */
    fun onLibraryReplaced() {
        app.files.notes.library()
        update { it.copy(day = "", checked = "", damaged = false, rebuild = false, notice = null) }
    }

    /**
     * Adds to the database what it misses although its files are there, once per process and
     * whenever the database was replaced. The caller holds the restore lock, or nobody has seen the
     * library yet. Never throws: what cannot be rebuilt now is looked at again at the next start.
     *
     * Returns whether the library may be shown. Not when the database cannot be read, or was lost
     * and is still empty; everything is on the tablet then, and it can be tried again.
     */
    suspend fun ensureComplete(): Boolean {
        if (complete) return true
        var readable = tryToComplete()
        // Reading it was what found it damaged: an empty one has taken its place by now.
        if (!complete && replaced) readable = tryToComplete()
        if (!complete && replaced) app.integrity.report(IntegrityEvent.DatabaseReplaced)
        withContext(Dispatchers.IO) { report() }
        return complete || (readable && !replaced && !state().rebuild)
    }

    /** Returns false when the database cannot be read. */
    private suspend fun tryToComplete(): Boolean {
        var readable = false
        try {
            // What the library shows first. Damage that is found here can still be mended before anybody sees it.
            LibraryReading.read(app.db)
            readable = true
            complete()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "the library ${if (readable) "could not be rebuilt" else "cannot be read"}: ${e.javaClass.simpleName}", e)
            if (!readable && !replaced) replaceUnreadable()
        }
        return readable
    }

    /**
     * The database opens, but the app cannot read it, now or ever: it is kept beside its copies, and
     * an empty one takes its place, which is filled like after any other damage.
     */
    private suspend fun replaceUnreadable() = withContext(Dispatchers.IO) {
        val live = app.context.getDatabasePath(AppDatabase.NAME)
        val opener = app.db.openHelper as? ReopeningHelper
        if (!hasFile || opener == null || !LibraryReading.isBroken(app.context, live)) return@withContext
        update { it.copy(rebuild = true) }
        if (opener.replace { DatabaseSafety.setAside(app.context, live) != null }) beforeDatabaseIsReplaced()
    }

    private suspend fun complete() {
        val result = rebuild.run(state().rebuild || replaced)
        // Whoever can see a page from here on sees it with its ink.
        app.trash.settleReturned()
        if (!result.isEmpty) {
            notice { Notice(result.documents, result.found, result.wholeLibrary, it?.pages ?: 0) }
        } else if (replaced) {
            app.integrity.report(IntegrityEvent.DatabaseReplaced)
        }
        replaced = false
        complete = true
        update { it.copy(rebuild = false) }
        indexPdfText(result.withoutPdfText)
    }

    private val rebuild: LibraryRebuild by lazy {
        LibraryRebuild(app.db, app.files, copies.takeIf { hasFile }, ::foundTitle, announce = ::announceRebuilt, pdfPages = { file ->
            try {
                DefaultPdfImporter.pdfPages(file.name, NativePdfToolkit.inspect(file.path))
            } catch (e: IllegalStateException) {
                emptyList()
            } catch (e: LinkageError) {
                emptyList()
            }
        })
    }

    /** The copies elsewhere keep what they have of [documents] beside what comes now. */
    private fun announceRebuilt(documents: Set<String>) {
        app.serverBackup.onNotebooksRebuilt(documents)
        app.tabletCopy.onNotebooksRebuilt(documents)
    }

    private fun foundTitle(): String = app.context.getString(R.string.safety_found_title)

    private fun indexPdfText(documents: List<String>) {
        if (documents.isEmpty()) return
        app.scope.launch {
            val importer = DefaultPdfImporter(app)
            for (id in documents) runCatching { importer.completeImport(id, changes = false) }
        }
    }

    /**
     * What an earlier process left half done, once per process after the library is shown. One after
     * the other, because each looks at files the one before has put in their place: copies and
     * deletions of whole documents that never came to their end, ink that did not get into the page
     * files any more, lines that were between two pages, a deletion or a restore from the trash that
     * was cut short, and recordings that never got their row. Only after that a file without a row
     * is one that was lost ([afterStart]). What does not work now waits for the next start, and so
     * does everything while the database does not know all notebooks: a missing row means nothing then.
     */
    suspend fun settleLeftovers() {
        val steps = listOf(
            suspend { withContext(Dispatchers.IO) { app.files.clearUnfinished() } },
            suspend { app.pageStore.settleLogs() },
            suspend { HalfwayLines(app.files, app.pageStore, app.pages, app.trash).settle() },
            suspend { app.trash.settle() },
            suspend { LeftoverRecordings(app).settle() },
        )
        for (step in steps) {
            try {
                app.restoreLock.withLock { if (complete) step() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "what was left by an earlier start waits: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * The quiet part, after the library is shown: lost and found pages, and from then on the
     * descriptions follow the database. Returns when the first look is done.
     */
    suspend fun afterStart(settle: Long = SETTLE_MS) {
        app.scope.launch {
            // Ink that finds no room on the storage: what the app holds itself gave way at once
            // (AppContainer.pageStore), the older versions in the shared storage follow.
            app.integrity.events.collect { if (it is IntegrityEvent.SaveFailing && it.storageFull) app.tabletCopy.giveWay() }
        }
        delay(settle)
        // The database may have been found damaged since, and is just being filled again.
        app.awaitLibrary()
        lookForPages(thorough = state().day != today().toString())
        if (!complete) return
        describer.trusted = true
        app.scope.launch { describer.watch() }
        // Without any copy the first one does not wait until the app is left.
        if (hasFile && withContext(Dispatchers.IO) { copies.list().isEmpty() }) upkeep()
    }

    /** Lost and found pages, see [LostAndFound]. Before the library check, which counts what is left. */
    suspend fun lookForPages(thorough: Boolean = true) {
        try {
            val result = app.restoreLock.withLock {
                if (!complete) return
                LostAndFound(app.db, app.files, ::foundTitle, deleteFiles = app.library::deleteFiles, isOpen = app.pageStore::isOpen).run(thorough)
            }
            if (result.pages > 0) {
                notice { (it ?: Notice()).copy(pages = result.pages) }
                withContext(Dispatchers.IO) { report() }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "looking for lost pages failed: ${e.javaClass.simpleName}")
        }
    }

    // --------------------------------------------------------------- while it runs

    /** The app leaves the screen, and may be stopped any moment: everything it knows is written down. */
    suspend fun describe() {
        if (complete && started) describer.flush()
    }

    /**
     * Checks and copies the database when that was not done today; otherwise it costs nothing. One
     * bounded piece of work that starts nothing and waits for nobody: whoever owns the time for
     * heavy work calls it (`docs/DATA-SAFETY.md`, "When the copies are made"). Returns false when
     * something is left to do, because there is no storage or somebody is busy with the library.
     */
    suspend fun upkeep(): Boolean = app.upkeep.inTurn { checkAndCopy() }

    /** False while [upkeep] has something to do. */
    val isDoneForToday: Boolean get() = !hasFile || state().day == today().toString()

    private suspend fun checkAndCopy(): Boolean = upkeep.withLock {
        val day = today().toString()
        if (!hasFile) return@withLock false
        if (state().day == day) return@withLock true
        if (state().checked != day) withContext(Dispatchers.IO) { makeRoomForCopies() }
        // The descriptions are of now, so that the copy is not taken for the older of the two.
        describer.flush()
        // A tablet too full for a copy reads its database once a day all the same, not each time.
        if (state().checked != day) {
            val live = app.context.getDatabasePath(AppDatabase.NAME)
            val intact = withContext(Dispatchers.IO) { copies.isIntact(live) }
            if (intact == false || withContext(Dispatchers.IO) { LibraryReading.isBroken(app.context, live) }) {
                Log.w(TAG, "the database is damaged; it is replaced at the next start")
                update { it.copy(damaged = true, day = day, checked = day) }
                return@withLock true
            }
            if (intact == true) update { it.copy(checked = day) }
        }
        // One that is not filled yet is checked, but no copy of the library.
        if (!complete) return@withLock false
        // Copied before the day counts as done: a full or busy tablet tries again later.
        if (!app.restoreLock.withLock { copies.take(DatabaseCopies.Kind.DAILY, describer::lastRevision) }) return@withLock false
        update { it.copy(day = day) }
        withContext(Dispatchers.IO) { if (app.files.freeBytes() >= DatabaseCopies.RESERVE_BYTES) reserve.fill() }
        forgetOldNotes()
        true
    }

    /** False while notebooks may be missing in the database although their files are there: nothing may be concluded from that. */
    val isComplete: Boolean get() = complete

    /**
     * Notes of deletions that nobody needs any more: every copy of the database already knows about
     * them, no file is left, and the copies elsewhere have been told. Those tell by the note that a
     * notebook which is gone was not lost.
     */
    private suspend fun forgetOldNotes() = withContext(Dispatchers.IO) {
        val oldest = copies.oldestNote() ?: return@withContext
        val notes = app.files.notes.read()
        app.files.notes.forget(
            documents = notes.documents.filter { (id, number) -> number <= oldest && !app.files.peekDocDir(id).exists() && !app.serverBackup.knows(id) && !app.tabletCopy.knows(id) }.keys,
            pages = notes.pages.filter { (id, page) -> page.number <= oldest && app.files.pageFiles(page.document, id).isEmpty() }.keys,
        )
    }

    // ------------------------------------------------------------------- notice

    private fun notice(change: (Notice?) -> Notice) = update { it.copy(notice = change(it.notice)) }

    /** Tells the user, once: the notice is kept until it was shown, whatever happens to the process. */
    private fun report() {
        val notice = state().notice ?: return
        val events = buildList {
            if (notice.documents + notice.found > 0 || notice.wholeLibrary) add(IntegrityEvent.LibraryRebuilt(notice.wholeLibrary, notice.found > 0))
            if (notice.pages > 0) add(IntegrityEvent.PagesFound(notice.pages))
        }
        for (event in events) {
            app.integrity.report(event)
            app.scope.launch {
                app.integrity.pending.first { event !in it }
                update { state ->
                    val left = state.notice ?: return@update state
                    val rest = if (event is IntegrityEvent.PagesFound) left.copy(pages = 0) else Notice(pages = left.pages)
                    state.copy(notice = rest.takeIf { it != Notice() })
                }
            }
        }
    }

    companion object {
        private const val TAG = "LibrarySafety"
        internal const val STATE = "state.json"
        internal const val DESCRIBED = "described.json"

        /** The first seconds after the start belong to the user. */
        const val SETTLE_MS = 4_000L

        /** With less free storage than this SQLite may not be able to open the database. */
        const val MIN_FREE_BYTES = 8L * 1024 * 1024
    }
}

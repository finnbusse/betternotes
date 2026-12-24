package de.finnbusse.betternotes.feature.settings.backup

import android.os.SystemClock
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.LibraryCheck
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.DOCUMENT_FILES
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Reads the files of the library completely and remembers which are whole ([LibraryRecords]). One
 * read serves everybody: the library check, which tells the user, and the copies on this tablet and
 * on a server, which then read nothing but what changed since.
 *
 * - After the start of the app ([check]) only what nobody has read since it was written is read, or
 *   not since the tablet was switched on, or not for [FRESH_MS]: a power cut hits the last writes,
 *   what was read before it came out of the memory and not off the storage, and that may lose a page
 *   at any time later.
 * - On the charger, or after a week without one, it is the turn of everything else ([verifyAll]), one
 *   notebook after the other.
 *
 * The restore lock is held for one notebook at a time and is free while somebody writes; the pen
 * goes first (`Upkeep.letThePenGoFirst`).
 */
internal class LibraryVerifier(
    private val app: AppContainer,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Milliseconds since the tablet was switched on. */
    private val uptime: () -> Long = SystemClock::elapsedRealtime,
    private val libraryCheck: () -> LibraryCheck = { app.libraryCheck },
) {
    /** The user is back, or a restore exchanged the library. No `IOException`: it says nothing about any file. */
    private class Stopped : RuntimeException()

    /** This holds the restore lock at the moment ([withLibrary]). */
    @Volatile
    private var holding = false

    /** Called for every library file that is read (tests count them). */
    internal var onFileRead: ((String) -> Unit)? = null

    /** Compares the database with the files and tells the user what is wrong ([LibraryCheck]). False when it could not be done now. */
    suspend fun check(): Boolean = try {
        withLibrary(library = null) { libraryCheck().run() }
        true
    } catch (e: Stopped) {
        false
    }

    /**
     * Reads every file that nobody has read for [olderThan] milliseconds, then tells the user what
     * was found. True when it came to the end. Whatever [mayGoOn] stops stays done.
     */
    suspend fun verifyAll(olderThan: Long, mayGoOn: () -> Boolean): Boolean = withContext(io) {
        val job = currentCoroutineContext().job
        val library = app.files.notes.libraryName
        var unsaved = 0L
        val scan = scan(olderThan, onRead = { unsaved += it.length() }) {
            rest(library) {
                job.ensureActive()
                if (!mayGoOn()) throw Stopped()
            }
        }
        try {
            app.libraryRecords.use {
                val looks = app.db.safetyDao().getDocumentIds().map { id -> { scan.lookAtNotebook(app.files, id) } } + { scan.lookAtStickers(app.files) }
                for (look in looks) {
                    withLibrary(library) { look() }
                    // Not after each: the memory of a large library is large, too.
                    if (unsaved >= SAVE_AFTER_BYTES) {
                        app.libraryRecords.save()
                        unsaved = 0
                    }
                }
            }
            check()
        } catch (e: Stopped) {
            false
        }
    }

    /**
     * Those of [files] the library check has to look at closely: they are damaged, or could not be
     * read. What is due is read for that, unless it was not long ago. See [LibraryCheck].
     */
    fun suspects(files: List<LibraryCheck.PageFile>): Set<String> {
        val library = app.files.notes.libraryName
        return app.libraryRecords.use {
            val scan = scan(olderThan = minOf(FRESH_MS, uptime())) { rest(library) }
            files.filterNot { page ->
                val name = "$DOCUMENT_FILES/${page.docId}/pages/${page.file.name}"
                if (page.due) scan.isWhole(name, page.file) else !scan.isKnownDamaged(name, page.file)
            }.mapTo(HashSet()) { it.file.path }
        }
    }

    private fun scan(olderThan: Long, onRead: (File) -> Unit = {}, onBytes: () -> Unit) = LibraryScan(
        app.libraryRecords,
        clock(),
        empty = File(""),
        recheck = olderThan,
        onRead = {
            onFileRead?.invoke(it.path)
            onRead(it)
        },
        onBytes = onBytes,
    )

    /** Lets the pen go first. After a pause the library may be another one: then nothing that was seen means anything. */
    private fun rest(library: String, going: () -> Unit = {}) {
        val locked = holding
        if (!app.upkeep.letThePenGoFirst(locked, going)) return
        // Somebody else may have used the pause for a check of his own.
        if (locked) holding = true
        if (app.files.notes.libraryName != library) throw Stopped()
    }

    /** Runs [work] while no restore can replace the library, unless it is not whole, or not [library] any more (null: whichever it is). */
    private suspend fun <T> withLibrary(library: String?, work: suspend () -> T): T = app.restoreLock.withLock {
        // Nothing may be concluded from a database that does not know everything.
        if (!app.librarySafety.isComplete || (library != null && library != app.files.notes.libraryName)) throw Stopped()
        holding = true
        try {
            work()
        } finally {
            holding = false
        }
    }

    companion object {
        /** What was read within this time is not read again by the start of the app: once on a day of school, not each time. */
        const val FRESH_MS = 18L * 60 * 60 * 1000

        /** What at most has to be read again when the process is stopped in the middle of it. */
        private const val SAVE_AFTER_BYTES = 64L * 1024 * 1024
    }
}

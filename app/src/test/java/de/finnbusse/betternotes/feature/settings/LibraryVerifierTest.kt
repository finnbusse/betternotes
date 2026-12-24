package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.LibraryCheck
import de.finnbusse.betternotes.core.data.PageRef
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.FileRecord
import de.finnbusse.betternotes.feature.settings.backup.LibraryRecords
import de.finnbusse.betternotes.feature.settings.backup.LibraryVerifier
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile

/** One read of a file serves everybody, is remembered whatever happens, and finds what the flash has lost. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LibraryVerifierTest : ServerBackupTestBase() {
    private val hour = 60 * 60_000L
    private val day = 24 * hour
    private val read = ArrayList<String>()

    /** What the start of the app does before anything reads the library. */
    @Before
    fun openLibrary() {
        assertTrue(runBlocking { BackupManager(app).recoverInterruptedRestore() })
    }

    /** On since [uptime], [ahead] of the clock. */
    private fun verifier(uptime: Long = 30 * day, ahead: Long = 0) =
        LibraryVerifier(app, clock = { System.currentTimeMillis() + ahead }, uptime = { uptime }).apply { onFileRead = { read += File(it).name } }

    private fun LibraryVerifier.all(olderThan: Long = 8 * hour, mayGoOn: () -> Boolean = { true }): Boolean {
        read.clear()
        return runBlocking { verifyAll(olderThan, mayGoOn) }
    }

    /** What the library check has to look at closely when the app starts. */
    private fun LibraryVerifier.start(ids: List<String>): Set<String> {
        read.clear()
        val files = ids.map { LibraryCheck.PageFile(it, pageFile(it), due = true) }
        return suspects(files)
    }

    /** Failing flash: other bytes, the same size and time. */
    private fun damage(file: File) {
        val time = file.lastModified()
        RandomAccessFile(file, "rw").use {
            it.seek(it.length() / 2)
            val old = it.read()
            it.seek(it.length() / 2)
            it.write(old xor 0x55)
        }
        assertTrue(file.setLastModified(time))
    }

    private fun told() = runBlocking { app.integrity.pending.first() }.filterIsInstance<IntegrityEvent.LibraryCheck>()

    @Test
    fun everyFileIsReadOnceForEverybody() {
        val ids = (1..3).map { notebook("Heft $it", pages = 2) }
        assertTrue(verifier().all())
        assertEquals(6, read.size)
        assertTrue(verifier().all())
        assertEquals(emptyList<String>(), read)
        assertEquals("the start of the app", emptySet<String>(), verifier().start(ids))
        assertEquals(emptyList<String>(), read)
        val forServer = ArrayList<String>()
        backup.onFileRead = { forServer += File(it).name }
        assertEquals(SyncOutcome.Done, sync())
        assertEquals("only to pack them", 0, forServer.groupingBy { it }.eachCount().values.count { it > 1 })
        write(ids[0])
        assertTrue(verifier().all())
        assertEquals("what is new", setOf(pageFile(ids[0]).name), read.map { it.removeSuffix(".prev") }.toSet())
    }

    @Test
    fun stoppedAnywhereItGoesOnWhereItWas() {
        repeat(6) { notebook("Heft $it") }
        val seen = ArrayList<String>()
        var rounds = 0
        while (true) {
            // The user is back while the second file is read.
            val done = verifier().all { read.size < 2 }
            seen += read
            rounds++
            if (done) break
            assertTrue(rounds < 20)
        }
        assertEquals("each file once", 6, seen.toSet().size)
        assertTrue("and at most the one in work again: $seen", seen.size <= 6 + rounds)
    }

    @Test
    fun afterTheTabletWasSwitchedOnWhatWasReadBeforeDoesNotCount() {
        val ids = listOf(notebook("Mathe"), notebook("Deutsch"))
        assertTrue(verifier().all())
        assertEquals("it has been on all the time", emptySet<String>(), verifier(ahead = hour).start(ids))
        assertEquals(0, read.size)
        assertEquals(emptySet<String>(), verifier(uptime = 10 * 60_000, ahead = hour).start(ids))
        assertEquals("switched on ten minutes ago", 2, read.size)
    }

    /**
     * The flash may lose a page any time after it was read. Nobody else would find it without a charger
     * and without a copy or a backup: the start of the app does, on the next day.
     */
    @Test
    fun whatTheFlashHasLostSinceItWasReadIsFoundAtTheFirstStartOfTheNextDay() {
        val ids = listOf(notebook("Mathe"), notebook("Deutsch"))
        assertEquals(emptySet<String>(), verifier().start(ids))
        assertEquals("nobody has read them yet", 2, read.size)
        assertEquals(emptySet<String>(), verifier(ahead = 9 * hour).start(ids))
        assertEquals("all through a day of school they are read once", 0, read.size)
        damage(pageFile(ids[0]))
        assertEquals(setOf(pageFile(ids[0]).path), verifier(ahead = 23 * hour).start(ids))
        assertEquals("each evening it is told anew", setOf(pageFile(ids[0]).path), verifier(ahead = 24 * hour).start(ids))
    }

    @Test
    fun whatTheFlashHasLostIsFoundAndToldOnce() {
        val ids = listOf(notebook("Mathe"), notebook("Deutsch"))
        assertTrue(app.libraryVerifier.all())
        assertEquals(emptyList<IntegrityEvent>(), told())
        damage(pageFile(ids[0]))
        assertTrue(verifier(ahead = 9 * hour).all())
        val report = app.libraryCheck.report.value!!
        assertEquals(listOf(PageRef(ids[0], page(ids[0]))), report.damagedPages + report.restorablePages)
        val before = told()
        assertTrue(verifier(ahead = 18 * hour).all())
        assertEquals("not every night", before, told())
        // And the start of the app after that knows it without reading the file again: the check that
        // has just told it goes by the clock of the app, for which it is seventeen hours earlier.
        assertEquals(setOf(pageFile(ids[0]).path), verifier(ahead = 17 * hour).start(ids))
        assertEquals(emptyList<String>(), read)
    }

    @Test
    fun aLibraryThatIsReplacedMeanwhileIsNotJudged() {
        repeat(4) { notebook("Heft $it") }
        val archive = exportFile()
        var restore: Deferred<RestoreResult>? = null
        val done = runBlocking {
            verifier().verifyAll(8 * hour) {
                // The user restores a backup: it gets the library after this notebook.
                if (restore == null) restore = async(Dispatchers.Default) { BackupManager(app).restoreFrom(ByteArrayInputStream(archive), archive.size.toLong()) }.also { Thread.sleep(200) }
                true
            }
        }
        assertFalse(done)
        assertTrue(runBlocking { restore!!.await() } is RestoreResult.Success)
        assertNull("nothing is told about it", app.libraryCheck.report.value)
        assertTrue("one notebook, not all", read.size < 4)
        assertTrue(verifier().all())
        assertEquals("the library that is there now", 4, read.size)
    }

    @Test
    fun theTwoMemoriesOfEarlierVersionsBecomeOne() {
        val dir = File(context.cacheDir, "records").apply { deleteRecursively(); mkdirs() }
        val earlier = LibraryRecords.EARLIER.map { File(dir, it) }
        fun record(checkedAt: Long, hash: String) = FileRecord(size = 1, modified = 1, hash = hash, checkedAt = checkedAt)
        earlier[0].writeText(json.encodeToString(mapOf("a" to record(5, "old"), "b" to record(7, "tablet"))))
        earlier[1].writeText(json.encodeToString(mapOf("a" to record(9, "new"), "c" to record(1, "server"))))
        val records = LibraryRecords(File(dir, LibraryRecords.FILE), earlier)
        records.use {
            assertEquals(listOf("new", "tablet", "server"), listOf("a", "b", "c").map { records[it]?.hash })
            records.retain(setOf("a", "b"))
        }
        assertEquals(listOf(LibraryRecords.FILE), dir.list()!!.toList())
        LibraryRecords(File(dir, LibraryRecords.FILE), earlier).let { again ->
            again.use {
                assertEquals("new", again["a"]?.hash)
                assertNull(again["c"])
            }
        }
        // Nobody can read it any more: everything is read again, nothing else happens.
        File(dir, LibraryRecords.FILE).writeText("{")
        LibraryRecords(File(dir, LibraryRecords.FILE), earlier).let { again -> again.use { assertFalse("a" in again) } }
        assertArrayEquals(arrayOf(LibraryRecords.FILE), dir.list())
    }
}

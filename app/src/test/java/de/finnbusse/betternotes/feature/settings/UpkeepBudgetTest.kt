package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.Network
import de.finnbusse.betternotes.app.UpkeepRig
import de.finnbusse.betternotes.core.data.LibraryCheck
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.CopyProblem
import de.finnbusse.betternotes.feature.settings.backup.LibraryVerifier
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

/** What the upkeep of a library costs, counted. The numbers in the messages are what it cost up to version 1.2.1. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class UpkeepBudgetTest : TabletCopyTestBase() {
    private val minute = 60_000L

    /**
     * Six hours of school: the cover is closed every nine minutes, and something was written each
     * time. The server gets it each time, as it always has: a tablet that is carried out of the
     * network has nothing on it that is nowhere else. Between two of them there are five minutes.
     */
    @Test
    fun whoeverLooksAtSomethingElseForAMomentCostsNoBackup() {
        val rig = rig()
        val id = notebook("Mathe")
        notebook("Deutsch")
        rig.leave()
        assertEquals(1, puts("$root/index.json"))
        server.log.clear()
        repeat(40) {
            rig.open()
            rig.pass(minute)
            write(id)
            rig.leave()
        }
        assertEquals("one in five minutes, not 40", 8, puts("$root/index.json"))
        assertEquals("one notebook each time, not 40", 8, puts("$root/docs"))
        rig.pass(10 * minute)
        server.log.clear()
        val written = storage.log.count { it.startsWith("begin") && "docs/$id-" in it }
        repeat(40) {
            rig.open()
            rig.pass(9 * minute)
            write(id)
            rig.leave()
        }
        assertEquals(40, puts("$root/docs"))
        val copies = storage.log.count { it.startsWith("begin") && "docs/$id-" in it } - written
        assertTrue("$copies copies on the tablet: they keep their own rhythm", copies in 6..8)
    }

    /** One line in a notebook with recordings sends all of it again. */
    @Test
    fun aHeavyNotebookIsNotSentWithEveryLine() {
        val rig = rig()
        val id = notebook("Vorlesung").also { heavy(it, 40_000_000) }
        rig.leave()
        server.log.clear()
        repeat(12) {
            rig.open()
            rig.pass(5 * minute)
            write(id)
            rig.leave()
        }
        assertEquals("in an hour, not 12", 3, puts("$root/docs"))
    }

    private fun rig() = UpkeepRig(app, copy = { copy }, server = { backup }, now = { System.currentTimeMillis() + clockOffset }, move = { clockOffset += it })

    /** Something that does not get smaller in an archive: a scanned book, a recording. */
    private fun heavy(id: String, bytes: Int) = File(app.files.assetsDir(id).apply { mkdirs() }, "worksheet.pdf").writeBytes(Random(3).nextBytes(bytes))

    /** Six hours of school in which the tablet is covered every twelve minutes: how often the notebook in use was copied, on the tablet and to the server. */
    private fun UpkeepRig.school(id: String): Pair<Int, Int> {
        val copies = storage.log.size
        val requests = server.log.size
        repeat(30) {
            open()
            pass(8 * minute)
            write(id)
            leave()
            pass(4 * minute)
        }
        return storage.log.drop(copies).count { it.startsWith("begin") && "docs/$id-" in it } to server.log.drop(requests).count { it.startsWith("PUT") && "docs/$id-" in it }
    }

    /** One hour's pause after a refusal: nobody but the user can change it. */
    private fun assertPaused(what: String, refuse: () -> Unit) {
        val rig = rig()
        val id = notebook("Mathe").also { heavy(it, 500_000) }
        notebook("Deutsch")
        rig.leave()
        rig.pass(2 * 60 * minute)
        refuse()
        server.log.clear()
        val (copies, uploads) = rig.school(id)
        val asked = server.log.size
        assertTrue("$what: the notebook was copied on the tablet $copies times, not 30", copies <= 6)
        assertTrue("$what: it was sent $uploads times, not 30", uploads <= 7)
        assertTrue("$what: the server was asked $asked times in six hours", asked <= 7 * 12)
    }

    @Test
    fun aServerThatIsFullIsAskedOnceAnHour() = assertPaused("no room") { server.quota = server.files.values.sumOf { it.size.toLong() } + 100_000 }

    @Test
    fun aServerWithAnotherPasswordIsAskedOnceAnHour() = assertPaused("wrong password") { server.password = "another one" }

    @Test
    fun aServerThatForbidsWritingIsAskedOnceAnHour() = assertPaused("forbidden") { server.forbidWrites = true }

    /** It is asked again each time the app is left, but the copy on the tablet does not come sooner for it. */
    @Test
    fun aServerThatDoesNotAnswerMakesNoMoreCopies() = assertPaused("no answer") { server.failAfter = server.requests }

    /** One large notebook has no room in the copy on the tablet; the one somebody writes in has, and is there. */
    @Test
    fun aTabletWithoutRoomForOneNotebookDoesNotCopyTheOthersEachTime() {
        val rig = rig().apply { network = Network.NONE }
        val id = notebook("Mathe").also { heavy(it, 500_000) }
        rig.leave()
        notebook("Film").also { heavy(it, 40_000_000) }
        storage.total = 400_000_000
        storage.used = storage.total * 9 / 10 - storage.size - 30_000_000
        rig.pass(24 * 60 * minute)
        val (copies, _) = rig.school(id)
        assertEquals(CopyProblem.SPACE, copy.status.value.problem)
        assertTrue("copied $copies times in six hours, not 30", copies <= 7)
        assertTrue("and what was written an hour ago is there", copies >= 6)
    }

    @Test
    fun theServerReadsNothingAfterTheCopy() {
        val ids = (1..3).map { notebook("Heft $it", pages = 4) }
        assertEquals(CopyOutcome.Done, run())
        val read = ArrayList<String>()
        backup.onFileRead = { read += it.substringAfter("/docs/") }
        assertEquals(SyncOutcome.Done, sync())
        assertEquals("not 24", emptyList<String>(), read)
        write(ids[0], 1)
        assertEquals(CopyOutcome.Done, run())
        assertEquals(SyncOutcome.Done, sync())
        assertEquals("not 5", emptyList<String>(), read)
        assertEquals(copied(ids[0]).fingerprint, entry(ids[0]).fingerprint)
    }

    @Test
    fun startingTheAppReadsEveryPageOnceAndNotTenTimes() {
        repeat(3) { notebook("Heft $it", pages = 4) }
        var full = 0
        val verifier = LibraryVerifier(app, uptime = { 60 * 24 * 60 * minute }).apply { onFileRead = { full++ } }
        repeat(10) {
            val check = LibraryCheck(
                app.db, app.files, app.integrity,
                checkFile = { path, whole -> if (whole) full++; NativeEngine.pageFileCheck(path, whole) },
                suspects = verifier::suspects,
            )
            assertEquals(12, runBlocking { check.run() }.verifiedPageFiles)
        }
        assertEquals("not 120", 12, full)
    }
}

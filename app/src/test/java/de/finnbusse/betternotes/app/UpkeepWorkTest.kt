package de.finnbusse.betternotes.app

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.safety.SafetyFile
import de.finnbusse.betternotes.feature.settings.TabletCopyTestBase
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipInputStream

/** Days of a tablet, with everything the app does by itself: when it is done, and that nothing keeps it from its end. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class UpkeepWorkTest : TabletCopyTestBase() {
    private val minute = 60_000L
    private val hour = 60 * minute

    /** The process, and what the system remembers of an earlier one. */
    private fun rig(before: UpkeepRig? = null) =
        UpkeepRig(app, copy = { copy }, server = { backup }, now = { System.currentTimeMillis() + clockOffset }, move = { clockOffset += it }, before = before)

    private val fingerprint get() = app.autoBackup.fingerprint()
    private fun isCopied() = !copy.need(fingerprint)!!.changed
    private fun isOnTheServer() = !backup.need(fingerprint)!!.changed
    private val checkedAt: Long? get() = SafetyFile.read(File(context.noBackupFilesDir, "upkeep.json"), Upkeep.Memory.serializer())?.checkedAt

    /** Every page is in the copy on the tablet and in the one on the server, byte for byte. */
    private fun assertSafe(ids: List<String>, message: String = "") {
        assertTrue("$message: the copy on the tablet", isCopied())
        assertTrue("$message: the copy on the server", isOnTheServer())
        assertWhole(found().single())
        for (id in ids) {
            assertArrayEquals(message, pageFile(id).readBytes(), inArchive(entry(id).archive, pageEntry(id)))
            assertEquals("$message: the same archive", copied(id).archive, entry(id).archive)
        }
    }

    @Test
    fun aTabletThatNeverSeesAChargerHasItsCopyOnEveryDayItIsUsed() {
        val rig = rig().apply { network = Network.NONE }
        val id = notebook("Mathe")
        repeat(5) { day ->
            rig.open()
            write(id)
            rig.leave()
            rig.pass(5 * minute)
            assertTrue("day $day: the first time the app is left", isCopied())
            assertArrayEquals(pageFile(id).readBytes(), storedPage(id))
            repeat(4) {
                rig.open()
                rig.pass(40 * minute)
                write(id)
                rig.leave()
            }
            rig.pass(3 * hour)
            assertTrue("day $day: what was written last", isCopied())
            assertArrayEquals(pageFile(id).readBytes(), storedPage(id))
            rig.pass(24 * hour - 5 * minute - 4 * 40 * minute - 3 * hour)
        }
        assertFalse(UpkeepWork.CHARGING in rig.started)
        assertTrue("five days, ${rig.started.size} times something was started", rig.started.size <= 5 * 6)
    }

    private fun storedPage(id: String): ByteArray {
        val bytes = storage.entries.values.single { it.name == copied(id).archive }.bytes
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: error("no page in the archive")
                if (entry.name == pageEntry(id)) return zip.readBytes()
            }
        }
    }

    @Test
    fun anEveningOnTheChargerDoesEverythingOnceAndThenRests() {
        val rig = rig().apply { network = Network.NONE }
        val ids = (1..3).map { notebook("Heft $it", pages = 2) }
        val order = ArrayList<String>()
        storage.onBegin = { order += "copy" }
        server.onRequest = { if (it.startsWith("PUT")) order += "server" }
        rig.verifier.onFileRead = { order += "check" }
        backup.onFileRead = { order += "read for the server" }
        rig.leave()
        assertEquals(setOf("copy"), order.toSet())
        assertFalse(isOnTheServer())
        // Nothing of it is new, but a day has passed.
        rig.open()
        rig.pass(26 * hour)
        ids.forEach { write(it) }
        order.clear()
        rig.leave()
        assertEquals("the copy has read them", setOf("copy"), order.toSet())
        rig.network = Network.UNMETERED
        rig.plugIn()
        assertSafe(ids)
        assertNotNull(checkedAt)
        assertEquals("the server got the archives that were there", emptyList<String>(), order.filter { it == "read for the server" })
        assertEquals("nothing was read twice, one after the other", listOf("copy", "server"), order.fold(ArrayList<String>()) { runs, next -> runs.apply { if (lastOrNull() != next) add(next) } })

        order.clear()
        val started = rig.started.size
        rig.pass(12 * hour)
        assertEquals("the rest of the night", emptyList<String>(), order)
        assertTrue("${rig.started.size - started} times something was started", rig.started.size - started <= 1)
        assertTrue(rig.waiting.toString(), rig.waiting.keys.all { it == UpkeepWork.CHARGING || it == UpkeepWork.DUE })
    }

    @Test
    fun theChargerEndsTheWaitForTheServer() {
        val rig = rig()
        val id = notebook("Mathe")
        rig.leave()
        assertSafe(listOf(id))
        rig.open()
        rig.pass(2 * minute)
        write(id)
        rig.leave()
        assertFalse("not every two minutes", isOnTheServer())
        rig.plugIn()
        assertTrue(isOnTheServer())
        rig.open()
        write(id)
        rig.leave()
        assertTrue("nor the next time", isOnTheServer())
    }

    @Test
    fun aDayWithoutANetworkIsMadeUpForInOneGo() {
        val rig = rig().apply { network = Network.NONE }
        val id = notebook("Mathe")
        repeat(10) {
            rig.open()
            write(id)
            rig.pass(30 * minute)
            rig.leave()
        }
        assertEquals("the system waits for it, nobody asks", emptyList<UpkeepWork>(), rig.started.filter { it == UpkeepWork.SERVER })
        rig.network = Network.UNMETERED
        rig.settle()
        assertSafe(listOf(id))
        assertEquals(1, rig.started.count { it == UpkeepWork.SERVER })
        assertEquals(1, puts("$root/docs"))
    }

    @Test
    fun backUpNowWaitsForNothing() {
        val rig = rig()
        val id = notebook("Mathe")
        rig.leave()
        rig.open()
        write(id)
        rig.low = true
        rig.network = Network.METERED
        rig.leave()
        rig.open()
        rig.pass(minute)
        assertFalse(isOnTheServer())
        rig.started.clear()
        val copies = storage.log.size
        rig.upkeep.backUpNow()
        rig.settle()
        assertEquals(listOf(UpkeepWork.SERVER), rig.started)
        assertTrue(isOnTheServer())
        assertEquals("the battery is low: nothing else", copies, storage.log.size)
        assertArrayEquals(pageFile(id).readBytes(), inArchive(entry(id).archive, pageEntry(id)))
    }

    /** What the user asked for is not lost when the app is left before there is a network. */
    @Test
    fun backUpNowStaysQueuedWhateverComesAfterIt() {
        val rig = rig().apply { network = Network.NONE }
        notebook("Mathe")
        rig.upkeep.backUpNow()
        rig.leave()
        assertTrue(rig.waiting.getValue(UpkeepWork.SERVER).asked)
        rig.low = true
        rig.network = Network.METERED
        rig.settle()
        assertTrue(isOnTheServer())
    }

    @Test
    fun aServerThatIsDownIsAskedAgainWithoutAnHourBetween() {
        val rig = rig()
        val id = notebook("Mathe")
        server.failAfter = 0
        rig.leave()
        assertFalse(isOnTheServer())
        assertTrue("the tablet does not wait for the server", isCopied())
        rig.pass(5 * minute)
        val asked = server.requests
        assertTrue(rig.started.count { it == UpkeepWork.SERVER } in 2..4)
        server.failAfter = null
        rig.pass(10 * minute)
        assertTrue(server.requests > asked)
        assertSafe(listOf(id))
    }

    @Test
    fun theUserStopsWhatRunsAndItGoesOnWhenHeLeaves() {
        val rig = rig().apply { network = Network.NONE }
        val ids = (1..4).map { notebook("Heft $it") }
        var written = 0
        storage.onBegin = { if (++written == 2) rig.open() }
        rig.leave()
        assertFalse(isCopied())
        val before = written
        assertTrue("$before files: no more than what was begun and the index of it", before <= 5)
        rig.settle()
        assertEquals("nothing while he is there", before, written)
        storage.onBegin = { written++ }
        rig.pass(5 * minute)
        rig.leave()
        rig.pass(hour)
        assertTrue(isCopied())
        assertWhole(found().single())
        assertEquals("every notebook once", 4, storage.entries.values.count { entry -> ids.any { entry.name.startsWith("$it-") } })
    }

    @Test
    fun whoeverLeavesAgainAndAgainQueuesItOnce() {
        val rig = rig().apply { network = Network.NONE }
        notebook("Mathe")
        rig.leave()
        rig.open()
        notebook("Deutsch")
        rig.leave()
        val asked = rig.asked.size
        repeat(20) {
            rig.open()
            rig.leave()
        }
        assertEquals("the same times, nothing is queued anew", asked, rig.asked.size)
    }

    /**
     * The system may stop the work, or the process with it, at every single step: before each job,
     * at each file that is written, read or sent. The next process goes on, and in the end everything
     * is where it belongs.
     */
    @Test
    fun stoppedAtAnyStepTheNextProcessBringsItToItsEnd() {
        val ids = (1..2).map { notebook("Heft $it") }
        var rig = rig()
        var steps = 0
        var stopAt = -1
        fun step() {
            if (steps++ == stopAt) rig.stop()
        }
        storage.onBegin = { step() }
        storage.onAccess = { step() }
        server.onRequest = { step() }

        fun night(at: Int) {
            rig.unplug()
            rig.open()
            rig.pass(25 * hour)
            ids.forEach { write(it) }
            steps = 0
            stopAt = at
            rig.onPower = { step() }
            rig.verifier.onFileRead = { step() }
            rig.charging = true
            rig.leave()
        }
        night(-1)
        assertSafe(ids)
        var checked = checkedAt!!
        night(-1)
        val all = steps
        assertTrue("$all steps", all in 20..150)
        for (at in 0 until all) {
            night(at)
            assertTrue("step $at", steps > at)
            // The process is gone, too.
            copy = copyOf(app)
            device.reopenBackup()
            rig = rig(before = rig)
            rig.onScreen = false
            rig.pass(2 * hour)
            assertSafe(ids, "stopped at step $at")
            assertTrue("step $at: everything was read", checkedAt!! > checked)
            checked = checkedAt!!
        }
    }
}

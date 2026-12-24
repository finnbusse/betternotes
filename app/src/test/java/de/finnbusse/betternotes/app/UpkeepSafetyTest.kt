package de.finnbusse.betternotes.app

import android.app.Application
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.safety.SafetyFile
import de.finnbusse.betternotes.feature.settings.TabletCopyTestBase
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlin.random.Random

/** No saving may make a copy outside of the app older than the settings and docs/DATA-SAFETY.md say. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class UpkeepSafetyTest : TabletCopyTestBase() {
    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour
    private val now get() = System.currentTimeMillis() + clockOffset
    private val fingerprint get() = app.autoBackup.fingerprint()

    private fun rig(before: UpkeepRig? = null) =
        UpkeepRig(app, copy = { copy }, server = { backup }, now = { now }, move = { clockOffset += it }, before = before)

    private fun isOnTheServer() = !backup.need(fingerprint)!!.changed
    private fun isCopied() = !copy.need(fingerprint)!!.changed

    /** The page of [id] as it is on the tablet is in the archive that the index on the server names. */
    private fun isOnTheServer(id: String) =
        index().documents.any { it.id == id } && inArchive(entry(id).archive, pageEntry(id)).contentEquals(pageFile(id).readBytes())

    private fun isCopied(id: String): Boolean {
        val archive = storage.entries.getValue("$ownFolder/docs/${copied(id).archive}").bytes
        ZipInputStream(archive.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return false
                if (entry.name == pageEntry(id)) return zip.readBytes().contentEquals(pageFile(id).readBytes())
            }
        }
    }

    /** Something that does not get smaller in an archive: a scanned book, a recording. */
    private fun heavy(id: String, bytes: Int) = File(app.files.assetsDir(id).apply { mkdirs() }, "worksheet.pdf").writeBytes(Random(3).nextBytes(bytes))

    private fun chooseFolder() = runBlocking {
        Robolectric.setupContentProvider(FakeFolderProvider::class.java, FakeFolderProvider.AUTHORITY)
        app.autoBackup.setFolder(DocumentsContract.buildTreeDocumentUri(FakeFolderProvider.AUTHORITY, "root"))
    }

    private fun UpkeepRig.lesson(id: String) {
        open()
        pass(45 * minute)
        write(id)
        leave()
    }

    /** The settings say "once a day". Two weeks of school on a tablet that is charged while it is switched off. */
    @Test
    fun theFolderGetsItsBackupOnEveryDayOfSchoolWithoutACharger() {
        val id = notebook("Mathe")
        chooseFolder()
        val rig = rig().apply { network = Network.NONE }
        val evenings = List(14) {
            repeat(6) {
                rig.lesson(id)
                rig.pass(15 * minute)
            }
            (now - app.autoBackup.state.value.lastSuccessAt!!).also { rig.pass(18 * hour) }
        }
        assertEquals("how many hours old it is in the evening", emptyList<Long>(), evenings.map { it / hour }.filter { it >= 24 })
    }

    /** Somebody whose tablet is low whenever the lessons are over has backups, too. */
    @Test
    fun aLowBatteryDoesNotKeepTheFolderFromABackupThatIsADayOld() {
        val id = notebook("Mathe")
        chooseFolder()
        val rig = rig().apply { network = Network.NONE }
        rig.leave()
        val first = app.autoBackup.state.value.lastSuccessAt!!
        rig.low = true
        rig.pass(3 * hour)
        val copies = storage.log.size
        rig.lesson(id)
        rig.pass(hour)
        assertEquals("it is not a day old", first, app.autoBackup.state.value.lastSuccessAt)
        assertEquals("what can wait does", copies, storage.log.size)
        val started = rig.started.size
        rig.pass(20 * hour)
        assertTrue("the backup is of today", app.autoBackup.state.value.lastSuccessAt!! > first + 23 * hour)
        assertTrue("the system starts it once, not again and again: ${rig.started}", rig.started.size - started <= 2)
    }

    /** Below 16 % the tablet is about to be switched off: what is not on the server by then is only on it. */
    @Test
    fun theServerGetsTheLastLessonWithALowBattery() {
        val rig = rig()
        val id = notebook("Mathe")
        rig.leave()
        assertTrue(isOnTheServer())
        val copies = storage.log.size
        rig.low = true
        rig.lesson(id)
        rig.pass(minute)
        assertTrue(isOnTheServer())
        assertEquals("the copy on the tablet can wait for a better battery", copies, storage.log.size)
        rig.low = false
        rig.pass(hour)
        assertTrue("and then it comes", isCopied())
    }

    /** The tablet leaves the network of the school with whoever carries it: what the server does not have by then it gets in the evening. */
    @Test
    fun everyLessonIsOnTheServerTenMinutesAfterIt() {
        val rig = rig()
        val id = notebook("Mathe")
        rig.leave()
        assertTrue(isOnTheServer())
        val missing = (1..6).filter {
            rig.lesson(id)
            rig.pass(10 * minute)
            !isOnTheServer()
        }
        assertEquals("lessons that are not on the server ten minutes after them", emptyList<Int>(), missing)
    }

    /** The server is one at home. At school nobody knows its name, or the network shows a page of its own until somebody signs in. */
    @Test
    fun whatTheNetworkOfTheSchoolSaysAboutTheServerIsForgottenAtHome() {
        val names = { away: Boolean -> if (away) server.unknownHosts += "localhost" else server.unknownHosts -= "localhost" }
        val pages = { away: Boolean -> if (away) server.plainPages += "$root/docs" else server.plainPages.clear() }
        for ((problem, atSchool) in listOf(ServerProblem.ADDRESS_NOT_FOUND to names, ServerProblem.NO_WEBDAV to pages)) {
            val rig = rig()
            val id = notebook("Mathe")
            rig.leave()
            assertTrue(isOnTheServer(id))
            atSchool(true)
            server.client.connectionPool.evictAll()
            rig.lesson(id)
            assertEquals(problem, backup.status.value.problem)
            rig.pass(20 * minute)
            atSchool(false)
            server.client.connectionPool.evictAll()
            rig.open()
            rig.pass(15 * minute)
            write(id)
            rig.leave()
            rig.pass(10 * minute)
            assertTrue("$problem at school: the homework is on the server ten minutes after it", isOnTheServer(id))
            rig.pass(day)
        }
    }

    /** A film is larger than what is left on the server. The lessons are not. */
    @Test
    fun aNotebookWithoutRoomOnTheServerKeepsNoOtherFromGoingThere() {
        val rig = rig()
        val id = notebook("Mathe")
        rig.leave()
        val film = notebook("Film").also { heavy(it, 6_000_000) }
        server.quota = server.files.values.sumOf { it.size.toLong() } + 2_000_000
        rig.pass(2 * hour)
        server.log.clear()
        val missing = (1..6).filter {
            rig.lesson(id)
            rig.pass(10 * minute)
            !isOnTheServer(id)
        }
        assertEquals("lessons that are not on the server ten minutes after them", emptyList<Int>(), missing)
        assertEquals("the settings say so all the while", ServerProblem.QUOTA to listOf("Film"), backup.status.value.let { it.problem to it.waiting })
        val sent = puts("$root/docs/$film-")
        assertTrue("sent in vain $sent times in six hours, not each time", sent in 1..6)
        server.quota = null
        rig.pass(hour)
        rig.open()
        rig.leave()
        assertTrue("an hour after the last refusal it is tried again, and now there is room", isOnTheServer(film))
        assertNull(backup.status.value.problem)
    }

    /** A book of 40 MB was sent with the last lesson. This one is in another notebook, but for one line in the book. */
    @Test
    fun aSmallNotebookDoesNotWaitForWhatALargeOneCosts() {
        val rig = rig()
        val book = notebook("Buch").also { heavy(it, 40_000_000) }
        val id = notebook("Deutsch")
        rig.leave()
        assertTrue(isOnTheServer(book) && isOnTheServer(id))
        rig.open()
        rig.pass(6 * minute)
        write(id)
        write(book)
        rig.leave()
        assertTrue("the lesson is there at once", isOnTheServer(id))
        assertFalse("twenty minutes for forty megabytes", isOnTheServer(book))
        assertTrue("and the settings do not say that everything is there", backup.status.value.lastSuccessAt!! < now - 5 * minute)
        rig.pass(15 * minute)
        assertTrue("the book follows by itself", isOnTheServer(book) && isOnTheServer())
    }

    /** One archive cannot be written once, while the copy on the tablet is made with the work for the server. */
    @Test
    fun aCopyThatLacksSomethingIsMadeWholeAsSoonAsWithoutAServer() {
        fun minutesUntilWhole(network: Network): Int {
            val rig = rig().apply { this.network = network }
            val id = notebook("Mathe")
            val other = notebook("Deutsch")
            rig.leave()
            rig.pass(5 * minute)
            assertTrue(isCopied())
            rig.open()
            rig.pass(70 * minute)
            write(other)
            write(id)
            var failed = false
            storage.failWrite = { path -> if (!failed && "docs/$id-" in path) IOException("once").also { failed = true } else null }
            rig.leave()
            return (0..120).first {
                if (it > 0) rig.pass(minute)
                isCopied()
            }.also { assertTrue(failed) }
        }
        val alone = minutesUntilWhole(Network.NONE)
        clockOffset += 3 * hour
        val withServer = minutesUntilWhole(Network.UNMETERED)
        assertTrue("$withServer minutes with a server, $alone without", withServer <= alone)
    }

    /** The user looks for a backup to restore, thinks better of it, and the process ends there. What waited for the wifi still does. */
    @Test
    fun lookingForABackupTakesNoneOfTheQueuedOnesAway() {
        val rig = rig()
        val id = notebook("Mathe")
        rig.leave()
        rig.network = Network.NONE
        rig.lesson(id)
        val queued = rig.waiting.keys.toSet()
        assertTrue(UpkeepWork.SERVER in queued)
        rig.open()
        app.autoBackup.holdOff(true)
        rig.leave()
        rig.pass(10 * minute)
        assertEquals(queued, rig.waiting.keys)
        val copies = storage.log.size
        rig.network = Network.UNMETERED
        rig.pass(10 * minute)
        assertFalse("none is made meanwhile", isOnTheServer(id))
        assertEquals(copies, storage.log.size)
        app.autoBackup.holdOff(false)
        val next = rig(before = rig).apply { onScreen = false }
        next.pass(hour)
        assertTrue(isOnTheServer(id))
    }

    /**
     * A few strokes and the app is closed, the process ends, the battery is low, the network comes and goes, the server
     * breaks off half-way, the clock jumps by a month and back, the storage is full. An hour after things are calm again
     * both copies have every page as it is on the tablet, and whatever the index on the server names is there all the time.
     */
    @Test
    fun weeksAtRandomLoseNothing() {
        var calm = 0
        for (seed in 1..4) {
            val random = Random(seed)
            var rig = rig()
            val ids = List(3) { notebook("Heft $seed $it") }
            val did = ArrayList<Int>()
            fun lessons() {
                rig.open()
                repeat(random.nextInt(1, 4)) { write(ids.random(random)) }
                rig.leave()
            }
            repeat(40) {
                did += random.nextInt(13)
                when (did.last()) {
                    0, 1, 2, 3 -> lessons()
                    4 -> rig.pass(random.nextLong(minute, 3 * hour))
                    5 -> rig.network = Network.entries.random(random)
                    6 -> rig.low = !rig.low
                    7 -> server.failAfter = server.requests + random.nextInt(0, 12)
                    8 -> server.failAfter = null
                    9 -> {
                        copy = copyOf(app)
                        device.reopenBackup()
                        val onScreen = rig.onScreen
                        rig = rig(before = rig).apply { this.onScreen = onScreen }
                    }
                    10 -> clockOffset += listOf(-1, 1).random(random) * listOf(hour, day, 31 * day).random(random)
                    11 -> storage.used = if (storage.used == 0L) storage.total else 0
                    12 -> rig.charging = !rig.charging
                }
                if (random.nextInt(8) == 0) {
                    server.failAfter = null
                    storage.used = 0
                    rig.low = false
                    rig.network = Network.UNMETERED
                    lessons()
                    rig.pass(65 * minute)
                    calm++
                    ids.forEach { assertTrue("seed $seed after $did", isOnTheServer(it) && isCopied(it)) }
                }
                if ("$root/index.json" in server.files) {
                    index().liveDocuments.forEach { assertTrue("seed $seed after $did", "$root/docs/${it.archive}" in server.files) }
                }
            }
            server.failAfter = null
            storage.used = 0
            ids.forEach(::delete)
        }
        assertTrue("calm only $calm times", calm >= 15)
    }

    /** The lesson is over, the tablet is covered and carried out of the network while its own copy is being written. */
    @Test
    fun theCopyOnTheTabletDoesNotWaitForTheNetworkThatIsGone() {
        val rig = rig()
        val id = notebook("Mathe")
        heavy(id, 12_000_000)
        rig.leave()
        assertTrue(isOnTheServer() && isCopied())
        rig.pass(2 * hour)
        var cut = false
        storage.onBegin = {
            if (!cut) {
                cut = true
                rig.network = Network.NONE
                rig.stop()
            }
        }
        rig.lesson(id)
        assertTrue("it began with the work for the server", cut)
        assertFalse(isCopied())
        rig.pass(4 * minute)
        assertTrue("a run that somebody else's network ended says nothing about this one", isCopied())
        assertEquals(0, copyState.cutRuns)
    }

    /** The clock was a year ahead once (a wrong date, an empty battery) when the tablet was charged. */
    @Test
    fun aClockThatWasAheadOnceDoesNotEndTheReadingOfEveryFile() {
        fun checkedAt() = SafetyFile.read(File(context.noBackupFilesDir, "upkeep.json"), Upkeep.Memory.serializer())!!.checkedAt
        val id = notebook("Mathe")
        val rig = rig().apply { network = Network.NONE }
        clockOffset += 365 * day
        rig.plugIn()
        rig.leave()
        rig.pass(hour)
        rig.unplug()
        assertNotNull(checkedAt())
        clockOffset -= 365 * day
        val checks = HashSet<Long>()
        repeat(30) {
            rig.lesson(id)
            rig.pass(day - 45 * minute)
            checkedAt()?.takeIf { it <= now }?.let(checks::add)
        }
        assertTrue("once a week without a charger, in 30 days ${checks.size} times", checks.size >= 3)
    }
}

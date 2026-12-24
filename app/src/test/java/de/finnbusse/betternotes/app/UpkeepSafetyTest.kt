package de.finnbusse.betternotes.app

import android.app.Application
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.safety.SafetyFile
import de.finnbusse.betternotes.feature.settings.TabletCopyTestBase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File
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

    private fun rig() = UpkeepRig(app, copy = { copy }, server = { backup }, now = { now }, move = { clockOffset += it })
    private fun isOnTheServer() = !backup.need(fingerprint)!!.changed
    private fun isCopied() = !copy.need(fingerprint)!!.changed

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

    /** The lesson is over, the tablet is covered and carried out of the network while its own copy is being written. */
    @Test
    fun theCopyOnTheTabletDoesNotWaitForTheNetworkThatIsGone() {
        val rig = rig()
        val id = notebook("Mathe")
        File(app.files.assetsDir(id).apply { mkdirs() }, "worksheet.pdf").writeBytes(Random(3).nextBytes(12_000_000))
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

package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.UpkeepRig
import de.finnbusse.betternotes.core.data.LibraryCheck
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.LibraryVerifier
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the upkeep of a library costs, counted. The numbers in the messages are what it cost up to version 1.2.1. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class UpkeepBudgetTest : TabletCopyTestBase() {
    private val minute = 60_000L

    /** Six hours of school: the cover is closed every nine minutes, and something was written each time. */
    @Test
    fun aSchoolDayOnBatteryBringsSixBackupsToTheServer() {
        val rig = UpkeepRig(app, copy = { copy }, server = { backup }, now = { System.currentTimeMillis() + clockOffset }, move = { clockOffset += it })
        val id = notebook("Mathe")
        notebook("Deutsch")
        rig.leave()
        assertEquals(1, puts("$root/index.json"))
        server.log.clear()
        repeat(40) {
            rig.open()
            rig.pass(9 * minute)
            write(id)
            rig.leave()
        }
        assertEquals("one an hour, not 40", 6, puts("$root/index.json"))
        assertEquals("one notebook each time, not 40", 6, puts("$root/docs"))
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

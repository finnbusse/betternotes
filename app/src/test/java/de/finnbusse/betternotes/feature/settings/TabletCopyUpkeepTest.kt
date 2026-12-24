package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkManager
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.CopyProblem
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyState
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyWorker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the copy costs a tablet that has to last a school day, and when it speaks up. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TabletCopyUpkeepTest : TabletCopyTestBase() {
    private val minute = 60_000L
    private val hour = 60 * minute

    private fun delay(ago: Long?, changed: Boolean = true, charging: Boolean = false, lastBytes: Long = 0): Long? {
        val now = 1_800_000_000_000L
        return TabletCopy.delayMinutes(TabletCopyState(lastSuccessAt = ago?.let { now - it }, lastBytes = lastBytes), now, changed, charging)
    }

    @Test
    fun aCopyStartsSoonOnTheChargerAndLeavesAPauseOnBattery() {
        assertEquals("on the charger", 3L, delay(ago = 5 * minute, charging = true))
        assertEquals("on battery", 55L, delay(ago = 5 * minute))
        assertEquals(3L, delay(ago = 2 * hour))
        assertEquals("a run that wrote a lot", 120L, delay(ago = 2 * hour, lastBytes = 500L * 1024 * 1024))
        assertNull("nothing changed", delay(ago = 5 * hour, changed = false, charging = true))
    }

    /** One line in a notebook with recordings writes all of it again: that has its price on the charger, too. */
    @Test
    fun aNotebookWithRecordingsIsNotWrittenEveryFewMinutes() {
        val large = 500L * 1024 * 1024
        assertEquals("on the charger", 55L, delay(ago = 5 * minute, charging = true, lastBytes = large))
        assertEquals(3L, delay(ago = 2 * hour, charging = true, lastBytes = large))
    }

    /** The user is always back before a large notebook is written: what was begun is lost, and counts. */
    @Test
    fun aRunThatWasCutShortCountsForThePause() {
        val now = 1_800_000_000_000L
        fun delay(cutAgo: Long, bytes: Long, charging: Boolean = false) = TabletCopy.delayMinutes(
            TabletCopyState(lastSuccessAt = now - 30 * hour, cutRuns = 1, cutAt = now - cutAgo, cutSince = now - cutAgo, cutBytes = bytes), now, changed = true, charging = charging,
        )
        assertEquals("nothing worth a word was lost", 0L, delay(2 * minute, 0))
        assertEquals(230L, delay(10 * minute, 500L * 1024 * 1024))
        assertEquals(50L, delay(10 * minute, 500L * 1024 * 1024, charging = true))
        assertEquals(50L, delay(10 * minute, 30L * 1024 * 1024))
        assertEquals(3L, delay(5 * hour, 500L * 1024 * 1024))
    }

    @Test
    fun aCopyThatNeverGetsToItsEndWaitsForTheChargerAndIsToldAfterDays() {
        runCatching { WorkManager.initialize(context, Configuration.Builder().setExecutor { it.run() }.build()) }
        val work = WorkManager.getInstance(context)
        fun queued(name: String) = work.getWorkInfosForUniqueWork(name).get().filterNot { it.state.isFinished }
        val id = notebook("Vorlesung")
        app.files.audioFile(id, "a.m4a").writeBytes(java.util.Random(1).let { r -> ByteArray(9 * 1024 * 1024).also(r::nextBytes) })
        // The user is back as soon as the recording is being written into the folder.
        fun cutRun() {
            var back = false
            storage.onBegin = { if (it.endsWith(".zip")) back = true }
            assertEquals(CopyOutcome.Interrupted, run { !back })
            storage.onBegin = {}
        }
        cutRun()
        assertTrue("it is known what that cost", copyState.cutBytes > 9L * 1024 * 1024)
        runBlocking { copy.onAppBackground() }
        assertTrue("not at once again", queued(TabletCopyWorker.WORK_NAME).single().initialDelayMillis > 50 * minute)
        assertEquals(0, queued(TabletCopyWorker.CHECK_WORK_NAME).size)
        cutRun()
        runBlocking { copy.onAppBackground() }
        assertTrue(queued(TabletCopyWorker.CHECK_WORK_NAME).single().constraints.requiresCharging())
        runBlocking { copy.onAppForeground() }
        assertEquals("no news yet", 0, app.integrity.pending.value.size)
        // Weeks in a drawer are no reason to worry anybody.
        pass(30)
        runBlocking { copy.onAppForeground() }
        assertEquals(0, app.integrity.pending.value.size)
        cutRun()
        pass(1)
        cutRun()
        runBlocking { copy.onAppForeground() }
        assertEquals(listOf(IntegrityEvent.CopyStopped(noSpace = false)), app.integrity.pending.value)
        app.integrity.pending.value.forEach(app.integrity::acknowledge)
        runBlocking { copy.onAppForeground() }
        assertEquals("told once", 0, app.integrity.pending.value.size)
        // One night on the charger.
        assertEquals(CopyOutcome.Done, run())
        assertEquals(0, copyState.cutRuns)
        assertFalse(copyState.toldCut)
        work.cancelAllWork().result.get()
    }

    @Test
    fun thereIsACopyOnEveryDayOfUse() {
        assertEquals("the first", 0L, delay(ago = null))
        assertEquals("not today yet", 0L, delay(ago = 25 * hour, changed = false))
        assertEquals("the clock was put back", 0L, delay(ago = -hour, changed = false))
    }

    /** Leaving the app is what starts it, without anything set up before. */
    @Test
    fun leavingTheAppQueuesARunAndNothingIsQueuedWithoutAReason() {
        runCatching { WorkManager.initialize(context, Configuration.Builder().setExecutor { it.run() }.build()) }
        val work = WorkManager.getInstance(context)
        fun queued() = work.getWorkInfosForUniqueWork(TabletCopyWorker.WORK_NAME).get().filterNot { it.state.isFinished }
        fun leave() = runBlocking { copy.onAppBackground() }
        notebook("A")
        leave()
        val first = queued().single()
        assertEquals("the first copy does not wait", 0L, first.initialDelayMillis)
        assertTrue(first.constraints.requiresStorageNotLow())
        assertTrue(first.constraints.requiresBatteryNotLow())
        run()
        work.cancelUniqueWork(TabletCopyWorker.WORK_NAME).result.get()
        leave()
        assertEquals("nothing changed", 0, queued().size)
        notebook("B")
        leave()
        assertTrue("a pause on battery", queued().single().initialDelayMillis > 50 * minute)
        work.cancelUniqueWork(TabletCopyWorker.WORK_NAME).result.get()
        runBlocking { copy.setEnabled(false) }
        leave()
        assertEquals("switched off", 0, queued().size)
    }

    /** A week of use goes by, after which every archive is due for its check. */
    private fun week() {
        repeat(3) { pass(2); run() }
        pass(2)
    }

    /** The archives that are written or read from now on, in order. */
    private fun watch(): List<String> = ArrayList<String>().also { seen -> storage.onAccess = { if (it.endsWith(".zip")) seen += it.substringAfterLast('/') } }

    @Test
    fun whatChangedIsCopiedBeforeOldArchivesAreChecked() {
        val old = notebook("Old")
        val changed = notebook("Changed")
        run()
        week()
        write(changed)
        val seen = watch()
        assertEquals(CopyOutcome.Done, run())
        assertEquals(copied(changed).archive, seen.first())
        assertTrue(seen.indexOf(copied(old).archive) > 0)
    }

    @Test
    fun onBatteryThereIsAnEndToCheckingAndTheRestFollows() {
        val ids = List(4) { notebook("N$it") }
        run()
        week()
        copy = copyOf(app, checkBytes = 1)
        val seen = watch()
        runBlocking { assertEquals(CopyOutcome.Done, copy.run(sparing = true)) }
        assertEquals(1, seen.size)
        assertTrue(copy.checksWaiting())
        assertTrue("a day late is not unchecked", copy.status.value.verified)
        // On the charger the others are read, each of them once.
        runBlocking { copy.run(sparing = false) }
        assertEquals(ids.size + 1, seen.size)
        assertEquals(seen.size, seen.toSet().size)
        assertFalse(copy.checksWaiting())
    }

    @Test
    fun anOlderVersionThatIsDamagedIsNotReadAgainEveryTime() {
        val id = notebook("A")
        run()
        val old = copied(id).archive
        write(id)
        run()
        val entry = storage.entries.values.first { it.name == old }
        entry.bytes = entry.bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        week()
        run()
        val seen = watch()
        repeat(3) { pass(1); run() }
        assertEquals(emptyList<String>(), seen)
        assertTrue("it may still have most of its pages", old in archivesOf(id))
        assertTrue(copy.status.value.verified)
    }

    @Test
    fun readingHandwritingForTheSearchDoesNotMakeANewVersion() {
        val id = notebook("A")
        write(id)
        run()
        val before = archivesOf(id)
        runBlocking {
            app.search.setPageText(id, page(id), SearchKind.HANDWRITING, "Photosynthese")
            app.db.searchDao().upsertIndexState(PageIndexStateEntity(page(id), id, 1, "de"))
        }
        assertEquals(CopyOutcome.Done, run())
        assertEquals(before, archivesOf(id))
    }

    @Test
    fun aTabletThatIsFullIsToldOnceInTheLibrary() {
        fun back() = runBlocking { copy.onAppForeground() }
        fun told() = app.integrity.pending.value.also { it.forEach(app.integrity::acknowledge) }
        notebook("A")
        storage.used = storage.total
        run()
        back()
        assertEquals(listOf(IntegrityEvent.CopyStopped(noSpace = true)), told())
        pass(1)
        run()
        back()
        assertEquals("not every day", emptyList<IntegrityEvent>(), told())
        storage.used = 0
        assertEquals(CopyOutcome.Done, run())
        back()
        assertEquals(emptyList<IntegrityEvent>(), told())
        // The next time it is news again.
        notebook("B")
        storage.used = storage.total
        run()
        back()
        assertEquals(1, told().size)
    }

    /** Room ran out after the last copy and is back: the settings must not go on complaining for a day. */
    @Test
    fun aProblemIsLookedAtAgainAlthoughNothingChanged() {
        val now = 10 * TabletCopy.DAY_MS
        val copied = TabletCopyState(lastSuccessAt = now - 2 * 60 * minute)
        assertEquals(null, TabletCopy.delayMinutes(copied, now, changed = false, charging = false))
        val full = copied.copy(problem = CopyProblem.SPACE)
        assertEquals(TabletCopy.DELAY_MINUTES, TabletCopy.delayMinutes(full, now, changed = false, charging = false))
    }

    @Test
    fun aFolderThatIsNotThereForAMomentIsNoNews() {
        notebook("A")
        run()
        storage.gone = true
        pass(1)
        run()
        runBlocking { copy.onAppForeground() }
        assertEquals(0, app.integrity.pending.value.size)
        pass(3)
        run()
        runBlocking { copy.onAppForeground() }
        assertEquals(listOf(IntegrityEvent.CopyStopped(noSpace = false)), app.integrity.pending.value)
    }

    @Test
    fun aCopyThatNeverWorkedIsToldToo() {
        notebook("A")
        storage.gone = true
        run()
        pass(4)
        run()
        runBlocking { copy.onAppForeground() }
        assertEquals(listOf(IntegrityEvent.CopyStopped(noSpace = false)), app.integrity.pending.value)
    }
}

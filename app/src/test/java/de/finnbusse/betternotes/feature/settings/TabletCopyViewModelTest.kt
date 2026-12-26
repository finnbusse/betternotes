package de.finnbusse.betternotes.feature.settings

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.ReplacedLibraries
import de.finnbusse.betternotes.feature.settings.backup.ReplacedPlan
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Bringing notebooks back as the settings and the empty library do it (docs/DATA-SAFETY.md, section 17). */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TabletCopyViewModelTest : TabletCopyTestBase() {
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!condition()) {
            assertTrue(what, System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun TabletCopyViewModel.settled(): CopyRestoreState {
        waitUntil("found or not") { restore.value !is CopyRestoreState.Looking }
        return restore.value
    }

    private fun TabletCopyViewModel.open(): CopyRestoreState.Open = settled() as CopyRestoreState.Open

    @Test
    fun theEmptyLibraryOfANewInstallationAsksForTheFolderAndBringsEverythingBack() {
        seed()
        val before = content()
        run()
        reinstall("new")
        val old = storage.entries.keys.toSet()

        val vm = TabletCopyViewModel(app, copy)
        vm.look(CopyOrigin.ANY)
        assertEquals(CopyRestoreState.Nothing(), vm.settled())
        vm.lookIn(FakeSharedFolder())
        assertEquals(CopyRestoreState.Nothing(picked = true), vm.settled())
        vm.lookIn(FakeSharedFolder().apply { gone = true })
        assertEquals(CopyRestoreState.Nothing(picked = true, unreadable = true), vm.settled())

        vm.lookIn(storage.asPicked())
        val choice = vm.open().choice
        assertFalse("somebody else's files", choice.deletable)
        vm.confirmRestore(choice)
        waitUntil("asked") { vm.open().state is ServerRestoreState.Confirm }
        assertEquals("nothing is here that could be lost", ReplacedPlan.NOTHING, (vm.open().state as ServerRestoreState.Confirm).replaced)
        vm.restoreAll(choice, ReplacedPlan.NOTHING)
        waitUntil("restored") { vm.open().state is ServerRestoreState.Restored }
        assertEquals(before, content())
        // The new installation keeps a copy of its own; the old one stays as it is.
        run()
        assertTrue(storage.entries.keys.containsAll(old))
        assertFalse(ownFolder in old.map { it.substringBefore('/') })
    }

    @Test
    fun aSingleNotebookComesNextToTheOthers() {
        val physics = notebook("Physik")
        run()
        reinstall("new")
        notebook("Mathe")
        val vm = TabletCopyViewModel(app, copy)
        vm.lookIn(storage.asPicked())
        val choice = vm.open().choice
        val document = choice.copy.index.documents.single()
        assertEquals(physics, document.id)
        vm.pickVersion(choice, document)
        assertTrue(vm.open().state is ServerRestoreState.PickVersion)
        vm.restoreNotebook(choice, document, document.current)
        waitUntil("there") { vm.open().state is ServerRestoreState.CopyDone }
        val titles = content().values.map { it.getValue("title") }.sorted()
        assertEquals(2, titles.size)
        assertEquals("Mathe", titles[0])
        assertTrue(titles[1], titles[1].startsWith("Physik"))
    }

    @Test
    fun severalCopiesAreOfferedAndAnEarlierOneGoesOnlyWhenTheUserSaysSo() {
        notebook("Physik")
        run()
        val first = ownFolder
        // "Clear storage" on a version that leaves the app its files.
        device = newDevice("cleared")
        copy = copyOf(app)
        notebook("Chemie")
        pass(1)
        run()
        val vm = TabletCopyViewModel(app, copy)
        vm.look(CopyOrigin.ANY)
        val copies = (vm.settled() as CopyRestoreState.Choose).copies
        assertEquals(listOf(ownFolder, first), copies.map { it.copy.dir })
        assertEquals("never the one that is kept up to date", listOf(false, true), copies.map { it.deletable })

        vm.look(CopyOrigin.OWN)
        assertEquals(ownFolder, vm.open().choice.copy.dir)
        vm.look(CopyOrigin.EARLIER)
        val earlier = vm.open().choice
        assertEquals(first, earlier.copy.dir)
        vm.deleteEarlier(earlier)
        waitUntil("gone") { vm.settled() is CopyRestoreState.Nothing }
        assertEquals(setOf(ownFolder), storage.entries.values.map { it.dir.substringBefore('/') }.filter { it.isNotEmpty() }.toSet())
    }

    /** The user put the folder on a memory card, or keeps an older state of it in another place. */
    @Test
    fun aCopyOfThisVeryInstallationIsFoundWhereTheUserMovedIt() {
        notebook("Physik")
        run()
        val moved = storage.asPicked()
        val vm = TabletCopyViewModel(app, copy)
        vm.lookIn(moved)
        assertEquals("the same is there under \"Hefte zurückholen\"", CopyRestoreState.Nothing(picked = true), vm.settled())
        notebook("Chemie")
        run()
        vm.lookIn(moved)
        assertEquals(1, vm.open().choice.copy.index.documents.size)
        storage.entries.clear()
        vm.lookIn(moved)
        assertEquals(1, vm.open().choice.copy.index.documents.size)
    }

    @Test
    fun aRestoreThatIsCutShortByTheUserChangesNothing() {
        notebook("Physik")
        run()
        val here = notebook("Chemie")
        val vm = TabletCopyViewModel(app, copy)
        vm.look(CopyOrigin.OWN)
        val choice = vm.open().choice
        vm.restoreAll(choice, ReplacedPlan.KEPT)
        vm.cancelRestore(choice)
        waitUntil("the list again") { vm.open().state is ServerRestoreState.Ready }
        assertTrue(here in content().keys)
    }

    /** The copy is read on another thread, and reports once more after "Abbrechen". */
    @Test
    fun whatIsReportedAfterCancellingDoesNotTakeTheListAway() {
        notebook("Physik")
        run()
        val here = notebook("Chemie")
        val vm = TabletCopyViewModel(app, copy)
        vm.look(CopyOrigin.OWN)
        val choice = vm.open().choice
        val document = choice.copy.index.documents.single().current.archive
        val reading = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        storage.onAccess = {
            if (document in it) {
                reading.countDown()
                cancelled.await(20, TimeUnit.SECONDS)
            }
        }
        vm.restoreAll(choice, ReplacedPlan.KEPT)
        waitUntil("the notebook is being read") { reading.count == 0L }
        vm.cancelRestore(choice)
        cancelled.countDown()
        waitUntil("cleaned up") { File(context.cacheDir, "tablet-copy").list().isNullOrEmpty() }
        assertTrue("${vm.open().state}", vm.open().state is ServerRestoreState.Ready)
        assertTrue(here in content().keys)
    }

    /** The library is about to be replaced and waits for someone who still reads it: that is too late to cancel. */
    @Test
    fun whileTheLibraryIsReplacedThereIsNoCancelling() = runBlocking {
        val physics = notebook("Physik")
        run()
        val vm = TabletCopyViewModel(app, copy)
        vm.look(CopyOrigin.OWN)
        val choice = vm.open().choice
        notebook("Chemie")
        app.restoreLock.withLock {
            vm.restoreAll(choice, ReplacedPlan.KEPT)
            waitUntil("nothing to cancel any more") { (vm.open().state as? ServerRestoreState.Restoring)?.cancellable == false }
            vm.cancelRestore(choice)
            assertTrue("${vm.open().state}", vm.open().state is ServerRestoreState.Restoring)
        }
        waitUntil("restored") { vm.open().state is ServerRestoreState.Restored }
        assertEquals(setOf(physics), content().keys)
    }

    /** The whole way of the settings: restore a file, see what was replaced, go back to it, delete it. */
    @Test
    fun afterRestoringAFileTheSettingsLeadBackToTheStateBefore() {
        val archive = File(context.cacheDir, "backup.zip").apply { writeBytes(exportFile()) }
        val uri = Uri.fromFile(archive)
        notebook("Physik")
        val before = content()
        val vm = SettingsViewModel(app)
        waitUntil("measured") { vm.storage.value != null }
        assertEquals(0, vm.replaced.value.size)

        vm.inspectBackup(uri)
        waitUntil("asked") { vm.backup.value is BackupState.Confirm }
        val asked = vm.backup.value as BackupState.Confirm
        assertEquals(ReplacedPlan.KEPT, asked.replaced)
        vm.restoreBackup(asked.uri, asked.replaced)
        waitUntil("restored") { vm.backup.value is BackupState.Restored }
        assertTrue(content().isEmpty())
        waitUntil("listed") { vm.replaced.value.size == 1 }
        assertEquals(1, vm.replaced.value.single().notebooks)

        vm.dismissBackup()
        vm.restoreReplaced(vm.replaced.value.single())
        waitUntil("back") { (vm.backup.value as? BackupState.Restored)?.back == true }
        assertEquals(before, content())
        // The empty library in between was not worth keeping.
        waitUntil("nothing left") { vm.replaced.value.isEmpty() }

        restoreFile(archive.readBytes())
        vm.refresh()
        waitUntil("listed again") { vm.replaced.value.size == 1 }
        vm.deleteReplaced(vm.replaced.value.single())
        waitUntil("deleted") { vm.replaced.value.isEmpty() }
        assertFalse(File(context.filesDir, ReplacedLibraries.FOLDER).exists())
    }

    @Test
    fun aTabletWithoutRoomSaysSoBeforeTheRestore() {
        val manager = BackupManager(app)
        assertEquals("an empty library", ReplacedPlan.NOTHING, runBlocking { manager.planForReplaced(Long.MAX_VALUE) })
        notebook("Physik")
        assertEquals(ReplacedPlan.KEPT, runBlocking { manager.planForReplaced(1_000) })
        assertEquals(ReplacedPlan.NO_ROOM, runBlocking { manager.planForReplaced(app.files.freeBytes()) })
    }
}

package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.CopyProblem
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.UsageClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException

/** The copy in the tablet's shared storage in everyday use (docs/DATA-SAFETY.md, section 17). */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TabletCopyTest : TabletCopyTestBase() {
    @Test
    fun theLibraryIsCopiedWithoutAnySetUpAndANewInstallationBringsItBackWhole() {
        seed()
        val before = content()
        assertEquals(CopyOutcome.Done, run())

        val status = copy.status.value
        assertEquals(3, status.notebooks)
        assertEquals(3, status.copied)
        assertTrue(status.verified)
        assertNull(status.problem)

        reinstall("again")
        assertTrue("the app cannot see its old files", runBlocking { copy.earlierCopies() }.isEmpty())
        restoreFromPicked()
        assertEquals(before, content())
        runBlocking {
            assertEquals(setOf("Mathe", "Analysis"), copyFolders())
            assertTrue(app.files.stickersDir.resolve("star.png").isFile)
            assertTrue(app.ownPapers.has("ab12"))
        }
    }

    private fun copyFolders(): Set<String> = app.db.openHelper.readableDatabase.query("SELECT name FROM folders").use { c ->
        generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet()
    }

    @Test
    fun afterClearStorageTheOldCopyIsFoundWithoutAsking() {
        notebook("Physik")
        run()
        val old = ownFolder
        // The files still belong to the app; everything it knew is gone.
        device = newDevice("cleared")
        copy = copyOf(app)
        val found = runBlocking { copy.earlierCopies() }
        assertEquals(listOf(old), found.map { it.dir })
        assertNull(runBlocking { copy.restoreAll(found.single(), onProgress = {}) })
        assertEquals(1, strokes(app.db.openHelper.readableDatabase.query("SELECT id FROM documents").use { it.moveToFirst(); it.getString(0) }))
    }

    @Test
    fun onlyWhatChangedIsWrittenAgain() {
        val (a, b) = listOf(notebook("A"), notebook("B"))
        run()
        storage.log.clear()
        assertEquals(CopyOutcome.Done, run())
        assertEquals("nothing changed, nothing is written", emptyList<String>(), storage.log)

        write(a)
        assertEquals(CopyOutcome.Done, run())
        val written = storage.log.filter { it.startsWith("create") && "/docs/" in it }
        assertEquals(1, written.size)
        assertTrue(written.single().contains("/docs/$a-"))
        assertEquals(1, archivesOf(b).size)
    }

    @Test
    fun theLastTwoVersionsOfANotebookStay() {
        val id = notebook("A")
        run()
        val first = copied(id).archive
        write(id)
        run()
        val second = copied(id).archive
        assertEquals(setOf(first, second), archivesOf(id).toSet())
        assertEquals(first, copied(id).previous)
        write(id)
        run()
        assertEquals(setOf(second, copied(id).archive), archivesOf(id).toSet())
    }

    @Test
    fun aDeletedNotebookStaysForThirtyDaysOfUseAndNoWrongDateHurriesThat() {
        val gone = notebook("Weg")
        notebook("Da")
        notebook("Auch da")
        run()
        delete(gone)
        run()
        assertTrue(copied(gone).deleted)
        assertEquals(1, archivesOf(gone).size)

        // Somebody sets the date to next year, and back.
        pass(400)
        run()
        pass(-400)
        run()
        assertEquals(1, archivesOf(gone).size)
        val back = found().single()
        assertTrue(back.index.documents.any { it.id == gone })

        repeat(27) { pass(1); run() }
        assertEquals("27 days and the jump", 1, archivesOf(gone).size)
        repeat(3) { pass(1); run() }
        assertEquals(0, archivesOf(gone).size)
        assertTrue(copyIndex().documents.none { it.id == gone })
    }

    @Test
    fun aClockThatJumpsAddsTwoDaysAtMost() {
        val day = UsageClock.MAX_STEP_MS / 2
        val start = UsageClock().at(1000)
        assertEquals(1000L, start.time)
        assertEquals(1000 + day, start.at(1000 + day).time)
        assertEquals(1000 + 2 * day, start.at(1000 + 500 * day).time)
        assertEquals("back again", 1000 + 2 * day, start.at(1000 + 500 * day).at(1000).time)
        assertEquals(1000 + 3 * day, start.at(1000 + 500 * day).at(1000).at(1000 + day).time)
    }

    @Test
    fun anEmptiedLibraryIsNeverCopiedOverTheGoodCopy() {
        val ids = seed()
        run()
        val before = storage.entries.mapValues { it.value.bytes }
        device.loseLibrary() // the notebooks are gone, the bookkeeping is not
        copy = copyOf(app)
        assertEquals(CopyOutcome.Skipped, run())
        assertEquals(before, storage.entries.mapValues { it.value.bytes })

        // The user begins again: everything from before stays until the user says otherwise.
        notebook("Neu")
        run()
        pass(1)
        run()
        assertEquals(3, copy.status.value.missing)
        ids.forEach { assertFalse(copied(it).deleted) }
        repeat(40) { pass(1) }
        run()
        ids.forEach { assertEquals(1, archivesOf(it).size) }

        runBlocking { copy.confirmMissing() }
        run()
        assertEquals(0, copy.status.value.missing)
        ids.forEach { assertTrue(copied(it).deleted) }
    }

    @Test
    fun pagesThatVanishFromTheAppDoNotPushOutTheArchivesThatHaveThem() {
        val id = notebook("Bio", pages = 2)
        run()
        val good = copied(id).archive
        runBlocking { app.pageStore.invalidateAll() }
        app.files.docsRoot.deleteRecursively()
        repeat(4) {
            pass(1)
            runBlocking { app.library.renameDocument(id, "Bio $it") }
            run()
        }
        assertEquals(listOf("Bio 3"), copy.status.value.damaged)
        repeat(40) { pass(1); run() }
        assertTrue("the archive with the pages stays", good in archivesOf(id))
        assertTrue(copied(id).kept.any { it.archive == good })
    }

    @Test
    fun aRunStopsWhenTheUserComesBackAndTheNextOneGoesOnFromThere() {
        repeat(3) { notebook("Heft $it") }
        val writes = { storage.log.count { it.startsWith("create") && "/docs/" in it } }
        // In the middle of reading the second one back.
        assertEquals(CopyOutcome.Interrupted, run(mayGoOn = { writes() < 2 }))
        assertEquals(2, writes())
        assertEquals("what is there can be brought back", 2, found().single().index.documents.size)
        assertEquals(1, copyIndex().documents.size)
        assertEquals(1, copy.status.value.copied)
        assertNull(copy.status.value.lastSuccessAt)

        assertEquals(CopyOutcome.Done, run())
        assertEquals("nothing twice", 3, writes())
        assertEquals(3, found().single().index.documents.size)
    }

    @Test
    fun twoInstallationsNeverMix() {
        val old = notebook("Alt")
        run()
        val oldFolder = ownFolder
        val oldFiles = storage.entries.values.associate { it.path to it.bytes }

        reinstall("second")
        val new = notebook("Neu")
        assertEquals(CopyOutcome.Done, run())
        assertNotEquals(oldFolder, ownFolder)
        assertEquals(oldFiles, storage.entries.values.filter { it.dir.startsWith(oldFolder) }.associate { it.path to it.bytes })
        assertEquals(listOf(new), copyIndex().documents.map { it.id })
        assertEquals(setOf(old, new), found().flatMap { copy -> copy.index.documents.map { it.id } }.toSet())
        // Only the old one is offered: this installation has the other one itself.
        assertEquals(listOf(oldFolder), runBlocking { copy.copiesBelow(storage.asPicked())!! }.map { it.dir })
    }

    @Test
    fun aSingleNotebookComesBackAsACopyNextToTheOthers() {
        val id = notebook("Chemie")
        run()
        write(id)
        run()
        val found = runBlocking { copy.ownCopy()!! }
        val older = found.index.documents.single().previousVersion!!
        val new = runBlocking { copy.restoreNotebook(found, older) }.getOrThrow()
        assertEquals(1, strokes(new))
        assertEquals(2, strokes(id))
    }

    @Test
    fun afterARestoreTheCopyFollowsAndKeepsTheLibraryBeforeForThirtyDays() {
        val a = notebook("A")
        val older = exportFile()
        write(a)
        val b = notebook("B")
        run()
        val newer = copied(a).archive

        restoreFile(older)
        assertEquals(CopyOutcome.Done, run())
        assertEquals("the copy is the library as it is", listOf(a), copyIndex().liveDocuments.map { it.id })
        assertNotEquals(newer, copied(a).archive)
        assertTrue(copied(b).deleted)
        repeat(3) { write(a); run() }
        repeat(25) { pass(1); run() }
        assertTrue("what the restore replaced stays", newer in archivesOf(a))
        assertEquals(1, archivesOf(b).size)
        repeat(8) { pass(1); run() }
        assertFalse(newer in archivesOf(a))
        assertEquals(0, archivesOf(b).size)
    }

    @Test
    fun aWeekLaterEveryArchiveIsReadAndADamagedOneIsMadeAgain() {
        val (a, b) = listOf(notebook("A"), notebook("B"))
        run()
        val entry = storage.entries.values.first { it.name == copied(a).archive }
        val good = entry.bytes
        entry.bytes = good.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }

        val read = ArrayList<String>()
        storage.onAccess = { if (it.endsWith(".zip")) read += it }
        repeat(6) { pass(1); run() }
        assertEquals("not every day", emptyList<String>(), read)
        repeat(2) { pass(1); run() }
        assertTrue(read.any { "/$b-" in it })
        val again = storage.entries.values.first { it.name == copied(a).archive }
        assertWhole(found().single())
        assertNotEquals(entry.bytes.contentHashCode(), again.bytes.contentHashCode())
        assertTrue(copy.status.value.verified)
    }

    /** The storage lists an archive and does not give it back: that is no copy, and "everything is copied" would be a lie. */
    @Test
    fun anArchiveThatCannotBeReadIsMadeAgain() {
        val (a, b) = listOf(notebook("A"), notebook("B"))
        run()
        val lost = "$ownFolder/docs/${copied(a).archive}"
        val made = storage.entries.getValue(lost).time
        storage.failRead = { path -> IOException("EIO").takeIf { path == lost && storage.entries[path]?.time == made } }
        repeat(8) { pass(1); run() }
        assertTrue("it is another file now", storage.entries.getValue(lost).time > made)
        storage.failRead = { null }
        assertWhole(found().single())
        assertTrue(copy.status.value.verified)

        // The same with everything in the folder, and nothing can be made instead of it.
        storage.failRead = { path -> IOException("EIO").takeIf { path.endsWith(".zip") } }
        storage.failWrite = { path -> IOException("EIO").takeIf { path.endsWith(".zip") } }
        repeat(8) { pass(1); run() }
        assertFalse(copy.status.value.verified)
        assertEquals(CopyProblem.FAILED, copy.status.value.problem)
        assertEquals(setOf("A", "B"), copy.status.value.waiting.toSet())
        // It is back: so is the copy.
        storage.failRead = { null }
        storage.failWrite = { null }
        assertEquals(CopyOutcome.Done, run())
        assertWhole(found().single())
        assertEquals(setOf(a, b), found().single().index.liveDocuments.mapTo(HashSet()) { it.id })
    }

    /** A storage that is not there for a moment says nothing about what is in it. */
    @Test
    fun aStorageThatGoesWhileItIsReadIsNoDamage() {
        notebook("A")
        run()
        val before = storage.entries.values.map { it.path to it.time }.filter { it.first.endsWith(".zip") }
        repeat(3) { pass(2); run() }
        pass(2)
        storage.failRead = { path -> if (path.endsWith(".zip")) IOException("gone").also { storage.gone = true } else null }
        run()
        assertEquals(CopyProblem.UNAVAILABLE, copy.status.value.problem)
        storage.gone = false
        storage.failRead = { null }
        assertEquals(CopyOutcome.Done, run())
        assertEquals(before, storage.entries.values.map { it.path to it.time }.filter { it.first.endsWith(".zip") })
    }

    /** What the trash says about a notebook that is deleted for good: whether there is still a copy of it. */
    @Test
    fun itKnowsWhichNotebooksItStillHas() = runBlocking {
        val (a, b) = listOf(notebook("A"), notebook("B"))
        notebook("C")
        assertFalse("nothing is copied yet", copy.holds(listOf(a)))
        run()
        val late = notebook("D")
        assertTrue(copy.holds(listOf(a, b)))
        assertFalse("not all of them", copy.holds(listOf(a, late)))
        delete(a)
        assertTrue(copy.holds(listOf(a)))
        run()
        assertTrue("marked as deleted, and still there", copy.holds(listOf(a)))
        repeat(32) { pass(1); run() }
        assertFalse(copy.holds(listOf(a)))
        assertTrue(copy.holds(listOf(b)))
        storage.allowed = false
        assertFalse(copy.holds(listOf(b)))
    }

    @Test
    fun whatTheStorageDoesNotGiveBackAsItWasIsNotACopy() {
        val id = notebook("A")
        run()
        val good = copied(id).archive
        write(id)
        storage.store = { path, bytes -> if (path.endsWith(".zip")) bytes.copyOf().also { it[100] = (it[100] + 1).toByte() } else bytes }
        assertEquals(CopyOutcome.Partial(1), run())
        assertEquals(CopyProblem.FAILED, copy.status.value.problem)
        assertEquals(listOf(good), archivesOf(id))
        assertEquals(good, copied(id).archive)
        storage.store = { _, bytes -> bytes }
        assertEquals(CopyOutcome.Done, run())
        assertNull(copy.status.value.problem)
    }

    @Test
    fun nothingAboutTheServerIsInTheFolder() {
        seed()
        assertTrue(ServerBackup(app, FakeCipher(), server.client).status.value.config.configured)
        run()
        val secrets = listOf(server.url, server.password, "anna", "passwordData", "wifiOnly")
        for (entry in storage.entries.values) {
            val texts = if (entry.name.endsWith(".zip")) unzipped(entry.bytes) else mapOf(entry.name to entry.bytes)
            for ((name, bytes) in texts) for (secret in secrets) {
                assertFalse("$secret in ${entry.name}/$name", bytes.toString(Charsets.ISO_8859_1).contains(secret))
            }
        }
    }

    private fun unzipped(zip: ByteArray): Map<String, ByteArray> = java.util.zip.ZipInputStream(zip.inputStream()).use { input ->
        generateSequence { input.nextEntry }.associate { it.name to input.readBytes() }
    }

    @Test
    fun theFolderExplainsItselfInBothLanguages() {
        notebook("A")
        run()
        val text = storage.entries.getValue("$ownFolder/${TabletCopy.READ_ME}").bytes.decodeToString()
        assertTrue("Hefte aus einer früheren Installation zurückholen" in text)
        assertTrue("Bring back notebooks from an earlier installation" in text)
    }

    @Test
    fun switchedOffNothingIsWrittenAndWhatIsThereStays() {
        val id = notebook("A")
        run()
        runBlocking { copy.setEnabled(false) }
        write(id)
        storage.log.clear()
        assertEquals(CopyOutcome.Skipped, run())
        assertEquals(emptyList<String>(), storage.log)
        assertFalse(copy.status.value.enabled)
        runBlocking { copy.setEnabled(true) }
        assertEquals(CopyOutcome.Done, run())
        assertEquals(2, archivesOf(id).size)
    }
}

package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.settings.backup.ArchiveRestore
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.CopyProblem
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The copy on this tablet when things go wrong: no step of it may cost what is there already. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TabletCopySafetyTest : TabletCopyTestBase() {
    /** The shared storage and the bookkeeping at one moment, to try the same run again and again. */
    private inner class Moment {
        private val files = storage.entries.values.map { FakeSharedFolder.Entry(it.dir, it.name, it.bytes, it.mine, it.time) }
        private val state = context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith("tablet_copy") }.associate { it.name to it.readBytes() }

        fun back() {
            storage.entries.clear()
            files.forEach { storage.entries[it.path] = FakeSharedFolder.Entry(it.dir, it.name, it.bytes, it.mine, it.time) }
            storage.unfinished.clear()
            storage.resetCount()
            storage.failWrite = { null }
            context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith("tablet_copy") }.forEach { it.delete() }
            state.forEach { (name, bytes) -> File(context.noBackupFilesDir, name).writeBytes(bytes) }
            copy = copyOf(app)
        }
    }

    @Test
    fun killedAtAnyStepTheCopyThatWasThereIsStillWholeAndTheNextRunFinishes() {
        val kept = notebook("Bleibt")
        val changed = notebook("Geändert")
        val gone = notebook("Gelöscht")
        run()
        write(changed)
        run()
        pass(1)
        write(changed)
        delete(gone)
        val new = notebook("Neu")
        runBlocking { app.library.createFolder("Mappe") }
        val moment = Moment()
        storage.resetCount()
        assertEquals(CopyOutcome.Done, run())
        val steps = storage.count
        assertTrue("the run has $steps steps", steps >= 10)

        for (step in 0 until steps) {
            moment.back()
            storage.killAt = step
            val killed = runCatching { run() }.exceptionOrNull()
            assertTrue("step $step: $killed", killed is FakeSharedFolder.Killed)

            // What a new installation would find now.
            val found = found().single()
            assertWhole(found)
            val live = found.index.liveDocuments.map { it.id }
            assertTrue("step $step: $live", kept in live && changed in live)
            assertTrue("step $step", found.index.documents.any { it.id == gone })
            assertEquals("step $step", emptyList<String>(), found.backup.lost.map { it.title })

            storage.resetCount()
            copy = copyOf(app)
            assertEquals("after step $step", CopyOutcome.Done, run())
            val index = copyIndex()
            assertEquals(setOf(kept, changed, new), index.liveDocuments.map { it.id }.toSet())
            assertTrue(index.documents.first { it.id == gone }.deleted)
            assertWhole(found().single())
            assertEquals("nothing is left over after step $step", index.archives, storage.entries.values.map { it.name }.filter { it.endsWith(".zip") }.toSet())
            assertTrue(storage.unfinished.isEmpty())
            assertFalse(storage.entries.containsKey("$ownFolder/index.json.part"))
        }
    }

    @Test
    fun killedWhileADamagedArchiveIsMadeAgainOrRoomIsMadeNothingElseIsLost() {
        val (a, b) = listOf(notebook("A"), notebook("B"))
        run()
        write(a)
        write(b)
        run()
        val good = copied(b).archive
        storage.entries.values.first { it.name == copied(a).archive }.let { it.bytes = it.bytes.copyOf().also { bytes -> bytes[200] = (bytes[200] + 1).toByte() } }
        // A week in which the app was only looked at.
        pass(1)
        copyStateFile.writeText(json.encodeToString(copyState.let { it.copy(clock = it.clock.copy(time = it.clock.time + 7 * DAY)) }))
        // Room for one archive only once the older versions are gone.
        storage.used = storage.total - TabletCopy.reserveOf(storage.total) - storage.size
        val moment = Moment()
        storage.resetCount()
        run()
        val steps = storage.count
        assertTrue("$steps", steps > 5)
        for (step in 0 until steps) {
            moment.back()
            storage.killAt = step
            runCatching { run() }
            val found = found().single()
            assertEquals(setOf(a, b), found.index.liveDocuments.map { it.id }.toSet())
            found.source().fetch(true, found.index.documents.first { it.id == b }.versions.first { it.archive == good }, File(context.cacheDir, "b.zip"))
            storage.resetCount()
            storage.used = 0
            copy = copyOf(app)
            assertEquals(CopyOutcome.Done, run())
            assertWhole(found().single())
            storage.used = storage.total - TabletCopy.reserveOf(storage.total) - storage.size
        }
    }

    /**
     * An archive that cannot be read is made again, and may be read again tomorrow: until the new
     * one is in the folder and came back whole, the old one stays, whatever comes in between.
     */
    @Test
    fun anArchiveThatCouldNotBeReadGoesOnlyWhenTheNewOneIsProven() {
        val a = notebook("A")
        notebook("B")
        run()
        val archive = copied(a).archive
        val path = storage.entries.values.first { it.name == archive }.path
        val first = storage.entries.getValue(path)
        copyStateFile.writeText(json.encodeToString(copyState.let { it.copy(clock = it.clock.copy(time = it.clock.time + 7 * DAY)) }))
        val moment = Moment()
        fun badMoment() { storage.failRead = { if (it == path && storage.entries[it]?.bytes === first.bytes) IOException("EIO") else null } }
        fun whole() = storage.entries.values.filter { it.name.startsWith("$a-") }.any { entry ->
            val file = File(context.cacheDir, "whole.zip").apply { writeBytes(entry.bytes) }
            runCatching { ArchiveRestore(app, BackupManager(app)).manifestOf(file) }.getOrNull() != null
        }

        badMoment()
        storage.resetCount()
        assertEquals(CopyOutcome.Done, run())
        val steps = storage.count
        assertEquals("nothing is left over", 1, storage.entries.values.count { it.name.startsWith("$a-") })
        for (step in 0 until steps) {
            moment.back()
            badMoment()
            storage.killAt = step
            runCatching { run() }
            assertTrue("step $step", whole())
            storage.resetCount()
            // The bad moment is over, for the user who needs the copy now as for the next run.
            storage.failRead = { null }
            assertTrue("step $step", a in found().single().index.liveDocuments.map { it.id })
            assertWhole(found().single())
            copy = copyOf(app)
            assertEquals("after step $step", CopyOutcome.Done, run())
            assertWhole(found().single())
        }
        // Nor when no new one can be written at all.
        moment.back()
        badMoment()
        storage.failWrite = { if (it.endsWith(".zip")) IOException("EIO") else null }
        run()
        assertEquals(CopyProblem.FAILED, copy.status.value.problem)
        assertTrue(storage.entries.getValue(path).bytes.contentEquals(first.bytes))
    }

    /**
     * An archive says when it was made, so one that is made again from the same notebook can be some
     * bytes longer or shorter. When the app ends before the index knows, the index has the old size,
     * also of a version that is the previous one by then: the archive is whole all the same.
     */
    @Test
    fun anArchiveThatWasMadeAgainIsNotRefusedForItsSize() {
        val a = notebook("A")
        run()
        val entry = storage.entries.values.first { it.name == copied(a).archive }
        val packed = ByteArrayOutputStream()
        ZipOutputStream(packed).use { out ->
            out.setLevel(Deflater.NO_COMPRESSION)
            ZipInputStream(entry.bytes.inputStream()).use { zip ->
                generateSequence { zip.nextEntry }.forEach { out.putNextEntry(ZipEntry(it.name)); zip.copyTo(out); out.closeEntry() }
            }
        }
        assertTrue(packed.size().toLong() != copied(a).size)
        entry.bytes = packed.toByteArray()
        assertWhole(found().single())

        // Not even most of it is enough, though: nothing that was cut off is taken for whole.
        entry.bytes = packed.toByteArray().copyOf(packed.size() - 30)
        assertTrue(runCatching { assertWhole(found().single()) }.isFailure)
    }

    @Test
    fun aFullStorageAtAnyWriteLeavesTheCopyThatWasThere() {
        val a = notebook("A")
        run()
        write(a)
        notebook("B")
        val moment = Moment()
        storage.log.clear()
        run()
        val writes = storage.log.count { it.startsWith("begin") }
        for (failing in 0 until writes) {
            moment.back()
            var seen = 0
            storage.failWrite = { if (seen++ == failing) IOException("write failed: ENOSPC (No space left on device)") else null }
            run()
            val found = found().single()
            assertWhole(found)
            assertTrue("write $failing", a in found.index.liveDocuments.map { it.id })
            storage.failWrite = { null }
            assertEquals("after write $failing", CopyOutcome.Done, run())
            assertNull(copy.status.value.problem)
        }
    }

    @Test
    fun aTenthOfTheStorageOrTwoGigabytesStayFree() {
        val gb = FakeSharedFolder.GB
        assertEquals(gb * 16 / 10, TabletCopy.reserveOf(16 * gb))
        assertEquals(2 * gb, TabletCopy.reserveOf(20 * gb))
        assertEquals(2 * gb, TabletCopy.reserveOf(512 * gb))

        val id = notebook("A")
        storage.used = storage.total - 2 * gb - 100
        assertEquals(CopyOutcome.Failed(CopyProblem.SPACE), run())
        assertEquals(CopyProblem.SPACE, copy.status.value.problem)
        assertEquals(listOf("A"), copy.status.value.waiting)
        assertEquals(0, archivesOf(id).size)
        assertTrue(storage.space().free >= 2 * gb)

        storage.used = 0
        assertEquals(CopyOutcome.Done, run())
        assertNull(copy.status.value.problem)
    }

    @Test
    fun whenItGetsTightOlderVersionsGoAndNeverTheOnlyCopy() {
        val (a, b, gone) = listOf(notebook("A"), notebook("B"), notebook("Weg"))
        run()
        write(a)
        write(b)
        delete(gone)
        run()
        assertEquals(2, archivesOf(a).size)
        val (currentA, currentB) = listOf(copied(a).archive, copied(b).archive)

        // Other apps fill the tablet.
        storage.used = storage.total - TabletCopy.reserveOf(storage.total) - storage.size + 10
        runBlocking { copy.onAppBackground() }
        assertEquals("one is enough", 3, archivesOf(a).size + archivesOf(b).size)
        storage.used = storage.total - FakeSharedFolder.GB
        runBlocking { copy.onAppBackground() }
        assertEquals(CopyProblem.SPACE, copy.status.value.problem)
        assertEquals(listOf(currentA), archivesOf(a))
        assertEquals(listOf(currentB), archivesOf(b))
        assertEquals("deleted, and the only copy", 1, archivesOf(gone).size)
        assertWhole(found().single())

        write(a)
        run()
        assertEquals("the new version waits, the old one stays", listOf(currentA), archivesOf(a))
        assertEquals(CopyProblem.SPACE, copy.status.value.problem)
    }

    @Test
    fun aFolderThatTheUserDeletedIsMadeAgainCompletely() {
        val id = notebook("A")
        run()
        val old = ownFolder
        storage.entries.clear()
        assertEquals(CopyOutcome.Done, run())
        assertNotEquals(old, ownFolder)
        assertEquals(1, archivesOf(id).size)
        assertWhole(found().single())
    }

    @Test
    fun filesTheAppNoLongerOwnsAreLeftAloneAndANewFolderBegins() {
        notebook("A")
        run()
        val old = ownFolder
        val before = storage.entries.mapValues { it.value.bytes }
        storage.uninstallApp()
        assertEquals(CopyOutcome.Done, run())
        assertNotEquals(old, ownFolder)
        assertEquals(before, storage.entries.filterKeys { it.startsWith(old) }.mapValues { it.value.bytes })
        assertEquals(2, found().size)
    }

    @Test
    fun someFilesTheAppNoLongerOwnsEndInANewFolderToo() {
        val id = notebook("A")
        notebook("B")
        run()
        val old = ownFolder
        storage.entries.values.filter { it.name.startsWith("$id-") }.forEach { it.mine = false }
        run()
        assertEquals(CopyOutcome.Done, run())
        assertNotEquals(old, ownFolder)
        assertEquals(2, copyIndex().documents.size)
        assertTrue(storage.entries.values.any { it.dir.startsWith(old) && it.name.startsWith("$id-") })
    }

    @Test
    fun foreignFilesInTheFolderStay() {
        val id = notebook("A")
        run()
        val foreign = mapOf(
            "$ownFolder/Einkaufsliste.txt" to "Milch",
            "$ownFolder/docs/Foto.zip" to "kein Heft",
            "$ownFolder/docs/fremd-0123456789abcdef01234567.zip" to "sieht nur so aus",
            "Urlaub/bild.jpg" to "Meer",
        )
        foreign.forEach { (path, text) -> storage.put(path, text.toByteArray(), mine = true) }
        repeat(3) { write(id); assertEquals(CopyOutcome.Done, run()) }
        repeat(40) { pass(1) }
        run()
        for ((path, text) in foreign) assertEquals(text, storage.entries.getValue(path).bytes.decodeToString())
        assertEquals(listOf(id), found().single().index.documents.map { it.id })
    }

    @Test
    fun aStorageThatIsNotThereIsToldAndTriedAgain() {
        val id = notebook("A")
        storage.gone = true
        assertEquals(CopyOutcome.Failed(CopyProblem.UNAVAILABLE), run())
        assertEquals(CopyProblem.UNAVAILABLE, copy.status.value.problem)
        assertTrue(runBlocking { copy.earlierCopies() }.isEmpty())
        storage.gone = false
        assertEquals(CopyOutcome.Done, run())
        assertEquals(1, archivesOf(id).size)

        // The permission was taken away again (Android 8 and 9).
        storage.allowed = false
        assertFalse(copyOf(app).status.value.enabled)
        runBlocking { copy.setEnabled(true) }
        assertEquals(CopyOutcome.Failed(CopyProblem.NOT_ALLOWED), run())
        assertFalse(copy.status.value.allowed)
    }

    @Test
    fun anIndexThatIsDamagedOrGoneIsMadeAgainFromTheArchives() {
        val (a, gone) = listOf(notebook("A"), notebook("Weg"))
        notebook("C")
        run()
        delete(gone)
        run()
        for (damage in listOf<() -> Unit>(
            { storage.entries.getValue("$ownFolder/index.json").bytes = ByteArray(50) },
            { storage.entries.remove("$ownFolder/index.json") },
        )) {
            val folder = ownFolder
            damage()
            assertEquals("a new installation finds them all the same", 3, found().single().index.documents.size)
            assertEquals(CopyOutcome.Done, run())
            assertEquals(folder, ownFolder)
            assertFalse(copied(a).deleted)
            assertTrue(copied(gone).deleted)
            assertEquals(1, archivesOf(gone).size)
        }
    }

    @Test
    fun theBookkeepingIsNoBasisForDeletingAnything() {
        val id = notebook("A")
        run()
        write(id)
        run()
        val before = storage.entries.keys.toSet()
        copyStateFile.writeText("{ not json")
        copy = copyOf(app)
        assertEquals(CopyOutcome.Done, run())
        assertTrue("everything that was there is there", storage.entries.keys.containsAll(before))
        assertEquals("in a folder of its own, there is a new copy", 2, found().size)
    }

    @Test
    fun aRestoreDuringARunEndsItAndLosesNothing() {
        val a = notebook("A")
        val older = exportFile()
        write(a)
        notebook("B")
        var restored = false
        storage.onAccess = { path ->
            if (!restored && path.endsWith(".zip")) {
                restored = true
                restoreFile(older)
            }
        }
        assertEquals(CopyOutcome.Interrupted, run())
        val first = storage.entries.values.filter { it.name.endsWith(".zip") }.map { it.name }.toSet()
        assertEquals(1, first.size)
        assertEquals(CopyOutcome.Done, run())
        assertEquals("the copy is the restored library", listOf(a), copyIndex().liveDocuments.map { it.id })
        assertTrue("what the run before wrote is in the index", copyIndex().archives.containsAll(first))
    }

    @Test
    fun aCopyThatIsCutOffWhereTheUserPickedItCostsOneVersionOnly() {
        val a = notebook("A")
        notebook("B")
        run()
        write(a)
        run()
        reinstall("new")
        val picked = storage.asPicked()
        val current = picked.entries.values.first { it.name.startsWith("$a-") && !it.name.contains(picked.entries.values.first { e -> e.name.startsWith("$a-") }.name) }
        current.bytes = current.bytes.copyOf(current.bytes.size / 2)
        val found = runBlocking { copy.copiesBelow(picked)!! }.single()
        assertNull(runBlocking { copy.restoreAll(found, onProgress = {}) })
        assertEquals(2, content().size)
        assertEquals("the version before", 1, strokes(a))
    }

    @Test
    fun anEarlierCopyIsDeletedOnlyWhenTheUserSaysSoAndNeverTheOwn() {
        notebook("Alt")
        run()
        val old = ownFolder
        storage.put("$old/Notiz.txt", "meins".toByteArray(), mine = true)
        device = newDevice("cleared")
        copy = copyOf(app)
        notebook("Neu")
        repeat(40) { pass(1) }
        run()
        val earlier = runBlocking { copy.earlierCopies() }.single()
        assertEquals(old, earlier.dir)
        assertFalse(runBlocking { copy.deleteEarlier(copy.ownCopy()!!) })
        assertTrue(runBlocking { copy.deleteEarlier(earlier) })
        assertEquals(listOf("$old/Notiz.txt"), storage.entries.keys.filter { it.startsWith(old) })
        assertNotNull(runBlocking { copy.ownCopy() })
        assertWhole(found().single())
    }
}

package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.safety.DeletionNotes
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What the copies outside the app (the one on the tablet and the one on the server) conclude when
 * the library loses something: only what the library noted as deleted counts as deleted, and what
 * was rebuilt never pushes out what was there before (`docs/DATA-SAFETY.md`, "How the parts meet").
 */
@RunWith(AndroidJUnit4::class)
class LostLibraryCopiesTest : TabletCopyTestBase() {
    private fun bothRun() {
        assertEquals(CopyOutcome.Done, run())
        assertEquals(SyncOutcome.Done, sync())
    }

    /** Days of use go by; the clock of the copy on the tablet moves by two at most from one run to the next. */
    private fun use(days: Int) = repeat(days / 2) {
        pass(2)
        run()
    }

    /** The notebook is gone, rows and files, and nobody deleted it. */
    private fun lose(docId: String) {
        runBlocking { app.db.documentDao().delete(listOf(docId)) }
        assertTrue(File(app.files.docsRoot, docId).deleteRecursively())
    }

    @Test
    fun oneNotebookThatGotLostIsAskedAboutAndOneThatWasDeletedIsNot() {
        val ids = (1..5).map { notebook("Heft $it") }
        bothRun()
        lose(ids[0])
        delete(ids[1])
        bothRun()
        assertEquals(1, copy.status.value.missing)
        assertEquals(1, backup.status.value.missing)
        for (entry in listOf<(String) -> RemoteDocument>(::copied, ::entry)) {
            assertFalse("lost, not deleted", entry(ids[0]).deleted)
            assertTrue("deleted on purpose", entry(ids[1]).deleted)
        }

        // However long nobody answers, both copies keep the lost one; the deleted one leaves in time.
        use(days = 40)
        write(ids[2])
        bothRun()
        assertEquals(1, archivesOf(ids[0]).size)
        assertTrue(server.files.containsKey("$root/docs/${entry(ids[0]).archive}"))
        assertTrue(archivesOf(ids[1]).isEmpty())
        assertTrue(index().documents.none { it.id == ids[1] })

        runBlocking { copy.confirmMissing() }
        backup.confirmMissing()
        bothRun()
        assertTrue(copied(ids[0]).deleted)
        assertTrue(entry(ids[0]).deleted)
    }

    /** Notes that cannot be read any more say nothing: then every notebook that is gone is asked about. */
    @Test
    fun withoutItsNotesTheLibraryAsksInsteadOfDeleting() {
        val ids = (1..4).map { notebook("Heft $it") }
        bothRun()
        delete(ids[0])
        File(app.files.docsRoot, DeletionNotes.FILE_NAME).writeText("{")
        bothRun()
        assertEquals(1, copy.status.value.missing)
        assertEquals(1, backup.status.value.missing)
        assertFalse(copied(ids[0]).deleted)
        assertFalse(entry(ids[0]).deleted)
    }

    @Test
    fun whatWasRebuiltFromBareFilesStandsBesideTheVersionsBefore() {
        val ids = (1..3).map { notebook("Heft $it", pages = 2) }
        bothRun()
        val here = ids.associateWith { copied(it).archive }
        val there = ids.associateWith { entry(it).archive }
        val shelfHere = copyIndex().library.archive
        val shelfThere = index().library.archive
        // The database and everything that described the notebooks is lost, their pages are not.
        app.files.docsRoot.listFiles().orEmpty().forEach { File(it, DocumentFiles.DESCRIPTION).delete() }
        app.files.libraryDescriptionFile.delete()
        device.fresh()
        copy = copyOf(app)

        repeat(3) { round ->
            bothRun()
            assertEquals(0, copy.status.value.missing)
            assertEquals(0, backup.status.value.missing)
            for (id in ids) {
                assertFalse(copied(id).deleted)
                assertFalse(entry(id).deleted)
                assertNotEquals(here[id], copied(id).archive)
                assertTrue("round $round", copied(id).kept.any { it.archive == here[id] })
                assertTrue("round $round", entry(id).kept.any { it.archive == there[id] })
            }
            assertTrue(copyIndex().library.kept.any { it.archive == shelfHere } || copyIndex().library.archive == shelfHere)
            assertTrue(index().library.kept.any { it.archive == shelfThere } || index().library.archive == shelfThere)
            ids.forEach { write(it) }
            use(days = 8)
        }
        // Once the user had a month to notice, the versions before leave like all others.
        use(days = 34)
        ids.forEach { write(it) }
        bothRun()
        for (id in ids) {
            assertTrue(copied(id).kept.isEmpty())
            assertTrue(entry(id).kept.isEmpty())
        }
    }

    /** The database is lost and cannot be rebuilt right now: neither copy looks at such a library. */
    @Test
    fun aLibraryThatCouldNotBeRebuiltIsNeitherCopiedNorSynced() {
        repeat(3) { notebook("Heft $it") }
        bothRun()
        val before = storage.entries.mapValues { it.value.bytes }
        val remote = server.files.toMap()
        val docs = app.files.docsRoot
        val aside = File(docs.parentFile, "aside")
        assertTrue(docs.renameTo(aside))
        docs.writeText("the folder cannot be listed")
        device.fresh()
        copy = copyOf(app)
        assertEquals(CopyOutcome.Interrupted, run())
        assertEquals(SyncOutcome.Busy, sync())
        assertEquals(before, storage.entries.mapValues { it.value.bytes })
        assertEquals(remote.keys, server.files.keys)
        remote.forEach { (name, bytes) -> assertArrayEquals(name, bytes, server.files.getValue(name)) }

        assertTrue(docs.delete() && aside.renameTo(docs))
        bothRun()
        assertEquals(3, copyIndex().liveDocuments.size)
        assertEquals(3, index().liveDocuments.size)
    }
}

package de.finnbusse.betternotes.feature.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.endAll
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.usedFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryViewModelTest {
    private lateinit var app: AppContainer
    private val models = ArrayList<LibraryViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = testContainer()
    }

    @After
    fun tearDown() {
        endAll(models)
        Dispatchers.resetMain()
        app.db.close()
    }

    private suspend fun awaitUntil(condition: suspend () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
    }

    private suspend fun LibraryViewModel.nextEvent(): LibraryEvent = withTimeout(10_000) { events.first() }

    @Test
    fun trashReportsAnUndoableEvent() = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Analysis")
        val vm = LibraryViewModel(app).also(models::add)
        vm.trash(listOf(doc.id))
        assertEquals(LibraryEvent.Trashed(listOf(doc.id)), vm.nextEvent())
        assertNotNull(app.library.getDocument(doc.id)?.trashedAt)

        vm.restore(listOf(doc.id), announce = false)
        awaitUntil { app.library.getDocument(doc.id)?.trashedAt == null }
        val data = withTimeout(10_000) { vm.data.first { it.loaded && it.documents.size == 1 } }
        assertTrue(data.trash.isEmpty())
    }

    @Test
    fun expiredTrashIsRemovedWhenTheLibraryOpens() = runBlocking {
        val day = 24 * 60 * 60 * 1000L
        val now = 1_000 * day
        val old = app.library.createDocument(DocumentType.NOTEBOOK, "Alt")
        val recent = app.library.createDocument(DocumentType.NOTEBOOK, "Neu")
        app.library.trashDocuments(listOf(old.id, recent.id))
        app.library.updateDocument(app.library.getDocument(old.id)!!.copy(trashedAt = now - 31 * day))
        app.library.updateDocument(app.library.getDocument(recent.id)!!.copy(trashedAt = now - 29 * day))
        app.usedFor(days = 32)

        LibraryViewModel(app, now = { now }).also(models::add)
        awaitUntil { app.library.getDocument(old.id) == null }
        assertNotNull(app.library.getDocument(recent.id))
    }

    /** A tablet whose date jumped by two years: nothing in the trash is overdue because of that. */
    @Test
    fun aWrongDateDoesNotEmptyTheTrash() = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Chemie")
        val page = app.pages.addPage(doc.id)
        RealInk.fill(app, doc.id, page.id)
        val old = app.library.createDocument(DocumentType.NOTEBOOK, "Alt")
        app.pages.deletePages(doc.id, listOf(page.id))
        app.library.trashDocuments(listOf(old.id))
        app.trash.clock.observe()

        val vm = LibraryViewModel(app, now = { System.currentTimeMillis() + 730L * 24 * 60 * 60 * 1000 }).also(models::add)
        val data = withTimeout(10_000) { vm.data.first { it.loaded && it.deleted.isNotEmpty() } }
        delay(300)
        assertNotNull(app.library.getDocument(old.id))
        assertEquals(listOf(page.id), app.trash.items.value.map { it.id })
        assertTrue("the time left counts what has really passed", vm.trashAge(data.deleted.single().deletedAt, vm.nowForTest()) < 60_000)
    }

    /** The first start after an update, with a date that is years ahead: the date alone empties nothing. */
    @Test
    fun theFirstLookAtTheTrashDeletesNothing() = runBlocking {
        val old = app.library.createDocument(DocumentType.NOTEBOOK, "Alt")
        app.library.trashDocuments(listOf(old.id))
        LibraryViewModel(app, now = { System.currentTimeMillis() + 730L * 24 * 60 * 60 * 1000 }).also(models::add)
        delay(500)
        assertNotNull(app.library.getDocument(old.id)?.trashedAt)
    }

    private fun LibraryViewModel.nowForTest() = System.currentTimeMillis() + 730L * 24 * 60 * 60 * 1000

    @Test
    fun aWrongDateEmptiesNothingFromTheTrash() = runBlocking {
        val day = 24 * 60 * 60 * 1000L
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Analysis")
        app.library.trashDocuments(listOf(doc.id))
        // The date says a year has passed; the tablet has been on for a moment since.
        app.trash.clock.observe()
        val date = System.currentTimeMillis() + 365 * day

        val vm = LibraryViewModel(app, now = { date }).also(models::add)
        val data = withTimeout(10_000) { vm.data.first { it.loaded } }
        assertEquals(listOf(doc.id), data.trash.map { it.id })
        assertEquals("the days that are shown are the real ones", 0, vm.trashAge(data.trash.single().trashedAt!!, date) / day)
        delay(200)
        assertNotNull(app.library.getDocument(doc.id))
    }

    @Test
    fun tagsAreAssignedToAndRemovedFromAllDocuments() = runBlocking {
        val a = app.library.createDocument(DocumentType.NOTEBOOK, "A")
        val b = app.library.createDocument(DocumentType.PDF, "B")
        val tag = app.library.createTag("Klausur", 2)
        val other = app.library.createTag("Idee", 1)
        app.library.setDocumentTags(a.id, listOf(other.id))
        val vm = LibraryViewModel(app).also(models::add)
        withTimeout(10_000) { vm.data.first { it.loaded && it.tagsOf(a.id).size == 1 } }

        vm.setTagAssigned(listOf(a.id, b.id), tag.id, true)
        val assigned = withTimeout(10_000) { vm.data.first { it.tagsOf(a.id).size == 2 && it.tagsOf(b.id).size == 1 } }
        assertEquals(setOf("Idee", "Klausur"), assigned.tagsOf(a.id).map { it.name }.toSet())

        vm.setTagAssigned(listOf(a.id, b.id), tag.id, false)
        val removed = withTimeout(10_000) { vm.data.first { it.tagsOf(b.id).isEmpty() && it.tagsOf(a.id).size == 1 } }
        assertEquals(listOf("Idee"), removed.tagsOf(a.id).map { it.name })
    }

    @Test
    fun deletingAFolderTrashesItsDocumentsAndSaysSo() = runBlocking {
        val uni = app.library.createFolder("Uni")
        val math = app.library.createFolder("Mathe", uni.id)
        val inside = app.library.createDocument(DocumentType.NOTEBOOK, "Skript", math.id)
        val outside = app.library.createDocument(DocumentType.NOTEBOOK, "Frei")
        val vm = LibraryViewModel(app).also(models::add)
        withTimeout(10_000) { vm.data.first { it.loaded && it.documents.size == 2 && it.folders.size == 2 } }

        vm.deleteFolder(uni)
        assertEquals(LibraryEvent.FolderDeleted("Uni", 1), vm.nextEvent())
        assertNotNull(app.library.getDocument(inside.id)?.trashedAt)
        assertNull(app.library.getDocument(outside.id)?.trashedAt)
        assertNull(app.library.getFolder(math.id))
    }

    @Test
    fun aNotebookWhosePaperCannotBeHadIsNotMadeAndThatIsSaid() = runBlocking {
        val vm = LibraryViewModel(app).also(models::add)
        var failed = false
        vm.createNotebook("Heft", null, OwnSheet("ab12", 0, 420f, 595f).spec(), 0, onFailed = { failed = true }) { throw AssertionError("made without its paper") }
        assertEquals(LibraryEvent.NotCreated, vm.nextEvent())
        awaitUntil { failed }
        assertEquals(emptyList<String>(), vm.data.value.documents.map { it.title })
    }

    @Test
    fun duplicatesGetACopyTitleAndWhiteboardsAnInfinitePage() = runBlocking {
        val vm = LibraryViewModel(app).also(models::add)
        var boardId: String? = null
        vm.createWhiteboard("Ideen", null, vm.defaultSpec(DocumentType.WHITEBOARD), 9) { boardId = it }
        awaitUntil { boardId != null }
        val page = app.pages.getFirstPage(boardId!!)!!
        assertTrue(page.isInfinite)
        assertEquals(PaperTemplate.DOTTED, page.template)

        vm.duplicate(listOf(boardId!!)) { "$it (Kopie)" }
        assertEquals(LibraryEvent.Duplicated(1), vm.nextEvent())
        val titles = withTimeout(10_000) { vm.data.first { it.documents.size == 2 } }.documents.map { it.title }.toSet()
        assertEquals(setOf("Ideen", "Ideen (Kopie)"), titles)
    }

    @Test
    fun movingFromTheSheetCanBeUndoneAndReportsOnlyWhatMoved() = runBlocking {
        val uni = app.library.createFolder("Uni")
        val inside = app.library.createDocument(DocumentType.NOTEBOOK, "Schon da", uni.id)
        val loose = app.library.createDocument(DocumentType.NOTEBOOK, "Lose")
        val vm = LibraryViewModel(app).also(models::add)
        vm.moveDocuments(listOf(inside.id, loose.id), uni.id)
        val moved = vm.nextEvent() as LibraryEvent.Moved
        assertEquals(LibraryEvent.Moved(1, "Uni", undo = mapOf(loose.id to null)), moved)
        vm.undoMove(moved.undo!!)
        awaitUntil { app.library.getDocument(loose.id)?.folderId == null }
        assertEquals(uni.id, app.library.getDocument(inside.id)?.folderId)
    }

    @Test
    fun aMovedFolderSaysWhereItWentAndComesBack() = runBlocking {
        val uni = app.library.createFolder("Uni")
        val mathe = app.library.createFolder("Mathe")
        val vm = LibraryViewModel(app).also(models::add)
        // Two moves at once would run side by side, and the last one to be done would count.
        vm.moveFolder(mathe.id, null).join()
        vm.moveFolder(mathe.id, uni.id)
        // Moving it to where it is already says nothing.
        assertEquals(LibraryEvent.FolderMoved(mathe.id, "Mathe", "Uni", from = null), vm.nextEvent())
        assertEquals(uni.id, app.library.getFolder(mathe.id)?.parentId)
        vm.moveFolder(mathe.id, null, announce = false)
        awaitUntil { app.library.getFolder(mathe.id)?.parentId == null }
    }
}

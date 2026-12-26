package de.finnbusse.betternotes.feature.library

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.testing.endAll
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryDragTest {
    private fun doc(id: String, folder: String?) = DocumentEntity(id, folder, DocumentType.NOTEBOOK, "T$id", 0, 0, 0, null)

    private val docs = listOf(doc("a", null), doc("b", "math"), doc("c", "math"), doc("d", "bio"))

    private fun target(folderId: String?, rect: Rect) = DropTarget(Any(), folderId).apply { bounds = rect }

    @Test
    fun aDragCarriesTheSelectionOnlyWhenItStartsOnASelectedDocument() {
        assertEquals(setOf("a"), DragLogic.idsToDrag("a", selecting = false, selected = setOf("b")))
        assertEquals(setOf("a"), DragLogic.idsToDrag("a", selecting = true, selected = setOf("b", "c")))
        assertEquals(setOf("b", "c"), DragLogic.idsToDrag("b", selecting = true, selected = setOf("b", "c")))

        val single = DragLogic.payload("a", false, emptySet(), docs)
        assertEquals(DragPayload(setOf("a"), setOf(null), listOf(docs[0])), single)
        val many = DragLogic.payload("b", true, setOf("b", "d"), docs)
        assertEquals(setOf("b", "d"), many.ids)
        assertEquals(setOf("math", "bio"), many.sourceFolders)
        assertEquals("the one under the finger lies on top", listOf("d", "b"), DragLogic.payload("d", true, setOf("b", "d"), docs).documents.map { it.id })
    }

    @Test
    fun hitTestPicksTheInnermostAcceptingTarget() {
        val payload = DragLogic.payload("a", false, emptySet(), docs)
        val targets = listOf(
            target("uni", Rect(0f, 0f, 200f, 200f)),
            target("math", Rect(10f, 10f, 100f, 60f)),
            target("bio", Rect(300f, 0f, 400f, 50f)),
        )
        assertEquals("math", DragLogic.hitTest(targets, Offset(20f, 20f), payload)?.folderId)
        assertEquals("uni", DragLogic.hitTest(targets, Offset(150f, 150f), payload)?.folderId)
        assertEquals("bio", DragLogic.hitTest(targets, Offset(350f, 10f), payload)?.folderId)
        assertNull(DragLogic.hitTest(targets, Offset(250f, 10f), payload))
        // Documents that are all in "math" already: hovering math does nothing, its parent takes it.
        val fromMath = DragLogic.payload("b", true, setOf("b", "c"), docs)
        assertFalse(DragLogic.accepts(fromMath, "math"))
        assertEquals("uni", DragLogic.hitTest(targets, Offset(20f, 20f), fromMath)?.folderId)
    }

    @Test
    fun aFolderGoesIntoOthersButNeverIntoItself() {
        fun folder(id: String, parent: String?) = FolderEntity(id, parent, "F$id", 0, 0, 0)
        val folders = listOf(folder("uni", null), folder("math", "uni"), folder("algebra", "math"), folder("bio", null))
        val math = DragLogic.payload(folders[1], folders)
        assertEquals(folders[1], math.folder)
        assertTrue(DragLogic.accepts(math, "bio"))
        assertTrue("out of all folders", DragLogic.accepts(math, null))
        assertFalse("where it is already", DragLogic.accepts(math, "uni"))
        assertFalse(DragLogic.accepts(math, "math"))
        assertFalse(DragLogic.accepts(math, "algebra"))
        // The top level is a target like any other, but not for what lies there already.
        val root = listOf(target(null, Rect(0f, 0f, 50f, 50f)))
        assertEquals(root[0], DragLogic.hitTest(root, Offset(5f, 5f), math))
        assertNull(DragLogic.hitTest(root, Offset(5f, 5f), DragLogic.payload(folders[0], folders)))
    }

    @Test
    fun aListGoesOnNearItsEndsOnly() {
        val list = Rect(100f, 100f, 500f, 900f)
        assertEquals(0f, DragLogic.edgeSpeed(Offset(300f, 500f), list, 80f))
        assertEquals(-0.5f, DragLogic.edgeSpeed(Offset(300f, 140f), list, 80f))
        assertEquals(0.5f, DragLogic.edgeSpeed(Offset(300f, 860f), list, 80f))
        assertEquals("beyond the end it is not faster", 1f, DragLogic.edgeSpeed(Offset(300f, 1000f), list, 80f))
        assertEquals("over the navigation beside it nothing moves", 0f, DragLogic.edgeSpeed(Offset(50f, 860f), list, 80f))
    }

    @Test
    fun movesSkipDocumentsAlreadyThereAndUndoRestoresEachFolder() {
        val moves = DragLogic.moves(listOf("a", "b", "d"), docs, "bio")
        assertEquals(mapOf("a" to null, "b" to "math"), moves)
        assertEquals(mapOf(null to listOf("a"), "math" to listOf("b")), DragLogic.undo(moves))
    }

    @Test
    fun stateTracksHoverAndDropsOnRelease() {
        val drops = ArrayList<Pair<Set<String>, String?>>()
        var ticks = 0
        val state = LibraryDragState(onDrop = { p, f -> drops += p.ids to f }, onEnterTarget = { ticks++ })
        val math = target("math", Rect(100f, 100f, 200f, 150f))
        state.register(math)
        state.start(DragLogic.payload("a", false, emptySet(), docs), Offset(10f, 10f))
        assertNull(state.hovered)
        state.moveBy(Offset(100f, 100f))
        assertEquals("math", state.hovered?.folderId)
        state.moveBy(Offset(10f, 0f))
        assertEquals(1, ticks)
        state.end()
        assertEquals(listOf(setOf("a") to "math"), drops)
        assertNull(state.payload)

        // Released outside any target: nothing happens.
        state.start(DragLogic.payload("a", false, emptySet(), docs), Offset(0f, 0f))
        state.moveBy(Offset(500f, 500f))
        state.end()
        assertEquals(1, drops.size)

        // A target that leaves the composition stops being hovered.
        state.start(DragLogic.payload("a", false, emptySet(), docs), Offset(150f, 120f))
        assertEquals("math", state.hovered?.folderId)
        state.unregister(math)
        assertNull(state.hovered)
        state.cancel()
    }

    @Test
    fun whatWasLetGoIsDoneAndOnlyItsPictureIsStillOnItsWay() {
        var drops = 0
        var landed = 0
        val ended = ArrayList<String>()
        val state = LibraryDragState(onDrop = { _, _ -> drops++ }, onLanded = { landed++ })
        state.register(target("math", Rect(100f, 100f, 200f, 150f)))
        assertTrue(state.start(DragLogic.payload("a", false, emptySet(), docs), Offset(150f, 120f)) { ended += "a" })
        assertFalse("one thing at a time", state.start(DragLogic.payload("d", false, emptySet(), docs), Offset(150f, 120f)))
        state.end(Offset(0f, 900f))
        assertEquals(1, drops)
        assertNull("the finger holds nothing", state.payload)
        val first = state.carried!!
        assertTrue("the folder stays open for it", state.isOver("math"))
        assertTrue(state.isAway("a"))
        assertEquals(emptyList<String>(), ended)

        // The next one is taken before the first is there.
        assertTrue(state.start(DragLogic.payload("d", false, emptySet(), docs), Offset(0f, 0f)) { ended += "d" })
        assertEquals(listOf("a"), ended)
        state.finish(first)
        assertEquals("what is over does not end what is held", setOf("d"), state.payload?.ids)
        state.end()
        val second = state.carried!!
        assertFalse(state.isOver("math"))
        state.arrive(second)
        assertFalse("its card is itself again", state.isAway("d"))
        state.finish(second)
        assertNull(state.carried)
        assertEquals(listOf("a", "d"), ended)
        assertEquals("only a folder takes something", 0, landed)

        state.start(DragLogic.payload("a", false, emptySet(), docs), Offset(150f, 120f))
        state.end()
        repeat(2) { state.arrive(state.carried!!) }
        assertEquals(1, landed)
        assertFalse("and closes over it", state.isOver("math"))
    }

    @Test
    fun droppingMovesWithUndo() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app = testContainer()
        val vm = LibraryViewModel(app)
        try {
            val folder = app.library.createFolder("Mathe")
            val a = app.library.createDocument(DocumentType.NOTEBOOK, "A")
            val b = app.library.createDocument(DocumentType.NOTEBOOK, "B", folderId = folder.id)
            vm.drop(DragPayload(setOf(a.id, b.id), setOf(null, folder.id)), folder.id)
            val event = withTimeout(10_000) { vm.events.first() } as LibraryEvent.Moved
            assertEquals(1, event.count)
            assertEquals("Mathe", event.folderName)
            assertEquals(mapOf(a.id to null), event.undo)
            assertEquals(folder.id, app.library.getDocument(a.id)?.folderId)

            vm.undoMove(event.undo!!)
            withTimeout(10_000) { while (app.library.getDocument(a.id)?.folderId != null) delay(10) }
            assertEquals(folder.id, app.library.getDocument(b.id)?.folderId)
            assertTrue(app.library.observeDocumentsInFolder(null).first().any { it.id == a.id })
        } finally {
            endAll(listOf(vm))
            Dispatchers.resetMain()
            app.db.close()
        }
    }

    /** Not only what was dragged: a selection moved with the sheet comes from folders nobody remembers either. */
    @Test
    fun movingWithTheSheetCanBeTakenBack() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app = testContainer()
        val vm = LibraryViewModel(app)
        try {
            val folder = app.library.createFolder("Mathe")
            val a = app.library.createDocument(DocumentType.NOTEBOOK, "A")
            val b = app.library.createDocument(DocumentType.NOTEBOOK, "B", folderId = folder.id)
            vm.moveDocuments(listOf(a.id, b.id), null)
            val event = withTimeout(10_000) { vm.events.first() } as LibraryEvent.Moved
            assertEquals(1, event.count)
            assertNull(event.folderName)
            assertEquals(mapOf(b.id to folder.id), event.undo)
            vm.undoMove(event.undo!!)
            withTimeout(10_000) { while (app.library.getDocument(b.id)?.folderId != folder.id) delay(10) }
        } finally {
            endAll(listOf(vm))
            Dispatchers.resetMain()
            app.db.close()
        }
    }
}

package de.finnbusse.betternotes.feature.editor.canvas

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.PageDeletion
import de.finnbusse.betternotes.core.data.safety.ArrivalNotes
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Something else happens while a selection hangs on the finger, or while it is on its way: everything is there once, and seen once. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SelectionMeanwhileE2ETest : SelectionPages() {
    /** A letter N, 60 x 50 pt. */
    private fun write(l: Float, t: Float, index: Int = 0) = h.stroke(trace(l, t + 50f, l, t, l + 60f, t + 50f, l + 60f, t), index = index)

    /** A letter on the first page, which is selected; the frame of a selection is no ink here. */
    private fun openWithInk(pages: Int, more: () -> Unit = {}) {
        open(pages)
        tools { it.withPen(PenConfig(black, 5f)) }
        c.colors = c.colors.copy(inkOnLight = 0xFF3030FF.toInt(), ink = 0xFF3030FF.toInt())
        lookBetween()
        write(200f, 700f)
        more()
        lasso()
        h.advance(20_000)
        select()
        screen()
    }

    /** The dark pixels of a letter; its picture on the finger is a little softer than the tiles. */
    private fun inkAt(l: Float, t: Float, index: Int) = h.countPixels(shot(), l - 4f, t - 4f, l + 64f, t + 54f, index, ::isDark)

    /** Every tile is drawn anew: nothing old was left in one of them. */
    private fun assertTilesAreRight(message: String) {
        sel.clear()
        rest()
        val was = dark()
        for (ps in c.slots) c.tiles.invalidate(ps.slot, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        c.invalidate()
        rest()
        assertEquals("$message: what the tiles show", dark().toFloat(), was.toFloat(), 40f)
    }

    // ------------------------------------------------------------------ on the finger

    /** The letter is pulled over the next page, [what] happens there, and the finger goes if it has not [gone]. [left] is how much there is in the end. */
    private fun meanwhile(left: Int = 1, gone: Boolean = false, what: () -> Unit) {
        openWithInk(3)
        take()
        pullTo(1, 300f, 200f)
        h.advance(50)
        what()
        h.advance(30)
        if (!gone) h.lift()
        rest()
        h.advance(1_000)
        assertEquals("${counts()}", left, counts().sum())
        assertFalse("nothing hangs on the finger any more", travel.isSeen || travel.isOn || sel.transforming || c.isDrawing.value)
        assertTilesAreRight("in the end")
    }

    @Test
    fun thePenComesNear() = meanwhile { h.hover(h.sx(100f, 1), h.sy(100f, 1)) }

    @Test
    fun thePenTouchesThePage() = meanwhile {
        h.press(h.sx(80f, 1), h.sy(60f, 1), PointerKind.STYLUS, id = 1)
        h.advance(30)
        h.slide(h.sx(90f, 1), h.sy(65f, 1), id = 1)
        h.advance(30)
        h.lift(1)
    }

    @Test
    fun thePenWrites() = meanwhile(left = 2) {
        tools { it.copy(active = Tool.PEN) }
        h.press(h.sx(80f, 1), h.sy(60f, 1), PointerKind.STYLUS, id = 1)
        for (i in 1..12) {
            h.advance(8)
            h.slide(h.sx(80f + 8 * i, 1), h.sy(60f, 1), id = 1)
        }
        h.advance(100)
        h.lift(1)
    }

    @Test
    fun aSecondFinger() = meanwhile {
        h.press(h.sx(80f, 1), h.sy(60f, 1), id = 1)
        h.advance(50)
        h.slide(h.sx(120f, 1), h.sy(160f, 1), id = 1)
        h.advance(50)
        h.lift(1)
    }

    @Test
    fun theSystemTakesTheFinger() = meanwhile(gone = true) { h.cancel() }

    @Test
    fun anotherTool() = meanwhile { tools { it.copy(active = Tool.ERASER) } }

    @Test
    fun undoIsPressed() = meanwhile(left = 0) { c.undo() }

    @Test
    fun undoAndRedoArePressed() = meanwhile {
        c.undo()
        h.advance(30)
        c.redo()
    }

    @Test
    fun itIsDeleted() = meanwhile(left = 0) { c.deleteSelection() }

    @Test
    fun itIsDuplicated() = meanwhile(left = 2) { c.duplicateSelection() }

    @Test
    fun allIsSelected() = meanwhile { c.selectAllOnCurrentPage() }

    @Test
    fun itGetsAnotherColour() = meanwhile { c.recolorSelection(0xFF101010.toInt()) }

    @Test
    fun aPageComesInFront() = meanwhile {
        runBlocking { app.pages.addPage(docId, position = 0, spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE)) }
        waitUntil(message = "it is there") { h.advance(16); c.slots.size == 4 }
    }

    @Test
    fun thePagesChangePlaces() = meanwhile {
        val first = h.slot(0).id
        runBlocking { app.pages.movePage(docId, 0, 2) }
        waitUntil(message = "they have") { h.advance(16); h.slot(2).id == first }
    }

    @Test
    fun theTabletIsTurned() = meanwhile { h.resize(800, 1280) }

    @Test
    fun thePagesAreScrolledSidewaysFromNowOn() = meanwhile {
        runBlocking { app.library.setScrollMode(docId, ScrollMode.HORIZONTAL) }
        h.advance(200)
    }

    @Test
    fun theNotebookIsOnlyRead() = meanwhile { c.readOnly = true }

    // ------------------------------------------------------------------ on its way

    /** It could not be written and is where it was. Something else was selected by then, and nothing is flown there; it is seen all the same. */
    @Test
    fun whatCannotBeWrittenIsSeenWhateverIsSelectedByThen() {
        openWithInk(2) { write(100f, 60f, index = 1) }
        val was = inkAt(200f, 700f, 0)
        assertTrue("$was px", was > 300)
        runBlocking { app.pageStore.flushAll() }
        take()
        pullTo(1, 300f, 300f)
        // where the note of what is between two pages goes there is no room for a file
        File(note, "in the way").mkdirs()
        h.lift()
        lassoTheOther()
        rest()
        note.deleteRecursively()
        assertEquals("nothing went", listOf(1, 1), counts())
        assertSame("what was selected stays so", h.slot(1), sel.slot)
        assertEquals("it is seen", was.toFloat(), inkAt(200f, 700f, 0).toFloat(), was * 0.12f)
        assertEquals("and not selected", 0, NativeEngine.selectionIds(h.handle).size)
        assertTilesAreRight("afterwards")
        // and it can be pulled again
        select()
        take()
        pullTo(1, 300f, 300f)
        drop()
        assertEquals(listOf(0, 2), counts())
    }

    /** Around the letter in the upper left corner of the second page. */
    private fun lassoTheOther() {
        h.stroke(trace(80f, 40f, 180f, 40f, 180f, 130f, 80f, 130f, 80f, 40f), index = 1)
        assertSame(h.slot(1), sel.slot)
        assertEquals(1, sel.count)
    }

    /** What the hand has selected on the page meanwhile is what the frame, the bar and the delete key mean. */
    @Test
    fun whatIsSelectedWhereItLandsStaysSelected() {
        openWithInk(2) { write(100f, 60f, index = 1) }
        val there = h.slot(1).engine!!.handle
        val other = NativeEngine.elementIds(there).single()
        val ink = inkAt(100f, 60f, 1)
        take()
        pullTo(1, 300f, 300f)
        h.lift()
        lassoTheOther()
        rest()
        assertEquals(listOf(0, 2), counts())
        assertEquals("the engine has the same one selected", listOf(other), NativeEngine.selectionIds(there).toList())
        assertEquals("the frame is around it", 100f - 2.5f, sel.bounds[0], 0.6f)
        assertEquals("it is seen", ink.toFloat(), inkAt(100f, 60f, 1).toFloat(), ink * 0.12f)
        assertEquals("and so is what has come", ink.toFloat(), inkAt(270f, 275f, 1).toFloat(), ink * 0.12f)
        c.deleteSelection()
        rest()
        assertFalse("the one with the frame went", other in NativeEngine.elementIds(there))
        assertEquals(listOf(0, 1), counts())
        assertTilesAreRight("afterwards")
        undo()
        undo()
        assertEquals("two steps", listOf(1, 1), counts())
    }

    /** The hand is on the page it was taken from already: what it has now goes with it like anything else, and nothing of it stays behind. */
    @Test
    fun whatIsSelectedWhereItCameFromIsLifted() {
        openWithInk(2) { write(350f, 700f) }
        val (first, other) = NativeEngine.elementIds(h.handle).toList()
        select(first)
        val ink = inkAt(350f, 700f, 0)
        take()
        pullTo(1, 300f, 300f)
        h.lift()
        select(other)
        rest()
        assertEquals(listOf(1, 1), counts())
        assertSame(h.slot(0), sel.slot)
        assertEquals(listOf(other), NativeEngine.selectionIds(h.handle).toList())
        h.advance(500)
        assertEquals("it is seen once", ink.toFloat(), inkAt(350f, 700f, 0).toFloat(), ink * 0.12f)
        take()
        pull(x, y - 160f)
        assertEquals("where it was there is nothing of it", 0, inkAt(350f, 700f, 0))
        drop()
        assertTilesAreRight("afterwards")
    }

    // ------------------------------------------------------------------ pages that go

    /**
     * Deletes the page [id] as the app does: the main thread goes on meanwhile. A selection that is
     * on its way looks there where its page is, and that waits for a deletion and the other way round.
     */
    private fun delete(id: String): PageDeletion {
        val deletion = c.scope.async { app.pages.deletePages(docId, listOf(id)) }
        waitUntil(message = "it is deleted") { deletion.isCompleted }
        return runBlocking { deletion.await() }
    }

    /** The page it is over is deleted; [then] says whether the finger goes before that, and how long before (ms). */
    private fun targetIsDeleted(then: Long?) {
        openWithInk(2)
        take()
        pullTo(1, 300f, 300f)
        h.advance(200)
        val gone = h.slot(1).id
        if (then != null) {
            h.lift()
            val end = System.currentTimeMillis() + then
            while (System.currentTimeMillis() < end) h.idle()
        }
        delete(gone)
        waitUntil(message = "it is gone") { h.advance(16); c.slots.size == 1 }
        if (then == null) {
            h.advance(50)
            h.lift()
        }
        rest()
        // it was on the page already, and is gone with that: undo has it back
        if (counts().single() == 0) undo()
        assertEquals("it is there", 1, counts().single())
        assertFalse("the line around the page is gone as well", travel.isSeen)
        assertTilesAreRight("afterwards")
    }

    @Test
    fun thePageIsDeletedUnderIt() = targetIsDeleted(null)

    @Test
    fun thePageIsDeletedAsItIsLetGo() = targetIsDeleted(0)

    @Test
    fun thePageIsDeletedALittleLater() = targetIsDeleted(6)

    @Test
    fun thePageIsDeletedLater() = targetIsDeleted(24)

    /** The page it is taken from goes while it is in the hand, and comes back. */
    @Test
    fun thePageItComesFromIsDeleted() {
        openWithInk(2)
        take()
        pullTo(1, 300f, 300f)
        val deletion = delete(h.slot(0).id)
        waitUntil(message = "it is gone") { h.advance(16); c.slots.size == 1 }
        h.slide(x + 5f, y)
        h.advance(50)
        h.lift()
        rest()
        assertEquals("nothing came", listOf(0), counts())
        runBlocking { app.pages.restorePages(deletion) }
        waitUntil(message = "it is back") { h.advance(16); c.slots.size == 2 }
        rest()
        assertEquals(listOf(1, 0), counts())
    }

    private val note by lazy { File(app.files.pageFile(docId, "page").parentFile!!.parentFile!!.parentFile!!, ArrivalNotes.FILE_NAME) }

    /** The canvas goes away a moment after it was let go. What is on the disk in the end counts. */
    private fun closed(after: Long) {
        openWithInk(2)
        val pages = c.slots.map { it.id }
        take()
        pullTo(1, 300f, 300f)
        h.lift()
        val end = System.currentTimeMillis() + after
        while (System.currentTimeMillis() < end) h.idle()
        h.close()
        harness = null
        // whoever moves it goes on without the canvas
        waitUntil(message = "nothing is between two pages") { shadowOf(Looper.getMainLooper()).idle(); !app.pageStore.isOpen(pages[0]) && !app.pageStore.isOpen(pages[1]) }
        runBlocking { app.pageStore.awaitClosed() }
        assertFalse(note.exists())
        val counts = pages.map { id ->
            val handle = NativeEngine.pageOpen(app.files.pageFile(docId, id).path)
            NativeEngine.pageElementCount(handle, NativeEngine.KIND_ALL).also { NativeEngine.pageClose(handle) }
        }
        assertEquals("$counts", 1, counts.sum())
    }

    @Test
    fun closedAtOnce() = closed(0)

    @Test
    fun closedALittleLater() = closed(4)

    @Test
    fun closedLater() = closed(30)
}

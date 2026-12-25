package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.chrome.PageActions
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch

/** One order of steps for strokes, graphs and lines that went to a new page: back and forth again, whatever comes in between. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredUndoE2ETest : WiredEditorBase() {
    /** Everything in the page files, in the order of the pages, once all of it is written; null for a page without ink. */
    private fun files(c: CanvasEditorController): List<File?> {
        rest()
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        val pages = runBlocking { app.pages.getPages(a.id).map { it.id } }
        assertEquals("the canvas has the pages of the library", pages, c.slots.map { it.id })
        val folder = File(app.context.cacheDir, "files-${System.nanoTime()}").apply { mkdirs() }
        return pages.map { id -> app.files.pageFile(a.id, id).takeIf { it.exists() }?.copyTo(File(folder, "$id.bnp")) }
    }

    private fun assertSame(what: String, expected: List<File?>, actual: List<File?>) {
        assertEquals("$what: as many pages", expected.size, actual.size)
        for (i in expected.indices) {
            val (then, now) = expected[i] to actual[i]
            if (then != null && now != null) {
                assertTrue("$what: page ${i + 1} holds something else", NativeEngine.pageFilesAlike(then.path, now.path))
            } else {
                // a page that everything was taken from again has a file with nothing in it
                assertEquals("$what: page ${i + 1}", 0, (then ?: now)?.let(::count) ?: 0)
            }
        }
    }

    private fun count(file: File): Int {
        val page = NativeEngine.pageOpen(file.path)
        return NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL).also { NativeEngine.pageClose(page) }
    }

    private fun stroke(c: CanvasEditorController, row: Int, page: Int = 0) {
        val slot = c.slots[page]
        pen(left(), c.toScreenX(slot, 380f), c.toScreenY(slot, HandwrittenPage.line(row) - 6f), c.toScreenX(slot, 480f), c.toScreenY(slot, HandwrittenPage.line(row) - 10f))
        rest()
    }

    /** Two lines at the end of the page are free, and three more are pulled: that many go to a new page. */
    private fun toNewPage(c: CanvasEditorController, lift: Boolean = true) {
        openRoom(c, HandwrittenPage.line(18) + 7.8f)
        pullRoom(c, 5 * STEP, lift)
    }

    private val written = HandwrittenPage.rows.filter { it < 26 }

    // ---------------------------------------------------------------- the order

    @Test
    fun fiveStepsBackAndFiveForthAndEveryPageIsAsItWasBeforeEach() {
        val (c, _) = openWritten(which = written)
        fun see() = c.view(0, HandwrittenPage.line(12))
        see()
        val states = mutableListOf(files(c))
        val steps = listOf<Pair<String, () -> Unit>>(
            "a stroke" to { stroke(c, 13) },
            "room on the page" to { openRoom(c, HandwrittenPage.line(18) + 7.8f); pullRoom(c, STEP) },
            "another stroke" to { stroke(c, 15) },
            "room to a new page" to { toNewPage(c) },
            "a graph" to {
                see()
                shapes(c)
                click("Koordinatensystem")
                waitUntil(message = "the card") { c.graphs.session != null }
                rest()
                click("Einfügen")
            },
        )
        for ((name, step) in steps) {
            step()
            states += files(c)
            assertEquals("after $name", if (states.size > 4) 4 else 3, c.slots.size)
        }
        assertEquals("they are all different", 6, states.withIndex().count { (i, s) -> i == 0 || !alike(states[i - 1], s) })

        // slowly, looking at each
        for (i in 4 downTo 0) {
            compose.onNodeWithContentDescription("Rückgängig").performClick()
            assertSame("undo of ${steps[i].first}", states[i], files(c))
        }
        assertFalse(c.history.canUndo)
        for (i in 0..4) {
            c.redo()
            assertSame("redo of ${steps[i].first}", states[i + 1], files(c))
        }
        assertFalse(c.history.canRedo)

        // as fast as the button can be pressed
        repeat(2) {
            repeat(5) { c.undo() }
            assertSame("all five at once", states[0], files(c))
            repeat(5) { c.redo() }
            assertSame("and again", states[5], files(c))
        }
        // more often than there are steps, and to and fro
        repeat(9) { c.undo() }
        repeat(3) { c.redo() }
        c.undo()
        c.redo()
        assertSame("three of them", states[3], files(c))
    }

    private fun alike(a: List<File?>, b: List<File?>) = a.size == b.size && a.indices.all { i ->
        val x = a[i]
        val y = b[i]
        if (x == null || y == null) x == y else NativeEngine.pageFilesAlike(x.path, y.path)
    }

    // ---------------------------------------------------------------- while lines are written

    @Test
    fun undoWhileLinesAreWrittenTakesThemBackAfterwards() {
        val disk = TestDisk()
        val (c, _) = openWritten(container = disk.under(testContainer()), which = written)
        c.view(0, HandwrittenPage.line(12))
        val before = files(c)
        val source = page(c).handle
        for (presses in 1..3) {
            val slow = CountDownLatch(1)
            disk.beforeSave = { if (it != source) slow.await() }
            toNewPage(c)
            assertFalse("they are being written", c.makeRoom.isIdle)
            repeat(presses) { compose.onNodeWithContentDescription("Rückgängig").performClick() }
            compose.waitForIdle()
            assertFalse(c.makeRoom.isIdle)
            disk.beforeSave = {}
            slow.countDown()
            assertSame("$presses times", before, files(c))
            assertFalse(c.history.canUndo)
            c.redo()
            rest()
            assertEquals(4, c.slots.size)
            c.undo()
            assertSame("$presses times, redo and undo", before, files(c))
        }
    }

    /** The pen does not wait for the disk either: what it writes meanwhile is there, and is a step of its own. */
    @Test
    fun aStrokeWhileLinesAreWrittenIsKept() {
        val disk = TestDisk()
        val (c, rows) = openWritten(container = disk.under(testContainer()), which = written)
        c.view(0, HandwrittenPage.line(12))
        val before = files(c)
        val source = page(c).handle
        val slow = CountDownLatch(1)
        disk.beforeSave = { if (it != source) slow.await() }
        toNewPage(c)
        assertFalse("they are being written", c.makeRoom.isIdle)
        val all = rows.values.sumOf { it.size }
        val slot = c.slots[0]
        pen(left(), c.toScreenX(slot, 380f), c.toScreenY(slot, HandwrittenPage.line(13) - 6f), c.toScreenX(slot, 480f), c.toScreenY(slot, HandwrittenPage.line(13) - 10f))
        assertEquals("it is on the page at once", all + 1, everything(c))
        disk.beforeSave = {}
        slow.countDown()
        rest()
        assertEquals(4, c.slots.size)
        assertEquals("nothing is missing and nothing twice", all + 1, everything(c) + everything(c, 1))
        c.undo()
        rest()
        assertEquals("the lines are back, the stroke is there", all + 1, everything(c))
        c.undo()
        assertSame("both back", before, files(c))
        c.redo()
        c.redo()
        rest()
        assertEquals(all + 1, everything(c) + everything(c, 1))
        assertEquals(4, c.slots.size)
    }

    // ---------------------------------------------------------------- it cannot be written

    @Test
    fun redoOnAFullDiskChangesNothingAndCanBeDoneLater() {
        val disk = TestDisk()
        val (c, _) = openWritten(container = disk.under(testContainer()), which = written)
        c.view(0, HandwrittenPage.line(12))
        stroke(c, 13)
        val before = files(c)
        toNewPage(c)
        val after = files(c)
        c.undo()
        assertSame("taken back", before, files(c))
        // what was said about the new page has been read
        compose.mainClock.advanceTimeBy(5_000)
        val was = picture(page(c).handle)
        for (attempt in 1..3) {
            disk.full = { true }
            c.redo()
            awaitNode(hasText(text(R.string.room_not_saved)))
            rest()
            assertEquals("$attempt: no page more", 3, c.slots.size)
            assertEquals("$attempt: every line is where it was", was, picture(page(c).handle))
            assertTrue("$attempt: it can be tried again", c.history.canRedo)
        }
        disk.full = { false }
        assertSame("on the disk as well", before, files(c))
        c.redo()
        assertSame("with room on the disk again", after, files(c))
        c.undo()
        c.undo()
        rest()
        assertFalse("the stroke before it was a step all the time", c.history.canUndo)
    }

    /** Undo is pressed for the lines that are just going. They cannot go: that takes nothing else back. */
    @Test
    fun undoWhileLinesAreWrittenThatFindNoRoomTakesNothingElseBack() {
        val disk = TestDisk()
        val (c, rows) = openWritten(container = disk.under(testContainer()), which = written)
        c.view(0, HandwrittenPage.line(12))
        stroke(c, 13)
        stroke(c, 14)
        val all = rows.values.sumOf { it.size }
        val source = page(c).handle
        fun pressed(times: Int, start: () -> Unit) {
            val slow = CountDownLatch(1)
            disk.beforeSave = { if (it != source) slow.await() }
            disk.full = { it != source }
            start()
            assertFalse("they are being written", c.makeRoom.isIdle)
            repeat(times) { c.undo() }
            disk.beforeSave = {}
            slow.countDown()
            rest()
            disk.full = { false }
        }
        pressed(1) { toNewPage(c) }
        assertEquals(3, c.slots.size)
        assertEquals("both strokes are there", all + 2, everything(c))
        // the same when they went before and are to go again
        toNewPage(c)
        rest()
        c.undo()
        rest()
        pressed(1) { c.redo() }
        assertEquals("both strokes are there", all + 2, everything(c))
        assertTrue(c.history.canRedo)
        // pressed twice: the second one means what was written before
        pressed(2) { c.redo() }
        assertEquals("one is taken back", all + 1, everything(c))
        c.undo()
        rest()
        assertEquals(all, everything(c))
        assertFalse(c.history.canUndo)
    }

    // ---------------------------------------------------------------- the new page is deleted

    @Test
    fun undoBringsTheLinesBackWhenTheirPageWasDeleted() {
        val (c, rows) = openWritten(which = written)
        c.view(0, HandwrittenPage.line(12))
        val before = files(c)
        toNewPage(c)
        val after = files(c)
        val new = c.slots[1].id
        val lines = everything(c, 1)
        assertTrue(lines > 0)
        // written on as well: that goes to the trash with the page, and stays there
        stroke(c, 13)
        c.view(1)
        stroke(c, 10, page = 1)
        c.view(0, HandwrittenPage.line(12))
        runBlocking { PageActions(app, a.id).delete(listOf(new)) }
        waitUntil(message = "the page has gone") { c.slots.size == 3 }
        rest()
        assertEquals("the rest of the lines", rows.values.sumOf { it.size } - lines + 1, everything(c))
        // the stroke on the page that is gone is no step any more
        c.undo()
        rest()
        c.undo()
        assertSame("the lines are back", before, files(c))
        assertFalse(c.history.canUndo)
        c.redo()
        assertSame("on a page of their own again", after, files(c))
        assertTrue("and that is another one", c.slots[1].id != new)
        c.undo()
        assertSame("and back", before, files(c))
        val trash = runBlocking { app.trash.refresh(); app.trash.items.value }
        assertEquals("the page that was deleted waits in the trash, and nothing else", 1, trash.size)
    }

    /** Undo is pressed before the canvas has heard that the page is gone. */
    @Test
    fun undoInTheMomentThePageIsDeleted() {
        val (c, _) = openWritten(which = written)
        c.view(0, HandwrittenPage.line(12))
        val before = files(c)
        toNewPage(c)
        val new = files(c).let { c.slots[1].id }
        val gone = runBlocking { PageActions(app, a.id).delete(listOf(new)) }
        c.undo()
        assertSame("the lines are back once", before, files(c))
        assertFalse(c.history.canUndo)
        assertEquals(1, gone.items.size)
        c.redo()
        rest()
        assertEquals(4, c.slots.size)
        c.undo()
        assertSame("and once more", before, files(c))
    }

    /** The page the lines came from is deleted: they stay where they went. */
    @Test
    fun nothingIsUndoneOnAPageThatIsGone() {
        val (c, _) = openWritten(which = written)
        c.view(0, HandwrittenPage.line(12))
        toNewPage(c)
        rest()
        val lines = everything(c, 1)
        val new = c.slots[1].id
        runBlocking { PageActions(app, a.id).delete(listOf(c.slots[0].id)) }
        waitUntil(message = "the page has gone") { c.slots.size == 3 }
        rest()
        repeat(3) { c.undo() }
        rest()
        assertEquals(listOf(new), c.slots.take(1).map { it.id })
        assertEquals("the lines are where they were", lines, everything(c, 0))
    }
}

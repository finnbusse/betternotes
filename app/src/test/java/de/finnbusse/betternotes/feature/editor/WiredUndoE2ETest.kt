package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.chrome.PageActions
import de.finnbusse.betternotes.feature.settings.backup.BackupContent
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.zip.ZipInputStream
import kotlin.random.Random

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
                waitUntil(message = "the keyboard") { c.graphs.session != null }
                rest()
                tapKey("Fertig")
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

    /** A finger pulls on where the line was, and somebody asks for it again: there is one move after the other, and each line once. */
    @Test
    fun pullingOnWhileLinesAreWrittenMovesNothingTwice() {
        val disk = TestDisk()
        val (c, rows) = openWritten(container = disk.under(testContainer()), which = written)
        c.view(0, HandwrittenPage.line(12))
        val before = files(c)
        val all = rows.values.sumOf { it.size }
        val source = page(c).handle
        val slow = CountDownLatch(1)
        disk.beforeSave = { if (it != source) slow.await() }
        toNewPage(c)
        val grip = c.makeRoom.grip
        val (x, y) = grip.x to grip.y
        repeat(3) {
            hand.touch(left(), 0, FINGER, x, y)
            for (i in 1..8) hand.slide(left(), 0 to (x to y + i * 10f))
            hand.lift(0)
            compose.waitForIdle()
        }
        compose.runOnUiThread { repeat(2) { c.undo(); c.redo() } }
        assertFalse("they are being written", c.makeRoom.isIdle)
        assertEquals("nothing has left the page yet", all, everything(c))
        disk.beforeSave = {}
        slow.countDown()
        rest()
        assertEquals("there and back twice, so there", 4, c.slots.size)
        assertEquals(all, everything(c) + everything(c, 1))
        assertTrue(everything(c, 1) > 0)
        c.undo()
        assertSame("one step", before, files(c))
        assertFalse(c.history.canUndo)
    }

    /** The pen is on the page in the moment the lines leave it. */
    @Test
    fun theLinesLeaveThePageUnderThePen() {
        val disk = TestDisk()
        val (c, rows) = openWritten(container = disk.under(testContainer()), which = written)
        c.view(0, HandwrittenPage.line(12))
        val before = files(c)
        val all = rows.values.sumOf { it.size }
        for (fails in listOf(false, true)) {
            val source = page(c).handle
            val slow = CountDownLatch(1)
            disk.beforeSave = { if (it != source) slow.await() }
            disk.full = { fails && it != source }
            toNewPage(c)
            assertFalse("they are being written", c.makeRoom.isIdle)
            val slot = c.slots[0]
            val x = c.toScreenX(slot, 380f)
            val y = c.toScreenY(slot, HandwrittenPage.line(13) - 6f)
            draw(left(), List(30) { x + 4f * it to y }) { i ->
                if (i != 10) return@draw
                disk.beforeSave = {}
                slow.countDown()
                waitUntil(message = "they are where they go") { c.makeRoom.isIdle }
            }
            disk.full = { false }
            rest()
            assertEquals(if (fails) 3 else 4, c.slots.size)
            assertEquals("all lines and the stroke", all + 1, everything(c) + if (fails) 0 else everything(c, 1))
            val line = bounds(page(c).handle, longArrayOf(ids(page(c).handle).max()))
            assertEquals("all of the stroke", 116f / c.viewport.scale, line[2] - line[0], 4f)
            pause()
            repeat(if (fails) 1 else 2) { c.undo() }
            assertSame("fails: $fails", before, files(c))
            assertFalse(c.history.canUndo)
        }
    }

    /** Behind the last page there is nothing to write on, and there is none as long as nobody sees the new one. */
    @Test
    fun thePenDoesNotWriteOnAPageThatIsStillComing() {
        val disk = TestDisk()
        val (c, rows) = openWritten(pages = 1, container = disk.under(testContainer()), which = written)
        c.view(0, HandwrittenPage.line(12))
        val all = rows.values.sumOf { it.size }
        val source = page(c).handle
        val slow = CountDownLatch(1)
        disk.beforeSave = { if (it != source) slow.await() }
        toNewPage(c)
        waitUntil(message = "the page is there") { c.slots.size == 2 && c.slots[1].engine != null }
        assertFalse("but the lines are being written", c.makeRoom.isIdle)
        val slot = c.slots[1]
        compose.runOnUiThread {
            c.viewport.ty -= c.toScreenY(slot, 0f) - c.viewport.height / 2f
            c.onViewportChanged()
        }
        val x = c.toScreenX(slot, 200f)
        val y = c.toScreenY(slot, 60f)
        assertTrue("it would be on the screen", y > 0f && y < c.viewport.height)
        val there = everything(c, 1)
        pen(left(), x, y, x + 200f, y + 10f)
        assertEquals("nothing is written where nothing is seen", there, everything(c, 1))
        disk.beforeSave = {}
        slow.countDown()
        rest()
        assertEquals("every line once, and nothing else", all, everything(c) + everything(c, 1))
        // now it is there
        c.view(1)
        pen(left(), c.toScreenX(slot, 380f), c.toScreenY(slot, 300f), c.toScreenX(slot, 480f), c.toScreenY(slot, 304f))
        rest()
        assertEquals(all + 1, everything(c) + everything(c, 1))
    }

    /**
     * The same notebook is open in both halves. The right one shows the new page at once, and the pen
     * writes there before the lines have come for good; then they stay there, or the disk is [full].
     */
    private fun writtenInTheOtherHalf(full: Boolean) {
        val disk = TestDisk()
        setUp(container = disk.under(testContainer()))
        val all = writtenNotebook(3, written).values.sumOf { it.size }
        show(SplitViewState(a.id, secondActive = false))
        rest()
        val c = left().controller
        val other = right().controller
        c.view(0, HandwrittenPage.line(12), scale = 0.9f)
        val before = files(c)
        val source = page(c).handle
        val slow = CountDownLatch(1)
        disk.beforeSave = { if (it != source) slow.await() }
        disk.full = { full && it != source }
        toNewPage(c)
        waitUntil(message = "the new page in the other half") { other.slots.size == 4 }
        val slot = other.slots[1]
        compose.runOnUiThread {
            other.viewport.scale = 0.9f * other.density
            other.viewport.tx = 10f
            other.viewport.ty = 92f * other.density - other.pageTop(slot) * other.viewport.scale
            other.onViewportChanged()
        }
        waitUntil(message = "the page is open there") { slot.engine != null }
        assertFalse("the lines are being written", c.makeRoom.isIdle)
        val x = other.toScreenX(slot, 380f)
        val y = other.toScreenY(slot, 500f)
        pen(right(), x, y, x + 100f, y + 4f)
        val lines = everything(other, 1) - 1
        disk.beforeSave = {}
        slow.countDown()
        rest()
        disk.full = { false }
        fun sheets() = c.slots.map { everything(c, it.index) }
        val heading = count(before[1]!!)
        val done = if (full) listOf(all, 1, heading, 0) else listOf(all - lines, lines + 1, heading, 0)
        assertEquals("every line once, and the stroke", done, sheets())
        c.undo()
        rest()
        assertEquals("the stroke is the latest step", if (full) listOf(all, 0, heading, 0) else listOf(all - lines, lines, heading, 0), sheets())
        if (!full) {
            c.undo()
            rest()
            assertEquals("the lines are back; redo still has something for their page", listOf(all, 0, heading, 0), sheets())
            c.redo()
            rest()
        }
        c.redo()
        rest()
        assertEquals("and all of it again", done, sheets())
        repeat(if (full) 1 else 2) { other.undo() }
        rest()
        assertEquals("from the other half as well", all, everything(c))
        assertEquals(all + heading, sheets().sum())
        assertFalse(c.history.canUndo)
    }

    @Test
    fun theOtherHalfWritesOnTheNewPageBeforeTheLinesAreThere() = writtenInTheOtherHalf(full = false)

    @Test
    fun theOtherHalfWritesOnANewPageThatFindsNoRoomOnTheDisk() = writtenInTheOtherHalf(full = true)

    /** Undo is pressed in the right half while lines go to a new page in the left one: it means these lines there as well, whether they get there or not. */
    @Test
    fun undoInTheOtherHalfMeansTheLinesThatAreJustGoing() {
        val disk = TestDisk()
        setUp(container = disk.under(testContainer()))
        val all = writtenNotebook(3, written).values.sumOf { it.size }
        show(SplitViewState(a.id, secondActive = false))
        rest()
        val c = left().controller
        val other = right().controller
        c.view(0, HandwrittenPage.line(12), scale = 0.9f)
        stroke(c, 13)
        stroke(c, 14)
        val before = files(c)
        val was = picture(page(c).handle)
        val source = page(c).handle
        fun pressed(full: Boolean, start: () -> Unit) {
            val slow = CountDownLatch(1)
            disk.beforeSave = { if (it != source) slow.await() }
            disk.full = { full && it != source }
            start()
            assertFalse("they are being written", c.makeRoom.isIdle)
            compose.runOnUiThread { other.undo() }
            disk.beforeSave = {}
            slow.countDown()
            rest()
            disk.full = { false }
            assertEquals("full: $full", was, picture(page(c).handle))
            assertSame("full: $full", before, files(c))
        }
        for (full in listOf(false, true)) {
            pressed(full) { toNewPage(c) }
            toNewPage(c)
            rest()
            c.undo()
            rest()
            pressed(full) { c.redo() }
            assertTrue(c.history.canRedo)
        }
        c.redo()
        rest()
        assertEquals(4, c.slots.size)
        repeat(3) { other.undo() }
        rest()
        assertEquals("the strokes were steps all the time", all, everything(c))
        assertFalse(c.history.canUndo)
    }

    // ---------------------------------------------------------------- written on while it goes

    /**
     * Undo takes the lines from the new page, and the page is to go as soon as they are safe where
     * they came from. On a slow disk that takes a moment, in which the pen [writes] there.
     */
    private fun writtenOnWhileItGoes(writes: (CanvasEditorController, String, () -> Unit) -> Unit) {
        val disk = TestDisk()
        val (c, rows) = openWritten(container = disk.under(testContainer()), which = written)
        c.view(0, HandwrittenPage.line(12))
        val all = rows.values.sumOf { it.size }
        toNewPage(c)
        rest()
        val new = c.slots[1].id
        c.view(1)
        val slow = CountDownLatch(1)
        disk.beforeSave = { slow.await() }
        c.undo()
        compose.waitForIdle()
        assertFalse("they are being written", c.makeRoom.isIdle)
        assertEquals("the lines are back at once", all, everything(c))
        assertEquals(0, everything(c, 1))
        writes(c, new) {
            disk.beforeSave = {}
            slow.countDown()
            waitUntil(message = "it is done") { c.makeRoom.isIdle }
        }
        rest()
        assertEquals("the page is still there", new, c.slots[1].id)
        assertEquals("with what was written", 1, everything(c, 1))
        assertEquals("the lines are where they came from", all, everything(c))
        assertEquals(listOf(all, 1), files(c).take(2).map { count(it!!) })
        assertTrue("nothing was thrown away", runBlocking { app.trash.refresh(); app.trash.items.value }.isEmpty())
        c.undo()
        rest()
        assertEquals("the stroke was the latest step", 0, everything(c, 1))
        c.redo()
        rest()
        assertEquals(1, everything(c, 1))
        assertEquals(all, everything(c))
    }

    @Test
    fun whatIsWrittenOnTheNewPageWhileItGoesStays() = writtenOnWhileItGoes { c, _, goOn ->
        val slot = c.slots[1]
        pen(left(), c.toScreenX(slot, 200f), c.toScreenY(slot, 200f), c.toScreenX(slot, 300f), c.toScreenY(slot, 204f))
        compose.waitForIdle()
        assertEquals("it is on the page", 1, everything(c, 1))
        goOn()
    }

    @Test
    fun thePageDoesNotGoFromUnderThePen() = writtenOnWhileItGoes { c, _, goOn ->
        val slot = c.slots[1]
        val x = c.toScreenX(slot, 200f)
        val y = c.toScreenY(slot, 200f)
        draw(left(), List(30) { x + 4f * it to y }) { i -> if (i == 10) goOn() }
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

    // ---------------------------------------------------------------- where the new page went meanwhile

    /** When each stroke in the pages of [docs] was written: it keeps that wherever it goes. */
    private fun times(docs: List<String>): Map<Long, Int> = runBlocking {
        assertTrue(app.pageStore.flushAll())
        docs.flatMap { doc -> app.pages.getPages(doc).flatMap { p -> app.pageStore.withPage(doc, p.id) { page -> ids(page.handle).map { NativeEngine.elementTime(page.handle, it) } } } }
    }.groupingBy { it }.eachCount()

    /** Everything that was in [before] is in the pages of [docs] as often as it was there. */
    private fun assertOnce(what: String, before: Map<Long, Int>, docs: List<String> = listOf(a.id)) {
        rest()
        val now = times(docs)
        val lost = before.entries.sumOf { (time, n) -> (n - (now[time] ?: 0)).coerceAtLeast(0) }
        val more = now.entries.sumOf { (time, n) -> (n - (before[time] ?: 0)).coerceAtLeast(0) }
        assertEquals("$what: strokes that are lost, and that are there twice", 0 to 0, lost to more)
    }

    /** Lines went to a new page, and [then] something becomes of it. */
    private fun withLinesOnANewPage(then: (CanvasEditorController, String, Map<Long, Int>) -> Unit) {
        val (c, _) = openWritten(which = written)
        val before = times(listOf(a.id))
        c.view(0, HandwrittenPage.line(12))
        toNewPage(c)
        assertOnce("moved", before)
        assertEquals(4, c.slots.size)
        then(c, c.slots[1].id, before)
    }

    /** The half that made room and had the new page open is closed; the other one never had it open. */
    @Test
    fun undoFindsTheNewPageThatNobodyHasOpen() {
        setUp()
        val all = runBlocking {
            repeat(6) { app.pages.addPage(a.id, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE)) }
            app.pages.getPages(a.id)
        }
        RealInk.fill(app, a.id, all[2].id) { HandwrittenPage.write(it, written) }
        val before = times(listOf(a.id))
        val split = SplitViewState(a.id, secondActive = true)
        show(split)
        rest()
        left().controller.view(0)
        val c = right().controller
        c.view(2, HandwrittenPage.line(12))
        openRoom(c, HandwrittenPage.line(18) + 7.8f, page = 2)
        pullRoom(c, 5 * STEP)
        assertOnce("moved", before)
        compose.runOnUiThread { split.close() }
        waitForCanvases(1)
        rest()
        val left = canvases().single().controller
        assertTrue("nobody has it open", left.slots[3].engine == null)
        compose.runOnUiThread { left.undo() }
        assertOnce("undone", before)
        assertEquals("the page went with them", 7, left.slots.size)
        compose.runOnUiThread { left.redo() }
        assertOnce("and again", before)
        assertEquals(8, left.slots.size)
    }

    @Test
    fun undoTakesTheLinesFromAPageThatWasDeletedAndPutBack() = withLinesOnANewPage { c, new, before ->
        val gone = runBlocking { PageActions(app, a.id).delete(listOf(new)) }
        waitUntil(message = "the page has gone") { c.slots.size == 3 }
        rest()
        runBlocking { app.pages.restorePages(gone) }
        waitUntil(message = "the page is back") { c.slots.size == 4 }
        assertOnce("put back", before)
        c.undo()
        assertOnce("undone", before)
        assertEquals("the page went with them", 3, c.slots.size)
    }

    /** The lines are back already when the page they had gone to comes out of the trash. */
    @Test
    fun aPageThatIsPutBackAfterUndoDoesNotBringTheLinesAgain() = withLinesOnANewPage { c, new, before ->
        val gone = runBlocking { PageActions(app, a.id).delete(listOf(new)) }
        waitUntil(message = "the page has gone") { c.slots.size == 3 }
        rest()
        c.undo()
        assertOnce("undone", before)
        runBlocking { app.pages.restorePages(gone) }
        assertOnce("put back", before)
        c.redo()
        assertOnce("and again", before)
    }

    /** The same with something else on the page: that comes back with it, and nothing but that. */
    @Test
    fun whatElseWasOnThePageComesBackWithoutTheLines() = withLinesOnANewPage { c, new, _ ->
        c.view(1)
        stroke(c, 10, page = 1)
        val before = times(listOf(a.id))
        val gone = runBlocking { PageActions(app, a.id).delete(listOf(new)) }
        waitUntil(message = "the page has gone") { c.slots.size == 3 }
        rest()
        c.undo()
        rest()
        runBlocking { app.pages.restorePages(gone) }
        waitUntil(message = "the page is back") { c.slots.size == 4 }
        assertOnce("put back", before)
        c.view(1)
        assertEquals("the stroke", 1, everything(c, 1))
    }

    @Test
    fun linesInAnotherNotebookStayThere() = withLinesOnANewPage { c, new, before ->
        runBlocking { PageActions(app, a.id).transfer(listOf(new), b.id, move = true) }
        waitUntil(message = "the page has gone") { c.slots.size == 3 }
        val both = listOf(a.id, b.id)
        assertOnce("in the other notebook", before, both)
        c.undo()
        assertOnce("undone", before, both)
        awaitNode(hasText("Die neue Seite ist jetzt in einem anderen Notizbuch"))
        assertFalse("there is nothing left of this step", c.history.canUndo || c.history.canRedo)
    }

    @Test
    fun undoFindsThePageThatWentToAnotherNotebookAndCameBack() = withLinesOnANewPage { c, new, before ->
        val moved = runBlocking { PageActions(app, a.id).transfer(listOf(new), b.id, move = true) }
        waitUntil(message = "the page has gone") { c.slots.size == 3 }
        rest()
        runBlocking { app.pages.undoTransfer(moved) }
        waitUntil(message = "the page is back") { c.slots.size == 4 }
        assertOnce("back", before, listOf(a.id, b.id))
        c.undo()
        assertOnce("undone", before, listOf(a.id, b.id))
        assertEquals("the page went with them", 3, c.slots.size)
        c.redo()
        assertOnce("and again", before, listOf(a.id, b.id))
        assertEquals(4, c.slots.size)
    }

    /** The engine does not know any more how the lines came to a page that was opened again: a stroke on it is a step before them all the same. */
    @Test
    fun aStrokeOnThePageThatWasPutBackIsUndoneBeforeTheLines() = withLinesOnANewPage { c, new, before ->
        val gone = runBlocking { PageActions(app, a.id).delete(listOf(new)) }
        waitUntil(message = "the page has gone") { c.slots.size == 3 }
        rest()
        runBlocking { app.pages.restorePages(gone) }
        waitUntil(message = "the page is back") { c.slots.size == 4 }
        c.view(1)
        val lines = everything(c, 1)
        stroke(c, 10, page = 1)
        assertEquals(lines + 1, everything(c, 1))
        c.undo()
        rest()
        assertEquals("the stroke", lines, everything(c, 1))
        c.undo()
        assertOnce("the lines", before)
        assertEquals("the page went with them", 3, c.slots.size)
        c.redo()
        assertOnce("and again", before)
        assertEquals(4, c.slots.size)
    }

    // ---------------------------------------------------------------- while a backup is written

    /** An archive for which [meanwhile] happens when its tables are written and its first file is read; how often each stroke of "Mechanik" is in it. */
    private fun backedUp(meanwhile: () -> Unit): Map<Long, Int> {
        // enough of other notebooks for the pages of this one to come later
        repeat(12) {
            val other = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Notizen $it") }
            File(app.files.docDir(other.id), "assets").apply { mkdirs() }.resolve("$it.jpg").writeBytes(Random(it).nextBytes(100_000))
        }
        val begun = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val out = ByteArrayOutputStream()
        val content = CoroutineScope(Dispatchers.IO).async {
            BackupManager(app).exportTo(out) {
                begun.countDown()
                goOn.await()
            }
        }
        waitUntil(message = "the backup is being written") { begun.count == 0L }
        meanwhile()
        rest()
        assertTrue(runBlocking { app.pageStore.flushAll() })
        goOn.countDown()
        assertEquals("nothing is missing", BackupContent(allSaved = true, incomplete = emptyList()), runBlocking { content.await() })
        val times = ArrayList<Long>()
        val pages = ArrayList<String>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.name.startsWith("files/docs/${a.id}/") || !entry.name.endsWith(".bnp")) continue
                val file = File(app.context.cacheDir, "archived-${System.nanoTime()}.bnp").apply { writeBytes(zip.readBytes()) }
                val page = NativeEngine.pageOpen(file.path)
                ids(page).mapTo(times) { NativeEngine.elementTime(page, it) }
                NativeEngine.pageClose(page)
                pages += entry.name
            }
        }
        assertEquals("each page once", pages.toSet().size, pages.size)
        assertEquals("nothing is left of it", emptyList<String>(), app.context.cacheDir.list()!!.filter { it.startsWith("backup") })
        return times.groupingBy { it }.eachCount()
    }

    @Test
    fun aBackupHasTheLinesThatGoToANewPageWhileItIsWritten() {
        val (c, _) = openWritten(which = written)
        val before = times(listOf(a.id))
        c.view(0, HandwrittenPage.line(12))
        assertEquals(before, backedUp { toNewPage(c) })
        assertOnce("moved", before)
        assertEquals(4, c.slots.size)
    }

    @Test
    fun aBackupHasTheLinesThatComeBackWhileItIsWritten() = withLinesOnANewPage { c, _, before ->
        assertEquals(before, backedUp { c.undo() })
        assertOnce("undone", before)
        assertEquals("the page went with them", 3, c.slots.size)
    }
}

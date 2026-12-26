package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The three tools when the storage is full, and on a page that cannot be written. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredDiskE2ETest : WiredEditorBase() {
    private fun onDisk(index: Int = 0): Int {
        val file = app.files.pageFile(a.id, left().controller.slots[index].id)
        if (!file.exists()) return 0
        val copy = file.copyTo(java.io.File(app.context.cacheDir, "disk-${System.nanoTime()}.bnp"))
        val page = NativeEngine.pageOpen(copy.path)
        return NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL).also { NativeEngine.pageClose(page) }
    }

    @Test
    fun linesThatFindNoRoomOnTheDiskSpringBackAndGoLater() {
        val disk = TestDisk()
        val (c, rows) = openWritten(container = disk.under(testContainer()))
        c.view(0, HandwrittenPage.line(12))
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        val was = picture(page(c).handle)
        openRoom(c, HandwrittenPage.line(18) + 7.8f)
        for (attempt in 1..3) {
            disk.full = { true }
            pullRoom(c, 3 * STEP)
            awaitNode(hasText(text(R.string.room_not_saved)))
            rest()
            if (attempt == 1) capture("disk_full")
            assertEquals("$attempt: no page more", 3, c.slots.size)
            assertEquals("$attempt: every line is where it was", was, picture(page(c).handle))
            assertTrue("$attempt: the line is still there to pull", c.makeRoom.grip.isShown)
            assertFalse("$attempt: and it is no step", c.history.canUndo)
        }
        disk.full = { false }
        pullRoom(c, 3 * STEP)
        rest()
        assertEquals("now they go", 4, c.slots.size)
        assertEquals(rows.values.sumOf { it.size }, everything(c) + everything(c, 1))
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        assertEquals(rows.values.sumOf { it.size }, onDisk(0) + onDisk(1))
        c.undo()
        rest()
        assertEquals(was, picture(page(c).handle))
    }

    /** Undo needs no disk: the lines are back at once. Their page goes when they are safe, or with the next undo. */
    @Test
    fun linesComeBackOnAFullDisk() {
        val disk = TestDisk()
        val (c, rows) = openWritten(container = disk.under(testContainer()))
        c.view(0, HandwrittenPage.line(12))
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        val all = rows.values.sumOf { it.size }
        val was = picture(page(c).handle)
        openRoom(c, HandwrittenPage.line(18) + 7.8f)
        pullRoom(c, 3 * STEP)
        rest()
        val new = c.slots[1].id
        val lines = everything(c, 1)
        disk.full = { true }
        c.undo()
        rest()
        assertEquals("every line is where it was", was, picture(page(c).handle))
        assertEquals("and only there", 0, c.slots.first { it.id == new }.let { everything(c, it.index) })
        assertEquals("on the disk they are where they were", listOf(all - lines, lines), listOf(onDisk(0), onDisk(1)))
        // to and fro on the full disk
        c.redo()
        rest()
        assertEquals(listOf(all - lines, lines), listOf(everything(c), everything(c, 1)))
        c.undo()
        rest()
        assertEquals(was, picture(page(c).handle))
        disk.full = { false }
        waitUntil(message = "it is written without being asked") { onDisk() == all && onDisk(1) == 0 }
        c.redo()
        rest()
        assertEquals(listOf(all - lines, lines), listOf(everything(c), everything(c, 1)))
        assertEquals("no page more than one", 4, c.slots.size)
        c.undo()
        rest()
        assertEquals("the page goes with them", 3, c.slots.size)
        assertEquals(was, picture(page(c).handle))
        assertFalse(c.history.canUndo)
        assertTrue("nothing is on its way", app.files.arrivals.read().isEmpty())
    }

    /** What needs no other page is written like every stroke: it is on the page, and on the disk as soon as that has room. */
    @Test
    fun whatStaysOnThePageIsKeptUntilTheDiskHasRoom() {
        val disk = TestDisk()
        val (c, rows) = openWritten(container = disk.under(testContainer()), which = HandwrittenPage.rows.filter { it < 20 })
        c.view(0, HandwrittenPage.line(6))
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        val all = rows.values.sumOf { it.size }
        disk.full = { true }
        laySetSquare(c)
        draw(left(), c.along(Edge.LONG, -30f, 30f))
        rest()
        openRoom(c, HandwrittenPage.line(8) + 7.8f)
        pullRoom(c, 2 * STEP)
        rest()
        shapes(c)
        click("Koordinatensystem")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        tapKey("Fertig")
        rest()
        val now = picture(page(c).handle)
        assertTrue("a line and a graph more", now.size > all + 1)
        assertEquals("the disk has nothing of it", all, onDisk())
        runBlocking { assertFalse(app.pageStore.flushAll()) }
        disk.full = { false }
        waitUntil(message = "it is written without being asked") { onDisk() == now.size }
        assertEquals(now, picture(page(c).handle))
        repeat(3) { c.undo() }
        rest()
        assertFalse(c.history.canUndo)
        assertEquals(all, everything(c))
    }

    /** A page whose file cannot be read is shown empty and never written: none of the three does anything to it. */
    @Test
    fun aPageThatCannotBeReadIsLeftAlone() {
        setUp()
        val first = runBlocking { app.pages.getFirstPage(a.id)!!.id }
        val file = app.files.pageFile(a.id, first)
        val garbage = ByteArray(3000) { (it * 31).toByte() }
        file.writeBytes(garbage)
        show(SplitViewState())
        rest()
        val c = left().controller
        assertTrue(page(c).readOnly)
        laySetSquare(c)
        val pose = c.setSquare.square!!.pose.toList()
        for (edge in Edge.entries) draw(left(), c.along(edge, -30f, 30f))
        rest()
        assertEquals(0, everything(c))
        assertEquals("the glass lies still", pose, c.setSquare.square!!.pose.toList())
        assertFalse(c.history.canUndo)

        val slot = c.slots[0]
        c.makeRoom.look(c.toScreenX(slot, 300f), c.toScreenY(slot, 300f))
        rest()
        assertFalse("there is no row for making room", c.makeRoom.canOpen)
        c.emit(EditorEvent.ContextMenu(androidx.compose.ui.geometry.Offset(c.toScreenX(slot, 330f), c.toScreenY(slot, 300f)), false))
        rest()
        assertEquals(0, compose.onAllNodesWithText("Platz schaffen").fetchSemanticsNodes().size)

        shapes(c)
        click("Koordinatensystem")
        rest()
        assertNull("no graph on it either", c.graphs.session)
        assertEquals(0, everything(c))
        runBlocking { app.pageStore.flushAll() }
        assertArrayEquals("the file is what it was", garbage, file.readBytes())
    }
}

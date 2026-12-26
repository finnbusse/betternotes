package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.differentPixels
import de.finnbusse.betternotes.feature.editor.canvas.saveForInspection
import de.finnbusse.betternotes.feature.share.Arrival
import de.finnbusse.betternotes.feature.share.ShareArrivals
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import de.finnbusse.betternotes.testing.RealInk
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Read mode, and a page nobody can write on, with the set square, a graph and the line of making room on the page. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredReadingE2ETest : WiredEditorBase() {
    private fun read(c: CanvasEditorController) {
        compose.onNodeWithContentDescription("Mehr").performClick()
        click("Lesemodus")
        waitUntil(message = "read mode") { c.readOnly }
        compose.waitForIdle()
    }

    private fun assertSamePicture(what: String, wanted: Bitmap, seen: Bitmap) {
        val d = differentPixels(wanted, seen, 0)
        if (d == 0) return
        saveForInspection(wanted, "reading_wanted")
        saveForInspection(seen, "reading_seen")
        throw AssertionError("$what: $d pixels are different")
    }

    @Test
    fun readingHidesTheGlassAndEndsTheGraphAndTheLine() {
        // the lines at the top are written, below them there is room for the glass and the axes
        val (c, _) = openWritten(which = HandwrittenPage.rows.take(4) + HandwrittenPage.rows.last())
        c.view()
        val page = page(c)
        val before = picture(page.handle)
        val whole = Rect(0f, 0f, c.viewport.width.toFloat(), c.viewport.height.toFloat())
        laySetSquare(c)
        val glass = c.setSquare.square!!
        val area = glass.spoken!!.area.intersect(whole)
        val withGlass = seen(left(), area)
        compose.runOnUiThread { c.setSquare.putAway() }
        val without = seen(left(), area)
        assertTrue("the glass is seen", differentPixels(withGlass, without, 8) > 1_000)
        laySetSquare(c)
        val lies = c.setSquare.square!!
        val pose = lies.pose.copyOf()
        assertArrayEquals(glass.pose, pose, 0f)
        openGraph(c, "0,5x")
        openRoom(c, line(HandwrittenPage.rows.last() - 2))
        assertTrue("all three are there", c.setSquare.isOn && c.graphs.session != null && c.makeRoom.grip.isShown)
        capture("before_reading")

        read(c)
        awaitNode(hasText("Graph verworfen"))
        rest()
        capture("reading")
        assertNull(c.graphs.session)
        assertFalse(c.makeRoom.grip.isShown)
        assertEquals("nothing on the page has changed", before, picture(page.handle))
        assertEquals("and there is no step", listOf(false, false), listOf(c.history.canUndo, c.history.canRedo))
        compose.onNodeWithContentDescription("Geodreieck weglegen").assertDoesNotExist()
        assertSamePicture("the glass and its shadow are gone", without, seen(left(), area))
        // a finger where it lies scrolls the page
        val (x, y) = c.onGlass(0f, 30f)
        val top = c.viewport.ty
        pause()
        finger(left(), x, y, x, y - 150f)
        rest()
        assertTrue("$top -> ${c.viewport.ty}", c.viewport.ty < top - 50f)
        assertSame(lies, c.setSquare.square)
        assertArrayEquals(pose, lies.pose, 0f)

        click("Beenden")
        waitUntil(message = "the reading ends") { !c.readOnly }
        c.view()
        assertArrayEquals("back where it lay", pose, c.setSquare.square!!.pose, 0f)
        assertSamePicture("the glass and its shadow", withGlass, seen(left(), area))
        assertNull(c.graphs.session)
        assertFalse(c.makeRoom.grip.isShown)
        assertEquals(before, picture(page.handle))
    }

    /** The shadow is part of the picture of the page, the glass lies above it: both are drawn anew when nothing else has changed. */
    @Test
    fun theShadowGoesWithTheGlassAndComesBackWithIt() {
        val c = open()
        laySetSquare(c)
        val area = c.setSquare.square!!.spoken!!.area.intersect(Rect(0f, 0f, c.viewport.width.toFloat(), c.viewport.height - 90f * c.density))
        val withGlass = seen(left(), area)
        read(c)
        val reading = seen(left(), area)
        compose.runOnUiThread { c.invalidate() }
        assertSamePicture("reading", seen(left(), area), reading)
        assertTrue("without the glass", differentPixels(withGlass, reading, 8) > 1_000)
        click("Beenden")
        waitUntil(message = "the reading ends") { !c.readOnly }
        assertSamePicture("afterwards", withGlass, seen(left(), area))
    }

    /** What another app has sent lies on the page and can be taken back; but nothing is selected, and nothing offers to delete it. */
    @Test
    fun whatArrivesWhileReadingIsOnlyLaidThere() {
        val (c, _) = openWritten(which = listOf(1, 3, 4))
        read(c)
        fun images() = NativeEngine.pageElementCount(page(c).handle, NativeEngine.KIND_IMAGE)
        for (count in 1..2) {
            val before = images()
            val dir = File(app.context.cacheDir, "sent-$count").apply { mkdirs() }
            val pictures = List(count) { i ->
                File(dir, "p$i.png").also { f -> f.outputStream().use { Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(-0x37e1e2) }.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            }
            compose.runOnUiThread { ShareArrivals.of(app).announce(Arrival(dir.name, a.id, onPage = c.slots[0].id, pictures = pictures)) }
            waitUntil(message = "the pictures") { compose.waitForIdle(); images() == before + count }
            rest()
            capture("reading_arrived_$count")
            assertNull("$count: nothing is selected", c.selection.value)
            assertEquals("$count: no bar", 0, compose.onAllNodes(hasContentDescription("Duplizieren")).fetchSemanticsNodes().size)
            assertTrue("$count: one is still reading", c.readOnly)
        }
        assertTrue(c.history.canUndo)
    }

    @Test
    fun undoWhileReadingEndsTheReadingAndBringsTheKeyboardBack() {
        val c = open()
        openGraph(c, "0,5x")
        val typed = term(c)
        read(c)
        assertNull(c.graphs.session)
        click("Rückgängig")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        assertEquals(typed, term(c))
        assertFalse(c.readOnly)
        assertEquals("with the pen he had", Tool.PEN, c.tools.active)
        compose.onNodeWithText("Beenden").assertDoesNotExist()
        capture("back_from_reading")
        // it can be built on and be inserted
        type("x")
        tapKey("Fertig")
        rest()
        assertTrue(strokes(c) > 10)
    }

    @Test
    fun onADamagedPageNothingBeginsAndTheNoticeSaysWhy() {
        setUp()
        nothingBeginsOn("this is not a page file".toByteArray(), PageHealth.DAMAGED, "Diese Seite lässt sich nicht lesen") { doc, page -> IntegrityEvent.PageDamaged(doc, page) }
    }

    @Test
    fun onAPageOfANewerVersionNothingBeginsAndTheNoticeSaysWhy() {
        setUp()
        val pageId = runBlocking { app.pages.getFirstPage(a.id)!!.id }
        RealInk.fill(app, a.id, pageId) { HandwrittenPage.write(it) }
        runBlocking { app.pageStore.flushAll() }
        val newer = app.files.pageFile(a.id, pageId).readBytes()
        newer[4] = 9 // format version in the header
        nothingBeginsOn(newer, PageHealth.NEWER_VERSION, "Diese Seite wurde mit einer neueren Version") { doc, page -> IntegrityEvent.PageFromNewerVersion(doc, page) }
    }

    /** The first page has the file [bytes], and [says] is what is said about it. */
    private fun nothingBeginsOn(bytes: ByteArray, health: PageHealth, says: String, event: (String, String) -> IntegrityEvent) {
        val pageId = runBlocking { app.pages.getFirstPage(a.id)!!.id }
        val file = app.files.pageFile(a.id, pageId).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        show(SplitViewState())
        rest()
        val c = left().controller
        assertEquals(health, page(c).health)
        val notice = event(a.id, pageId)
        fun assertSaysWhy(what: String) {
            waitUntil(message = "$what: the notice") { notice in app.integrity.pending.value }
            awaitNode(hasText(says, substring = true))
            app.integrity.acknowledge(notice)
            rest()
            assertFalse("$what: once is enough", notice in app.integrity.pending.value)
        }
        assertSaysWhy("opened")

        shapes(c)
        click("Koordinatensystem")
        assertSaysWhy("axes")
        assertNull(c.graphs.session)

        c.emit(EditorEvent.ContextMenu(Offset(c.toScreenX(c.slots[0], 330f), c.toScreenY(c.slots[0], line(6) + 7.8f)), false))
        awaitNode(hasText("Foto"))
        rest()
        compose.onNodeWithText("Platz schaffen").assertDoesNotExist()
        assertFalse(c.makeRoom.canOpen)
        // a press beside the menu closes it
        pen(left(), 700f, 1200f, 701f, 1201f)
        rest()
        app.integrity.acknowledge(notice)

        // the glass can be laid on it, to measure; a line along its edge leaves nothing
        laySetSquare(c)
        draw(left(), c.along(Edge.LONG, -30f, 30f))
        assertSaysWhy("a line along the glass")
        assertFalse("and says no length", c.pill.isShown)
        assertEquals(0, everything(c))
        assertFalse(c.history.canUndo)
        runBlocking { app.pageStore.flushAll() }
        assertArrayEquals("its file is as it was", bytes, file.readBytes())
    }
}

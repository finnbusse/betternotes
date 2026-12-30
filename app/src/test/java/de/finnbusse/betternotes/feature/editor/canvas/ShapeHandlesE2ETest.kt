package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import android.view.HapticFeedbackConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.Devices
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** One line, one triangle: they are pulled at their corners. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-" + Devices.TABLET)
internal class ShapeHandlesE2ETest : SelectionPages() {
    private val ink = 0xFF1F1F1F.toInt()

    /** Draws a shape on the first page as the pen does, and gives it these corners. */
    private fun shape(kind: Int, vararg corners: Float, brush: Int = NativeEngine.BRUSH_SHAPE, width: Float = 3f, argb: Int = ink, flags: Int = 0): Long {
        val page = h.handle
        val d = FloatArray(4)
        val stroke = NativeEngine.strokeBegin(page, brush, argb, width, 0f, flags, 1_000)
        NativeEngine.strokeSetShape(stroke, kind, 0.35f, null, NativeEngine.SNAP_CATCHES)
        NativeEngine.strokeFeed(stroke, floatArrayOf(corners[0], corners[1], 0.5f, 0f, 0f, corners[0] + 90f, corners[1] + 70f, 0.5f, 0f, 50f), 2)
        val id = NativeEngine.strokeEnd(stroke, d)
        if (NativeEngine.shapePoints(page, id) != null) assertTrue(NativeEngine.shapeSetPoints(page, id, corners, d))
        c.applied(h.slot(), floatArrayOf(0f, 0f, 595f, 842f), if (corners.size > 4 || NativeEngine.shapePoints(page, id) != null) 2 else 1)
        return id
    }

    private fun openAt(scale: Float = 1f, template: PaperTemplate = PaperTemplate.BLANK) {
        open(1, template = template)
        val vp = c.viewport
        h.configure(settings = { it.copy(hapticFeedback = true) })
        vp.place(scale, vp.layout.centerX(0), 400f, vp.focusX, vp.focusY)
        c.onViewportChanged()
        lasso()
        h.advance(20_000)
    }

    private fun points(id: Long) = NativeEngine.shapePoints(h.handle, id)!!

    /** Takes hold of the page at a place (pt) and pulls it to another; [each] sees every frame. */
    private fun pullFrom(px: Float, py: Float, toX: Float, toY: Float, kind: PointerKind = PointerKind.STYLUS, steps: Int = 10, each: () -> Unit = {}) {
        x = h.sx(px)
        y = h.sy(py)
        h.press(x, y, kind)
        h.advance(8)
        val slop = c.input.classifier.touchSlop / if (kind == PointerKind.STYLUS) 3f else 1f
        val dx = h.sx(toX) - x
        val dy = h.sy(toY) - y
        val way = kotlin.math.hypot(dx, dy)
        // what tells a pull from a tap is not made up for: it is added here
        pull(x + dx / way * (way + slop), y + dy / way * (way + slop), steps, each)
    }

    private val said get() = c.pill.text

    private fun feels(what: () -> Unit): Boolean {
        h.view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        what()
        return shadowOf(h.view).lastHapticFeedbackPerformed() == HapticFeedbackConstants.CLOCK_TICK
    }

    private fun near(bmp: Bitmap, px: Float, py: Float, isInk: (Int) -> Boolean = ::isDark): Boolean {
        val cx = h.sx(px).toInt()
        val cy = h.sy(py).toInt()
        for (yy in cy - 1..cy + 1) for (xx in cx - 1..cx + 1) if (isInk(bmp.getPixel(xx, yy))) return true
        return false
    }

    @Test
    fun theEndOfALineIsPulledAndNothingElseOfIt() {
        openAt()
        val id = shape(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f, argb = 0xFF104080.toInt(), width = 2.5f)
        val time = NativeEngine.elementTime(h.handle, id)
        val before = points(id)
        select(id)
        assertTrue("two dots", sel.corners.isOn && !sel.corners.isClosed)

        pullFrom(350f, 300f, 350f, 440f) {
            assertTrue("the ink follows", near(shot(), (150f + sel.corners.x(1)) / 2, (300f + sel.corners.y(1)) / 2) { Color.blue(it) > Color.red(it) + 40 && Color.alpha(it) == 255 })
        }
        assertEquals("the end lies where the pen is", 440f, sel.corners.y(1), 0.5f)
        assertEquals("4,9 cm hoch, 7,1 cm breit", "8,6 cm · 35°", said)
        val pulled = shot()
        assertTrue("it is seen there", near(pulled, 250f, 370f) { Color.blue(it) > Color.red(it) + 40 && Color.alpha(it) == 255 })
        assertFalse("and not where it was", near(pulled, 300f, 300f) { Color.blue(it) > Color.red(it) + 40 && Color.alpha(it) == 255 })
        assertArrayEquals("the page has it when it is let go", before, points(id), 0f)

        h.lift()
        rest()
        assertArrayEquals(floatArrayOf(150f, 300f, 350f, 440f), points(id), 0.5f)
        assertEquals(1, h.count())
        assertEquals("the same colour", 0xFF104080.toInt(), NativeEngine.shapeColor(h.handle, id))
        assertEquals("and time", time, NativeEngine.elementTime(h.handle, id))
        assertTrue("it is still selected", sel.slot === h.slot() && sel.count == 1 && sel.corners.isOn)
        assertEquals("TalkBack says it", "8,6 cm, 35 Grad", travel.spoken)
        assertArrayEquals("the bar knows where it is", floatArrayOf(148f, 298f, 352f, 442f), sel.bounds, 1.5f)

        undo()
        assertArrayEquals("one step", before, points(id), 0f)
        assertNull(sel.slot)
        redo()
        assertEquals(440f, points(id)[3], 0.5f)
    }

    @Test
    fun theInkIsThereInEveryFrameUntilTheTilesHaveIt() {
        openAt()
        val id = shape(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f, width = 4f)
        select(id)
        val wanted = dark()
        pullFrom(350f, 300f, 340f, 360f) {
            val n = dark()
            assertTrue("$n of $wanted", n > wanted * 0.7f && n < wanted * 1.4f)
        }
        h.lift()
        repeat(80) {
            val n = dark()
            assertTrue("after it was let go, $it: $n of $wanted", n > wanted * 0.7f && n < wanted * 1.4f)
            h.advance(4)
            Thread.sleep(1)
        }
        sel.clear()
        repeat(80) {
            val n = dark()
            assertTrue("after it was let go of, $it: $n of $wanted", n > wanted * 0.7f && n < wanted * 1.5f)
            h.advance(4)
            Thread.sleep(1)
        }
    }

    @Test
    fun clearedInTheMomentItIsLetGoItStaysWhereItIs() {
        openAt()
        val id = shape(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f, width = 4f)
        select(id)
        pullFrom(350f, 300f, 300f, 450f)
        h.lift()
        sel.clear()
        repeat(60) {
            val now = shot()
            assertTrue("frame $it", near(now, 225f, 375f))
            assertFalse("frame $it, where it was", near(now, 300f, 300f))
            h.advance(4)
            Thread.sleep(1)
        }
    }

    @Test
    fun itCatchesWithATickAndSaysTheAngle() {
        openAt()
        val id = shape(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 420f)
        select(id)
        // into the row of the other end: it lies exactly, although the pen is 3 pt beside that
        assertTrue("a tick", feels { pullFrom(350f, 420f, 350f, 303f) })
        assertEquals(300f, sel.corners.y(1), 0.01f)
        assertEquals("7,1 cm · 0°", said)
        assertFalse("held there without another one", feels { pull(x - 20f, y + 1f) })
        assertFalse("it goes without one", feels { pull(x, y + 25f) })
        h.lift()
        rest()
        assertTrue(points(id)[3] > 320f)
    }

    @Test
    fun itCatchesThePrintedLines() {
        openAt(template = PaperTemplate.GRID)
        val id = shape(NativeEngine.SHAPE_LINE, 150f, 300f, 351f, 377f)
        select(id)
        val g = h.slot().printedLines
        val gx = g.x0 + g.dx * 20
        val gy = g.y0 + g.dy * 25
        pullFrom(351f, 377f, gx + 2.5f, gy - 2f)
        assertEquals(gx, sel.corners.x(1), 0.01f)
        assertEquals(gy, sel.corners.y(1), 0.01f)
        h.lift()
        rest()
        assertEquals(gx, points(id)[2], 0.01f)
    }

    @Test
    fun aTriangleHasThreeDotsAndCanBeTurned() {
        openAt()
        val id = shape(NativeEngine.SHAPE_TRIANGLE, 200f, 200f, 400f, 210f, 230f, 400f)
        select(id)
        assertTrue(sel.corners.isOn && sel.corners.isClosed)
        assertEquals(3, sel.corners.count)
        // a right angle at the first corner
        assertTrue(feels { pullFrom(200f, 200f, 214f, 219f) })
        assertTrue("$said", said.endsWith("· 90°") && said.count { it == '·' } == 2)
        h.lift()
        rest()
        val at = points(id)
        assertEquals(90f, ShapeCorners.angle(at, 0), 0.05f)
        assertArrayEquals("the others stay", floatArrayOf(400f, 210f, 230f, 400f), at.copyOfRange(2, 6), 0f)

        // its turning handle, 30 dp above
        val top = sel.frame[1] - 30f * c.density / c.viewport.scale
        val middle = (sel.frame[0] + sel.frame[2]) / 2
        assertEquals(SelectionGeometry.ROTATE, sel.hit(h.sx(middle), h.sy(top), pen = true))
        val cy = (sel.frame[1] + sel.frame[3]) / 2
        pullFrom(middle, top, middle + (cy - top), cy, PointerKind.FINGER)
        h.lift()
        rest()
        val turned = points(id)
        assertEquals("turned by 90 degrees, and as large", ShapeCorners.side(at, 1), ShapeCorners.side(turned, 1), 0.1f)
        assertEquals(90f, ShapeCorners.angle(turned, 0), 0.1f)
        assertEquals("the corners go along", turned[0], sel.corners.x(0), 0f)
        assertTrue(abs(turned[0] - at[0]) > 50f)
    }

    /** The tip of a right triangle is pulled up by a hand that does not go straight: the angle at its foot stays right. */
    @Test
    fun theRightAngleAtTheFootStaysWhenTheTipIsPulled() {
        openAt()
        val id = shape(NativeEngine.SHAPE_TRIANGLE, 200f, 500f, 380f, 500f, 380f, 380f)
        select(id)
        pullFrom(380f, 380f, 384f, 260f)
        assertEquals("upright, although the pen is beside it", 380f, sel.corners.x(2), 0f)
        assertEquals(260f, sel.corners.y(2), 0.5f)
        assertTrue("it is felt when it catches again", feels { pull(x + 40f, y); pull(x - 40f, y) })
        h.lift()
        rest()
        assertEquals(90f, ShapeCorners.angle(points(id), 1), 0f)
    }

    @Test
    fun equalSidesAreSaidToBeEqual() {
        openAt()
        val id = shape(NativeEngine.SHAPE_TRIANGLE, 300f, 150f, 400f, 400f, 180f, 400f)
        select(id)
        pullFrom(300f, 150f, 292f, 170f)
        assertEquals(290f, sel.corners.x(0), 0.05f)
        val (a, b) = said.split(" · ")
        assertEquals(a, b)
    }

    @Test
    fun rectanglesEllipsesAndHandwritingKeepTheFrame() {
        openAt()
        val rectangle = shape(NativeEngine.SHAPE_RECTANGLE, 100f, 200f)
        val ellipse = shape(NativeEngine.SHAPE_ELLIPSE, 300f, 200f)
        val line = shape(NativeEngine.SHAPE_LINE, 100f, 500f, 300f, 520f)
        val arrow = shape(NativeEngine.SHAPE_ARROW, 100f, 600f, 300f, 620f)
        select(rectangle)
        assertFalse(sel.corners.isOn)
        assertEquals(SelectionGeometry.TOP_LEFT, sel.hit(h.sx(sel.bounds[0]), h.sy(sel.bounds[1])))
        select(ellipse)
        assertFalse(sel.corners.isOn)
        select(line, arrow)
        assertFalse("two of them", sel.corners.isOn)
        assertEquals(SelectionGeometry.TOP_LEFT, sel.hit(h.sx(sel.bounds[0]), h.sy(sel.bounds[1])))
        select(arrow)
        assertTrue(sel.corners.isOn)
        assertEquals("no turning handle", SelectionGeometry.NONE, sel.hit(h.sx(200f), h.sy(598f) - 30f * c.density, pen = true))
        sel.clear()
        assertFalse(sel.corners.isOn)
    }

    @Test
    fun anArrowKeepsItsHeadAtTheEndThatIsPulled() {
        openAt()
        val id = shape(NativeEngine.SHAPE_ARROW, 150f, 300f, 350f, 300f, width = 2f)
        select(id)
        pullFrom(350f, 300f, 250f, 450f)
        h.lift()
        rest()
        assertArrayEquals(floatArrayOf(150f, 300f, 250f, 450f), points(id), 0.5f)
        pullFrom(150f, 300f, 200f, 250f)
        h.lift()
        rest()
        assertArrayEquals("its tip stays", floatArrayOf(250f, 450f), points(id).copyOfRange(2, 4), 0f)
        undo()
        undo()
        assertArrayEquals(floatArrayOf(150f, 300f, 350f, 300f), points(id), 0f)
    }

    @Test
    fun elsewhereOnTheLineItIsMoved() {
        openAt()
        val id = shape(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f)
        select(id)
        for (kind in listOf(PointerKind.STYLUS, PointerKind.FINGER)) {
            pullFrom(250f, 300f, 250f, 400f, kind)
            assertFalse("no measure", c.pill.isShown)
            h.lift()
            rest()
            assertArrayEquals(floatArrayOf(150f, 400f, 350f, 400f), points(id), 0.5f)
            assertTrue("with its dots", sel.corners.isOn && abs(sel.corners.y(0) - 400f) < 0.5f)
            undo()
            select(id)
        }
        assertEquals("the empty box around it is not the line", SelectionGeometry.NONE, sel.hit(h.sx(250f), h.sy(300f) + 26f * c.density))
        assertEquals(SelectionGeometry.BODY, sel.hit(h.sx(250f), h.sy(300f) + 22f * c.density))
        assertEquals("a pen is more exact", SelectionGeometry.NONE, sel.hit(h.sx(250f), h.sy(300f) + 16f * c.density, pen = true))
    }

    @Test
    fun aCornerIsNeverPulledBesideThePage() {
        openAt(0.6f)
        val id = shape(NativeEngine.SHAPE_LINE, 300f, 300f, 450f, 380f)
        select(id)
        pullFrom(450f, 380f, 750f, 500f)
        assertEquals(595f, sel.corners.x(1), 0f)
        h.lift()
        rest()
        assertEquals(595f, points(id)[2], 0f)
    }

    /** One that lies beside the page already is not thrown onto it when it is touched. */
    @Test
    fun aCornerThatLiesBesideThePageDoesNotJump() {
        openAt(0.6f)
        val id = shape(NativeEngine.SHAPE_LINE, -40f, 300f, 200f, 420f)
        select(id)
        var last = -40f
        pullFrom(-40f, 300f, 60f, 330f, steps = 20) {
            assertTrue("from $last to ${sel.corners.x(0)}", sel.corners.x(0) in last - 0.5f..last + 12f)
            last = sel.corners.x(0)
        }
        assertEquals("or where it catches", 60f, sel.corners.x(0), 6f)
        pull(x - 300f * c.viewport.scale, y)
        assertEquals("no farther out than it was", -40f, sel.corners.x(0), 0f)
        h.lift()
        rest()
        assertEquals(-40f, points(id)[0], 0f)
    }

    /** A touch, and a finger that trembles, wherever the shape lies and however small it is. */
    @Test
    fun nothingChangesWhereNothingIsPulled() {
        openAt()
        for (at in listOf(floatArrayOf(150.37f, 300.11f, 351.93f, 377.77f), floatArrayOf(100f, 100f, 101.5f, 101f), floatArrayOf(5f, 5f, 590f, 836f), floatArrayOf(-40f, 300f, 200f, 420f))) {
            val id = shape(NativeEngine.SHAPE_LINE, *at)
            val before = points(id)
            for (scale in listOf(1f, 3f)) {
                val vp = c.viewport
                vp.place(scale, vp.layout.left(0) + at[2], vp.layout.top(0) + at[3], vp.focusX, vp.focusY)
                c.onViewportChanged()
                h.advance(20_000)
                select(id)
                h.press(h.sx(at[2]), h.sy(at[3]), PointerKind.STYLUS)
                h.advance(200)
                h.lift()
                rest()
                select(id)
                h.press(h.sx(at[2]), h.sy(at[3]))
                h.advance(8)
                h.slide(h.sx(at[2]) + 2f, h.sy(at[3]) + 1f)
                h.advance(8)
                h.lift()
                rest()
                assertArrayEquals("${at.toList()} at $scale", before, points(id), 0f)
            }
            sel.clear()
            select(id)
            c.deleteSelection()
            rest()
        }
    }

    /** A line without a length and a triangle without an inside can still be held, and pulled open again. */
    @Test
    fun aCornerOntoAnotherOneAndBack() {
        openAt()
        for ((kind, at) in listOf(
            NativeEngine.SHAPE_LINE to floatArrayOf(150f, 300f, 350f, 300f),
            NativeEngine.SHAPE_ARROW to floatArrayOf(150f, 300f, 350f, 300f),
            NativeEngine.SHAPE_TRIANGLE to floatArrayOf(200f, 200f, 400f, 210f, 230f, 400f),
        )) {
            val id = shape(kind, *at)
            select(id)
            pullFrom(at[0], at[1], at[2], at[3]) { assertTrue("something is seen", dark() > 0) }
            h.lift()
            rest()
            assertTrue("it is still held at its corners", sel.corners.isOn)
            assertTrue("and seen", dark() > 0)
            val there = points(id)
            pullFrom(there[0], there[1], at[0], at[1])
            h.lift()
            rest()
            assertArrayEquals("as it was", at, points(id), 3f)
            c.deleteSelection()
            rest()
        }
    }

    @Test
    fun whatIsTakenBackGoesHome() {
        openAt()
        val id = shape(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f, width = 4f)
        val before = points(id)
        val state = NativeEngine.pageRevision(h.handle)
        select(id)
        pullFrom(350f, 300f, 330f, 450f)
        h.cancel()
        h.advance(16)
        assertTrue("on its way", sel.corners.isAway && sel.corners.y(1) > 310f)
        repeat(40) { h.advance(16) }
        rest()
        assertFalse("away", sel.corners.isAway)
        assertFalse("pill", c.pill.isShown)
        assertEquals(300f, sel.corners.y(1), 0f)
        assertArrayEquals(before, points(id), 0f)
        assertEquals("nothing to undo", state, NativeEngine.pageRevision(h.handle))
        assertTrue("it is seen", near(shot(), 250f, 300f))
        // a touch says how long it is and changes nothing
        h.press(h.sx(350f), h.sy(300f), PointerKind.STYLUS)
        h.lift()
        assertEquals("7,1 cm · 0°", said)
        assertEquals("nothing to undo", state, NativeEngine.pageRevision(h.handle))
    }

    @Test
    fun aHighlighterAndAPencilLookAsTheyAre() {
        openAt()
        val mark = shape(NativeEngine.SHAPE_LINE, 150f, 200f, 350f, 200f, brush = NativeEngine.BRUSH_HIGHLIGHTER, argb = 0xFFFFE000.toInt(), width = 14f)
        val pencil = shape(NativeEngine.SHAPE_LINE, 150f, 500f, 350f, 500f, brush = NativeEngine.BRUSH_PENCIL, argb = ink, width = 6f)
        for ((id, y0) in listOf(mark to 200f, pencil to 500f)) {
            select(id)
            val before = shot()
            pullFrom(350f, y0, 350f, y0 + 0.4f)
            val after = shot()
            assertNotNull(sel.corners.ink)
            for (px in 180..320 step 7) {
                fun mean(bmp: Bitmap): Int {
                    var sum = 0
                    for (dy in -2..2) for (dx in -2..2) sum += Color.luminance(bmp.getPixel(h.sx(px.toFloat()).toInt() + dx, h.sy(y0).toInt() + dy)).times(1000).toInt()
                    return sum / 25
                }
                assertEquals("$id at $px", mean(before).toFloat(), mean(after).toFloat(), 40f)
            }
            h.cancel()
            h.advance(2_000)
            rest()
            sel.clear()
        }
    }

    @Test
    fun aLineGoesToTheNextPageWithItsDots() {
        open(2)
        lookBetween()
        val id = shape(NativeEngine.SHAPE_LINE, 200f, 700f, 300f, 760f)
        lasso()
        select(id)
        pullFrom(350f, 300f, 330f, 450f)
        h.lift()
        rest()
        select(id)
        take()
        pullTo(1, 250f, 200f)
        drop()
        assertEquals(listOf(0, 1), counts())
        assertTrue(sel.slot === h.slot(1) && sel.corners.isOn)
        assertEquals(200f, (sel.corners.y(0) + sel.corners.y(1)) / 2, 1f)
        undo()
        assertEquals(listOf(1, 0), counts())
    }

    // ------------------------------------------------------------------ what earlier versions wrote

    @Test
    fun shapesOfVersion10() = earlier("1.0")

    @Test
    fun shapesOfVersion11() = earlier("1.1")

    @Test
    fun shapesOfVersion12() = earlier("1.2")

    @Test
    fun shapesOfVersion13() = earlier("1.3.0")

    /** The page of the library of [version] with the most shapes that have corners: each of these is pulled at one, and that is taken back. */
    private fun earlier(version: String) {
        warmUpNativeGraphics()
        val page = File("src/test/resources/golden/$version/files/docs").walkTopDown().filter { it.extension == "bnp" }.maxByOrNull { file ->
            val handle = NativeEngine.pageOpen(file.copyTo(File(app.files.docDir("golden"), file.name), overwrite = true).path)
            cornered(handle).size.also { NativeEngine.pageClose(handle) }
        }!!
        open(1) {
            val id = runBlocking { app.pages.getFirstPage(docId)!!.id }
            app.files.pageFile(docId, id).also { it.parentFile!!.mkdirs() }.writeBytes(page.readBytes())
        }
        lasso()
        h.advance(20_000)
        val shapes = cornered(h.handle)
        assertTrue("shapes of $version", shapes.isNotEmpty())
        for (id in shapes) {
            val before = points(id)
            val color = NativeEngine.shapeColor(h.handle, id)
            val time = NativeEngine.elementTime(h.handle, id)
            c.viewport.place(1f, before[0], before[1], c.viewport.width / 2f, c.viewport.height / 2f)
            c.onViewportChanged()
            select(id)
            assertTrue("$version: dots", sel.corners.isOn)
            assertArrayEquals("$version: where its corners are", before, sel.corners.places, 0f)
            pullFrom(before[0], before[1], before[0] + 31f, before[1] + 47f)
            h.lift()
            rest()
            val after = points(id)
            assertTrue("$version: pulled", kotlin.math.hypot(after[0] - before[0] - 31f, after[1] - before[1] - 47f) < 8f)
            assertArrayEquals("$version: only that corner", before.copyOfRange(2, before.size), after.copyOfRange(2, after.size), 0.01f)
            assertEquals("$version: its colour", color, NativeEngine.shapeColor(h.handle, id))
            assertEquals("$version: its time", time, NativeEngine.elementTime(h.handle, id))
            undo()
            assertArrayEquals("$version: taken back", before, points(id), 0.01f)
        }
    }

    private fun cornered(page: Long) = NativeEngine.elementIds(page).filter { NativeEngine.shapePoints(page, it) != null }
}

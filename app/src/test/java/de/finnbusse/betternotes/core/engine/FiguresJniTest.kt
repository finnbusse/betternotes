package de.finnbusse.betternotes.core.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Calls every function for figures once for real, across JNI: names, signatures and the layout of the arrays have to fit. */
@RunWith(AndroidJUnit4::class)
class FiguresJniTest {
    private val dir: File = Files.createTempDirectory("bn-figures").toFile()
    private val page = NativeEngine.pageOpen(File(dir, "page.bnp").path)
    private val dirty = FloatArray(4)
    private val grid = floatArrayOf(0f, 0f, 14.17f, 14.17f)

    @After
    fun tearDown() {
        NativeEngine.pageClose(page)
        dir.deleteRecursively()
    }

    private fun begin() = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF102030.toInt(), 1.5f, 1f, 0, 1_000)

    private fun feed(stroke: Long, vararg xy: Float) {
        val samples = FloatArray(xy.size / 2 * 5) { i ->
            when (i % 5) { 0 -> xy[i / 5 * 2]; 1 -> xy[i / 5 * 2 + 1]; 2 -> 0.5f; 3 -> 0f; else -> i / 5 * 4f }
        }
        NativeEngine.strokeFeed(stroke, samples, xy.size / 2)
    }

    /** Points 2 pt apart along the line through [corners]. */
    private fun along(vararg corners: Float): FloatArray = (0 until corners.size / 2 - 1).flatMap { i ->
        val (ax, ay) = corners[2 * i] to corners[2 * i + 1]
        val (bx, by) = corners[2 * i + 2] to corners[2 * i + 3]
        val n = (Math.hypot((bx - ax).toDouble(), (by - ay).toDouble()) / 2).toInt()
        (0 until n).flatMap { listOf(ax + (bx - ax) * it / n, ay + (by - ay) * it / n) }
    }.toFloatArray()

    private fun rectangle(): Long {
        val stroke = begin()
        feed(stroke, 100f, 100f)
        NativeEngine.strokeSetShape(stroke, NativeEngine.SHAPE_RECTANGLE, 0.35f, null, 0)
        feed(stroke, 100f, 100f, 300f, 200f)
        assertEquals(1, NativeEngine.strokeSteps(stroke))
        return NativeEngine.strokeEnd(stroke, dirty)
    }

    @Test
    fun aStrokeThatBecameAFigureIsTwoSteps() {
        val stroke = begin()
        assertEquals(0, NativeEngine.strokeSteps(stroke))
        feed(stroke, *along(100f, 100f, 300f, 100f, 300f, 200f, 100f, 200f, 100f, 102f))
        assertEquals(0, NativeEngine.strokeFigure(stroke).size)
        assertEquals(1, NativeEngine.strokeSteps(stroke))
        assertEquals(
            NativeEngine.SHAPE_RECTANGLE,
            NativeEngine.strokeSnapShape(stroke, NativeEngine.SHAPE_MASK_ALL, 0.35f, grid, NativeEngine.SNAP_CATCHES or NativeEngine.SNAP_ALWAYS),
        )
        val state = NativeEngine.strokeFigure(stroke)
        assertEquals(listOf(NativeEngine.SHAPE_RECTANGLE.toFloat(), 1f), state.take(2))
        assertEquals(4f, state[3], 0f)
        assertEquals("four corners, the centre and its hints", 4 + 3 * 4 + 3 + 4 * state[18].toInt(), state.size)
        assertEquals(2, NativeEngine.strokeSteps(stroke))

        val id = NativeEngine.strokeEnd(stroke, dirty)
        assertArrayEquals(state.copyOfRange(4, 16), NativeEngine.figureState(page, id)!!.copyOfRange(4, 16), 0f)
        assertTrue(NativeEngine.undo(page, dirty))
        assertNull("the line as it was drawn", NativeEngine.figureState(page, id))
        assertEquals(1, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertTrue(NativeEngine.undo(page, dirty))
        assertEquals(0, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertFalse(NativeEngine.undo(page, dirty))
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeSteps(stroke) }
    }

    @Test
    fun aFigureIsTakenPulledAndLetGo() {
        val id = rectangle()
        assertEquals(id, NativeEngine.figureAt(page, 200f, 101f, 2f))
        assertEquals(0L, NativeEngine.figureAt(page, 200f, 150f, 2f))
        assertArrayEquals(floatArrayOf(100f, 100f, 300f, 100f, 300f, 200f, 100f, 200f, 100f, 100f), NativeEngine.figureLine(page, id), 0.01f)
        assertNull(NativeEngine.figureLine(page, 999))

        val pull = NativeEngine.figureBegin(page, id, 2, 301f, 199f, 0.35f, grid, NativeEngine.SNAP_CATCHES)
        assertNotEquals(0L, pull)
        // far from any line of the grid, and too fast to catch
        val state = NativeEngine.figureMove(pull, 351f, 249f, 8f)
        assertEquals(350f, state[4 + 3 * 2], 8f)
        val exact = NativeEngine.figureMove(pull, 351f, 249f, Float.NaN)
        assertArrayEquals("exactly there", floatArrayOf(350f, 250f, 0f), exact.copyOfRange(10, 13), 0.01f)
        val outline = NativeEngine.figureOutline(pull)
        assertEquals(listOf(1f, 0f), outline.take(2))
        assertTrue(NativeEngine.figureEnd(pull, dirty))
        assertTrue(dirty[2] > 350f && dirty[3] > 250f)
        assertArrayEquals(exact, NativeEngine.figureState(page, id), 0f)
        assertThrows(IllegalStateException::class.java) { NativeEngine.figureMove(pull, 0f, 0f, 9f) }

        val body = NativeEngine.figureBegin(page, id, -1, 0f, 0f, 0.35f, null, 0)
        NativeEngine.figureCancel(body)
        assertThrows(IllegalStateException::class.java) { NativeEngine.figureCancel(body) }
        val still = NativeEngine.figureBegin(page, id, 0, 100f, 100f, 0.35f, null, 0)
        assertFalse("nothing is different", NativeEngine.figureEnd(still, dirty))
        assertTrue(dirty.all { it.isNaN() })
        assertEquals("no such corner", 0L, NativeEngine.figureBegin(page, id, 4, 0f, 0f, 0.35f, null, 0))
        assertEquals("no such element", 0L, NativeEngine.figureBegin(page, 999, 0, 0f, 0f, 0.35f, null, 0))
    }

    @Test
    fun onlyShapesOfThePageFileCanBeSpanned() {
        val stroke = begin()
        for (shape in listOf(NativeEngine.SHAPE_NONE, NativeEngine.SHAPE_PATH, NativeEngine.SHAPE_CURVE, -1)) {
            assertThrows(IllegalStateException::class.java) { NativeEngine.strokeSetShape(stroke, shape, 0.35f, null, 0) }
        }
        assertThrows("a grid of two numbers", IllegalStateException::class.java) {
            NativeEngine.strokeSnapShape(stroke, NativeEngine.SHAPE_MASK_ALL, 0.35f, FloatArray(2), 0)
        }
        NativeEngine.strokeCancel(stroke)
    }

    /** Whatever numbers arrive, the figure stays one that can be stored, and is there once. */
    @Test
    fun senselessNumbersDoNoHarm() {
        val id = rectangle()
        val odd = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, -1e30f, 0f, 1e-30f)
        for (handle in listOf(Int.MIN_VALUE, -2, 4, 5, Int.MAX_VALUE)) {
            assertEquals("$handle", 0L, NativeEngine.figureBegin(page, id, handle, 0f, 0f, 0.35f, null, -1))
        }
        for (glass in odd) for (handle in -1..3) {
            assertEquals("no hand there", 0L, NativeEngine.figureBegin(page, id, handle, Float.NaN, 0f, glass, grid, -1))
            val pull = NativeEngine.figureBegin(page, id, handle, 100f, 100f, glass, floatArrayOf(glass, 0f, glass, 0f), -1)
            if (pull == 0L) continue
            for (x in odd) for (y in odd) {
                val state = NativeEngine.figureMove(pull, x, y, x)
                assertTrue(state.all { it.isFinite() })
                assertTrue(NativeEngine.figureOutline(pull).all { it.isFinite() })
            }
            NativeEngine.figureEnd(pull, dirty)
            assertEquals(1, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
            assertTrue(NativeEngine.figureLine(page, id)!!.all { it.isFinite() })
        }
        // The figure goes while it is in the hand.
        while (NativeEngine.undo(page, dirty)) Unit
        val drawn = rectangle()
        val pull = NativeEngine.figureBegin(page, drawn, 0, 100f, 100f, 0.35f, null, 0)
        assertNotEquals(0L, pull)
        NativeEngine.figureMove(pull, 50f, 50f, Float.NaN)
        assertTrue(NativeEngine.undo(page, dirty))
        assertFalse(NativeEngine.figureEnd(pull, dirty))
        assertEquals(0, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
    }
}

package de.finnbusse.betternotes.core.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Calls every function that came with version 1.3 once for real, across JNI into the Rust engine
 * built for the host. What they do in detail is tested in the engine; here names, signatures and
 * the layout of the arrays have to fit.
 */
@RunWith(AndroidJUnit4::class)
class NativeEngine13Test {
    private val dir: File = Files.createTempDirectory("bn-engine-13").toFile()
    private val openPages = mutableListOf<Long>()
    private val dirty = FloatArray(4)

    /** Millimetres on the screen per pt when a page is shown in its true size. */
    private val trueSize = 25.4f / 72f

    @After
    fun tearDown() {
        openPages.forEach { NativeEngine.pageClose(it) }
        dir.deleteRecursively()
    }

    private fun open(name: String = "page.bnp"): Long = NativeEngine.pageOpen(File(dir, name).path).also { openPages += it }

    /** Samples of a quick pen (500 pt/s) about 2 pt apart along the line through [corners] (`x, y` pairs). */
    private fun samples(vararg corners: Float): FloatArray {
        val points = mutableListOf(corners[0] to corners[1])
        for (i in 2 until corners.size step 2) {
            val (x, y) = points.last()
            val steps = maxOf(1, (Math.hypot((corners[i] - x).toDouble(), (corners[i + 1] - y).toDouble()) / 2).toInt())
            for (s in 1..steps) points += x + (corners[i] - x) * s / steps to y + (corners[i + 1] - y) * s / steps
        }
        return points.flatMapIndexed { i, (x, y) -> listOf(x, y, 0.5f, 0f, i * 4f) }.toFloatArray()
    }

    private fun begin(page: Long, brush: Int = NativeEngine.BRUSH_BALLPOINT, width: Float = 1.5f, timeMs: Long = 1_000): Long =
        NativeEngine.strokeBegin(page, brush, 0xFF102030.toInt(), width, 1f, 0, timeMs)

    private fun add(stroke: Long, samples: FloatArray): FloatArray = NativeEngine.strokeAdd(stroke, samples, samples.size / 5, null, 0)

    private fun draw(page: Long, samples: FloatArray, timeMs: Long): Long {
        val stroke = begin(page, timeMs = timeMs)
        add(stroke, samples)
        return NativeEngine.strokeEnd(stroke, dirty)
    }

    /** A word of five round letters, 10 pt tall, that starts at [x] and stands on the line [y]. */
    private fun word(page: Long, x: Float, y: Float, timeMs: Long): LongArray = LongArray(5) { letter ->
        val circle = FloatArray(26) { i ->
            val angle = i / 2 * 2 * PI / 12
            if (i % 2 == 0) x + 6f + 14f * letter + 5f * cos(angle).toFloat() else y - 5f + 5f * sin(angle).toFloat()
        }
        draw(page, samples(*circle), timeMs + 300L * letter)
    }

    /** The picture in [delta] is complete in itself: a reset with everything in the tail. */
    private fun assertPicture(delta: FloatArray) {
        assertArrayEquals("reset, nothing frozen", floatArrayOf(1f, 0f), delta.copyOf(2), 0f)
        var at = 3
        repeat(delta[2].toInt()) { at += 1 + 2 * delta[at].toInt() }
        assertEquals("contours fill the array", delta.size, at)
        assertTrue(delta[2] >= 1f && delta.all { it.isFinite() })
    }

    private fun assertNothingDirty() = assertTrue(dirty.all { it.isNaN() })

    @Test
    fun theLibraryIsTheOneOfThisVersion() {
        assertEquals(18, NativeEngine.ABI)
        assertEquals(NativeEngine.ABI, NativeEngine.abiVersion())
    }

    @Test
    fun aStrokeRunsAlongTheSetSquare() {
        val page = open()
        // The long edge lies on y = 400 with the tip above it; 5 pt are less than 3 mm.
        val pose = floatArrayOf(300f, 400f, 0f)
        val guide = FloatArray(5)
        assertEquals(NativeEngine.SET_SQUARE_NO_EDGE, NativeEngine.setSquareCatch(pose, 200f, 440f, trueSize, 2f, guide))
        assertTrue(guide.all { it.isNaN() })
        assertEquals(NativeEngine.SET_SQUARE_LONG_EDGE, NativeEngine.setSquareCatch(pose, 200f, 405f, trueSize, 2f, guide))
        val half = NativeEngine.SET_SQUARE_LENGTH / 2
        assertArrayEquals("half a stroke width outside", floatArrayOf(300f - half, 401f, 300f + half, 401f, 0f), guide, 1e-3f)

        val stroke = begin(page, width = 2f)
        add(stroke, samples(200f, 405f, 250f, 396f, 350f, 407f))
        NativeEngine.strokeSetGuide(stroke, guide)
        assertEquals("the stroke is rebuilt", 1f, NativeEngine.strokeAdd(stroke, FloatArray(0), 0, null, 0)[0], 0f)
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeSetGuide(stroke, FloatArray(5) { Float.NaN }) }
        assertTrue(NativeEngine.strokeEnd(stroke, dirty) > 0)
        assertTrue(NativeEngine.pageContentBounds(page, dirty))
        assertTrue("a straight line on the edge", dirty[1] > 398.5f && dirty[3] < 403.5f)

        // Moved by hand it catches its angle, the line just drawn and the printed line at 400.
        val shown = FloatArray(3)
        val grid = floatArrayOf(0f, 0f, 10f, 10f)
        val caught = NativeEngine.setSquareSnap(page, floatArrayOf(300f, 402f, 1f), 300f, 402f, grid, false, shown)
        assertEquals(NativeEngine.SET_SQUARE_SNAP_ANGLE or NativeEngine.SET_SQUARE_SNAP_LINE or NativeEngine.SET_SQUARE_SNAP_GRID, caught)
        assertArrayEquals(pose, shown, 0f)
        assertEquals(0, NativeEngine.setSquareSnap(page, floatArrayOf(300f, 402f, 40.4f), 300f, 402f, null, true, shown))
        assertArrayEquals("settled on a whole degree", floatArrayOf(300f, 402f, 40f), shown, 0f)
    }

    @Test
    fun aGuideMaySayWhereTheStrokeBegins() {
        val page = open()
        val stroke = begin(page, NativeEngine.BRUSH_HIGHLIGHTER, width = 14f)
        add(stroke, samples(66f, 203f, 120f, 198f, 220f, 205f, 160f, 201f))
        val guide = floatArrayOf(50f, 200f, 190f, 200f, 10f, 57f, 200f)
        NativeEngine.strokeSetGuide(stroke, guide)
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeSetGuide(stroke, guide.copyOf().also { it[5] = Float.NaN }) }
        assertTrue(NativeEngine.strokeEnd(stroke, dirty) > 0)
        // the chisel is a little ahead of the pen at both ends
        val mark = PrintedPages.marks(page).single()
        assertArrayEquals("from there to the end of the edge", floatArrayOf(55.5f, 195f, 191.5f, 205f), floatArrayOf(mark.left, mark.top, mark.right, mark.bottom), 0.05f)
    }

    @Test
    fun elementsAreCopiedToAnotherPage() {
        val (source, target) = open() to open("other.bnp")
        val first = draw(source, samples(10f, 20f, 60f, 24f), timeMs = 100)
        val second = draw(source, samples(10f, 40f, 60f, 44f), timeMs = 200)
        assertEquals(2 to 1, NativeEngine.pageInkSince(source, 100) to NativeEngine.pageInkSince(source, 101))

        val down = floatArrayOf(1f, 0f, 0f, 1f, 0f, 100f)
        val copies = NativeEngine.pageCopyElements(source, longArrayOf(second, 4711, first), target, down, dirty)
        assertEquals("in z-order, with their creation times", listOf(100L, 200L), copies.map { NativeEngine.elementTime(target, it) })
        assertEquals(copies[0], NativeEngine.elementHit(target, 35f, 122f, 1f, NativeEngine.KIND_STROKE))
        assertTrue("only the copies are dirty", dirty[1] > 110f && dirty[3] < 155f)
        assertEquals("the source keeps its ink", 2, NativeEngine.pageElementCount(source, NativeEngine.KIND_ALL))
        assertTrue("one step", NativeEngine.undo(target, dirty) && !NativeEngine.canUndo(target))
        assertEquals(0, NativeEngine.pageCopyElements(source, longArrayOf(4711), target, down, dirty).size)
        assertNothingDirty()
        assertThrows(IllegalStateException::class.java) { NativeEngine.pageCopyElements(source, copies, target, FloatArray(6), dirty) }
    }

    @Test
    fun aRecognisedShapeGlidesIntoPlace() {
        val stroke = begin(open())
        add(stroke, samples(20f, 20f, 120f, 22f, 121f, 80f, 19f, 79f, 20f, 21f))
        assertEquals("no shape, nothing to show", 0, NativeEngine.strokeMorph(stroke, 0f).size)
        assertEquals(NativeEngine.SHAPE_RECTANGLE, NativeEngine.strokeSnapShape(stroke, NativeEngine.SHAPE_MASK_ALL, 0.35f, null, NativeEngine.SNAP_CATCHES))
        val steps = listOf(0f, 0.5f, 1f).map { NativeEngine.strokeMorph(stroke, it) }
        steps.forEach(::assertPicture)
        assertFalse(steps[0].contentEquals(steps[1]) || steps[1].contentEquals(steps[2]))
        assertArrayEquals("it ends as the shape", NativeEngine.strokeAdd(stroke, FloatArray(0), 0, null, 0), steps[2], 0f)
        NativeEngine.strokeCancel(stroke)
    }

    @Test
    fun inkIsScratchedOut() {
        val page = open()
        val word = word(page, 100f, 200f, timeMs = 1_000)
        val runs = FloatArray(18) { i -> if (i % 2 == 0) (if (i % 4 == 0) 94f else 178f) else 190.5f + i / 2 }
        val scratch = draw(page, samples(*runs), timeMs = 60_000)
        val area = FloatArray(4)
        fun plan(stroke: Long, under: IntArray?) = NativeEngine.scratchPlan(page, stroke, trueSize, under, 100, 40, 90f, 185f, 1f)
        assertEquals("a letter is no scratch", 0, NativeEngine.scratchNear(page, word[4], trueSize, area))
        assertEquals(0, plan(word[4], null).size)
        assertTrue("as many samples as there are to look at", NativeEngine.scratchNear(page, scratch, trueSize, area) > 10 * word.size)
        assertTrue("where they lie: ${area.toList()}", area[0] < 95f && area[1] < 191f && area[2] > 177f && area[3] > 199f)
        val plan = plan(scratch, null)
        assertEquals("nothing has changed yet", word.size + 1, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertEquals("nothing to scratch out", 0, NativeEngine.scratchErase(page, scratch, LongArray(0), dirty))
        assertNothingDirty()
        assertEquals(word.toList().sorted(), plan.toList())
        assertArrayEquals("on a white sheet as well", plan, plan(scratch, IntArray(100 * 40) { -1 }))
        assertEquals(word.size, NativeEngine.scratchErase(page, scratch, plan, dirty))
        assertTrue(dirty[0] < 95f && dirty[2] > 177f)
        assertEquals(0, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertTrue(NativeEngine.undo(page, dirty))
        assertEquals("the word is back, and the scratch as ink", word.size + 1, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
    }

    @Test
    fun roomIsMadeBetweenTwoLines() {
        val page = open()
        val lines = List(3) { line -> word(page, 60f, 100f + 30f * line, timeMs = 1_000L + 5_000 * line) }
        val out = FloatArray(NativeEngine.SPREAD_HEADER + NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        val below = NativeEngine.spreadPlan(page, 100f, 110f, out)
        assertArrayEquals(lines[1] + lines[2], below)
        val (split, aboveBottom, belowTop, lineCount) = out
        assertTrue("the gap is between the lines", split in 100f..120f && split in aboveBottom..belowTop)
        assertEquals(2f, lineCount, 0f)
        assertTrue("one column", out[4].isNaN() && out[5].isNaN())
        assertEquals("the lower end of the second line", 130f, out[NativeEngine.SPREAD_HEADER], 2f)

        // The second line moves down, the third one is gone (to another page, usually).
        assertTrue(NativeEngine.spreadApply(page, lines[1], 40f, lines[2], dirty))
        assertTrue(dirty[1] < 121f && dirty[3] > 169f)
        assertEquals(lines[1][0], NativeEngine.elementHit(page, 71f, 165f, 1f, NativeEngine.KIND_ALL))
        assertEquals(10, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertTrue(NativeEngine.undo(page, dirty))
        assertEquals("one step", 15, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertFalse(NativeEngine.spreadApply(page, longArrayOf(4711), 40f, LongArray(0), dirty))
        assertNothingDirty()
        assertThrows(IllegalStateException::class.java) { NativeEngine.spreadApply(page, below, Float.NaN, LongArray(0), dirty) }
    }

    @Test
    fun aShapeIsChangedAtItsCorners() {
        val page = open()
        val stroke = begin(page, brush = NativeEngine.BRUSH_SHAPE)
        add(stroke, samples(100f, 100f))
        NativeEngine.strokeSetShape(stroke, NativeEngine.SHAPE_LINE, 0.35f, null, NativeEngine.SNAP_CATCHES)
        add(stroke, floatArrayOf(180f, 160f, 0.5f, 0f, 4f))
        val line = NativeEngine.strokeEnd(stroke, dirty)
        val freehand = draw(page, samples(10f, 10f, 40f, 14f), timeMs = 2_000)
        assertNull("no corners", NativeEngine.shapePoints(page, freehand))
        val points = checkNotNull(NativeEngine.shapePoints(page, line))
        assertArrayEquals("the two ends", floatArrayOf(100f, 100f), points.copyOf(2), 0f)
        assertEquals(4, points.size)
        assertEquals(NativeEngine.BRUSH_SHAPE, NativeEngine.shapeBrush(page, line))
        assertEquals(0xFF102030.toInt(), NativeEngine.shapeColor(page, line))
        assertEquals("nothing with this id", -1, NativeEngine.shapeBrush(page, 4711))
        assertEquals(0, NativeEngine.shapeColor(page, 4711))

        // Its second end is dragged to a place where it is nearly horizontal.
        points[2] = 220f
        points[3] = 101f
        val shown = FloatArray(2)
        assertEquals(NativeEngine.CORNER_ANGLE, NativeEngine.shapeSnap(page, line, points, 1, null, shown))
        assertArrayEquals(floatArrayOf(220f, 100f), shown, 0.01f)
        shown.copyInto(points, 2)
        val outline = NativeEngine.shapeOutline(page, line, points)
        assertPicture(outline)
        assertTrue(NativeEngine.shapeSetPoints(page, line, points, dirty))
        assertTrue("old and new place are dirty", dirty[2] > 220f && dirty[3] > 101f)
        assertArrayEquals(points, NativeEngine.shapePoints(page, line), 0f)
        assertArrayEquals("exactly as it was shown", outline, NativeEngine.shapeOutline(page, line, points), 0f)
        assertFalse("there already", NativeEngine.shapeSetPoints(page, line, points, dirty))
        assertNothingDirty()
        assertThrows(IllegalStateException::class.java) { NativeEngine.shapeSnap(page, line, points, 2, null, shown) }
    }

    @Test
    fun graphsAreDrawnAsInk() {
        val term = "0,5x^2 - 3x + 1"
        assertEquals(NativeEngine.PLOT_OK, NativeEngine.plotCheck(term))
        assertEquals("the end of the term", NativeEngine.PLOT_INCOMPLETE or (4 shl 8), NativeEngine.plotCheck("2x +"))
        val spec = """
            origin 170.04 226.72
            ticks 28.34 28.34
            units 1 0.5
            area 0 113.36 340.08 340.08
            axes ff1f1f1f 0.9
            graph ff1f1f1f 1.4 solid $term
        """.trimIndent()
        val preview = ByteBuffer.wrap(NativeEngine.plotPreview(spec)).order(ByteOrder.LITTLE_ENDIAN)
        assertThrows(IllegalStateException::class.java) { NativeEngine.plotPreview("graph") }

        val page = open()
        val added = NativeEngine.plotCommit(page, spec, 5_000, dirty)
        assertTrue("two axes, their ticks and numbers, a graph", added > 20)
        assertEquals("as many strokes as were shown", added, preview.int)
        assertTrue(dirty[0] < 1f && dirty[2] > 339f)
        val axes = FloatArray(11)
        assertEquals("nothing is selected", 0, NativeEngine.selectionIds(page).size)
        assertFalse(NativeEngine.plotReadAxes(page, axes))
        assertEquals(added, NativeEngine.selectAll(page, NativeEngine.KIND_ALL, dirty))
        assertTrue(NativeEngine.plotReadAxes(page, axes))
        assertArrayEquals(floatArrayOf(170.04f, 226.72f, 28.34f, 28.34f, 1f, 0.5f, 0f, 113.36f, 340.08f, 340.08f, 1f), axes, 0.05f)
        assertTrue(NativeEngine.selectionClear(page, dirty))
        assertFalse(NativeEngine.plotReadAxes(page, axes))
        assertTrue(axes.all { it.isNaN() })
    }

    @Test
    fun axesAreDrawnOnceForAGraphThatChanges() {
        val frame = "origin 170.04 226.72\nticks 28.34 28.34\nunits 1 1\narea 23.34 99.36 325.74 345.08\n"
        fun strokes(plot: String) = ByteBuffer.wrap(NativeEngine.plotPreview(frame + plot)).order(ByteOrder.LITTLE_ENDIAN).int
        val named = "name ff1f1f1f f x^(2)-3\n"
        val whole = strokes("axes ff1f1f1f 0.7\ngraph ff1f1f1f 1.4 solid x^(2)-3\n$named")
        val axes = strokes("axes ff1f1f1f 0.7\navoid 1.4 x^(2)-3\n$named")
        assertEquals("all but the graph", whole - 1, axes)
        assertEquals(1, strokes("graph ff1f1f1f 1.4 solid (1-0.250)*(x)+0.250*(x^(2)-3)\n"))
    }

    @Test
    fun aFunctionTellsItsTangentItsDerivativeAndItsHeights() {
        val line = DoubleArray(2)
        assertTrue(NativeEngine.plotTangent("x^(2)-3", 1.0, line))
        assertArrayEquals(doubleArrayOf(2.0, -4.0), line, 0.0)
        assertFalse("a corner", NativeEngine.plotTangent("|x|", 0.0, line))
        assertTrue(line.all { it.isNaN() })
        assertFalse("no term", NativeEngine.plotTangent("x+", 0.0, line))
        assertThrows(IllegalStateException::class.java) { NativeEngine.plotTangent("x", 0.0, DoubleArray(1)) }

        assertEquals("2x", NativeEngine.plotDerivative("x^(2)-3"))
        assertEquals("π*cos(π*x)", NativeEngine.plotDerivative("sin(π*x)"))
        assertNull(NativeEngine.plotDerivative("x+"))

        val reach = DoubleArray(4)
        assertTrue(NativeEngine.plotReach("2x+1", -5.0, 5.0, reach))
        assertArrayEquals(doubleArrayOf(-9.0, 11.0, -8.0, 10.0), reach, 0.03)
        assertFalse("no values", NativeEngine.plotReach("ln(x)", -5.0, -1.0, reach))
        assertTrue(reach.all { it.isNaN() })

        assertTrue(NativeEngine.plotIsEverywhere("x^(2)-3"))
        assertFalse("not at 0", NativeEngine.plotIsEverywhere("1/x"))
        assertFalse("no term", NativeEngine.plotIsEverywhere("x+"))
    }

    @Test
    fun placesOfACurveAreFoundAndWritten() {
        // x^3 - 3x with the line x: three zeros, H(-1|2), T(1|-2), W(0|0), three crossings.
        val found = NativeEngine.plotPlaces("x^(3)-3x", "x", -5.0, 5.0, 600, 2, 2, false)
        assertArrayEquals("places, holes, dense stretches", doubleArrayOf(7.0, 0.0, 0.0), found.copyOf(3), 0.0)
        assertEquals(3 + 7 * 11, found.size)
        val places = List(7) { found.copyOfRange(3 + 11 * it, 14 + 11 * it) }
        fun kinds(x: Double) = places.first { Math.abs(it[0] - x) < 1e-9 }[2].toInt()
        assertEquals(NativeEngine.PLOT_HIGH, kinds(-1.0))
        assertEquals(NativeEngine.PLOT_LOW, kinds(1.0))
        val all = NativeEngine.PLOT_BEND or NativeEngine.PLOT_ZERO or NativeEngine.PLOT_Y_AXIS
        assertEquals(all or NativeEngine.PLOT_CROSSING or NativeEngine.PLOT_WITH, kinds(0.0))
        assertEquals(NativeEngine.PLOT_CROSSING or NativeEngine.PLOT_WITH, kinds(-2.0))
        val high = places.first { it[2].toInt() == NativeEngine.PLOT_HIGH }
        assertArrayEquals("(-1 | 2), both exact", doubleArrayOf(-1.0, 0.0, 0.0, 0.0, 2.0, 0.0, 0.0, 0.0), high.copyOfRange(3, 11), 0.0)
        val zero = places.first { it[2].toInt() == NativeEngine.PLOT_ZERO }
        assertArrayEquals("(≈ -1,73 | 0)", doubleArrayOf(-1.73, 2.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0), zero.copyOfRange(3, 11), 0.0)

        val hole = NativeEngine.plotPlaces("(x^(2)-1)/(x-1)", "", 0.5, 5.0, 600, 2, 2, false)
        assertArrayEquals("no place, a hole at (1 | 2)", doubleArrayOf(0.0, 1.0, 0.0, 1.0, 2.0), hole, 1e-9)
        val wave = NativeEngine.plotPlaces("sin(x)", "", 1.0, 2.0, 600, 2, 2, true)
        assertArrayEquals("(6/12 of π | 1)", doubleArrayOf(PI / 2, 0.0, 6.0, 0.0, 1.0, 0.0, 0.0, 0.0), wave.copyOfRange(6, 14), 1e-12)
        assertArrayEquals("no term", DoubleArray(3), NativeEngine.plotPlaces("x+", "", -5.0, 5.0, 600, 2, 2, false), 0.0)

        val pair = DoubleArray(8)
        assertTrue(NativeEngine.plotRunning("x^(2)", 1.504, 1, 2, 30.0, pair))
        assertArrayEquals("(1,5 | 2,25)", doubleArrayOf(1.5, 2.25), doubleArrayOf(pair[0], pair[4]), 0.0)
        assertFalse("no value", NativeEngine.plotRunning("sqrt(x)", -1.0, 1, 2, 30.0, pair))
        assertTrue(pair.all { it.isNaN() })
    }

    @Test
    fun aFingerFindsTheCurveAndStaysOnIt() {
        val view = doubleArrayOf(-5.0, 5.0, -4.0, 4.0, 40.0, 40.0)
        val place = DoubleArray(3)
        assertTrue(NativeEngine.plotNearest("2", view, 1.0, 2.5, Double.NaN, 0.0, place))
        assertArrayEquals("half a unit above", doubleArrayOf(1.0, 2.0, 20.0), place, 1e-6)
        assertTrue("20 dp to the right", NativeEngine.plotNearest("2", view, 1.5, 2.5, place[0], 20.0, place))
        assertArrayEquals(doubleArrayOf(1.5, 2.0, 20.0), place, 1e-6)
        assertFalse("not on these axes", NativeEngine.plotNearest("x^(2)+50", view, 1.0, 1.0, Double.NaN, 0.0, place))
        assertTrue(place.all { it.isNaN() })
        assertThrows(IllegalStateException::class.java) { NativeEngine.plotNearest("x", DoubleArray(5), 0.0, 0.0, Double.NaN, 0.0, place) }
    }

    @Test
    fun axesAreFittedToTheirFunctions() {
        val axes = doubleArrayOf(-5.0, 5.0, 1.0, -4.0, 4.0, 1.0)
        val fitted = DoubleArray(6)
        assertTrue(NativeEngine.plotFit("x^(2)-3\nx", axes, fitted))
        assertArrayEquals("everything is seen already", axes, fitted, 0.0)
        assertTrue(NativeEngine.plotFit("x^(2)-30", axes, fitted))
        assertTrue("the low point at -30 is on the axis", fitted[3] * fitted[5] <= -30.0)
        assertEquals("as many ticks as before", 8.0, fitted[4] - fitted[3], 0.0)
        assertFalse("no values", NativeEngine.plotFit("sqrt(-1-x^(2))", axes, fitted))
        assertThrows(IllegalStateException::class.java) { NativeEngine.plotFit("x", DoubleArray(6), fitted) }
    }

    @Test
    fun aPlotIsOpenedChangedAndPutBack() {
        val spec = """
            origin 170.04 226.72
            ticks 28.34 28.34
            units 1 1
            area 23.34 99.36 325.74 345.08
            axes ff1f1f1f 0.9
            graph ff1f1f1f 1.4 solid x^(2)-3
            name ff1f1f1f f x^(2)-3
        """.trimIndent()
        val page = open()
        val added = NativeEngine.plotCommit(page, spec, 5_000, dirty)
        // The low point (0 | -3).
        val (x, y) = 170.04f to 226.72f + 3 * 28.34f
        val axes = FloatArray(11)
        assertNull("beside it", NativeEngine.plotAt(page, x + 60f, y, 8f, axes))
        assertTrue(axes.all { it.isNaN() })
        val text = checkNotNull(NativeEngine.plotAt(page, x, y + 5f, 8f, axes))
        assertTrue(text, "graph ff1f1f1f 1.4 solid x^(2)-3" in text.lines() && "name ff1f1f1f f x^(2)-3" in text.lines())
        assertArrayEquals(floatArrayOf(170.04f, 226.72f, 28.34f, 28.34f, 1f, 1f, 23.34f, 99.36f, 325.74f, 345.08f, 1f), axes, 0.01f)

        val pixels = ByteBuffer.allocateDirect(256 * 256 * 4)
        fun seen(flags: Int) = NativeEngine.renderTile(page, NativeEngine.LAYER_INK, 0f, 99f, 0.7f, 256, 256, pixels, flags) == 1
        assertFalse(NativeEngine.plotDrop(page, dirty))
        val before = NativeEngine.pageBoxesRevision(page)
        assertTrue(NativeEngine.plotLift(page, x, y, 8f, dirty))
        assertTrue("tiles can be told apart", NativeEngine.pageBoxesRevision(page) > before)
        assertTrue("everything of it is to be drawn again", dirty[0] < 24f && dirty[2] > 325f)
        assertFalse(seen(NativeEngine.RENDER_SKIP_LIFTED))
        assertTrue("only for who asks", seen(0))
        assertEquals("nothing is different", 0, NativeEngine.plotReplace(page, text, 6_000, dirty))
        assertTrue("it is seen again", dirty[0] < 24f && seen(NativeEngine.RENDER_SKIP_LIFTED))
        assertThrows("not open", IllegalStateException::class.java) { NativeEngine.plotReplace(page, text, 6_000, dirty) }

        assertTrue(NativeEngine.plotLift(page, x, y, 8f, dirty))
        val more = text + "tangent ff1f1f1f 0.9 solid 1; x^(2)-3\n"
        assertEquals("one stroke more", added + 1, NativeEngine.plotReplace(page, more, 6_000, dirty))
        assertTrue("tangent" in checkNotNull(NativeEngine.plotAt(page, x, y, 8f, axes)))
        assertTrue(NativeEngine.undo(page, dirty))
        assertEquals("one step", text, NativeEngine.plotAt(page, x, y, 8f, axes))

        // By its axes, when it is selected.
        assertNull(NativeEngine.plotAt(page, Float.NaN, 0f, 0f, axes))
        NativeEngine.selectAll(page, NativeEngine.KIND_ALL, dirty)
        assertEquals(text, NativeEngine.plotAt(page, Float.NaN, 0f, 0f, axes))
        assertTrue(NativeEngine.plotLift(page, Float.NaN, 0f, 0f, dirty) && NativeEngine.plotDrop(page, dirty))
    }

    @Test
    fun lettersInATermStandForNumbers() {
        assertEquals("ab", NativeEngine.plotLetters("a*x^(2)+b"))
        assertEquals("with their values as well", "ba", NativeEngine.plotLetters("a=1.5|b*x+a"))
        assertEquals("names go first", "a", NativeEngine.plotLetters("a tan(x)"))
        assertEquals("", NativeEngine.plotLetters("a*x+"))
        assertEquals(NativeEngine.PLOT_OK, NativeEngine.plotCheck("a*x^(2)+b"))
        assertEquals("counted behind the values", NativeEngine.PLOT_INCOMPLETE or (2 shl 8), NativeEngine.plotCheck("a=1.5|a*"))
        assertEquals("the sixth letter", NativeEngine.PLOT_LETTERS or (10 shl 8), NativeEngine.plotCheck("a+b+c+d+k+m"))

        val term = "a=1.5|b=-2|a*x^(2)+b"
        assertEquals("2ax", NativeEngine.plotDerivative(term))
        val line = DoubleArray(2)
        assertTrue(NativeEngine.plotTangent(term, 1.0, line))
        assertArrayEquals("3x - 3.5", doubleArrayOf(3.0, -3.5), line, 0.0)
        val reach = DoubleArray(4)
        assertTrue(NativeEngine.plotReach("a=0.5|a", -1.0, 1.0, reach))
        assertArrayEquals(DoubleArray(4) { 0.5 }, reach, 0.0)
        assertTrue(NativeEngine.plotIsEverywhere(term))
        val places = NativeEngine.plotPlaces(term, "b=1|b*x-2", -5.0, 5.0, 600, 2, 2, false)
        assertEquals("two zeros, the low point, a crossing", 4.0, places[0], 0.0)
        val pair = DoubleArray(8)
        assertTrue(NativeEngine.plotRunning(term, 1.0, 1, 2, 30.0, pair))
        assertEquals(-0.5, pair[4], 0.0)
        assertTrue(NativeEngine.plotNearest("a=2|a", doubleArrayOf(-5.0, 5.0, -4.0, 4.0, 40.0, 40.0), 1.0, 2.5, Double.NaN, 0.0, line + 0.0))
        val fitted = DoubleArray(6)
        assertTrue(NativeEngine.plotFit("a=-30|x^(2)+a", doubleArrayOf(-5.0, 5.0, 1.0, -4.0, 4.0, 1.0), fitted))
        assertTrue(fitted[3] * fitted[5] <= -30.0)
    }

    @Test
    fun aSliderIsFoundAndPulled() {
        val spec = """
            origin 170.04 226.72
            ticks 28.34 28.34
            units 1 1
            area 23.34 99.36 325.74 345.08
            axes ff1f1f1f 0.9
            let a 1.5
            let b -2
            graph ff1f1f1f 1.4 solid a*x^(2)+b
            name ff1f1f1f f a*x^(2)+b
            slider ff1f1f1f 1.4 a -3 3 1 440 120
            slider ff1f1f1f 1.4 b -3 3 1 440 165
            keep h1@0
        """.trimIndent()
        val page = open()
        assertEquals(0, NativeEngine.plotKnobs(page).size)
        assertThrows("no place for more decimals", IllegalStateException::class.java) {
            NativeEngine.plotCommit(page, spec.replace("a 1.5", "a 1.23456"), 5_000, dirty)
        }
        val added = NativeEngine.plotCommit(page, spec, 5_000, dirty)
        assertTrue("both sliders are among what was drawn", added > 60 && dirty[2] > 520f)

        val knobs = NativeEngine.plotKnobs(page)
        assertEquals(22, knobs.size)
        val cm = 72f / 2.54f
        assertArrayEquals(floatArrayOf('a'.code.toFloat(), 1.5f, 440f + 1.5f * cm, 120f, 5f, cm), knobs.copyOf(6), 0.01f)
        assertTrue("a = 1,5 above its left end", knobs[6] in 353f..356f && knobs[7] > 100f && knobs[9] < 114f && knobs[8] > 380f)
        assertEquals("whole", 1f, knobs[10], 0f)
        assertArrayEquals(floatArrayOf('b'.code.toFloat(), -2f), knobs.copyOfRange(11, 13), 0f)

        // The knob is pulled to -0.5.
        val axes = FloatArray(11)
        val text = checkNotNull(NativeEngine.plotAt(page, knobs[2], knobs[3], 0f, axes))
        assertTrue(text, listOf("let a 1.5", "let b -2", "keep h1@0", "graph ff1f1f1f 1.4 solid a*x^(2)+b").all { it in text.lines() })
        assertTrue(NativeEngine.plotLift(page, knobs[2], knobs[3], 0f, dirty))
        val pulled = text.replace("let a 1.5", "let a -0.5")
        val frame = pulled.lines().filterNot { it.startsWith("axes") || it.startsWith("slider") || it.startsWith("keep") }.joinToString("\n")
        assertEquals("the graph and the two strokes of its f", 3, ByteBuffer.wrap(NativeEngine.plotPreview(frame)).order(ByteOrder.LITTLE_ENDIAN).int)
        assertTrue(NativeEngine.plotReplace(page, pulled, 6_000, dirty) > 60)
        val now = NativeEngine.plotKnobs(page)
        assertArrayEquals(floatArrayOf(-0.5f, 440f - 0.5f * cm, 120f), now.copyOfRange(1, 4), 0.01f)
        assertArrayEquals("the other one is where it was", knobs.copyOfRange(11, 22), now.copyOfRange(11, 22), 0f)
        assertEquals(pulled.trim(), NativeEngine.plotAt(page, now[2], now[3], 0f, axes)?.trim())
        assertTrue("one step", NativeEngine.undo(page, dirty))
        assertArrayEquals(knobs, NativeEngine.plotKnobs(page), 0f)

        // A tap on "a = 1,5" finds the same plot, a tap on the line none.
        assertEquals(text, NativeEngine.plotAt(page, (knobs[6] + knobs[8]) / 2, (knobs[7] + knobs[9]) / 2, 0f, axes))
        assertNull(NativeEngine.plotAt(page, 440f, 120f, 0f, axes))
    }

    @Test
    fun printedLinesOfAPdfAreFound() {
        val pdf = PdfFixtures.copy("fixture.pdf", dir).path
        val pages = Json.parseToJsonElement(NativePdf.textRows(pdf, intArrayOf(99, 0))).jsonArray.map { it.jsonArray }
        assertEquals("a page that is not there, and one that is", listOf(true, false), pages.map { it.isEmpty() })
        val rows = pages[1].map { it.jsonObject }
        for (row in rows) {
            val (l, t, r, b) = listOf("l", "t", "r", "b").map { row.getValue(it).jsonPrimitive.float }
            val words = row.getValue("w").jsonArray.map { it.jsonPrimitive.float }
            assertTrue("a box on the page of 600 x 800 pt", l in 0f..r && r <= 600f && t in 0f..b && b <= 800f)
            assertEquals("from the first word to the last", l to r, words.first() to words.last())
            assertEquals("both ends of every word", 0, words.size % 2)
        }
        assertEquals("[]", NativePdf.textRows(pdf, intArrayOf()))
        assertThrows(IllegalStateException::class.java) { NativePdf.textRows(File(dir, "missing.pdf").path, intArrayOf(0)) }
    }
}

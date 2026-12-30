package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.Figures
import de.finnbusse.betternotes.testing.HandLettering
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a pupil draws, from the pen on the glass to the page and back: every line comes from a hand that trembles, and only
 * the rest at its end says that it is to be a figure.
 */
internal abstract class WholeWays : SelectionPages() {
    private var hand = Random(15)

    /** 1 mm of the page is [enlarged] mm on the glass, with ([x], [y]) (pt) in its middle. */
    private fun openAt(enlarged: Float, x: Float, y: Float, type: DocumentType = DocumentType.NOTEBOOK, template: PaperTemplate = PaperTemplate.GRID) {
        open(1, type = type, template = template)
        h.configure(tools = { it.copy(active = Tool.PEN) })
        val vp = c.viewport
        vp.place(enlarged * c.density * 160f / 72f, vp.layout.left(0) + x, vp.layout.top(0) + y, vp.focusX, vp.focusY)
        c.onViewportChanged()
        h.advance(20_000)
    }

    private val glass get() = glassMmPerPt(c.viewport.scale, c.density)
    private fun ids() = NativeEngine.elementIds(h.handle).toList()
    private fun handles(id: Long) = Figures.handles(h.handle, id)
    private fun code(id: Long) = Figures.code(h.handle, id)
    private fun stay(ms: Long) = repeat((ms / 8).toInt()) { h.advance(8) }

    /** The pen goes along [way] (pt), about half a mm of the glass from one sample to the next, and trembles; after [rests] of its points it stays for so many ms. */
    private fun draw(way: List<Pt>, rests: Map<Int, Long> = mapOf(way.lastIndex to HELD), tremble: Float = 0.3f) {
        val a = hand.nextFloat() * 6f
        val b = hand.nextFloat() * 6f
        var s = 0f
        fun to(p: Pt) {
            // a slow swing to each side, in mm of the glass
            x = h.sx(p.x + tremble / glass * (0.7f * sin(s / 2.9f + a) + 0.3f * sin(s / 1.1f + b)))
            y = h.sy(p.y + tremble / glass * (0.7f * cos(s / 3.7f + b) + 0.3f * sin(s / 1.3f + a)))
        }
        to(way[0])
        h.press(x, y, PointerKind.STYLUS)
        rests[0]?.let(::stay)
        for (i in 1..way.lastIndex) {
            val p = way[i - 1]
            val q = way[i]
            val mm = hypot(q.x - p.x, q.y - p.y) * glass
            val n = max(1, (mm / 0.5f).roundToInt())
            for (k in 1..n) {
                s += mm / n
                to(Pt(p.x + (q.x - p.x) * k / n, p.y + (q.y - p.y) * k / n))
                h.advance(8)
                h.slide(x, y)
            }
            rests[i]?.let(::stay)
        }
    }

    private fun drawn(way: List<Pt>, rests: Map<Int, Long> = mapOf(way.lastIndex to HELD), tremble: Float = 0.3f): Long {
        val before = ids()
        draw(way, rests, tremble)
        h.lift()
        rest()
        return (ids() - before.toSet()).single()
    }

    private fun way(vararg at: Float) = List(at.size / 2) { Pt(at[2 * it], at[2 * it + 1]) }
    private fun curve(n: Int = 60, at: (Float) -> Pt) = List(n + 1) { at(it / n.toFloat()) }

    /** How far ([x], [y]) is from the line through two handles. */
    private fun off(line: FloatArray, x: Float, y: Float): Float {
        val dx = line[2] - line[0]
        val dy = line[3] - line[1]
        return abs((x - line[0]) * dy - (y - line[1]) * dx) / hypot(dx, dy)
    }

    /** The angle of a triangle at its handle [i], in whole degrees. */
    private fun angleAt(at: FloatArray, i: Int): Int {
        val (a, b) = (0..2).filter { it != i }.map { atan2(at[2 * it + 1] - at[2 * i + 1], at[2 * it] - at[2 * i]) }
        val turn = abs(a - b) * 180f / PI.toFloat()
        return min(turn, 360f - turn).roundToInt()
    }

    /** Four lines on a dotted whiteboard, and a circle that is to fit between them. */
    @Test
    fun aCircleBetweenFourLines() {
        openAt(2f, 0f, 0f, DocumentType.WHITEBOARD, PaperTemplate.DOTTED)
        val g = h.slot().printedLines
        val u = g.dx
        fun p(i: Float, j: Float) = Pt(g.x0 + i * u, g.y0 + j * u)
        val lines = listOf(
            drawn(listOf(p(-2.03f, -3.45f), p(-1.98f, 3.9f))),
            drawn(listOf(p(2.02f, -3.35f), p(1.99f, 5f))),
            drawn(listOf(p(-2.9f, -2.05f), p(2.4f, -2.03f))),
            drawn(listOf(p(-2.95f, 2.03f), p(2.5f, 1.98f))),
        )
        for (id in lines) assertEquals(NativeEngine.SHAPE_LINE, code(id))
        // too high by 3 % and too low, as in the picture
        val circle = drawn(curve { t -> val w = (-0.5 + 2.04 * t) * PI; p(1.96f * cos(w).toFloat(), 0.05f + 2.04f * sin(w).toFloat()) })
        assertEquals(NativeEngine.SHAPE_ELLIPSE, code(circle))
        val at = handles(circle)
        val mx = (at[0] + at[4]) / 2
        val my = (at[1] + at[5]) / 2
        for (i in 0..3) assertEquals("round", 2 * u, hypot(at[2 * i] - mx, at[2 * i + 1] - my), 0.02f)
        for (id in lines) assertEquals("it touches the line", 2 * u, off(handles(id), mx, my), 0.02f)
        assertEquals("its middle is a printed point", 0f, off(floatArrayOf(g.x0, 0f, g.x0, 1f), mx, my), 0.02f)
        assertEquals(0f, off(floatArrayOf(0f, g.y0, 1f, g.y0), mx, my), 0.02f)
        undo()
        assertNull("the circle as it was drawn", NativeEngine.figureState(h.handle, circle))
        undo()
        assertEquals(lines, ids())
    }

    @Test
    fun aTriangleOnSquaresIsPulledAndTakenBack() {
        openAt(1.6f, 300f, 400f)
        val g = h.slot().printedLines
        fun p(i: Float, j: Float) = Pt(g.x0 + i * g.dx, g.y0 + j * g.dy)
        val id = drawn(listOf(p(18f, 31.05f), p(24.1f, 31f), p(20f, 26f), p(17.95f, 30.9f)))
        assertEquals(NativeEngine.SHAPE_TRIANGLE, code(id))
        val as1 = handles(id)
        for (corner in listOf(p(18f, 31f), p(24f, 31f), p(20f, 26f))) assertTrue("a corner lies on the squares at ${corner.x}, ${corner.y}: ${as1.toList()}", (0..2).any { hypot(as1[2 * it] - corner.x, as1[2 * it + 1] - corner.y) < 0.02f })

        // a finger taps its line, the pen pulls the tip to the next crossing but one
        h.advance(20_000)
        val mid = p(21f, 31f)
        h.press(h.sx(mid.x), h.sy(mid.y))
        h.advance(40)
        h.lift()
        rest()
        assertTrue(sel.corners.isOn && sel.corners.count == 3)
        val tip = (0..2).first { hypot(as1[2 * it] - p(20f, 26f).x, as1[2 * it + 1] - p(20f, 26f).y) < 0.02f }
        val to = p(22f, 25f)
        x = h.sx(as1[2 * tip])
        y = h.sy(as1[2 * tip + 1])
        h.press(x, y, PointerKind.STYLUS)
        h.advance(8)
        // what tells a pull from a tap is not made up for; the hand is 0.5 mm off what it means
        val way = hypot(h.sx(to.x) - x, h.sy(to.y) - y)
        val more = 1f + c.input.classifier.touchSlop / 3f / way
        val off = 0.35f / glass * c.viewport.scale
        pull(x + (h.sx(to.x) - x) * more + off, y + (h.sy(to.y) - y) * more + off, steps = 40)
        stay(300)
        val angle = "${angleAt(floatArrayOf(as1[0], as1[1], as1[2], as1[3], as1[4], as1[5]).also { it[2 * tip] = to.x; it[2 * tip + 1] = to.y }, tip)}°"
        assertTrue("the angle in the hand is said, $angle: ${c.marks.numbers()}", angle in c.marks.numbers())
        h.lift()
        h.advance(100)
        assertTrue("and can be read when the hand has gone: ${c.marks.numbers()}", angle in c.marks.numbers())
        rest()
        val as2 = handles(id)
        assertEquals(to.x, as2[2 * tip], 0.02f)
        assertEquals(to.y, as2[2 * tip + 1], 0.02f)
        for (i in 0..2) if (i != tip) assertArrayEquals("the others stay", as1.copyOfRange(2 * i, 2 * i + 2), as2.copyOfRange(2 * i, 2 * i + 2), 0f)

        undo()
        assertArrayEquals(as1, handles(id), 0f)
        undo()
        assertEquals(listOf(id), ids())
        assertNull("the line as it was drawn", NativeEngine.figureState(h.handle, id))
        redo()
        assertArrayEquals(as1, handles(id), 0f)
        redo()
        assertArrayEquals(as2, handles(id), 0f)
    }

    @Test
    fun aRectangleWithARestOnTheWay() {
        openAt(1f, 300f, 400f, template = PaperTemplate.BLANK)
        val corners = way(220f, 340f, 380f, 342f, 381f, 451f, 221f, 450f, 219f, 341f)
        for (rests in listOf(1, 2, 3)) {
            val id = drawn(corners, mapOf(rests to 700L, 4 to HELD))
            assertEquals("a rest at $rests", NativeEngine.SHAPE_RECTANGLE, code(id))
            assertEquals(160f, Figures.side(handles(id), 0).coerceAtLeast(Figures.side(handles(id), 1)), 6f)
            undo()
            assertNull(NativeEngine.figureState(h.handle, id))
            val b = FloatArray(4).also { NativeEngine.pageContentBounds(h.handle, it) }
            assertArrayEquals("all of the drawn line", floatArrayOf(220f, 340f, 380f, 451f), b, 5f)
            undo()
            assertEquals(0, h.count())
        }
    }

    @Test
    fun anAngleAndStairsStandStraight() {
        openAt(1.4f, 300f, 400f, template = PaperTemplate.BLANK)
        fun assertSquare(id: Long, corners: Int) {
            assertEquals(NativeEngine.SHAPE_PATH, code(id))
            val at = handles(id)
            assertEquals(corners, at.size / 2)
            for (i in 1 until corners - 1) {
                val ax = at[2 * i] - at[2 * i - 2]
                val ay = at[2 * i + 1] - at[2 * i - 1]
                val bx = at[2 * i + 2] - at[2 * i]
                val by = at[2 * i + 3] - at[2 * i + 1]
                assertEquals("square at $i", 0f, (ax * bx + ay * by) / (hypot(ax, ay) * hypot(bx, by)), 0.001f)
            }
        }
        assertSquare(drawn(way(230f, 310f, 232f, 430f, 330f, 428f)), 3)
        undo()
        undo()
        assertSquare(drawn(way(220f, 450f, 221f, 415f, 256f, 416f, 255f, 380f, 291f, 381f, 290f, 345f, 326f, 346f)), 7)
    }

    /** The altitude of a triangle begins on its tip, however long the pen aims there. */
    @Test
    fun aLineFromTheCornerOfAnOlderFigure() {
        openAt(1f, 300f, 400f, template = PaperTemplate.BLANK)
        val id = drawn(way(220f, 460f, 390f, 460f, 270f, 340f, 220f, 459f))
        val at = handles(id)
        val tip = (0..2).minByOrNull { at[2 * it + 1] }!!
        val foot = (0..2).filter { it != tip }
        for (aims in listOf(0L, 300L, 700L)) {
            val line = drawn(way(at[2 * tip] + 0.8f, at[2 * tip + 1] - 0.8f, at[2 * tip] + 2f, 459f), mapOf(0 to aims, 1 to HELD))
            assertEquals(2, h.count())
            assertArrayEquals("the triangle stays", at, handles(id), 0f)
            assertEquals(NativeEngine.SHAPE_LINE, code(line))
            val l = handles(line)
            assertEquals("aimed for $aims ms: from the corner", 0f, hypot(l[0] - at[2 * tip], l[1] - at[2 * tip + 1]), 0.02f)
            val side = floatArrayOf(at[2 * foot[0]], at[2 * foot[0] + 1], at[2 * foot[1]], at[2 * foot[1] + 1])
            assertEquals("to the side", 0f, off(side, l[2], l[3]), 0.02f)
            val dot = (l[2] - l[0]) * (side[2] - side[0]) + (l[3] - l[1]) * (side[3] - side[1])
            assertEquals("square to it", 0f, dot / hypot(l[2] - l[0], l[3] - l[1]) / hypot(side[2] - side[0], side[3] - side[1]), 0.001f)
            undo()
            undo()
        }
    }

    @Test
    fun aLineOfWritingWithPausesStaysWriting() {
        openAt(1f, 250f, 400f)
        val strokes = HandLettering.strokes("die kraft ist gleich", 175f, 400f, 9f)
        for ((i, s) in strokes.withIndex()) {
            val before = ids()
            // the pen stays where it is while the next word is thought of
            draw(List(s.xs.size) { Pt(s.xs[it], s.ys[it]) }, if (i % 2 == 0) mapOf(s.xs.lastIndex to 700L) else emptyMap(), tremble = 0f)
            h.lift()
            h.advance(if (i % 5 == 4) 900 else 120)
            val id = (ids() - before.toSet()).single()
            assertNull("the stroke $i of the writing is ink", NativeEngine.figureState(h.handle, id))
        }
        rest()
        assertEquals(strokes.size, h.count())
        assertNull(sel.slot)
    }

    protected companion object {
        const val HELD = 600L
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-" + Devices.TABLET)
internal class WholeWaysE2ETest : WholeWays()

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-" + Devices.PHONE)
internal class WholeWaysOnAPhoneE2ETest : WholeWays()

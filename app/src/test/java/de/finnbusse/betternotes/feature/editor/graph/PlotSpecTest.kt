package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The text of a graph for the engine, and that the engine makes the same of it in the preview and on the page. */
@RunWith(AndroidJUnit4::class)
class PlotSpecTest {
    private val dir: File = Files.createTempDirectory("bn-plot").toFile()
    private val pages = ArrayList<Long>()

    @After
    fun tearDown() {
        pages.forEach { NativeEngine.pageClose(it) }
        dir.deleteRecursively()
    }

    private fun page() = NativeEngine.pageOpen(File(dir, "${pages.size}.bnp").path).also { pages += it }

    private fun sheet(session: GraphSession, exact: Boolean = false) = PlotSheet.of(session, exact = exact)!!

    /** f(x) = x² − 3 with its derivative and the tangent at 1, and g(x) = 0,5x + 1. */
    private fun full() = testSession().press("x² − 3").apply {
        val f = lines.first() as GraphLine.Function
        addDerivative(f)
        addTangent(f)
        "⌫ 1".let { press(it) }
        addFunction()
        press("0 , 5 x + 1")
    }

    @Test
    fun aGraphIsDescribedLineByLine() {
        val s = sheet(full())
        val frame = """
            origin 200.0 300.0
            ticks 28.3465 28.3465
            units 1 1
            area ${200f - 5 * 28.3465f - 5f} ${300f - 4 * 28.3465f - 14f} ${200f + 5 * 28.3465f + 14f} ${300f + 4 * 28.3465f + 5f}
            decimal ,

        """.trimIndent()
        val names = "name ff1f1f1f f x^(2)-3\nname ff1f1f1f f' x^(2)-3\nname ff1b4fd8 g 0,5x+1\n"
        assertEquals(
            frame + "axes ff1f1f1f 0.7\ngraph ff1f1f1f 1.4 solid x^(2)-3\nderivative ff1f1f1f 1.4 dashed x^(2)-3\n" +
                "tangent ff1f1f1f 0.9 solid 1; x^(2)-3\ngraph ff1b4fd8 1.4 solid 0,5x+1\n" + names,
            s.inkText(),
        )
        assertEquals(
            frame + "avoid 1.4 x^(2)-3\navoid-derivative 1.4 x^(2)-3\navoid-tangent 0.9 1; x^(2)-3\navoid 1.4 0,5x+1\naxes ff1f1f1f 0.7\n" + "name fe1f1f1f f x^(2)-3\nname fd1f1f1f f' x^(2)-3\nname fc1b4fd8 g 0,5x+1\n",
            s.axesText(),
        )
        assertEquals(frame + "tangent ff1f1f1f 0.9 solid 0.5; (1-0.250)*(x)+0.250*(x^(2)-3)\n", s.curveText(s.curves[2], PlotTerms.mixed("x", "x^(2)-3", 250), "0.5"))
        assertEquals("their strokes are told apart", listOf(-1, 0, 2), listOf(0xFF1F1F1F, 0xFE1F1F1F, 0xFC1B4FD8).map { PlotSheet.nameOf(it.toInt()) })
        val before = s.area.copy(right = 300f)
        assertTrue(s.axesText(before).contains("\nwithin ${before.left} ${before.top} 300.0 ${before.bottom}\n"))
        assertFalse("nothing is new", s.axesText(s.area).contains("within"))
        assertTrue(sheet(full(), exact = true).inkText().startsWith(frame + "exact\n"))
    }

    @Test
    fun lettersAreRememberedOnceAndLeaveTheirTerms() {
        val session = testSession().press("a x² − b")
        session.countSlider('a', 5)
        session.placeSlider('a', 260f, -60f)
        session.addFunction()
        session.press("a x")
        val s = sheet(session)
        assertEquals("the preview needs the values", listOf("a=1.5|b=1|a*x^(2)-b", "a=1.5|a*x"), s.curves.map { it.term })
        val rows = s.inkText().lines()
        assertEquals(
            listOf("let a 1.5", "let b 1", "graph ff1f1f1f 1.4 solid a*x^(2)-b", "graph ff1b4fd8 1.4 solid a*x", "name ff1f1f1f f a*x^(2)-b", "name ff1b4fd8 g a*x"),
            rows.filter { it.substringBefore(' ') in setOf("let", "graph", "name") },
        )
        assertEquals("b has no place yet", listOf("slider ff1f1f1f 1.4 a -3 3 1 460.0 240.0"), rows.filter { it.startsWith("slider") })
        assertTrue("the engine draws it", NativeEngine.plotCommit(page(), s.inkText(), 1L, FloatArray(4)) > 50)
        assertTrue(NativeEngine.plotPreview(s.axesText()).size > 100)
        for (curve in s.curves) assertTrue(NativeEngine.plotPreview(s.curveText(curve)).size > 100)
        assertTrue("only its own", s.curveText(s.curves[1]).endsWith("let a 1.5\ngraph ff1b4fd8 1.4 solid a*x\n"))
    }

    @Test
    fun aTermInsideOfAnotherOneHasItsValuesInIt() {
        assertEquals("(1.5)*x^(2)-(-3)", PlotTerms.filled("a=1.5|b=-3|a*x^(2)-b"))
        assertEquals("names stay names", "(2)*sin((3)*x)+exp(x)+tan(x)", PlotTerms.filled("n=2|p=3|n*sin(p*x)+exp(x)+tan(x)"))
        assertEquals("x-3", PlotTerms.filled("x-3"))
        val mixed = PlotTerms.mixed("a=1.5|a*x", "a=2|b=1|a*x^(2)+b", 250)
        for (x in listOf(-1.0, 0.5, 3.0)) assertEquals(0.75 * 1.5 * x + 0.25 * (2 * x * x + 1), value(mixed, x), 1e-9)
        val there = PlotTerms.onAxes("k=2|k^(x)", 0.5, 3.0, 1.0)
        for (x in listOf(-1.0, 0.5, 3.0)) assertEquals(3 * Math.pow(2.0, x / 2) + 1, value(there, x), 1e-9)
    }

    @Test
    fun onlyWhatCanBeDrawnIsInIt() {
        assertEquals("nothing typed", emptyList<PlotCurve>(), sheet(testSession()).curves)
        assertTrue(sheet(testSession()).inkText().endsWith("axes ff1f1f1f 0.7\n"))
        val mistake = sheet(testSession().press("x² − 3").press("· 2"))
        assertEquals(listOf("x^(2)-3" to true), sheet(testSession().press("x² · · 2").also { }).curves.map { it.term to it.isPale }.map { "x^(2)-3" to it.second })
        assertEquals("unfinished: the last one stays", listOf("x^(2)-3"), sheet(testSession().press("x² − 3 +")).curves.map { it.term })
        assertFalse(mistake.curves.single().isPale)
        // one function alone has no name
        assertEquals(emptyList<CurveName>(), sheet(testSession().press("x")).names)
        // functions for axes that are ink already
        val added = PlotSheet.of(testSession(drawn = 1).press("x"), PlotArea(1f, 2f, 303.5f, 404f))!!
        assertNull(added.axes)
        assertEquals(PlotArea(1f, 2f, 303.5f, 404f), added.area)
        assertEquals(listOf('g'), added.names.map { it.line.function.letter })
        assertNull("nobody knows what a tick is", PlotSheet.of(testSession(drawn = 1, unitX = null).press("x")))
    }

    @Test
    fun thePreviewIsTheInk() {
        val s = sheet(full())
        val page = page()
        val dirty = FloatArray(4)
        val added = NativeEngine.plotCommit(page, s.inkText(), 1L, dirty)
        assertTrue(added > 40)
        assertEquals("nothing is selected", 0, NativeEngine.selectionBounds(page, FloatArray(4)))
        NativeEngine.selectAll(page, NativeEngine.KIND_ALL, dirty)
        val ink = NativeEngine.exportOutlines(page, NativeEngine.LAYER_INK)
        assertArrayEquals("as one picture", ink, NativeEngine.plotPreview(s.inkText()))
        // and as it is seen: the axes once, each curve by itself
        val strokes = ByteBuffer.wrap(ink).also { it.position(4) }.let { b -> ByteArray(b.remaining()).also(b::get) }
        val opaque = s.names.fold(s.axesText()) { text, n -> text.replaceFirst(Regex("name f[0-9a-e]"), "name ff").also { assertTrue("${n.word}", it != text) } }
        val parts = listOf(opaque) + s.curves.map { s.curveText(it) }
        val seen = parts.map { NativeEngine.plotPreview(it).drop(4).toByteArray() }
        // names of graphs come last on the page and with the axes in the preview
        val curves = seen.drop(1).fold(ByteArray(0)) { a, b -> a + b }
        val at = indexOf(strokes, curves)
        assertTrue("the curves are there byte by byte", at > 0)
        assertArrayEquals("and so is all the rest", seen.first(), strokes.copyOfRange(0, at) + strokes.copyOfRange(at + curves.size, strokes.size))
    }

    private fun indexOf(all: ByteArray, part: ByteArray): Int =
        (0..all.size - part.size step 4).firstOrNull { at -> part.indices.all { all[at + it] == part[it] } } ?: -1

    // ------------------------------------------------------------------------------- terms

    private val pair = DoubleArray(2)

    private fun value(term: String, x: Double): Double {
        assertTrue("$term at $x", NativeEngine.plotTangent(term, x, pair))
        return pair[0] * x + pair[1]
    }

    @Test
    fun aMixtureLiesBetweenItsTerms() {
        assertEquals("x", PlotTerms.mixed("x", "x^(2)", 0))
        assertEquals("x^(2)", PlotTerms.mixed("x", "x^(2)", 1000))
        assertEquals("(1-0.007)*(x)+0.007*(x^(2))", PlotTerms.mixed("x", "x^(2)", 7))
        val twice = PlotTerms.mixed(PlotTerms.mixed("x", "x^(2)", 500), "sin(x)", 250)
        for (x in listOf(-2.0, 0.3, 4.0)) assertEquals(0.75 * (0.5 * x + 0.5 * x * x) + 0.25 * sin(x), value(twice, x), 1e-9)
    }

    @Test
    fun aCurveKeepsItsPlaceOnOtherAxes() {
        // a tick was 1 and is 2 across, was 1 and is 5 up, and the x axis lies a tick lower
        for ((term, f) in mapOf<String, (Double) -> Double>("x^(2)-3" to { x -> x * x - 3 }, "2x*sin(x)" to { x -> 2 * x * sin(x) }, "e^(0,5x)" to { x -> Math.exp(x / 2) })) {
            val there = PlotTerms.onAxes(term, 1 / 2.0, 5.0, 5.0)
            for (tick in listOf(-3.0, 0.5, 2.0)) assertEquals(there, f(tick), value(there, tick * 2) / 5 - 1, 1e-6)
        }
        assertEquals("exp((0.5*x))", PlotTerms.onAxes("exp(x)", 0.5, 1.0, 0.0))
        assertEquals("x-2", PlotTerms.onAxes("x", 1.0, 1.0, -2.0))
        assertEquals("0.318309886", PlotTerms.number(1 / PI))
    }

    // ------------------------------------------------------------------- ticks and words

    @Test
    fun anAxisEndsAtTheTickNextToTheFinger() {
        fun next(now: Int, at: Float, step: Int = 1, least: Int = 1, most: Int = 9) = PlotTicks.next(now, at, step, least, most)
        assertEquals(listOf(5, 5, 6, 6, 5), listOf(5f, 5.55f, 5.65f, 6.4f, 5.35f).let { way -> way.runningFold(5) { now, at -> next(now, at) }.drop(1) })
        assertEquals("never less than one, never beyond the page", listOf(1, 9), listOf(next(5, -3f), next(5, 30f)))
        assertEquals("by five", listOf(5, 5, 10, 10), listOf(5f, 7.9f, 8.1f, 10f).runningFold(5) { now, at -> next(now, at, step = 5, most = 100) }.drop(1))
        assertEquals("from between the steps", 10, next(6, 9.5f, step = 5, most = 100))
        assertEquals(listOf(1, 1, 2, 2, 5, 10, 20), listOf(40f, 12f, 11.9f, 6f, 4f, 1.5f, 0.7f).map(PlotTicks::step))
        assertEquals("8 mm before the edge", 6, PlotTicks.last(6 * 28.3465f + 14f, 14f, 28.3465f))
        assertEquals(5, PlotTicks.last(6 * 28.3465f + 13f, 14f, 28.3465f))
    }

    @Test
    fun rangesAndSlopesAreWrittenAsInABook() {
        assertEquals("−5 ≤ x ≤ 6", PlotWords.range(GraphRange(right = 6), AxisEnd.RIGHT, TickUnit.ONE, ','))
        assertEquals("−2 ≤ y ≤ 2", PlotWords.range(GraphRange(), AxisEnd.TOP, TickUnit(0.5), ','))
        assertEquals("−2,5 ≤ x ≤ 0,5", PlotWords.range(GraphRange(right = 1), AxisEnd.LEFT, TickUnit(0.5), ','))
        assertEquals("−π ≤ x ≤ π/2", PlotWords.range(GraphRange(left = -2, right = 1), AxisEnd.LEFT, TickUnit(PI / 2), ','))
        assertEquals("−2π ≤ x ≤ π", PlotWords.range(GraphRange(left = -2, right = 1), AxisEnd.LEFT, TickUnit.PI_UNIT, ','))
        assertEquals("−100 ≤ y ≤ 0", PlotWords.range(GraphRange(bottom = -5).copy(top = 0), AxisEnd.TOP, TickUnit(20.0), '.'))
        assertEquals("m = 2", PlotWords.slope(2.0, ','))
        assertEquals("m ≈ 0,54", PlotWords.slope(0.5403, ','))
        assertEquals("m = −0.5", PlotWords.slope(-0.5, '.'))
    }

    @Test
    fun drawnAxesAreFoundAgain() {
        for (range in listOf(GraphRange(), GraphRange(0, 7, 0, 3), GraphRange(-3, 1, -2, 6))) {
            val session = testSession(range = range).press("x")
            val page = page()
            val dirty = FloatArray(4)
            NativeEngine.plotCommit(page, sheet(session).inkText(), 1L, dirty)
            assertNull("only what is selected", DrawnAxes.read(page))
            NativeEngine.selectAll(page, NativeEngine.KIND_ALL, dirty)
            val axes = DrawnAxes.read(page)!!
            assertEquals(range, axes.range)
            assertEquals(1, axes.functions)
            assertEquals(TickUnit.ONE to TickUnit.ONE, axes.unitX to axes.unitY)
            assertEquals(200f, axes.originX, 0.01f)
        }
    }
}

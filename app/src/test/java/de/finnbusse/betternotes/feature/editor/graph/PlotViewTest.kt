package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the page goes while the keyboard is open, and where on it the sliders lie. */
class PlotViewTest {
    private val pitch = 22.68f
    private fun line(n: Int) = (3 + n) * pitch

    /** A graph from -5 to 5 with its origin at ([x], [y]) on an A4 page. */
    private fun graph(x: Float, y: Float, range: GraphRange = GraphRange()) = PlotArea.of(x, y, CENTIMETRE, CENTIMETRE, range)

    /** Title and task on a ruled page, the graph below them. */
    private val task = listOf(InkRow(line(0) - 20, line(0) + 6.5f), InkRow(line(2) - 17, line(2) + 2))
    private val ruled = PlotScene(graph(200f, line(9)), rows = task)
    private val squares = PrintedGrid.of(PaperTemplate.GRID, 14.17f, 595f, 842f)
    private val lines = PrintedGrid.of(PaperTemplate.RULED, pitch, 595f, 842f)

    private fun stage(width: Int, height: Int, inset: Int = 0, right: Float = width.toFloat(), lines: Int = 1): PlotStage {
        val form = KeyboardForm(width.dp, height.dp, inset.dp)
        val isNarrow = form.shape == KeyboardShape.PHONE || form.shape == KeyboardShape.SIDE
        val end = if (form.shape == KeyboardShape.SIDE) width - form.surface.value else right
        val bottom = if (form.shape == KeyboardShape.SIDE) height.toFloat() else height - form.heightInWindow(lines).value
        return PlotStage(0f, end, 16f, if (isNarrow) 72f else 73f, bottom, isNarrow, 595f)
    }

    private val PageView.centimetre get() = (scale * CENTIMETRE).toDouble()

    private fun assertAt(message: String, x: Float, y: Float, at: Offset) {
        assertEquals("$message, across", x, at.x, 0.01f)
        assertEquals("$message, down", y, at.y, 0.01f)
    }

    private fun page(ink: (Rect) -> Float = { 0f }, grid: PrintedGrid = lines) = SliderPage(595f, 842f, grid) { ink(it) }
    private fun Offset.box(line: SliderLine = SliderLine(-3, 3)) = SliderSpots.box(line, x, y)

    @Test
    fun aCentimetreIsAsLargeAsTheWindowAllows() {
        for ((stage, centimetre) in listOf(
            stage(1707, 971, right = 1465f) to 47.7, stage(1366, 1024) to 52.1, stage(1280, 800) to 37.7,
            stage(1067, 1610) to 56.1, stage(853, 971) to 44.2, stage(1024, 768) to 26.3,
            stage(412, 915, 24) to 29.1, stage(360, 780, 24) to 23.3,
        )) assertEquals("$stage", centimetre, PlotView.near(stage, ruled).centimetre, 0.5)
    }

    @Test
    fun theTaskAboveTheGraphIsReadWhole() {
        val view = PlotView.near(stage(1707, 971, right = 1465f), ruled)
        assertEquals("the x axis lies where it was drawn", 394.7f, view.top + line(9) * view.scale, 0.5f)
        val (title, task) = task.map { view.top + it.top * view.scale to view.top + it.bottom * view.scale }
        assertTrue("the task stands below the pills", task.first >= 79f)
        assertTrue("the title is hidden behind them", title.first >= 16f && title.second <= 73f)
        assertEquals("the page is in the middle", 1465f / 2, view.left + 595 / 2f * view.scale, 0.01f)
        // text close above the graph costs less
        val near = PlotScene(graph(200f, line(9)), rows = listOf(InkRow(line(1), line(1) + 10), InkRow(line(2) + 8, line(2) + 22)))
        assertTrue(PlotView.near(stage(1707, 971, right = 1465f), near).scale > view.scale)
        // where no line can be seen whole, the graph is as large as it can be
        val dense = PlotScene(graph(200f, line(9)), rows = List(60) { InkRow(it * 5f, it * 5f + 6f) })
        assertEquals(1.98f, PlotView.near(stage(1366, 1024), dense).scale, 0.01f)
    }

    /** Two sliders at the foot of a page: at the smallest scale they allow the graph and both of them just have room. */
    @Test
    fun slidersBelowTheGraphAreSeenDownToTheirNumbers() {
        val stage = stage(1707, 971, right = 1465f)
        val y = 645f
        val below = listOf(Rect(120f, 779f, 302f, 814f), Rect(312f, 779f, 494f, 814f))
        val rows = listOf(InkRow(450f, 451f), InkRow(480f, 481f))
        for (sliders in listOf(below.take(1), below)) {
            val view = PlotView.near(stage, PlotScene(graph(200f, y), sliders, sliders.last(), rows))
            assertTrue("${view.centimetre}", view.centimetre >= 43.99)
            assertTrue("the numbers of a slider are seen", view.top + 814f * view.scale <= stage.bottom - 12f + 0.01f)
            assertTrue("and the upper handle", view.top + (graph(200f, y).top - 11.22f) * view.scale >= stage.barBottom + 23f - 0.01f)
        }
    }

    /** On a full page the axes stand in its lower half, in the middle, and their sliders below them: in the window of the tablet those are seen as well. */
    @Test
    fun slidersBelowAxesInTheMiddleOfAFullPageAreSeen() {
        val y = line(17)
        val area = graph(304f, y)
        // without the bars of the system, and with them
        val stages = listOf(stage(1311, 971), PlotStage(0f, 1311f, 44f, 92f, 971 - KeyboardForm(1707.dp, 971.dp, 24.dp).heightInWindow(1).value, false, 595f))
        for (stage in stages) for (count in 1..2) {
            val boxes = ArrayList<Rect>()
            repeat(count) { boxes += SliderSpots.find(SliderLine(-3, 3), 304f, y, area, boxes, page(), isNarrow = false).box() }
            assertTrue("they lie below them", boxes.all { it.top > area.bottom })
            val view = PlotView.near(stage, PlotScene(area, boxes, boxes.last()))
            val end = view.top + boxes.last().bottom * view.scale
            assertTrue("$count: it ends at $end, the keyboard is at ${stage.bottom}, a centimetre is ${view.centimetre}", end <= stage.bottom)
        }
    }

    /** Beside another notebook, with the panel of the pages open, there is hardly room beside the axes: the slider is there with its knob. */
    @Test
    fun aSliderBesideTheAxesIsSeenInANarrowHalf() {
        val area = graph(191f, line(20), GraphRange(-4, 4, -3, 3))
        val box = SliderSpots.find(SliderLine(-3, 3), 191f, line(20), area, emptyList(), page(), isNarrow = false).box()
        assertTrue("it lies beside them", box.left > area.right)
        val stage = stage(1707, 971, right = 653f)
        val view = PlotView.near(stage, PlotScene(area, listOf(box), box))
        val end = view.left + box.right * view.scale
        assertTrue("it ends at $end, the panel begins at ${stage.right}, a centimetre is ${view.centimetre}", end <= stage.right)
    }

    /** The keyboard goes: the page lies where it was, unless the new graph would not be seen there. Then it goes on by no more than that takes. */
    @Test
    fun afterwardsTheNewGraphIsSeen() {
        val free = Rect(0f, 100f, 1311f, 971f)
        val scene = PlotScene(graph(200f, 300f), listOf(Rect(380f, 290f, 560f, 325f)))
        val before = PageView(1.98f, 66f, 110f)
        assertEquals("it is seen", before, PlotView.back(before, scene, free, 1f))
        for ((top, end) in listOf(700f to "below", -900f to "above")) {
            val from = before.copy(top = top)
            val at = PlotView.back(from, scene, free, 1f)
            assertEquals("as large as before", from.scale to from.left, at.scale to at.left)
            val seen = at.top + (scene.graph.top - 11.22f) * at.scale to at.top + scene.graph.bottom * at.scale
            assertTrue("$end: $seen", seen.first >= 112f - 0.01f && seen.second <= 959f + 0.01f)
            assertEquals("$end: no farther than that", 0f, minOf(seen.first - 112f, 959f - seen.second), 0.01f)
        }
        // one that is too large for the window fills it
        val large = PlotView.back(PageView(6f, -300f, 600f), scene, free, 1f)
        assertEquals(112f, large.top + (scene.graph.top - 11.22f) * 6f, 0.01f)
    }

    /** The page is full, and the first free place for the sliders is far down: while a recording runs they cannot be seen beside the axes, and the title is not pushed under its bar for them. */
    @Test
    fun thePageStaysForSlidersThatAreOutOfSightAnyway() {
        val free = PlotStage(0f, 1311f, 44f, 92f, 971 - KeyboardForm(1707.dp, 971.dp, 24.dp).heightInWindow(1).value, false, 595f)
        val recording = free.copy(barBottom = 168f)
        val title = InkRow(80f, 108f, listOf(Reach(54f, 230f), Reach(485f, 521f)))
        val boxes = listOf(484f, 535f).map { SliderSpots.box(SliderLine(-3, 3), 361f, it) }
        val alone = PlotScene(graph(389f, 229.5f, GraphRange(-4, 4, -3, 3)), rows = listOf(title, InkRow(135f, 158f)))
        val scene = PlotScene(alone.graph, boxes, boxes.last(), alone.rows)
        val still = PlotView.near(recording, alone)
        assertTrue("$still", still.top + title.top * still.scale >= recording.barBottom)
        assertEquals("it stays where it was before the letters came", still, PlotView.near(recording, scene))
        // without the bar there is room for them
        val view = PlotView.near(free, scene)
        assertTrue("$view", view.top + boxes.last().bottom * view.scale <= free.bottom)
        // and one whose knob can be seen has the page go up for it
        val near = SliderSpots.box(SliderLine(-3, 3), 361f, 365f)
        val seen = PlotView.near(recording, PlotScene(alone.graph, listOf(near) + boxes, near, alone.rows))
        assertTrue("$seen", seen.top + near.center.y * seen.scale < recording.bottom)
    }

    /** Hardly a gap is between two lines, and there is no room for a whole one more: the pills hide all but the tails of one. */
    @Test
    fun ofLinesThatTouchTheLeastIsCut() {
        val stage = stage(1707, 971)
        val rows = listOf(InkRow(80f, 110f), InkRow(134f, 158f), InkRow(160f, 184f))
        val view = PlotView.near(stage, PlotScene(graph(200f, 331.5f), rows = rows))
        val (_, hidden, whole) = rows.map { view.top + it.top * view.scale to view.top + it.bottom * view.scale }
        assertEquals(stage.barBottom, hidden.second, 2.5f)
        assertTrue("the last one is read whole", whole.first > stage.barBottom)
    }

    /** A worksheet: a printed grid, higher than the window has room above the graph, and two lines of a task below it. */
    @Test
    fun aPictureMayGoOnBehindThePillsSoThatTheTaskIsReadWhole() {
        val stage = stage(1707, 971)
        val grid = InkRow(40f, 240f)
        val lines = listOf(InkRow(262f, 276f), InkRow(296f, 310f))
        val scene = PlotScene(graph(200f, 480f), rows = listOf(grid) + lines)
        val at = PlotView.near(stage, scene)
        assertTrue("${at.centimetre}", at.centimetre >= 45)
        assertTrue("the last line is seen whole", at.top + lines[1].top * at.scale >= stage.barBottom)
        assertTrue("nothing of the picture looks out", at.top + grid.bottom * at.scale <= stage.barBottom)
        assertEquals(PlotView.Cut.NOTHING, PlotView.cut(stage, scene, emptyList(), at))
        val higher = at.copy(top = stage.barBottom - lines[0].top * at.scale - 10)
        assertEquals("half of the first line", PlotView.Cut.LINE, PlotView.cut(stage, scene, emptyList(), higher))
    }

    /** The heading is behind the pills, but between them one looks at the page: the date there is seen whole or not at all. */
    @Test
    fun noPillCutsAWord() {
        val stage = stage(1707, 971, right = 1465f)
        val date = Reach(500f, 536f)
        fun scene(vararg words: Reach) = PlotScene(ruled.graph, rows = listOf(task[0].copy(words = listOf(Reach(60f, 170f)) + words), task[1].copy(words = listOf(Reach(60f, 160f)))))
        val before = PlotView.near(stage, scene())
        fun PageView.at(word: Reach) = left + word.from * scale to left + word.to * scale
        // in the middle of the date the first pill ends
        val (from, to) = before.at(date)
        val pills = listOf(Cover(stage.barTop, stage.barBottom, listOf(Reach(0f, 16f), Reach((from + to) / 2, (from + to) / 2 + 100f), Reach(1449f, 1465f))))
        assertEquals("it would be cut", PlotView.Cut.WORD, PlotView.cut(stage, scene(date), pills, before))
        val view = PlotView.near(stage, scene(date), pills)
        assertEquals("$view", PlotView.Cut.NOTHING, PlotView.cut(stage, scene(date), pills, view))
        assertEquals("the page gets no smaller for it, it lies a little to the side", before.scale, view.scale)
        assertTrue("${before.left} ${view.left}", abs(view.left - before.left) in 8f..60f)
        // a word that no place helps is no reason to lie anywhere else
        val wide = Reach(30f, 560f)
        assertEquals(before, PlotView.near(stage, scene(wide), listOf(Cover(stage.barTop, stage.barBottom, listOf(Reach(700f, 800f))))))
    }

    /** A task of nine lines with a date beside its title, the graph below it and two sliders at its side. */
    private fun written(vararg sliders: Rect) = PlotScene(
        graph(200f, 566.93f, GraphRange(-4, 5, -3, 4)).copy(left = 58.6f, top = 433.6f, right = 361.1f, bottom = 679.4f), sliders.toList(), sliders.lastOrNull(),
        listOf(
            InkRow(80f, 110f, listOf(Reach(52f, 232f), Reach(486f, 522f))), InkRow(134f, 158f, listOf(Reach(54f, 256f))), InkRow(160f, 184f, listOf(Reach(52f, 184f))),
            InkRow(210f, 236f, listOf(Reach(54f, 220f))), InkRow(238f, 258f, listOf(Reach(54f, 116f))), InkRow(288f, 308f, listOf(Reach(54f, 212f))),
            InkRow(314f, 334f, listOf(Reach(54f, 244f))), InkRow(364f, 388f, listOf(Reach(54f, 268f))), InkRow(390f, 410f, listOf(Reach(54f, 134f))),
        ),
    )
    private val atItsSide = arrayOf(Rect(385.7f, 466.3f, 567.8f, 501.4f), Rect(385.7f, 517.3f, 567.8f, 552.4f))

    /** Below the pills the bar of a recording lies over the page: what one sees between the two, or beside the bar, is no half line and no half word. */
    @Test
    fun theBarOfARecordingCutsNothingEither() {
        class Case(val name: String, val stage: PlotStage, val first: Float, val second: Float, val end: Float, val bar: Rect, val cut: List<Int>)
        val lying = PlotStage(0f, 982.4f, 40f, 168f, 488f, false, 595f)
        val upright = PlotStage(0f, 576f, 40f, 168f, 824f, false, 595f)
        val phone = PlotStage(0f, 519f, 40f, 168f, 412f, true, 595f)
        for (case in listOf(
            Case("the pages at the right of a tablet", PlotStage(0f, 1315.2f, 40f, 168f, 602.7f, false, 595f), 1059.3f, 1067.3f, 1299.3f, Rect(491.3f, 104f, 823.9f, 168f), listOf(0, 0)),
            Case("a small tablet", lying, 726f, 734f, 966f, Rect(323f, 104f, 659f, 168f), listOf(0, 0)),
            Case("held upright, the pages at its side", upright, 240f, 372f, 560f, Rect(120f, 104f, 456f, 168f), listOf(0, 0)),
            Case("the same with the player", upright.copy(barBottom = 216f), 240f, 372f, 560f, Rect(16f, 104f, 560f, 216f), listOf(0, 0)),
            // there the tail of a line is seen between the bars: more is not to be had
            Case("a phone that lies", phone, 271f, 279f, 511f, Rect(91.5f, 104f, 427.5f, 168f), listOf(1, 1)),
        )) for ((scene, most) in listOf(written(), written(*atItsSide)).zip(case.cut)) {
            val stage = case.stage
            val solid = listOf(Rect(16f, 40f, case.first, 96f), Rect(case.second, 40f, case.end, 96f), case.bar)
            fun PageView.cut(): Int = scene.rows.sumOf { row ->
                row.words.count { word ->
                    val at = Rect(left + word.from * scale, top + row.top * scale, left + word.to * scale, top + row.bottom * scale)
                    val isOut = at.bottom <= 0f || at.right <= stage.left || at.left >= stage.right || solid.any { at.left >= it.left && at.right <= it.right && at.top >= it.top && at.bottom <= it.bottom }
                    !isOut && (at.top < 0f || at.left < stage.left || at.right > stage.right || solid.any(at::overlaps))
                }
            }
            val gaps = listOf(Reach(0f, 16f), Reach(case.first, case.second), Reach(case.end, stage.right))
            val covers = listOf(Cover(40f, 96f, gaps), Cover(104f, stage.barBottom, listOf(Reach(0f, case.bar.left), Reach(case.bar.right, stage.right))))
            val view = PlotView.near(stage, scene, covers)
            assertEquals("${case.name}: $view", most, view.cut())
            assertEquals(case.name, most == 0, PlotView.cut(stage, scene, covers, view) == PlotView.Cut.NOTHING)
            // and where nothing is cut nothing touches the bar
            if (most == 0) for (row in scene.rows) for (word in row.words) {
                val at = Rect(view.left + word.from * view.scale, view.top + row.top * view.scale, view.left + word.to * view.scale, view.top + row.bottom * view.scale)
                assertTrue("${case.name}: $at", !case.bar.inflate(3f).overlaps(at) || at.left >= case.bar.left && at.right <= case.bar.right)
            }
            // for whoever only knows of the pills all is well where the bar cuts a line
            val blind = PlotView.near(stage, scene, listOf(Cover(40f, stage.barBottom, gaps)))
            assertTrue("${case.name}: ${blind.cut()} are cut, and ${view.cut()}", if (stage == lying) blind.cut() > 0 else view.cut() <= blind.cut())
            assertTrue("${case.name}: ${blind.centimetre} ${view.centimetre}", view.scale >= (if (stage.isNarrow) .9f else .8f) * blind.scale)
            assertTrue("the graph is seen", view.top + scene.graph.top * view.scale >= stage.barBottom && view.top + scene.graph.bottom * view.scale <= stage.bottom)
        }
    }

    /**
     * A phone with a graph at the right of a full page, whose lines begin beyond the left edge of the window: no place shows them whole. For a word less
     * that is cut the page does not slip to the side there, until the table takes a quarter of the window.
     */
    @Test
    fun onAPhoneTheGraphStaysInTheMiddle() {
        val sliders = listOf(Rect(283.4f, 593.8f, 465.5f, 628.9f), Rect(283.4f, 644.8f, 465.5f, 679.9f))
        val scene = PlotScene(graph(413.4f, 461.96f, GraphRange(-4, 4, -2, 4)).copy(top = 334.5f, bottom = 523.5f), sliders, sliders.last(), written().rows.filter { it.bottom <= 334.5f })
        val pills = Cover(32f, 88f, listOf(Reach(0f, 8f), Reach(231f, 260f), Reach(404f, 412f)))
        for ((name, bar) in listOf("a recording" to Cover(96f, 160f, listOf(Reach(0f, 39f), Reach(373f, 412f))), "the player" to Cover(96f, 208f, listOf(Reach(0f, 8f), Reach(404f, 412f))))) {
            val stage = PlotStage(0f, 412f, 32f, bar.bottom, 503f, true, 595f)
            val view = PlotView.near(stage, scene, listOf(pills, bar))
            assertEquals("$name: $view", 206f, view.left + (scene.graph.left + scene.graph.right) / 2 * view.scale, 10f)
            assertTrue("$name: ${412f - view.left - 595 * view.scale} of the table are seen", 412f - view.left - 595 * view.scale < 412 * .16f)
        }
    }

    /** A recording begins while the graph is being built: the page goes on until no line is cut by the bar, and not only so far that the axes are seen. */
    @Test
    fun theBarThatComesPushesNoLineInHalf() {
        val before = PlotStage(0f, 1465f, 16f, 72f, 627f, false, 595f)
        val stage = before.copy(barBottom = 144f)
        val pills = Cover(16f, 72f, listOf(Reach(0f, 16f), Reach(900f, 1200f), Reach(1449f, 1465f)))
        val covers = listOf(pills, Cover(80f, 144f, listOf(Reach(0f, 564f), Reach(900f, 1465f))))
        for (y in listOf(470f, 480f, 490f, 500f)) {
            val lines = List(9) { InkRow(100f + it * 30, 122f + it * 30, listOf(Reach(54f, 260f + it * 10))) }
            val scene = PlotScene(graph(200f, y, GraphRange(-3, 3, -3, 3)), rows = lines)
            val view = PlotView.near(before, scene, listOf(pills))
            if (PlotView.isSeen(stage, scene, view)) continue
            val way = PlotView.makeWay(stage, scene, covers, view, focus = null, isMoved = false)!!
            assertEquals("$y: $way", PlotView.cut(stage, scene, covers, PlotView.near(stage, scene, covers)), PlotView.cut(stage, scene, covers, way))
            assertTrue(PlotView.isSeen(stage, scene, way))
            // where somebody has put the page it only makes room
            assertEquals(view.scale, PlotView.makeWay(stage, scene, covers, view, focus = null, isMoved = true)!!.scale)
        }
    }

    /** A low window with the bar of a recording, on a full page: the free places for sliders are below the graph, and what cannot be seen cannot be pulled. */
    @Test
    fun inALowWindowASliderBelowTheGraphIsSeen() {
        val full = listOf(InkRow(80f, 110f, listOf(Reach(52f, 232f), Reach(486f, 522f))))
        val at = graph(200f, 566.93f).copy(left = 271.2f, top = 130.5f, right = 517f, bottom = 319.5f)
        val near = Rect(269.2f, 389.8f, 451.3f, 424.9f)
        val far = Rect(269.2f, 593.8f, 451.3f, 628.9f)
        for (stage in listOf(PlotStage(0f, 519f, 40f, 168f, 412f, true, 595f), PlotStage(0f, 982.4f, 40f, 168f, 488f, false, 595f))) {
            val alone = PlotView.near(stage, PlotScene(at, rows = full))
            val view = PlotView.near(stage, PlotScene(at, listOf(near, far), far, full))
            assertTrue("$stage: its knob and its numbers", view.top + near.bottom * view.scale <= stage.bottom)
            assertTrue("$stage: ${alone.centimetre} ${view.centimetre}", view.scale >= .75f * alone.scale)
            assertTrue("$stage: the tip of the graph", view.top + at.top * view.scale >= stage.barBottom)
            // for the one that is far down, and held, the page does not become too small
            assertTrue(view.top + far.top * view.scale > stage.bottom)
        }
    }

    @Test
    fun norDoesTheSideOfTheWindow() {
        val stage = stage(1067, 1610)
        // it is new, and lies as far to the left as its handle allows
        val at = graph(150f, line(9))
        val far = listOf(task[0], task[1].copy(words = listOf(Reach(60f, 170f), Reach(500f, 536f))))
        val cut = PlotView.near(stage, PlotScene(at, rows = task))
        assertTrue("the date is cut", cut.left + 536 * cut.scale > 1067 && cut.left + 500 * cut.scale < 1067)
        val view = PlotView.near(stage, PlotScene(at, rows = far))
        assertTrue("$view", view.left + 536 * view.scale <= 1067)
        assertTrue("${view.centimetre}", view.centimetre in 45.0..cut.centimetre)
    }

    @Test
    fun theLowerHandleAndThePillOfAPointHaveRoom() {
        for (stage in listOf(stage(1707, 971), stage(1280, 800), stage(853, 971), stage(412, 915, 24), stage(360, 780, 24), stage(915, 412))) {
            val scene = PlotScene(graph(200f, 300f))
            val view = PlotView.near(stage, scene)
            assertTrue("$stage below", view.top + scene.graph.bottom * view.scale <= stage.bottom - 12 - 21 + 0.1f)
            assertTrue("$stage above", view.top + scene.graph.top * view.scale >= stage.barBottom + 52)
            assertTrue("$stage left: the middle of the handle", view.left + scene.graph.left * view.scale - 15 >= 31.9f)
        }
        // at the upper edge of a page nothing opens above it but a narrow strip
        val high = PlotView.near(stage(1707, 971), PlotScene(graph(200f, 150f)))
        assertTrue(high.top <= 81.01f)
    }

    @Test
    fun aGraphAtTheEdgeOfThePageComesIntoTheWindow() {
        val stage = stage(1707, 971, right = 846f)
        val scene = PlotScene(graph(150f, 400f))
        val view = PlotView.near(stage, scene)
        assertEquals("the handle 34 from the edge", 49f, view.left + scene.graph.left * view.scale, 0.1f)
    }

    @Test
    fun slidersBelongToWhatHasToFit() {
        val at = SliderSpots.find(SliderLine(-3, 3), 200f, line(9), ruled.graph, emptyList(), page(), isNarrow = false)
        val scene = PlotScene(ruled.graph, listOf(at.box()), at.box(), task)
        val full = PlotView.near(stage(1707, 971, right = 1465f), scene)
        assertEquals("where there is room nothing changes", 47.67, full.centimetre, 0.1)
        assertEquals("its first tick", 883.3f, full.left + (at.x - 3 * CENTIMETRE) * full.scale, 0.6f)
        assertEquals("its last tick", 1169.3f, full.left + (at.x + 3 * CENTIMETRE) * full.scale, 0.6f)
        // half a window beside another notebook
        val half = PlotView.near(stage(1707, 971, right = 845.5f), scene)
        assertEquals(43.7, half.centimetre, 0.5)
        assertTrue("all of the slider is seen", half.left + at.box().right * half.scale <= 845.5f)
        // with a phone lying down
        val side = PlotView.near(stage(915, 412), scene)
        assertEquals(25.6, side.centimetre, 0.5)
        assertTrue(side.left + at.box().right * side.scale <= 519f)
    }

    @Test
    fun onAPhoneSlidersBelowMakeItSmallerButNotTooSmall() {
        val graph = graph(191.2f, 262f)
        val boxes = ArrayList<Rect>()
        repeat(2) { boxes += SliderSpots.find(SliderLine(-3, 3), 191.2f, 262f, graph, boxes, page(grid = squares), isNarrow = true).box() }
        assertTrue(boxes.all { it.top > graph.bottom })
        assertEquals(27.0, PlotView.near(stage(412, 915, 24), PlotScene(graph, boxes)).centimetre, 0.5)
        // five have no room: the graph and the one that is held come first
        repeat(3) { boxes += SliderSpots.find(SliderLine(-3, 3), 191.2f, 262f, graph, boxes, page(grid = squares), isNarrow = true).box() }
        val stage = stage(412, 915, 24)
        val held = PlotView.near(stage, PlotScene(graph, boxes, first = boxes[1]))
        assertEquals(27.0, held.centimetre, 0.5)
        assertTrue(held.top + boxes[1].bottom * held.scale <= stage.bottom)
        assertTrue("never smaller than this for them", PlotView.near(stage, PlotScene(graph, boxes, first = boxes[4])).centimetre >= 23.99)
    }

    /** Title, task, graph and two sliders on squares: a little smaller, and nobody has to guess what the title was. */
    @Test
    fun onAPhoneTheTitleIsReadWholeToo() {
        val stage = stage(412, 915, 24)
        val sliders = listOf(Rect(32f, 408f, 208f, 450f), Rect(32f, 452f, 208f, 494f))
        fun scene(vararg rows: InkRow) = PlotScene(graph(177f, 258f), sliders, sliders.last(), rows.toList())
        val largest = PlotView.near(stage, scene()).centimetre
        val written = scene(InkRow(48f, 74f), InkRow(96f, 114f))
        val at = PlotView.near(stage, written)
        assertEquals(PlotView.Cut.NOTHING, PlotView.cut(stage, written, emptyList(), at))
        assertTrue("$largest ${at.centimetre}", at.centimetre < largest && at.centimetre >= .9 * largest)
        assertTrue("the numbers of the lower slider", at.top + 494f * at.scale <= stage.bottom - 12f + .01f)
    }

    @Test
    fun aBoardHasNoEdgesButTheGraphComesToTheMiddle() {
        val stage = stage(1707, 971).copy(pageWidth = 0f)
        val scene = PlotScene(graph(5000f, -3000f))
        val view = PlotView.near(stage, scene)
        val middle = view.left + (scene.graph.left + scene.graph.right) / 2 * view.scale
        assertEquals(1707f / 2, middle, 12f)
    }

    @Test
    fun thePageMakesRoomByTheShortestWay() {
        val stage = stage(1707, 971)
        val scene = PlotScene(graph(200f, 300f))
        val view = PlotView.near(stage, scene)
        assertNull("all is seen", PlotView.makeRoom(stage, scene, view))
        // a keyboard with one more line
        val higher = stage.copy(bottom = stage.bottom - 40)
        val moved = PlotView.makeRoom(higher, scene, view)!!
        assertEquals("up by what is missing", view.top - 40, moved.top, 0.1f)
        assertEquals(view.left to view.scale, moved.left to moved.scale)
        // too large for the window: only what is asked for is seen
        val huge = PageView(6f, -500f, -600f)
        assertNull(PlotView.makeRoom(stage, scene, huge))
        val handle = Rect(195f, 410f, 205f, 420f)
        val shown = PlotView.makeRoom(stage, scene, huge, handle)!!
        assertTrue(shown.top + handle.bottom * 6 <= stage.bottom)
    }

    /** A page that was moved by hand stays as long as all is seen, and is brought back when a new graph has to be. */
    @Test
    fun itIsKnownWhetherAllIsSeen() {
        val stage = stage(1707, 971)
        val scene = PlotScene(graph(200f, 300f))
        val view = PlotView.near(stage, scene)
        assertTrue(PlotView.isSeen(stage, scene, view))
        assertTrue("a little further down there is still room", PlotView.isSeen(stage, scene, view.copy(top = view.top - 5)))
        assertFalse("under the keyboard", PlotView.isSeen(stage, scene, view.copy(top = view.top + 200)))
        assertFalse("over the left edge", PlotView.isSeen(stage, scene, view.copy(left = -300f)))
        assertTrue("wherever it lies it has room as large as this", PlotView.hasRoom(stage, scene, view.scale))
        assertFalse(PlotView.hasRoom(stage, scene, view.scale * 2))
        assertFalse("and then not all is seen, wherever it lies", PlotView.isSeen(stage, scene, view.copy(scale = view.scale * 2)))
    }

    @Test
    fun aViewIsTurnedIntoPixels() = assertEquals(PageView(3f, 20f, -30f), PageView(1.5f, 10f, -15f).inPx(2f))

    @Test
    fun aSliderLiesRightOfTheGraphOnAPrintedLine() {
        val first = SliderSpots.find(SliderLine(-3, 3), 200f, line(9), ruled.graph, emptyList(), page(), isNarrow = false)
        assertEquals("its ink begins here", 380.67f, first.box().left, 1f)
        assertTrue("and ends here", first.box().right in 559.33f..563f)
        assertEquals("on a line, about 60 below the tip of the y axis", line(6), first.y, 0.01f)
        val second = SliderSpots.find(SliderLine(-3, 3), 200f, line(9), ruled.graph, listOf(first.box()), page(), isNarrow = false)
        assertAt("two lines further down, with the same left edge", first.x, line(8), second)
        val whole = SliderSpots.find(SliderLine(0, 6), 200f, line(9), ruled.graph, listOf(first.box(), second.box()), page(), isNarrow = false)
        assertEquals(first.box().left, whole.box(SliderLine(0, 6)).left, 0.01f)
        assertEquals(line(10), whole.y, 0.01f)
    }

    @Test
    fun onSquaresItsTicksLieOnPrintedLinesToo() {
        val x0 = 7.015f + 13 * 14.17f
        val y0 = squares.y0 + 16 * 14.17f
        val area = graph(x0, y0)
        val a = SliderSpots.find(SliderLine(-3, 3), x0, y0, area, emptyList(), page(grid = squares), isNarrow = false)
        val b = SliderSpots.find(SliderLine(-3, 3), x0, y0, area, listOf(a.box()), page(grid = squares), isNarrow = false)
        for (at in listOf(a, b)) {
            assertEquals(0f, Math.IEEEremainder((at.x - squares.x0).toDouble(), 14.17).toFloat(), 0.01f)
            assertEquals(0f, Math.IEEEremainder((at.y - squares.y0).toDouble(), 14.17).toFloat(), 0.01f)
        }
        assertEquals("three squares", 3 * 14.17f, b.y - a.y, 0.01f)
        val plain = PrintedGrid.of(PaperTemplate.BLANK, 0f, 595f, 842f)
        val c = SliderSpots.find(SliderLine(-3, 3), 200f, 300f, graph(200f, 300f), emptyList(), page(grid = plain), isNarrow = false)
        assertEquals("anywhere on white paper", 300f - 127.4f + 60f, c.y, 0.1f)
        val d = SliderSpots.find(SliderLine(-3, 3), 200f, 300f, graph(200f, 300f), listOf(c.box()), page(grid = plain), isNarrow = false)
        assertEquals(42.5f, d.y - c.y, 0.1f)
    }

    @Test
    fun itLiesOnNoInk() {
        val written = Rect(400f, line(5) - 10, 560f, line(7))
        val ink = { area: Rect -> if (area.overlaps(written)) 1f else 0f }
        val beside = SliderSpots.find(SliderLine(-3, 3), 200f, line(9), ruled.graph, emptyList(), page(ink), isNarrow = false)
        assertEquals("below what is written there", line(9), beside.y, 0.01f)
        // the graph reaches to the right edge of the page
        val wide = graph(400f, line(9))
        val below = SliderSpots.find(SliderLine(-3, 3), 400f, line(9), wide, emptyList(), page(), isNarrow = false)
        assertTrue(below.y >= wide.bottom + 45)
        assertEquals("the first tick below the end of the axis", wide.left + 5, below.x - 3 * CENTIMETRE, 0.01f)
        // the page is full on both sides: where the least is
        val full = { area: Rect -> if (area.bottom < 700f) 5f else if (area.right < 300f) 1f else 3f }
        val least = SliderSpots.find(SliderLine(-3, 3), 400f, line(9), wide, emptyList(), page(full), isNarrow = false)
        assertTrue("$least", least.box().bottom >= 700f && least.box().right < 300f)
    }

    /** A sheet with a printed task has no lines of its own: the first slider says where they are level. */
    @Test
    fun atTheFootOfASheetWithoutLinesTheyAreLevelToo() {
        val area = graph(230f, 645.3f)
        val sheet = page(grid = PrintedGrid.of(PaperTemplate.BLANK, 14.17f, 595f, 842f))
        val a = SliderSpots.find(SliderLine(-3, 3), 230f, 645.3f, area, emptyList(), sheet, isNarrow = false)
        val b = SliderSpots.find(SliderLine(-3, 3), 230f, 645.3f, area, listOf(a.box()), sheet, isNarrow = false)
        assertEquals("$a $b", a.y, b.y, 0.01f)
        assertTrue("${a.box()} ${b.box()}", b.box().left > a.box().right)
    }

    @Test
    fun atTheFootOfAPageTwoStandBesideEachOtherWithRoomBetween() {
        // no room to the right of the graph, and below it for one line only
        val wide = graph(300f, 640f)
        val a = SliderSpots.find(SliderLine(-3, 3), 300f, 640f, wide, emptyList(), page(grid = squares), isNarrow = false)
        val b = SliderSpots.find(SliderLine(-3, 3), 300f, 640f, wide, listOf(a.box()), page(grid = squares), isNarrow = false)
        assertEquals("the first begins where the x axis does", wide.left + PlotArea.TAIL_PT, a.x - 3 * CENTIMETRE, squares.dx / 2 + 0.1f)
        assertEquals(a.y, b.y, 0.01f)
        assertTrue("${a.box()} ${b.box()}", b.box().left - a.box().right in 6f..6f + squares.dx)
        for (at in listOf(a, b)) assertTrue(!at.box().overlaps(Rect(wide.left, wide.top, wide.right, wide.bottom)))
    }

    @Test
    fun anAxisThatGrowsPushesItAway() {
        val line = SliderLine(-3, 3)
        val at = SliderSpots.find(line, 200f, 300f, graph(200f, 300f), emptyList(), page(), isNarrow = false)
        assertFalse(SliderSpots.isInTheWay(line, at.x, at.y, graph(200f, 300f)))
        assertTrue(SliderSpots.isInTheWay(line, at.x, at.y, graph(200f, 300f, GraphRange(right = 6))))
        val below = SliderSpots.find(line, 200f, 300f, graph(200f, 300f), emptyList(), page(), isNarrow = true)
        assertFalse(SliderSpots.isInTheWay(line, below.x, below.y, graph(200f, 300f)))
        assertTrue(SliderSpots.isInTheWay(line, below.x, below.y, graph(200f, 300f, GraphRange(bottom = -6))))
    }

    @Test
    fun itsLineGrowsOnlyWhereThereIsRoom() {
        val now = SliderLine(-3, 3)
        val area = graph(150f, 300f, GraphRange(-3, 3, -4, 4))
        val at = SliderSpots.find(now, 150f, 300f, area, emptyList(), page(), isNarrow = false)
        fun room(to: SliderLine, page: SliderPage = page(), others: List<Rect> = emptyList()) = SliderSpots.hasRoom(now, to, at.x, at.y, area, others, page)
        assertTrue(room(SliderLine(-3, 5)))
        assertFalse("over the edge of the page", room(SliderLine(-3, 9)))
        assertFalse("into the graph", room(SliderLine(-5, 3)))
        val word = Rect(at.x + 4 * CENTIMETRE, at.y - 5, at.x + 4.5f * CENTIMETRE, at.y + 5)
        assertFalse("over what is written", room(SliderLine(-3, 5), page({ if (it.overlaps(word)) 1f else 0f })))
        assertFalse(room(SliderLine(-3, 5), others = listOf(word)))
        val under = Rect(at.x - 5, at.y - 5, at.x + 5, at.y + 5)
        assertTrue("what it lies on already does not count", room(SliderLine(-3, 4), page({ if (it.overlaps(under)) 1f else 0f })))
    }

    @Test
    fun aFingerLaysItOnALineAndUnderAnother() {
        val line = SliderLine(-3, 3)
        val other = SliderSpots.box(SliderLine(0, 6), 300f, line(5))
        val below = 300f + 3 * CENTIMETRE
        assertAt("on both", below, line(8), SliderSpots.caught(line, below + 4f, line(8) - 3f, listOf(other), lines, reach = 5f))
        assertAt("too far away for both", below + 7f, line(8) - 9f, SliderSpots.caught(line, below + 7f, line(8) - 9f, listOf(other), lines, reach = 5f))
        val onSquares = SliderSpots.caught(line, squares.x0 + 20 * 14.17f + 2f, squares.y0 + 9 * 14.17f - 2f, emptyList(), squares, reach = 5f)
        assertEquals(squares.x0 + 20 * 14.17f, onSquares.x, 0.01f)
        assertEquals(squares.y0 + 9 * 14.17f, onSquares.y, 0.01f)
    }

    @Test
    fun aBoardGivesItAPlaceToo() {
        val board = SliderPage(0f, 0f, PrintedGrid.of(PaperTemplate.BLANK, 0f, 0f, 0f)) { 0f }
        assertNotNull(SliderSpots.find(SliderLine(-3, 3), 0f, 0f, graph(0f, 0f), emptyList(), board, isNarrow = false))
    }
}

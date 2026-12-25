package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What does not fit: nothing runs into its neighbour, nothing is cut without a sign of it, and what is wrong can be read to its end. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1920dp-h1200dp-land-mdpi")
class FormulaKeyboardRoomTest {
    private val large = DpSize(1707.dp, 971.dp)
    private val tablet = DpSize(1280.dp, 800.dp)
    private val phone = DpSize(412.dp, 915.dp)
    private val lying = DpSize(915.dp, 412.dp)
    private val windows = listOf(large, tablet, DpSize(1280.dp, 600.dp), DpSize(1067.dp, 1200.dp), DpSize(1024.dp, 768.dp), DpSize(601.dp, 960.dp), phone, DpSize(360.dp, 800.dp), DpSize(320.dp, 640.dp), lying, DpSize(800.dp, 360.dp))

    private fun KeyboardOnTable.at(size: DpSize, type: Float = 1f) {
        window = size
        typeScale = type
        rest()
    }

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }
    private fun KeyboardOnTable.nodes() = ui.onRoot().fetchSemanticsNode().all().filter { it.layoutInfo.isPlaced }
    private val SemanticsNode.name: String? get() = config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private fun KeyboardOnTable.isWhole(name: String): Boolean {
        val it = node(name).fetchSemanticsNode()
        return abs(it.boundsInRoot.width - it.size.width) < 1f && abs(it.boundsInRoot.height - it.size.height) < 1f
    }

    /** All colours in a part of the window. */
    private fun KeyboardOnTable.colours(left: Dp, top: Dp, right: Dp, bottom: Dp): Set<String> {
        val screen = ui.onRoot().captureToImage().toPixelMap()
        return buildSet {
            for (x in left.value.toInt() until right.value.toInt()) for (y in top.value.toInt() until bottom.value.toInt()) add("#%06X".format(screen[x, y].toArgb() and 0xFFFFFF))
        }
    }

    @Test
    fun aLongFormulaStaysInItsFieldWhereverTheCursorIs() = withKeyboard(session = testSession().press("2 x xⁿ 4").apply { moveCursor(1) }.press("− 3 x xⁿ 3").apply { moveCursor(1) }.press("+ 5 x² − 7 x + 1 2 + sin x ) + 1 2 3 4 5")) {
        // his window has room for it beside the keys, a small one has not
        for (size in listOf(tablet, DpSize(1280.dp, 600.dp), phone, lying)) for (cursor in listOf("front", "end", "elsewhere")) {
            at(size)
            when (cursor) {
                "front" -> session!!.moveCursor(-100)
                "end" -> session!!.moveCursor(100)
                else -> session!!.addFunction()
            }
            rest()
            val form = form()
            val top = form.height - form.heightInWindow(session!!.rows.size) + form.padding
            val end = form.linesLeft + form.linesWidth
            val beside = if (form.shape == KeyboardShape.BESIDE) form.blockLeft else end + 7.dp
            // clear of the round corner of the surface, but through all the letters
            assertEquals("$size, cursor $cursor: only the surface lies beside the lines", 1, colours(end + 1.dp, top + 20.dp, beside - 1.dp, top + form.linesHeight(session!!.rows.size)).size)
            if (cursor == "elsewhere") session!!.undo()
        }
    }

    @Test
    fun linesRollByWholeLines() = withKeyboard(session = testSession().press("x² − 3").apply {
        addDerivative(f)
        addTangent(f)
        press("⌫ 1").addFunction()
        press("k x + 1").addFunction()
        press("sin x )")
    }) {
        for (size in listOf(tablet, DpSize(1280.dp, 600.dp), phone, lying)) {
            at(size)
            val names = session!!.rows.map { it.spoken(ui.activity!!.resources, ',') }
            fun seen() = names.filter { name -> nodes().any { it.name == name && it.boundsInRoot.height > 0f } }
            fun whole(where: String) {
                assertTrue("$size $where: ${seen()} of all", seen().size in 1..4)
                for (name in seen()) assertTrue("$size $where: $name is not cut", isWhole(name))
            }
            whole("at the last line")
            assertTrue("$size", names.last() in seen())
            val form = form()
            val top = form.height - form.heightInWindow(session!!.rows.size) + form.padding
            // half a line and a bit
            window { of ->
                down(of(form.linesLeft.value + 150f, top.value + 20f))
                repeat(6) { moveBy(Offset(0f, 6f)) }
                up()
            }
            rest()
            whole("after a finger has rolled them")
            assertTrue("$size: they have rolled", names.last() !in seen())
        }
    }

    @Test
    fun whereMoreLinesStandTheEdgeFadesAndABarSaysWhere() = withKeyboard(session = testSession().press("x²").apply { addDerivative(f, goesThere = false) }, window = DpSize(1024.dp, 768.dp)) {
        rest()
        val form = form()
        assertEquals(1, form.linesInView)
        val top = form.height - form.heightInWindow(2) + form.padding
        val bottom = top + form.linesHeight(2)
        fun field(y: Dp) = colours(form.linesLeft + form.linesWidth / 2, y, form.linesLeft + form.linesWidth / 2 + 1.dp, y + 1.dp).single()
        val clear = field(top + 30.dp)
        fun bar(y: Dp) = colours(form.linesLeft + form.linesWidth + 4.dp, y, form.linesLeft + form.linesWidth + 5.dp, y + 1.dp).single()
        val surface = bar(top + 4.dp)
        assertEquals("f(x) is in view, nothing is above it", clear, field(top + 2.dp))
        assertTrue("the first of two", bar(top + 20.dp) != surface && bar(bottom - 20.dp) == surface)
        assertTrue("f'(x) stands below it", field(bottom - 2.dp) != clear)
        session!!.select(session!!.rows.last())
        rest()
        assertTrue("f(x) stands above it", field(top + 2.dp) != clear)
        assertTrue("the second of two", bar(top + 20.dp) == surface && bar(bottom - 20.dp) != surface)
        assertEquals(clear, field(bottom - 2.dp))
    }

    @Test
    fun theNextFunctionCanAlwaysBeAdded() = withKeyboard(session = testSession().press("x²").apply {
        addDerivative(f, goesThere = false)
        addFunction()
        press("x + 1").addDerivative(current as GraphLine.Function, goesThere = false)
    }) {
        at(tablet)
        assertTrue("four lines are all that is in view, so it is a chip", node("h von x ergänzen").fetchSemanticsNode().boundsInRoot.height >= 40f)
        assertTrue(bounds("h von x ergänzen").top > 800 - form().heightInWindow(1).value + form().slotTop(1).value - 1)
        at(large)
        assertTrue("in his window the fifth has its line", bounds("h von x ergänzen").bottom < 971 - form().heightInWindow(1).value + form().slotTop(1).value)
    }

    private val sentences: List<Pair<String, () -> GraphSession>> = listOf(
        "between" to { testSession().press("x² − · 3") },
        "start" to { testSession().press("· 3") },
        "sign" to { testSession().press("x 2") },
        "empty" to { testSession().press("( ) + 3") },
        "exponent" to { testSession().press("e xⁿ − − 2") },
        "number" to { testSession().press("1 , 2 , 3") },
        "outside" to { testSession().press("x² + 9 0") },
        "no values" to { testSession().press("ln − x² )") },
        "unreadable" to { testSession(drawn = 1, unitY = null).press("x²") },
        "no tangent" to { testSession().press("| x )").apply { addTangent(f) }.press("⌫ 0") },
    )

    /** Every sentence with all chips beside it, in windows of every form, with type of 100 and 200 %. */
    private fun everySentence() = withKeyboard(session = null) {
        for ((what, session) in sentences) {
            this.session = session()
            for (real in listOf(false, true)) for (size in windows) for (type in listOf(1f, 2f)) {
                hasRealKeyboard = real
                at(size, type)
                val where = "$what, $size, type $type${if (real) ", real keyboard" else ""}"
                val said = nodes().single { SemanticsActions.GetTextLayoutResult in it.config && it.config.getOrNull(SemanticsProperties.LiveRegion) != null }
                val layouts = ArrayList<TextLayoutResult>()
                said.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
                val layout = layouts.single()
                assertTrue("$where: ${said.name} to its end", !layout.hasVisualOverflow && layout.lineCount <= 2)
                assertTrue("$where: ${said.name} is ${layout.size.width} wide", layout.size.width <= said.size.width && layout.size.height <= 48)
                assertEquals("$where: nothing of it is cut", said.size.width.toFloat(), said.boundsInRoot.width, 1f)
                assertTrue("$where: ${layout.layoutInput.style.fontSize} can be read", layout.layoutInput.style.fontSize.value * type >= 11.5f)
                val text = layout.layoutInput.text.text
                if (layout.lineCount == 2) assertTrue("$where: '$text' breaks between words", text[layout.getLineEnd(0) - 1].isWhitespace())
            }
        }
    }

    @Test
    fun whatIsWrongCanBeReadToItsEnd() = everySentence()

    @Test
    @Config(qualifiers = "en-w1920dp-h1200dp-land-mdpi")
    fun whatIsWrongCanBeReadToItsEndInEnglish() = everySentence()

    @Test
    fun theMostCommonSentencesNeedOneLineOnATablet() = withKeyboard(session = testSession().press("x² + 9 0"), window = tablet) {
        rest()
        fun lines(name: String) = ArrayList<TextLayoutResult>().also { config(name)[SemanticsActions.GetTextLayoutResult].action!!(it) }.single().lineCount
        assertEquals(1, lines("Die Kurve liegt außerhalb"))
        node("Einpassen").assertExists()
        session = testSession().press("x² − · 3")
        rest()
        assertEquals(1, lines("Zwischen − und · fehlt etwas"))
    }

    @Test
    fun withARealKeyboardTheChipsHaveAllTheRoomTheyNeed() = withKeyboard(session = testSession().press("x² + 2 0"), hasRealKeyboard = true) {
        // the curve is in view after that, but its axes may still be fitted
        session!!.addFunction()
        session!!.press("x")
        for (size in listOf(large, tablet)) {
            at(size)
            val chips = listOf("Ableitung von g", "Tangente an g", "Einpassen", "Einheiten", "Abbrechen", "Fertig").filter { name -> nodes().any { it.name == name } }
            assertTrue("$chips", chips.size >= 5)
            for (name in chips) assertTrue("$size: $name is not cut", isWhole(name))
            val field = nodes().first { it.name?.startsWith("g von x gleich") == true }.boundsInRoot
            assertTrue("$size: $field and ${bounds(chips.first())}", bounds(chips.first()).left - form().linesLeft.value - form().linesWidth.value >= 12f)
        }
        for (size in listOf(phone, lying, DpSize(1067.dp, 1200.dp))) {
            at(size)
            val form = form()
            val bottom = form.height.value - form.heightInWindow(2).value + form.padding.value + form.linesHeight(2).value
            val chip = nodes().single { it.name == "Abbrechen" }.boundsInRoot.center.y - form.chip.value / 2
            assertTrue("$size: ${chip - bottom} between the lines and the chips", chip - bottom >= 7.9f)
        }
    }

    @Test
    fun withARealKeyboardAPhoneLyingDownShowsThePageAboveTheRow() = withKeyboard(session = testSession().press("x²"), window = lying, hasRealKeyboard = true) {
        rest()
        assertEquals(KeyboardShape.STACK, form().shape)
        assertTrue("less than half of the window: ${form().heightInWindow(1)}", form().heightInWindow(1) < 206.dp)
        assertEquals(form().heightInWindow(1).value.toInt() to 0, state.covers.let { it.getBottom(ui.density) to it.getRight(ui.density, LayoutDirection.Ltr) })
        for (name in listOf("Ableitung von f", "Tangente an f", "Einheiten", "Abbrechen", "Fertig")) assertTrue(name, isWhole(name))
    }

    @Test
    fun allUnitsToChooseAreInView() = withKeyboard(session = testSession().press("x²").apply { openUnits() }) {
        for (size in listOf(large, tablet, DpSize(1067.dp, 1200.dp), phone, lying)) {
            at(size)
            val units = listOf("0,5", "1", "2", "5", "10", "20").map { unit -> nodes().filter { it.name == unit && SemanticsActions.OnClick in it.config }.minByOrNull { it.boundsInRoot.left }!! }
            for (unit in units) assertEquals("$size: ${unit.name}", unit.size.width.toFloat(), unit.boundsInRoot.width, 1f)
            for ((one, next) in units.zipWithNext()) assertTrue("$size: ${one.name} and ${next.name}", next.boundsInRoot.left - one.boundsInRoot.right >= 3.9f)
        }
    }

    @Test
    @Config(qualifiers = "en-w1920dp-h1200dp-land-mdpi")
    fun aChipIsWiderThanHighHoweverShortItsWord() = withKeyboard(session = testSession().press("x² + 9 0")) {
        for (size in windows) for (type in listOf(1f, 2f)) for (units in listOf(false, true)) {
            if (units) session!!.openUnits() else session!!.closeUnits()
            at(size, type)
            val high = form().chip.value
            for (name in if (units) listOf("1", "2", "Units") else listOf("Fit", "Units", "Cancel")) {
                val chip = nodes().filter { it.name == name && SemanticsActions.OnClick in it.config }.minByOrNull { it.boundsInRoot.left } ?: continue
                assertTrue("$size, type $type: $name is ${chip.size.width} wide and $high high", chip.size.width >= high + if (name == "1" || name == "2") 0f else 8f)
            }
        }
    }

    private fun KeyboardOnTable.valueLeft() = nodes().first { it.name?.endsWith("Achse") == true && it.name!!.startsWith("1,") || it.name?.startsWith("1, unit") == true }.boundsInRoot.left

    @Test
    fun aUnitStandsWhereItsWordsEnd() = withKeyboard(session = testSession().press("x²").apply { openUnits() }) {
        at(large)
        assertEquals(16f + 236, valueLeft(), 8f)
        at(phone)
        assertEquals(form().linesLeft.value + 214, valueLeft(), 8f)
    }

    @Test
    @Config(qualifiers = "en-w1920dp-h1200dp-land-mdpi")
    fun shorterWordsHaveTheirUnitNearer() = withKeyboard(session = testSession().press("x²").apply { openUnits() }) {
        at(large)
        assertEquals("20 dp before the words, 149 of them, 24 after them", 16f + 193, valueLeft(), 8f)
        at(phone)
        assertEquals(form().linesLeft.value + 176, valueLeft(), 8f)
    }

    private fun KeyboardOnTable.config(name: String) = node(name).fetchSemanticsNode().config
}

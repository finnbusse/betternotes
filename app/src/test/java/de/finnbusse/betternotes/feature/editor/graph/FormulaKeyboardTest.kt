package de.finnbusse.betternotes.feature.editor.graph

import androidx.activity.BackEventCompat
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real keyboard under real fingers: keys, letters, lines, chips, and how it comes and goes. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
class FormulaKeyboardTest {
    private val phone = DpSize(412.dp, 915.dp)
    private val lying = DpSize(915.dp, 412.dp)
    private val upright = DpSize(1067.dp, 960.dp)

    // ---------------------------------------------------------------------------------- keys

    @Test
    fun everyKeyWritesWhereItStands() {
        for (window in listOf(null, upright, phone, lying)) withKeyboard(window = window) {
            val block = form().block
            val names = KEYS.entries.associate { (name, key) -> key to name }
            for (cells in block.caps) {
                val key = (cells.cap as? Cap.Write)?.key ?: continue
                val name = names.getValue(key)
                // what must stand there before so that the key can do something
                val before = if (key == GraphKey.CLOSE) "( x" else if (key == GraphKey.DELETE || key == GraphKey.POWER) "x x" else "x +"
                session!!.press("⌫").press(before)
                ui.waitForIdle()
                node(name).assertIsEnabled()
                tap(name)
                assertEquals("$name in $window", seen(testSession().press("$before $name").f.formula), line)
                while (!session!!.current.typed!!.isEmpty) session!!.type(GraphKey.CLEAR)
            }
        }
    }

    @Test
    fun theTableIsWrittenWithFingers() = withKeyboard {
        for ((keys, formula) in KEY_TABLE) {
            tap(keys)
            assertEquals(keys, formula, line)
            session!!.type(GraphKey.CLEAR)
        }
    }

    @Test
    fun twoFingersAtOnceWriteBoth() = withKeyboard {
        val a = bounds("a").center
        val square = bounds("x²").center
        window { _ ->
            down(1, a)
            down(2, square)
            up(1)
            up(2)
        }
        ui.waitForIdle()
        assertEquals("a·x{2}", line)
    }

    @Test
    fun theGapsAndTheEdgeOfTheWindowBelongToTheKeysToo() = withKeyboard {
        val seven = bounds("7")
        val eight = bounds("8")
        val zero = bounds("0")
        fun at(place: Offset) {
            window { _ -> down(place); up() }
            ui.waitForIdle()
        }
        at(Offset(seven.right + 2f, seven.center.y))
        at(Offset(eight.left - 2f, eight.center.y))
        at(Offset(zero.center.x, zero.bottom + 20f))
        assertEquals("780", line)
    }

    @Test
    fun aKeyThatCanDoNothingIsOffAndFeelsLikeNothing() = withKeyboard {
        node(")").assertIsNotEnabled()
        node("xⁿ").assertIsNotEnabled()
        tap(") xⁿ")
        assertTrue(felt.isEmpty())
        assertEquals("", line)
        tap("(")
        node(")").assertIsEnabled()
        assertEquals(listOf(HapticFeedbackType.SegmentTick), felt)
    }

    @Test
    fun inATangentOnlyWhatMakesANumberIsOn() = withKeyboard {
        tap("x²")
        tapOn("Tangente an f")
        for (off in listOf("x", "x²", "xⁿ", "|", "a", "b", "c", "sin", "cos", "tan", "ln")) node(off).assertIsNotEnabled()
        for (on in listOf("√", "π", "/", "−", "7", ",", "⌫", "Fertig")) node(on).assertIsEnabled()
    }

    @Test
    fun aHeldCShowsTheRowAndTheFingerChooses() = withKeyboard {
        tap("x +")
        ui.mainClock.autoAdvance = false
        touch("c") { down(center) }
        ui.mainClock.advanceTimeBy(500)
        assertEquals('c', state.held.letters?.chosen)
        assertTrue(state.isPressed)
        // two cells to the right, and up so that the point above the finger lies in the row
        touch("c") { moveBy(Offset(48f * 2 * density, -20f * density)) }
        frame()
        assertEquals("x+k", line)
        touch("c") { moveBy(Offset(0f, -250f * density)) }
        frame()
        assertEquals("far above it nothing is chosen", "x+", line)
        touch("c") { moveBy(Offset(48f * density, 250f * density)) }
        touch("c") { up() }
        ui.mainClock.autoAdvance = true
        rest()
        assertNull(state.held.letters)
        assertEquals("x+m", line)
        assertEquals(1, felt.count { it == HapticFeedbackType.LongPress })
        assertEquals("m=1", session!!.values)
    }

    @Test
    fun slidingOnTheCursorKeyGoesThroughTheFormula() = withKeyboard {
        tap("1 2 3 4 5 6")
        val key = bounds("‹|›").center
        window { _ ->
            down(key)
            // far beyond the key and over others: it stays the cursor
            repeat(10) { moveBy(Offset(-5.7f * density, 0f)) }
        }
        ui.waitForIdle()
        assertEquals(2, session!!.current.typed!!.cursor)
        window { _ -> up() }
        ui.waitForIdle()
        assertEquals("123456", line)
        assertEquals(2, session!!.current.typed!!.cursor)
    }

    @Test
    fun fertigEndsItAndWithAMistakeItLeadsThere() = withKeyboard {
        tap("x² − ·")
        tap("3")
        rest()
        node("Fertig").assertIsEnabled()
        val mistake = session!!.f.state as LineState.Mistake
        tapOn("Fertig")
        assertEquals(0, done)
        assertEquals(mistake.signs.first, session!!.f.formula.cursor)
        tap("⌫")
        tapOn("Fertig")
        assertEquals(1, done)
        assertEquals(HapticFeedbackType.Confirm, felt.last())
    }

    @Test
    fun aFingerThatSlidesOffFertigEndsNothing() = withKeyboard {
        tap("x")
        val key = bounds("Fertig").center
        window { _ -> down(key); moveBy(Offset(0f, -200f)); up() }
        rest()
        assertEquals(0, done)
        val cancel = bounds("Abbrechen").center
        window { _ -> down(cancel); moveBy(Offset(0f, -200f)); up() }
        rest()
        assertEquals(0, cancelled)
        tapOn("Abbrechen")
        assertEquals(1, cancelled)
    }

    @Test
    fun aHandBesideThePenWritesNothing() = withKeyboard {
        pen = PenNear.WRITES
        tap("7")
        assertEquals("", line)
        pen = PenNear.HOVERS
        tap("7")
        assertEquals("7", line)
        pen = PenNear.WRITES
        rejectsPalms = false
        tap("8")
        assertEquals("78", line)
    }

    @Test
    fun aHandThatRestsAnywhereOnItDoesNothing() = withKeyboard(session = testSession().press("x² − 3")) {
        val seven = bounds("7").center
        val three = bounds("−3, Zahl in f(x)").center
        val aside = three + Offset(60f * ui.density.density, 0f)
        fun touchAll(wide: Float, ms: Long = 60) {
            contact(seven, wide, ms = ms)
            contact(three, wide, to = aside, ms = ms)
            contact(bounds("f von x gleich x Quadrat minus 3").let { Offset(it.left + 120f, it.center.y) }, wide, ms = ms)
            contact(bounds("Einheiten").center, wide, ms = ms)
            contact(bounds("Abbrechen").center, wide, ms = ms)
            rest()
        }
        fun assertUntouched(what: String) {
            assertEquals(what, "x{2}−3", line)
            assertEquals(what, session!!.f.formula.signs.size, session!!.f.formula.cursor)
            assertFalse(what, session!!.typesUnits)
            assertEquals(what, 0, cancelled)
        }
        touchAll(wide = 30f)
        assertUntouched("a palm")
        pen = PenNear.WRITES
        touchAll(wide = 9f)
        assertUntouched("a hand beside the pen that writes")
        pen = PenNear.HOVERS
        touchAll(wide = 16f)
        assertUntouched("a hand beside the pen over the glass")
        touchAll(wide = 9f, ms = 400)
        assertUntouched("a finger that stays while the pen is over the glass")
        // a short one is meant, and without the setting every one is
        contact(bounds("Einheiten").center, 9f)
        rest()
        assertTrue(session!!.typesUnits)
        contact(bounds("Einheiten").center, 9f)
        rest()
        assertFalse(session!!.typesUnits)
        pen = PenNear.WRITES
        rejectsPalms = false
        contact(three, 30f, to = aside)
        rest()
        assertEquals("x{2}+1", line)
        contact(bounds("Abbrechen").center, 30f)
        assertEquals(1, cancelled)
    }

    // --------------------------------------------------------------------------------- lines

    @Test
    fun aTapPutsTheCursorWhereItIsMeantAlsoInAnotherLine() = withKeyboard {
        tap("x² − 3")
        tapOn("g von x ergänzen")
        assertEquals('g', session!!.current.function.letter)
        tap("2 x")
        val f = bounds("f von x gleich x Quadrat minus 3")
        // right of everything that is written
        window { _ -> down(Offset(f.right - 100f, f.center.y)); up() }
        rest()
        assertEquals(session!!.f, session!!.current)
        assertEquals(session!!.f.formula.signs.size, session!!.f.formula.cursor)
        window { _ -> down(Offset(60f * density + f.left, f.center.y)); up() }
        rest()
        assertEquals("before all signs", 0, session!!.f.formula.cursor)
    }

    @Test
    fun aNumberIsPulledAndTheOthersStand() = withKeyboard {
        tap("x² − 3")
        rest()
        val number = bounds("−3, Zahl in f(x)").center
        ui.mainClock.autoAdvance = false
        window { _ -> down(number); moveBy(Offset(7f * density, 0f)) }
        frame()
        assertFalse("8 dp are no movement yet", session!!.isHeld)
        window { _ -> moveBy(Offset(37f * density, 0f)) }
        frame(20)
        assertTrue(session!!.isHeld)
        assertEquals("x{2}+0", line)
        window { _ -> moveBy(Offset(12f * density, 0f)) }
        frame()
        assertEquals("x{2}+1", line)
        tapWhileHeld("7")
        assertEquals("no key answers", "x{2}+1", line)
        window { _ -> up() }
        ui.mainClock.autoAdvance = true
        rest()
        assertFalse(session!!.isHeld)
        assertEquals("x{2}+1", line)
        session!!.undo()
        assertEquals("one step for the whole pull", "x{2}−3", line)
    }

    private fun KeyboardOnTable.tapWhileHeld(name: String) {
        val at = bounds(name).center
        window { _ -> down(5, at); up(5) }
        frame()
    }

    @Test
    fun aLetterIsPulledAndItsValueFollows() = withKeyboard {
        tap("a x²")
        rest()
        val letter = bounds("a gleich 1, in f(x)").center
        window { _ -> down(letter); moveBy(Offset(-44f * density, 0f)); up() }
        rest()
        assertEquals("a·x{2}", line)
        assertEquals("a=0.7", session!!.values)
    }

    /** What was rubbed out of a slider comes back with a tap on its letter, and with one beside it nothing does. */
    @Test
    fun aTapOnALetterMakesItsSliderWholeAgain() {
        val ink = PlotSheet.of(testSession().press("a x² − 3").apply { placeSlider('a', 260f, -60f) })!!.inkText("").trimEnd() + "\nwithout a ring"
        withKeyboard(GraphInk.read(ink)!!.session(NativePlotEngine, ToolState().penPalette, PaperColors.INK, adaptInk = true)) {
            rest()
            fun missing() = PlotSheet.of(session!!)!!.letters.single().parts
            val letter = bounds("a gleich 1, in f(x)").center
            val number = bounds("−3, Zahl in f(x)").center
            window { _ -> down(number); up() }
            rest()
            assertEquals("the number is no letter", listOf("without a ring"), missing())
            window { _ -> down(letter); up() }
            rest()
            assertEquals(emptyList<String>(), missing())
            assertEquals("a tap changes no value", "a=1", session!!.values)
            assertTrue("and the cursor is there", session!!.f.formula.cursor <= 1)
        }
    }

    @Test
    fun slidingBesideNumbersTakesTheCursorAlong() = withKeyboard {
        tap("sin x + cos x )")
        rest()
        val line = ui.onNode(androidx.compose.ui.test.isSelected()).fetchSemanticsNode().boundsInRoot
        window { _ -> down(Offset(line.left + 900f, line.center.y)); moveBy(Offset(-30f, 0f)) }
        ui.waitForIdle()
        assertEquals("it jumps to the finger", session!!.f.formula.signs.size, session!!.f.formula.cursor)
        window { _ -> moveTo(Offset(line.left + 62f * density, line.center.y)); up() }
        rest()
        assertEquals(0, session!!.f.formula.cursor)
    }

    @Test
    fun theSignOfALineOpensItsColours() = withKeyboard {
        tap("x²")
        tapOn("Farbe von f")
        assertEquals(session!!.f, session!!.coloring)
        node("Tangente an f").assertDoesNotExist()
        val blue = session!!.colors.first { it != session!!.f.argb }
        tapOn("Farbe #%06X".format(session!!.shown(blue) and 0xFFFFFF))
        assertEquals(blue, session!!.f.argb)
        tap("+")
        rest()
        assertNull("the next sign closes them", session!!.coloring)
    }

    // --------------------------------------------------------------------------------- chips

    @Test
    fun chipsAddWhatBelongsToTheFunction() = withKeyboard {
        tap("x²")
        rest()
        tapOn("Ableitung von f")
        assertTrue(session!!.hasDerivative(session!!.f))
        node("Ableitung von f").assertDoesNotExist()
        tapOn("Tangente an f")
        assertTrue(session!!.current is GraphLine.Tangent)
        assertEquals(3, session!!.lines.size)
    }

    @Test
    fun einheitenOpenAndCloseAtOnePlace() = withKeyboard {
        tap("x²")
        rest()
        val before = bounds("Einheiten")
        tapOn("Einheiten")
        assertTrue(session!!.typesUnits)
        assertEquals(before, bounds("Einheiten"))
        tapOn("0,5")
        assertEquals(TickUnit(0.5), session!!.unitY)
        tapOn("Einheiten")
        assertFalse(session!!.typesUnits)
        assertEquals(before, bounds("Einheiten"))
    }

    @Test
    fun inTheSmallFormsTheNextFunctionIsAChip() = withKeyboard(window = phone) {
        tap("x²")
        rest()
        val keys = bounds("7")
        val height = form().heightInWindow(1)
        tapOn("g von x ergänzen")
        assertEquals(2, session!!.lines.size)
        assertEquals("the keys stay where they are", keys, bounds("7"))
        assertTrue(form().heightInWindow(2) > height)
    }

    @Test
    fun aMistakeStandsInWordsAndGoesWithTheNextRightKey() = withKeyboard {
        tap("x² − ·")
        tap("3")
        rest()
        node("Zwischen − und · fehlt etwas").assertExists()
        node("Tangente an f").assertDoesNotExist()
        val units = bounds("Einheiten")
        tap("⌫ ⌫ 3")
        rest()
        node("Zwischen − und · fehlt etwas").assertDoesNotExist()
        node("Tangente an f").assertExists()
        assertEquals(units, bounds("Einheiten"))
    }

    // ------------------------------------------------------------------------ coming, going

    @Test
    fun theKeysCanBePressedWhileTheKeyboardStillComes() = withKeyboard(session = null) {
        assertEquals(0, state.covers.getBottom(ui.density))
        ui.mainClock.autoAdvance = false
        show(testSession())
        frame(3)
        val keyboard = form()
        val high = with(ui.density) { keyboard.heightInWindow(1).roundToPx() }
        assertEquals("the page moves in the first frame", high, state.covers.getBottom(ui.density))
        val there = state.there.value
        assertTrue("$there", there > 0f && there < .9f)
        // where the 7 will be
        val seven = keyboard.capsIn(1f, 1)[keyboard.block.caps.indexOfFirst { it.cap == Cap.Write(GraphKey.D7) }]
        val top = keyboard.height - keyboard.heightInWindow(1) + keyboard.blockTop(1)
        window { at -> down(at(keyboard.blockLeft.value + (seven.left + seven.right) / 2f, top.value + (seven.top + seven.bottom) / 2f)); up() }
        frame()
        assertEquals("7", line)
        ui.mainClock.advanceTimeBy(285)
        assertEquals(1f, state.there.value)
    }

    @Test
    fun itGoesTheSameWayAndTakesNothingWithIt() = withKeyboard {
        tap("x²")
        rest()
        ui.mainClock.autoAdvance = false
        val key = bounds("7").center
        show(null)
        frame(2)
        assertEquals("the page goes back at once", 0, state.covers.getBottom(ui.density))
        window { _ -> down(key); up() }
        frame()
        ui.mainClock.advanceTimeBy(300)
        ui.mainClock.autoAdvance = true
        rest()
        node("7").assertDoesNotExist()
        assertTrue(state.isAway)
    }

    @Test
    fun turnedRoundOnTheWayItGoesOnFromWhereItIs() = withKeyboard(session = null) {
        ui.mainClock.autoAdvance = false
        val graph = testSession()
        show(graph)
        ui.mainClock.advanceTimeBy(80)
        val there = state.there.value
        assertTrue("$there", there in .1f..<1f)
        show(null)
        frame(2)
        assertTrue("no jump: ${state.there.value} after $there", state.there.value in there - .2f..there + .2f)
        ui.mainClock.advanceTimeBy(300)
        assertEquals(0f, state.there.value)
    }

    @Test
    fun withoutAnimationsAllIsThereInTheFirstFrame() = withKeyboard(session = null, motion = 0f) {
        ui.mainClock.autoAdvance = false
        show(testSession().press("x²"))
        frame(3)
        assertEquals(1f, state.there.value)
        window { _ -> down(bounds("g von x ergänzen").center); up() }
        frame(4)
        assertEquals("the lines stand on the grid of the keys", bounds("7").center.y, bounds("f von x gleich x Quadrat").center.y, 1f)
        assertEquals(bounds("4").center.y, bounds("g von x gleich leer").center.y, 1f)
    }

    /** What stands there three frames after [act] is what stays: it is composed in the first, and is at its end when the third is drawn. */
    private fun KeyboardOnTable.isDoneAtOnce(what: String, act: () -> Unit) {
        act()
        // the touch arrives, the clock stands
        ui.waitForIdle()
        frame(3)
        val first = ui.onRoot().captureToImage().toPixelMap()
        ui.mainClock.advanceTimeBy(350)
        val later = ui.onRoot().captureToImage().toPixelMap()
        val differ = (0 until first.height step 2).sumOf { y -> (0 until first.width step 2).count { x -> first[x, y] != later[x, y] } }
        assertEquals("$what moved on", 0, differ)
    }

    @Test
    fun withoutAnimationsNothingInItMovesOrBlinks() = withKeyboard(session = testSession().press("a x² + 3"), motion = 0f) {
        ui.mainClock.autoAdvance = false
        fun press(name: String) = bounds(name).center.let { at -> window { _ -> down(at); up() } }
        isDoneAtOnce("the line with the next function") { press("g von x ergänzen") }
        isDoneAtOnce("the line that goes again") { press("⌫") }
        isDoneAtOnce("the choice of colours") { press("Farbe von f") }
        isDoneAtOnce("the chips after it") { press("Farbe von f") }
        isDoneAtOnce("a sentence") { press("·"); frame(); press("·") }
        press("⌫")
        frame()
        press("⌫")
        ui.mainClock.advanceTimeBy(500)
        val three = bounds("3, Zahl in f(x)").center
        isDoneAtOnce("the pill over a number") { window { _ -> down(three); moveBy(Offset(30f * density, 0f)) } }
        isDoneAtOnce("the pill that goes") { window { _ -> up() } }
        val c = bounds("c").center
        window { _ -> down(c) }
        ui.mainClock.advanceTimeBy(KeyPresses.LONG_PRESS_MS - 32)
        assertNull(state.held.letters)
        isDoneAtOnce("the letters over a held key") { frame(3) }
        assertEquals('c', state.held.letters?.chosen)
        isDoneAtOnce("the letters that go") { window { _ -> up() } }
        isDoneAtOnce("the lines of the units") { press("Einheiten") }
    }

    @Test
    fun withoutAnimationsAPressedKeyChangesItsColourAndKeepsItsShape() {
        /** Its ground beside the sign, and just inside its corner. */
        fun pressed(motion: Float): Pair<Boolean, Boolean> {
            var colour = false
            var shape = false
            withKeyboard(motion = motion) {
                ui.mainClock.autoAdvance = false
                val five = bounds("5")
                val inset = (5.5f * ui.density.density).toInt()
                fun seen() = ui.onRoot().captureToImage().toPixelMap().let { screen ->
                    screen[five.left.toInt() + 8, five.center.y.toInt()] to screen[five.left.toInt() + inset, five.top.toInt() + inset]
                }
                val rest = seen()
                window { _ -> down(five.center) }
                frame(20)
                val now = seen()
                colour = now.first != rest.first
                // the corner either gets the colour of the press, or lies outside of the rounder cap
                shape = now.second != now.first
            }
            return colour to shape
        }
        assertEquals("with animations", true to true, pressed(1f))
        assertEquals("without", true to false, pressed(0f))
    }

    @Test
    fun whoeverNeedsLongerToHoldGetsTheTimeOfTheSystem() = withKeyboard(session = testSession().press("x + 1 2 3")) {
        longPressMs = 1000
        rest()
        ui.mainClock.autoAdvance = false
        val c = bounds("c").center
        window { _ -> down(c) }
        ui.mainClock.advanceTimeBy(900)
        assertNull("not yet", state.held.letters)
        ui.mainClock.advanceTimeBy(150)
        assertEquals('c', state.held.letters?.chosen)
        window { _ -> up() }
        frame(30)
        val delete = bounds("⌫").center
        window { _ -> down(delete) }
        ui.mainClock.advanceTimeBy(900)
        assertEquals("only the press itself", "x+123", line)
        ui.mainClock.advanceTimeBy(300)
        assertTrue(line, line.length < 5)
        window { _ -> up() }
        frame(30)
        // a shorter time than the keyboard has does not make letters come up while one types
        longPressMs = 200
        frame(3)
        window { _ -> down(c) }
        ui.mainClock.advanceTimeBy(350)
        assertNull(state.held.letters)
        window { _ -> up() }
    }

    @Test
    fun onALyingPhoneItCoversTheRightEdge() = withKeyboard(window = lying) {
        assertEquals(0, state.covers.getBottom(ui.density))
        assertEquals(with(ui.density) { 396.dp.roundToPx() }, state.covers.getRight(ui.density, androidx.compose.ui.unit.LayoutDirection.Ltr))
    }

    @Test
    fun backGoesOneStepInsideAndThenItEnds() = withKeyboard {
        tap("x²")
        tapOn("Einheiten")
        ui.runOnUiThread { ui.activity!!.onBackPressedDispatcher.onBackPressed() }
        rest()
        assertFalse(session!!.typesUnits)
        assertEquals(0, cancelled)
        ui.runOnUiThread { ui.activity!!.onBackPressedDispatcher.onBackPressed() }
        rest()
        assertEquals(1, cancelled)
    }

    /** The surface leans after the finger a little, so one sees what letting go will do. */
    @Test
    fun theBackGesturePullsItDownALittleAndLetGoItComesBack() = withKeyboard(session = testSession().press("x²")) {
        val back = ui.activity!!.onBackPressedDispatcher
        fun event(p: Float) = BackEventCompat(p * 200f, 400f, p, BackEventCompat.EDGE_LEFT)
        val home = bounds("7").top
        ui.runOnUiThread { back.dispatchOnBackStarted(event(0f)) }
        var last = home
        for (i in 1..4) {
            ui.runOnUiThread { back.dispatchOnBackProgressed(event(i / 4f)) }
            ui.waitForIdle()
            assertTrue(bounds("7").top > last)
            last = bounds("7").top
        }
        assertEquals(24f * ui.density.density, last - home, 1f)
        ui.runOnUiThread { back.dispatchOnBackCancelled() }
        rest()
        assertEquals(home, bounds("7").top, .5f)
        assertEquals(0, cancelled)
    }

    /** Under "Einheiten" Back only leads to the formulas, so there is nothing to lean for. */
    @Test
    fun aStepInsideDoesNotPullItDown() = withKeyboard(session = testSession().press("x²").apply { openUnits() }) {
        val back = ui.activity!!.onBackPressedDispatcher
        val home = bounds("7").top
        ui.runOnUiThread {
            back.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(100f, 400f, .8f, BackEventCompat.EDGE_LEFT))
        }
        ui.waitForIdle()
        assertEquals(home, bounds("7").top, .5f)
        ui.runOnUiThread { back.dispatchOnBackCancelled() }
    }

    @Test
    fun aLongLineRollsWithTheCursorInView() = withKeyboard {
        val long = List(24) { "x +" }.joinToString(" ") + " 1"
        session!!.press(long)
        rest()
        val signs = session!!.f.formula.signs.size
        val field = ui.onAllNodes(hasContentDescription("f von x gleich", substring = true))[0].fetchSemanticsNode().boundsInRoot
        fun tapAt(x: Float) {
            ui.onRoot().performTouchInput {
                down(Offset(x, field.center.y))
                up()
            }
            rest()
        }
        tapAt(field.right - 30f)
        assertTrue("the end is in view: ${session!!.f.formula.cursor} of $signs", session!!.f.formula.cursor >= signs - 1)
        tapAt(field.left + field.width * .3f)
        val near = session!!.f.formula.cursor
        assertTrue("the beginning is not: $near of $signs", near in signs / 4..signs * 3 / 4)
        repeat(signs) { session!!.moveCursor(-1) }
        rest()
        tapAt(field.left + field.width * .3f)
        assertTrue("now it is: ${session!!.f.formula.cursor}", session!!.f.formula.cursor < near)
    }
}

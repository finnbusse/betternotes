package de.finnbusse.betternotes.feature.editor.graph

import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Whatever comes in between while a finger is down: nothing stays held, and nothing is written that was not meant. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
class FormulaKeyboardEndsTest {
    private val phone = DpSize(412.dp, 915.dp)
    private val lying = DpSize(915.dp, 412.dp)

    // ------------------------------------------------------------------- the system takes the finger

    private fun KeyboardOnTable.cancelledOn(name: String, ms: Long) {
        val at = bounds(name).center
        ui.mainClock.autoAdvance = false
        window { _ -> down(at) }
        ui.mainClock.advanceTimeBy(ms)
        window { _ -> cancel() }
        ui.mainClock.advanceTimeBy(1500)
        ui.mainClock.autoAdvance = true
        rest()
        assertFalse(name, state.isPressed)
        assertNull(name, state.held.letters)
        assertFalse(name, state.held.isCursor)
    }

    @Test
    fun aTouchTheSystemTakesAwayHasWrittenNothing() = withKeyboard(session = testSession().press("x + 1 2 3 4 5 6 7")) {
        rest()
        for ((name, ms) in listOf("7" to 40L, "⌫" to 40L, "⌫" to 900L, "c" to 40L, "c" to 700L, "Abbrechen" to 40L, "Fertig" to 40L)) {
            cancelledOn(name, ms)
            assertEquals("$name after $ms ms", "x+1234567", line)
        }
        cancelledOn("‹|›", 40L)
        assertEquals(session!!.f.formula.signs.size, session!!.f.formula.cursor)
        cancelledOn("‹|›", 2000L)
        assertEquals("a cursor that has gone on stands where it is seen", "x+1234567", line)
        assertEquals(0, done + cancelled)
        tap("8")
        assertEquals("the keys go on answering", true, line.contains('8'))
    }

    // -------------------------------------------------------------- the keyboard changes or goes

    /** Pulls the −3 of x² − 3 five steps, lets [act] happen, and goes on for five more. */
    private fun KeyboardOnTable.pulled(act: () -> Unit) {
        rest()
        val number = bounds("−3, Zahl in f(x)").center
        ui.mainClock.autoAdvance = false
        window { _ -> down(number); moveBy(Offset(68f * density, 0f)) }
        frame(3)
        assertEquals("x{2}+2", line)
        act()
        frame(3)
        window { _ -> moveBy(Offset(60f * density, 0f)) }
        frame(3)
        window { _ -> up() }
        ui.mainClock.autoAdvance = true
        rest()
        assertFalse("nothing is held without a finger", session!!.isHeld)
        val before = line
        tap("7")
        assertTrue("and the keys answer: $line", line != before)
        session!!.undo()
    }

    @Test
    fun aPullGoesOnOrIsDroppedWhateverHappensToTheKeyboard() {
        fun after(session: GraphSession = testSession().press("x² − 3"), window: DpSize? = null, act: KeyboardOnTable.() -> Unit): String {
            var line = ""
            withKeyboard(session = session, window = window) {
                pulled { act() }
                line = this.line
            }
            return line
        }
        assertEquals("a line more", "x{2}+7", after { ui.runOnUiThread { session!!.addDerivative(session!!.f, goesThere = false) } })
        assertEquals("larger type has other lines", "x{2}−3", after { typeScale = 1.3f })
        assertEquals("and so has another window", "x{2}−3", after(window = phone) { window = lying })
        assertEquals("back drops it", "x{2}−3", after { ui.runOnUiThread { ui.activity!!.onBackPressedDispatcher.onBackPressed() } })
    }

    @Test
    fun backDuringAPullOnlyDropsIt() = withKeyboard(session = testSession().press("x² − 3")) {
        pulled { ui.runOnUiThread { ui.activity!!.onBackPressedDispatcher.onBackPressed() } }
        assertEquals(0, cancelled)
        ui.runOnUiThread { ui.activity!!.onBackPressedDispatcher.onBackPressed() }
        rest()
        assertEquals(1, cancelled)
    }

    @Test
    fun abbrechenWithAnotherFingerLeavesNothingPulledBehind() = withKeyboard(session = testSession().press("x² − 3")) {
        rest()
        val number = bounds("−3, Zahl in f(x)").center
        val cancel = bounds("Abbrechen").center
        ui.mainClock.autoAdvance = false
        window { _ -> down(1, number); moveBy(1, Offset(68f * density, 0f)) }
        frame(3)
        ui.runOnUiThread { state.cancel() }
        frame()
        assertEquals(1, cancelled)
        assertFalse(session!!.isHeld)
        assertEquals("x{2}−3", line)
        window { _ -> up(1); down(2, cancel); up(2) }
    }

    @Test
    fun whatIsHeldEndsWhenTheKeyboardBeginsToGo() = withKeyboard(session = testSession().press("1 2 3 4 5 6 7 8 9")) {
        rest()
        val graph = session!!
        val delete = bounds("⌫").center
        ui.mainClock.autoAdvance = false
        window { _ -> down(delete) }
        ui.mainClock.advanceTimeBy(600)
        val left = line
        assertTrue(left, left.length < 8)
        show(null)
        frame(2)
        val gone = seen(graph.f.formula)
        ui.mainClock.advanceTimeBy(300)
        assertEquals("it deletes no more while it goes", gone, seen(graph.f.formula))
        assertFalse(state.isPressed)
        window { _ -> up() }
    }

    @Test
    fun aFingerOnAKeyStaysThereWhenALineComes() = withKeyboard(window = lying, session = testSession().press("x²")) {
        rest()
        ui.mainClock.autoAdvance = false
        val done = bounds("Fertig").center
        window { _ -> down(done) }
        frame(3)
        ui.runOnUiThread { session!!.addDerivative(session!!.f, goesThere = false) }
        frame(20)
        window { _ -> up() }
        ui.mainClock.autoAdvance = true
        rest()
        assertEquals(1, this.done)
    }

    // -------------------------------------------------------------------------------- the end

    @Test
    fun twoFingersOnTheEndEndItOnce() {
        for ((first, second) in listOf("Fertig" to "Fertig", "Fertig" to "Abbrechen", "Abbrechen" to "Fertig")) withKeyboard(session = testSession().press("x²")) {
            rest()
            val one = bounds(first).center - Offset(20f, 0f)
            val other = bounds(second).center + Offset(20f, 0f)
            window { _ -> down(1, one); down(2, other); up(1); up(2) }
            assertEquals("$first and $second", if (first == "Fertig") 1 to 0 else 0 to 1, done to cancelled)
            // an editor that lets it stay is told again
            rest()
            tapOn("Fertig")
            assertEquals(if (first == "Fertig") 2 else 1, done)
        }
    }

    // --------------------------------------------------------------------- with a real keyboard

    @Test
    fun theFirstTouchOnTheLinesAlreadyDoesWhatItMeans() {
        withKeyboard(hasRealKeyboard = true, session = testSession().press("x² − 3")) {
            pulled { assertFalse("the lines stay under the finger", state.wantsKeys) }
            assertEquals("x{2}+7", line)
            assertTrue(state.wantsKeys)
        }
        withKeyboard(hasRealKeyboard = true, session = testSession().press("x² − 3 x + 1 2")) {
            rest()
            ui.mainClock.autoAdvance = false
            val f = ui.onNode(isSelected()).fetchSemanticsNode().boundsInRoot
            window { _ -> down(Offset(f.left + 62f * density, f.center.y)) }
            frame(5)
            window { _ -> up() }
            ui.mainClock.autoAdvance = true
            rest()
            assertEquals(0, session!!.f.formula.cursor)
            assertTrue(state.wantsKeys)
        }
    }

    @Test
    fun aHeldBackspaceIsOneStepAndStopsAtTheEmptyLine() = withKeyboard(hasRealKeyboard = true, session = testSession().press("x²").also { it.addFunction() }.press("2 x + 1")) {
        rest()
        repeat(12) { type(KeyEvent.KEYCODE_DEL, repeat = it) }
        assertEquals(2, session!!.lines.size)
        assertEquals("", line)
        session!!.undo()
        assertEquals("2x+1", line)
        type(KeyEvent.KEYCODE_MOVE_HOME)
        repeat(12) { type(KeyEvent.KEYCODE_FORWARD_DEL, repeat = it) }
        assertEquals("", line)
        session!!.undo()
        assertEquals("2x+1", line)
        assertEquals("one more leads to the step before", "2x", session!!.run { undo(); undo(); seen(current.typed!!) }.take(2))
    }

    @Test
    fun entfDeletesBehindTheCursorAndNeverReachesThePage() = withKeyboard(hasRealKeyboard = true, session = testSession().press("x² + 2 ( x")) {
        rest()
        type(KeyEvent.KEYCODE_MOVE_HOME)
        for (left in listOf("{2}+2(x)", "+2(x)", "2(x)", "(x)", "x", "", "")) {
            assertTrue("it is taken", type(KeyEvent.KEYCODE_FORWARD_DEL))
            assertEquals(left, line)
            assertEquals(0, session!!.f.formula.cursor)
        }
        assertEquals("the line stays", 1, session!!.lines.size)
    }

    @Test
    fun theSpaceEndsANameAndWhatWritesNothingIsLeftToTheSystem() = withKeyboard(hasRealKeyboard = true) {
        rest()
        assertEquals("", typed("ta n"))
        assertEquals("t·a·n", line)
        for (code in listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_F5)) {
            assertFalse(KeyEvent.keyCodeToString(code), state.onKey(androidx.compose.ui.input.key.KeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))))
        }
        // a letter of another alphabet writes nothing, and nothing happens on the page either
        assertEquals("", typed("ß§"))
        assertEquals("t·a·n", line)
    }

    @Test
    fun aHeldEnterIsNoFertig() = withKeyboard(hasRealKeyboard = true, session = testSession().press("x²")) {
        rest()
        // it was pressed for something else
        repeat(4) { assertTrue(type(KeyEvent.KEYCODE_ENTER, repeat = it + 1)) }
        assertEquals(0, done)
        repeat(4) { type(KeyEvent.KEYCODE_ENTER, repeat = it) }
        assertEquals(1, done)
    }

    @Test
    fun aLetterThatFitsNoUnitIsSaidToBeSoAfterAMoment() = withKeyboard(hasRealKeyboard = true, session = testSession().press("x²").apply { openUnits() }) {
        rest()
        typed("2p")
        assertTrue(session!!.current.state !is LineState.Mistake)
        ui.mainClock.advanceTimeBy(500)
        rest()
        node("„p“ passt hier nicht").assertExists()
    }

    @Test
    fun whatAPupilTypesIsWhatStandsThere() = withKeyboard(hasRealKeyboard = true) {
        rest()
        for ((typed, shown) in listOf("sin^2(x)+cos²(x)" to "sin²(x)+cos²(x)", "2x³-3x" to "2x{3}−3x", "e^(-x^2)" to "e{(−x{2})}", "arctan x" to "arctan(x)", "log2(8)" to "log2(8)", "3,5*x" to "3,5·x")) {
            assertEquals("", typed(typed))
            assertEquals(typed, shown, line)
            session!!.type(GraphKey.CLEAR)
        }
    }
}

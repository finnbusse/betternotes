package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** With a real keyboard only a row stays on the glass, and everything can be done without touching it. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
class FormulaKeyboardKeysTest {
    @Test
    fun itWritesDeletesAndMovesTheCursor() = withKeyboard(hasRealKeyboard = true) {
        keys {
            pressKey(Key.A)
            pressKey(Key.X)
            pressKey(Key.Two)
        }
        assertEquals("a·x2", line)
        keys {
            pressKey(Key.Backspace)
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionLeft)
            pressKey(Key.Three)
            pressKey(Key.MoveEnd)
            withKeyDown(Key.ShiftLeft) { pressKey(Key.Equals) }
        }
        assertEquals("3a·x+", line)
        keys { pressKey(Key.MoveHome) }
        assertEquals(0, session!!.f.formula.cursor)
    }

    @Test
    fun aNameIsReadWhenItsLastLetterIsTyped() = withKeyboard(hasRealKeyboard = true) {
        keys {
            pressKey(Key.T)
            pressKey(Key.A)
        }
        assertEquals("nothing has flashed up", "", session!!.values)
        keys { pressKey(Key.N) }
        assertEquals("tan()", line)
        keys { pressKey(Key.B) }
        assertEquals("a letter that begins a name waits", "", session!!.values)
        // but not for longer than one needs to type the next one
        ui.mainClock.advanceTimeBy(500)
        ui.waitForIdle()
        assertEquals("b=1", session!!.values)
    }

    @Test
    fun arrowsGoFromLineToLineAndCountWithAlt() = withKeyboard(hasRealKeyboard = true, session = testSession().press("x² − 3").also { it.addFunction() }.press("2 x")) {
        keys { pressKey(Key.DirectionUp) }
        assertEquals(session!!.f, session!!.current)
        keys {
            pressKey(Key.MoveEnd)
            withKeyDown(Key.AltLeft) { pressKey(Key.DirectionUp) }
        }
        assertEquals("x{2}−2", line)
        keys {
            withKeyDown(Key.AltLeft) { repeat(3) { pressKey(Key.DirectionDown) } }
            pressKey(Key.DirectionDown)
        }
        assertEquals("x{2}−5", seen(session!!.f.formula))
        assertEquals('g', session!!.current.function.letter)
    }

    @Test
    fun enterIsFertigAndEscGoesBack() = withKeyboard(hasRealKeyboard = true) {
        keys {
            pressKey(Key.X)
            pressKey(Key.Slash)
            pressKey(Key.Enter)
        }
        assertEquals("the term is not complete", 0, done)
        keys {
            pressKey(Key.Two)
            pressKey(Key.Enter)
        }
        assertEquals(1, done)
        // this editor lets it stay
        rest()
        session!!.openUnits()
        ui.waitForIdle()
        keys { pressKey(Key.Escape) }
        assertFalse(session!!.typesUnits)
        assertEquals(0, cancelled)
        keys { pressKey(Key.Escape) }
        assertEquals(1, cancelled)
    }

    @Test
    fun combinationsAreLeftToTheEditor() = withKeyboard(hasRealKeyboard = true) {
        keys { withKeyDown(Key.CtrlLeft) { pressKey(Key.A) } }
        assertEquals("", line)
        show(null)
        rest()
        keys { pressKey(Key.X) }
        assertTrue("a keyboard that is not there takes nothing", session == null)
    }

    @Test
    fun tabGoesOnToTheChipsAndThereEnterIsATap() = withKeyboard(hasRealKeyboard = true) {
        // Tab leaves the mode in which only fingers count; the view sees to that before the composition gets the key
        ui.runOnUiThread { inputs.requestInputMode(InputMode.Keyboard) }
        keys {
            pressKey(Key.X)
            pressKey(Key.Tab)
        }
        rest()
        assertTrue(state.isInChips)
        node("g von x ergänzen").assertIsFocused()
        keys { pressKey(Key.Tab) }
        node("Ableitung von f").assertIsFocused()
        keys { pressKey(Key.Enter) }
        rest()
        assertTrue(session!!.hasDerivative(session!!.f))
        assertEquals("it was no „Fertig“", 0, done)
        assertFalse("the chip is gone, and the writing goes on in the line", state.isInChips)
        node("f Strich von x gleich 1").assertIsFocused()
        keys { pressKey(Key.DirectionUp); pressKey(Key.Two) }
        assertEquals("x2", line)
    }

    @Test
    fun aTouchOnTheLinesBringsTheKeysAndTheNextSignSendsThemAway() = withKeyboard(hasRealKeyboard = true) {
        keys { pressKey(Key.X) }
        rest()
        node("7").assertDoesNotExist()
        val small = state.covers.getBottom(ui.density)
        assertEquals(with(ui.density) { 104.dp.roundToPx() }, small)
        val f = bounds("f von x gleich x")
        window { _ -> down(Offset(f.right - 200f, f.center.y)); up() }
        rest()
        tap("7")
        assertEquals("x7", line)
        assertTrue(state.covers.getBottom(ui.density) > small * 3)
        keys { pressKey(Key.Eight) }
        rest()
        node("7").assertDoesNotExist()
        assertEquals("x78", line)
        assertEquals(small, state.covers.getBottom(ui.density))
    }

    @Test
    fun theRowHasEverythingThatIsAboutTheWholeGraph() {
        for (window in listOf(null, DpSize(1067.dp, 960.dp), DpSize(412.dp, 915.dp), DpSize(915.dp, 412.dp))) {
            withKeyboard(hasRealKeyboard = true, session = testSession().press("x"), window = window) {
                for (name in listOf("Einheiten", "Abbrechen", "Fertig")) node(name).assertExists("$name in $window")
                tapOn("Einheiten")
                assertTrue(session!!.typesUnits)
                tapOn("Fertig")
                assertEquals(1, done)
                tapOn("Abbrechen")
                assertEquals(1, cancelled)
            }
        }
    }
}

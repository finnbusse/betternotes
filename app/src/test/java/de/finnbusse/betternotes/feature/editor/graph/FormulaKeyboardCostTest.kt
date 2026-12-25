package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.testing.Compositions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the keyboard costs while it is used: almost nothing is composed, and nothing is laid out while something moves. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
class FormulaKeyboardCostTest {
    /** Lets everything come to rest and stops the clock. */
    private fun KeyboardOnTable.still() {
        rest()
        ui.mainClock.autoAdvance = false
    }

    /** Types [names] one after the other and says which of them composed more than once, and what. */
    private fun KeyboardOnTable.tooDear(vararg names: String): List<String> = names.mapNotNull { name ->
        val at = bounds(name).center
        var cost = 0L
        val who = Compositions.during {
            cost = composed {
                window { _ -> down(at) }
                frame(6)
                window { _ -> up() }
                frame(50)
            }
        }
        if (cost > 1) "$name composed $cost times, then the line is $line:\n$who" else null
    }

    /** Also where the row at the left of the keys has something else to say after it: chips, "Einpassen", a sentence. */
    @Test
    fun aKeyComposesAtMostOnce() = withKeyboard(session = testSession()) {
        still()
        val dear = tooDear("x", "x²", "−", "3", "⌫", "4", "+", "a", "x", "(", "1", ")", "/", "2", "⌫", "⌫", ",", ",", "⌫", "⌫", "‹|›")
        assertTrue(dear.joinToString("\n"), dear.isEmpty())
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aKeyOnAPhoneComposesAtMostOnce() = withKeyboard(session = testSession()) {
        still()
        val dear = tooDear("x", "·", "5", "0", "0", "0", ",", ",", "⌫", "⌫", "⌫", "⌫", "⌫", "⌫", "⌫")
        assertTrue(dear.joinToString("\n"), dear.isEmpty())
    }

    @Test
    fun aDigitOfAUnitComposesAtMostOnce() = withKeyboard(session = testSession().press("x²").apply { openUnits() }) {
        still()
        val dear = tooDear("⌫", "3", "4", ",", ",", "⌫", "⌫", "⌫")
        assertTrue(dear.joinToString("\n"), dear.isEmpty())
    }

    @Test
    fun slidingTheCursorComposesNothing() = withKeyboard(session = testSession().press("a x² + 3 x − 1 2 3 4")) {
        still()
        val at = bounds("‹|›").center
        val cost = composed {
            window { _ -> down(at) }
            repeat(12) {
                window { _ -> moveBy(Offset(-12f * density, 0f)) }
                frame()
            }
            window { _ -> up() }
            frame(20)
        }
        assertTrue(session!!.f.formula.cursor < 5)
        assertEquals(0L, cost)
    }

    @Test
    fun pullingANumberOrALetterComposesNothing() = withKeyboard(session = testSession().press("a x² − 3")) {
        still()
        for (name in listOf("−3, Zahl in f(x)", "a gleich 1, in f(x)")) {
            val at = bounds(name).center
            window { _ -> down(at); moveBy(Offset(20f * density, 0f)) }
            frame(20)
            val cost = composed {
                repeat(12) {
                    window { _ -> moveBy(Offset(12f * density, 0f)) }
                    frame()
                }
            }
            assertEquals(name, 0L, cost)
            window { _ -> up() }
            frame(40)
        }
        assertEquals("a·x{2}+10", line)
        assertEquals("a=2.3", session!!.values)
    }

    @Test
    fun choosingALetterComposesNothing() = withKeyboard(session = testSession().press("x +")) {
        still()
        val at = bounds("c").center
        window { _ -> down(at) }
        ui.mainClock.advanceTimeBy(800)
        window { _ -> moveBy(Offset(10f * density, -10f * density)) }
        frame(20)
        val cost = composed {
            repeat(6) {
                window { _ -> moveBy(Offset(48f * density, 0f)) }
                frame(3)
            }
        }
        assertEquals(0L, cost)
        assertEquals("x+q", line)
    }

    @Test
    fun comingComposesNothingAfterItsFirstFrames() = withKeyboard(session = null) {
        ui.mainClock.autoAdvance = false
        show(testSession().press("x²"))
        frame(4)
        assertTrue(state.there.value < 1f)
        val cost = composed { while (state.there.value < 1f) frame() }
        assertEquals(0L, cost)
    }
}

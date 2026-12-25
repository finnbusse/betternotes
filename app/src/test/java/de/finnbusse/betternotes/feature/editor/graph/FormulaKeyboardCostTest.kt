package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.test.ext.junit.runners.AndroidJUnit4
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

    /** What stands beside the keys only changes when the curve begins or ceases to be seen, so the keys here keep it in view. */
    @Test
    fun aKeyComposesAlmostNothing() = withKeyboard(session = testSession().press("sin x )")) {
        still()
        val costs = LinkedHashMap<String, Long>()
        for (name in listOf("+", "1", "−", "0", ",", "5", "x", "⌫", "⌫", "‹|›")) {
            val at = bounds(name).center
            costs[name + costs.size] = composed {
                window { _ -> down(at) }
                frame(6)
                window { _ -> up() }
                frame(30)
            }
        }
        assertTrue("$costs", costs.values.all { it <= 1 })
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

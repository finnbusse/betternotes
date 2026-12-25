package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Movements of the keyboard frame by frame: what is on its way never jumps, and no key moves. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
class FormulaKeyboardFilmTest {
    /** Looks at it after so many frames, and writes a picture of each. */
    private fun KeyboardOnTable.film(name: String, vararg frames: Int, look: (frame: Int) -> Unit = {}) {
        var at = 0
        for (next in frames) {
            while (at < next) {
                frame()
                at++
                look(at)
            }
            ui.onRoot().captureRoboImage("build/outputs/roborazzi/film_keyboard_${name}_%02d.png".format(next))
        }
    }

    /** All ways between two frames, in px. */
    private class Way {
        private val places = ArrayList<Float>()
        fun at(y: Float) {
            places += y
        }

        val from get() = places.first()
        val to get() = places.last()
        val longest get() = places.zipWithNext { a, b -> kotlin.math.abs(a - b) }.max()
    }

    @Test
    fun itComesFromTheLowerEdge() = withKeyboard(session = null) {
        ui.mainClock.autoAdvance = false
        show(testSession().press("x² − 3"))
        film("coming", 2, 4, 6, 8, 10, 13, 16, 20)
        assertEquals(1f, state.there.value)
    }

    @Test
    fun theSecondLineGlidesOntoTheGrid() = withKeyboard(session = testSession().press("x² − 3")) {
        val key = bounds("7")
        val plus = bounds("g von x ergänzen").center
        ui.mainClock.autoAdvance = false
        val way = Way().apply { at(bounds("f von x gleich x Quadrat minus 3").center.y) }
        window { _ -> down(plus); up() }
        film("line", 1, 3, 5, 7, 9, 12, 16, 24, 40) {
            way.at(bounds("f von x gleich x Quadrat minus 3").center.y)
            assertEquals("no key moves", key, bounds("7"))
        }
        assertEquals(key.center.y, way.to, 1f)
        assertTrue("${way.longest} of ${way.from - way.to}", way.longest < (way.from - way.to) * .3f)
    }

    @Test
    fun aSentenceTakesThePlaceOfTheChips() = withKeyboard(session = testSession().press("x² −")) {
        val units = bounds("Einheiten")
        ui.mainClock.autoAdvance = false
        val times = bounds("·").center
        val three = bounds("3").center
        window { _ -> down(times); up() }
        window { _ -> down(three); up() }
        film("sentence", 1, 3, 5, 7, 9, 12, 16, 24) { assertEquals(units, bounds("Einheiten")) }
    }

    /** Above the keys of a phone each line makes the keyboard higher: it grows upwards. */
    @Test
    fun onAPhoneTheKeyboardGrowsUpwards() = withKeyboard(session = testSession().press("x² − 3"), window = DpSize(412.dp, 915.dp)) {
        val key = bounds("7")
        val chip = bounds("g von x ergänzen").center
        val slot = bounds("Einheiten")
        ui.mainClock.autoAdvance = false
        val way = Way().apply { at(bounds("f von x gleich x Quadrat minus 3").center.y) }
        window { _ -> down(chip); up() }
        film("phone", 1, 3, 5, 7, 9, 12, 16, 24, 40) {
            way.at(bounds("f von x gleich x Quadrat minus 3").center.y)
            assertEquals("no key moves", key, bounds("7"))
            assertEquals("the row of the chips neither", slot, bounds("Einheiten"))
        }
        assertTrue("it goes up: ${way.from} to ${way.to}", way.to < way.from - 30f)
        assertTrue("${way.longest} of ${way.from - way.to}", way.longest < (way.from - way.to) * .3f)
    }
}

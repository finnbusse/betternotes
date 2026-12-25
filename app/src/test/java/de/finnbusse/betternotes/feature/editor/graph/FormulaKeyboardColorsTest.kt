package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tones of keys lie close together on purpose: each is checked on the screen to the last digit. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
class FormulaKeyboardColorsTest {
    private fun KeyboardOnTable.screen(): PixelMap = ui.onRoot().captureToImage().toPixelMap()

    /** The ground of the cap [key], clear of its sign. */
    private fun KeyboardOnTable.ground(screen: PixelMap, key: String): String {
        val cap = bounds(key)
        return hex(screen, (cap.left + 6).toInt(), cap.center.y.toInt())
    }

    private fun hex(screen: PixelMap, x: Int, y: Int) = "#%06X".format(screen[x, y].toArgb() and 0xFFFFFF)

    /** [tones]: keyboard, field, digit, key, key that is off, digit and key under a finger, Fertig, Fertig that waits. */
    private fun check(dark: Boolean, vararg tones: String) = withKeyboard(session = testSession().press("x² +"), dark = dark) {
        val rest = screen()
        val seen = arrayListOf(hex(rest, (bounds("7").left - 10).toInt(), bounds("7").center.y.toInt()))
        val field = bounds("f von x gleich x Quadrat plus")
        seen += hex(rest, (field.right - 40).toInt(), field.center.y.toInt())
        seen += listOf("7", "x", ")").map { ground(rest, it) }
        val waits = ground(rest, "Fertig")
        ui.mainClock.autoAdvance = false
        val five = bounds("5").center
        val x = bounds("x").center
        window { _ ->
            down(1, five)
            down(2, x)
        }
        ui.mainClock.advanceTimeBy(600)
        val pressed = screen()
        // the corners of a pressed cap are rounder, its middle line reaches the edge
        seen += listOf("5", "x").map { ground(pressed, it) }
        window { _ -> up(1); up(2) }
        ui.mainClock.advanceTimeBy(600)
        seen += ground(screen(), "Fertig")
        seen += waits
        assertEquals(tones.toList(), seen)
    }

    @Test
    fun dark() = check(true, "#2D2B29", "#383633", "#504E49", "#43413D", "#383633", "#6F6D68", "#65635E", "#CAD6FF", "#444240")

    @Test
    fun light() = check(false, "#E9E6E0", "#FFFFFF", "#FFFFFF", "#D3CFC6", "#E0DCD4", "#D2D1D1", "#AEABA3", "#1C1B19", "#E0DCD4")
}

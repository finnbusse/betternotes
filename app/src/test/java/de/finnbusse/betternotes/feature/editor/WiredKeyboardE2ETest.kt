package de.finnbusse.betternotes.feature.editor

import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.feature.editor.graph.seen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A German keyboard at the tablet while the card of a graph is open. The keys go to the window as the
 * system sends them: with their place on the keyboard and the sign that is printed there.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredKeyboardE2ETest : WiredEditorBase() {
    /** A key at the place [code] with the [sign] it writes there. */
    private class Pressed(at: Long, action: Int, code: Int, meta: Int, private val sign: Int) : KeyEvent(at, at, action, code, 0, meta) {
        override fun getUnicodeChar(): Int = sign
        override fun getUnicodeChar(metaState: Int): Int = sign
    }

    private fun key(code: Int, sign: Int = 0, meta: Int = 0) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            compose.runOnUiThread { compose.activity.window.decorView.dispatchKeyEvent(Pressed(SystemClock.uptimeMillis(), action, code, meta, sign)) }
            compose.waitForIdle()
        }
    }

    private val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    private val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON

    /** Writes [text] as somebody does on German keys. */
    private fun write(text: String) {
        for (sign in text) when (sign) {
            in '0'..'9' -> key(KeyEvent.KEYCODE_0 + sign.digitToInt(), sign.code)
            in 'a'..'x' -> key(KeyEvent.KEYCODE_A + (sign - 'a'), sign.code)
            ',' -> key(KeyEvent.KEYCODE_COMMA, sign.code)
            // left of the 1: it writes nothing before the next key says what it goes above
            '^' -> key(KeyEvent.KEYCODE_GRAVE, KeyCharacterMap.COMBINING_ACCENT or 'ˆ'.code)
            '+' -> key(KeyEvent.KEYCODE_RIGHT_BRACKET, sign.code)
            '-' -> key(KeyEvent.KEYCODE_SLASH, sign.code)
            '*' -> key(KeyEvent.KEYCODE_RIGHT_BRACKET, sign.code, shift)
            '/' -> key(KeyEvent.KEYCODE_7, sign.code, shift)
            '(' -> key(KeyEvent.KEYCODE_8, sign.code, shift)
            ')' -> key(KeyEvent.KEYCODE_9, sign.code, shift)
            else -> error("no key for $sign")
        }
    }

    private fun formula(c: CanvasEditorController) = seen((c.graphs.session!!.lines[0] as GraphLine.Function).formula)

    /** A line of the pen at the upper edge of the page. */
    private fun line(c: CanvasEditorController) {
        pen(left(), 500f, 330f, 700f, 336f)
        rest()
        assertEquals(1, strokes(c))
    }

    @Test
    fun aGermanKeyboardWritesTheFormula() {
        val c = open()
        openGraph(c)
        write("0,5x^2")
        assertEquals("the dead key stands for itself", "0,5x{2}", formula(c))
        // out of the exponent, and on
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        write("-3")
        assertEquals("0,5x{2}−3", formula(c))
        repeat(3) { key(KeyEvent.KEYCODE_DEL) }
        assertEquals("the 3, the minus and the 2", "0,5x", formula(c))
        write("*(x+1)/2")
        rest()
        assertEquals("0,5x·(x+1)/2", formula(c))
        assertEquals("letters are signs and no tools", Tool.PEN, c.tools.active)
        write("+sinx")
        assertEquals(Tool.PEN, c.tools.active)
        assertEquals("0,5x·(x+1)/2+sin(x)", formula(c))
        rest()
        capture("keyboard")
        key(KeyEvent.KEYCODE_ENTER, '\n'.code)
        rest()
        assertNull("Enter inserts it", c.graphs.session)
        assertTrue(strokes(c) > 10)
    }

    @Test
    fun enterInsertsNothingThatIsNoFunction() {
        val c = open()
        openGraph(c)
        write("x+")
        key(KeyEvent.KEYCODE_ENTER, '\n'.code)
        rest()
        assertTrue("it is not complete", c.graphs.session != null)
        assertEquals(0, everything(c))
        write("1")
        key(KeyEvent.KEYCODE_NUMPAD_ENTER, '\n'.code)
        rest()
        assertNull(c.graphs.session)
        assertTrue(strokes(c) > 10)
        // the card is gone: the keys belong to the editor again
        key(KeyEvent.KEYCODE_Z, 0, ctrl)
        rest()
        assertEquals("in one step", 0, everything(c))
    }

    @Test
    fun undoTakesBackWhatWasDoneLastInTheCardOrOnThePage() {
        val c = open()
        line(c)
        openGraph(c)
        write("2x")
        key(KeyEvent.KEYCODE_Z, 0, ctrl)
        rest()
        assertEquals("the last sign first", "2", formula(c))
        key(KeyEvent.KEYCODE_Z, 0, ctrl)
        rest()
        assertEquals("", formula(c))
        assertEquals(1, strokes(c))
        key(KeyEvent.KEYCODE_Z, 0, ctrl)
        rest()
        assertEquals("then the line of the pen", 0, strokes(c))
        assertTrue("and the graph is still there", c.graphs.session != null)
        repeat(3) {
            key(KeyEvent.KEYCODE_Z, 0, ctrl or shift)
            rest()
        }
        assertEquals("it all comes back", 1, strokes(c))
        assertEquals("2x", formula(c))
        write("+1")
        assertEquals("and it goes on", "2x+1", formula(c))
    }

    @Test
    fun escapeClosesOneThingAfterTheOther() {
        val c = open()
        line(c)
        openGraph(c)
        write("0,5x")
        compose.onNodeWithContentDescription("Einheiten").performClick()
        rest()
        assertTrue(compose.onAllNodesWithContentDescription("Einheiten").fetchSemanticsNodes().isEmpty())
        key(KeyEvent.KEYCODE_ESCAPE)
        rest()
        assertTrue("first the units", c.graphs.session != null)
        compose.onNodeWithContentDescription("Einheiten").assertExists()
        key(KeyEvent.KEYCODE_ESCAPE)
        rest()
        assertNull("then the card", c.graphs.session)
        awaitNode(hasText("Graph verworfen"))
        assertEquals("the page is as it was", 1, everything(c))
        compose.onNodeWithText("Rückgängig").performClick()
        waitUntil(message = "it is back") { c.graphs.session != null }
        rest()
        assertEquals("0,5x", formula(c))
        assertFalse(c.readOnly)
    }
}

package de.finnbusse.betternotes.feature.editor

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.feature.editor.graph.PlotArea
import de.finnbusse.betternotes.feature.editor.graph.seen
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Something was opened or chosen while the formula keyboard is there: that goes first, with Back as with Escape, and a field of text has the keys for itself. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredCoveredE2ETest : WiredEditorBase() {
    private lateinit var split: SplitViewState

    private fun host(): CanvasEditorController {
        split = SplitViewState()
        show(split) { EditorScreen(a.id, null, onBack = {}, onSwitchDocument = {}, split = split) }
        rest()
        return left().controller
    }

    private fun formula(c: CanvasEditorController) = c.graphs.session?.let { seen((it.lines[0] as GraphLine.Function).formula) }
    private fun isSeen(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        rest()
    }

    private fun key(code: Int, sign: Char? = null) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val now = SystemClock.uptimeMillis()
            compose.runOnUiThread {
                compose.activity.window.decorView.dispatchKeyEvent(object : KeyEvent(now, now, action, code, 0) {
                    override fun getUnicodeChar(): Int = sign?.code ?: 0
                    override fun getUnicodeChar(metaState: Int): Int = sign?.code ?: 0
                })
            }
            compose.waitForIdle()
        }
    }

    /** With [open] something lies above the keyboard; it goes with Back and with Escape, and then the graph does. */
    private fun goesFirst(c: CanvasEditorController, open: () -> Unit, isOpen: () -> Boolean) {
        openGraph(c, "0,5x")
        for ((name, press) in listOf("Back" to { back() }, "Escape" to { key(KeyEvent.KEYCODE_ESCAPE); rest() })) {
            open()
            rest()
            assertTrue("$name: it is open", isOpen())
            press()
            assertTrue("$name: it has gone", !isOpen())
            assertEquals("$name: and the graph has not", "0,5x", formula(c))
        }
        back()
        assertNull("nothing lies above it any more", c.graphs.session)
    }

    @Test
    fun aMenuGoesBeforeTheGraph() {
        setUp()
        goesFirst(host(), { awaitNode(hasContentDescription("Mehr")).performClick() }, { isSeen("Lesemodus") })
    }

    @Test
    fun theQuestionForASecondNotebookGoesBeforeTheGraph() {
        setUp()
        goesFirst(host(), { compose.runOnUiThread { split.choose(SplitSide.END) } }, { split.choosing != null })
    }

    @Test
    fun pagesThatAreChosenGoBeforeTheGraph() {
        setUp()
        writtenNotebook(3)
        val c = host()
        tapKey("Seiten")
        rest()
        // a page that can be chosen has a check mark, one that can be opened has none
        goesFirst(c, { awaitNode(hasContentDescription("Auswählen") and hasClickAction()).performClick() }, { compose.onAllNodes(isToggleable() and hasContentDescription("Seite", substring = true)).fetchSemanticsNodes().isNotEmpty() })
    }

    @Test
    fun aSelectionGoesBeforeTheGraph() {
        setUp()
        val c = host()
        goesFirst(
            c,
            {
                tool(c, Tool.PEN)
                pen(left(), 560f, 330f, 720f, 336f)
                rest()
                tool(c, Tool.LASSO)
                draw(left(), List(33) { i -> 640f + 144f * cos(i * PI / 16).toFloat() to 333f + 90f * sin(i * PI / 16).toFloat() })
                rest()
                assertNotNull(c.selection.value)
            },
            { c.selection.value != null },
        )
    }

    @Test
    fun theSearchForANotebookHasTheKeys() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        compose.runOnUiThread { split.choose(SplitSide.END) }
        rest()
        awaitNode(hasText("Alle Hefte")).performClick()
        rest()
        awaitNode(hasSetTextAction()).performClick()
        rest()
        fun write() {
            key(KeyEvent.KEYCODE_V, 'v')
            key(KeyEvent.KEYCODE_X, 'x')
            key(KeyEvent.KEYCODE_2, '2')
            rest()
        }
        write()
        assertEquals("vx2", awaitNode(hasSetTextAction()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals("the graph is as it was", "0,5x", formula(c))
        while (split.choosing != null) back()
        assertEquals("0,5x", formula(c))
        // nobody types anywhere else any more
        key(KeyEvent.KEYCODE_2, '2')
        rest()
        assertEquals("0,5x2", formula(c))
    }

    /** The line of making room was opened last: it goes, and the notebook stays. Only then Back leaves that. */
    @Test
    fun theLineOfMakingRoomGoesBeforeTheNotebook() {
        setUp()
        writtenNotebook(2)
        val c = host()
        fun leaves() = !compose.activity.onBackPressedDispatcher.hasEnabledCallbacks()
        for ((name, press) in listOf("Back" to { back() }, "Escape" to { key(KeyEvent.KEYCODE_ESCAPE); rest() })) {
            assertTrue(leaves())
            openRoom(c, line(4) + 7.8f)
            assertFalse("$name: the line is there", leaves())
            press()
            assertFalse("$name: the line has gone", c.makeRoom.grip.isShown)
            assertTrue("$name: and nothing else waits for it", leaves())
        }
        // below a graph there may be a line as well
        openGraph(c, "0,5x")
        val s = c.graphs.session!!
        openRoom(c, PlotArea.of(s.originX, s.originY, s.tickX, s.tickY, s.range).bottom + 20f)
        back()
        assertFalse(c.makeRoom.grip.isShown)
        assertEquals("the graph stays", "0,5x", formula(c))
        back()
        assertNull(c.graphs.session)
    }
}

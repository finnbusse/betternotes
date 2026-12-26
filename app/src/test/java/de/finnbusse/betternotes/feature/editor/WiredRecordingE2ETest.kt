package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.graph.PHONE_LYING
import de.finnbusse.betternotes.feature.editor.graph.PlotArea
import de.finnbusse.betternotes.testing.pretendAudio
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bar of a recording while a graph is built: it is in reach, and takes no more of the page than it has to. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredRecordingE2ETest : WiredEditorBase() {
    private fun places(what: SemanticsMatcher): List<Rect> = compose.onAllNodes(what).fetchSemanticsNodes().map { it.boundsInWindow }

    private fun audio(state: AudioState) {
        app.pretendAudio(state)
        rest()
    }

    private fun recording() = AudioState.Recording(a.id, "r", 0, 134_000, 0.6f)
    private fun playing() = AudioState.Playing(RecordingEntity("r", a.id, null, "Zellatmung", "r.m4a", 0, 1_832_000), 612_000, playing = true)

    private fun anchor(at: ToolbarAnchor) {
        runBlocking { app.settings.update { it.copy(toolbarAnchor = at) } }
        rest()
    }

    private fun press(what: SemanticsMatcher) {
        val node = awaitNode(what and hasClickAction()).fetchSemanticsNode()
        compose.runOnUiThread { node.config[SemanticsActions.OnClick].action!!() }
        compose.waitForIdle()
    }

    /** Where the axes are drawn. */
    private fun axes(c: CanvasEditorController): Rect {
        val s = c.graphs.session!!
        val on = c.slot(c.graphs.pageId!!)!!
        val a = PlotArea.of(s.originX, s.originY, s.tickX, s.tickY, s.range)
        return Rect(c.toScreenX(on, a.left), c.toScreenY(on, a.top), c.toScreenX(on, a.right), c.toScreenY(on, a.bottom))
    }

    /** What the bars at the top take of the canvas. */
    private fun bars(c: CanvasEditorController): Rect = c.graphDesk.taken!!.first()

    private fun leave() {
        tapKey("Abbrechen")
        rest()
        compose.mainClock.advanceTimeBy(6_000)
        rest()
    }

    /** The toolbar makes way for the keyboard, and its place at the top is no gap that the bar hangs under. */
    @Test
    fun theBarStandsInTheSamePlaceWhereverTheToolbarWas() {
        val (c, _) = openWritten(which = listOf(1, 3, 4))
        audio(recording())
        val seen = listOf(ToolbarAnchor.TOP, ToolbarAnchor.BOTTOM).map { at ->
            anchor(at)
            c.view()
            openGraph(c, "0,5x")
            capture("recording_beside_graph_$at")
            val stop = places(hasContentDescription("Aufnahme beenden")).single()
            assertTrue("$at: $stop is not over ${axes(c)}", stop.bottom < axes(c).top)
            assertTrue("$at: and the bars end below it", stop.bottom < bars(c).bottom)
            (stop.top to bars(c)).also { leave() }
        }
        assertEquals("with the toolbar at the top and at the bottom", seen[1], seen[0])
    }

    /** The keyboard comes from the side there, and what ends the player stays beside it. */
    @Test
    @Config(qualifiers = PHONE_LYING)
    fun thePlayerIsInReachBesideTheKeyboardOfAPhoneLyingDown() {
        val (c, _) = openWritten(which = listOf(1, 3, 4))
        for (at in listOf(ToolbarAnchor.TOP, ToolbarAnchor.BOTTOM)) {
            anchor(at)
            audio(playing())
            openGraph(c, "0,5x")
            capture("player_beside_graph_$at")
            val close = places(hasContentDescription("Player schließen")).single()
            val edge = c.graphDesk.keyboardBeside!!
            assertTrue("$at: ${close.right} beside $edge", close.right <= edge)
            assertTrue("$at: $close is not over ${axes(c)}", close.bottom < axes(c).top)
            leave()
            audio(AudioState.Idle)
        }
    }

    /** In focus mode nothing is at the top, and nothing needs room there. */
    @Test
    fun inFocusModeItTakesNoRoom() {
        val (c, _) = openWritten(which = listOf(1, 3, 4))
        press(hasContentDescription("Mehr"))
        press(hasText("Fokusmodus"))
        rest()
        fun build(): Rect {
            c.view()
            c.scope.launch { c.graphDesk.start(barBottom = 0f, isNarrow = false) }
            waitUntil(message = "the keyboard") { c.graphs.session != null }
            rest()
            return axes(c).also { leave() }
        }
        val without = build()
        audio(recording())
        assertFalse("the bar is not there", places(hasContentDescription("Aufnahme beenden")).isNotEmpty())
        assertEquals("the graph has as much room", without, build())
    }
}

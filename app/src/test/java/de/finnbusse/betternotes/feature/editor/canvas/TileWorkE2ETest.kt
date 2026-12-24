package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a finished stroke makes the canvas do: its own layer, and nothing about texts and images. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class TileWorkE2ETest {
    private lateinit var app: AppContainer
    private val harnesses = ArrayList<CanvasHarness>()

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
    }

    @After
    fun tearDown() {
        harnesses.forEach { it.close() }
        app.db.close()
    }

    /** The page revision every tile of [layer] in view was rendered from. */
    private fun rendered(h: CanvasHarness, layer: Int): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        val level = h.controller.renderLevel
        for (row in 0..8) for (col in 0..8) {
            val key = TileGrid.key(h.slot().slot, layer, level, col, row)
            h.controller.tiles.get(key)?.let { if (it.ready && !it.stale) out[key] = it.revision }
        }
        return out
    }

    private fun changed(before: Map<Long, Long>, after: Map<Long, Long>) = after.count { (key, revision) -> before[key] != revision }

    @Test
    fun aStrokeRendersItsOwnLayerAndLeavesTheBoxesAlone() {
        val note = newNotebook(app).id
        val h = CanvasHarness(app, note).also { harnesses += it }
        val other = CanvasHarness(app, note).also { harnesses += it }
        val text = NativeEngine.elementAdd(h.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 60f, 500f), 200f, 40f, "{\"text\":\"note\"}", 5)
        assertTrue(text > 0)
        for (canvas in harnesses) canvas.controller.refreshBoxes(canvas.slot(), force = true)
        harnesses.forEach { it.renderPages() }

        for ((tool, own, others) in listOf(
            Triple(Tool.PEN, TileGrid.LAYER_INK, TileGrid.LAYER_HIGHLIGHT),
            Triple(Tool.HIGHLIGHTER, TileGrid.LAYER_HIGHLIGHT, TileGrid.LAYER_INK),
        )) {
            configure(app, tools = { it.copy(active = tool) })
            val ownBefore = harnesses.map { rendered(it, own) }
            val othersBefore = harnesses.map { rendered(it, others) }
            val boxes = harnesses.map { it.slot().boxesRevision }
            val y = if (tool == Tool.PEN) 100f else 200f
            h.stroke(trace(80f, y, 160f, y + 10f))
            harnesses.forEach { it.renderPages() }
            harnesses.forEachIndexed { i, canvas ->
                val name = "$tool, canvas $i"
                assertTrue("$name: the stroke is rendered", changed(ownBefore[i], rendered(canvas, own)) in 1..2)
                assertEquals("$name: tiles of the other layer", 0, changed(othersBefore[i], rendered(canvas, others)))
                assertEquals("$name: the boxes were not read again", boxes[i], canvas.slot().boxesRevision)
                assertEquals(1, canvas.slot().boxes.size)
            }
        }

        // Undo may bring back anything: both layers and the boxes.
        val inkBefore = rendered(h, TileGrid.LAYER_INK)
        val highlightBefore = rendered(h, TileGrid.LAYER_HIGHLIGHT)
        h.controller.undo()
        h.renderPages()
        assertTrue(changed(highlightBefore, rendered(h, TileGrid.LAYER_HIGHLIGHT)) > 0)
        assertTrue(changed(inkBefore, rendered(h, TileGrid.LAYER_INK)) > 0)
        assertTrue(NativeEngine.elementSetPayload(h.handle, text, "{\"text\":\"other\"}"))
        h.controller.applied(h.slot(), floatArrayOf(60f, 500f, 260f, 540f), 1)
        assertEquals("other", h.slot().boxes.single().text!!.text)
    }
}

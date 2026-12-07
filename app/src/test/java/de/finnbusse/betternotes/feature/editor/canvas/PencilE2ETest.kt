package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** The pencil through the real canvas: wet drawing, commit, texture, tilt and dark paper. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PencilE2ETest {
    private lateinit var app: AppContainer
    private var harness: CanvasHarness? = null

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
        configure(app, tools = { it.copy(active = Tool.PEN, penStyle = PenStyle.PENCIL) })
    }

    @After
    fun tearDown() {
        harness?.close()
        app.db.close()
    }

    private fun open(paper: Int = PaperColors.WHITE): CanvasHarness =
        CanvasHarness(app, newNotebook(app, paper = paper).id).also { harness = it }

    /** A handwriting-like wave from x0 to x1 at y with the given pressure and tilt. */
    private fun wave(x0: Float, x1: Float, y: Float, pressure: Float, tilt: Float = 0f): List<Pt> =
        (0..((x1 - x0) / 2f).toInt()).map { i ->
            val x = x0 + i * 2f
            Pt(x, y + 6f * sin(x / 9f), pressure, tilt)
        }

    /** Darkness (0 = paper, 255 = black) of every pixel in the page rect. */
    private fun darkness(h: CanvasHarness, bmp: Bitmap, l: Float, t: Float, r: Float, b: Float): IntArray {
        val out = ArrayList<Int>()
        h.countPixels(bmp, l, t, r, b) { c ->
            out += 255 - (Color.red(c) * 0.2126f + Color.green(c) * 0.7152f + Color.blue(c) * 0.0722f).toInt()
            false
        }
        return out.toIntArray()
    }

    private fun onWhite(h: CanvasHarness, draw: (Canvas) -> Unit): Bitmap =
        Bitmap.createBitmap(h.view.width, h.view.height, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            draw(canvas)
        }

    @Test
    fun pencilStrokeIsDrawnWetWithGrainAndCommitsWithoutAJump() {
        val h = open()
        var wet: Bitmap? = null
        h.stroke(wave(100f, 420f, 200f, pressure = 0.6f), during = {
            wet = onWhite(h) { h.controller.renderer.drawOverlay(it) }
        })
        waitUntil(message = "committed") { h.count(NativeEngine.KIND_STROKE) == 1 }
        val pages = h.renderPages()
        saveForInspection(wet!!, "pencil_wet")
        saveForInspection(pages, "pencil_tiles")

        val wetInk = darkness(h, wet!!, 100f, 180f, 420f, 220f).filter { it > 8 }
        val tileInk = darkness(h, pages, 100f, 180f, 420f, 220f).filter { it > 8 }
        assertTrue("wet pencil drawn (${wetInk.size} px)", wetInk.size > 400)
        assertTrue("committed pencil drawn (${tileInk.size} px)", tileInk.size > 400)

        // textured: the ink is not one flat tone like a pen's fill
        for ((name, ink) in listOf("wet" to wetInk, "tiles" to tileInk)) {
            val mean = ink.average()
            val sd = sqrt(ink.map { (it - mean) * (it - mean) }.average())
            assertTrue("$name pencil has grain (sd $sd)", sd > 18.0)
            assertTrue("$name pencil is graphite, not black (mean $mean)", mean < 200.0)
        }
        // nothing jumps on pen-up: the wet stroke carries as much graphite as the tiles
        val wetSum = wetInk.sum().toDouble()
        val tileSum = tileInk.sum().toDouble()
        assertTrue("wet $wetSum vs tiles $tileSum", abs(wetSum - tileSum) / tileSum < 0.25)
    }

    @Test
    fun firmerPressureShadesDarkerAndATiltedPencilDrawsBroader() {
        val h = open()
        h.stroke(wave(80f, 380f, 150f, pressure = 0.25f))
        h.stroke(wave(80f, 380f, 230f, pressure = 0.95f))
        h.stroke(wave(80f, 380f, 310f, pressure = 0.6f, tilt = 1.35f))
        waitUntil(message = "committed") { h.count(NativeEngine.KIND_STROKE) == 3 }
        val pages = h.renderPages()
        saveForInspection(pages, "pencil_pressure_tilt")
        val light = darkness(h, pages, 80f, 130f, 380f, 170f).filter { it > 8 }
        val firm = darkness(h, pages, 80f, 210f, 380f, 250f).filter { it > 8 }
        val tilted = darkness(h, pages, 80f, 275f, 380f, 345f).filter { it > 8 }
        assertTrue("firm ${firm.average()} darker than light ${light.average()}", firm.average() > light.average() + 15)
        assertTrue("tilted ${tilted.size} px broader than upright ${light.size} px", tilted.size > light.size * 1.8)
    }

    @Test
    fun graphiteOnDarkPaperIsDrawnLight() {
        val h = open(PaperColors.SLATE)
        h.stroke(wave(100f, 400f, 200f, pressure = 0.8f))
        waitUntil(message = "committed") { h.count(NativeEngine.KIND_STROKE) == 1 }
        val pages = h.renderPages()
        val paper = darkness(h, pages, 100f, 300f, 400f, 320f).average()
        val ink = darkness(h, pages, 100f, 180f, 400f, 220f).filter { it < paper - 20 }
        assertTrue("light graphite on slate (${ink.size} px)", ink.size > 300)
    }

    @Test
    fun settingsFrom10WithoutAPencilFallBackToThePencilDefault() {
        val json = Json { ignoreUnknownKeys = true }
        val old = """{"penStyle":"PENCIL","pens":{"FOUNTAIN":{"color":-14996918,"width":1.6},"BALLPOINT":{"color":-14737633,"width":1.2},"FELT":{"color":-2537413,"width":2.4}}}"""
        val state = json.decodeFromString(ToolState.serializer(), old)
        assertEquals(PenStyle.PENCIL.defaultConfig, state.pen)
        assertEquals(PenStyle.entries.toSet(), ToolState().pens.keys)
        assertEquals(PenStyle.PENCIL.defaultConfig, state.withPen(state.pen).pens[PenStyle.PENCIL])
    }
}

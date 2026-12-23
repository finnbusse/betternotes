package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws a page as it is used at school — a worksheet, a photo, a sticky note and a drawing on it,
 * handwriting and highlighter across all of them — on dark and on light paper, for looking at
 * (`app/build/outputs/e2e/backdrop_*.png`). Everything goes through the real pen.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class BackdropPicturesTest {
    private lateinit var app: AppContainer
    private var harness: CanvasHarness? = null
    private val h get() = harness!!
    private lateinit var docId: String

    private val ink = 0xFF1F1F1F.toInt()

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
    }

    @After
    fun tearDown() {
        harness?.close()
        app.db.close()
    }

    private fun tools(t: (ToolState) -> ToolState) {
        h.controller.updateTools(t)
        h.idle()
    }

    private fun box(kind: Int, payload: String, x: Float, y: Float, w: Float, hh: Float, degrees: Float = 0f) {
        val a = Math.toRadians(degrees.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        assertTrue(NativeEngine.elementAdd(h.handle, kind, floatArrayOf(c, s, -s, c, x, y), w, hh, payload, 1L) != 0L)
        h.controller.applied(h.slot(), CanvasEditorController.EVERYWHERE.copyOf(), 1)
        h.idle()
    }

    private fun image(name: String, bmp: Bitmap, x: Float, y: Float, w: Float, hh: Float, degrees: Float = 0f) {
        Backdrops.save(app, docId, name, bmp)
        box(NativeEngine.KIND_IMAGE, ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = name)), x, y, w, hh, degrees)
    }

    private fun text(payload: TextPayload, x: Float, y: Float, w: Float, hh: Float) =
        box(NativeEngine.KIND_TEXT, ElementJson.encodeToString(TextPayload.serializer(), payload), x, y, w, hh)

    private fun write(words: String, x: Float, y: Float, size: Float, slope: Float = 0f) {
        for (s in HandLettering.strokes(words, x, y, size, slope)) {
            h.stroke(List(s.xs.size) { Pt(s.xs[it], s.ys[it], s.ps[it]) }, gapMs = 40)
        }
    }

    private fun open(paper: Int) {
        harness?.close()
        docId = newNotebook(app, paper, PaperTemplate.RULED).id
        harness = CanvasHarness(app, docId)
        h.resize(790, 1110)
    }

    /** The page everything is about. The writing comes first, the things under it later, and then more writing. */
    private fun fill() {
        tools { it.copy(active = Tool.PEN, penStyle = PenStyle.FOUNTAIN).withPen(PenConfig(ink, 1.7f)) }
        write("Optik - Linsen", 40f, 66f, 13f)
        word = strokes().drop(HandLettering.strokes("Optik -", 40f, 66f, 13f).size)
        write("Der Strahl geht durch die Mitte der Linse weiter", 28f, 262f, 9f)
        image("sheet.png", Backdrops.worksheet(), 150f, 92f, 380f, 265f)
        image("night.png", Backdrops.nightPhoto(), 292f, 392f, 270f, 191f, degrees = 4f)
        text(TextPayload(text = "Merke:", fontSize = 15f, background = 0xFFFFF3B0.toInt(), cornerRadius = 5f, padding = 10f), 44f, 420f, 170f, 150f)
        image("curves.png", Backdrops.transparentDrawing(), 60f, 610f, 230f, 172f)
        text(TextPayload(text = "Ein Textfeld ohne Füllung läuft über den Rand des Fotos und ist überall zu lesen", fontSize = 15f), 206f, 370f, 340f, 60f)
        write("f = 12", 190f, 196f, 9f)
        tools { it.copy(penStyle = PenStyle.BALLPOINT).withPen(PenConfig(ink, 1.3f)) }
        write("Brennweite", 62f, 480f, 9f)
        write("nicht vergessen!", 62f, 512f, 9f)
        write("Der Mond spiegelt sich im Wasser", 226f, 540f, 9f, slope = -0.02f)
        write("zwei Wellen, Abstand gleich", 110f, 640f, 9f)
        tools { it.copy(penStyle = PenStyle.PENCIL).withPen(PenConfig(0xFF3A3A3C.toInt(), 1.8f)) }
        write("mit Bleistift skizziert", 150f, 462f, 9.5f)
        tools { it.copy(penStyle = PenStyle.FELT).withPen(PenConfig(0xFFD9483B.toInt(), 2.2f)) }
        write("rot bleibt rot", 90f, 330f, 9f)
        tools { it.copy(active = Tool.SHAPE).withPen(PenConfig(ink, 1.6f)) }
        h.stroke(trace(470f, 640f, 330f, 480f), gapMs = 40)
        tools { it.copy(active = Tool.HIGHLIGHTER) }
        h.stroke(trace(28f, 258f, 560f, 258f), gapMs = 40)
        h.stroke(trace(60f, 508f, 400f, 508f), gapMs = 40)
        h.stroke(trace(100f, 636f, 330f, 636f), gapMs = 40)
        tools { it.copy(active = Tool.PEN, penStyle = PenStyle.BALLPOINT) }
    }

    /** The strokes of the second word of the heading. */
    private var word = emptyList<Long>()

    private fun strokes(): List<Long> {
        NativeEngine.selectAll(h.handle, NativeEngine.KIND_STROKE, FloatArray(4))
        return NativeEngine.selectionIds(h.handle).toList().also { NativeEngine.selectionClear(h.handle, FloatArray(4)) }
    }

    private fun shown(): Bitmap {
        h.idle()
        waitUntil(message = "ground") { h.controller.isRenderIdle }
        return h.renderPages()
    }

    private fun setting(adapt: Boolean) {
        // not blocking: a change of the tools still on its way to the same store needs the main thread
        app.scope.launch { app.settings.update { it.copy(adaptInk = adapt) } }
        waitUntil(message = "setting") { app.settings.settings.value.adaptInk == adapt }
    }

    private fun sideBySide(a: Bitmap, b: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(a.width + b.width + 20, a.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(a, 0f, 0f, null)
        c.drawBitmap(b, a.width + 20f, 0f, null)
        return out
    }

    @Test
    fun thePageOnDarkAndOnLightPaper() {
        open(PaperColors.INK)
        fill()
        val dark = h.renderPages()
        open(PaperColors.IVORY)
        fill()
        val light = h.renderPages()
        saveForInspection(sideBySide(dark, light), "backdrop_pages")
    }

    /** The dark page with everything as chosen, and with one word (the heading) that keeps its colour. */
    @Test
    fun theDarkPageOverruled() {
        open(PaperColors.INK)
        fill()
        val automatic = shown()
        setting(false)
        val chosen = shown()
        setting(true)
        assertTrue("everything is back", shown().sameAs(automatic))
        assertEquals(word.size, NativeEngine.selectIds(h.handle, word.toLongArray(), FloatArray(4)))
        h.controller.selectionState.refresh(h.slot())
        h.controller.setSelectionAdapts(false)
        h.controller.clearSelection()
        saveForInspection(sideBySide(chosen, shown()), "backdrop_override")
    }
}

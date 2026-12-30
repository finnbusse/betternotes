package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.FigureMarks
import de.finnbusse.betternotes.feature.editor.canvas.FigureRead
import de.finnbusse.betternotes.testing.FigureStates
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.RealInk
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What a figure says while the pen holds it, in the whole window. For looking at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
internal class FigureScreenshotTest : SplitPictures() {
    private val ink = 0xFF1F1F1F.toInt()
    private val blue = 0xFF1B4FD8.toInt()
    private val ids = HashMap<String, Long>()

    /** One square of the paper, pt. */
    private val q = 14.173f

    private fun letters(page: Long, text: String, x: Float, y: Float, size: Float = 7f, argb: Int = ink) = HandLettering.strokes(text, x, y, size).forEach { s ->
        val points = FloatArray(s.xs.size * 5) { i -> if (i % 5 == 0) s.xs[i / 5] else if (i % 5 == 1) s.ys[i / 5] else if (i % 5 == 2) s.ps[i / 5] else if (i % 5 == 3) 0f else i / 5 * 8f }
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, argb, 1.3f, 0f, 0, System.currentTimeMillis())
        NativeEngine.strokeAdd(stroke, points, s.xs.size, null, 0)
        NativeEngine.strokeEnd(stroke, FloatArray(4))
    }

    /** A figure with its corners at [at] (`x, y` each); an ellipse in the box between two of them. */
    private fun figure(page: Long, kind: Int, argb: Int, vararg at: Float): Long {
        val dirty = FloatArray(4)
        val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_SHAPE, argb, 1.6f, 0f, 0, System.currentTimeMillis())
        NativeEngine.strokeSetShape(s, kind)
        NativeEngine.strokeAdd(s, floatArrayOf(at[0], at[1], 0.5f, 0f, 0f, at[at.size / 2 / 2 * 2], at[at.size / 2 / 2 * 2 + 1], 0.5f, 0f, 50f), 2, null, 0)
        val id = NativeEngine.strokeEnd(s, dirty)
        if (kind == NativeEngine.SHAPE_LINE || kind == NativeEngine.SHAPE_TRIANGLE) NativeEngine.shapeSetPoints(page, id, at, dirty)
        return id
    }

    private fun window(paper: Int = PaperColors.INK, dark: Boolean = true, fill: (Long) -> Unit): CanvasEditorController {
        open(SplitViewState(), dark = dark) {
            runBlocking {
                app.library.closeTab(a.id)
                app.library.closeTab(b.id)
                a = app.library.createDocument(DocumentType.NOTEBOOK, "Geometrie", spec = PageSpec(595f, 842f, PaperTemplate.GRID, paper))
                app.library.openTab(a.id)
            }
            RealInk.fill(app, a.id, runBlocking { app.pages.getFirstPage(a.id)!!.id }, fill)
        }
        rest()
        return left().controller
    }

    private fun CanvasEditorController.look(x: Float, y: Float, scale: Float) {
        compose.runOnUiThread {
            viewport.place(scale, viewport.layout.left(0) + x, viewport.layout.top(0) + y, viewport.focusX, viewport.focusY)
            onViewportChanged()
            onViewportSettled()
        }
        rest()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private fun frames(count: Int) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        compose.mainClock.advanceTimeByFrame()
    }

    private fun picture(name: String) {
        repeat(20) { frames(1); Thread.sleep(4) }
        val file = java.io.File("build/outputs/roborazzi/$name.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use { photo().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @After
    fun time() = ShadowChoreographer.setPaused(false)

    private fun CanvasEditorController.select(id: Long) {
        compose.runOnUiThread { selectById(slots[0], id) }
        frames(30)
        rest()
    }

    private fun pen(c: CanvasEditorController) = compose.runOnUiThread { c.updateTools { it.copy(active = Tool.PEN) } }

    /** The figure in the hand is [state], held at the page point ([x], [y]). */
    private fun CanvasEditorController.says(state: FloatArray, handle: Int, x: Float, y: Float) = compose.runOnUiThread {
        marks.show(slots[0], FigureRead().apply { read(state) }, handle, toScreenX(slots[0], x), toScreenY(slots[0], y), pen = true)
    }

    private fun notes(page: Long) {
        letters(page, "Satz des Thales", 4 * q, 5 * q - 3, 10f)
        letters(page, "Jeder Winkel im Halbkreis ist ein rechter", 4 * q, 7 * q - 3)
    }

    @Test
    fun gerade() {
        val c = window { page ->
            notes(page)
            figure(page, NativeEngine.SHAPE_LINE, blue, 8 * q, 26 * q, 30 * q, 26 * q)
            figure(page, NativeEngine.SHAPE_LINE, ink, 9 * q, 26 * q, 26 * q, 13 * q)
        }
        c.look(270f, 300f, 2.3f)
        pen(c)
        c.says(FigureStates.path(9 * q, 26 * q, 26 * q, 13 * q, hints = listOf(FigureStates.point(9 * q, 26 * q), FigureStates.point(26 * q, 13 * q))), FigureMarks.ALL, 26 * q, 13 * q)
        picture("gerade")
    }

    @Test
    fun dreieck() {
        val at = floatArrayOf(8 * q, 25 * q, 29 * q, 25 * q, 20 * q, 14 * q)
        val c = window { page -> notes(page); ids["t"] = figure(page, NativeEngine.SHAPE_TRIANGLE, ink, *at) }
        c.look(270f, 300f, 2.3f)
        c.select(ids["t"]!!)
        picture("griffe-dreieck")
        c.says(FigureStates.closed(*at, hints = listOf(FigureStates.point(20 * q, 14 * q))), 2, 20 * q, 14 * q)
        picture("dreieck-ziehen")
    }

    @Test
    fun rechteck() {
        val at = floatArrayOf(9 * q, 14 * q, 27 * q, 14 * q, 27 * q, 25 * q, 9 * q, 25 * q)
        val c = window { page -> notes(page); ids["r"] = figure(page, NativeEngine.SHAPE_RECTANGLE, ink, *at) }
        c.look(270f, 300f, 2.3f)
        c.says(FigureStates.closed(*at, hints = listOf(FigureStates.point(27 * q, 25 * q))), 2, 27 * q, 25 * q)
        picture("rechteck")
    }

    @Test
    fun kreis() {
        val c = window { page ->
            notes(page)
            figure(page, NativeEngine.SHAPE_LINE, blue, 9 * q, 14 * q, 27 * q, 14 * q)
            figure(page, NativeEngine.SHAPE_LINE, blue, 9 * q, 24 * q, 27 * q, 24 * q)
            figure(page, NativeEngine.SHAPE_LINE, blue, 13 * q, 11 * q, 13 * q, 27 * q)
            figure(page, NativeEngine.SHAPE_LINE, blue, 23 * q, 11 * q, 23 * q, 27 * q)
            figure(page, NativeEngine.SHAPE_ELLIPSE, ink, 13 * q, 14 * q, 23 * q, 24 * q)
        }
        c.look(270f, 300f, 2.3f)
        pen(c)
        val touches = listOf(FigureStates.point(18 * q, 14 * q), FigureStates.point(23 * q, 19 * q), FigureStates.point(18 * q, 24 * q))
        c.says(FigureStates.ellipse(18 * q, 19 * q, 5 * q, hints = touches), FigureMarks.ALL, 22.3f * q, 16.5f * q)
        picture("kreis-zwischen-linien")
    }

    @Test
    fun ellipse() {
        val c = window { page -> notes(page); figure(page, NativeEngine.SHAPE_ELLIPSE, ink, 10 * q, 14 * q, 26 * q, 24 * q) }
        c.look(270f, 300f, 2.3f)
        c.says(FigureStates.ellipse(18 * q, 19 * q, 8 * q, 5 * q), 0, 26 * q, 19 * q)
        picture("ellipse")
    }

    @Test
    fun hell() {
        val at = floatArrayOf(8 * q, 25 * q, 29 * q, 25 * q, 8 * q, 13 * q)
        val c = window(PaperColors.WHITE, dark = false) { page -> notes(page); ids["t"] = figure(page, NativeEngine.SHAPE_TRIANGLE, ink, *at) }
        c.look(270f, 300f, 2.3f)
        c.select(ids["t"]!!)
        c.says(FigureStates.closed(*at, hints = listOf(floatArrayOf(8 * q, 25 * q, 40 * q, 25 * q), FigureStates.point(29 * q, 25 * q))), 1, 29 * q, 25 * q)
        picture("dreieck-hell")
    }

    @Test
    @Config(qualifiers = "de-w384dp-h832dp-port-xxhdpi")
    fun handy() {
        val at = floatArrayOf(3 * q, 25 * q, 19 * q, 25 * q, 14 * q, 15 * q)
        val c = window { page -> notes(page); ids["t"] = figure(page, NativeEngine.SHAPE_TRIANGLE, ink, *at) }
        c.look(160f, 270f, 3.3f)
        c.select(ids["t"]!!)
        c.says(FigureStates.closed(*at), 2, 14 * q, 15 * q)
        picture("handy")
    }
}

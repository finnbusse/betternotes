package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AccentColor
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

    /** One square of the paper, pt. There are 41 of them across and 59 down, in the middle of the page. */
    private val q = 5f / 25.4f * 72f

    /** The place of the lines [x] and [y] of the paper, counted from its left upper corner. */
    private fun h(x: Number) = (595f - 41 * q) / 2 + x.toFloat() * q
    private fun v(y: Number) = (842f - 59 * q) / 2 + y.toFloat() * q

    /** The crossings of these lines, `x, y` each. */
    private fun crossings(vararg at: Number) = FloatArray(at.size) { if (it % 2 == 0) h(at[it]) else v(at[it]) }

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
        open(SplitViewState(), dark = dark, accent = AccentColor.INDIGO) {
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
    }

    private fun pen(c: CanvasEditorController) = compose.runOnUiThread { c.updateTools { it.copy(active = Tool.PEN) } }

    /** The figure in the hand is [state], held at the page point ([x], [y]). */
    private fun CanvasEditorController.says(state: FloatArray, handle: Int, x: Float, y: Float) = compose.runOnUiThread {
        marks.show(slots[0], FigureRead().apply { read(state) }, handle, toScreenX(slots[0], x), toScreenY(slots[0], y), pen = true)
    }

    private fun notes(page: Long) {
        letters(page, "Satz des Thales", h(4), v(5) - 3, 10f)
        letters(page, "Der Winkel im Halbkreis ist ein rechter", h(4), v(7) - 3)
    }

    @Test
    fun gerade() {
        val c = window { page ->
            notes(page)
            figure(page, NativeEngine.SHAPE_LINE, blue, h(8), v(26), h(30), v(26))
            figure(page, NativeEngine.SHAPE_LINE, ink, h(9), v(26), h(26), v(13))
        }
        c.look(270f, 300f, 2.3f)
        pen(c)
        c.says(FigureStates.path(h(9), v(26), h(26), v(13), hints = listOf(FigureStates.point(h(9), v(26)), FigureStates.point(h(26), v(13)))), FigureMarks.ALL, h(26), v(13))
        picture("gerade")
    }

    @Test
    fun dreieck() {
        val at = crossings(8, 25, 29, 25, 20, 14)
        val c = window { page -> notes(page); ids["t"] = figure(page, NativeEngine.SHAPE_TRIANGLE, ink, *at) }
        c.look(270f, 300f, 2.3f)
        c.select(ids["t"]!!)
        picture("griffe-dreieck")
        c.says(FigureStates.closed(*at, hints = listOf(FigureStates.point(h(20), v(14)))), 2, h(20), v(14))
        picture("dreieck-ziehen")
    }

    @Test
    fun rechteck() {
        val at = crossings(9, 14, 27, 14, 27, 25, 9, 25)
        val c = window { page -> notes(page); ids["r"] = figure(page, NativeEngine.SHAPE_RECTANGLE, ink, *at) }
        c.look(270f, 300f, 2.3f)
        c.says(FigureStates.closed(*at, hints = listOf(FigureStates.point(h(27), v(25)))), 2, h(27), v(25))
        picture("rechteck")
    }

    @Test
    fun kreis() {
        val c = window { page ->
            notes(page)
            figure(page, NativeEngine.SHAPE_LINE, blue, h(9), v(14), h(27), v(14))
            figure(page, NativeEngine.SHAPE_LINE, blue, h(9), v(24), h(27), v(24))
            figure(page, NativeEngine.SHAPE_LINE, blue, h(13), v(11), h(13), v(27))
            figure(page, NativeEngine.SHAPE_LINE, blue, h(23), v(11), h(23), v(27))
            figure(page, NativeEngine.SHAPE_ELLIPSE, ink, h(13), v(14), h(23), v(24))
        }
        c.look(270f, 300f, 2.3f)
        pen(c)
        val touches = listOf(FigureStates.point(h(18), v(14)), FigureStates.point(h(23), v(19)), FigureStates.point(h(18), v(24)))
        c.says(FigureStates.ellipse(h(18), v(19), 5 * q, hints = touches), FigureMarks.ALL, h(22.3f), v(16.5f))
        picture("kreis-zwischen-linien")
    }

    @Test
    fun ellipse() {
        val c = window { page -> notes(page); figure(page, NativeEngine.SHAPE_ELLIPSE, ink, h(10), v(14), h(26), v(24)) }
        c.look(270f, 300f, 2.3f)
        c.says(FigureStates.ellipse(h(18), v(19), 8 * q, 5 * q), 0, h(26), v(19))
        picture("ellipse")
    }

    @Test
    fun hell() {
        val at = crossings(8, 25, 29, 25, 8, 13)
        val c = window(PaperColors.WHITE, dark = false) { page -> notes(page); ids["t"] = figure(page, NativeEngine.SHAPE_TRIANGLE, ink, *at) }
        c.look(270f, 300f, 2.3f)
        c.select(ids["t"]!!)
        c.says(FigureStates.closed(*at, hints = listOf(crossings(8, 25, 40, 25), FigureStates.point(h(29), v(25)))), 1, h(29), v(25))
        picture("dreieck-hell")
    }

    @Test
    @Config(qualifiers = "de-w384dp-h832dp-port-xxhdpi")
    fun handy() {
        val at = crossings(3, 25, 19, 25, 14, 15)
        val c = window { page -> notes(page); ids["t"] = figure(page, NativeEngine.SHAPE_TRIANGLE, ink, *at) }
        c.look(160f, 270f, 3.3f)
        c.select(ids["t"]!!)
        c.says(FigureStates.closed(*at), 2, h(14), v(15))
        picture("handy")
    }
}

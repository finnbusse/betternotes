package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import android.view.MotionEvent
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.HandwrittenPage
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

/** What is pulled about, in the window of a tablet with nine tabs. For looking at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
internal class SelectionScreenshotTest : SplitPictures() {
    private val ink = 0xFF1F1F1F.toInt()
    private val blue = 0xFF1B4FD8.toInt()
    private val red = 0xFFD9483B.toInt()
    private var hand = Offset.Zero
    private var line = 0L
    private var slope = 0L
    private val block = ArrayList<Long>()

    private fun letters(page: Long, text: String, x: Float, y: Float, size: Float = 7f, argb: Int = ink) = HandLettering.strokes(text, x, y, size).map { s ->
        val points = FloatArray(s.xs.size * 5) { i -> if (i % 5 == 0) s.xs[i / 5] else if (i % 5 == 1) s.ys[i / 5] else if (i % 5 == 2) s.ps[i / 5] else if (i % 5 == 3) 0f else i / 5 * 8f }
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, argb, 1.3f, 0f, 0, System.currentTimeMillis())
        NativeEngine.strokeAdd(stroke, points, s.xs.size, null, 0)
        NativeEngine.strokeEnd(stroke, FloatArray(4))
    }

    private fun shape(page: Long, kind: Int, argb: Int, vararg corners: Float): Long {
        val d = FloatArray(4)
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_SHAPE, argb, 1.6f, 0f, 0, System.currentTimeMillis())
        NativeEngine.strokeSetShape(stroke, kind, 0.35f, null, NativeEngine.SNAP_CATCHES)
        NativeEngine.strokeAdd(stroke, floatArrayOf(corners[0], corners[1], 0.5f, 0f, 0f, corners[0] + 60f, corners[1] + 40f, 0.5f, 0f, 50f), 2, null, 0)
        return NativeEngine.strokeEnd(stroke, d).also { NativeEngine.shapeSetPoints(page, it, corners, d) }
    }

    private fun row(n: Int) = HandwrittenPage.line(n) - 1

    private fun write() {
        runBlocking { app.library.renameDocument(a.id, "Physik LK"); app.library.renameDocument(b.id, "Mathe LK") }
        runBlocking { repeat(2) { app.pages.addPage(a.id, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE)) } }
        val pages = runBlocking { app.pages.getPages(a.id) }
        RealInk.fill(app, a.id, pages[0].id) { page ->
            letters(page, "Schiefe Ebene", 60f, row(1), 10f)
            letters(page, "Der Klotz ruht. Die Hangabtriebskraft ist so", 60f, row(3))
            letters(page, "stark wie die Haftreibung.", 60f, row(4))
            letters(page, "Skizze mit der Gewichtskraft", 60f, row(17))
            slope = shape(page, NativeEngine.SHAPE_TRIANGLE, ink, 90f, 745f, 330f, 745f, 330f, 610f)
            line = shape(page, NativeEngine.SHAPE_LINE, blue, 380f, 720f, 500f, 650f)
            block += shape(page, NativeEngine.SHAPE_ARROW, red, 225f, 655f, 225f, 730f)
            block += letters(page, "G", 232f, 728f, 8f, red)
            letters(page, "Weg", 445f, 706f, 7f, blue)
        }
        RealInk.fill(app, a.id, pages[1].id) { page ->
            letters(page, "Die zwei Teile der Kraft", 60f, row(1), 10f)
        }
        RealInk.fill(app, b.id, runBlocking { app.pages.getFirstPage(b.id)!!.id }) { page ->
            letters(page, "Steigung", 60f, 70f, 10f)
            letters(page, "Das Dreieck zeigt die Steigung der Geraden.", 60f, 110f)
        }
        runBlocking {
            for (id in listOf(a.id, b.id)) app.library.closeTab(id)
            for (title in listOf("Deutsch", "Englisch", "Geschichte")) app.library.openTab(notebook(title, PaperTemplate.RULED).id)
            app.library.openTab(a.id)
            app.library.openTab(b.id)
            for (title in listOf("Religion", "Whiteboard", "Kunst", "Notizheft")) app.library.openTab(notebook(title, PaperTemplate.RULED).id)
        }
    }

    private fun window(dark: Boolean, panel: Boolean = true): CanvasEditorController {
        open(SplitViewState(), dark = dark) { write() }
        if (panel) compose.onNodeWithContentDescription("Seiten").performClick()
        rest()
        return left().controller
    }

    /** The page [index] has its row [y] (pt) in the middle of the window. */
    private fun CanvasEditorController.look(index: Int, y: Float, scale: Float) {
        compose.runOnUiThread {
            viewport.place(scale, viewport.layout.centerX(index), viewport.layout.top(index) + y, viewport.focusX, viewport.focusY)
            onViewportChanged()
            onViewportSettled()
        }
        rest()
    }

    private fun CanvasEditorController.select(vararg ids: Long) {
        compose.runOnUiThread {
            updateTools { it.copy(active = Tool.LASSO) }
            NativeEngine.selectIds(slots[0].engine!!.handle, ids, FloatArray(4))
            selectionState.refresh(slots[0], changed = false)
        }
        rest()
    }

    private fun point(view: CanvasHostView, x: Float, y: Float, index: Int = 0): Offset {
        val c = view.controller
        return placeOf(view).topLeft + Offset(c.toScreenX(c.slots[index], x), c.toScreenY(c.slots[index], y))
    }

    private fun frames(count: Int) = repeat(count) {
        // on a device this happens before every frame; here nobody does it while nothing composes, and the pill would be left behind
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        compose.mainClock.advanceTimeByFrame()
    }

    /** A pen or finger takes hold of [from] and goes to [to]; it is still there afterwards. */
    private fun take(from: Offset, to: Offset, tool: Int = MotionEvent.TOOL_TYPE_FINGER, steps: Int = 16) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val way = to - from
        val reach = way + way / way.getDistance() * slop / if (tool == MotionEvent.TOOL_TYPE_STYLUS) 3f else 1f
        touch(MotionEvent.ACTION_DOWN, from.x, from.y, tool)
        for (i in 1..steps) {
            val at = from + reach * (i / steps.toFloat())
            touch(MotionEvent.ACTION_MOVE, at.x, at.y, tool)
            hand = at
            frames(1)
        }
        repeat(20) { frames(1); Thread.sleep(5) }
    }

    @After
    fun time() = ShadowChoreographer.setPaused(false)

    private fun toTheNextPage(dark: Boolean) {
        val c = window(dark)
        c.look(0, 830f, 1.55f)
        c.select(slope, *block.toLongArray())
        take(point(left(), 180f, 700f), point(left(), 230f, 190f, 1))
        save("selection_next_page" + tone(dark))
    }

    private fun intoTheOtherHalf(dark: Boolean) {
        window(dark, panel = false)
        act { open(b.id) }
        rest()
        val (l, r) = canvases()
        l.controller.look(0, 600f, 1.7f)
        r.controller.look(0, 300f, 1.7f)
        l.controller.select(slope, *block.toLongArray())
        take(point(l, 180f, 700f), Offset((placeOf(l).right + placeOf(r).left) / 2 - 20f, placeOf(l).center.y - 60f))
        save("selection_other_half" + tone(dark))
    }

    /** What was black on white paper is light over a dark board, and at its own place it is as ever. */
    private fun ontoADarkBoard(dark: Boolean) {
        window(dark, panel = false)
        val board = runBlocking { app.library.createDocument(DocumentType.WHITEBOARD, "Tafel", spec = PageSpec(595f, 842f, PaperTemplate.DOTTED, 0xFF1B1B1B.toInt())) }.id
        act { open(board) }
        rest()
        val (l, r) = canvases()
        l.controller.look(0, 600f, 1.7f)
        l.controller.select(slope, *block.toLongArray())
        take(point(l, 180f, 700f), placeOf(r).center + Offset(-120f, 60f))
        save("selection_dark_board" + tone(dark))
    }

    private fun corners(dark: Boolean) {
        val c = window(dark)
        c.look(0, 640f, 2.6f)
        c.select(line)
        save("selection_line_rests" + tone(dark))
        take(point(left(), 500f, 650f), point(left(), 490f, 600f), MotionEvent.TOOL_TYPE_STYLUS)
        save("selection_line" + tone(dark))
        touch(MotionEvent.ACTION_UP, hand.x, hand.y, MotionEvent.TOOL_TYPE_STYLUS)
        repeat(80) { frames(1); Thread.sleep(2) }
        ShadowChoreographer.setPaused(false)
        rest()
        compose.runOnUiThread { c.selectionState.clear() }
        c.select(slope)
        save("selection_triangle_rests" + tone(dark))
        take(point(left(), 330f, 610f), point(left(), 331f, 575f), MotionEvent.TOOL_TYPE_STYLUS)
        save("selection_triangle" + tone(dark))
    }

    private fun tone(dark: Boolean) = if (dark) "_dark" else "_light"

    @Test
    fun nextPageDark() = toTheNextPage(true)

    @Test
    fun nextPageLight() = toTheNextPage(false)

    @Test
    fun otherHalfDark() = intoTheOtherHalf(true)

    @Test
    fun otherHalfLight() = intoTheOtherHalf(false)

    @Test
    fun darkBoardDark() = ontoADarkBoard(true)

    @Test
    fun darkBoardLight() = ontoADarkBoard(false)

    @Test
    fun cornersDark() = corners(true)

    @Test
    fun cornersLight() = corners(false)
}

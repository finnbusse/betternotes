package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.Tool
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.robolectric.shadows.ShadowChoreographer

/** The real canvas with several pages in view, and a finger that pulls what is selected from one to the other. */
internal abstract class SelectionPages : BackdropCanvas() {
    protected val c get() = h.controller
    protected val sel get() = c.selectionState
    protected val travel get() = c.travel

    /** The finger, px of the canvas, and how far it is below the middle of what it holds. */
    protected var x = 0f
    protected var y = 0f
    protected var grip = 0f

    protected fun open(pages: Int = 2, mode: ScrollMode = ScrollMode.VERTICAL, type: DocumentType = DocumentType.NOTEBOOK, papers: List<Int> = List(pages) { PaperColors.WHITE }, wait: Boolean = true, template: PaperTemplate = PaperTemplate.BLANK, before: () -> Unit = {}) {
        fun spec(paper: Int) = PageSpec(595f, 842f, template, paper)
        docId = runBlocking { app.library.createDocument(type, "Test", spec = spec(papers[0]), scrollMode = mode) }.id
        runBlocking { for (i in 1 until pages) app.pages.addPage(docId, position = i, spec = spec(papers[i])) }
        before()
        harness = CanvasHarness(app, docId, waitForPage = wait)
        // frames come one by one: pages that move on under a finger ask for them as long as it is there
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(8))
        waitUntil(message = "the pages in view") { h.advance(16); !wait || (0 until minOf(pages, 2)).all { h.slot(it).engine != null } }
    }

    /** The upper edge of the page [index] lies in the middle of the view, at [scale] px per pt. */
    protected fun lookBetween(index: Int = 1, scale: Float = 1f) {
        val vp = c.viewport
        val s = vp.clampScale(scale)
        val l = vp.layout
        if (l.mode == ScrollMode.HORIZONTAL) vp.place(s, l.left(index), l.centerY(index), vp.focusX, vp.focusY) else vp.place(s, l.centerX(index), l.top(index), vp.focusX, vp.height / 2f)
        c.onViewportChanged()
        // so long the pen has written; and the hand that held it is not taken for a palm any more
        h.advance(20_000)
    }

    protected fun select(vararg ids: Long, index: Int = 0) {
        val ps = h.slot(index)
        NativeEngine.selectIds(ps.engine!!.handle, if (ids.isEmpty()) NativeEngine.elementIds(ps.engine!!.handle) else ids, FloatArray(4))
        sel.refresh(ps, changed = false)
        screen()
    }

    /** Takes hold of the middle of the selection, which hangs on the finger from there on. */
    protected fun take(kind: PointerKind = PointerKind.FINGER) {
        val ps = sel.slot!!
        val at = c.toScreenX(ps, (sel.bounds[0] + sel.bounds[2]) / 2) to c.toScreenY(ps, (sel.bounds[1] + sel.bounds[3]) / 2)
        x = at.first
        y = at.second
        h.press(x, y, kind)
        h.advance(8)
        // it goes from where the way tells a drag from a tap, and that is not made up for
        grip = c.input.classifier.touchSlop / if (kind == PointerKind.STYLUS) 3f else 1f
        h.slide(x, y + grip + 0.001f)
        y += grip
        h.slide(x, y)
        assertTrue("it hangs on the finger", sel.transforming)
    }

    /** The finger goes to a place of the canvas (px), and [each] sees every frame of that. */
    protected fun pull(toX: Float, toY: Float, steps: Int = 8, each: () -> Unit = {}) {
        val (fromX, fromY) = x to y
        for (i in 1..steps) {
            x = fromX + (toX - fromX) * i / steps
            y = fromY + (toY - fromY) * i / steps
            h.slide(x, y)
            h.advance(8)
            each()
        }
    }

    /** The middle of what is selected goes to a place of the page [index] (pt). */
    protected fun pullTo(index: Int, px: Float, py: Float, steps: Int = 8, each: () -> Unit = {}) = pull(h.sx(px, index), h.sy(py, index) + grip, steps, each)

    /** Lets time go by until what was let go lies where it belongs, on the disk as well. */
    protected fun rest() {
        waitUntil(message = "it has arrived") { h.advance(16); !c.makeRoom.isBusy && !travel.isSeen }
        h.advance(1_200)
        waitUntil(message = "the page rests") { h.advance(16); h.renderPages(); c.isRenderIdle }
    }

    protected fun drop() {
        h.lift()
        rest()
    }

    protected fun undo() { c.undo(); rest() }
    protected fun redo() { c.redo(); rest() }

    protected fun counts() = c.slots.map { NativeEngine.pageElementCount(c.loadNow(it)!!.handle, NativeEngine.KIND_ALL) }

    /** The bounds of what is selected, as the engine has them. */
    protected fun place(): FloatArray = FloatArray(4).also { NativeEngine.selectionBounds(sel.slot!!.engine!!.handle, it) }

    protected fun assertPlace(message: String, l: Float, t: Float, r: Float, b: Float, delta: Float = 0.2f) = assertArrayEquals(message, floatArrayOf(l, t, r, b), place(), delta)

    /** What is on the screen in this moment: nobody waits for a tile. */
    protected fun shot(): Bitmap = Bitmap.createBitmap(h.view.width, h.view.height, Bitmap.Config.ARGB_8888).also {
        val canvas = Canvas(it)
        c.renderer.drawPages(canvas)
        c.renderer.drawOverlay(canvas)
    }

    protected fun dark(bmp: Bitmap = shot(), isInk: (Int) -> Boolean = { it ushr 24 == 0xFF && it and 0xFF < 90 && it shr 16 and 0xFF < 90 }): Int {
        val row = IntArray(bmp.width)
        var n = 0
        for (yy in 0 until bmp.height) {
            bmp.getPixels(row, 0, bmp.width, 0, yy, bmp.width, 1)
            for (p in row) if (isInk(p)) n++
        }
        return n
    }

    /** From now on until everything rests there is ink on the screen in every frame, and never twice as much. */
    protected fun watch(wanted: Int, message: String) {
        val end = System.currentTimeMillis() + 10_000
        var quiet = 0
        while (quiet < 6) {
            val n = dark()
            if (n < wanted * 0.75f || n > wanted * 1.3f) {
                saveForInspection(shot(), "selection_" + message.replace(' ', '_'))
                fail("$message: $n of $wanted px")
            }
            h.advance(4)
            Thread.sleep(2)
            if (c.makeRoom.isBusy || travel.isSeen || !c.isRenderIdle) quiet = 0 else quiet++
            if (System.currentTimeMillis() > end) fail("$message: it does not come to rest")
        }
    }

    protected fun lasso() = tools { it.copy(active = Tool.LASSO) }
}

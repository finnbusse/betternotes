package de.finnbusse.betternotes.feature.editor.graph

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.geometry.Offset
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.canvas.inkInView
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
import de.finnbusse.betternotes.feature.editor.canvas.takeTo
import de.finnbusse.betternotes.feature.editor.render.InkGround
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Axes that are ink already and were found in the selection, for "Funktion ergänzen".
 *
 * @property unitX what a tick stands for; null when their numbers cannot be read
 * @property functions how many functions are drawn in them
 */
internal class DrawnAxes(
    val originX: Float,
    val originY: Float,
    val tickX: Float,
    val tickY: Float,
    val unitX: TickUnit?,
    val unitY: TickUnit?,
    val area: PlotArea,
    val functions: Int,
) {
    /** The whole ticks there are. */
    val range = GraphRange(
        left = -floor((originX - area.left) / tickX).toInt(),
        right = ticks((area.right - originX) / tickX, tickX),
        bottom = -floor((area.bottom - originY) / tickY).toInt(),
        top = ticks((originY - area.top) / tickY, tickY),
    )

    /** The number of the last tick on an axis that is [length] ticks long, its head included. */
    private fun ticks(length: Float, tick: Float): Int {
        // the head is shorter than a tick, unless the ticks are very close
        val head = PlotArea.HEAD_PT / tick
        return (if (head < 1f) floor(length) else ceil(length - head - HALF)).toInt().coerceAtLeast(1)
    }

    companion object {
        private const val VALUES = 11
        private const val HALF = 0.5f

        /** The axes in the selection of the engine page [page]; null when there are none. Main thread, some milliseconds at most. */
        fun read(page: Long): DrawnAxes? {
            val v = FloatArray(VALUES)
            if (!NativeEngine.plotReadAxes(page, v)) return null
            return DrawnAxes(v[0], v[1], v[2], v[3], TickUnit.read(v[4]), TickUnit.read(v[5]), PlotArea(v[6], v[7], v[8], v[9]), v[10].roundToInt())
        }
    }
}

/** The page [pageId] of a [CanvasEditorController] as a graph sees it. */
internal class ControllerPlotCanvas(
    private val c: CanvasEditorController,
    override val pageId: String,
    override val isPhone: Boolean,
) : PlotCanvas {
    private val slot: PageSlot? get() = c.slot(pageId)
    private val range = IntArray(4)
    private val rect = RectF()
    private val dirty = FloatArray(4)
    private var looking: Job? = null

    override val density get() = c.density
    override val isNarrow get() = c.context.resources.configuration.screenWidthDp < NARROW_DP
    override val scale get() = c.viewport.scale
    override val fitScale get() = min(c.viewport.baseScale, if (pageHeight > 0f) c.viewport.height / pageHeight else Float.MAX_VALUE)
    override val pageWidth get() = slot?.clipW ?: 0f
    override val pageHeight get() = slot?.clipH ?: 0f
    override val grid get() = slot?.printedLines ?: NO_LINES
    override val ground get() = slot?.ground ?: InkGround.NONE
    override val isWriting get() = c.isDrawing.value

    override fun screenX(pageX: Float): Float = slot?.let { c.toScreenX(it, pageX) } ?: pageX
    override fun screenY(pageY: Float): Float = slot?.let { c.toScreenY(it, pageY) } ?: pageY
    override fun pageX(screenX: Float): Float = slot?.let { c.toPageX(it, screenX) } ?: screenX
    override fun pageY(screenY: Float): Float = slot?.let { c.toPageY(it, screenY) } ?: screenY

    override val now: Long get() = SystemClock.uptimeMillis()

    override fun later(ms: Long, act: () -> Unit): () -> Unit {
        val job = c.scope.launch {
            delay(ms)
            act()
        }
        return { job.cancel() }
    }

    private var inkAround = PageInk { 0f }
    override val sliderPage get() = SliderPage(pageWidth, pageHeight, grid, inkAround)

    override fun lookAround(x: Float, y: Float) {
        val ps = slot ?: return
        // the same fineness however far the page is zoomed
        val scale = LOOK_DP_PER_PT * c.density
        val area = if (ps.clipW > 0f) {
            androidx.compose.ui.geometry.Rect(0f, 0f, ps.clipW * scale, ps.clipH * scale)
        } else {
            androidx.compose.ui.geometry.Rect(Offset(x, y) * scale, LOOK_AROUND_PT * scale)
        }
        looking?.cancel()
        looking = c.scope.launch {
            val map = c.inkInView(ps, view = PageView(scale, 0f, 0f), area = area, flags = NativeEngine.RENDER_SKIP_LIFTED)
            inkAround = PageInk { r -> map.under(androidx.compose.ui.geometry.Rect(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)) }
        }
    }

    override fun requestFrame() = c.requestFrame()

    override fun redraw() {
        c.host?.invalidateOverlay()
    }

    override fun tick(tick: Tick) = c.feel(tick)

    override fun excludeGestures(areas: List<Rect>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.host?.systemGestureExclusionRects = areas
    }

    override fun insert(spec: String): InsertedInk? {
        val ps = slot ?: return null
        val page = c.loadNow(ps) ?: return null
        c.selectionState.clear()
        // The engine refuses what it cannot draw; the keyboard has checked every term before.
        val added = try {
            NativeEngine.plotCommit(page.handle, spec, System.currentTimeMillis(), dirty)
        } catch (e: RuntimeException) {
            Log.e("PlotCommit", "the graph was not inserted", e)
            0
        }
        if (added == 0) {
            c.readOnlyPageTouched(ps)
            return null
        }
        val revision = c.engineCall { NativeEngine.pageRevision(page.handle) } ?: 0L
        val ink = InsertedInk(dirty[0], dirty[1], dirty[2], dirty[3], revision)
        c.applied(ps, dirty, 1, layer = NativeEngine.LAYER_INK)
        return ink
    }

    override fun goTo(ink: InsertedInk) {
        val ps = slot ?: return
        if (inView(ps, ink)) return
        val vp = c.viewport
        val left = vp.focusX - (ink.left + ink.right) / 2 * scale
        val top = vp.focusY - (ink.top + ink.bottom) / 2 * scale
        c.takeTo(ps, PageView(scale, left, top), animate = ValueAnimator.areAnimatorsEnabled())
    }

    override fun isShown(ink: InsertedInk): Boolean {
        val ps = slot ?: return true
        if (!inView(ps, ink)) return true
        return c.tiles.isCurrent(
            ps.slot, NativeEngine.LAYER_INK, c.renderLevel, rect.left, rect.top, rect.right, rect.bottom, ps.clipW, ps.clipH, ink.revision, range,
        )
    }

    override fun clipOutShown(canvas: Canvas, ink: InsertedInk) {
        val ps = slot ?: return
        if (inView(ps, ink)) c.renderer.clipOutTiles(canvas, ps, NativeEngine.LAYER_INK, rect) { it.upTo >= ink.revision }
    }

    /** The part of [ink] in view, into [rect]; false when there is none. */
    private fun inView(ps: PageSlot, ink: InsertedInk): Boolean {
        rect.set(ink.left, ink.top, ink.right, ink.bottom)
        return c.renderer.cutToView(ps, rect)
    }

    private companion object {
        /** A page that is not there has none. */
        val NO_LINES = PrintedGrid.of(PaperTemplate.BLANK, 0f, 0f, 0f)

        /** A window that is narrower has no room for a slider beside a graph. */
        const val NARROW_DP = 600

        /** The page is looked at as large as this: ink is told apart to 2 pt then. */
        const val LOOK_DP_PER_PT = 2f

        /** On a board so far around the graph. */
        const val LOOK_AROUND_PT = 800f
    }
}

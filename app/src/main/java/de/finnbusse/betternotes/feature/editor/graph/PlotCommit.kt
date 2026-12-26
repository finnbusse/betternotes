package de.finnbusse.betternotes.feature.editor.graph

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.canvas.inkInView
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
import de.finnbusse.betternotes.feature.editor.canvas.takeTo
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.feature.editor.render.InkGround
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The graph that is being built on one canvas, from "Koordinatensystem" to "Fertig" or
 * "Abbrechen". One per canvas; main thread.
 *
 * The editor makes a [GraphSession] and gives it to [start]; while [session] is not null the keyboard
 * is there and types into it. [insert] makes ink of it, [cancel] throws it away. Nothing of it reaches
 * the page before [insert]: when the app is closed in between, the page is as it was.
 *
 * @param scope lives as long as the canvas, on the main thread without a delay (`Main.immediate`)
 * @param guests the things that lie on this canvas
 * @param pill the one that says measures on it
 * @param onDiscarded something was done that is worth keeping: "Graph verworfen" is to be said,
 *   with a "Rückgängig" that calls [bringBack]
 * @param onRefused the page did not take the graph; that is to be said, the keyboard stays
 */
internal class GraphBuilder(
    private val scope: CoroutineScope,
    private val guests: PageGuests,
    private val pill: MeasurePillState,
    private val onDiscarded: () -> Unit,
    private val onRefused: () -> Unit,
    private val makeGuest: (GraphSession, PlotCanvas, PrintedGrid, PlotArea?, Boolean) -> PlotGuest =
        { session, canvas, grid, drawn, exact -> PlotGuest(session, canvas, pill, grid, drawn, exact) },
) {
    /** A graph with all that is needed to show it again. */
    private class Build(val session: GraphSession, val canvas: PlotCanvas, val grid: PrintedGrid, val axes: DrawnAxes?, val exact: Boolean) {
        val drawn: PlotArea? get() = axes?.area
    }

    private var build: Build? = null
    private var discarded: Build? = null
    private var watching: Job? = null

    /** What the keyboard types into; null when there is none. */
    var session: GraphSession? by mutableStateOf(null)
        private set

    /** The graph on the page; null when there is none. */
    var guest: PlotGuest? by mutableStateOf(null)
        private set

    /** Asked at each touch of the graph: while a key is held nothing of it answers. */
    var isBlocked: () -> Boolean = { false }

    /** The page of the graph; null when there is none. */
    val pageId: String? get() = build?.canvas?.pageId

    /** The axes the functions are added to, when they are ink already. */
    val axes: DrawnAxes? get() = build?.axes

    /** There is something [bringBack] can bring back. */
    val canBringBack: Boolean get() = discarded != null

    /**
     * Shows [session] on the page of [canvas]. A graph that is there already goes as with [cancel].
     *
     * @param grid the printed lines of the page
     * @param drawn the axes the functions are added to, when they are ink already
     * @param exact the pen is set to keep its colours (`!ToolState.adaptInk`)
     */
    fun start(session: GraphSession, canvas: PlotCanvas, grid: PrintedGrid, drawn: DrawnAxes? = null, exact: Boolean = false) {
        cancel()
        show(Build(session, canvas, grid, drawn, exact))
    }

    private fun show(b: Build) {
        val g = makeGuest(b.session, b.canvas, b.grid, b.drawn, b.exact)
        g.onGone = { guests.remove(g) }
        g.isBlocked = { isBlocked() }
        // the page is gone, and with it the place where the graph could come back to
        g.onPageLost = {
            if (guest === g) close()
            if (discarded?.canvas?.pageId == b.canvas.pageId) discarded = null
            guests.remove(g)
        }
        build = b
        guest = g
        session = b.session
        guests.add(g)
        g.sync()
        // the keyboard types into the session; what the hand does on the page has been shown by then
        watching = scope.launch { snapshotFlow { PlotSheet.of(b.session, b.drawn, b.exact) }.collect { g.sync() } }
    }

    /**
     * "Fertig": the graph becomes ink in one undo step and lies exactly where its preview was. When
     * somebody has leafed on in the meantime the page comes back to it. Nothing is selected
     * afterwards. False when it cannot be inserted now, and then nothing has changed. Whoever calls it gives the hand its Confirm.
     */
    fun insert(): Boolean {
        val b = build ?: return false
        val g = guest ?: return false
        if (!b.session.canInsert) return false
        val spec = PlotSheet.of(b.session, b.drawn, b.exact)?.inkText() ?: return false
        g.sync()
        val ink = b.canvas.insert(spec)
        if (ink == null) {
            onRefused()
            return false
        }
        close()
        discarded = null
        g.land(ink)
        b.canvas.goTo(ink)
        return true
    }

    /** The page [pageId] is needed: a graph is being built on it. It stays open however far somebody leafs on. */
    fun holds(pageId: String): Boolean = this.pageId == pageId

    /**
     * "Abbrechen", Back, another page, reading: the graph goes. If more was done than anybody would do
     * again without a word, [onDiscarded] is called and it can be brought back.
     */
    fun cancel() {
        val b = build ?: return
        val g = guest
        close()
        g?.leave()
        discarded = b.takeIf { it.session.isWorthKeeping }
        if (discarded != null) onDiscarded()
    }

    /** What was thrown away was a graph that is still there as it was before; null when nothing was. */
    val isChangeDiscarded: Boolean? get() = discarded?.session?.isReopened

    /** "Rückgängig" after [cancel]: keyboard and graph are back as they were. False when there is nothing to come back. */
    fun bringBack(): Boolean {
        val b = discarded ?: return false
        discarded = null
        if (build != null) return false
        show(b)
        return true
    }

    /** The snackbar is gone: what was thrown away stays so. */
    fun forget() {
        discarded = null
    }

    /** The canvas closes. */
    fun dispose() {
        guest?.let(guests::remove)
        close()
        discarded = null
    }

    private fun close() {
        watching?.cancel()
        watching = null
        build = null
        guest = null
        session = null
    }
}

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

    /** As a small text, for the state that is kept when the system ends the app. */
    fun text(): String = listOf(originX, originY, tickX, tickY, unitX?.value, unitY?.value, area.left, area.top, area.right, area.bottom, functions).joinToString(" ")

    companion object {
        /** What [text] has written; null when it is none of these texts. */
        fun of(text: String): DrawnAxes? = runCatching {
            val words = text.split(' ')
            fun number(i: Int) = words[i].toFloat()
            fun unit(i: Int) = words[i].takeIf { it != "null" }?.let { TickUnit(it.toDouble()) }
            DrawnAxes(number(0), number(1), number(2), number(3), unit(4), unit(5), PlotArea(number(6), number(7), number(8), number(9)), words[VALUES - 1].toInt())
        }.getOrNull()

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
    override val scale get() = c.viewport.scale
    override val fitScale get() = c.viewport.baseScale
    override val pageWidth get() = slot?.clipW ?: 0f
    override val pageHeight get() = slot?.clipH ?: 0f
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

    override var sliderPage = SliderPage(pageWidth, pageHeight, slot?.printedLines ?: PrintedGrid.of(PaperTemplate.BLANK, 0f, 0f, 0f)) { 0f }
        private set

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
            sliderPage = SliderPage(ps.clipW, ps.clipH, ps.printedLines) { r ->
                map.under(androidx.compose.ui.geometry.Rect(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale))
            }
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
        /** The page is looked at as large as this: ink is told apart to 2 pt then. */
        const val LOOK_DP_PER_PT = 2f

        /** On a board so far around the graph. */
        const val LOOK_AROUND_PT = 800f
    }
}

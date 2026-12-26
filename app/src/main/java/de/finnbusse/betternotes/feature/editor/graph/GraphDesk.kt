package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.RectF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.isNoticed
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import java.text.DecimalFormatSymbols
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Koordinatensystem" and "Funktion ergänzen" on the canvas [c]: puts together what a graph begins
 * with, the pen, the paper and a free place, gives it to [graphs], and sees to it that the page
 * does not lie below the card. One per canvas; main thread.
 *
 * [GraphOnCanvas] says what happens to the card: [cardIs] when it has come and each time it has
 * grown, [axesHaveChanged] when a handle was let go, [closed] when it is gone. `taken` is what
 * covers the canvas in px ([GraphRoom.taken]).
 */
internal class GraphDesk(private val c: CanvasEditorController, val graphs: GraphBuilder) {
    private var glide: PageGlide? = null
    private var settling: Job? = null

    /** Where the page goes as soon as the card is there. */
    private var first: PageView? = null

    /** The graphs that are ink already. */
    val finished = FinishedGraphs(c, graphs, ::isPhoneWindow)

    init {
        graphs.onShow = { pageId ->
            val glide = glide
            if (glide?.pageId == pageId) glide.showOther() else this.glide = null
        }
    }

    /** A window as narrow as that of a phone: everything can be hit from a little farther away. */
    private fun isPhoneWindow(): Boolean = c.context.resources.configuration.smallestScreenWidthDp < TABLET_FROM_DP

    /** What covers the canvas as long as the card is there, the card too; null without one. A pill keeps clear of it. */
    var taken: List<Rect>? by mutableStateOf(null)
        private set

    /** The card where it lies beside the page and not across all of the window; px. Null without one. */
    val cardBeside: Rect? get() = taken?.lastOrNull()?.takeIf { it.left >= c.viewport.width * PageGlide.LEAST_BESIDE }

    /**
     * New axes on the page in the middle of the view, where they cover the least. False when nothing
     * can be drawn there, or the page does not get ready. There is one graph at a time: one that is
     * being built out of sight comes into view, or makes way when it is still empty.
     */
    suspend fun start(taken: List<Rect>, isPhone: Boolean): Boolean {
        val last = graphs.session
        if (last != null && (isInView(last) || last.typedSigns > 0)) {
            if (!isInView(last)) glide?.fetch(last, animate = true)
            return true
        }
        val ps = c.slots.getOrNull(c.viewport.centerPage()) ?: return false
        // one that has just come into view is still read from the disk
        withTimeoutOrNull(PAGE_MS) { while (ps.engine == null && c.slot(ps.id) === ps) delay(FRAME_MS) }
            ?: c.message(R.string.editor_action_failed)
        if (!canDraw(ps)) return false
        val spot = PlotPlace.look(c, ps, taken, isPhone)
        // somebody may have been faster than the worker
        if (graphs.session !== last) return true
        if (c.slot(ps.id) !== ps || !canDraw(ps)) return false
        closed(animate = false)
        first = spot.view
        show(ps, isPhone, null, spot.originX, spot.originY, spot.range)
        return true
    }

    /** So much of the axes of [session] is in view that nobody has to look for them. */
    private fun isInView(session: GraphSession): Boolean {
        val ps = graphs.pageId?.let(c::slot) ?: return false
        val a = PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, session.range)
        return c.isNoticed(ps, RectF(a.left, a.top, a.right, a.bottom))
    }

    /** The axes in the selection, once it has settled; null when there are none, and then nothing can be added. */
    fun drawnAxes(): DrawnAxes? {
        val page = c.selectionState.slot?.engine?.takeIf { !it.readOnly } ?: return null
        return c.engineCall { DrawnAxes.read(page.handle) }
    }

    /** Functions for the [axes] that were found in the selection. */
    fun add(axes: DrawnAxes, isPhone: Boolean): Boolean {
        val ps = c.selectionState.slot ?: return false
        if (!canDraw(ps)) return false
        closed(animate = false)
        c.selectionState.clear()
        show(ps, isPhone, axes, axes.originX, axes.originY, axes.range)
        return true
    }

    private fun canDraw(ps: PageSlot): Boolean {
        val page = ps.engine
        if (page?.readOnly == true) c.readOnlyPageTouched(ps)
        return page != null && !page.readOnly && !c.readOnly
    }

    private fun show(ps: PageSlot, isPhone: Boolean, axes: DrawnAxes?, originX: Float, originY: Float, range: GraphRange) {
        val tools = c.tools
        val session = GraphSession(
            NativePlotEngine, tools.pen.color, tools.pen.width, tools.penPalette, InkContrast.paperOf(ps.entity),
            decimalSign(),
            adaptInk = tools.adaptInk, drawn = axes?.functions, originX = originX, originY = originY,
            tickX = axes?.tickX ?: CENTIMETRE, tickY = axes?.tickY ?: CENTIMETRE, range = range,
            unitX = if (axes == null) TickUnit.ONE else axes.unitX, unitY = if (axes == null) TickUnit.ONE else axes.unitY,
        )
        graphs.start(session, ControllerPlotCanvas(c, ps.id, isPhone), ps.printedLines, axes, exact = !tools.adaptInk)
    }

    /** The card lies where the last of [taken] says, and nothing of these covers the graph from here on. */
    fun cardIs(taken: List<Rect>, isPhone: Boolean, animate: Boolean) {
        val session = graphs.session ?: return
        val pageId = graphs.pageId ?: return
        this.taken = taken
        val glide = glide ?: PageGlide(c, pageId).also { glide = it }
        first?.let { glide.to(it, animate) }
        first = null
        glide.makeWay(session, taken, isPhone, animate)
        c.makeRoom.reposition()
    }

    /**
     * The canvas gets another size, or the chrome takes another part of it: the page is about to be
     * placed anew. [placed] has to follow.
     */
    fun placing() {
        glide?.placing(graphs.session)
    }

    /** What was at ([fromX], [fromY]) px before [placing] is at ([x], [y]) now. As soon as the size stays as it is, the axes are looked after again. */
    fun placed(fromX: Float, fromY: Float, x: Float, y: Float) {
        val glide = glide ?: return
        glide.placed(fromX, fromY, x, y)
        settling?.cancel()
        settling = c.scope.launch {
            delay(SETTLE_MS)
            // a move that was under way ends first; behind a dark display none does
            withTimeoutOrNull(MOVE_MS) { while (c.animator.isRunning) delay(SETTLE_MS) }
            graphs.session?.let { glide.settled(it, animate = true) }
        }
    }

    /** An axis has another end, and nobody holds it any more. */
    fun axesHaveChanged(animate: Boolean) {
        glide?.follow(graphs.session ?: return, animate)
    }

    /** The card is gone. The page glides back to where it was, unless somebody has moved it. */
    fun closed(animate: Boolean) {
        taken = null
        settling?.cancel()
        settling = null
        glide?.back(animate)
        glide = null
        first = null
        c.makeRoom.reposition()
    }

    companion object {
        /** What the numbers of a new graph are written with. */
        fun decimalSign(): Char = if (DecimalFormatSymbols.getInstance().decimalSeparator == '.') '.' else ','

        private const val TABLET_FROM_DP = 600

        /** A window that is turned and a divider that is dragged have their size once it was the same for so long. */
        private const val SETTLE_MS = 96L

        /** By then the page has come to where it was going. */
        private const val MOVE_MS = 2_000L

        /** So long a graph waits for its page. */
        private const val PAGE_MS = 1_000L
        private const val FRAME_MS = 16L
    }
}

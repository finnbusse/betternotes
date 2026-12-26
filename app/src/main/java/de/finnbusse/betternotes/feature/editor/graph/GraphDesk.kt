package de.finnbusse.betternotes.feature.editor.graph

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import java.text.DecimalFormatSymbols
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Koordinatensystem" and "Funktion ergänzen" on the canvas [c]: puts together what a graph begins
 * with, the pen, the paper and a free place, gives it to [graphs], and sees to it that the graph and
 * what is written above it are seen beside the keyboard. One per canvas; main thread.
 *
 * [GraphOnCanvas] says what happens around it: [stageIs] when the keyboard has come and each time
 * another part of the canvas is free, [changed] when the graph takes another part of the page,
 * [closed] when the keyboard goes.
 */
internal class GraphDesk(private val c: CanvasEditorController, val graphs: GraphBuilder) {
    private var glide: PageGlide? = null

    /** The one that has taken the page back to where it was when the keyboard went, or does so now. */
    private var last: PageGlide? = null
    private var settling: Job? = null
    private var waiting: Job? = null

    /** What is free of the canvas as long as the keyboard is there; null without one. */
    private var stage: PlotStage? by mutableStateOf(null)
    private var window = IntSize.Zero
    private var canvas = IntSize.Zero

    /** What is seen between the pills at the top, in dp of the canvas: asked for when the page is placed. */
    var gaps: () -> List<Reach> = { emptyList() }

    /** Until then the window is taking another shape: what changes in it is there at once. */
    private var turnsUntil = 0L

    /** The lines of writing on the page of [readFor]. */
    private var rows: List<InkRow> = emptyList()
    private var readFor: GraphSession? = null

    /** What was to be seen last, with the letters its sliders belong to. */
    private var seen: PlotScene? = null
    private var boxes: Map<Char, Rect> = emptyMap()

    /** The letter whose slider has come or was moved last: it goes before the others where not all have room. */
    private var latest: Char? = null

    /** The graphs that are ink already. */
    val finished = FinishedGraphs(c, graphs, ::isPhoneWindow)

    /** What is to be seen of the new graph that has just become ink; null for one that was thrown away or was ink before. */
    private var made: PlotScene? = null

    init {
        graphs.onShow = ::showOther
        graphs.onMade = { made = look(it) }
    }

    /** Everything can be hit from a little farther away there. */
    private fun isPhoneWindow(): Boolean = c.context.resources.configuration.smallestScreenWidthDp < TABLET_FROM_DP

    /** What covers the canvas in px as long as the keyboard is there, the keyboard too; null without one. A pill keeps clear of it. */
    val taken: List<Rect>?
        get() {
            val stage = stage ?: return null
            val d = c.density
            val width = c.viewport.width.toFloat()
            val height = c.viewport.height.toFloat()
            return listOf(
                Rect(0f, 0f, width, stage.barBottom * d),
                Rect(0f, stage.bottom * d, width, height),
                Rect(stage.right * d, 0f, width, height),
            ).filter { it.width > 0f && it.height > 0f }
        }

    /** The left edge of a keyboard that stands beside the page, px; null without one. */
    val keyboardBeside: Float?
        get() = stage?.let { it.right * c.density }?.takeIf { it < c.viewport.width - c.viewport.padRight - 1f }

    /** The keyboard stands at the side, or stood there last. */
    var isBeside = false
        private set

    /**
     * Where the page lay before the keyboard came: that is the place to remember for it, not the one it has
     * beside the keyboard, nor one on the way back. Who leaves a notebook with its graph sees no more of that way.
     */
    fun viewBefore(ps: PageSlot): PageView? =
        (glide ?: last?.takeIf { c.animator.isRunning || waiting?.isActive == true })?.takeIf { it.pageId == ps.id && !it.isMoved }?.before

    /**
     * New axes on the page in the middle of the view, where they cover the least. [barBottom] is where
     * the pills at the top end, in px of the canvas. False when nothing can be drawn there, or the page
     * does not get ready. There is one graph at a time, and one that is open stays.
     */
    suspend fun start(barBottom: Float, isNarrow: Boolean): Boolean {
        if (graphs.session != null) return true
        val ps = c.slots.getOrNull(c.viewport.centerPage()) ?: return false
        // one that has just come into view is still read from the disk
        withTimeoutOrNull(PAGE_MS) { while (ps.engine == null && c.slot(ps.id) === ps) delay(FRAME_MS) }
            ?: c.message(R.string.editor_action_failed)
        if (!canDraw(ps)) return false
        val (spot, lines) = coroutineScope {
            // a page is read as a whole, so it does not matter where they come to lie
            val lines = if (ps.infinite) null else async { c.inkRows(ps, 0f, 0f) }
            val spot = PlotPlace.look(c, ps, barBottom)
            spot to (lines?.await() ?: c.inkRows(ps, spot.originX, spot.originY))
        }
        // somebody may have been faster than the worker
        if (graphs.session != null) return true
        if (c.slot(ps.id) !== ps || !canDraw(ps)) return false
        closed(animate = false)
        val session = show(ps, isNarrow, null, spot.originX, spot.originY, spot.range)
        rows = lines
        readFor = session
        return true
    }

    /** The axes in the selection, once it has settled; null when there are none, and then nothing can be added. */
    fun drawnAxes(): DrawnAxes? {
        val page = c.selectionState.slot?.engine?.takeIf { !it.readOnly } ?: return null
        return c.engineCall { DrawnAxes.read(page.handle) }
    }

    /** Functions for the [axes] that were found in the selection. */
    fun add(axes: DrawnAxes, isNarrow: Boolean): Boolean {
        val ps = c.selectionState.slot ?: return false
        if (!canDraw(ps)) return false
        closed(animate = false)
        c.selectionState.clear()
        show(ps, isNarrow, axes, axes.originX, axes.originY, axes.range)
        return true
    }

    /** What has to be kept of the graph that is open so that [FinishedGraphs.resume] can bring it back; null without one. */
    fun kept(): KeptGraph? = graphs.graph?.let(::kept)

    /** The same of [graph], one of this canvas. */
    fun kept(graph: OpenGraph) = KeptGraph(c.docId, finished.saved(graph), isChange = graph.ink != null)

    private fun canDraw(ps: PageSlot): Boolean {
        val page = ps.engine
        if (page?.readOnly == true) c.readOnlyPageTouched(ps)
        return page != null && !page.readOnly && !c.readOnly
    }

    private fun show(ps: PageSlot, isNarrow: Boolean, axes: DrawnAxes?, originX: Float, originY: Float, range: GraphRange): GraphSession {
        val tools = c.tools
        val session = GraphSession(
            NativePlotEngine, tools.pen.color, tools.pen.width, tools.penPalette, InkContrast.paperOf(ps.entity), decimalSign(),
            adaptInk = tools.adaptInk, drawn = axes?.functions, originX = originX, originY = originY,
            tickX = axes?.tickX ?: CENTIMETRE, tickY = axes?.tickY ?: CENTIMETRE, range = range,
            unitX = if (axes == null) TickUnit.ONE else axes.unitX, unitY = if (axes == null) TickUnit.ONE else axes.unitY,
        )
        graphs.start(session, ControllerPlotCanvas(c, ps.id, isNarrow), axes, exact = !tools.adaptInk)
        return session
    }

    // ------------------------------------------------------------------------------ the page

    private fun areaOf(session: GraphSession) = PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, session.range)

    /** Looks what is to be seen now, and what of it is new. */
    private fun look(session: GraphSession): PlotScene {
        val now = LinkedHashMap<Char, Rect>()
        for (slider in session.sliders) {
            val at = slider.place ?: continue
            now[slider.letter] = SliderSpots.box(slider.line, session.originX + at.x, session.originY + at.y)
        }
        if (seen != null) now.entries.lastOrNull { boxes[it.key] != it.value }?.let { latest = it.key }
        boxes = now
        val area = areaOf(session)
        return PlotScene(area, now.values.toList(), now[latest], rows.filter { it.bottom <= area.top }).also { seen = it }
    }

    /**
     * So much of the canvas is free: when the keyboard has come, and then each time that changes. The
     * page glides once, to where it is best then. In a window that has turned it is there at once; while
     * the divider of two notebooks is pulled it waits until that is let go.
     */
    fun stageIs(stage: PlotStage, window: IntSize) {
        val session = graphs.session ?: return
        val pageId = graphs.pageId ?: return
        val last = this.stage
        val canvas = IntSize(c.viewport.width, c.viewport.height)
        val hasTurned = last != null && window != this.window
        val isResized = last != null && canvas != this.canvas
        if (stage == last && !hasTurned && !isResized) return
        this.stage = stage
        isBeside = keyboardBeside != null
        this.window = window
        this.canvas = canvas
        c.makeRoom.reposition()
        val now = SystemClock.uptimeMillis()
        if (hasTurned) turnsUntil = now + TURN_MS
        when {
            last == null || glide == null -> {
                if (glide == null) glide = PageGlide(c, pageId)
                if (readFor === session) goNear(animate = true) else read(session, pageId)
            }
            now < turnsUntil -> goNear(animate = false)
            isResized || settling?.isActive == true -> {
                settling?.cancel()
                settling = c.scope.launch {
                    delay(SETTLE_MS)
                    goNear(animate = true)
                }
            }
            stage.copy(bottom = last.bottom) == last -> makeWay(session, last, seen ?: look(session), focus = null)
            else -> goNear(animate = true)
        }
    }

    /** Looks for the lines on the page [pageId] first: then none is cut. */
    private fun read(session: GraphSession, pageId: String) {
        c.scope.launch {
            val lines = c.slot(pageId)?.let { c.inkRows(it, session.originX, session.originY) } ?: return@launch
            if (graphs.session !== session) return@launch
            rows = lines
            readFor = session
            goNear(animate = true)
        }
    }

    /** Another end of an axis, a new slider, another place of one, and nobody holds it any more: all of it is to be seen. */
    fun changed() {
        val session = graphs.session ?: return
        val stage = stage ?: return
        val before = seen ?: return
        val was = boxes
        val now = look(session)
        val slider = boxes.entries.lastOrNull { was[it.key] != it.value }?.value
        // whoever moves all of it has put it there
        val isMoved = now.graph.width == before.graph.width && now.graph.height == before.graph.height && now.graph != before.graph
        if (!isMoved) makeWay(session, stage, before, focus = slider ?: endOf(session, before.graph, now.graph))
    }

    /** The end of an axis that has gone further out from [was] to [now], with a centimetre before it. */
    private fun endOf(session: GraphSession, was: PlotArea, now: PlotArea): Rect? {
        val x = session.originX
        val y = session.originY
        return when {
            now.right > was.right -> Rect(now.right - CENTIMETRE, y, now.right, y)
            now.left < was.left -> Rect(now.left, y, now.left + CENTIMETRE, y)
            now.top < was.top -> Rect(x, now.top, x, now.top + CENTIMETRE)
            now.bottom > was.bottom -> Rect(x, now.bottom - CENTIMETRE, x, now.bottom)
            else -> null
        }
    }

    private fun goNear(animate: Boolean) = whenStill {
        val session = graphs.session ?: return@whenStill
        val glide = glide ?: return@whenStill
        if (!glide.isMoved) glide.to(PlotView.near(stage ?: return@whenStill, look(session), gaps()).inPx(c.density), animate)
    }

    /**
     * Not all is seen any more that was seen with the free part [before] of the canvas, when [was] was
     * all there was: the page makes way, as little as it has to, or finds a new place when it is shown
     * too large for that. One that somebody has moved is not moved for what was out of sight there already.
     */
    private fun makeWay(session: GraphSession, before: PlotStage, was: PlotScene, focus: Rect?) = whenStill {
        val glide = glide ?: return@whenStill
        val stage = stage ?: return@whenStill
        val view = glide.view?.inPx(1f / c.density) ?: return@whenStill
        val scene = if (graphs.session === session) look(session) else return@whenStill
        if (PlotView.isSeen(stage, scene, view)) return@whenStill
        val isMoved = glide.isMoved
        if (isMoved) {
            if (!PlotView.isSeen(before, was, view)) return@whenStill
            glide.beginHere()
        }
        val gaps = gaps()
        val near = { PlotView.near(stage, scene, gaps) }
        val to = if (!isMoved && !PlotView.hasRoom(stage, scene, view.scale)) near() else {
            PlotView.makeRoom(stage, scene, view, focus)?.let { least ->
                // where he has put it a line may be cut, but the page does not cut one by itself that has room
                fun cut(at: PageView) = PlotView.cut(stage, scene, gaps, at)
                if (isMoved || cut(least) <= cut(view)) least else near().takeIf { cut(it) < cut(least) } ?: least
            }
        }
        if (to != null) glide.to(to.inPx(c.density), animate = true)
    }

    /** Does [move] as soon as no pen and no finger holds the page. */
    private fun whenStill(move: () -> Unit) {
        waiting?.cancel()
        if (!c.input.needsStillPage) return move()
        waiting = c.scope.launch {
            while (c.input.needsStillPage) delay(SETTLE_MS)
            move()
        }
    }

    /**
     * The canvas gets another size, or the chrome takes another part of it: the page is about to be
     * placed anew. [placed] has to follow.
     */
    fun placing() {
        glide?.placing()
    }

    /** What was at ([fromX], [fromY]) px before [placing] is at ([x], [y]) now. */
    fun placed(fromX: Float, fromY: Float, x: Float, y: Float) {
        glide?.placed(fromX, fromY, x, y)
    }

    /** A graph on the page [pageId] is about to be shown, perhaps while the keyboard is there for another one: it is looked after as if that had just come. */
    private fun showOther(pageId: String) {
        // one that waits to go back has not done so: the page is where it is wanted
        val glide = glide ?: waitingToGo()
        if (glide?.pageId != pageId) this.glide = null else this.glide = glide.also { if (it.isMoved) it.beginHere() }
        forget()
        SharedPages.closeRoom(c.docId)
    }

    /** The page is to go back, but waits for the keyboard or for a hand that holds it. */
    private fun waitingToGo(): PageGlide? = last?.takeIf { waiting?.isActive == true && stage == null }

    /**
     * The keyboard goes. The page glides back to where it was, unless somebody has moved it: it waits until
     * the keyboard [goes], so that the two set off in the same frame. Of a graph that has just been made all stays in view.
     */
    fun closed(animate: Boolean, goes: suspend () -> Unit = {}) {
        val glide = glide ?: waitingToGo()
        this.glide = null
        val made = made
        forget()
        last = glide
        if (glide != null) {
            if (!animate) glide.back(animate = false, made) else waiting = c.scope.launch {
                withTimeoutOrNull(GOES_MS) { goes() }
                while (c.input.needsStillPage) delay(SETTLE_MS)
                glide.back(animate = true, made)
            }
        }
        c.makeRoom.reposition()
    }

    /** What was found out for the graph that was shown last. */
    private fun forget() {
        settling?.cancel()
        settling = null
        waiting?.cancel()
        stage = null
        seen = null
        made = null
        boxes = emptyMap()
        latest = null
        rows = emptyList()
        readFor = null
    }

    companion object {
        /** What the numbers of a new graph are written with. */
        fun decimalSign(): Char = if (DecimalFormatSymbols.getInstance().decimalSeparator == '.') '.' else ','

        /** A window that is narrower, however it is held, is that of a phone. */
        private const val TABLET_FROM_DP = 600

        /** A divider that is dragged has come to rest once it was at the same place for so long. */
        private const val SETTLE_MS = 96L

        /** In so long a window that is turned or unfolded has its new shape, with all that is in it. */
        private const val TURN_MS = 250L

        /** A keyboard that is not seen to go, because its whole window does, is waited for no longer than this. */
        private const val GOES_MS = 100L

        /** So long a graph waits for its page. */
        private const val PAGE_MS = 1_000L
        private const val FRAME_MS = 16L
    }
}

/**
 * What is kept of an open graph of the notebook [docId] when that is left or the system ends the app.
 *
 * @property text what [FinishedGraphs.saved] says
 * @property isChange it is ink on its page, and that is as it was before
 */
internal class KeptGraph(val docId: String, val text: String, val isChange: Boolean) {
    fun toList(): List<String> = listOf(docId, text, isChange.toString())

    companion object {
        /** So many texts [toList] gives. */
        const val PARTS = 3

        fun of(kept: List<String>): KeptGraph? = if (kept.size < PARTS) null else KeptGraph(kept[0], kept[1], kept[2].toBoolean())
    }
}

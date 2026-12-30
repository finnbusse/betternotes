package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.RectF
import android.os.SystemClock
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import kotlin.math.floor
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Graphs that are ink on the pages of the canvas [c] become functions again: by a tap on a curve, from
 * the selection, by a tap on the value of a slider, and when the app comes back in which one was open. What the
 * ink says is read where the finger is ([NativeEngine.plotAt]); a page without a graph there answers
 * nothing, and the tap means what it means everywhere. One per canvas; main thread.
 *
 * @param isPhone the window is as narrow as that of a phone
 */
internal class FinishedGraphs(private val c: CanvasEditorController, private val graphs: GraphBuilder, private val isPhone: () -> Boolean) {

    /**
     * A finger has tapped the canvas at ([x], [y]) px, and nothing that lies on [ps] or above it has used that.
     * On a curve its handles come at once, and the graph opens when no second tap follows. Beside a graph that
     * is open and unchanged that one closes; one that is changed stays, wherever the finger taps.
     */
    fun tapped(ps: PageSlot?, x: Float, y: Float) {
        val open = SharedPages.graphIn(c)
        if (open?.graph?.isUntouched == false) return
        // inside of its axes nothing is beside it
        if (open === graphs && graphs.guest?.isOnGraph(x, y) == true) return
        val ms = c.input.classifier.doubleTapMs
        val graph = ps?.takeIf { answers() }?.let { find(it, x, y, isAlone = open == null) }
        if (graph == null) {
            if (open === graphs) graphs.closeSoon(ms)
            return
        }
        // the one graph of a page may be open in another window: what it has become there is what opens here
        val other = SharedPages.graphOn(c.docId, ps.id)?.takeIf { it !== open }
        other?.makeWay()
        c.feel(Tick.SOFT)
        for (canvas in SharedPages.inWindow(c)) if (canvas !== c) canvas.graphs.callOff()
        graphs.ask((if (other == null) graph else find(ps, x, y, isAlone = false)) ?: return, ms, open) { answers() && !c.isDrawing.value && !c.guests.isHeld && c.selectionState.slot == null }
    }

    /** A tap at ([x], [y]) px of [ps] is about a graph: about the one that is open, or about one that lies there. */
    fun isAt(ps: PageSlot, x: Float, y: Float): Boolean = SharedPages.graphIn(c) != null || answers() && find(ps, x, y, isAlone = true) != null

    /** A tap can mean a graph now. */
    private fun answers(): Boolean = !c.readOnly && c.replay == null && !c.input.isHand && !c.stylus.isNear(SystemClock.uptimeMillis()) && c.tools.active != Tool.TEXT

    /** The graph with a curve at ([x], [y]) px. [isAlone]: none is open; otherwise the sliders of all others are only ink. */
    private fun find(ps: PageSlot, x: Float, y: Float, isAlone: Boolean): OpenGraph? {
        val px = c.toPageX(ps, x)
        val py = c.toPageY(ps, y)
        val dpPerPt = c.viewport.scale / c.density
        if (!isAlone && KnobReach.find(c.knobs.spotsOf(ps), px, py, dpPerPt, KnobSpot.RADIUS * dpPerPt) != null) return null
        return read(ps, px, py, (if (isPhone()) CURVE_PHONE_DP else CURVE_DP) / dpPerPt)
    }

    private fun read(ps: PageSlot, x: Float, y: Float, reach: Float): OpenGraph? {
        val page = ps.engine?.takeIf { !it.readOnly } ?: return null
        val text = c.engineCall { NativeEngine.plotAt(page.handle, x, y, reach, FloatArray(AXES)) } ?: return null
        return graphOf(ps, text, x, y, reach)
    }

    /** The graph [text] tells of; null for one the app has never written. */
    private fun graphOf(ps: PageSlot, text: String, x: Float, y: Float, reach: Float): OpenGraph? {
        fun sessionOf(ink: GraphInk) = ink.session(NativePlotEngine, c.tools.penPalette, InkContrast.paperOf(ps.entity), c.tools.adaptInk)
        val ink = GraphInk.read(text) ?: return null
        val onPage = InkOnPage(c, ps.id, text, x, y, reach) { now -> GraphInk.read(now)?.let { PlotSheet.of(sessionOf(it), exact = it.exact) } }
        return OpenGraph(sessionOf(ink), ControllerPlotCanvas(c, ps.id, isPhone()), exact = ink.exact, ink = onPage)
    }

    /** Opens the graph at ([KnobValue.x], [KnobValue.y]) with the cursor in the line of the value of its letter. False when it cannot be opened now. */
    fun open(value: KnobValue): Boolean {
        val ps = c.slot(value.pageId)?.takeIf { answers() } ?: return false
        if (SharedPages.graphIn(c)?.graph?.isUntouched == false) return false
        SharedPages.graphOn(c.docId, ps.id)?.takeIf { it !== graphs }?.makeWay()
        if (!open(read(ps, value.x, value.y, 0f) ?: return false)) return false
        graphs.session?.openValue(value.letter)
        return true
    }

    private fun open(graph: OpenGraph): Boolean {
        freeKeyboard(graph)
        return graphs.open(graph)
    }

    /** There is one keyboard, and a page has one open graph: what is open goes for [graph]. What was changed in a finished graph is not lost for it, a new one can be brought back. */
    private fun freeKeyboard(graph: OpenGraph) {
        for (canvas in SharedPages.inWindow(c)) canvas.graphs.run {
            makeWay()
            cancel()
        }
        SharedPages.graphOn(c.docId, graph.canvas.pageId)?.makeWay()
    }

    // --------------------------------------------------------------------------- one that has gone

    /** "Rückgängig" after [graph] was thrown away: it is open as it was, with whatever else has been opened since. */
    fun bringBack(graph: OpenGraph) {
        if (c.slot(graph.canvas.pageId) == null) {
            graphs.waitForPage(graph)
            return c.message(R.string.editor_action_failed)
        }
        freeKeyboard(graph)
        graphs.bringBack(graph)
    }

    /** The notebook has other pages now. A graph that was open on one that had gone is back with it, or can be when somebody does something else by now. */
    fun pagesAreOthers() {
        val graph = graphs.takeLost { c.slot(it) != null } ?: return
        if (c.readOnly || SharedPages.graphIn(c) != null) c.emit(EditorEvent.GraphDiscarded(graph)) else bringBack(graph)
    }

    // --------------------------------------------------------------------------- from the selection

    /** The graph whose axes are selected, if all of it is still known; null when it is not, or when there are several. */
    fun selected(): OpenGraph? {
        val ps = c.selectionState.slot?.takeIf { !c.readOnly } ?: return null
        val page = ps.engine?.takeIf { !it.readOnly } ?: return null
        val text = c.engineCall { NativeEngine.plotAt(page.handle, Float.NaN, Float.NaN, 0f, FloatArray(AXES)) } ?: return null
        val sheet = graphOf(ps, text, 0f, 0f, 0f)?.let { PlotSheet.of(it.session, exact = it.exact) } ?: return null
        // the selection goes, so it needs a place where it is found without
        for (p in placesOn(sheet)) {
            if (c.engineCall { NativeEngine.plotAt(page.handle, p.x, p.y, NEAR_PT, FloatArray(AXES)) } == text) return graphOf(ps, text, p.x, p.y, NEAR_PT)
        }
        return null
    }

    /**
     * The graphs with a curve in [part] of [ps] (pt) that can be opened, from the top to the bottom: what a screen
     * reader finds there. The engine finds one at a place only, so it is asked at many: for somebody who
     * listens, and never otherwise. Any thread.
     */
    fun on(ps: PageSlot, part: RectF): List<OpenGraph> {
        val found = LinkedHashMap<String, OpenGraph>()
        val page = ps.engine?.takeIf { !it.readOnly } ?: return emptyList()
        val axes = FloatArray(AXES)
        val apart = max(LOOK_PT, max(part.width(), part.height()) / LOOKS)
        // where the part begins says nothing about which place finds a graph
        for (row in floor(part.top / apart).toInt()..floor(part.bottom / apart).toInt()) for (column in floor(part.left / apart).toInt()..floor(part.right / apart).toInt()) {
            val x = (column + 0.5f) * apart
            val y = (row + 0.5f) * apart
            val text = c.engineCall { ps.engine?.let { NativeEngine.plotAt(page.handle, x, y, apart, axes) } }
            if (text != null && text !in found) graphOf(ps, text, x, y, apart)?.let { found[text] = it }
        }
        return found.values.toList()
    }

    /** "Graph ändern": what [selected] or [on] has found opens as with a tap. */
    fun change(graph: OpenGraph): Boolean {
        c.selectionState.clear()
        return open(graph)
    }

    /** Places where a finger would find the graph [sheet]: on its curves, its crosses and its axes. */
    private fun placesOn(sheet: PlotSheet): Sequence<PagePoint> = sequence {
        val ux = sheet.unitX.value
        val uy = sheet.unitY.value
        val r = sheet.range
        fun onPage(x: Double, y: Double) = PagePoint(sheet.originX + (x / ux).toFloat() * sheet.tickX, sheet.originY - (y / uy).toFloat() * sheet.tickY)
        val view = doubleArrayOf(r.left * ux, r.right * ux, r.bottom * uy, r.top * uy, sheet.tickX / ux, sheet.tickY / uy)
        val out = DoubleArray(NEAREST)
        for (curve in sheet.curves) for (i in 1 until PLACES) {
            val x = (r.left + (r.right - r.left) * i.toDouble() / PLACES) * ux
            if (curve.own != null && CurveAsks.Native.nearest(curve.own, view, x, 0.0, Double.NaN, 0.0, out)) yield(onPage(out[0], out[1]))
        }
        for (mark in sheet.marks) {
            val x = mark.cross.x
            val term = sheet.curves.firstOrNull { it.line === mark.cross.line }?.own ?: continue
            yield(onPage(x, CurveAsks.Native.value(term, x)))
        }
        for (i in 1 until PLACES) yield(onPage((r.left + (r.right - r.left) * i.toDouble() / PLACES) * ux, 0.0))
    }

    // --------------------------------------------------------------------------- when the system ends the app

    /**
     * [graph], open here or thrown away a moment ago, as a small text for when its notebook is left or the system
     * ends the app. The page has nothing of it: it is what it was before the graph was opened.
     */
    fun saved(graph: OpenGraph): String {
        val s = graph.session
        val json = JSONObject().put(PAGE, graph.canvas.pageId).put(SESSION, s.saved()).put(EXACT, graph.exact)
            .put(PEN, s.pen).put(WIDTH, s.penWidth.toDouble()).put(TICKS, JSONArray(listOf(s.tickX.toDouble(), s.tickY.toDouble()))).put(ADAPTS, s.adaptInk)
        val ink = graph.ink as? InkOnPage
        if (ink != null) json.put(INK, ink.text).put(AT, JSONArray(listOf(ink.x.toDouble(), ink.y.toDouble(), ink.reach.toDouble())))
        graph.drawn?.let { json.put(DRAWN, JSONArray(listOf(it.left, it.top, it.right, it.bottom).map(Float::toDouble))).put(FUNCTIONS, s.drawn ?: 0) }
        return json.toString()
    }

    /** Opens the graph [text] tells of, as it was when [saved] wrote it. False when it is not there any more, or cannot be read; then nothing has changed. */
    suspend fun resume(text: String): Boolean {
        if (!c.awaitOpened() || c.readOnly) return false
        val graph = try {
            read(JSONObject(text))
        } catch (_: JSONException) {
            null
        } ?: return false
        bringBack(graph)
        return true
    }

    private fun read(json: JSONObject): OpenGraph? {
        val ps = c.slot(json.getString(PAGE)) ?: return null
        if (c.loadNow(ps)?.readOnly != false) return null
        fun numbers(name: String) = json.optJSONArray(name)?.let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
        val at = numbers(AT)
        val drawn = numbers(DRAWN)?.let { PlotArea(it[0], it[1], it[2], it[3]) }
        val graph = if (at != null) {
            graphOf(ps, json.getString(INK), at[0], at[1], at[2]) ?: return null
        } else {
            val (tickX, tickY) = numbers(TICKS)!!
            val session = GraphSession(
                NativePlotEngine, json.getInt(PEN), json.getDouble(WIDTH).toFloat(), c.tools.penPalette, InkContrast.paperOf(ps.entity), GraphDesk.decimalSign(),
                json.getBoolean(ADAPTS), drawn = if (drawn == null) null else json.getInt(FUNCTIONS), tickX = tickX, tickY = tickY,
            )
            OpenGraph(session, ControllerPlotCanvas(c, ps.id, isPhone()), drawn, json.getBoolean(EXACT))
        }
        return graph.takeIf { it.session.restore(json.getString(SESSION)) }
    }

    private companion object {
        /** So far from a curve a finger may tap it, and on a phone. */
        const val CURVE_DP = 14f
        const val CURVE_PHONE_DP = 16f

        /** So far apart are the places at which a page is asked for its graphs, or as far that there are so many side by side. */
        const val LOOK_PT = 60f
        const val LOOKS = 16

        /** What the engine has found on a curve is there again. */
        const val NEAR_PT = 0.5f

        /** So many numbers the engine says about axes, and about a place on a curve. */
        const val AXES = 11
        const val NEAREST = 3

        /** In so many parts the x axis is looked at for a place that is still there. */
        const val PLACES = 12

        const val PAGE = "page"
        const val SESSION = "session"
        const val EXACT = "exact"
        const val PEN = "pen"
        const val WIDTH = "width"
        const val TICKS = "ticks"
        const val ADAPTS = "adapts"
        const val INK = "ink"
        const val AT = "at"
        const val DRAWN = "drawn"
        const val FUNCTIONS = "functions"
    }
}

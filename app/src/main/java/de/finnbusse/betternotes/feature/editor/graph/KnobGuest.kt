package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.InkMap
import de.finnbusse.betternotes.feature.editor.canvas.PageGuest
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.canvas.inkInView
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
import de.finnbusse.betternotes.feature.editor.canvas.viewOf
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The value of a slider that is to be typed: `NativeEngine.plotAt` finds its graph at ([x], [y]) of the page (pt). */
internal class KnobValue(val pageId: String, val letter: Char, val x: Float, val y: Float)

/**
 * The knobs of the sliders that are ink on the pages of one canvas: a finger takes hold of one, pulls it,
 * and the graph follows. One per canvas; main thread.
 *
 * **Finding.** Which sliders a page has is known before a finger comes ([look]): asked of the engine off
 * the main thread after every change. A page without any costs nothing, and as long as no page has one this
 * is no guest of the canvas.
 *
 * **Taking hold.** At a touch knob and value grow; more is not known yet. The first way decides ([decide]):
 * sideways it is a pull, otherwise the page has the finger. A finger that is lifted before that has tapped.
 *
 * **Pulling.** The graph is opened on the page ([LiftedPlot]), and every frame shows the real curve with
 * the value of now, drawn by the engine beside the main thread. When pictures come later than frames only the
 * newest is drawn, and the knob waits for none.
 *
 * **Letting go.** Every end of a pull goes through [over]: the page is as before, or changed in one step of
 * undo. What else happens to the page calls [drop] first, so it never meets a graph that is half open.
 *
 * @param background where the engine works; one [Runnable] at a time
 */
internal class KnobGuest(
    private val c: CanvasEditorController,
    background: Executor = Dispatchers.Default.limitedParallelism(1).asExecutor(),
    private val main: Executor = Handler(Looper.getMainLooper()).let { handler -> Executor { handler.post(it) } },
    private val engine: PlotOutlines = PlotOutlines.Native,
) : PageGuest {
    /** The sliders of a page in the state [revision]. */
    private class Known(val revision: Long, val spots: List<KnobSpot>)

    /** What the engine says about the graph of a slider. */
    class Read(val text: PlotText, val drawer: PullDrawer, val first: PullPicture)

    /** A finger on a slider, from its touch to its end. */
    private class Hold(val ps: PageSlot, val page: EnginePage, val touch: KnobTouch, val x: Float, val y: Float, val ms: Long) {
        var read: Read? = null
        var pull: Pull? = null
    }

    /** A knob that is being pulled. */
    private inner class Pull(val hold: Hold, val read: Read, val startX: Float, ms: Long) {
        val tickPx = read.text.slider.tickPt * c.viewport.scale
        val knob = KnobPull(read.text.value, read.text.slider.line, read.text.isWhole, tickPx / c.density, ms, ::hasRoom)

        /** Null before the engine has opened the graph. */
        var plot: LiftedPlot? = null

        /** What else lies around the slider; null before somebody has looked. */
        var around: SliderPage? = null
        val state: KnobRest get() = KnobRest(knob.value, knob.line, knob.zero)

        /** Something goes on while the finger rests. */
        fun needsTime(now: Long) = !isSettled || knob.isMovingOn || now - movedMs <= KnobPull.REST_MS

        var lastX = startX
        var movedMs = ms

        /** What was drawn last, or is being drawn; since when it is the same; and whether the axes know of it. */
        var drawn = read.text.start
        var drawnMs = ms
        var isSettled = true

        /** Whether the line may reach from tick [from] to tick [to] of the slider as it was. */
        private fun hasRoom(from: Int, to: Int): Boolean {
            val page = around ?: return false
            val s = read.text.slider
            val (sx, sy) = s.stretchX.toFloat() to s.stretchY.toFloat()
            val a = read.text.area
            // a slider that was stretched is looked at as if everything else had been shrunk
            return SliderSpots.hasRoom(
                s.line, s.line.copy(from = from, to = to), s.x.toFloat() / sx, s.y.toFloat() / sy, PlotArea(a.left / sx, a.top / sy, a.right / sx, a.bottom / sy),
                read.text.others.map { o -> SliderSpots.box(o.line, o.x.toFloat() / sx, o.y.toFloat() / sy) }, page,
            )
        }
    }

    override val z get() = Z

    /** "This value is to be typed": the value of a slider was tapped. Null as long as nobody can take it. */
    var onType: ((KnobValue) -> Unit)? by mutableStateOf(null)

    /** Asked at a touch: something else is held, a key for instance, and no knob answers. */
    var isBlocked: () -> Boolean = { false }

    private val errands = Errands(background, main)
    private val drawings = Drawings(background)
    private val known = HashMap<PageSlot, Known>()
    private val looking = HashSet<PageSlot>()

    /** Pages that are to be looked at when the finger is gone. */
    private val later = HashSet<PageSlot>()
    private var hold: Hold? = null
    private var look: KnobLook? = null
    private var lookOn: PageSlot? = null

    /** The graph that is pulled, and those that go back into their tiles. */
    private val plots = ArrayList<LiftedPlot>()
    private var isGuest = false
    private var shrinking: Job? = null
    private var typing: Job? = null

    /** When a value was tapped last. */
    private var tappedMs = Long.MIN_VALUE / 2

    /** A finger has a knob or a value: no key of a keyboard answers. */
    var isHeld: Boolean by mutableStateOf(false)
        private set

    /** A knob is being pulled, and the page is not what it shows. */
    val isPulled: Boolean get() = hold?.pull != null

    /** The sliders for screen readers. */
    val nodes = KnobNodes(c, this)

    // --------------------------------------------------------------------------- which sliders there are

    /** The ink of [ps] may be another one: looks for its sliders as soon as nobody writes or holds one of them. */
    fun look(ps: PageSlot) {
        if (hold != null) {
            later += ps
            return
        }
        if (!looking.add(ps)) return
        c.scope.launch {
            try {
                delay(QUIET_MS)
                c.isDrawing.first { !it }
                if (hold != null) {
                    later += ps
                    return@launch
                }
                val page = ps.engine ?: return@launch
                val now = known[ps]
                if (now == null || now.revision != revisionOf(page)) {
                    val found = c.app.pageStore.withPage(c.docId, ps.id, allowReadOnly = true) { withContext(Dispatchers.Default) { read(it) } }
                    if (found == null || ps.engine !== page) return@launch
                    known[ps] = found
                }
                come()
                nodes.look()
            } finally {
                looking -= ps
            }
        }
    }

    private fun read(page: EnginePage): Known? = c.engineCall { Known(NativeEngine.pageRevision(page.handle), KnobSpot.read(NativeEngine.plotKnobs(page.handle))) }

    private fun revisionOf(page: EnginePage) = c.engineCall { NativeEngine.pageRevision(page.handle) }

    /** The sliders of [ps] as it is now. What is known is mostly newer than the last finger; if not, the engine says it at once. */
    fun spotsOf(ps: PageSlot): List<KnobSpot> {
        val page = ps.engine ?: return emptyList()
        val there = known[ps]
        if (there != null && there.revision == revisionOf(page)) return there.spots
        return read(page)?.also { known[ps] = it }?.spots ?: emptyList()
    }

    /** It is a guest of the canvas while there is something to touch or to be seen. */
    private fun come() {
        val wanted = hold != null || look != null || plots.isNotEmpty() || known.values.any { it.spots.isNotEmpty() }
        if (wanted == isGuest) return
        isGuest = wanted
        if (wanted) c.guests.add(this) else c.guests.remove(this)
    }

    // --------------------------------------------------------------------------- touching

    override fun claim(x: Float, y: Float, kind: PointerKind): Boolean {
        typing?.cancel()
        typing = null
        if (kind != PointerKind.FINGER && kind != PointerKind.MOUSE || hold != null || isElsewhere(kind)) return false
        val vp = c.viewport
        val ps = c.slotAt(vp.docX(x), vp.docY(y)) ?: return false
        // a page has one open graph at most, in whichever window
        if (SharedPages.graphOn(c.docId, ps.id) != null) return false
        val page = ps.engine?.takeIf { !it.readOnly } ?: return false
        val sideways = movesSideways(ps)
        val draws = if (kind == PointerKind.MOUSE) c.tools.active != Tool.PAN else c.input.classifier.fingerDraws
        val reach = when {
            draws -> KnobReach.DRAWING_DP
            sideways -> KnobReach.SIDEWAYS_DP
            isPhone -> KnobReach.PHONE_DP
            else -> KnobReach.TABLET_DP
        }
        val touch = KnobReach.find(spotsOf(ps), c.toPageX(ps, x), c.toPageY(ps, y), vp.scale / c.density, reach, fromInk = sideways && !draws) ?: return false
        val now = SystemClock.uptimeMillis()
        // the second tap on a value is that of a double tap
        if (touch.onValue && now - tappedMs < c.input.classifier.doubleTapMs) return false
        val h = Hold(ps, page, touch, x, y, now)
        hold = h
        isHeld = true
        come()
        take(h)
        c.requestFrame()
        return true
    }

    /** Something else has the finger, or it is no finger. */
    private fun isElsewhere(kind: PointerKind): Boolean {
        if (c.textEditor.isEditing || c.replay != null || SharedPages.graphIn(c) != null || c.makeRoom.isBusy || isBlocked()) return true
        // its handles come first, and a tap beside it lets it go
        if (c.selectionState.slot != null) return true
        if (kind == PointerKind.FINGER && c.input.classifier.fingerDraws && c.tools.active == Tool.ERASER) return true
        return c.stylus.isNear(SystemClock.uptimeMillis()) || c.input.isHand
    }

    /** A stroke to the side takes the page along: to the next one, or over one that is wider than the window. */
    private fun movesSideways(ps: PageSlot): Boolean {
        val vp = c.viewport
        return vp.layout.infinite || vp.layout.mode == ScrollMode.HORIZONTAL || ps.entity.width * vp.scale > vp.width - vp.padLeft - vp.padRight + 1f
    }

    private val isPhone: Boolean get() = c.context.resources.configuration.smallestScreenWidthDp < TABLET_FROM_DP

    /** Asks what the slider belongs to, and lets it grow as soon as that is known: within the first frame. */
    private fun take(h: Hold) {
        shrinking?.cancel()
        val spot = h.touch.spot
        val before = look?.takeIf { lookOn === h.ps && it.slider.letter == spot.letter && abs(it.knobPt - spot.x) < 1f && abs(it.slider.y - spot.y) < 1f }
        before?.isLarge = true
        errands.run({ readPlot(h.page, spot) }) { read ->
            h.read = read
            if (read == null || hold !== h) return@run
            val s = read.text.slider
            val next = KnobLook(s, spot.box?.let { RectF(it.left, it.top, it.right, it.bottom) }, spot.isPullable, read.text.isExact, c.density, before) { c.motionAllowed() }
            next.show(read.first.name, read.first.sliders)
            next.put(read.text.value.parts.toFloat() / s.line.tick.parts)
            next.isLarge = true
            look = next
            lookOn = h.ps
            c.requestFrame()
            c.host?.invalidateOverlay()
        }
    }

    /** Any thread. */
    fun readPlot(page: EnginePage, spot: KnobSpot): Read? {
        val axes = FloatArray(AXES)
        val text = NativeEngine.plotAt(page.handle, spot.askX, spot.askY, 0f, axes) ?: return null
        val plot = PlotText.read(text, spot.letter, NativeEngine::plotLetters, PullPlaces.read(text, spot.letter)) ?: return null
        val drawer = PullDrawer(plot, engine)
        return Read(plot, drawer, drawer.draw(plot.start, withStill = false))
    }

    override val isUndecided: Boolean get() = hold?.pull == null

    override fun decide(x: Float, y: Float): Boolean {
        val h = hold ?: return false
        val now = SystemClock.uptimeMillis()
        if (!h.touch.onKnob || !KnobReach.pulls(x - h.x, y - h.y) || c.input.isHand || c.stylus.isNear(now)) return false
        if (movesSideways(h.ps) && now - h.ms < KnobReach.REST_MS) return false
        // by now it is known, or only just not
        errands.settle()
        val read = h.read ?: return false
        begin(h, read, x, now)
        return true
    }

    // --------------------------------------------------------------------------- pulling

    /** The finger has gone sideways: from here on it pulls. */
    private fun begin(h: Hold, read: Read, x: Float, now: Long) {
        SharedPages.dropPulls(c.docId, but = c)
        val p = Pull(h, read, x, now)
        h.pull = p
        val spot = h.touch.spot
        val handle = h.page.handle
        errands.run({
            val d = FloatArray(4)
            if (!NativeEngine.plotLift(handle, spot.askX, spot.askY, 0f, d)) return@run null
            val still = PullDrawer(read.text, engine).draw(read.text.start, withStill = true)
            Opened(if (d[0].isNaN()) null else RectF(d[0], d[1], d[2], d[3]), NativeEngine.pageBoxesRevision(handle), still)
        }) { opened -> if (opened == null) refused(h) else opened(p, opened) }
    }

    private class Opened(val area: RectF?, val since: Long, val picture: PullPicture)

    /** The page does not give the graph away (any more). */
    private fun refused(h: Hold) {
        h.pull = null
        if (hold === h) letFingerGo()
    }

    private fun opened(p: Pull, opened: Opened) {
        val ps = p.hold.ps
        val area = opened.area ?: p.read.text.area.let { RectF(it.left, it.top, it.right, it.bottom) }
        val plot = LiftedPlot(c, ps, p.hold.page, area, opened.since, p.read.text.isExact, opened.picture, hasName = p.hold.touch.spot.box != null)
        p.plot = plot
        plots += plot
        c.skipLifted(ps, true)
        redraw(ps, area)
        if (hold === p.hold) lookAround(p)
    }

    /** Finds out what lies where the line could grow. */
    private fun lookAround(p: Pull) {
        val ps = p.hold.ps
        val s = p.read.text.slider
        val view = c.viewOf(ps)
        val most = SliderLine(-SliderLine.MOST_TICKS, SliderLine.MOST_TICKS)
        val left = s.tickX((s.line.to + most.from).toFloat()) - MARGIN_PT
        val right = s.tickX((s.line.from + most.to).toFloat()) + MARGIN_PT
        val high = MARGIN_PT * s.stretchY.toFloat()
        val y = s.y.toFloat()
        val area = Rect(view.left + left * view.scale, view.top + (y - high) * view.scale, view.left + right * view.scale, view.top + (y + high) * view.scale)
        c.scope.launch {
            val map = c.inkInView(ps, KnobGuest::class.java, view, area, flags = NativeEngine.RENDER_SKIP_LIFTED)
            if (hold !== p.hold) return@launch
            val (sx, sy) = s.stretchX.toFloat() to s.stretchY.toFloat()
            p.around = SliderPage(ps.clipW / sx, ps.clipH / sy, ps.printedLines) { r ->
                map.under(Rect(view.left + r.left * sx * view.scale, view.top + r.top * sy * view.scale, view.left + r.right * sx * view.scale, view.top + r.bottom * sy * view.scale))
            }
        }
    }

    override fun move(x: Float, y: Float) {
        val p = hold?.pull ?: return
        val now = SystemClock.uptimeMillis()
        if (c.stylus.isNear(now)) return letFingerGo()
        val way = (x - p.lastX) / p.tickPx
        p.lastX = x
        p.movedMs = now
        pulled(p, p.knob.move((x - p.startX) / c.density, now), way)
    }

    /** The knob has gone on, by the hand ([byHand] ticks) or by time alone. */
    private fun pulled(p: Pull, event: KnobEvent, byHand: Float) {
        when (event) {
            KnobEvent.SNAP -> c.feel(Tick.SNAP)
            KnobEvent.REJECT -> c.feel(Tick.REJECT)
            KnobEvent.STEP, KnobEvent.NOTHING -> Unit
        }
        val k = p.knob
        look?.moveTo(k.zero + k.position, byHand)
        val now = SystemClock.uptimeMillis()
        val state = p.state
        if (state != p.drawn) {
            p.drawn = state
            p.drawnMs = now
            p.isSettled = false
            draw(p, state, withStill = false)
        } else if (!p.isSettled && now - p.drawnMs >= KnobPull.REST_MS) {
            p.isSettled = true
            draw(p, state, withStill = true)
        }
        if (byHand != 0f || event != KnobEvent.NOTHING) {
            c.requestFrame()
            c.host?.invalidateOverlay()
        }
    }

    private fun draw(p: Pull, state: KnobRest, withStill: Boolean) = drawings.draw(p.read.drawer, state, withStill) { picture ->
        val plot = p.plot
        if (plot != null && plot in plots) plot.show(picture, glide = c.motionAllowed())
        // the value of a knob that is gone is not wanted any more
        if (p.isShown) look?.show(picture.name, picture.sliders)
        c.requestFrame()
        c.host?.invalidateOverlay()
    }

    private val Pull.isShown: Boolean get() = lookOn === hold.ps && look?.slider == read.text.slider

    // --------------------------------------------------------------------------- the end of it

    override val letsPinch: Boolean get() = true

    override fun end(x: Float, y: Float, vx: Float, vy: Float, tap: Boolean, cancelled: Boolean) = over(isLetGo = !cancelled)

    /** The one end of every touch: it was let go, or taken away and has done nothing. */
    private fun over(isLetGo: Boolean) {
        val h = hold ?: return
        val p = h.pull
        // a tap can be shorter than the answer of the engine, and shows the value all the same
        if (isLetGo && p == null) errands.settle()
        hold = null
        isHeld = false
        if (p != null) {
            val rest = if (isLetGo) p.knob.release(SystemClock.uptimeMillis()).takeIf { it.value != p.read.text.value } else null
            stand(p, rest ?: p.read.text.start)
            if (rest == null) takeBack(p) else become(p, rest)
        } else if (isLetGo && h.touch.onValue) {
            type(h)
        }
        if (isLetGo) shrinkLater() else look?.isLarge = false
        c.requestFrame()
        c.host?.invalidateOverlay()
        come()
        val due = later.toList()
        later.clear()
        due.forEach(::look)
    }

    /** The knob goes to where it stands from now on, and everything is drawn for that. */
    private fun stand(p: Pull, rest: KnobRest) {
        look?.takeIf { p.isShown }?.moveTo(rest.zero + rest.value.parts.toFloat() / rest.line.tick.parts, 0f)
        if (rest != p.drawn || !p.isSettled) draw(p, rest, withStill = true)
    }

    /** The graph is closed as it was. */
    private fun takeBack(p: Pull) {
        val handle = p.hold.page.handle
        errands.run({
            val d = FloatArray(4)
            NativeEngine.plotDrop(handle, d)
            NativeEngine.pageBoxesRevision(handle)
        }) { until -> closed(p, until, changed = 0L, null) }
    }

    /** The graph becomes ink with its new value: one step of undo, or none when its ink is gone. */
    private fun become(p: Pull, rest: KnobRest) {
        val page = p.hold.page
        // before it is a step of the page, which is at once: the canvas hears of it later
        SharedPages.partErase(c.docId, p.hold.ps.id)
        look?.takeIf { p.isShown }?.becomesInk()
        errands.run({ replace(page, p.read.text.whole(rest)) }) { r ->
            closed(p, r?.until, r?.revision ?: 0L, r?.area)
            if (r != null && r.count > 0) c.applied(p.hold.ps, r.dirty, 1, layer = NativeEngine.LAYER_INK)
        }
    }

    private class Replaced(val count: Int, val dirty: FloatArray, val until: Long, val revision: Long) {
        val area: RectF? get() = if (dirty[0].isNaN()) null else RectF(dirty[0], dirty[1], dirty[2], dirty[3])
    }

    /** Any thread. Whatever comes of it, no graph is open on [page] afterwards. */
    private fun replace(page: EnginePage, text: String): Replaced {
        val d = FloatArray(4)
        val count = try {
            NativeEngine.plotReplace(page.handle, text, System.currentTimeMillis(), d)
        } catch (e: RuntimeException) {
            android.util.Log.w("KnobGuest", "the graph stays as it was", e)
            NativeEngine.plotDrop(page.handle, d)
            0
        }
        return Replaced(count, d, NativeEngine.pageBoxesRevision(page.handle), if (count > 0) NativeEngine.pageRevision(page.handle) else 0L)
    }

    private fun closed(p: Pull, until: Long?, changed: Long, area: RectF?) {
        val plot = p.plot ?: return
        c.skipLifted(p.hold.ps, plots.any { it !== plot && it.ps === p.hold.ps && it.isLifted })
        plot.close(until ?: 0L, changed, area)
        redraw(p.hold.ps, plot.area)
    }

    private fun redraw(ps: PageSlot, area: RectF) {
        c.tiles.invalidateLayer(ps.slot, NativeEngine.LAYER_INK, area.left - 1f, area.top - 1f, area.right + 1f, area.bottom + 1f)
        c.invalidate()
    }

    private fun type(h: Hold) {
        tappedMs = SystemClock.uptimeMillis()
        val then = onType ?: return
        val spot = h.touch.spot
        typing = c.scope.launch {
            // a second tap makes a double tap of it, which zooms
            delay(c.input.classifier.doubleTapMs)
            typing = null
            if (h.ps.engine === h.page && !c.readOnly) then(KnobValue(h.ps.id, spot.letter, spot.askX, spot.askY))
        }
    }

    /** Knob and value stay large for a moment: the finger was in the way. */
    private fun shrinkLater() {
        shrinking?.cancel()
        shrinking = c.scope.launch {
            delay(LARGE_MS)
            look?.fade()
            c.requestFrame()
        }
    }

    /** Whoever holds a knob does nothing more until the finger is lifted. */
    private fun letFingerGo() {
        if (hold == null) return
        c.input.classifier.dropFingers()
        // a mouse is not told by that
        over(isLetGo = false)
    }

    /**
     * Something else happens to the pages, or nobody sees them any more: a pull goes back to where it
     * began, a value that was let go is ink, and nothing of this is on its way when it returns.
     */
    fun drop() {
        if (!isGuest && errands.isDone) return
        letFingerGo()
        errands.settle()
        typing?.cancel()
        typing = null
        forgetLook()
        come()
    }

    /** What is on its way to a page is there when it returns. A finger that has a knob keeps it. */
    fun finish() = errands.settle()

    private fun forgetLook() {
        shrinking?.cancel()
        if (look == null) return
        look = null
        lookOn = null
        c.host?.invalidateOverlay()
    }

    /** Its page is needed: a finger is on it, or something of it is on its way. */
    fun holds(ps: PageSlot): Boolean = hold?.ps === ps || !errands.isDone || plots.any { it.ps === ps }

    /** [ps] is about to be closed. */
    fun onClosing(ps: PageSlot) {
        if (holds(ps)) drop()
        known -= ps
        plots.removeAll { it.ps === ps }
        nodes.look()
        come()
    }

    // --------------------------------------------------------------------------- the frames of the canvas

    override fun step(dt: Float): Boolean {
        var waits = false
        hold?.pull?.let { p ->
            val now = SystemClock.uptimeMillis()
            pulled(p, p.knob.wait(now), 0f)
            waits = p.needsTime(now)
        }
        var moves = false
        look?.let { l ->
            moves = l.step(dt, c.viewport.scale)
            if (l.isGone) {
                forgetLook()
                come()
            }
        }
        for (i in plots.indices) if (plots[i].step(dt)) moves = true
        if (moves) c.host?.invalidateOverlay()
        return moves || waits
    }

    /** The pen writes, or is about to: what the hand beside it has begun is taken back. */
    fun onPenNear() = letFingerGo()

    /** Asks for its picture itself: a finger that rests on a knob changes nothing. */
    override val movesWithInk: Boolean get() = true

    /** The graphs that are not in the tiles, in all modes: they are ink. */
    fun drawInk(canvas: Canvas) {
        for (i in plots.indices) plots[i].let { it.draw(canvas, look.takeIf { _ -> lookOn === it.ps }) }
    }

    override fun draw(canvas: Canvas) {
        val l = look
        val ps = lookOn
        if (l == null || ps == null || ps.engine == null) return
        val lifted = plots.lastOrNull { it.ps === ps }
        l.draw(canvas, ps.ground, c.viewport.scale, c.toScreenX(ps, 0f), c.toScreenY(ps, 0f), overInk = lifted == null || lifted.isOverInk)
    }

    /** A tile shows something new: the ink of a graph perhaps, or that it is without it. */
    fun onTileReady() {
        if (plots.isNotEmpty()) c.host?.invalidateOverlay()
    }

    /** After the pages were drawn: lets go of graphs that all their tiles have again. */
    fun checkLeaving() {
        if (plots.isEmpty()) return
        if (plots.removeAll { it.isBack() }) {
            c.host?.invalidateOverlay()
            come()
        }
    }

    /** No picture is being made, and nothing is on its way to a page. */
    val isIdle: Boolean get() = errands.isDone && drawings.isIdle

    /** The overlay shows graphs that are not in the tiles (yet). */
    val showsInk: Boolean get() = plots.isNotEmpty()

    /** Whoever writes sees his page as it is. */
    override fun onStrokeStarting(ps: PageSlot?): Boolean {
        forgetLook()
        return false
    }

    override fun onViewSettled() = nodes.look()

    // --------------------------------------------------------------------------- without a finger

    /**
     * The slider that [spot] was goes on by [steps] of its steps: one step of undo, at once. False when it is not
     * there any more, or another graph is open, of which a page has one at most.
     */
    fun count(ps: PageSlot, spot: KnobSpot, steps: Int): Boolean {
        val page = ps.engine?.takeIf { !it.readOnly } ?: return false
        if (SharedPages.graphIn(c) != null || SharedPages.graphOn(c.docId, ps.id) != null || c.replay != null) return false
        SharedPages.dropPulls(c.docId)
        // it may have gone on since somebody looked
        val now = spotsOf(ps).filter { it.letter == spot.letter && it.isPullable && abs(it.y - spot.y) < 1f }.minByOrNull { abs(it.x - spot.x) } ?: return false
        errands.run({
            val text = readPlot(page, now)?.text ?: return@run null
            val line = text.slider.line
            val value = line.counted(text.value, steps, text.isWhole)
            if (value == text.value || !NativeEngine.plotLift(page.handle, now.askX, now.askY, 0f, FloatArray(4))) return@run null
            replace(page, text.whole(KnobRest(value, line, 0)))
        }) { r -> if (r != null && r.count > 0) c.applied(ps, r.dirty, 1, layer = NativeEngine.LAYER_INK) }
        errands.settle()
        return true
    }

    /** The value of the slider [spot] is to be typed. */
    fun type(ps: PageSlot, spot: KnobSpot) {
        onType?.invoke(KnobValue(ps.id, spot.letter, spot.askX, spot.askY))
    }

    /** Pictures of the graph that is pulled, one after the other: when they are wanted faster than they can be drawn, only the newest is. */
    private inner class Drawings(private val background: Executor) {
        private inner class Wanted(val drawer: PullDrawer, val rest: KnobRest, val withStill: Boolean, val show: (PullPicture) -> Unit)

        private val lock = Any()
        private var wanted: Wanted? = null
        private var isWorking = false

        val isIdle: Boolean get() = synchronized(lock) { !isWorking }

        fun draw(drawer: PullDrawer, rest: KnobRest, withStill: Boolean, show: (PullPicture) -> Unit) {
            synchronized(lock) {
                wanted = Wanted(drawer, rest, withStill, show)
                if (isWorking) return
                isWorking = true
            }
            background.execute(::work)
        }

        private fun work() {
            while (true) {
                val w = synchronized(lock) { wanted.also { wanted = null; if (it == null) isWorking = false } } ?: return
                val picture = try {
                    w.drawer.draw(w.rest, w.withStill)
                } catch (e: RuntimeException) {
                    android.util.Log.w("KnobGuest", "the engine does not draw this graph", e)
                    null
                } ?: continue
                main.execute { w.show(picture) }
            }
        }
    }

    companion object {
        /** Below the set square and everything that is being made: what lies on a slider has the finger. */
        const val Z = 5

        /** Knob and value stay large for so long after a finger. */
        const val LARGE_MS = 900L

        /** While somebody writes the sliders of the page are looked for again only after this. */
        private const val QUIET_MS = 80L

        /** `NativeEngine.plotAt` says so much about the axes. */
        private const val AXES = 11

        /** Around the line of a slider as far as anything may lie in its way, in pt. */
        private const val MARGIN_PT = 24f

        /** Windows whose smaller side is shorter than this are those of phones. */
        private const val TABLET_FROM_DP = 600
    }
}

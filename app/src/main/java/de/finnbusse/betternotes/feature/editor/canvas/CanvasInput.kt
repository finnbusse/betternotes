package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.animation.AnimationUtils
import androidx.compose.ui.geometry.Offset
import androidx.input.motionprediction.MotionEventPredictor
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.LaserMode
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.ShapeKind
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkTone
import de.finnbusse.betternotes.feature.editor.render.TextLinks
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.launch

/**
 * Turns classified gestures into tool actions: wet ink strokes (pens, highlighter, shapes with
 * hold-to-shape), erasing, lasso selection, laser pointer, text taps, selection drags,
 * viewport pan/zoom, taps on links/elements and multi-finger undo/redo. Also draws the
 * interactive overlay (wet ink, lasso, cursors, laser, flashes).
 */
internal class CanvasInput(private val c: CanvasEditorController) : GestureListener {
    val classifier = GestureClassifier(this, c.stylus)

    /** The event being dispatched (set by the host around classifier calls). */
    var event: MotionEvent? = null
    var predictor: MotionEventPredictor? = null

    /** The velocity of a pointer (by id), provided by the host. */
    var velocityProvider: ((pointerId: Int) -> FloatArray)? = null

    /** [Op.CATCH]: the pen has selected what it had encircled and holds it, without having been lifted. */
    private enum class Op { NONE, STROKE, ERASE, LASSO, LASER, TEXT, TAP, PENDING, CATCH }

    /** The live gesture while [op] is [Op.PENDING]. */
    private var pending: PendingGesture? = null

    /** Finished gestures whose page is still loading, in input order. */
    private val waiting = ArrayList<PendingGesture>()

    private var op = Op.NONE
    private var opSlot: PageSlot? = null
    private var opTool = Tool.PEN
    private var downTime = 0L
    private var stylusButton = false

    // stroke
    private var stroke = 0L
    private var wet: WetStroke? = null

    /** The engine has samples whose ink [wet] does not show yet. */
    private var wetBehind = false

    /** The pointer whose way may be predicted; none (-1) until the pen has moved. */
    private var aheadPointer = -1

    /** [wet] ends in a tip the pen has not drawn. */
    private var wetAhead = false

    /** [wet] is on its way from the line as it was drawn to the shape it has become, for frames at [glideNow] since [glideStart] (uptime ms). */
    private var glides = false
    private var glideStart = 0L
    private var glideNow = 0L

    /** The moment [wet] shows of it, and where the pen rests (px). */
    private var glideShown = 0L
    private var glideX = 0f
    private var glideY = 0f

    private val committed = ArrayList<WetStroke>()

    /** A line that has selected something: its handle in the engine, what it looks like, and the steps an open graph had gone by then. */
    private class Loop(val stroke: Long, val ink: WetStroke, val graphSteps: Int)

    /**
     * That line is neither ink nor a step, but the last thing the pen did. Until something else is done to
     * the pages, undo makes ink of it ([returnLoop]).
     */
    private var loop: Loop? = null
    val holdsLoop: Boolean get() = loop.let { it != null && it.graphSteps == c.graphSteps }
    private var shapeFixed = 0
    private var shapeSet = false
    private var autoShape = false
    private var holdEnabled = false
    private val hold = HoldDetector()

    /** The stroke is held as a figure: it follows the pen and says its measures. */
    private var isFigure = false
    private val figure = FigureRead()

    /** The first rest may take hold of a figure that is there already: [offered] is the one the pen rests on, else 0. */
    private var pressEnabled = false
    private var offered = 0L
    private val sign = FigureSign(c)

    /** The pen has taken hold of what is selected by resting on it, and leaves nothing selected. */
    private var tookFigure = false
    private val rest = HandRest(c) { followAtRest() }

    /** When the hand came down that writes or holds something, uptime ms. */
    private var handSince = 0L

    /** It is a pen, and no finger. */
    var isPenDown = false
        private set

    /** To which side the pen leans, and with it the hand: 1 to the right, -1 to the left, 0 as long as it has not said. */
    var penLeans = 0
        private set

    /** When a pen that rests since its last event has been held (uptime ms), and whether a timer waits for that. */
    private var holdDue = 0L
    private var holdWatched = false

    // the latest sample
    private var lastPx = 0f
    private var lastPy = 0f
    private var lastPressure = 0.5f
    private var lastTilt = 0f
    private var lastDt = 0f
    private var startX = 0f
    private var startY = 0f

    // erase
    private var erase = 0L
    private val eraseDirty = floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN)

    /** Where the eraser was last (pt). */
    private val erasedAt = FloatArray(2)

    private val lasso = LassoLine(c)

    // gestures
    var isGesturing = false
        private set
    var isPinching = false
        private set
    private var rawScale = 1f
    private var claimMoved = false
    private var claimSlop = 0f
    private var claimX = 0f
    private var claimY = 0f
    private var stylusDetectedSent = false

    // hover cursor
    private var hoverX = 0f
    private var hoverY = 0f
    private var hoverVisible = false
    private var hoverTool = Tool.PEN

    private var pts = FloatArray(5 * 64)
    private var pred = FloatArray(5 * 16)
    private val xy = FloatArray(2 * ERASE_SAMPLES)
    private val d = FloatArray(4)
    private val range = IntArray(4)
    private val visible = FloatArray(4)

    private val wetInk = WetInkPainter(c)
    private val tone = InkTone()
    private val cursor = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val laserGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val laserCore = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val inkPx = RectF()
    private val marked = ArrayList<PageSlot>(2)
    private val markedArea = RectF()

    private val holdCheck = Runnable { checkHold() }

    /** The stroke in progress began by closing something: if it ends as a tap, it leaves no ink. */
    private var closing = false

    /** What it closed was a selection and nothing else: a tap of a finger may go on to the next figure. */
    private var onlyDeselects = false

    /** The page a tapped link leads to. The way there begins when the pen is off the page, which stands still until then. */
    private var linked: PageSlot? = null

    val isBusy: Boolean get() = op != Op.NONE

    /** How long the hand has been down where it is now, ms: small enough for a Float. */
    fun handTime(): Float = ((event?.eventTime ?: SystemClock.uptimeMillis()) - handSince).toFloat()

    /** Something on the page is being written, pointed at or dragged: the page stands still under it. */
    val needsStillPage: Boolean get() = isBusy || classifier.isClaimed

    /** What touches the canvas just now is rather a hand than a fingertip: too broad, or not alone. */
    val isHand: Boolean get() {
        if (classifier.contacts > 1) return true
        val e = event ?: return false
        val most = HAND_MM * DP_PER_MM * c.density
        for (i in 0 until e.pointerCount) if (e.getTouchMajor(i) > most) return true
        return false
    }

    /** "Pull for a new page" at the end of the document. */
    internal val pull = PagePull(c)

    // ------------------------------------------------------------------ settings

    fun onToolsChanged() {
        val s = c.settings
        classifier.fingerDraws = s.fingersDraw
        classifier.stylusPans = c.tools.active == Tool.PAN
        classifier.longPressWhileDrawing = c.tools.active != Tool.ERASER && c.tools.active != Tool.LASER
        classifier.palmRejection = s.palmRejection
        c.host?.invalidateOverlay()
    }

    /**
     * The press at [timeMs] closed a menu above the canvas. A tap that closes something (a menu, a
     * selection, a text being edited) does nothing else; a stroke begun with it still counts.
     */
    fun onPressTaken(timeMs: Long) {
        classifier.takenPress = timeMs
    }

    fun setStylusButton(pressed: Boolean) {
        stylusButton = pressed
    }

    /** Before the gesture is acted on, so the split view can make this pane the active one first (no allocation). */
    override fun onCommit() {
        c.onEngaged?.invoke()
    }

    // ------------------------------------------------------------------ claims (selection handles)

    /** A guest of the page is held, and not the selection. */
    override var keepsClaim = false
        private set

    /** Who rests on a corner or a handle is about to pull at it. Only within what is selected that asks for the menu. */
    override val holdsLong: Boolean get() = keepsClaim || c.selectionState.handle != SelectionGeometry.BODY

    /** It is held only perhaps: the first way of the pointer decides. */
    override val claimTapCounts: Boolean get() = keepsClaim && c.guests.tapCounts
    override val claimsPerhaps: Boolean get() = keepsClaim && c.guests.isUndecided

    /** What a pointer did while it perhaps held something, if it draws otherwise. */
    private val kept = KeptEvents()

    override fun onClaimKeep() {
        event?.let(kept::add)
    }

    override fun onClaimAsk(x: Float, y: Float): Boolean = c.guests.decide(x, y).also { if (it) kept.clear() }

    override fun onDrawKept(pointerId: Int, kind: PointerKind) {
        val now = event
        var isFirst = true
        kept.forEach { e, at ->
            event = e
            if (isFirst) onDrawBegin(pointerId, kind, e.getX(at), e.getY(at), e.eventTime) else onDrawMove(pointerId, e.getX(at), e.getY(at), e.eventTime)
            isFirst = false
        }
        event = now
        kept.clear()
    }

    override fun onClaim(x: Float, y: Float, kind: PointerKind): Boolean {
        kept.clear()
        if (c.readOnly) return false
        val stylus = kind != PointerKind.FINGER
        keepsClaim = c.guests.claim(x, y, if (stylus && c.toolFor(kind, stylusButton) == Tool.ERASER) PointerKind.ERASER else kind)
        if (keepsClaim) {
            c.holdStill()
            return true
        }
        val sel = c.selectionState
        if (sel.slot == null) return false
        val tool = if (stylus) c.toolFor(PointerKind.STYLUS, stylusButton) else c.tools.active
        if (stylus && tool == Tool.ERASER) return false
        val h = sel.hit(x, y, stylus)
        if (h == SelectionGeometry.NONE) return false
        c.holdStill()
        claimMoved = false
        // the tip of a pen says sooner that it means to move
        claimSlop = if (stylus) classifier.touchSlop / 3f else classifier.touchSlop
        claimX = x
        claimY = y
        handSince = event?.eventTime ?: SystemClock.uptimeMillis()
        isPenDown = stylus
        noteLean()
        c.marks.leave()
        sel.beginDrag(h, x, y)
        return true
    }

    override fun onClaimMove(x: Float, y: Float) {
        if (keepsClaim) {
            c.guests.move(x, y)
            return
        }
        dragSelection(x, y)
    }

    /** The pointer that holds the selection is at ([x], [y]): it takes it along once it has gone a little. */
    private fun dragSelection(x: Float, y: Float) {
        if (!claimMoved) {
            val way = hypot(x - claimX, y - claimY)
            if (way <= claimSlop) return
            claimMoved = true
            // it goes from here: the way that told a drag from a tap is not made up for in one jump
            val k = claimSlop / way
            c.selectionState.run { beginDrag(handle, claimX + (x - claimX) * k, claimY + (y - claimY) * k) }
        }
        c.selectionState.drag(x, y)
    }

    override fun onClaimPair(x0: Float, y0: Float, x1: Float, y1: Float): ClaimPair = when {
        !keepsClaim -> ClaimPair.IGNORED
        c.guests.pairBegin(x0, y0, x1, y1) -> ClaimPair.HELD
        c.guests.letsPinch -> ClaimPair.PAGE
        else -> ClaimPair.IGNORED
    }

    override fun onClaimPairMove(x0: Float, y0: Float, x1: Float, y1: Float) = c.guests.pairMove(x0, y0, x1, y1)

    override fun onClaimPairEnd(x: Float, y: Float) = c.guests.pairEnd(x, y)

    override fun onClaimEnd(x: Float, y: Float, cancelled: Boolean, tap: Boolean) {
        if (keepsClaim) {
            keepsClaim = false
            val v = if (cancelled) null else velocityProvider?.invoke(classifier.liftedId)
            c.guests.end(x, y, v?.get(0) ?: 0f, v?.get(1) ?: 0f, tap, cancelled)
            c.letGo()
            return
        }
        val sel = c.selectionState
        val cropping = sel.cropping
        sel.endDrag(cancelled || !claimMoved)
        if (!cancelled && !claimMoved && !cropping) {
            val textId = sel.singleTextId
            val ps = sel.slot
            if (textId != 0L && ps != null) {
                sel.clear()
                c.textEditor.edit(ps, textId)
            }
        }
        c.letGo()
    }

    // ------------------------------------------------------------------ drawing tools

    override fun onDrawBegin(pointerId: Int, kind: PointerKind, x: Float, y: Float, timeMs: Long) {
        c.holdStill()
        val e = event
        downTime = e?.eventTime ?: timeMs
        handSince = downTime
        isPenDown = kind != PointerKind.FINGER
        noteLean()
        if (kind == PointerKind.STYLUS || kind == PointerKind.ERASER) noteStylus()
        val tool = c.toolFor(kind, stylusButton)
        c.setOverrideTool(if (tool != c.tools.active) tool else null)
        opTool = tool
        startX = x
        startY = y
        onlyDeselects = downTime != classifier.takenPress && !c.textEditor.isEditing
        closing = !onlyDeselects || c.selectionState.slot != null
        c.textEditor.finish()
        val vp = c.viewport
        val docX = vp.docX(x)
        val docY = vp.docY(y)
        val ps = c.slotAt(docX, docY)
        if (c.guests.onStrokeStarting(ps)) {
            closing = true
            onlyDeselects = false
        }
        if (tool == Tool.LASER) {
            op = Op.LASER
            c.laser.down = true
            pointLaser(docX, docY)
            return
        }
        if (ps == null) {
            op = Op.TAP
            opSlot = null
            return
        }
        opSlot = ps
        c.drawnPageId = ps.id
        if (c.selectionState.slot != null && tool != Tool.ERASER) c.selectionState.clear()
        val px = c.toPageX(ps, x)
        val py = c.toPageY(ps, y)
        // The page under the pen may still be loading: ask for it first and buffer the input.
        val ep = ps.engine
        if (ep == null) c.requestPage(ps)
        if (ep != null && ep.readOnly && tool != Tool.PAN) {
            // A damaged page (or one of a newer app version) accepts no change: say why instead.
            op = Op.TAP
            c.readOnlyPageTouched(ps)
            return
        }
        val idx = e?.actionIndex ?: 0
        val pressure = if (e != null) pressureOf(e, idx, -1) else 0.5f
        val tilt = if (e != null) tiltOf(e, idx, -1) else 0f
        when (tool) {
            Tool.PEN, Tool.HIGHLIGHTER, Tool.SHAPE, Tool.ERASER -> {
                if (tool == Tool.ERASER) { hoverX = x; hoverY = y; hoverVisible = true; hoverTool = Tool.ERASER }
                if (ep == null) {
                    beginPending(ps, tool, kind, px, py, pressure, tilt)
                } else if (tool == Tool.ERASER) {
                    beginErase(ps, ep.handle, px, py)
                } else {
                    beginStroke(ps, tool, ep.handle, px, py, kind, pressure, tilt, 0f)
                }
            }
            Tool.LASSO -> {
                op = Op.LASSO
                lasso.clear()
                lasso.add(px, py)
                c.setDrawing(true)
            }
            Tool.TEXT -> op = Op.TEXT
            Tool.PAN, Tool.LASER -> op = Op.TAP
        }
    }

    private fun noteStylus() {
        if (stylusDetectedSent) return
        stylusDetectedSent = true
        if (!c.settings.stylusSeen) {
            c.app.scope.launch { c.app.settings.update { it.copy(stylusSeen = true) } }
            c.emit(EditorEvent.StylusDetected)
        }
    }

    private fun beginErase(ps: PageSlot, page: Long, px: Float, py: Float) {
        xy[0] = px; xy[1] = py
        meetGraph(ps, 1)
        if (!startErase(page)) { op = Op.TAP; return }
        op = Op.ERASE
        eraseMove(ps, 1)
        c.setDrawing(true)
    }

    /** From here on what is erased is one step of undo, until [endErase]. */
    private fun startErase(page: Long): Boolean {
        // the page is not to get a step of somebody else in the middle of that
        SharedPages.finishValues(c.docId)
        val t = c.tools
        val mask = if (t.eraserHighlighterOnly) NativeEngine.KIND_HIGHLIGHT else NativeEngine.KIND_STROKE or NativeEngine.KIND_HIGHLIGHT
        val mode = if (t.eraserMode == EraserMode.PIXEL) NativeEngine.ERASE_PIXEL else NativeEngine.ERASE_STROKE
        erase = c.engineCall { NativeEngine.eraseBegin(page, mode, t.eraserRadius, mask) } ?: 0L
        eraseDirty.fill(Float.NaN)
        return erase != 0L
    }

    /**
     * The next [n] points of the eraser reach a graph that is open again: it closes first, and what is
     * erased is the ink it has become.
     */
    private fun meetGraph(ps: PageSlot, n: Int) {
        val graph = SharedPages.graphOn(c.docId, ps.id) ?: return
        if (!c.tools.eraserHighlighterOnly && graph.guest?.touches(xy, n, c.tools.eraserRadius) == true) graph.makeWay()
    }

    /**
     * Something else has become a step of undo on the page [pageId] (null: on any), or is about to: what the
     * eraser has done there so far is a step of its own, in front of that. With its next point it begins another one.
     */
    fun partErase(pageId: String?) {
        val ps = opSlot ?: return
        if (erase != 0L && (pageId == null || ps.id == pageId)) endErase(ps)
    }

    private fun endErase(ps: PageSlot?) {
        val ok = c.engineCall { NativeEngine.eraseEnd(erase) } ?: false
        erase = 0L
        if (ok && ps != null) c.applied(ps, eraseDirty, 1)
    }

    /** Starts buffering a stroke or erase gesture on [ps], whose engine page is not open yet. */
    private fun beginPending(ps: PageSlot, tool: Tool, kind: PointerKind, px: Float, py: Float, pressure: Float, tilt: Float) {
        val t = c.tools
        val hl = tool == Tool.HIGHLIGHTER
        val p = PendingGesture(ps, tool, kind, if (hl) t.highlighterColor else t.pen.color, if (hl) t.highlighterWidth else t.pen.width, hl)
        p.add(px, py, pressure, tilt, 0f)
        pending = p
        op = Op.PENDING
        c.setDrawing(true)
        c.host?.ink?.onInkChanged()
    }

    /** True while buffered input waits for [ps] (the page must not be released). */
    fun holdsPage(ps: PageSlot): Boolean = pending?.slot === ps || waiting.any { it.slot === ps }

    /** True while something is written, erased or caught on [ps], or waits for it. */
    fun isOn(ps: PageSlot): Boolean = isBusy && opSlot === ps || holdsPage(ps)

    /** The engine page of [ps] is open: replays buffered gestures and continues a live one. */
    fun onPageReady(ps: PageSlot) {
        if (ps.engine == null) return
        replayWaiting()
        val p = pending
        if (op == Op.PENDING && p != null && p.slot === ps && waiting.none { it.slot === ps }) {
            pending = null
            resume(p)
            if (op == Op.STROKE && holdEnabled) followHold(p)
        }
        c.host?.invalidateOverlay()
    }

    /** [ps] could not be opened or was deleted: its buffered input is gone ([failed]: tell the user). */
    fun onPageGone(ps: PageSlot, failed: Boolean) {
        var lost = waiting.removeAll { it.slot === ps }
        if (pending?.slot === ps) {
            pending = null
            // ignore the rest of this gesture
            op = Op.TAP
            lost = true
        }
        if (lost) {
            if (failed) c.message(R.string.canvas_page_load_failed)
            c.host?.invalidateOverlay()
        }
    }

    /**
     * The document closes while buffered ink still waits for its page: opens such pages with
     * [open] (blocking) and writes the ink now instead of losing it. A lasso is dropped.
     */
    fun flushPending(open: (PageSlot) -> Unit) {
        waiting.removeAll { it.tool == Tool.LASSO }
        writeWaiting(open)
        waiting.clear()
    }

    /** Opens the pages for which finished ink waits with [open] (blocking) and writes it now. What cannot be opened waits on. */
    fun writeWaiting(open: (PageSlot) -> Unit) {
        for (p in waiting.toList()) if (p.slot.engine == null && p.tool != Tool.LASSO) open(p.slot)
        replayWaiting()
    }

    /** Replays finished buffered gestures whose page is ready (only while no engine operation is live). */
    private fun replayWaiting() {
        if (op != Op.NONE && op != Op.PENDING && op != Op.TAP && op != Op.LASER) return
        while (true) {
            val p = waiting.firstOrNull { it.slot.engine != null } ?: break
            waiting.remove(p)
            replayFinished(p)
        }
    }

    /** Feeds the buffered samples of [p] into the engine as the live operation. */
    private fun resume(p: PendingGesture) {
        val ps = p.slot
        val ep = ps.engine ?: return
        val s = p.samples
        opSlot = ps
        if (p.tool == Tool.ERASER) {
            beginErase(ps, ep.handle, s[0], s[1])
            if (op != Op.ERASE) return
            var i = 1
            while (i < p.n) {
                var k = 0
                while (k < ERASE_SAMPLES && i < p.n) { xy[2 * k] = s[i * 5]; xy[2 * k + 1] = s[i * 5 + 1]; k++; i++ }
                eraseMove(ps, k)
            }
            return
        }
        beginStroke(ps, p.tool, ep.handle, s[0], s[1], p.kind, s[2], s[3], s[4])
        if (op != Op.STROKE) return
        if (shapeFixed != 0) {
            val slop = classifier.touchSlop / 2 / c.viewport.scale
            if ((1 until p.n).any { hypot(s[it * 5] - s[0], s[it * 5 + 1] - s[1]) > slop }) {
                shapeSet = true
                if (!c.assists.isGuided) spanShape()
            }
        }
        var i = 1
        while (i < p.n) {
            val k = minOf(64, p.n - i)
            if (pts.size < k * 5) pts = FloatArray(k * 5)
            s.copyInto(pts, 0, i * 5, (i + k) * 5)
            val last = (k - 1) * 5
            lastPx = pts[last]; lastPy = pts[last + 1]; lastPressure = pts[last + 2]; lastTilt = pts[last + 3]; lastDt = pts[last + 4]
            feedStroke(k)
            c.assists.moved(pts, k)
            i += k
        }
    }

    /** The pen may rest already since before the page of [p] was ready. */
    private fun followHold(p: PendingGesture) {
        val s = p.samples
        for (i in 0 until p.n) hold.add(c.toScreenX(p.slot, s[i * 5]), c.toScreenY(p.slot, s[i * 5 + 1]), downTime + s[i * 5 + 4].toLong())
        watchHold()
    }

    /** Replays a whole buffered gesture that ended before its page was ready. */
    private fun replayFinished(p: PendingGesture) {
        val savedOp = op
        val savedSlot = opSlot
        val savedTool = opTool
        val savedHold = holdEnabled
        val ps = p.slot
        var figure = 0L
        opTool = p.tool
        when (p.tool) {
            Tool.ERASER -> {
                resume(p)
                if (op == Op.ERASE) endErase(ps)
            }
            Tool.LASSO -> {
                val poly = FloatArray(p.n * 2) { if (it % 2 == 0) p.samples[it / 2 * 5] else p.samples[it / 2 * 5 + 1] }
                select(ps, poly, p.n, c.toScreenX(ps, p.endX), c.toScreenY(ps, p.endY), p.tap)
            }
            else -> {
                if (p.tap && p.kind == PointerKind.FINGER) figure = figureTapped(ps, c.toScreenX(ps, p.endX), c.toScreenY(ps, p.endY))
                if (figure == 0L) {
                    c.assists.stroke.replayed = true
                    resume(p)
                    if (op == Op.STROKE) endStroke(p.cutOff)
                    c.assists.stroke.replayed = false
                }
            }
        }
        op = savedOp
        opSlot = savedSlot
        opTool = savedTool
        holdEnabled = savedHold
        if (savedOp == Op.NONE || savedOp == Op.TAP) c.setDrawing(false)
        c.host?.invalidateOverlay()
        // whoever draws again already has left it
        if (figure != 0L && savedOp == Op.NONE) c.selectById(ps, figure)
    }

    /** Queues a lasso that ended on a page still loading. */
    private fun queueLasso(ps: PageSlot, poly: FloatArray, n: Int, x: Float, y: Float, tap: Boolean) {
        val p = PendingGesture(ps, Tool.LASSO, PointerKind.STYLUS, 0, 0f, false)
        for (i in 0 until n) p.add(poly[2 * i], poly[2 * i + 1], 0.5f, 0f, 0f)
        p.tap = tap
        p.endX = c.toPageX(ps, x)
        p.endY = c.toPageY(ps, y)
        waiting += p
        c.requestPage(ps)
    }

    private fun beginStroke(ps: PageSlot, tool: Tool, page: Long, px: Float, py: Float, kind: PointerKind, pressure0: Float, tilt0: Float, dt0: Float) {
        val t = c.tools
        val s = c.settings
        val brush: Int
        val color: Int
        val width: Float
        var flags = 0
        when (tool) {
            Tool.HIGHLIGHTER -> {
                brush = NativeEngine.BRUSH_HIGHLIGHTER
                color = t.highlighterColor
                width = t.highlighterWidth
                if (t.highlighterStraighten) flags = flags or NativeEngine.STROKE_STRAIGHTEN
            }
            Tool.SHAPE -> {
                brush = NativeEngine.BRUSH_SHAPE
                color = t.pen.color
                width = t.pen.width
            }
            else -> {
                brush = when (t.penStyle) {
                    PenStyle.FOUNTAIN -> NativeEngine.BRUSH_FOUNTAIN
                    PenStyle.BALLPOINT -> NativeEngine.BRUSH_BALLPOINT
                    PenStyle.FELT -> NativeEngine.BRUSH_FELT
                    PenStyle.PENCIL -> NativeEngine.BRUSH_PENCIL
                }
                color = t.pen.color
                width = t.pen.width
            }
        }
        // The colour is stored as it was chosen; what makes it readable on dark paper or on a dark
        // image (InkContrast) happens when the ink is drawn, unless the pen is set to exact colours.
        val exact = !t.adaptInk && tool != Tool.HIGHLIGHTER
        if (exact) flags = flags or NativeEngine.STROKE_EXACT
        val pressure = if (kind == PointerKind.STYLUS || kind == PointerKind.ERASER) s.pressureSensitivity else 0f
        stroke = c.engineCall { NativeEngine.strokeBegin(page, brush, color, width, pressure, flags, System.currentTimeMillis()) } ?: 0L
        if (stroke == 0L) { op = Op.TAP; return }
        op = Op.STROKE
        val w = WetStroke(ps, color, tool == Tool.HIGHLIGHTER, brush == NativeEngine.BRUSH_PENCIL, exact)
        wet = w
        aheadPointer = -1
        wetAhead = false
        glides = false
        shapeFixed = if (tool == Tool.SHAPE) shapeConst(t.shapeKind) else 0
        autoShape = tool == Tool.SHAPE && t.shapeKind == ShapeKind.AUTO
        shapeSet = false
        holdEnabled = tool == Tool.PEN && t.holdToShape || autoShape
        pressEnabled = t.holdToShape || tool == Tool.SHAPE
        isFigure = false
        c.marks.leave()
        hold.radius = 6f * c.density
        hold.minTravel = 16f * c.density
        hold.reset(startX, startY, event?.eventTime ?: downTime)
        c.setDrawing(true)
        // first sample
        lastPx = px; lastPy = py
        lastPressure = pressure0
        lastTilt = tilt0
        lastDt = dt0
        pts[0] = px; pts[1] = py; pts[2] = lastPressure; pts[3] = lastTilt; pts[4] = dt0
        // a guide that is set now holds from the first point
        c.assists.stroke.begin(ps, stroke, tool, t.penStyle, kind, w, width, downTime, glassMmPerPt(c.viewport.scale, c.density), pts, 1)
        c.assists.begin()
        feedStroke(1)
        c.assists.moved(pts, 1)
        if (pressEnabled) watchHold()
    }

    private fun shapeConst(kind: ShapeKind): Int = when (kind) {
        ShapeKind.AUTO -> 0
        ShapeKind.LINE -> NativeEngine.SHAPE_LINE
        ShapeKind.ARROW -> NativeEngine.SHAPE_ARROW
        ShapeKind.RECTANGLE -> NativeEngine.SHAPE_RECTANGLE
        ShapeKind.ELLIPSE -> NativeEngine.SHAPE_ELLIPSE
        ShapeKind.TRIANGLE -> NativeEngine.SHAPE_TRIANGLE
    }

    private fun pressureOf(e: MotionEvent, idx: Int, h: Int): Float {
        val type = e.getToolType(idx)
        if (type != MotionEvent.TOOL_TYPE_STYLUS && type != MotionEvent.TOOL_TYPE_ERASER) return 0.5f
        val p = if (h < 0) e.getPressure(idx) else e.getHistoricalPressure(idx, h)
        return p.coerceIn(0f, 1f)
    }

    private fun noteLean() {
        val e = event
        val i = e?.actionIndex ?: 0
        // the orientation is where the tip points to, 0 is up: the hand is on the other side
        val aside = if (e == null || !isPenDown) 0f else -sin(e.getOrientation(i)) * sin(e.getAxisValue(MotionEvent.AXIS_TILT, i))
        // one that stands upright for a moment is in the same hand
        if (abs(aside) >= LEANS) penLeans = if (aside > 0f) 1 else -1
    }

    private fun tiltOf(e: MotionEvent, idx: Int, h: Int): Float =
        if (h < 0) e.getAxisValue(MotionEvent.AXIS_TILT, idx) else e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, idx, h)

    override fun onDrawMove(pointerId: Int, x: Float, y: Float, timeMs: Long) {
        val e = event ?: return
        val idx = e.findPointerIndex(pointerId)
        if (idx < 0) return
        when (op) {
            Op.STROKE -> {
                val ps = opSlot ?: return
                aheadPointer = pointerId
                val n = collect(e, idx, ps)
                feedStroke(n)
                c.assists.moved(pts, n)
                if (isFigure && shapeFixed == 0 && c.engineCall { NativeEngine.strokeSteps(stroke) } == 1) drawOn()
                if (holdEnabled || pressEnabled) {
                    for (h in 0 until e.historySize) hold.add(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), e.getHistoricalEventTime(h))
                    hold.add(x, y, e.eventTime)
                    if (offered != 0L && !hold.canPress) dropOffer()
                    // a pen never lies quite still: only one that goes on is followed at once
                    if (glides && hypot(x - glideX, y - glideY) > GLIDE_REST_DP * c.density) glides = false
                    look(e.eventTime)
                }
                if (op == Op.STROKE && shapeFixed != 0 && !shapeSet && hypot(x - startX, y - startY) > classifier.touchSlop / 2) {
                    shapeSet = true
                    if (!c.assists.isGuided) {
                        spanShape()
                        repeatLast()
                    }
                }
                if (isFigure) rest.moved()
            }
            Op.ERASE -> {
                val ps = opSlot ?: return
                var n = 0
                for (h in 0 until e.historySize) {
                    xy[2 * n] = c.toPageX(ps, e.getHistoricalX(idx, h)); xy[2 * n + 1] = c.toPageY(ps, e.getHistoricalY(idx, h))
                    // the last place is for where the eraser is now
                    if (++n == ERASE_SAMPLES - 1) { eraseMove(ps, n); n = 0 }
                }
                xy[2 * n] = c.toPageX(ps, x); xy[2 * n + 1] = c.toPageY(ps, y)
                hoverX = x; hoverY = y
                eraseMove(ps, n + 1)
            }
            Op.LASSO -> {
                val ps = opSlot ?: return
                for (h in 0 until e.historySize) lasso.add(c.toPageX(ps, e.getHistoricalX(idx, h)), c.toPageY(ps, e.getHistoricalY(idx, h)))
                lasso.add(c.toPageX(ps, x), c.toPageY(ps, y))
                c.host?.ink?.onInkChanged()
            }
            Op.LASER -> {
                val vp = c.viewport
                pointLaser(vp.docX(x), vp.docY(y))
            }
            Op.CATCH -> dragSelection(x, y)
            Op.PENDING -> {
                val p = pending ?: return
                val ps = p.slot
                for (h in 0 until e.historySize) {
                    p.add(c.toPageX(ps, e.getHistoricalX(idx, h)), c.toPageY(ps, e.getHistoricalY(idx, h)),
                        pressureOf(e, idx, h), tiltOf(e, idx, h), (e.getHistoricalEventTime(h) - downTime).toFloat())
                }
                p.add(c.toPageX(ps, x), c.toPageY(ps, y), pressureOf(e, idx, -1), tiltOf(e, idx, -1), (e.eventTime - downTime).toFloat())
                hoverX = x; hoverY = y
                c.host?.ink?.onInkChanged()
            }
            else -> Unit
        }
    }

    /** The stroke is a figure from now on. */
    private fun beFigure() {
        isFigure = true
        c.pill.still = false
        rest.moved()
    }

    /** The pen rests: the figure catches now what it would not while the pen went on. */
    private fun followAtRest() {
        if (op != Op.STROKE || !isFigure) return
        lastDt = (SystemClock.uptimeMillis() - downTime).toFloat()
        repeatLast()
    }

    /**
     * The pen draws on instead of pulling the figure its stroke has become: a rest on the way was not the end, the stroke is
     * its line again, and the next rest is about the whole of it.
     */
    private fun drawOn() {
        isFigure = false
        glides = false
        rest.stop()
        c.marks.hide()
        hold.drawsOn()
        c.assists.drawsOn()
        watchHold()
    }

    /** Says what the figure in the hand is now. */
    private fun tellFigure(ps: PageSlot) {
        val state = c.engineCall { NativeEngine.strokeFigure(stroke) }
        // a shape of a fixed kind can still be too small
        if (!figure.read(state)) return c.marks.hide()
        // the end of an open line is where the pen is
        val held = if (figure.isClosed) FigureMarks.ALL else figure.count - 1
        c.marks.show(ps, figure, held, c.toScreenX(ps, lastPx), c.toScreenY(ps, lastPy), isPenDown, penLeans)
    }

    private fun pointLaser(docX: Float, docY: Float) {
        c.laser.add(docX, docY, SystemClock.uptimeMillis())
        c.requestFrame()
    }

    /** Collects historical + current samples of pointer [idx] into [pts]; returns the count. */
    private fun collect(e: MotionEvent, idx: Int, ps: PageSlot): Int {
        val total = e.historySize + 1
        if (pts.size < total * 5) pts = FloatArray(total * 5 * 2)
        var n = 0
        for (h in 0 until e.historySize) {
            putSample(n++, c.toPageX(ps, e.getHistoricalX(idx, h)), c.toPageY(ps, e.getHistoricalY(idx, h)),
                pressureOf(e, idx, h), tiltOf(e, idx, h), (e.getHistoricalEventTime(h) - downTime).toFloat())
        }
        putSample(n++, c.toPageX(ps, e.getX(idx)), c.toPageY(ps, e.getY(idx)), pressureOf(e, idx, -1), tiltOf(e, idx, -1), (e.eventTime - downTime).toFloat())
        return n
    }

    private fun putSample(i: Int, x: Float, y: Float, p: Float, tilt: Float, dt: Float) {
        val o = i * 5
        pts[o] = x; pts[o + 1] = y; pts[o + 2] = p; pts[o + 3] = tilt; pts[o + 4] = dt
        lastPx = x; lastPy = y; lastPressure = p; lastTilt = tilt; lastDt = dt
    }

    /** Where the pen will be when the next frame is seen, into [pred]; returns the count. */
    private fun predict(ps: PageSlot): Int {
        val predictor = predictor ?: return 0
        if (aheadPointer < 0 || !c.settings.motionPrediction) return 0
        val p = predictor.predict() ?: return 0
        var m = 0
        try {
            val idx = p.findPointerIndex(aheadPointer).takeIf { it >= 0 } ?: 0
            val total = p.historySize + 1
            if (pred.size < total * 5) pred = FloatArray(total * 5 * 2)
            for (h in 0 until p.historySize) {
                val o = m * 5
                pred[o] = c.toPageX(ps, p.getHistoricalX(idx, h)); pred[o + 1] = c.toPageY(ps, p.getHistoricalY(idx, h))
                pred[o + 2] = lastPressure; pred[o + 3] = lastTilt; pred[o + 4] = (p.getHistoricalEventTime(h) - downTime).toFloat()
                m++
            }
            val o = m * 5
            pred[o] = c.toPageX(ps, p.getX(idx)); pred[o + 1] = c.toPageY(ps, p.getY(idx))
            pred[o + 2] = lastPressure; pred[o + 3] = lastTilt; pred[o + 4] = (p.eventTime - downTime).toFloat()
            m++
        } finally {
            p.recycle()
        }
        return m
    }

    /**
     * Gives the first [n] samples of [pts] to the engine, with the event that brought them: from
     * here on they are part of the stroke. What the ink looks like waits for the next frame.
     */
    private fun feedStroke(n: Int) {
        if (wet == null) return
        c.engineCall { NativeEngine.strokeFeed(stroke, pts, n) }
        wetBehind = true
        c.host?.ink?.onInkChanged()
    }

    /**
     * Brings the ink under the pen up to date: its outline and tone, and a tip that goes on to
     * where the pen will be. A pen sends several events per frame, one look at them is enough:
     * this belongs before every frame that shows wet ink, and does nothing without new samples.
     */
    fun updateWetInk() {
        val w = wet ?: return
        if (glides) return glide(w)
        if (!wetBehind) return
        val ahead = predict(w.slot)
        fetchWetInk(w, ahead)
        Meter.sink?.ink(downTime + lastDt.toLong(), downTime + (if (ahead > 0) pred[ahead * 5 - 1] else lastDt).toLong())
    }

    /** Fetches the ink of [w] from the engine, with a tip along the first [m] samples of [pred]. */
    private fun fetchWetInk(w: WetStroke, m: Int) {
        wetBehind = false
        val delta = c.engineCall { NativeEngine.strokeAdd(stroke, pts, 0, if (m > 0) pred else null, m) } ?: return
        wetAhead = m > 0
        w.apply(delta)
        if (w.pencil) c.engineCall { NativeEngine.strokeColor(stroke) }?.let { w.argb = it }
        if (isFigure) tellFigure(w.slot)
    }

    /**
     * The stroke has just become a shape. Its line glides there as long as the pen rests; a pen that goes
     * on is followed at once, and one that is lifted leaves the shape itself, whatever is seen of it by then.
     */
    fun showShape() {
        beFigure()
        repeatLast()
        c.assists.stroke.ps.let(::tellFigure)
        if (!c.motionAllowed()) return
        glides = true
        glideStart = SystemClock.uptimeMillis()
        glideNow = glideStart
        glideShown = 0L
        glideX = c.toScreenX(c.assists.stroke.ps, lastPx)
        glideY = c.toScreenY(c.assists.stroke.ps, lastPy)
        c.requestFrame()
    }

    /** Brings [w] to where it is at [glideNow] on its way to its shape. */
    private fun glide(w: WetStroke) {
        if (glideShown == glideNow) return
        glideShown = glideNow
        val left = 1f - ((glideNow - glideStart) / GLIDE_MS).coerceIn(0f, 1f)
        c.engineCall { NativeEngine.strokeMorph(stroke, 1f - left * left * left) }?.let(w::apply)
    }

    /**
     * The stroke becomes the shape it was meant to be: its `SHAPE_*`. [isAsked]: the shape tool wants one, so nobody has to
     * look out for handwriting. A scribble that takes ink away stays one.
     */
    fun recognise(isAsked: Boolean): Int {
        val s = c.assists.stroke
        val options = c.snapOptions or when {
            isAsked -> NativeEngine.SNAP_ALWAYS
            c.tools.scratchToErase && s.penStyle != PenStyle.PENCIL -> NativeEngine.SNAP_SCRATCHES
            else -> 0
        }
        return c.engineCall {
            NativeEngine.strokeSnapShape(stroke, NativeEngine.SHAPE_MASK_ALL, s.glassMmPerPt, s.ps.printedLines.forEngine(), options)
        } ?: NativeEngine.SHAPE_NONE
    }

    /** The stroke is a shape of the fixed kind from now on, spanned from where it began to where the pen is. */
    private fun spanShape() {
        val s = c.assists.stroke
        c.engineCall { NativeEngine.strokeSetShape(stroke, shapeFixed, s.glassMmPerPt, s.ps.printedLines.forEngine(), c.snapOptions) }
        beFigure()
    }

    /** Feeds the last sample again: a shape the stroke has just become follows the pen from there. */
    private fun repeatLast() {
        pts[0] = lastPx; pts[1] = lastPy; pts[2] = lastPressure; pts[3] = lastTilt; pts[4] = lastDt
        feedStroke(1)
    }

    /**
     * The pen has moved: if nothing more comes from it, [checkHold] looks after the time of a hold.
     * One timer is under way at most; it finds out itself that the pen has moved on since it was set.
     */
    private fun watchHold() {
        if (!holdCounts()) return
        val wait = if (hold.hasFired) hold.longMs - hold.holdMs else hold.holdMs + 10
        holdDue = SystemClock.uptimeMillis() + wait
        if (!holdWatched) holdWatched = c.host?.postDelayed(holdCheck, wait) ?: false
    }

    private fun checkHold() {
        holdWatched = false
        if (op != Op.STROKE || !holdCounts()) return
        val now = SystemClock.uptimeMillis()
        if (now < holdDue) holdWatched = c.host?.postDelayed(holdCheck, holdDue - now) ?: false else look(now)
    }

    /** A rest of the pen can still mean something. */
    private fun holdCounts() = pressEnabled && hold.canPress || holdEnabled && !hold.isOver

    /** Whether the pen has rested long enough at [now] to mean something by it. */
    private fun look(now: Long) {
        if (pressEnabled) {
            if (hold.checkPress(now) && !offerFigure(now)) hold.dropPress()
            // a finger that rests would open the menu now, it does not draw on from here
            if (offered != 0L && (!isPenDown || hold.checkLongPress(now)) && takeFigure()) return
        }
        if (holdEnabled) {
            if (hold.check(now)) {
                if (c.assists.hold(1)) hold.keep()
            } else if (hold.checkLonger(now)) {
                c.assists.hold(2)
            }
        }
        if (op == Op.STROKE) watchHold()
    }

    /**
     * The hand has come down on the line of a figure and rests there without having drawn. That is how a line begins as
     * well that starts at a figure, so nothing happens but that its handles are seen. False when there is none.
     */
    private fun offerFigure(now: Long): Boolean {
        val ps = wet?.slot ?: return false
        if (c.assists.isGuided || c.replay != null) return false
        val x = c.toScreenX(ps, lastPx)
        val y = c.toScreenY(ps, lastPy)
        if (SharedPages.graphOn(c.docId, ps.id)?.guest?.isOnGraph(x, y) == true) return false
        val ep = ps.engine ?: return false
        val id = c.figureAt(ps, x, y, if (isPenDown) PEN_ON_FIGURE_DP else FINGER_ON_FIGURE_DP)
        if (id == 0L || !sign.show(ps, c.engineCall { NativeEngine.figureState(ep.handle, id) }, now)) return false
        offered = id
        return true
    }

    /**
     * The long press of the system may be shorter than [HoldDetector.holdMs], and a finger that trembles a little rests for
     * it as well: whichever of the two comes first, a finger on a figure takes it.
     */
    override fun onDrawRests(): Boolean {
        if (op != Op.STROKE || !pressEnabled) return false
        return (offered != 0L || offerFigure(SystemClock.uptimeMillis())) && takeFigure()
    }

    private fun dropOffer() {
        offered = 0L
        sign.leave()
    }

    /** It has rested on: the figure is selected, and the hand holds what of it lies there, without having been lifted. */
    private fun takeFigure(): Boolean {
        val ps = wet?.slot ?: return false
        val id = offered
        val x = c.toScreenX(ps, lastPx)
        val y = c.toScreenY(ps, lastPy)
        offered = 0L
        sign.hide()
        cancelStroke()
        classifier.takePress()
        op = Op.TAP
        c.selectById(ps, id)
        val sel = c.selectionState
        if (sel.slot !== ps) return true
        c.feel(Tick.LONG_PRESS)
        op = Op.CATCH
        tookFigure = isPenDown
        claimMoved = false
        claimSlop = if (isPenDown) classifier.touchSlop / 3f else classifier.touchSlop
        claimX = x
        claimY = y
        val held = sel.hit(x, y, isPenDown)
        sel.beginDrag(if (held >= SelectionGeometry.SHAPE_CORNER) held else SelectionGeometry.BODY, x, y)
        return true
    }

    /** The pen lets go of what it holds since it has rested. What it had taken hold of only for that is not selected any more, and it draws again. */
    private fun endCatch(cancelled: Boolean) {
        c.selectionState.endDrag(cancelled)
        if (tookFigure) c.selectionState.clear()
        tookFigure = false
    }

    private fun stopHold() {
        rest.stop()
        dropOffer()
        c.host?.removeCallbacks(holdCheck)
        holdWatched = false
    }

    private fun eraseMove(ps: PageSlot, n: Int) {
        meetGraph(ps, n)
        // after a step of somebody else it goes on from where it was, so that nothing on its way is left out
        if (erase == 0L && ps.engine?.let { startErase(it.handle) } == true) eraseAlong(ps, erasedAt, 1)
        eraseAlong(ps, xy, n)
        xy.copyInto(erasedAt, 0, 2 * n - 2, 2 * n)
        c.host?.ink?.onInkChanged()
    }

    private fun eraseAlong(ps: PageSlot, points: FloatArray, n: Int) {
        val ok = c.engineCall { NativeEngine.eraseMove(erase, points, n, d) } ?: false
        if (!ok || !c.isDirty(d)) return
        c.tiles.invalidate(ps.slot, d[0] - 1f, d[1] - 1f, d[2] + 1f, d[3] + 1f)
        c.unionInto(eraseDirty, d)
        c.host?.invalidatePages()
    }

    override fun onDrawEnd(pointerId: Int, x: Float, y: Float, timeMs: Long, tap: Boolean) {
        stopHold()
        val ps = opSlot
        var figure = 0L
        when (op) {
            Op.STROKE -> {
                val isLink = tap && !closing && handleTap(x, y)
                if (tap && !isLink && !isPenDown && onlyDeselects && ps != null && !c.assists.isGuided) figure = figureTapped(ps, x, y)
                if (tap && closing || isLink || figure != 0L) cancelStroke() else endStroke()
            }
            Op.ERASE -> {
                hoverVisible = false
                endErase(ps)
            }
            Op.LASSO -> if (ps != null) finishLasso(ps, x, y, tap)
            Op.LASER -> {
                c.laser.down = false
                c.laser.upTime = SystemClock.uptimeMillis()
                c.host?.ink?.onInkChanged()
                c.requestFrame()
            }
            Op.TEXT -> if (ps != null && !handleTap(x, y)) textTap(ps, x, y)
            Op.TAP -> if (tap) handleTap(x, y)
            Op.CATCH -> endCatch(cancelled = !claimMoved)
            Op.PENDING -> {
                hoverVisible = false
                val p = pending
                pending = null
                // a tap may still open a link; everything else is kept for the page
                if (p != null && !(tap && (closing || handleTap(x, y)))) {
                    p.tap = tap
                    p.endX = c.toPageX(p.slot, x)
                    p.endY = c.toPageY(p.slot, y)
                    waiting += p
                }
            }
            Op.NONE -> Unit
        }
        finishOp()
        // a finger that draws selects a figure with a tap as any other does, and the dot it began is no ink
        if (figure != 0L && ps != null) c.selectById(ps, figure)
    }

    /** [cutOff]: see [LiveStroke.cutOff]. */
    private fun endStroke(cutOff: Boolean = false) {
        val w = wet ?: return
        glides = false
        if (c.assists.lifted()) wetBehind = true
        if (autoShape && !isFigure && !c.assists.isGuided) {
            if (recognise(isAsked = true) != NativeEngine.SHAPE_NONE) beFigure()
            repeatLast()
        }
        // What stays on screen until the tiles are there is what was drawn: all of it, and no tip ahead of the pen.
        if (wetBehind || wetAhead) fetchWetInk(w, 0)
        if (isFigure) letFigureGo()
        val handle = stroke
        stroke = 0L
        wet = null
        val id = commit(handle, w)
        c.assists.stroke.cutOff = cutOff
        if (id != 0L) c.assists.ended(id) else c.assists.cancelled()
        checkCommittedWet()
        c.host?.ink?.onInkChanged()
    }

    /** The stroke [handle], which looks like [w], is ink from now on: its id, 0 when there is nothing of it. */
    private fun commit(handle: Long, w: WetStroke): Long {
        val steps = c.engineCall { NativeEngine.strokeSteps(handle) } ?: 1
        val id = c.engineCall { NativeEngine.strokeEnd(handle, d) } ?: 0L
        val ep = w.slot.engine
        if (id == 0L || ep == null) return 0L
        w.committed = true
        w.commitRevision = c.engineCall { NativeEngine.pageRevision(ep.handle) } ?: 0L
        d.copyInto(w.dirty)
        w.level = c.renderLevel
        committed += w
        // a line that has become a shape: undo gives the line back first
        c.applied(w.slot, d, steps, layer = w.layer, apart = true)
        return id
    }

    /** The figure is ink in a moment: its measures can still be read, and TalkBack says them. */
    private fun letFigureGo() {
        isFigure = false
        rest.stop()
        c.marks.letGo()
        if (!figure.isNone) c.host?.say(FigureWords.of(c.context.resources, figure))
    }

    private fun cancelStroke() {
        if (isFigure) c.marks.hide()
        isFigure = false
        if (stroke != 0L) {
            c.engineCall { NativeEngine.strokeCancel(stroke) }
            c.assists.cancelled()
        }
        stroke = 0L
        wet = null
        glides = false
        c.host?.ink?.onInkChanged()
    }

    /**
     * Undo right after a line has selected something: whoever wanted the line has it as ink, and nothing is
     * selected. Returns it, or null when nothing was selected like that, or something was done since.
     */
    fun returnLoop(): WetStroke? {
        val l = loop?.takeIf { holdsLoop } ?: return null
        loop = null
        c.selectionState.clear()
        val id = commit(l.stroke, l.ink)
        c.host?.ink?.onInkChanged()
        return if (id != 0L) l.ink else null
    }

    /** Something else was done, on the page [ps] or (null) anywhere: the line of the last catch cannot come back any more. */
    fun dropLoop(ps: PageSlot? = null) {
        val l = loop ?: return
        if (ps != null && l.ink.slot !== ps) return
        loop = null
        c.engineCall { NativeEngine.strokeCancel(l.stroke) }
        SharedPages.loopChanged(c.docId)
    }

    private fun finishLasso(ps: PageSlot, x: Float, y: Float, tap: Boolean) {
        if (ps.engine == null) queueLasso(ps, lasso.points, lasso.n, x, y, tap) else select(ps, lasso.points, lasso.n, x, y, tap)
        lasso.clear()
        c.host?.ink?.onInkChanged()
    }

    /** Selects with the lasso polygon [poly] (page pt, [count] points) ending at screen ([x], [y]). */
    private fun select(ps: PageSlot, poly: FloatArray, count: Int, x: Float, y: Float, tap: Boolean) {
        val ep = ps.engine ?: return
        SharedPages.dropPulls(c.docId)
        // the ink of a graph that is open again is selected as what it has become
        SharedPages.graphOn(c.docId, ps.id)?.let { graph ->
            val isRectangle = !tap && c.tools.lassoMode == LassoMode.RECTANGLE
            val last = count - 1
            val area = if (isRectangle) floatArrayOf(poly[0], poly[1], poly[2 * last], poly[1], poly[2 * last], poly[2 * last + 1], poly[0], poly[2 * last + 1]) else poly
            if (graph.guest?.touches(area, if (isRectangle) 4 else count, 6f * c.density / c.viewport.scale, isArea = true) == true) graph.makeWay()
        }
        val small = count < 3 || boundsDiagonal(poly, count) * c.viewport.scale < classifier.touchSlop * 2
        val n = if (tap || small) {
            c.engineCall { NativeEngine.selectAt(ep.handle, c.toPageX(ps, x), c.toPageY(ps, y), 6f * c.density / c.viewport.scale, NativeEngine.KIND_ALL, d) } ?: 0
        } else if (c.tools.lassoMode == LassoMode.RECTANGLE) {
            val sx = poly[0]; val sy = poly[1]
            val ex = poly[count * 2 - 2]; val ey = poly[count * 2 - 1]
            c.engineCall { NativeEngine.selectRect(ep.handle, min(sx, ex), min(sy, ey), max(sx, ex), max(sy, ey), NativeEngine.KIND_ALL, d) } ?: 0
        } else {
            c.engineCall { NativeEngine.selectLasso(ep.handle, poly.copyOf(count * 2), count, NativeEngine.KIND_ALL, d) } ?: 0
        }
        if (n > 0) c.selectionState.refresh(ps, changed = false)
        if (c.selectionState.slot == null && (tap || small)) handleTap(x, y)
    }

    /**
     * The pen has drawn a line around something and rests: selects what lies within [line] (page pt,
     * [count] points), and the stroke leaves neither ink nor a step; only undo can still bring it
     * back ([returnLoop]). From then on the pen holds the selection without having been lifted.
     * Returns the ink as it was seen last, or null when nothing lies within the line that it goes around, and the stroke
     * goes on. That is also so when it marks something on a graph that is being worked on.
     */
    fun encircle(line: FloatArray, count: Int): WetStroke? {
        val w = wet ?: return null
        val ps = w.slot
        val ep = ps.engine ?: return null
        val graph = SharedPages.graphOn(c.docId, ps.id)?.guest
        if (graph?.touches(line, count, 6f * c.density / c.viewport.scale, isArea = true) == true) return null
        SharedPages.dropPulls(c.docId)
        val n = c.engineCall { NativeEngine.selectLasso(ep.handle, line, count, NativeEngine.KIND_ALL, d) } ?: 0
        if (n > 0 && !goesAround(ep.handle, line)) {
            c.engineCall { NativeEngine.selectionClear(ep.handle, d) }
            return null
        }
        if (n > 0) c.selectionState.refresh(ps, changed = false)
        if (c.selectionState.slot !== ps) return null
        glides = false
        fetchWetInk(w, 0)
        dropLoop()
        if (isFigure) c.marks.hide()
        isFigure = false
        loop = Loop(stroke, w, c.graphSteps)
        stroke = 0L
        wet = null
        c.assists.cancelled()
        c.host?.ink?.onInkChanged()
        SharedPages.loopChanged(c.docId)
        op = Op.CATCH
        claimMoved = false
        claimSlop = hold.radius
        claimX = c.toScreenX(ps, lastPx)
        claimY = c.toScreenY(ps, lastPy)
        c.selectionState.beginDrag(SelectionGeometry.BODY, claimX, claimY)
        return w
    }

    /**
     * Whether the closed [line] has been drawn around what the [page] has selected in it, to get hold of that. One that has
     * only a mark in it, or that is tied to a figure in it (it touches it, or has the same middle), is a figure itself.
     */
    private fun goesAround(page: Long, line: FloatArray): Boolean {
        c.engineCall { NativeEngine.selectionBounds(page, d) }
        if (!PenLoop.isFilled(line, d)) return false
        val ids = c.engineCall { NativeEngine.selectionIds(page) } ?: return true
        val other = FigureRead()
        return ids.none { id ->
            other.read(c.engineCall { NativeEngine.figureState(page, id) }) && (
                isFigure && hypot(other.centreX - figure.centreX, other.centreY - figure.centreY) <= PenLoop.TIED_PT ||
                    c.engineCall { NativeEngine.figureLine(page, id) }?.let { PenLoop.meet(line, it) } == true
                )
        }
    }

    private fun boundsDiagonal(poly: FloatArray, count: Int): Float {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until count) {
            l = min(l, poly[2 * i]); r = max(r, poly[2 * i]); t = min(t, poly[2 * i + 1]); b = max(b, poly[2 * i + 1])
        }
        return hypot(r - l, b - t)
    }

    private fun textTap(ps: PageSlot, x: Float, y: Float) {
        val px = c.toPageX(ps, x)
        val py = c.toPageY(ps, y)
        c.requests.on(ps, text = true) { ep ->
            val id = c.engineCall { NativeEngine.elementHit(ep.handle, px, py, 4f / c.viewport.scale, NativeEngine.KIND_TEXT) } ?: 0L
            c.refreshBoxes(ps)
            when {
                id != 0L && c.pageText.isFrame(ps, id) -> c.pageText.editAt(ps, id, px, py)
                id != 0L -> c.textEditor.edit(ps, id)
                else -> c.textEditor.createAt(ps, ep, px, py, TextPayload(color = c.tools.pen.color, exactColor = !c.tools.adaptInk), centred = false)
            }
        }
    }

    override fun onDrawCancel(written: Boolean) {
        stopHold()
        when (op) {
            Op.STROKE -> if (written) endStroke(cutOff = true) else cancelStroke()
            Op.ERASE -> endErase(opSlot)
            Op.LASSO -> lasso.clear()
            Op.LASER -> c.laser.down = false
            Op.CATCH -> endCatch(cancelled = true)
            Op.PENDING -> {
                pending?.let {
                    it.cutOff = true
                    if (written) waiting += it
                }
                pending = null
            }
            else -> Unit
        }
        hoverVisible = false
        finishOp()
        c.host?.invalidateOverlay()
    }

    private fun finishOp() {
        op = Op.NONE
        opSlot = null
        c.setDrawing(false)
        c.setOverrideTool(null)
        c.letGo()
        if (waiting.isNotEmpty()) replayWaiting()
        linked?.let { c.scrollToPage(it.index, animate = true) }
        linked = null
    }

    /** Ends whatever is in progress (view detached, undo, document closing); what was written by now stays. */
    fun cancelActive() {
        classifier.cancel(SystemClock.uptimeMillis(), byApp = true)
        if (op != Op.NONE) onDrawCancel(false)
    }

    /** Takes back what the pen is writing on a page that is still loading; false when it does nothing like that. */
    fun takeBack(): Boolean {
        if (op != Op.PENDING) return false
        pending = null
        cancelActive()
        return true
    }

    /** A tile shows something new: finished ink that lies on it is not wet any more. */
    fun onTileReady() {
        if (committed.isEmpty()) return
        checkCommittedWet()
        c.host?.ink?.onInkChanged()
    }

    /**
     * Lets go of finished strokes once the tiles have all of them, what is out of view as well: the
     * tiles there may be from before, and one can be back in no time.
     */
    fun checkCommittedWet() {
        if (committed.isEmpty()) return
        if (committed.removeAll { it.slot.engine == null || isInTiles(it, c.renderLevel) || isInTiles(it, it.level) }) c.host?.ink?.onInkChanged()
    }

    /** One level that has all of [w] is enough: where the tiles of another one lack it, those are shown ([TilePieces]). */
    private fun isInTiles(w: WetStroke, level: Int): Boolean {
        val d = w.dirty
        return c.tiles.isCurrent(w.slot.slot, w.layer, level, d[0], d[1], d[2], d[3], w.slot.clipW, w.slot.clipH, w.commitRevision, range)
    }

    /** What is in view gets its tiles anyway: asks for those of finished strokes one has turned away from since. */
    fun requestTilesOutOfView() {
        for (i in committed.indices) {
            val w = committed[i]
            val d = w.dirty
            if (inView(w) && rect.left <= d[0] && rect.top <= d[1] && rect.right >= d[2] && rect.bottom >= d[3]) continue
            rect.set(d[0], d[1], d[2], d[3])
            c.renderer.requestTiles(w.slot, w.layer, w.level, rect, w.commitRevision)
        }
    }

    /** The part of the committed stroke [w] in view (page pt), into [rect]; false when there is none. */
    private fun inView(w: WetStroke): Boolean {
        rect.set(w.dirty[0], w.dirty[1], w.dirty[2], w.dirty[3])
        return c.renderer.cutToView(w.slot, rect)
    }

    /** Whether something of the finished stroke [w] is in view that the tiles there lack; [rect] is what is in view of it. */
    private fun isSeenWet(w: WetStroke): Boolean = inView(w) &&
        !c.tiles.isCurrent(w.slot.slot, w.layer, c.renderLevel, rect.left, rect.top, rect.right, rect.bottom, w.slot.clipW, w.slot.clipH, w.commitRevision, range)

    /**
     * Draws a finished stroke where the tiles do not have it yet. They arrive one by one, over
     * several frames when there are many, and ink on top of itself is darker. [plain]: into a layer
     * that is blended as a whole.
     */
    private fun drawCommitted(canvas: Canvas, w: WetStroke, plain: Boolean = false) {
        if (!isSeenWet(w)) return
        canvas.save()
        c.renderer.clipOutTiles(canvas, w.slot, w.layer, rect) { it.upTo >= w.commitRevision }
        if (plain) wetInk.drawPlain(canvas, w) else wetInk.draw(canvas, w)
        canvas.restore()
    }

    // ------------------------------------------------------------------ taps

    /** Handles a tap on links / replay elements / box elements. Returns true when consumed. */
    private fun handleTap(x: Float, y: Float): Boolean {
        val vp = c.viewport
        val ps = c.slotAt(vp.docX(x), vp.docY(y)) ?: return false
        val px = c.toPageX(ps, x)
        val py = c.toPageY(ps, y)
        ps.links?.firstOrNull { it.rect.contains(px, py) }?.let { link ->
            val uri = link.uri
            if (uri != null) {
                c.emit(EditorEvent.OpenUri(uri))
            } else if (link.targetPage != null) {
                val target = c.slots.firstOrNull { it.entity.pdfAsset == ps.entity.pdfAsset && it.entity.pdfPageIndex == link.targetPage }
                    ?: c.slots.getOrNull(link.targetPage)
                if (isBusy) linked = target else target?.let { c.scrollToPage(it.index, animate = true) }
            }
            return true
        }
        val ep = ps.engine ?: return false
        linkAt(ps, ep.handle, px, py)?.let { uri ->
            c.emit(EditorEvent.OpenUri(uri))
            return true
        }
        if (c.replay != null) {
            val id = c.engineCall { NativeEngine.elementHit(ep.handle, px, py, 6f / vp.scale, NativeEngine.KIND_ALL) } ?: 0L
            if (id != 0L) {
                val t = c.engineCall { NativeEngine.elementTime(ep.handle, id) } ?: 0L
                if (t > 0L) {
                    c.emit(EditorEvent.ReplaySeek(t))
                    return true
                }
            }
        }
        return false
    }

    /** The http(s)/mailto URL under page point ([px], [py]) in a text box or page text that is not being edited. */
    private fun linkAt(ps: PageSlot, page: Long, px: Float, py: Float): String? {
        val id = c.engineCall { NativeEngine.elementHit(page, px, py, 2f / c.viewport.scale, NativeEngine.KIND_TEXT) } ?: 0L
        if (id == 0L || id == c.textEditor.editingId) return null
        c.refreshBoxes(ps)
        val item = ps.boxes.firstOrNull { it.id == id } ?: return null
        val p = item.text ?: return null
        if (TextLinks.find(p.text).isEmpty()) return null
        val inv = FloatArray(6)
        if (!Affine.invert(item.m, inv)) return null
        val layout = c.boxPainter.layoutFor(item, p, item.element.w)
        return TextLinks.at(layout, p.text, Affine.mapX(inv, px, py) - p.padding, Affine.mapY(inv, px, py) - p.padding)
    }

    override fun onTap(x: Float, y: Float, stylus: Boolean) {
        if (c.textEditor.isEditing) {
            c.textEditor.finish()
            return
        }
        if (c.guests.onTapBeside(x, y)) return
        if (handleTap(x, y)) return
        if (c.readOnly) return
        val vp = c.viewport
        val ps = c.slotAt(vp.docX(x), vp.docY(y))
        val isClosing = c.selectionState.slot != null
        if (isClosing) c.selectionState.clear()
        if (ps != null && c.tools.active != Tool.TEXT && tapFigure(ps, x, y)) return
        if (isClosing) return
        if (ps == null) return c.graphDesk.finished.tapped(null, x, y)
        if (c.tools.active == Tool.TEXT) {
            textTap(ps, x, y)
            return
        }
        // a finger tap on an image or text box selects it
        val px = c.toPageX(ps, x)
        val py = c.toPageY(ps, y)
        c.requests.on(ps) { ep ->
            val id = c.engineCall { NativeEngine.elementHit(ep.handle, px, py, 2f / vp.scale, NativeEngine.KIND_IMAGE or NativeEngine.KIND_TEXT) } ?: 0L
            if (id != 0L) c.selectById(ps, id) else c.graphDesk.finished.tapped(ps, x, y)
        }
    }

    /** A tap on the line of a figure selects it, with its handles. What lies right under the finger comes first. */
    private fun tapFigure(ps: PageSlot, x: Float, y: Float): Boolean {
        val id = figureTapped(ps, x, y)
        if (id == 0L) return false
        c.selectById(ps, id)
        return c.selectionState.slot === ps
    }

    /** The figure that is meant by a tap of a finger at ([x], [y]) (px), 0 when there is none or something else is meant. */
    private fun figureTapped(ps: PageSlot, x: Float, y: Float): Long {
        val ep = ps.engine ?: return 0L
        if (ep.readOnly || c.graphDesk.finished.isAt(ps, x, y)) return 0L
        val exact = c.figureAt(ps, x, y, FINGER_ON_LINE_DP)
        if (exact != 0L) return exact
        val id = c.figureAt(ps, x, y, FINGER_ON_FIGURE_DP)
        if (id == 0L) return 0L
        val other = c.engineCall { NativeEngine.elementHit(ep.handle, c.toPageX(ps, x), c.toPageY(ps, y), 2f / c.viewport.scale, NativeEngine.KIND_IMAGE or NativeEngine.KIND_TEXT) } ?: 0L
        return if (other == 0L) id else 0L
    }

    override fun onDoubleTap(x: Float, y: Float) {
        c.guests.onDoubleTap()
        val vp = c.viewport
        val ps = c.slotAt(vp.docX(x), vp.docY(y))
        val ep = ps?.engine
        if (ps != null && ep != null && !c.readOnly) {
            val id = c.engineCall { NativeEngine.elementHit(ep.handle, c.toPageX(ps, x), c.toPageY(ps, y), 2f / vp.scale, NativeEngine.KIND_TEXT) } ?: 0L
            if (id != 0L) {
                c.selectionState.clear()
                c.refreshBoxes(ps)
                if (c.pageText.isFrame(ps, id)) c.pageText.editAt(ps, id, c.toPageX(ps, x), c.toPageY(ps, y)) else c.textEditor.edit(ps, id)
                return
            }
        }
        // the first of the two may have selected something
        c.selectionState.clear()
        if (vp.zoom < 1.5f) {
            c.glideTo(vp.clampScale(vp.baseScale * 2f), vp.docX(x), vp.docY(y), x, y)
        } else {
            c.zoomToFit(animate = true)
        }
    }

    override fun onLongPress(x: Float, y: Float, onClaim: Boolean) {
        if (c.readOnly) return
        c.feel(Tick.LONG_PRESS)
        c.emit(EditorEvent.ContextMenu(Offset(x, y), onClaim || c.selectionState.hit(x, y) != SelectionGeometry.NONE))
    }

    override fun onMultiFingerTap(fingers: Int) {
        if (c.readOnly || fingers !in 2..3) return
        c.feel(Tick.SNAP)
        if (fingers == 2) c.undo() else c.redo()
    }

    // ------------------------------------------------------------------ pan / zoom

    /** The finger caught the page while it moved. */
    private var caught = false
    private val lock = DragLock(c.viewport)

    /** The speed (px/s) of the fingers that push the page together, when the first of them was lifted. */
    private val liftSpeed = FloatArray(2)
    private var liftedAt = 0L

    override fun onTouch(): Boolean {
        pull.land()
        if (!c.animator.isSeenMoving) return false
        c.animator.hold()
        c.host?.invalidatePages()
        caught = true
        return true
    }

    override fun onPanBegin() {
        val wasMoving = caught || c.animator.isRunning
        // GestureClassifier enters PAN before calling here for a one-finger drag; a stylus pan or a
        // second finger arrives in another state
        pull.begin(finger = classifier.state == GestureClassifier.State.PAN, wasMoving = wasMoving)
        c.stayHere()
        if (!caught) c.animator.hold()
        caught = false
        isGesturing = true
        rawScale = c.viewport.scale
        liftedAt = 0L
        lock.begin(classifier.wayX, classifier.wayY)
    }

    override fun onPanZoom(dx: Float, dy: Float, scale: Float, focusX: Float, focusY: Float) {
        val vp = c.viewport
        if (scale != 1f) {
            isPinching = true
            lock.release()
            rawScale *= scale
            vp.zoomTo(vp.resistScale(rawScale), focusX, focusY)
        }
        lock.move(dx, dy)
        vp.panBy(if (lock.holdsX) 0f else dx, if (lock.holdsY) 0f else dy)
        pull.move(dx, dy, single = !isPinching && classifier.state == GestureClassifier.State.PAN)
        lastFocusX = focusX
        lastFocusY = focusY
        c.onViewportChanged()
    }

    private var lastFocusX = 0f
    private var lastFocusY = 0f

    override fun onPanLift(timeMs: Long) {
        if (isPinching) return
        liftSpeed.fill(0f)
        var n = 0
        classifier.forEachPointer { id ->
            velocityProvider?.invoke(id)?.let { v ->
                liftSpeed[0] += v[0]
                liftSpeed[1] += v[1]
                n++
            }
        }
        if (n == 0) return
        liftSpeed[0] /= n
        liftSpeed[1] /= n
        liftedAt = timeMs
    }

    override fun onPanEnd(fling: Boolean) {
        val wasPinching = isPinching
        isGesturing = false
        isPinching = false
        val vp = c.viewport
        if (pull.end(release = fling)) {
            // a page is being added: the view stays and then glides to it
            c.animator.stop()
            c.onViewportSettled()
            return
        }
        when {
            vp.scale < vp.minScale || vp.scale > vp.maxScale -> c.animator.springBack(lastFocusX, lastFocusY)
            // almost the width of the window is meant to be the width of the window
            wasPinching && !vp.layout.infinite && vp.zoom in FIT_RANGE -> c.glideToFit(lastFocusX, lastFocusY)
            fling && !wasPinching -> {
                // Fingers that pushed together are lifted one after the other, and none is still pushing then.
                val together = liftedAt > 0L && (event?.eventTime ?: 0L) - liftedAt < LIFT_TOGETHER_MS
                val v = if (together) liftSpeed else velocityProvider?.invoke(classifier.liftedId)
                c.animator.fling(if (v == null || lock.holdsX) 0f else v[0], if (v == null || lock.holdsY) 0f else v[1])
            }
            c.animator.isBetweenPages() -> c.animator.fling(0f, 0f)
        }
        c.onMoveBegun()
    }

    /** Mouse wheel / touchpad scroll. */
    fun scroll(dx: Float, dy: Float, zoomFactor: Float, fx: Float, fy: Float) {
        val vp = c.viewport
        c.animator.stop()
        if (zoomFactor != 1f) vp.zoomTo(vp.clampScale(vp.scale * zoomFactor), fx, fy)
        vp.panBy(dx, dy)
        vp.clampNow()
        c.onViewportChanged()
        c.onViewportSettled()
    }

    // ------------------------------------------------------------------ hover

    /** The pen hovers at ([x], [y]): the canvas is drawn again only when that changes a cursor one can see. */
    fun hover(x: Float, y: Float, kind: PointerKind, button: Boolean) {
        classifier.hover(SystemClock.uptimeMillis())
        c.knobs.onPenNear()
        val tool = c.toolFor(kind, button)
        val visible = tool == Tool.PEN || tool == Tool.HIGHLIGHTER || tool == Tool.ERASER || tool == Tool.SHAPE
        if (visible == hoverVisible) {
            if (!visible || tool == hoverTool && hypot(x - hoverX, y - hoverY) < HOVER_STEP_PX) return
        }
        hoverX = x
        hoverY = y
        hoverTool = tool
        hoverVisible = visible
        c.host?.ink?.onInkChanged()
    }

    fun hoverExit() {
        classifier.hoverExit()
        if (!hoverVisible) return
        hoverVisible = false
        c.host?.ink?.onInkChanged()
    }

    // ------------------------------------------------------------------ overlay drawing

    /** True while something above the page changes with time and not only with input. */
    fun overlayAnimating(): Boolean = c.laser.size > 0 || c.flashes.isNotEmpty() || glides || c.marks.isRunning || sign.isRunning

    /** The next frame shows what changes with time as it is at [now] (uptime ms), and no more of what has faded out by then. */
    fun animate(now: Long) {
        c.laser.expire(now, LASER_FADE_MS)
        if (glides) {
            glideNow = max(glideStart, now)
            // the shape itself comes with the samples it was fed
            if (now - glideStart >= GLIDE_MS) glides = false
        }
        c.marks.animate(now)
        sign.animate(now)
        if (c.flashes.isEmpty()) {
            c.host?.ink?.onInkChanged()
            return
        }
        // what a move brings into the window lights up when the eye has arrived
        if (!c.animator.isSeenMoving) for (f in c.flashes) if (f.startMs == 0L) f.startMs = now
        c.flashes.removeAll { it.startMs != 0L && now - it.startMs > if (it.quiet) PULSE_MS else FLASH_MS }
        c.host?.invalidateOverlay()
    }

    /** The overlay, with all that [drawInk] draws ([ink]) unless that is drawn elsewhere ([InkStage]). */
    fun drawOverlay(canvas: Canvas, ink: Boolean) {
        if (ink) {
            drawWetStrokes(canvas)
            drawLasso(canvas)
        }
        drawFlashes(canvas)
        if (ink) {
            drawLaser(canvas)
            drawCursor(canvas)
            sign.draw(canvas)
        }
    }

    /** The overlay shows something that lies above wet ink. */
    val drawsAboveInk: Boolean get() = c.flashes.isNotEmpty() || pull.isDrawnAbove

    /** The part of the canvas view (px) that [drawInk] and [PageGuests.drawWithInk] paint on now, into [out]; false when there is nothing to draw. */
    fun inkArea(out: Rect): Boolean {
        updateWetInk()
        inkPx.setEmpty()
        for (i in committed.indices) if (isSeenWet(committed[i])) wetInk.cover(committed[i], inkPx)
        wet?.let { wetInk.cover(it, inkPx) }
        coverRest(inkPx)
        c.guests.coverWithInk(inkPx)
        inkPx.roundOut(out)
        return !out.isEmpty
    }

    /** Adds to [out] what [drawInk] paints on beside the strokes of a page that is open. */
    private fun coverRest(out: RectF) {
        for (i in waiting.indices) wetInk.cover(waiting[i], out)
        pending?.let { wetInk.cover(it, out) }
        if (op == Op.LASSO) opSlot?.let { lasso.cover(it, out) }
        coverLaser(out)
        sign.cover(out)
        c.marks.cover(out)
        if (cursorShown) {
            val r = cursorRadius() + c.density
            out.union(hoverX - r, hoverY - r, hoverX + r, hoverY + r)
        }
    }

    /** Whether [covered] says no for all that is drawn in the [inkArea], stroke by stroke. */
    fun isInkFree(covered: Covered): Boolean {
        for (i in committed.indices) if (isSeenWet(committed[i]) && !wetInk.isFree(committed[i], covered)) return false
        wet?.let { if (!wetInk.isFree(it, covered)) return false }
        inkPx.setEmpty()
        coverRest(inkPx)
        if (!inkPx.isEmpty && covered.over(inkPx.left, inkPx.top, inkPx.right, inkPx.bottom)) return false
        return c.guests.isInkFree(covered)
    }

    /**
     * Draws the ink that is not in the tiles yet, and what follows the pen without being ink: the
     * lasso, the laser, the cursor, what a figure says in the hand. With [withPage] highlighters bring the page along that they lie on:
     * into a layer, where there is nothing they could mix with.
     */
    fun drawInk(canvas: Canvas, withPage: Boolean = false) {
        drawWetHighlighters(canvas, withPage)
        drawWetStrokes(canvas)
        drawLasso(canvas)
        drawLaser(canvas)
        drawCursor(canvas)
        sign.draw(canvas)
        c.marks.draw(canvas)
    }

    private fun drawLasso(canvas: Canvas) {
        if (op == Op.LASSO) opSlot?.let { lasso.draw(canvas, it) }
    }

    /** The part of [drawInk] that lies under the ink of the page, and is drawn before anything above the page. */
    fun drawWetHighlighters(canvas: Canvas, withPage: Boolean = false) {
        updateWetInk()
        marked.clear()
        for (i in committed.indices) committed[i].let { if (it.highlighter && it.slot !in marked && isSeenWet(it)) marked += it.slot }
        wet?.let { if (it.highlighter && !it.isEmpty && it.slot !in marked) marked += it.slot }
        for (i in marked.indices) drawWetHighlighters(canvas, marked[i], withPage)
        marked.clear()
    }

    private fun drawWetHighlighters(canvas: Canvas, ps: PageSlot, withPage: Boolean) {
        markedArea.setEmpty()
        var n = 0
        forEachWetHighlighter(ps) { w ->
            wetInk.area(w, markedArea)
            n++
        }
        // alone on the ground it needs nothing of the page under it
        if (withPage || n > 1 || c.renderer.isMarked(ps, markedArea)) {
            c.renderer.drawWithWetHighlighters(canvas, ps, markedArea)
        } else {
            forEachWetHighlighter(ps) { w -> if (w === wet) wetInk.draw(canvas, w) else drawCommitted(canvas, w) }
        }
    }

    /** Draws the highlighters of [ps] that are not in the tiles yet into the layer of those that are. */
    fun drawAmongHighlighters(canvas: Canvas, ps: PageSlot) = forEachWetHighlighter(ps) { w ->
        if (w === wet) wetInk.drawPlain(canvas, w) else drawCommitted(canvas, w, plain = true)
    }

    private inline fun forEachWetHighlighter(ps: PageSlot, act: (WetStroke) -> Unit) {
        for (i in committed.indices) committed[i].let { if (it.highlighter && it.slot === ps && isSeenWet(it)) act(it) }
        wet?.let { if (it.highlighter && it.slot === ps && !it.isEmpty) act(it) }
    }

    /** True while a highlighter that is not in the tiles yet may show a part of the page with it. */
    val showsPage: Boolean get() = wet?.highlighter == true || committed.any { it.highlighter }

    /** The part of [drawInk] that lies above the ink of the page. */
    private fun drawWetStrokes(canvas: Canvas) {
        updateWetInk()
        for (i in committed.indices) if (!committed[i].highlighter) drawCommitted(canvas, committed[i])
        for (i in waiting.indices) wetInk.draw(canvas, waiting[i])
        pending?.let { wetInk.draw(canvas, it) }
        wet?.let { if (!it.highlighter) wetInk.draw(canvas, it) }
    }

    private val cursorShown: Boolean get() = hoverVisible && op != Op.STROKE && op != Op.CATCH

    private fun cursorRadius(): Float {
        val t = c.tools
        val s = c.viewport.scale
        val dp = c.density
        return when (hoverTool) {
            Tool.ERASER -> max(t.eraserRadius * s, 3f * dp)
            Tool.HIGHLIGHTER -> max(t.highlighterWidth * s / 2f, 2f * dp)
            else -> max(t.pen.width * s / 2f, 1.5f * dp)
        }
    }

    /** Draws where a hovering pen would write or erase. */
    private fun drawCursor(canvas: Canvas) {
        if (!cursorShown) return
        val dp = c.density
        val r = cursorRadius()
        val t = c.tools
        when (hoverTool) {
            Tool.ERASER -> {
                val page = c.slotAt(c.viewport.docX(hoverX), c.viewport.docY(hoverY))
                cursor.color = if (page != null) c.colors.inkOn(page.ground.overall) else c.colors.ink
                cursor.strokeWidth = 1f * dp
                cursorFill.color = cursor.color
                cursorFill.alpha = 24
                canvas.drawCircle(hoverX, hoverY, r, cursorFill)
                canvas.drawCircle(hoverX, hoverY, r, cursor)
            }
            Tool.HIGHLIGHTER -> {
                cursorFill.color = t.highlighterColor
                cursorFill.alpha = 140
                canvas.drawCircle(hoverX, hoverY, r, cursorFill)
            }
            else -> {
                cursorFill.color = penColorAt(hoverX, hoverY)
                cursorFill.alpha = 200
                canvas.drawCircle(hoverX, hoverY, r, cursorFill)
            }
        }
    }

    /** The colour ink of the current pen would have at a screen point. */
    private fun penColorAt(x: Float, y: Float): Int {
        val pen = c.tools.pen.color
        val ps = c.slotNear(c.viewport.docX(x), c.viewport.docY(y)) ?: return pen
        val px = c.toPageX(ps, x)
        val py = c.toPageY(ps, y)
        tone.set(ps.ground, pen, !c.tools.adaptInk, px, py, px, py)
        return tone.argb
    }

    /** Adds what [drawLaser] paints on (px) to [area]. */
    private fun coverLaser(area: RectF) {
        val laser = c.laser
        if (laser.size == 0 && !laser.down) return
        val vp = c.viewport
        if (c.tools.laserMode == LaserMode.DOT) {
            val x = vp.screenX(laser.lastX)
            val y = vp.screenY(laser.lastY)
            val r = LASER_DOT_DP * c.density
            area.union(x - r, y - r, x + r, y + r)
            return
        }
        if (laser.size < 2) return
        val r = LASER_GLOW_DP / 2 * c.density
        for (k in 0 until laser.size) {
            val i = laser.at(k)
            val x = vp.screenX(laser.xs[i])
            val y = vp.screenY(laser.ys[i])
            area.union(x - r, y - r, x + r, y + r)
        }
    }

    private fun drawLaser(canvas: Canvas) {
        val laser = c.laser
        if (laser.size == 0 && !laser.down) return
        val now = AnimationUtils.currentAnimationTimeMillis()
        val vp = c.viewport
        val dp = c.density
        val color = c.tools.laserColor
        if (c.tools.laserMode == LaserMode.DOT) {
            val age = if (laser.down) 0L else now - laser.upTime
            val a = (1f - age / LASER_FADE_MS.toFloat()).coerceIn(0f, 1f)
            if (a <= 0f) return
            val x = vp.screenX(laser.lastX)
            val y = vp.screenY(laser.lastY)
            cursorFill.color = color
            cursorFill.alpha = (70 * a).toInt()
            canvas.drawCircle(x, y, LASER_DOT_DP * dp, cursorFill)
            cursorFill.alpha = (255 * a).toInt()
            canvas.drawCircle(x, y, 5f * dp, cursorFill)
            return
        }
        if (laser.size < 2) return
        laserGlow.color = color
        laserGlow.strokeWidth = LASER_GLOW_DP * dp
        laserCore.color = color
        laserCore.strokeWidth = 3.5f * dp
        for (k in 1 until laser.size) {
            val i0 = laser.at(k - 1)
            val i1 = laser.at(k)
            val age = now - laser.ts[i1]
            val a = (1f - age / LASER_FADE_MS.toFloat()).coerceIn(0f, 1f)
            if (a <= 0f) continue
            val x0 = vp.screenX(laser.xs[i0]); val y0 = vp.screenY(laser.ys[i0])
            val x1 = vp.screenX(laser.xs[i1]); val y1 = vp.screenY(laser.ys[i1])
            laserGlow.alpha = (60 * a).toInt()
            canvas.drawLine(x0, y0, x1, y1, laserGlow)
            laserCore.alpha = (255 * a).toInt()
            canvas.drawLine(x0, y0, x1, y1, laserCore)
        }
    }

    private fun drawFlashes(canvas: Canvas) {
        if (c.flashes.isEmpty()) return
        val now = AnimationUtils.currentAnimationTimeMillis()
        val moves = c.motionAllowed()
        for (f in c.flashes) {
            if (f.startMs == 0L) continue
            val ps = c.slot(f.pageId) ?: continue
            val a = (if (f.quiet) PULSE_ALPHA else 1f) * if (moves) glow(now - f.startMs, f.quiet) else 1f
            flashPaint.color = c.colors.flash
            flashPaint.alpha = (((c.colors.flash ushr 24) and 0xFF) * a).toInt().coerceIn(0, 255)
            for (r in f.rects) {
                rect.set(c.toScreenX(ps, r.left) - 3f, c.toScreenY(ps, r.top) - 3f, c.toScreenX(ps, r.right) + 3f, c.toScreenY(ps, r.bottom) + 3f)
                canvas.drawRoundRect(rect, 4f * c.density, 4f * c.density, flashPaint)
            }
        }
    }

    /** How bright a flash is [ms] after it lit up: it is there quickly, dips once and goes; a [quiet] one only comes and goes. */
    private fun glow(ms: Long, quiet: Boolean): Float {
        if (quiet) return sin(Math.PI.toFloat() * (ms / PULSE_MS.toFloat()).coerceIn(0f, 1f))
        val come = (ms / FLASH_IN_MS).coerceIn(0f, 1f)
        val dip = ((ms - FLASH_IN_MS) / FLASH_DIP_MS).coerceIn(0f, 1f)
        val go = ((ms - FLASH_IN_MS - FLASH_DIP_MS) / (FLASH_MS - FLASH_IN_MS - FLASH_DIP_MS)).coerceIn(0f, 1f)
        return come * (1f - FLASH_DIP * (1f - cos(2f * Math.PI.toFloat() * dip)) / 2f) * (1f - go * go)
    }

    companion object {
        const val LASER_FADE_MS = 700L

        /** How long a line takes to its shape. */
        const val GLIDE_MS = 170f

        /** So near its line a figure is meant by a pen or a finger that rests, and by a finger that taps it although something else lies there. */
        private const val PEN_ON_FIGURE_DP = 8f
        private const val FINGER_ON_FIGURE_DP = 14f
        private const val FINGER_ON_LINE_DP = 5f

        /** A pen leans to a side when its upper end is this much of its length to that side of the tip. */
        private const val LEANS = 0.15f

        /** A pen that goes no farther than this while it does so still rests. */
        private const val GLIDE_REST_DP = 3f

        /** How long a search hit is lit, and how long what an undo changed out of sight. */
        const val FLASH_MS = 1200L
        const val PULSE_MS = 500L
        private const val PULSE_ALPHA = 0.6f
        private const val FLASH_IN_MS = 120f
        private const val FLASH_DIP_MS = 480f
        private const val FLASH_DIP = 0.4f

        /** A pinch that ends this close to fit width ends at it. */
        private val FIT_RANGE = ViewportAnimator.FIT_FROM..1.03f

        /** Fingers lifted within this time let go of the page together. */
        private const val LIFT_TOGETHER_MS = 100L

        /** The soft light around the laser: the radius of the dot, the width of the trail. */
        private const val LASER_DOT_DP = 14f
        private const val LASER_GLOW_DP = 12f

        /** Shorter ways of a hovering pen are not seen. */
        const val HOVER_STEP_PX = 0.5f

        /** A contact that is broader than this (mm) is no fingertip. */
        private const val HAND_MM = 14f

        /** So many samples of the eraser go to the engine at once. */
        private const val ERASE_SAMPLES = 64
    }
}

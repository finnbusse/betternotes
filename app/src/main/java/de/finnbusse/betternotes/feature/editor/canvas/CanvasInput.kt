package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.input.motionprediction.MotionEventPredictor
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.LaserMode
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.ShapeKind
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.render.GroundPainter
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkTone
import de.finnbusse.betternotes.feature.editor.render.TextLinks
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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

    private enum class Op { NONE, STROKE, ERASE, LASSO, LASER, TEXT, TAP, PENDING }

    /**
     * A gesture that began on a page whose engine page is still being opened (a jump far into a
     * long notebook, a fast fling). Its samples (page pt) are kept and replayed into the engine
     * as soon as the page is ready, so no input is lost; until then [path] shows it as wet ink.
     */
    private class PendingGesture(val slot: PageSlot, val tool: Tool, val kind: PointerKind, val argb: Int, val width: Float, val highlighter: Boolean) {
        /** Samples `[x, y, pressure, tilt, dtMs]` in page pt. */
        var samples = FloatArray(5 * 64)
        var n = 0
        val path = Path()
        var tap = false
        var endX = 0f
        var endY = 0f

        fun add(x: Float, y: Float, p: Float, tilt: Float, dt: Float) {
            if (samples.size < (n + 1) * 5) samples = samples.copyOf(samples.size * 2)
            val o = n * 5
            samples[o] = x; samples[o + 1] = y; samples[o + 2] = p; samples[o + 3] = tilt; samples[o + 4] = dt
            if (n == 0) { path.moveTo(x, y); path.lineTo(x + 0.01f, y) } else path.lineTo(x, y)
            n++
        }
    }

    /** The live gesture while [op] is [Op.PENDING]. */
    private var pending: PendingGesture? = null

    /** Finished gestures whose page is still loading, in input order. */
    private val waiting = ArrayList<PendingGesture>()
    private val pendingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    private var op = Op.NONE
    private var opSlot: PageSlot? = null
    private var opTool = Tool.PEN
    private var downTime = 0L
    private var stylusButton = false

    // stroke
    private var stroke = 0L
    private var wet: WetStroke? = null
    private val committed = ArrayList<WetStroke>()
    private var shapeFixed = 0
    private var shapeSet = false
    private var autoShape = false
    private var holdEnabled = false
    private val hold = HoldDetector()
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

    // lasso (page coords)
    private var lasso = FloatArray(256)
    private var lassoN = 0
    private val lassoPath = Path()
    private var antsPhase = 0f

    // gestures
    var isGesturing = false
        private set
    var isPinching = false
        private set
    private var rawScale = 1f
    private var claimMoved = false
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

    private val wetPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pencil = WetPencil()
    private val layerPaint = Paint()
    private val parts = GroundPainter()
    private val tone = InkTone()
    private val cursor = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ants = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val laserGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val laserCore = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = android.graphics.RectF()

    private val holdCheck = Runnable { checkHold() }

    /** Time of the last press that closed a menu, see [onPressTaken]. */
    private var takenPress = -1L

    /** The stroke in progress began by closing something: if it ends as a tap, it leaves no ink. */
    private var closing = false

    val isBusy: Boolean get() = op != Op.NONE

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
        takenPress = timeMs
    }

    fun setStylusButton(pressed: Boolean) {
        stylusButton = pressed
    }

    /** Before the gesture is acted on, so the split view can make this pane the active one first (no allocation). */
    override fun onCommit() {
        c.onEngaged?.invoke()
    }

    // ------------------------------------------------------------------ claims (selection handles)

    override fun onClaim(x: Float, y: Float, stylus: Boolean): Boolean {
        if (c.readOnly) return false
        val sel = c.selectionState
        if (sel.slot == null) return false
        val tool = if (stylus) c.toolFor(PointerKind.STYLUS, stylusButton) else c.tools.active
        if (stylus && tool == Tool.ERASER) return false
        val h = sel.hit(x, y)
        if (h == SelectionGeometry.NONE) return false
        claimMoved = false
        claimX = x
        claimY = y
        sel.beginDrag(h, x, y)
        return true
    }

    override fun onClaimMove(x: Float, y: Float) {
        if (!claimMoved && hypot(x - claimX, y - claimY) > classifier.touchSlop) claimMoved = true
        if (claimMoved) c.selectionState.drag(x, y)
    }

    override fun onClaimEnd(x: Float, y: Float, cancelled: Boolean) {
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
    }

    // ------------------------------------------------------------------ drawing tools

    override fun onDrawBegin(pointerId: Int, kind: PointerKind, x: Float, y: Float, timeMs: Long) {
        val e = event
        downTime = e?.eventTime ?: timeMs
        if (kind == PointerKind.STYLUS || kind == PointerKind.ERASER) noteStylus()
        val tool = c.toolFor(kind, stylusButton)
        c.setOverrideTool(if (tool != c.tools.active) tool else null)
        opTool = tool
        startX = x
        startY = y
        closing = downTime == takenPress || c.selectionState.slot != null || c.textEditor.isEditing
        c.textEditor.finish()
        val vp = c.viewport
        val docX = vp.docX(x)
        val docY = vp.docY(y)
        val ps = c.slotAt(docX, docY)
        if (tool == Tool.LASER) {
            op = Op.LASER
            c.laser.down = true
            c.laser.add(docX, docY, System.currentTimeMillis())
            c.requestFrame()
            return
        }
        if (ps == null) {
            op = Op.TAP
            opSlot = null
            return
        }
        opSlot = ps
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
                lassoN = 0
                addLasso(px, py)
                c.setDrawing(true)
                c.requestFrame()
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
        val t = c.tools
        val mask = if (t.eraserHighlighterOnly) NativeEngine.KIND_HIGHLIGHT else NativeEngine.KIND_STROKE or NativeEngine.KIND_HIGHLIGHT
        val mode = if (t.eraserMode == EraserMode.PIXEL) NativeEngine.ERASE_PIXEL else NativeEngine.ERASE_STROKE
        erase = c.engineCall { NativeEngine.eraseBegin(page, mode, t.eraserRadius, mask) } ?: 0L
        if (erase == 0L) { op = Op.TAP; return }
        op = Op.ERASE
        eraseDirty.fill(Float.NaN)
        xy[0] = px; xy[1] = py
        eraseMove(ps, 1)
        c.setDrawing(true)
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
        c.host?.invalidateOverlay()
    }

    /** True while buffered input waits for [ps] (the page must not be released). */
    fun holdsPage(ps: PageSlot): Boolean = pending?.slot === ps || waiting.any { it.slot === ps }

    /** The engine page of [ps] is open: replays buffered gestures and continues a live one. */
    fun onPageReady(ps: PageSlot) {
        if (ps.engine == null) return
        replayWaiting()
        val p = pending
        if (op == Op.PENDING && p != null && p.slot === ps && waiting.none { it.slot === ps }) {
            pending = null
            resume(p)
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
        for (p in waiting.toList()) if (p.slot.engine == null) open(p.slot)
        waiting.removeAll { it.slot.engine == null }
        replayWaiting()
        waiting.clear()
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
                c.engineCall { NativeEngine.strokeSetShape(stroke, shapeFixed) }
            }
        }
        var i = 1
        while (i < p.n) {
            val k = minOf(64, p.n - i)
            if (pts.size < k * 5) pts = FloatArray(k * 5)
            s.copyInto(pts, 0, i * 5, (i + k) * 5)
            val last = (k - 1) * 5
            lastPx = pts[last]; lastPy = pts[last + 1]; lastPressure = pts[last + 2]; lastTilt = pts[last + 3]; lastDt = pts[last + 4]
            feedStroke(k, 0)
            i += k
        }
    }

    /** Replays a whole buffered gesture that ended before its page was ready. */
    private fun replayFinished(p: PendingGesture) {
        val savedOp = op
        val savedSlot = opSlot
        val savedTool = opTool
        val savedHold = holdEnabled
        val ps = p.slot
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
                resume(p)
                if (op == Op.STROKE) endStroke()
            }
        }
        op = savedOp
        opSlot = savedSlot
        opTool = savedTool
        holdEnabled = savedHold
        if (savedOp == Op.NONE || savedOp == Op.TAP) c.setDrawing(false)
        c.host?.invalidateOverlay()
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
        wet = WetStroke(ps, color, tool == Tool.HIGHLIGHTER, brush == NativeEngine.BRUSH_PENCIL, exact)
        shapeFixed = if (tool == Tool.SHAPE) shapeConst(t.shapeKind) else 0
        autoShape = tool == Tool.SHAPE && t.shapeKind == ShapeKind.AUTO
        shapeSet = false
        holdEnabled = tool == Tool.PEN && t.holdToShape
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
        feedStroke(1, 0)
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

    private fun tiltOf(e: MotionEvent, idx: Int, h: Int): Float =
        if (h < 0) e.getAxisValue(MotionEvent.AXIS_TILT, idx) else e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, idx, h)

    override fun onDrawMove(pointerId: Int, x: Float, y: Float, timeMs: Long) {
        val e = event ?: return
        val idx = e.findPointerIndex(pointerId)
        if (idx < 0) return
        when (op) {
            Op.STROKE -> {
                val ps = opSlot ?: return
                val n = collect(e, idx, ps)
                val m = predicted(e, pointerId, ps)
                feedStroke(n, m)
                if (holdEnabled) {
                    for (h in 0 until e.historySize) hold.add(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), e.getHistoricalEventTime(h))
                    hold.add(x, y, e.eventTime)
                    c.host?.removeCallbacks(holdCheck)
                    c.host?.postDelayed(holdCheck, hold.holdMs + 10)
                    if (hold.check(e.eventTime)) snapHold()
                }
                if (shapeFixed != 0 && !shapeSet && hypot(x - startX, y - startY) > classifier.touchSlop / 2) {
                    shapeSet = true
                    c.engineCall { NativeEngine.strokeSetShape(stroke, shapeFixed) }
                    repeatLast()
                }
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
                for (h in 0 until e.historySize) addLasso(c.toPageX(ps, e.getHistoricalX(idx, h)), c.toPageY(ps, e.getHistoricalY(idx, h)))
                addLasso(c.toPageX(ps, x), c.toPageY(ps, y))
                c.host?.invalidateOverlay()
            }
            Op.LASER -> {
                val vp = c.viewport
                c.laser.add(vp.docX(x), vp.docY(y), System.currentTimeMillis())
                c.requestFrame()
            }
            Op.PENDING -> {
                val p = pending ?: return
                val ps = p.slot
                for (h in 0 until e.historySize) {
                    p.add(c.toPageX(ps, e.getHistoricalX(idx, h)), c.toPageY(ps, e.getHistoricalY(idx, h)),
                        pressureOf(e, idx, h), tiltOf(e, idx, h), (e.getHistoricalEventTime(h) - downTime).toFloat())
                }
                p.add(c.toPageX(ps, x), c.toPageY(ps, y), pressureOf(e, idx, -1), tiltOf(e, idx, -1), (e.eventTime - downTime).toFloat())
                hoverX = x; hoverY = y
                c.host?.invalidateOverlay()
            }
            else -> Unit
        }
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

    private fun predicted(e: MotionEvent, pointerId: Int, ps: PageSlot): Int {
        val predictor = predictor ?: return 0
        if (!c.settings.motionPrediction) return 0
        val p = predictor.predict() ?: return 0
        var m = 0
        try {
            val idx = p.findPointerIndex(pointerId).takeIf { it >= 0 } ?: 0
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

    private fun feedStroke(n: Int, m: Int) {
        val w = wet ?: return
        val delta = c.engineCall { NativeEngine.strokeAdd(stroke, pts, n, if (m > 0) pred else null, m) } ?: return
        w.apply(delta)
        if (w.pencil) c.engineCall { NativeEngine.strokeColor(stroke) }?.let { w.argb = it }
        c.host?.invalidateOverlay()
    }

    /** Feeds the last sample again (to fetch geometry after a mode switch). */
    private fun repeatLast() {
        pts[0] = lastPx; pts[1] = lastPy; pts[2] = lastPressure; pts[3] = lastTilt; pts[4] = lastDt
        feedStroke(1, 0)
    }

    private fun checkHold() {
        if (op != Op.STROKE || !holdEnabled) return
        if (hold.check(SystemClock.uptimeMillis())) snapHold()
    }

    private fun snapHold() {
        val shape = c.engineCall { NativeEngine.strokeSnapShape(stroke, NativeEngine.SHAPE_MASK_ALL) } ?: NativeEngine.SHAPE_NONE
        if (shape != NativeEngine.SHAPE_NONE) {
            c.haptic()
            repeatLast()
        }
    }

    private fun eraseMove(ps: PageSlot, n: Int) {
        val ok = c.engineCall { NativeEngine.eraseMove(erase, xy, n, d) } ?: false
        if (ok && c.isDirty(d)) {
            c.tiles.invalidate(ps.slot, d[0] - 1f, d[1] - 1f, d[2] + 1f, d[3] + 1f)
            c.unionInto(eraseDirty, d)
            c.host?.invalidatePages()
        }
        c.host?.invalidateOverlay()
    }

    private fun addLasso(x: Float, y: Float) {
        if (lassoN > 0 && hypot(x - lasso[lassoN * 2 - 2], y - lasso[lassoN * 2 - 1]) * c.viewport.scale < 2f) return
        if (lasso.size < (lassoN + 1) * 2) lasso = lasso.copyOf(lasso.size * 2)
        lasso[lassoN * 2] = x
        lasso[lassoN * 2 + 1] = y
        lassoN++
    }

    override fun onDrawEnd(pointerId: Int, x: Float, y: Float, timeMs: Long, tap: Boolean) {
        c.host?.removeCallbacks(holdCheck)
        val ps = opSlot
        when (op) {
            Op.STROKE -> {
                if (tap && (closing || handleTap(x, y))) {
                    cancelStroke()
                } else {
                    endStroke()
                }
            }
            Op.ERASE -> {
                hoverVisible = false
                endErase(ps)
            }
            Op.LASSO -> if (ps != null) finishLasso(ps, x, y, tap)
            Op.LASER -> {
                c.laser.down = false
                c.laser.upTime = System.currentTimeMillis()
                c.requestFrame()
            }
            Op.TEXT -> if (ps != null && !handleTap(x, y)) textTap(ps, x, y)
            Op.TAP -> if (tap) handleTap(x, y)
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
    }

    private fun endStroke() {
        val w = wet ?: return
        val ps = w.slot
        val ep = ps.engine
        if (autoShape) {
            c.engineCall { NativeEngine.strokeSnapShape(stroke, NativeEngine.SHAPE_MASK_ALL) }
            repeatLast()
        }
        val id = c.engineCall { NativeEngine.strokeEnd(stroke, d) } ?: 0L
        stroke = 0L
        wet = null
        if (id != 0L && ep != null) {
            w.committed = true
            w.commitRevision = c.engineCall { NativeEngine.pageRevision(ep.handle) } ?: 0L
            d.copyInto(w.dirty)
            committed += w
            c.applied(ps, d, 1)
            checkCommittedWet()
        }
        c.host?.invalidateOverlay()
    }

    private fun cancelStroke() {
        if (stroke != 0L) c.engineCall { NativeEngine.strokeCancel(stroke) }
        stroke = 0L
        wet = null
        c.host?.invalidateOverlay()
    }

    private fun finishLasso(ps: PageSlot, x: Float, y: Float, tap: Boolean) {
        if (ps.engine == null) queueLasso(ps, lasso, lassoN, x, y, tap) else select(ps, lasso, lassoN, x, y, tap)
        lassoN = 0
        c.host?.invalidateOverlay()
    }

    /** Selects with the lasso polygon [poly] (page pt, [count] points) ending at screen ([x], [y]). */
    private fun select(ps: PageSlot, poly: FloatArray, count: Int, x: Float, y: Float, tap: Boolean) {
        val ep = ps.engine ?: return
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
        if (c.isDirty(d)) c.tiles.invalidate(ps.slot, d[0] - 1f, d[1] - 1f, d[2] + 1f, d[3] + 1f)
        if (n > 0) c.selectionState.refresh(ps)
        if (c.selectionState.slot == null && (tap || small)) handleTap(x, y)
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
        c.host?.removeCallbacks(holdCheck)
        when (op) {
            Op.STROKE -> if (written) endStroke() else cancelStroke()
            Op.ERASE -> endErase(opSlot)
            Op.LASSO -> lassoN = 0
            Op.LASER -> c.laser.down = false
            Op.PENDING -> {
                pending?.let { if (written) waiting += it }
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
        if (waiting.isNotEmpty()) replayWaiting()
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

    /** Removes committed wet strokes once the tiles covering them are up to date. */
    fun checkCommittedWet() {
        if (committed.isEmpty()) return
        val level = c.renderLevel
        val vp = c.viewport
        vp.visibleDocRect(visible)
        val it = committed.iterator()
        var changed = false
        while (it.hasNext()) {
            val w = it.next()
            val ps = w.slot
            if (ps.engine == null) { it.remove(); changed = true; continue }
            val ox = c.pageLeft(ps)
            val oy = c.pageTop(ps)
            val l = max(w.dirty[0], visible[0] - ox)
            val t = max(w.dirty[1], visible[1] - oy)
            val r = min(w.dirty[2], visible[2] - ox)
            val b = min(w.dirty[3], visible[3] - oy)
            val layer = if (w.highlighter) TileGrid.LAYER_HIGHLIGHT else TileGrid.LAYER_INK
            if (r <= l || b <= t || c.tiles.isCurrent(ps.slot, layer, level, l, t, r, b, ps.clipW, ps.clipH, w.commitRevision, range)) {
                it.remove()
                changed = true
            }
        }
        if (changed) c.host?.invalidateOverlay()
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
                target?.let { c.scrollToPage(it.index, animate = true) }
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
        if (handleTap(x, y)) return
        if (c.readOnly) return
        val vp = c.viewport
        val ps = c.slotAt(vp.docX(x), vp.docY(y))
        if (c.selectionState.slot != null) {
            c.selectionState.clear()
            return
        }
        if (ps == null) return
        if (c.tools.active == Tool.TEXT) {
            textTap(ps, x, y)
            return
        }
        // a finger tap on an image or text box selects it
        val px = c.toPageX(ps, x)
        val py = c.toPageY(ps, y)
        c.requests.on(ps) { ep ->
            val id = c.engineCall { NativeEngine.elementHit(ep.handle, px, py, 2f / vp.scale, NativeEngine.KIND_IMAGE or NativeEngine.KIND_TEXT) } ?: 0L
            if (id != 0L) c.selectById(ps, id)
        }
    }

    override fun onDoubleTap(x: Float, y: Float) {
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
        if (vp.zoom < 1.5f) {
            val target = vp.clampScale(vp.baseScale * 2f)
            c.animator.animateTo(target, vp.docX(x), vp.docY(y), x, y)
            c.requestFrame()
        } else {
            c.zoomToFit(animate = true)
        }
    }

    override fun onLongPress(x: Float, y: Float, onClaim: Boolean) {
        if (c.readOnly) return
        c.haptic(strong = true)
        c.emit(EditorEvent.ContextMenu(Offset(x, y), onClaim || c.selectionState.hit(x, y) != SelectionGeometry.NONE))
    }

    override fun onMultiFingerTap(fingers: Int) {
        if (c.readOnly || fingers !in 2..3) return
        c.haptic()
        if (fingers == 2) c.undo() else c.redo()
    }

    // ------------------------------------------------------------------ pan / zoom

    override fun onPanBegin() {
        val wasMoving = c.animator.isRunning
        // GestureClassifier enters PAN before calling here for a one-finger drag; a stylus pan or a
        // second finger arrives in another state
        pull.begin(finger = classifier.state == GestureClassifier.State.PAN, wasMoving = wasMoving)
        c.animator.stop()
        isGesturing = true
        rawScale = c.viewport.scale
    }

    override fun onPanZoom(dx: Float, dy: Float, scale: Float, focusX: Float, focusY: Float) {
        val vp = c.viewport
        if (scale != 1f) {
            isPinching = true
            rawScale *= scale
            vp.zoomTo(vp.resistScale(rawScale), focusX, focusY)
        }
        vp.panBy(dx, dy)
        pull.move(dx, dy, single = !isPinching && classifier.state == GestureClassifier.State.PAN)
        lastFocusX = focusX
        lastFocusY = focusY
        c.onViewportChanged()
    }

    private var lastFocusX = 0f
    private var lastFocusY = 0f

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
        val v = if (fling && !wasPinching) velocityProvider?.invoke(classifier.liftedId) else null
        if (vp.scale < vp.minScale || vp.scale > vp.maxScale) {
            c.animator.springBack(lastFocusX, lastFocusY)
        } else if (v != null) {
            c.animator.fling(v[0], v[1])
        } else if (vp.isOutOfBounds()) {
            c.animator.springBack(vp.focusX, vp.focusY)
        }
        if (c.animator.isRunning) c.requestFrame()
        c.onViewportSettled()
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

    fun hover(x: Float, y: Float, kind: PointerKind, button: Boolean) {
        classifier.hover(SystemClock.uptimeMillis())
        hoverX = x
        hoverY = y
        hoverTool = c.toolFor(kind, button)
        hoverVisible = hoverTool == Tool.PEN || hoverTool == Tool.HIGHLIGHTER || hoverTool == Tool.ERASER || hoverTool == Tool.SHAPE
        c.host?.invalidateOverlay()
    }

    fun hoverExit() {
        classifier.hoverExit()
        if (!hoverVisible) return
        hoverVisible = false
        c.host?.invalidateOverlay()
    }

    // ------------------------------------------------------------------ overlay drawing

    fun overlayAnimating(): Boolean = op == Op.LASSO || c.laser.size > 0 || c.laser.down

    fun drawOverlay(canvas: Canvas) {
        val vp = c.viewport
        val s = vp.scale
        for (w in committed) drawWet(canvas, w, s)
        for (p in waiting) drawPending(canvas, p, s)
        pending?.let { drawPending(canvas, it, s) }
        wet?.let { drawWet(canvas, it, s) }
        if (op == Op.LASSO && lassoN > 1) drawLasso(canvas)
        drawFlashes(canvas)
        drawLaser(canvas)
        if (hoverVisible && op != Op.STROKE) drawCursor(canvas, s)
    }

    private fun drawWet(canvas: Canvas, w: WetStroke, s: Float) {
        if (w.isEmpty) return
        val ps = w.slot
        canvas.save()
        canvas.translate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
        canvas.scale(s, s)
        if (!ps.infinite) canvas.clipRect(0f, 0f, ps.entity.width, ps.entity.height)
        w.bounds(rect)
        if (w.highlighter) {
            parts.highlight(canvas, ps.ground, rect.left, rect.top, rect.right, rect.bottom) { blend ->
                canvas.saveLayer(null, blend)
                drawWetPaths(canvas, w, w.argb)
                canvas.restore()
            }
            canvas.restore()
            return
        }
        tone.set(ps.ground, w.argb, w.exact, rect.left, rect.top, rect.right, rect.bottom)
        if (w.pencil) {
            pencil.draw(canvas, w, s, tone)
            canvas.restore()
            return
        }
        val alpha = (w.argb ushr 24) and 0xFF
        val layered = alpha < 255 || tone.isSplit
        if (layered) {
            layerPaint.alpha = alpha
            canvas.saveLayer(null, layerPaint)
        }
        drawWetPaths(canvas, w, tone.argb)
        tone.recolor(canvas)
        if (layered) canvas.restore()
        canvas.restore()
    }

    private fun drawWetPaths(canvas: Canvas, w: WetStroke, argb: Int) {
        wetPaint.color = argb or (0xFF shl 24)
        for (p in w.chunks) canvas.drawPath(p, wetPaint)
        canvas.drawPath(w.current, wetPaint)
        canvas.drawPath(w.tail, wetPaint)
    }

    /** Provisional wet ink of a gesture waiting for its page (a plain polyline at the tool width). */
    private fun drawPending(canvas: Canvas, p: PendingGesture, s: Float) {
        if (p.tool != Tool.PEN && p.tool != Tool.HIGHLIGHTER && p.tool != Tool.SHAPE) return
        val ps = p.slot
        canvas.save()
        canvas.translate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
        canvas.scale(s, s)
        if (!ps.infinite) canvas.clipRect(0f, 0f, ps.entity.width, ps.entity.height)
        pendingPaint.strokeWidth = max(p.width, 1f / s)
        if (p.highlighter) {
            canvas.saveLayer(null, parts.blend(PaperColors.isDark(ps.ground.paper)))
            pendingPaint.color = p.argb or (0xFF shl 24)
        } else {
            // (what lies on a page that is not open yet is not known either)
            pendingPaint.color = (if (c.tools.adaptInk) InkContrast.shown(p.argb, ps.ground.inkPaper) else p.argb) or (0xFF shl 24)
        }
        canvas.drawPath(p.path, pendingPaint)
        if (p.highlighter) canvas.restore()
        canvas.restore()
    }

    private fun drawLasso(canvas: Canvas) {
        val ps = opSlot ?: return
        lassoPath.rewind()
        if (c.tools.lassoMode == LassoMode.RECTANGLE) {
            val x0 = c.toScreenX(ps, lasso[0]); val y0 = c.toScreenY(ps, lasso[1])
            val x1 = c.toScreenX(ps, lasso[lassoN * 2 - 2]); val y1 = c.toScreenY(ps, lasso[lassoN * 2 - 1])
            lassoPath.addRect(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1), Path.Direction.CW)
        } else {
            for (i in 0 until lassoN) {
                val x = c.toScreenX(ps, lasso[2 * i])
                val y = c.toScreenY(ps, lasso[2 * i + 1])
                if (i == 0) lassoPath.moveTo(x, y) else lassoPath.lineTo(x, y)
            }
            lassoPath.close()
        }
        val dp = c.density
        antsPhase = (antsPhase + 0.6f * dp) % (12f * dp)
        ants.color = c.colors.ink
        ants.strokeWidth = 1.5f * dp
        ants.pathEffect = DashPathEffect(floatArrayOf(6f * dp, 6f * dp), -antsPhase)
        canvas.drawPath(lassoPath, ants)
    }

    private fun drawCursor(canvas: Canvas, s: Float) {
        val dp = c.density
        val t = c.tools
        cursor.color = c.colors.ink
        cursor.strokeWidth = 1f * dp
        when (hoverTool) {
            Tool.ERASER -> {
                val r = max(t.eraserRadius * s, 3f * dp)
                cursorFill.color = c.colors.ink
                cursorFill.alpha = 24
                canvas.drawCircle(hoverX, hoverY, r, cursorFill)
                canvas.drawCircle(hoverX, hoverY, r, cursor)
            }
            Tool.HIGHLIGHTER -> {
                cursorFill.color = t.highlighterColor
                cursorFill.alpha = 140
                canvas.drawCircle(hoverX, hoverY, max(t.highlighterWidth * s / 2f, 2f * dp), cursorFill)
            }
            else -> {
                cursorFill.color = penColorAt(hoverX, hoverY)
                cursorFill.alpha = 200
                canvas.drawCircle(hoverX, hoverY, max(t.pen.width * s / 2f, 1.5f * dp), cursorFill)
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

    private fun drawLaser(canvas: Canvas) {
        val laser = c.laser
        val now = System.currentTimeMillis()
        laser.expire(now, LASER_FADE_MS)
        val vp = c.viewport
        val dp = c.density
        val color = c.tools.laserColor
        if (c.tools.laserMode == LaserMode.DOT) {
            val age = if (laser.down) 0L else now - laser.upTime
            if (laser.size == 0 && !laser.down) return
            val a = (1f - age / LASER_FADE_MS.toFloat()).coerceIn(0f, 1f)
            if (a <= 0f) { laser.clear(); return }
            val x = vp.screenX(laser.lastX)
            val y = vp.screenY(laser.lastY)
            cursorFill.color = color
            cursorFill.alpha = (70 * a).toInt()
            canvas.drawCircle(x, y, 14f * dp, cursorFill)
            cursorFill.alpha = (255 * a).toInt()
            canvas.drawCircle(x, y, 5f * dp, cursorFill)
            return
        }
        if (laser.size < 2) return
        laserGlow.color = color
        laserGlow.strokeWidth = 12f * dp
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
        val now = SystemClock.uptimeMillis()
        for (f in c.flashes) {
            val ps = c.slot(f.pageId) ?: continue
            val t = ((now - f.startMs) / FLASH_MS.toFloat()).coerceIn(0f, 1f)
            // two soft pulses, then fade out
            val pulse = 0.65f + 0.35f * kotlin.math.cos(t * 4f * Math.PI.toFloat())
            val a = (1f - t * t) * pulse
            flashPaint.color = c.colors.flash
            flashPaint.alpha = (((c.colors.flash ushr 24) and 0xFF) * a).toInt().coerceIn(0, 255)
            for (r in f.rects) {
                rect.set(c.toScreenX(ps, r.left) - 3f, c.toScreenY(ps, r.top) - 3f, c.toScreenX(ps, r.right) + 3f, c.toScreenY(ps, r.bottom) + 3f)
                canvas.drawRoundRect(rect, 4f * c.density, 4f * c.density, flashPaint)
            }
        }
    }

    companion object {
        const val LASER_FADE_MS = 700L
        const val FLASH_MS = 1800L

        /** So many samples of the eraser go to the engine at once. */
        private const val ERASE_SAMPLES = 64
    }
}

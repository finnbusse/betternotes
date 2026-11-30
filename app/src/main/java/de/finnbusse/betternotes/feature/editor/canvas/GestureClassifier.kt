package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.hypot

/** Kind of a pointer, derived from `MotionEvent.getToolType` and contact size. */
enum class PointerKind { FINGER, STYLUS, ERASER, MOUSE, PALM }

/** Receives the classified gestures. Coordinates are view px. */
interface GestureListener {
    /** A pointer went down on something interactive (selection, handles); true routes the gesture to the claim callbacks. */
    fun onClaim(x: Float, y: Float, stylus: Boolean): Boolean
    fun onClaimMove(x: Float, y: Float)
    fun onClaimEnd(x: Float, y: Float, cancelled: Boolean)

    fun onDrawBegin(pointerId: Int, kind: PointerKind, x: Float, y: Float, timeMs: Long)
    fun onDrawMove(pointerId: Int, x: Float, y: Float, timeMs: Long)

    /** [tap] is true when the pointer barely moved and was lifted quickly. */
    fun onDrawEnd(pointerId: Int, x: Float, y: Float, timeMs: Long, tap: Boolean)
    fun onDrawCancel()

    fun onPanBegin()

    /** Incremental pan ([dx], [dy] px) and zoom ([scale] factor around [focusX], [focusY]). */
    fun onPanZoom(dx: Float, dy: Float, scale: Float, focusX: Float, focusY: Float)
    fun onPanEnd(fling: Boolean)

    fun onTap(x: Float, y: Float, stylus: Boolean)
    fun onDoubleTap(x: Float, y: Float)
    fun onLongPress(x: Float, y: Float, onClaim: Boolean)
    fun onMultiFingerTap(fingers: Int)
}

/**
 * Pure gesture/palm-rejection state machine. The view translates `MotionEvent`s into
 * [down]/[move]/[endMove]/[up]/[cancel] calls; the classifier decides who handles the pointer:
 * stylus always draws (and wins over fingers), fingers draw / pan / pinch depending on
 * [fingerDraws], large contacts and fingers near the stylus are rejected, short multi-finger
 * taps become undo/redo, a still finger becomes a long press.
 */
class GestureClassifier(private val listener: GestureListener) {
    enum class State { IDLE, CLAIMED, STYLUS_DRAW, STYLUS_PAN, FINGER_PENDING, FINGER_DRAW, PAN, MULTI, IGNORE }

    var touchSlop = 12f
    var palmMajorPx = 160f
    var fingerDraws = false
    var stylusPans = false
    var palmRejection = true
    var tapTimeoutMs = 300L
    var longPressMs = 500L
    var palmGraceMs = 400L
    var doubleTapMs = 320L
    var multiTapMs = 350L
    var fingerDrawTakeoverMs = 260L

    var state = State.IDLE
        private set

    private val maxIds = 32
    private val active = BooleanArray(maxIds)
    private val ignored = BooleanArray(maxIds)
    private val kinds = arrayOfNulls<PointerKind>(maxIds)
    private val px = FloatArray(maxIds)
    private val py = FloatArray(maxIds)

    private var primaryId = -1
    private var claimByStylus = false
    private var downX = 0f
    private var downY = 0f
    private var gestureStart = 0L
    private var moved = false
    private var maxFingers = 0
    private var lastStylusTime = Long.MIN_VALUE / 2
    private var lastTapTime = Long.MIN_VALUE / 2
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var longPressFired = false

    // MULTI baseline
    private var baseCx = 0f
    private var baseCy = 0f
    private var baseSpan = 0f
    private var multiStartCx = 0f
    private var multiStartCy = 0f
    private var multiStartSpan = 0f

    /** Stylus hovering counts as "stylus near the screen" for palm rejection. */
    fun hover(timeMs: Long) {
        lastStylusTime = timeMs
    }

    val isStylusActive: Boolean get() = state == State.STYLUS_DRAW || state == State.STYLUS_PAN || (state == State.CLAIMED && claimByStylus)

    fun down(id: Int, kind: PointerKind, x: Float, y: Float, touchMajor: Float, timeMs: Long) {
        if (id !in 0 until maxIds) return
        active[id] = true
        ignored[id] = false
        kinds[id] = kind
        px[id] = x
        py[id] = y
        val isPen = kind == PointerKind.STYLUS || kind == PointerKind.ERASER || kind == PointerKind.MOUSE
        if (kind == PointerKind.PALM || (kind == PointerKind.FINGER && palmRejection && touchMajor > palmMajorPx)) {
            ignored[id] = true
            if (state == State.FINGER_DRAW || state == State.FINGER_PENDING) {
                abortCurrent()
                state = State.IGNORE
            }
            return
        }
        if (isPen) {
            if (kind != PointerKind.MOUSE) lastStylusTime = timeMs
            if (state != State.IDLE && state != State.IGNORE) {
                if (isStylusActive) { ignored[id] = true; return }
                abortCurrent()
            }
            beginPrimary(id, x, y, timeMs)
            claimByStylus = true
            state = when {
                listener.onClaim(x, y, true) -> State.CLAIMED
                stylusPans -> { listener.onPanBegin(); State.STYLUS_PAN }
                else -> { listener.onDrawBegin(id, kind, x, y, timeMs); State.STYLUS_DRAW }
            }
            return
        }
        // finger
        if (isStylusActive || (palmRejection && timeMs - lastStylusTime < palmGraceMs && !fingerDraws)) {
            ignored[id] = true
            return
        }
        when (state) {
            State.IDLE -> {
                beginPrimary(id, x, y, timeMs)
                maxFingers = 1
                claimByStylus = false
                state = when {
                    listener.onClaim(x, y, false) -> State.CLAIMED
                    fingerDraws && !stylusPans -> { listener.onDrawBegin(id, kind, x, y, timeMs); State.FINGER_DRAW }
                    else -> State.FINGER_PENDING
                }
            }
            State.FINGER_PENDING -> {
                listener.onPanBegin()
                enterMulti()
            }
            State.PAN -> enterMulti()
            State.FINGER_DRAW -> {
                if (timeMs - gestureStart < fingerDrawTakeoverMs) {
                    listener.onDrawCancel()
                    listener.onPanBegin()
                    moved = false
                    enterMulti()
                } else {
                    ignored[id] = true
                }
            }
            State.MULTI -> {
                maxFingers = maxOf(maxFingers, fingerCount())
                resetBaseline()
                if (!moved) { multiStartCx = baseCx; multiStartCy = baseCy; multiStartSpan = baseSpan }
            }
            else -> ignored[id] = true
        }
    }

    private fun beginPrimary(id: Int, x: Float, y: Float, timeMs: Long) {
        primaryId = id
        downX = x
        downY = y
        gestureStart = timeMs
        moved = false
        longPressFired = false
    }

    private fun enterMulti() {
        state = State.MULTI
        maxFingers = maxOf(maxFingers, fingerCount())
        resetBaseline()
        multiStartCx = baseCx
        multiStartCy = baseCy
        multiStartSpan = baseSpan
    }

    private fun fingerCount(): Int {
        var n = 0
        for (i in 0 until maxIds) if (active[i] && !ignored[i] && kinds[i] == PointerKind.FINGER) n++
        return n
    }

    private fun resetBaseline() {
        var cx = 0f
        var cy = 0f
        var n = 0
        for (i in 0 until maxIds) if (active[i] && !ignored[i]) { cx += px[i]; cy += py[i]; n++ }
        if (n == 0) return
        cx /= n; cy /= n
        var span = 0f
        for (i in 0 until maxIds) if (active[i] && !ignored[i]) span += hypot(px[i] - cx, py[i] - cy)
        baseCx = cx
        baseCy = cy
        baseSpan = span / n
    }

    /** Updates one pointer of a move event. Call [endMove] after all pointers of the event. */
    fun move(id: Int, x: Float, y: Float, timeMs: Long) {
        if (id !in 0 until maxIds || !active[id]) return
        val lastX = px[id]
        val lastY = py[id]
        px[id] = x
        py[id] = y
        if (ignored[id]) return
        if (id == primaryId && !moved && hypot(x - downX, y - downY) > touchSlop) moved = true
        when (state) {
            State.CLAIMED -> if (id == primaryId) listener.onClaimMove(x, y)
            State.STYLUS_DRAW, State.FINGER_DRAW -> if (id == primaryId) listener.onDrawMove(id, x, y, timeMs)
            State.STYLUS_PAN, State.PAN -> if (id == primaryId) listener.onPanZoom(x - lastX, y - lastY, 1f, x, y)
            State.FINGER_PENDING -> if (id == primaryId && moved) {
                state = State.PAN
                listener.onPanBegin()
            }
            else -> Unit
        }
    }

    /** Finishes a move event (pinch computation). */
    fun endMove(timeMs: Long) {
        if (state != State.MULTI) return
        var cx = 0f
        var cy = 0f
        var n = 0
        for (i in 0 until maxIds) if (active[i] && !ignored[i]) { cx += px[i]; cy += py[i]; n++ }
        if (n == 0) return
        cx /= n; cy /= n
        var span = 0f
        for (i in 0 until maxIds) if (active[i] && !ignored[i]) span += hypot(px[i] - cx, py[i] - cy)
        span /= n
        val factor = if (n >= 2 && baseSpan > 1f && span > 1f) span / baseSpan else 1f
        val dx = cx - baseCx
        val dy = cy - baseCy
        if (!moved && (hypot(cx - multiStartCx, cy - multiStartCy) > touchSlop * 1.5f || kotlin.math.abs(span - multiStartSpan) > touchSlop)) moved = true
        if (moved) {
            listener.onPanZoom(dx, dy, factor, cx, cy)
            baseCx = cx
            baseCy = cy
            if (n >= 2) baseSpan = span
        }
    }

    fun up(id: Int, x: Float, y: Float, timeMs: Long) {
        if (id !in 0 until maxIds || !active[id]) return
        px[id] = x
        py[id] = y
        active[id] = false
        val wasIgnored = ignored[id]
        ignored[id] = false
        if (kinds[id] == PointerKind.STYLUS || kinds[id] == PointerKind.ERASER) lastStylusTime = timeMs
        if (wasIgnored) {
            if (noPointers()) state = State.IDLE
            return
        }
        val quick = timeMs - gestureStart < tapTimeoutMs
        when (state) {
            State.CLAIMED -> if (id == primaryId) {
                if (!longPressFired) listener.onClaimEnd(x, y, false)
                state = State.IGNORE
            }
            State.STYLUS_DRAW, State.FINGER_DRAW -> if (id == primaryId) {
                listener.onDrawEnd(id, x, y, timeMs, !moved && quick)
                state = State.IGNORE
            }
            State.STYLUS_PAN -> if (id == primaryId) {
                listener.onPanEnd(true)
                state = State.IGNORE
            }
            State.FINGER_PENDING -> if (id == primaryId) {
                if (!moved && !longPressFired) fireTap(x, y, timeMs)
                state = State.IGNORE
            }
            State.PAN -> if (id == primaryId) {
                listener.onPanEnd(true)
                state = State.IGNORE
            }
            State.MULTI -> {
                val remaining = fingerCount()
                if (remaining == 0) {
                    if (!moved && timeMs - gestureStart < multiTapMs && maxFingers in 2..3) {
                        listener.onPanEnd(false)
                        listener.onMultiFingerTap(maxFingers)
                    } else {
                        listener.onPanEnd(moved)
                    }
                    state = State.IGNORE
                } else {
                    resetBaseline()
                    if (!moved) { multiStartCx = baseCx; multiStartCy = baseCy; multiStartSpan = baseSpan }
                }
            }
            else -> Unit
        }
        if (noPointers()) state = State.IDLE
    }

    private fun fireTap(x: Float, y: Float, timeMs: Long) {
        if (timeMs - lastTapTime < doubleTapMs && hypot(x - lastTapX, y - lastTapY) < touchSlop * 4) {
            lastTapTime = Long.MIN_VALUE / 2
            listener.onDoubleTap(x, y)
        } else {
            lastTapTime = timeMs
            lastTapX = x
            lastTapY = y
            listener.onTap(x, y, false)
        }
    }

    /** A pointer was cancelled by the system (`FLAG_CANCELED`). */
    fun cancelPointer(id: Int) {
        if (id !in 0 until maxIds || !active[id]) return
        active[id] = false
        if (!ignored[id] && id == primaryId) {
            abortCurrent()
            state = State.IGNORE
        }
        ignored[id] = false
        if (noPointers()) state = State.IDLE
    }

    /** The whole gesture was cancelled (`ACTION_CANCEL`). */
    fun cancel() {
        abortCurrent()
        for (i in 0 until maxIds) { active[i] = false; ignored[i] = false }
        state = State.IDLE
    }

    /** Called periodically while pointers are down (long-press detection). */
    fun tick(timeMs: Long) {
        if (longPressFired || moved) return
        if (timeMs - gestureStart < longPressMs) return
        when (state) {
            State.FINGER_PENDING -> {
                longPressFired = true
                listener.onLongPress(px[primaryId], py[primaryId], false)
                state = State.IGNORE
            }
            State.CLAIMED -> if (!claimByStylus) {
                longPressFired = true
                listener.onClaimEnd(px[primaryId], py[primaryId], true)
                listener.onLongPress(px[primaryId], py[primaryId], true)
                state = State.IGNORE
            }
            else -> Unit
        }
    }

    private fun abortCurrent() {
        when (state) {
            State.CLAIMED -> listener.onClaimEnd(px.getOrElse(primaryId) { 0f }, py.getOrElse(primaryId) { 0f }, true)
            State.STYLUS_DRAW, State.FINGER_DRAW -> listener.onDrawCancel()
            State.STYLUS_PAN, State.PAN, State.MULTI -> listener.onPanEnd(false)
            else -> Unit
        }
        state = State.IDLE
    }

    private fun noPointers(): Boolean {
        for (i in 0 until maxIds) if (active[i]) return false
        return true
    }
}

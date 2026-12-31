package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.hypot

/** Kind of a pointer, derived from `MotionEvent.getToolType` and contact size. */
enum class PointerKind { FINGER, STYLUS, ERASER, MOUSE, PALM }

/** Receives the classified gestures. Coordinates are view px. */
interface GestureListener {
    /**
     * The gesture is meant for this canvas: the pen is down, or a finger became a tap, long press,
     * stroke, drag or pan. Called once per gesture, before the callback that acts on it; a contact
     * that only rests, trembles within the slop or is taken for a hand never gets here.
     */
    fun onCommit() = Unit

    /**
     * A finger touches the canvas while nothing else does. True when it caught a page that was
     * moving: the touch holds the page and pushes it from the first pixel on, and is nothing else
     * (no tap, no long press, no ink).
     */
    fun onTouch(): Boolean = false

    /** A pointer went down on something interactive (selection, handles); true routes the gesture to the claim callbacks. */
    fun onClaim(x: Float, y: Float, kind: PointerKind): Boolean
    fun onClaimMove(x: Float, y: Float)

    /**
     * [tap] is true when the pointer barely moved and was lifted quickly. With [cancelled] there were
     * several of them, and [onMultiFingerTap] follows.
     */
    fun onClaimEnd(x: Float, y: Float, cancelled: Boolean, tap: Boolean)

    /** Asked right before [onClaimEnd]: a tap on what is claimed is the first of two as well, if another one follows ([onDoubleTap]). */
    val claimTapCounts: Boolean get() = false

    /** Something on the page is claimed that has nothing to do with a selection: it stays held, and two fingers may hold it. */
    val keepsClaim: Boolean get() = false

    /** What was claimed stays held however long the finger rests on it; otherwise that opens the menu. */
    val holdsLong: Boolean get() = keepsClaim

    /**
     * Asked right after [onClaim] has said yes: the pointer only may be meant for it. Nothing moves
     * then until it has gone far enough for [onClaimAsk], and [onClaimMove] is not called before.
     */
    val claimsPerhaps: Boolean get() = false

    /**
     * The event that is being dispatched belongs to a pointer that draws unless what it perhaps holds
     * wants it: a stroke may come of it yet ([onDrawKept]). Called for the touch itself as well.
     */
    fun onClaimKeep() = Unit

    /**
     * A pointer that perhaps holds something has gone so far that its way says what it means. True =
     * it holds it from now on. False = it never did: [onClaimEnd] follows, and then the page moves on
     * from here, or a stroke begins where the pointer came down.
     */
    fun onClaimAsk(x: Float, y: Float): Boolean = true

    /** A second finger went down at ([x1], [y1]) while the first one, at ([x0], [y0]), holds what it claimed. */
    fun onClaimPair(x0: Float, y0: Float, x1: Float, y1: Float): ClaimPair = ClaimPair.IGNORED
    fun onClaimPairMove(x0: Float, y0: Float, x1: Float, y1: Float) = Unit

    /** One of the two was lifted; the other one, at ([x], [y]), goes on with [onClaimMove]. */
    fun onClaimPairEnd(x: Float, y: Float) = Unit

    fun onDrawBegin(pointerId: Int, kind: PointerKind, x: Float, y: Float, timeMs: Long)

    /** The pointer has been drawing since it came down: the stroke has every point [onClaimKeep] was called for, and goes on with [onDrawMove]. */
    fun onDrawKept(pointerId: Int, kind: PointerKind) = Unit
    fun onDrawMove(pointerId: Int, x: Float, y: Float, timeMs: Long)

    /** [tap] is true when the pointer barely moved and was lifted quickly. */
    fun onDrawEnd(pointerId: Int, x: Float, y: Float, timeMs: Long, tap: Boolean)

    /**
     * The pointer was not lifted, it was taken away. [written]: by then it had drawn something that
     * was meant, and ink that was meant stays; otherwise it had only touched, or was a finger that
     * turned out to be a gesture or the hand.
     */
    fun onDrawCancel(written: Boolean)

    fun onPanBegin()

    /** Incremental pan ([dx], [dy] px) and zoom ([scale] factor around [focusX], [focusY]). */
    fun onPanZoom(dx: Float, dy: Float, scale: Float, focusX: Float, focusY: Float)

    /** One of the fingers that push the page together is about to be lifted. */
    fun onPanLift(timeMs: Long) = Unit
    fun onPanEnd(fling: Boolean)

    /**
     * A finger that draws has rested where it came down for as long as a long press takes. True when it takes hold of what
     * lies there and goes on with it ([onDrawMove]); otherwise the menu opens.
     */
    fun onDrawRests(): Boolean = false

    fun onTap(x: Float, y: Float, stylus: Boolean)
    fun onDoubleTap(x: Float, y: Float)
    fun onLongPress(x: Float, y: Float, onClaim: Boolean)
    fun onMultiFingerTap(fingers: Int)
}

/** What a second finger is for something the first one holds. */
enum class ClaimPair {
    /** Both of them hold it. */
    HELD,

    /** The first one lets go of it, and both move the page. */
    PAGE,

    /** It does nothing. */
    IGNORED,
}

/**
 * Pure gesture/palm-rejection state machine. The view translates `MotionEvent`s into
 * [down]/[move]/[endMove]/[up]/[cancel] calls; the classifier decides who handles the pointer:
 * stylus always draws (and wins over fingers), fingers draw / pan / pinch depending on
 * [fingerDraws], large contacts and fingers near the stylus are rejected, short multi-finger
 * taps become undo/redo, a still finger becomes a long press. What lies on the page is asked first,
 * and may answer "perhaps" ([GestureListener.claimsPerhaps]): the first few dp decide then, and a
 * pointer that is given back does what it would have done without the question, from its first
 * point on. [presence] is shared by the canvases of one editor: while the pen is at another one,
 * fingers here are the hand that holds it.
 */
class GestureClassifier(private val listener: GestureListener, private val presence: StylusPresence = StylusPresence()) {
    enum class State { IDLE, UNDECIDED, CLAIMED, CLAIMED_PAIR, STYLUS_DRAW, STYLUS_PAN, FINGER_PENDING, FINGER_DRAW, PAN, MULTI, IGNORE }

    var touchSlop = 12f

    /** So far a pointer goes before its way says whether it holds what it touched; one that draws goes further. */
    var decidePx = 12f
    var decideDrawingPx = 21f
    var palmMajorPx = 160f
    var fingerDraws = false

    /**
     * A finger that draws but rests in one place opens the menu too: what it began is taken back.
     * Off for tools that must not be interrupted (an eraser has already erased, a laser points).
     */
    var longPressWhileDrawing = false
    var stylusPans = false
    var palmRejection = true
    var tapTimeoutMs = 300L
    var longPressMs = 500L
    var palmGraceMs = 400L
    var doubleTapMs = 320L
    var multiTapMs = 350L
    var fingerDrawTakeoverMs = 260L

    /** After this time or way a pen has written; before that it has only touched. */
    var writtenMs = 100L
    var writtenPx = 40f

    var state = State.IDLE
        private set

    /** The pointer that was lifted last. */
    var liftedId = -1
        private set

    private val maxIds = MAX_IDS
    private val active = BooleanArray(maxIds)
    private val ignored = BooleanArray(maxIds)
    private val kinds = arrayOfNulls<PointerKind>(maxIds)
    private val px = FloatArray(maxIds)
    private val py = FloatArray(maxIds)

    private var primaryId = -1

    /** The second finger of [State.CLAIMED_PAIR], and where it touched. */
    private var secondId = -1
    private var secondX = 0f
    private var secondY = 0f
    private var claimByStylus = false

    /** The pointer that perhaps holds something draws if it does not. */
    private var drawsOtherwise = false
    private var downX = 0f
    private var downY = 0f
    private var gestureStart = 0L
    private var moved = false
    private var written = false
    private var maxFingers = 0
    private var lastStylusTime = Long.MIN_VALUE / 2
    private var lastTapTime = Long.MIN_VALUE / 2
    private var lastTapX = 0f
    private var lastTapY = 0f

    /** The last tap was one on the page. What it has selected lies under the second one, which means the page all the same. */
    private var lastTapOnPage = false
    private var longPressFired = false
    private var committed = false

    /** Time of the last press that closed a menu above the canvas; -1 = none. As a tap it does nothing else. */
    var takenPress = -1L

    // MULTI baseline
    private var baseCx = 0f
    private var baseCy = 0f
    private var baseSpan = 0f
    private var multiStartCx = 0f
    private var multiStartCy = 0f
    private var multiStartSpan = 0f

    /** The fingers move apart or together on purpose, and no longer only push. */
    private var zooming = false

    /** How far the finger that pushes the page has gone since it touched. */
    val wayX: Float get() = if (state == State.PAN) px[primaryId] - downX else 0f
    val wayY: Float get() = if (state == State.PAN) py[primaryId] - downY else 0f

    /** Calls [act] for every pointer of the gesture under way. */
    inline fun forEachPointer(act: (id: Int) -> Unit) {
        for (i in 0 until MAX_IDS) if (counts(i)) act(i)
    }

    @PublishedApi
    internal fun counts(id: Int): Boolean = active[id] && !ignored[id]

    /** Stylus hovering counts as "stylus near the screen" for palm rejection. */
    fun hover(timeMs: Long) {
        lastStylusTime = timeMs
        presence.penHovers(this, timeMs)
    }

    /** The stylus no longer hovers over this canvas. */
    fun hoverExit() = presence.penLeft(this)

    init {
        presence.join(this)
    }

    /** This canvas is gone: it no longer takes part in [presence]. */
    fun release() = presence.leave(this)

    /**
     * The pen came to another canvas ([down], or hovering over it): fingers here are the hand that
     * holds it, and what they began is taken back. A gesture already under way ends only when the
     * pen really touches.
     */
    internal fun penElsewhere(down: Boolean) {
        if (!down && (committed || !palmRejection)) return
        dropFingers()
    }

    /** What fingers began here is taken back; until they are lifted they do nothing. The pen goes on. */
    internal fun dropFingers() {
        if (state == State.IDLE || state == State.IGNORE || isStylusActive) return
        abortCurrent()
        for (i in 0 until maxIds) ignored[i] = active[i]
        state = State.IGNORE
    }

    private fun commit() {
        if (committed) return
        committed = true
        listener.onCommit()
    }

    /** Something on the page is held, or perhaps, by one pointer or by two. */
    val isClaimed: Boolean get() = state == State.CLAIMED || state == State.UNDECIDED || state == State.CLAIMED_PAIR

    val isStylusActive: Boolean get() = state == State.STYLUS_DRAW || state == State.STYLUS_PAN || ((state == State.CLAIMED || state == State.UNDECIDED) && claimByStylus)

    /** How many pointers are on this canvas, those that count for nothing as well. */
    val contacts: Int get() {
        var n = 0
        for (i in 0 until maxIds) if (active[i]) n++
        return n
    }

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
            if (state == State.FINGER_DRAW || state == State.FINGER_PENDING || state == State.UNDECIDED && !claimByStylus) {
                abortCurrent()
                state = State.IGNORE
            }
            return
        }
        if (isPen) {
            if (kind != PointerKind.MOUSE) {
                lastStylusTime = timeMs
                presence.penDown(this, timeMs)
            }
            if (state != State.IDLE && state != State.IGNORE) {
                if (isStylusActive) { ignored[id] = true; return }
                abortCurrent()
            }
            beginPrimary(id, x, y, timeMs)
            claimByStylus = true
            commit()
            state = when {
                listener.onClaim(x, y, kind) -> claimed(draws = !stylusPans)
                stylusPans -> { listener.onPanBegin(); State.STYLUS_PAN }
                else -> { listener.onDrawBegin(id, kind, x, y, timeMs); State.STYLUS_DRAW }
            }
            return
        }
        // finger
        if (isStylusActive || presence.isDownElsewhere(this) ||
            (palmRejection && (timeMs - lastStylusTime < palmGraceMs && !fingerDraws || presence.isNearElsewhere(this, timeMs, palmGraceMs)))
        ) {
            ignored[id] = true
            return
        }
        when (state) {
            State.IDLE -> {
                beginPrimary(id, x, y, timeMs)
                maxFingers = 1
                claimByStylus = false
                if (listener.onTouch()) {
                    commit()
                    state = State.PAN
                    listener.onPanBegin()
                    return
                }
                state = when {
                    listener.onClaim(x, y, kind) -> claimed(draws = fingerDraws && !stylusPans)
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
                    listener.onDrawCancel(false)
                    listener.onPanBegin()
                    moved = false
                    enterMulti()
                } else {
                    ignored[id] = true
                }
            }
            State.MULTI -> {
                maxFingers = maxOf(maxFingers, fingerCount())
                startBaseline()
            }
            // what draws unless it holds something is a stroke by now: the hand that comes down beside it means nothing
            State.UNDECIDED if drawsOtherwise && timeMs - gestureStart >= fingerDrawTakeoverMs -> ignored[id] = true
            State.CLAIMED, State.UNDECIDED -> when (listener.onClaimPair(px[primaryId], py[primaryId], x, y)) {
                ClaimPair.HELD -> {
                    secondId = id
                    secondX = x
                    secondY = y
                    maxFingers = maxOf(maxFingers, 2)
                    state = State.CLAIMED_PAIR
                }
                ClaimPair.PAGE -> {
                    listener.onClaimEnd(px[primaryId], py[primaryId], cancelled = true, tap = false)
                    listener.onPanBegin()
                    moved = false
                    enterMulti()
                }
                ClaimPair.IGNORED -> ignored[id] = true
            }
            State.CLAIMED_PAIR -> {
                // it holds nothing, but it counts when all of them only touch
                maxFingers++
                ignored[id] = true
            }
            else -> ignored[id] = true
        }
    }

    /** The pointer holds something, or perhaps; if not, it [draws] or moves the page. */
    private fun claimed(draws: Boolean): State {
        if (!listener.claimsPerhaps) return State.CLAIMED
        drawsOtherwise = draws
        if (draws) listener.onClaimKeep()
        return State.UNDECIDED
    }

    /** What the pointer perhaps held it does not: it has been drawing since it came down, or moves the page from here. */
    private fun giveBack() {
        listener.onClaimEnd(px[primaryId], py[primaryId], cancelled = true, tap = false)
        if (drawsOtherwise) {
            state = if (claimByStylus) State.STYLUS_DRAW else State.FINGER_DRAW
            listener.onDrawKept(primaryId, kinds[primaryId] ?: PointerKind.FINGER)
        } else {
            state = if (claimByStylus) State.STYLUS_PAN else State.PAN
            listener.onPanBegin()
        }
    }

    private fun beginPrimary(id: Int, x: Float, y: Float, timeMs: Long) {
        primaryId = id
        downX = x
        downY = y
        gestureStart = timeMs
        moved = false
        written = false
        maxFingers = 0
        longPressFired = false
        committed = false
    }

    private fun enterMulti() {
        state = State.MULTI
        maxFingers = maxOf(maxFingers, fingerCount())
        zooming = false
        startBaseline()
    }

    /** A finger came or went: the page does not jump for it, and what the fingers mean is measured from here. */
    private fun startBaseline() {
        resetBaseline()
        multiStartSpan = baseSpan
        if (moved) return
        multiStartCx = baseCx
        multiStartCy = baseCy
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
        if (id == primaryId && !(moved && written)) {
            val way = hypot(x - downX, y - downY)
            if (way > writtenPx) written = true
            // two fingers are judged together (see endMove)
            if (!moved && way > touchSlop && state != State.MULTI) {
                moved = true
                commit()
            }
        }
        if (id == secondId && state == State.CLAIMED_PAIR && !moved && hypot(x - secondX, y - secondY) > touchSlop) {
            moved = true
            commit()
        }
        when (state) {
            State.CLAIMED -> if (id == primaryId) listener.onClaimMove(x, y)
            State.UNDECIDED -> if (id == primaryId) {
                if (drawsOtherwise) listener.onClaimKeep()
                if (hypot(x - downX, y - downY) >= if (drawsOtherwise) decideDrawingPx else decidePx) {
                    moved = true
                    commit()
                    if (listener.onClaimAsk(x, y)) state = State.CLAIMED else giveBack()
                }
            }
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
        if (state == State.CLAIMED_PAIR) listener.onClaimPairMove(px[primaryId], py[primaryId], px[secondId], py[secondId])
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
        val spread = kotlin.math.abs(span - multiStartSpan)
        if (!moved) {
            if (hypot(cx - multiStartCx, cy - multiStartCy) <= touchSlop * 1.5f && spread <= touchSlop) return
            // from here on, without a jump
            moved = true
            baseCx = cx
            baseCy = cy
        }
        // Two fingers that push the page never keep quite the same distance.
        if (!zooming && n >= 2 && spread > if (committed) touchSlop * 1.5f else touchSlop) {
            zooming = true
            baseSpan = span
        }
        commit()
        val factor = if (zooming && n >= 2 && baseSpan > 1f && span > 1f) span / baseSpan else 1f
        listener.onPanZoom(cx - baseCx, cy - baseCy, factor, cx, cy)
        baseCx = cx
        baseCy = cy
        if (n >= 2) baseSpan = span
    }

    fun up(id: Int, x: Float, y: Float, timeMs: Long) {
        if (id !in 0 until maxIds || !active[id]) return
        px[id] = x
        py[id] = y
        if (state == State.MULTI && !ignored[id] && fingerCount() > 1) listener.onPanLift(timeMs)
        active[id] = false
        liftedId = id
        val wasIgnored = ignored[id]
        ignored[id] = false
        if (kinds[id] == PointerKind.STYLUS || kinds[id] == PointerKind.ERASER) {
            lastStylusTime = timeMs
            presence.penUp(this, timeMs)
        }
        if (wasIgnored) {
            if (noPointers()) state = State.IDLE
            return
        }
        val quick = timeMs - gestureStart < tapTimeoutMs
        when (state) {
            State.CLAIMED -> if (id == primaryId) {
                if (!longPressFired) {
                    commit()
                    // several fingers that only touched it mean what they mean everywhere
                    val several = maxFingers >= 2 && !moved && timeMs - gestureStart < multiTapMs
                    val second = !several && !moved && quick && !claimByStylus && !listener.keepsClaim && lastTapOnPage && isSecond(x, y, timeMs)
                    if (!several && !moved && quick && !second && listener.claimTapCounts) noteTap(x, y, timeMs)
                    listener.onClaimEnd(x, y, cancelled = several || second, tap = several || !moved && quick)
                    // nothing is held any more, so the page may move
                    state = State.IGNORE
                    if (second) doubleTap(x, y)
                    if (several && maxFingers <= 3) listener.onMultiFingerTap(maxFingers)
                }
                state = State.IGNORE
            }
            State.UNDECIDED -> if (id == primaryId) {
                if (moved && drawsOtherwise) {
                    // too short for its way to say anything, but it has drawn a line
                    giveBack()
                    listener.onDrawEnd(id, x, y, timeMs, false)
                } else {
                    val counts = !moved && gestureStart != takenPress
                    if (counts) commit()
                    // what it touched may leave the second tap of two to the page
                    if (counts && quick) noteTap(x, y, timeMs)
                    listener.onClaimEnd(x, y, cancelled = !counts, tap = counts && quick)
                }
                state = State.IGNORE
            }
            State.CLAIMED_PAIR -> if (id == primaryId || id == secondId) {
                if (id == primaryId) {
                    primaryId = secondId
                    downX = secondX
                    downY = secondY
                }
                secondId = -1
                state = State.CLAIMED
                listener.onClaimPairEnd(px[primaryId], py[primaryId])
            }
            State.STYLUS_DRAW, State.FINGER_DRAW -> if (id == primaryId) {
                val tap = !moved && quick
                if (!tap || gestureStart != takenPress) commit()
                listener.onDrawEnd(id, x, y, timeMs, tap)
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
                        commit()
                        listener.onMultiFingerTap(maxFingers)
                    } else {
                        listener.onPanEnd(moved)
                    }
                    state = State.IGNORE
                } else {
                    startBaseline()
                }
            }
            else -> Unit
        }
        if (noPointers()) state = State.IDLE
    }

    private fun fireTap(x: Float, y: Float, timeMs: Long) {
        if (gestureStart == takenPress) return
        commit()
        if (isSecond(x, y, timeMs)) {
            doubleTap(x, y)
        } else {
            noteTap(x, y, timeMs)
            lastTapOnPage = true
            listener.onTap(x, y, false)
        }
    }

    private fun isSecond(x: Float, y: Float, timeMs: Long) = timeMs - lastTapTime < doubleTapMs && hypot(x - lastTapX, y - lastTapY) < touchSlop * 4

    private fun doubleTap(x: Float, y: Float) {
        lastTapTime = Long.MIN_VALUE / 2
        listener.onDoubleTap(x, y)
    }

    private fun noteTap(x: Float, y: Float, timeMs: Long) {
        lastTapTime = timeMs
        lastTapX = x
        lastTapY = y
        lastTapOnPage = false
    }

    /** A pointer was cancelled by the system (`FLAG_CANCELED`). */
    fun cancelPointer(id: Int, timeMs: Long) {
        if (id !in 0 until maxIds || !active[id]) return
        active[id] = false
        if (kinds[id] == PointerKind.STYLUS || kinds[id] == PointerKind.ERASER) presence.penUp(this, timeMs)
        if (!ignored[id] && (id == primaryId || id == secondId && state == State.CLAIMED_PAIR)) {
            abortCurrent(hasWritten(timeMs))
            state = State.IGNORE
        }
        ignored[id] = false
        if (noPointers()) state = State.IDLE
    }

    /**
     * Only the pointers in [ids] (one bit each) are still there: a contact whose end never got to
     * this canvas is taken back, so nothing waits for it.
     */
    fun keepOnly(ids: Int, timeMs: Long) {
        for (i in 0 until maxIds) if (active[i] && ids and (1 shl i) == 0) cancelPointer(i, timeMs)
    }

    /**
     * The whole gesture was cancelled at [timeMs]: by the system (`ACTION_CANCEL`), or [byApp],
     * which goes on to something else and calls nothing a mistake.
     */
    fun cancel(timeMs: Long, byApp: Boolean = false) {
        if (byApp && state == State.UNDECIDED && moved && drawsOtherwise) giveBack()
        abortCurrent(hasWritten(timeMs, byApp))
        presence.penUp(this, timeMs)
        for (i in 0 until maxIds) { active[i] = false; ignored[i] = false }
        state = State.IDLE
    }

    /** The listener has made something of the press that is under way: it does not become a long press any more. */
    fun takePress() {
        longPressFired = true
    }

    /** Called periodically while pointers are down (long-press detection). */
    fun tick(timeMs: Long) {
        if (longPressFired || moved) return
        if (timeMs - gestureStart < longPressMs) return
        when (state) {
            State.FINGER_PENDING -> {
                longPressFired = true
                commit()
                listener.onLongPress(px[primaryId], py[primaryId], false)
                state = State.IGNORE
            }
            State.FINGER_DRAW -> if (longPressWhileDrawing) {
                longPressFired = true
                if (listener.onDrawRests()) return
                commit()
                listener.onDrawCancel(false)
                listener.onLongPress(px[primaryId], py[primaryId], false)
                state = State.IGNORE
            }
            State.CLAIMED, State.UNDECIDED -> if (!claimByStylus && !listener.holdsLong) {
                longPressFired = true
                listener.onClaimEnd(px[primaryId], py[primaryId], cancelled = true, tap = false)
                commit()
                listener.onLongPress(px[primaryId], py[primaryId], true)
                state = State.IGNORE
            }
            else -> Unit
        }
    }

    /** The gesture under way has drawn something that was meant, see [GestureListener.onDrawCancel]. */
    private fun hasWritten(timeMs: Long, byApp: Boolean = false): Boolean = when (state) {
        State.STYLUS_DRAW -> written || timeMs - gestureStart >= writtenMs
        // Until the takeover time is over a second finger may still make a pinch of it.
        State.FINGER_DRAW -> byApp && timeMs - gestureStart >= fingerDrawTakeoverMs
        else -> false
    }

    private fun abortCurrent(written: Boolean = false) {
        when (state) {
            State.CLAIMED, State.UNDECIDED, State.CLAIMED_PAIR ->
                listener.onClaimEnd(px.getOrElse(primaryId) { 0f }, py.getOrElse(primaryId) { 0f }, cancelled = true, tap = false)
            State.STYLUS_DRAW, State.FINGER_DRAW -> listener.onDrawCancel(written)
            State.STYLUS_PAN, State.PAN, State.MULTI -> listener.onPanEnd(false)
            else -> Unit
        }
        state = State.IDLE
    }

    private fun noPointers(): Boolean {
        for (i in 0 until maxIds) if (active[i]) return false
        return true
    }

    companion object {
        @PublishedApi
        internal const val MAX_IDS = 32
    }
}

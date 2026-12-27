package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.feature.editor.chrome.MeasureSign
import de.finnbusse.betternotes.feature.editor.chrome.PlaceAlong
import de.finnbusse.betternotes.feature.editor.chrome.measureNumber
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The set square of the canvas. SetSquares is what the editor holds: the switch, the cross and
// TalkBack go through it. It lays down a SetSquare, the guest of the page, which joins the state
// (where it lies), the painter and the pill. What they need of the canvas is SetSquareCanvas.

/** What the set square needs of the canvas it lies on. Main thread. */
internal interface SetSquareCanvas {
    /** px per dp. */
    val density: Float

    /** For what is started here and ends with the canvas. On the main thread, without a detour when it is there already. */
    val scope: CoroutineScope

    /** For its pictures and its place. */
    val worker: CoroutineDispatcher get() = Dispatchers.Default

    /** Milliseconds, of the clock of the touches. */
    val now: Long get() = SystemClock.uptimeMillis()

    /** Size of the canvas in px. */
    val width: Int
    val height: Int

    /** The page in the middle of the view, or null while there is none. */
    fun page(): PageSlot?

    /** [ps] is still one of the pages. */
    fun isThere(ps: PageSlot): Boolean

    /** Where [ps] lies now, into [into]. */
    fun sight(ps: PageSlot, into: PageSight)

    /** The ink on the part of [ps] that is in view, and the boxes there; see [FreePlace]. */
    suspend fun ink(ps: PageSlot): InkMap

    /** Asks for the overlay to be drawn again, and with [pages] for the picture of the pages too. */
    fun redraw(pages: Boolean)

    /** Asks for the wet ink to be drawn again, and what goes along with it ([PageGuest.drawWithInk]). */
    fun redrawInk()

    /** Asks for [PageGuests.step] with the next frame. */
    fun requestFrame()

    /** The hand feels [tick], unless that is switched off. */
    fun feel(tick: Tick)

    /** The pen is down, hovers or has just left: what touches now is the hand that holds it. */
    val isPenNear: Boolean
}

/**
 * The set square that lies on [ps]: a [PageGuest] that fingers move and turn. It is laid down with
 * [come] and takes itself away through [onLeaves] (it begins to go) and [onGone].
 *
 * While nothing about it changes it is one picture ([SetSquarePicture]), and nothing asks for a
 * frame. While it moves it is drawn live.
 */
internal class SetSquare(
    val ps: PageSlot,
    private val canvas: SetSquareCanvas,
    private val pill: MeasurePillState,
    private val lines: LastLines,
    private val onLeaves: (SetSquare) -> Unit,
    private val onGone: (SetSquare) -> Unit,
) : PageGuest {
    override val z: Int get() = Z
    private val density = canvas.density
    private val sight = PageSight()
    private val steps = PrintSteps()

    private val state = SetSquareState(
        density, sight,
        engine = { raw, pivotX, pivotY, settle, shown -> snap(raw, pivotX, pivotY, settle, shown) },
        told = object : SetSquareState.Told {
            override fun caught() = canvas.feel(Tick.SNAP)
            override fun wouldGo() = canvas.feel(Tick.THRESHOLD)
        },
        now = { canvas.now },
    )

    private val painter = SetSquarePainter(density)
    private val picture = SetSquarePicture(density)
    private val look = SetSquareLook()
    private val bounds = RectF()
    private var printK = 0f

    /** Another picture is on its way. */
    private var making = false

    /** The view has moved and not come to rest yet. */
    private var viewMoves = false
    private var seenLeft = Float.NaN
    private var seenTop = Float.NaN
    private var seenScale = Float.NaN
    private var gone = false

    // ---- the pill
    private enum class Says { NOTHING, ANGLE, LENGTH }

    private var says = Says.NOTHING
    private val place = PlaceAlong()
    private var placeEdge = NativeEngine.SET_SQUARE_LONG_EDGE
    private var placeDrawing = false

    /** What the pill says: whole degrees, or tenths of a centimetre. */
    private var said = -1
    private var angleText = ""

    /** The widest length there is: the pill keeps the room for it while the line grows. */
    private var widest = ""

    /** Page pt and clockwise degrees, for the engine. */
    val pose: FloatArray get() = state.pose
    val isLeaving: Boolean get() = state.isLeaving

    /** It lies still and shows nothing but its print. */
    val isPlain: Boolean get() = state.isPlain && !steps.isMoving

    /** What TalkBack says of it and where it lies; changes when it is let go, not while it is moved. */
    var spoken by mutableStateOf<Spoken?>(null)
        private set

    /** [degrees] between the long edge and the horizontal, how it lies to the last line, its area and its cross (px of the canvas). */
    data class Spoken(val degrees: Int, val sign: MeasureSign?, val area: Rect, val cross: Rect?)

    private fun snap(raw: FloatArray, pivotX: Float, pivotY: Float, settle: Boolean, shown: FloatArray): Int = try {
        NativeEngine.setSquareSnap(ps.engine?.handle ?: 0L, raw, pivotX, pivotY, state.grid, settle, shown)
    } catch (e: IllegalStateException) {
        // the page is no longer there; the fingers still move it
        raw.copyInto(shown)
        0
    }

    /** Where the cross stands on the glass, in mm from the zero mark: along the long edge, and towards the tip. */
    private var crossRight = 0f
    private var crossUp = SetSquareShape.CROSS_MM

    /**
     * Lies down with its zero mark at ([x], [y]) page pt, turned by [turn] degrees. [grid] is what is printed on the
     * page. The cross stands above the ring as long as the glass lies there, or within it ([isCrossInner]).
     */
    fun come(x: Float, y: Float, grid: FloatArray?, turn: Float = 0f, isCrossInner: Boolean = false) {
        if (isCrossInner) {
            crossRight = SetSquareShape.INNER_CROSS_X_MM
            crossUp = SetSquareShape.INNER_CROSS_Y_MM
        }
        state.grid = grid
        see()
        viewMoves = false
        printK = kNow()
        steps.settle(printK)
        painter.prepare(printK, paper())
        pill.prepare()
        state.come(x, y, turn)
        speak()
        changed(moved = true)
        keepPicture()
    }

    private fun kNow(): Float = sight.scale * SetSquareShape.PT_PER_MM / density
    private fun paper(): Int = InkContrast.paperOf(ps.entity)

    // ---------------------------------------------------------------- pictures

    /** What it looks like now, into [look]. */
    fun look(look: SetSquareLook) {
        look.x = sight.screenX(state.x)
        look.y = sight.screenY(state.y)
        look.turn = state.turn
        look.crossX = crossRight
        look.crossY = crossUp
        look.k = kNow()
        look.printK = printK
        look.paper = paper()
        // a board has no end: far beyond every canvas
        if (sight.isBoard) look.page.set(-FAR, -FAR, FAR, FAR) else look.page.set(sight.left, sight.top, sight.right, sight.bottom)
        look.alpha = state.alpha
        look.size = state.size
        look.held = state.held
        look.read = state.read
        look.inner = state.inner
        look.flatRight = state.flatRight
        look.flatLeft = state.flatLeft
        look.flip = state.flip
        for (n in look.steps.indices) look.steps[n] = steps[n]
        look.inked = state.inked
        look.inkedFrom = state.inkedFrom
        look.inkedTo = state.inkedTo
    }

    override fun draw(canvas: Canvas) {
        if (gone) return
        see()
        look(look)
        if (!isPlain || !picture.draw(canvas, look)) {
            SetSquarePainter.bounds(look, density, bounds)
            if (!look.page.contains(bounds)) {
                // on its own page the shadow lies under the ink
                canvas.save()
                canvas.clipOutRect(look.page)
                painter.drawShadow(canvas, look)
                canvas.restore()
            }
            painter.draw(canvas, look)
        }
        keepPicture()
    }

    override fun drawWithInk(canvas: Canvas) {
        if (gone || state.inked == 0f) return
        see()
        look(look)
        painter.drawInked(canvas, look)
    }

    override fun coverWithInk(area: RectF) {
        if (gone || state.inked == 0f) return
        see()
        look(look)
        painter.coverInked(look, area)
    }

    override fun isInkFree(covered: Covered): Boolean {
        if (gone || state.inked == 0f) return true
        see()
        look(look)
        return painter.isInkedFree(look, covered)
    }

    override fun drawUnderInk(canvas: Canvas, ps: PageSlot) {
        if (gone || ps !== this.ps) return
        see()
        look(look)
        painter.drawShadow(canvas, look)
    }

    /** Looks where the page is now; what hangs on it follows. */
    private fun see() {
        canvas.sight(ps, sight)
        if (sight.left == seenLeft && sight.top == seenTop && sight.scale == seenScale) return
        seenLeft = sight.left
        seenTop = sight.top
        seenScale = sight.scale
        viewMoves = true
        followPill()
    }

    override fun onViewSettled() {
        if (gone) return
        see()
        viewMoves = false
        settlePrint()
        speak()
        keepPicture()
        changed(moved = false)
    }

    /** The print is made for the zoom there is now. */
    private fun settlePrint() {
        val k = kNow()
        if (k == printK) return
        printK = k
        steps.settle(k)
    }

    /** Has a picture made of how it lies now, unless there is one or it still moves. */
    private fun keepPicture() {
        if (making || gone || viewMoves || !state.isPlaced || steps.isMoving) return
        look(look)
        if (look.flip != 0f && look.flip != 1f) return
        val w = canvas.width
        val h = canvas.height
        if (!picture.isInView(look, w, h) || picture.isExact(look, w, h)) return
        val wanted = SetSquareLook().also { it.set(look) }
        wanted.held = 0f
        wanted.read = 0f
        wanted.inner = 0f
        wanted.flatRight = 0f
        wanted.flatLeft = 0f
        wanted.alpha = 1f
        making = true
        canvas.scope.launch {
            val made = withContext(canvas.worker) { picture.make(wanted, w, h) }
            making = false
            if (gone || made == null) return@launch
            picture.show(made)
            canvas.redraw(pages = false)
            // it may have been moved meanwhile
            keepPicture()
        }
    }

    /** Something about it is different: it is drawn again, with its shadow when it has [moved], and goes on if it is not at rest. */
    private fun changed(moved: Boolean) {
        canvas.redraw(pages = moved)
        if (state.isMoving || steps.isMoving) canvas.requestFrame()
    }

    override fun covers(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        if (gone) return false
        see()
        look(look)
        return SetSquarePainter.touches(look, density, left, top, right, bottom)
    }

    /** The millimetres of a line fade, and nothing else moves. */
    private fun marksChanged() {
        canvas.redrawInk()
        if (state.isMoving || steps.isMoving) canvas.requestFrame()
    }

    override val movesWithInk: Boolean get() = !state.glassMoves && !steps.isMoving

    override fun step(dt: Float): Boolean {
        if (gone || !state.isMoving && !steps.isMoving) return false
        if (state.inkMoves) canvas.redrawInk()
        if (movesWithInk) return state.step(dt)
        val x = state.x
        val y = state.y
        val turn = state.turn
        val alpha = state.alpha
        val size = state.size
        canvas.sight(ps, sight)
        state.step(dt)
        steps.step(dt)
        val moved = state.x != x || state.y != y || state.turn != turn || state.alpha != alpha || state.size != size
        canvas.redraw(pages = moved)
        if (moved) followPill()
        if (state.phase == SetSquareState.Phase.GONE) {
            leaveNow()
            return false
        }
        val again = state.isMoving || steps.isMoving
        if (!again) keepPicture()
        return again
    }

    // ---------------------------------------------------------------- fingers

    override fun claim(x: Float, y: Float, kind: PointerKind): Boolean {
        if (gone || isLeaving || kind != PointerKind.FINGER || canvas.isPenNear) return false
        see()
        if (!isHit(x, y) && !isCross(x, y)) return false
        onCross = isCross(x, y)
        // the paper may be another one than when it was laid down
        state.grid = ps.printedLines.forEngine()
        state.dragBegin(x, y)
        changed(moved = false)
        return true
    }

    private var onCross = false

    /** The whole triangle, and a little more around it while it is small. */
    private fun isHit(x: Float, y: Float): Boolean {
        val a = Math.toRadians(state.turn.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        val dx = x - sight.screenX(state.x)
        val dy = y - sight.screenY(state.y)
        val along = dx * c + dy * s
        val up = dx * s - dy * c
        val high = SetSquareShape.HALF_MM * SetSquareShape.PT_PER_MM * sight.scale
        val more = if (high < SMALL_DP * density) AROUND_DP * density else 0f
        return up >= -more && abs(along) + up <= high + more * SQRT2
    }

    private fun isCross(x: Float, y: Float): Boolean {
        val r = CROSS_TARGET_DP / 2 * density
        return steps.level >= PrintSteps.FIVES && abs(x - crossX()) <= r && abs(y - crossY()) <= r
    }

    private fun crossX(): Float = Math.toRadians(state.turn.toDouble()).let { a ->
        sight.screenX(state.x + SetSquareShape.PT_PER_MM * (crossRight * cos(a) + crossUp * sin(a)).toFloat())
    }

    private fun crossY(): Float = Math.toRadians(state.turn.toDouble()).let { a ->
        sight.screenY(state.y + SetSquareShape.PT_PER_MM * (crossRight * sin(a) - crossUp * cos(a)).toFloat())
    }

    override fun move(x: Float, y: Float) {
        if (gone) return
        canvas.sight(ps, sight)
        state.dragMove(x, y)
        followPill()
        changed(moved = true)
    }

    override fun pairBegin(x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
        if (gone || isLeaving) return false
        canvas.sight(ps, sight)
        onCross = false
        state.lastLine = lines.directionOn(ps)
        state.pairBegin(x0, y0, x1, y1)
        sayAngle()
        changed(moved = true)
        return true
    }

    override fun pairMove(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (gone) return
        canvas.sight(ps, sight)
        state.pairMove(x0, y0, x1, y1)
        sayAngle()
        changed(moved = true)
    }

    override fun pairEnd(x: Float, y: Float) {
        if (gone) return
        canvas.sight(ps, sight)
        state.pairEnd(x, y)
        sayAngle()
        letAngleGo()
        changed(moved = true)
    }

    override fun end(x: Float, y: Float, vx: Float, vy: Float, tap: Boolean, cancelled: Boolean) {
        if (gone || state.fingers == 0) return
        canvas.sight(ps, sight)
        val turned = state.fingers == 2
        when {
            tap && onCross && !cancelled -> {
                canvas.feel(Tick.OFF)
                leave()
                return
            }
            tap -> state.takeBack()
            cancelled -> state.cancel()
            else -> state.end(vx, vy)
        }
        if (turned) {
            sayAngle()
            letAngleGo()
        }
        if (isLeaving) {
            left()
            return
        }
        followPill()
        speak()
        changed(moved = true)
        keepPicture()
    }

    // ---------------------------------------------------------------- the pill

    private fun sayAngle() {
        val degrees = state.degrees
        if (degrees != said || says != Says.ANGLE) angleText = "$degrees°"
        said = degrees
        says = Says.ANGLE
        pillAt(NativeEngine.SET_SQUARE_LONG_EDGE, drawing = false)
        pill.show(angleText, place, state.sign)
    }

    private fun letAngleGo() = pill.letGo {
        says = Says.NOTHING
        state.angleRead()
        changed(moved = false)
    }

    private fun pillAt(edge: Int, drawing: Boolean) {
        placeEdge = edge
        placeDrawing = drawing
        placePill()
    }

    private fun followPill() {
        if (says != Says.NOTHING) placePill()
    }

    /** From the middle of the edge in use into the glass; while he draws never to where the hand lies. */
    private fun placePill() {
        val pxPerMm = SetSquareShape.PT_PER_MM * sight.scale
        val a = Math.toRadians(state.turn.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        // the middle of the edge, and the way into the glass, both with y towards the tip
        val mx: Float
        val my: Float
        val nx: Float
        val ny: Float
        when (placeEdge) {
            NativeEngine.SET_SQUARE_LEFT_EDGE -> {
                mx = -SetSquareShape.HALF_MM / 2
                my = SetSquareShape.HALF_MM / 2
                nx = 1 / SQRT2
                ny = -1 / SQRT2
            }
            NativeEngine.SET_SQUARE_RIGHT_EDGE -> {
                mx = SetSquareShape.HALF_MM / 2
                my = SetSquareShape.HALF_MM / 2
                nx = -1 / SQRT2
                ny = -1 / SQRT2
            }
            else -> {
                mx = 0f
                my = 0f
                nx = 0f
                ny = 1f
            }
        }
        var inX = nx * c + ny * s
        var inY = nx * s - ny * c
        if (placeDrawing) {
            val turnRound = if (abs(inY) < UPRIGHT) inX > 0f else inY > 0f
            if (turnRound) {
                inX = -inX
                inY = -inY
            }
        }
        val least = PILL_CLEAR_DP + abs(inX) * PILL_HALF_WIDTH_DP + abs(inY) * PILL_HALF_HEIGHT_DP
        val h = min(PILL_MOST_DP, max(least, PILL_MM * kNow())) * density
        place.x = sight.screenX(state.x) + (mx * c + my * s) * pxPerMm + inX * h
        place.y = sight.screenY(state.y) + (mx * s - my * c) * pxPerMm + inY * h
        place.dx = -inY
        place.dy = inX
    }

    // ---------------------------------------------------------------- strokes

    override fun onStrokeStarting(ps: PageSlot?): Boolean {
        if (gone) return false
        see()
        val moves = state.isMoving || steps.isMoving
        settlePrint()
        state.stand()
        steps.stand()
        if (state.phase == SetSquareState.Phase.GONE) {
            leaveNow()
            return false
        }
        viewMoves = false
        if (moves) {
            canvas.redraw(pages = true)
            speak()
        }
        keepPicture()
        // it has nothing that could be closed
        return false
    }

    /** The pen runs along [edge] from now on. */
    fun caught(edge: Int, silent: Boolean) {
        said = -1
        widest = length(WIDEST_TENTHS)
        look(look)
        painter.prepareInk(look)
        pillAt(edge, drawing = true)
        if (!silent) canvas.feel(Tick.SOFT)
    }

    /** The line along [edge] covers [from] to [to] mm, counted from the middle of the edge. */
    fun drawn(edge: Int, from: Float, to: Float) {
        if (gone) return
        if (edge == NativeEngine.SET_SQUARE_LONG_EDGE && (from != state.inkedFrom || to != state.inkedTo || state.inked == 0f)) {
            state.ink(from, to)
            canvas.redrawInk()
        }
        if (to - from < SAID_FROM_MM) return
        val tenths = (to - from).roundToInt()
        if (tenths == said && pill.isShown) return
        said = tenths
        says = Says.LENGTH
        pillAt(edge, drawing = true)
        pill.show(length(tenths), place, widest = widest)
    }

    private fun length(tenths: Int): String = "${measureNumber(tenths / 10.0, decimals = 1, always = 1)} cm"

    /** The line has ended; [kept] = it is ink now. */
    fun drawnTo(kept: Boolean) {
        if (gone) return
        if (says != Says.LENGTH || !kept) {
            if (says == Says.LENGTH) pill.hide()
            says = Says.NOTHING
            state.inkRead(now = !kept)
            marksChanged()
            return
        }
        pill.letGo {
            says = Says.NOTHING
            state.inkRead()
            marksChanged()
        }
    }

    // ---------------------------------------------------------------- going, and TalkBack

    /** It goes where it lies. */
    fun leave() {
        if (gone || isLeaving) return
        state.leave()
        left()
    }

    private fun left() {
        if (says != Says.NOTHING) pill.hide()
        spoken = null
        onLeaves(this)
        changed(moved = true)
        // without animations it has gone at once
        if (state.phase == SetSquareState.Phase.GONE) leaveNow()
    }

    private fun leaveNow() {
        if (gone) return
        gone = true
        if (says != Says.NOTHING) pill.hide()
        spoken = null
        picture.show(null)
        if (!isLeaving) onLeaves(this)
        onGone(this)
        canvas.redraw(pages = true)
    }

    override fun onPageGone(pageId: String) {
        if (pageId == ps.id) leaveNow()
    }

    /** Turns it by whole degrees, clockwise, without fingers (TalkBack). */
    fun turnBy(degrees: Int) {
        if (gone || isLeaving || state.fingers != 0) return
        canvas.sight(ps, sight)
        state.turnBy(degrees)
        sayAngle()
        letAngleGo()
        speak()
        changed(moved = true)
    }

    private fun speak() {
        val r = SetSquareShape.HALF_MM * SetSquareShape.PT_PER_MM * sight.scale
        val a = Math.toRadians(state.pose[2].toDouble())
        val c = cos(a).toFloat() * r
        val s = sin(a).toFloat() * r
        val x = sight.screenX(state.pose[0])
        val y = sight.screenY(state.pose[1])
        val area = Rect(x + min(-abs(c), s), y + min(-abs(s), -c), x + max(abs(c), s), y + max(abs(s), -c))
        val half = CROSS_TARGET_DP / 2 * density
        val up = crossUp / SetSquareShape.HALF_MM
        val right = crossRight / SetSquareShape.HALF_MM
        val crossX = x + c * right + s * up
        val crossY = y + s * right - c * up
        spoken = Spoken(
            state.degrees, state.sign, area,
            if (steps.level < PrintSteps.FIVES) null else Rect(crossX - half, crossY - half, crossX + half, crossY + half),
        )
    }

    companion object {
        /** Its height among the guests of a page: handles of a graph lie above it. */
        const val Z = 10

        /** The middle of the pill stands so far from the edge: mm of the page, but not farther than this (dp). */
        private const val PILL_MM = 24f
        private const val PILL_MOST_DP = 144f

        /** Its shadow stays clear of a line along the edge, which is drawn beside Compose then ([InkStage]); dp. */
        private const val PILL_CLEAR_DP = 46f
        private const val PILL_HALF_WIDTH_DP = 50f
        private const val PILL_HALF_HEIGHT_DP = 22f

        /** From this length (mm) the pill says how long the line is. */
        private const val SAID_FROM_MM = 2f

        /** All digits are of the same width. */
        private const val WIDEST_TENTHS = 100

        /** Within 3 degrees of upright there is no upper side of an edge: sin 3°. */
        private const val UPRIGHT = 0.0523f

        /** Lower than this on the screen it can be taken hold of a little beside it. */
        private const val SMALL_DP = 160f
        private const val AROUND_DP = 8f
        const val CROSS_TARGET_DP = 48f
        private const val SQRT2 = 1.4142135f
        private const val FAR = 1e7f
    }
}

/**
 * The set square of one canvas, whether it lies there or not. The editor holds one for each canvas
 * and as long as the notebook is open; its [assist] is one of the [StrokeAssists] of that canvas.
 * Main thread.
 *
 * [turn on][set] looks for a free place first, off the main thread, so the glass comes a frame or
 * two later; [isOn] says at once what the switch shows.
 */
@Stable
internal class SetSquares(private val canvas: SetSquareCanvas, private val guests: PageGuests, private val pill: MeasurePillState) {
    /** What the switch says: it lies on the page or is on its way. False as soon as it begins to go. */
    var isOn by mutableStateOf(false)
        private set

    /** The one that lies there; null while there is none and from the moment it begins to go. */
    var square by mutableStateOf<SetSquare?>(null)
        private set
    private var coming: Job? = null
    private val lines = LastLines()
    private val sight = PageSight()

    /** It lies on a page, but its middle is out of sight. */
    val isElsewhere: Boolean
        get() {
            val pose = square?.also { canvas.sight(it.ps, sight) }?.pose ?: return false
            val a = Math.toRadians(pose[2].toDouble())
            val x = sight.screenX(pose[0] + sin(a).toFloat() * MIDDLE)
            val y = sight.screenY(pose[1] - cos(a).toFloat() * MIDDLE)
            return x < 0f || x > canvas.width || y < 0f || y > canvas.height
        }

    /** Leads strokes along its edges. */
    val assist: StrokeAssist = SetSquareAssist({ square }, lines)

    /**
     * The switch. [taken] is what of the canvas is covered by the pills at the top, the toolbar and
     * a keyboard (px of the canvas). One that lies out of sight is brought here as it was turned. The
     * haptic belongs to the switch itself.
     */
    fun set(on: Boolean, taken: List<Rect> = emptyList()) {
        val far = square?.takeIf { on && isElsewhere }
        if (on == isOn && far == null) return
        val turn = far?.pose?.get(2) ?: 0f
        if (isOn) putAway()
        if (!on) return
        val ps = canvas.page() ?: return
        isOn = true
        val job = canvas.scope.launch(start = CoroutineStart.LAZY) {
            try {
                find(ps, taken, turn)
            } finally {
                // it could not be laid down: the switch does not say it is there
                if (square == null && coming === coroutineContext[Job]) isOn = false
            }
        }
        coming = job
        job.start()
    }

    private suspend fun find(ps: PageSlot, taken: List<Rect>, turn: Float) {
        val sight = PageSight()
        canvas.sight(ps, sight)
        val width = canvas.width
        val height = canvas.height
        val grid = ps.printedLines
        val ink = canvas.ink(ps)
        val spot = withContext(canvas.worker) { freeSpot(sight, width, height, grid, ink, taken) }
        // the view may have moved meanwhile: the place on the page counts
        if (!canvas.isThere(ps)) return
        // turned around its middle, it stays where the place is
        val a = Math.toRadians(turn.toDouble())
        val x = sight.pageX(spot.x) - sin(a).toFloat() * MIDDLE
        val y = sight.pageY(spot.y) - (1 - cos(a).toFloat()) * MIDDLE
        lay(ps, x, y, grid.forEngine(), turn, isCrossInner(sight.screenX(x), sight.screenY(y), a, sight.scale, Rect(0f, 0f, width.toFloat(), height.toFloat()), taken))
    }

    /**
     * With the zero mark at ([x], [y]) in the [window] (px) and the glass turned by [a] (radians), the cross would lie
     * behind a bar or out of sight between the ring and the tip, but not within the ring.
     */
    private fun isCrossInner(x: Float, y: Float, a: Double, scale: Float, window: Rect, taken: List<Rect>): Boolean {
        val mm = SetSquareShape.PT_PER_MM * scale
        val r = SetSquare.CROSS_TARGET_DP / 2 * canvas.density
        fun isFree(right: Float, up: Float): Boolean {
            val at = Rect(Offset(x + mm * (right * cos(a) + up * sin(a)).toFloat(), y + mm * (right * sin(a) - up * cos(a)).toFloat()), r)
            return at.left >= window.left && at.top >= window.top && at.right <= window.right && at.bottom <= window.bottom && taken.none(at::overlaps)
        }
        return !isFree(0f, SetSquareShape.CROSS_MM) && isFree(SetSquareShape.INNER_CROSS_X_MM, SetSquareShape.INNER_CROSS_Y_MM)
    }

    private fun freeSpot(sight: PageSight, width: Int, height: Int, grid: PrintedGrid, ink: InkMap, taken: List<Rect>): FreeSpot {
        val view = Rect(0f, 0f, width.toFloat(), height.toFloat())
        val page = if (sight.isBoard) view else Rect(max(0f, sight.left), max(0f, sight.top), min(view.right, sight.right), min(view.bottom, sight.bottom))
        val area = FreeArea(page, taken, FreeArea.GAP_DP * canvas.density)
        val crossings = grid.crossings(sight.left, sight.top, sight.scale, page, FreePlace.CLOSEST_CELLS * ink.cell)
        val mm = SetSquareShape.PT_PER_MM * sight.scale
        // Not a hair's breadth from a drawing, where that is possible. On a phone that lies it is higher than what is free: then
        // the long edge has its place, that is what it was fetched for, and the cross comes down into the ring ([isCrossInner]).
        return FreePlace(ink.grown(CLEAR_MM * mm), area).forSetSquare(crossings, mm).takeIf { it.isFree }
            ?: FreePlace(ink, area).forSetSquare(crossings, mm)
    }

    private fun lay(ps: PageSlot, x: Float, y: Float, grid: FloatArray?, turn: Float, isCrossInner: Boolean) {
        val s = SetSquare(
            ps, canvas, pill, lines,
            onLeaves = { if (it === square) { square = null; isOn = false } },
            onGone = { guests.remove(it) },
        )
        square = s
        guests.add(s)
        s.come(x, y, grid, turn, isCrossInner)
    }

    /** The switch or TalkBack: it goes. */
    fun putAway() {
        coming?.cancel()
        coming = null
        isOn = false
        square?.leave()
        square = null
    }

    private companion object {
        /** So far away from everything it is laid down, where there is such a place; mm of the page. */
        const val CLEAR_MM = 3f

        /** From its zero mark up to its middle, pt of the page. */
        const val MIDDLE = FreePlace.SQUARE_MIDDLE_MM * SetSquareShape.PT_PER_MM
    }
}

/** [SetSquareCanvas] of the real canvas. */
internal class SetSquareOnController(private val c: CanvasEditorController) : SetSquareCanvas {
    override val density: Float get() = c.density
    override val scope: CoroutineScope get() = c.scope
    override val width: Int get() = c.viewport.width
    override val height: Int get() = c.viewport.height

    override fun page(): PageSlot? = if (c.viewport.hasSize) c.slots.getOrNull(c.viewport.centerPage()) else null

    override fun isThere(ps: PageSlot): Boolean = c.slot(ps.id) === ps

    override fun sight(ps: PageSlot, into: PageSight) {
        val vp = c.viewport
        into.set(vp.screenX(c.pageLeft(ps)), vp.screenY(c.pageTop(ps)), vp.scale, vp.width.toFloat(), vp.height.toFloat(), ps.clipW, ps.clipH)
    }

    override suspend fun ink(ps: PageSlot): InkMap = c.inkInView(ps, of = SetSquare::class.java)

    override fun redraw(pages: Boolean) {
        if (pages) c.invalidate() else c.host?.invalidateOverlay()
    }

    override fun redrawInk() {
        c.host?.ink?.onInkChanged()
    }

    override fun requestFrame() = c.requestFrame()

    override fun feel(tick: Tick) = c.feel(tick)

    override val isPenNear: Boolean get() = c.stylus.isNear(SystemClock.uptimeMillis())
}

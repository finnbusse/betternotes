package de.finnbusse.betternotes.feature.editor.graph

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.HeldLook
import de.finnbusse.betternotes.feature.editor.canvas.PageGuest
import de.finnbusse.betternotes.feature.editor.canvas.PageHandle
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.feature.editor.chrome.PILL_FROM_HANDLE_DP
import de.finnbusse.betternotes.feature.editor.chrome.PillForm
import de.finnbusse.betternotes.feature.editor.chrome.PillPlace
import de.finnbusse.betternotes.feature.editor.chrome.PillSide
import de.finnbusse.betternotes.feature.editor.chrome.PlaceAbove
import de.finnbusse.betternotes.feature.editor.chrome.PlaceBeside
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/**
 * A graph that is being built or changed, on its page: its ink before it is ink, the four handles at the
 * ends of the axes, the points of tangents, the sliders of its letters, and the point a finger has on a
 * curve. One is made for each [GraphSession] and thrown away with it; [GraphBuilder] does that.
 *
 * **Showing.** [sync] looks at the session and draws what is different; call it whenever something
 * in it has changed. The curves glide there with the frames of the canvas ([step]), each frame is
 * drawn by the engine on a background thread and shown when it is there. When nothing moves
 * nobody asks for a frame.
 *
 * **Touching.** A finger or mouse takes, in this order: the nearest handle, point of a tangent or knob; a
 * curve, along which a point runs that says where it is; a slider, to move it or to type its value; and a
 * graph that is not ink yet as a whole. A tap on a curve leaves a cross. The pen writes, unless it starts
 * on a handle, a point or a knob. A second finger does nothing while an axis or a tangent is held;
 * everything else the canvas takes back and zooms the page ([letsPinch]), as everywhere.
 *
 * **Ink that is open again.** With [ink] the first picture is what the ink looks like, and nothing else is
 * shown before no picture of the pages has the ink any more: nothing is there twice, and nothing is missing.
 *
 * @param drawn the ends of axes that are ink already, when functions are added to them
 * @param exact the pen writes ink that keeps its colour on every ground
 * @param background where the engine draws; one [Runnable] at a time
 * @param main takes the pictures back to the main thread
 * @param ink null for a graph that has never been ink
 * @param was what the ink looks like, when [session] is something else already
 */
internal class PlotGuest(
    val session: GraphSession,
    private val canvas: PlotCanvas,
    private val pill: MeasurePillState,
    private val drawn: PlotArea? = null,
    private val exact: Boolean = false,
    background: Executor = Dispatchers.Default.limitedParallelism(1).asExecutor(),
    main: Executor = Handler(Looper.getMainLooper()).let { handler -> Executor { handler.post(it) } },
    engine: PlotOutlines = PlotOutlines.Native,
    isEverywhere: (String) -> Boolean = NativeEngine::plotIsEverywhere,
    private val asks: CurveAsks = CurveAsks.Native,
    private val ink: OpenInk? = null,
    private val was: PlotSheet? = null,
) : PageGuest {
    /** ANSWERING: only its handles are there, the tap that opens it may be the first of two. */
    private enum class Phase { ANSWERING, WAITING, HERE, LEAVING, LANDING, GONE }

    /** The point of a tangent while it is on the page. */
    private class Point(val line: GraphLine.Tangent) {
        val look = HeldLook()
    }

    /** The point on a curve that a finger has, or has let go a moment ago, at ([x], [y]) in units of the axes. */
    private class Reading(val line: GraphLine) {
        val look = HeldLook().apply { held = true }
        val fade = Fade(1f)
        var x = 0.0
        var y = 0.0
    }

    /** What a pointer has. */
    private sealed interface Hold {
        class End(val end: AxisEnd) : Hold
        class Tangent(val line: GraphLine.Tangent) : Hold
        class Knob(val letter: Char) : Hold
        class Curve(val line: GraphLine) : Hold

        /** A slider; it [moves] when the finger has gone far enough. */
        class Slide(val letter: Char, val part: SliderPart) : Hold {
            var moves = false
        }

        data object Whole : Hold
    }

    override val z get() = Z

    /** It has faded out, or the page shows its ink: it can be taken away. */
    var onGone: () -> Unit = {}

    /** Its page is no longer there. */
    var onPageLost: () -> Unit = {}

    /** Asked at a touch: something else is held, a key for instance, and nothing here answers. */
    var isBlocked: () -> Boolean = { false }

    /** The first picture is there: an ink that is open again can be taken off the page. */
    var onShown: () -> Unit = {}

    /** Two taps have meant the page. */
    var onTwoTaps: () -> Unit = {}

    /** "This value is to be typed": name or value of the slider of a letter was tapped. */
    var onType: (Char) -> Unit = session::openValue

    private var phase = Phase.WAITING
    private var sheet: PlotSheet? = null
    private val glide = PlotGlide(isEverywhere)
    private val haste = Haste()
    private val painter = PlotPainter()
    private val drawer = PlotDrawer(background, main, engine, ::take)

    /** All of it, and the handles alone. */
    private val presence = Fade(0f)

    /** New axes come when the menu they were chosen in has faded; so many seconds are left until then. */
    private var comesIn = if (ink == null && was == null) MENU_GOES_S else 0f
    private val handles = Fade(1f)

    /** The handles on the left and below, which are not shown when the page is small. */
    private val outer = Fade(1f)

    /** The handle at the top, which makes room for a pill above the graph. */
    private val upper = Fade(1f)

    private val sliders = OpenSliders(session, canvas, exact, ::glidesNow, engine::reach)

    private val looks = Array(AxisEnd.entries.size) { HeldLook() }
    private val points = ArrayList<Point>()
    private val handle = PageHandle(canvas.density)
    private val at = FloatArray(2)
    private val room = RectF()
    private var landed: InsertedInk? = null
    private var waited = 0f

    /** What the ink looks like that is open. */
    private var first: PlotPicture? = null

    /** The same as a sheet; null before it was drawn. */
    var firstSheet: PlotSheet? = null
        private set

    /** The session is shown as soon as the ink is out of the pages. */
    private var waits = false

    /** It looks like its ink again and is about to go: nothing else is shown any more. */
    private var isOld = false

    /** Since when a finger can take something, in ms. */
    private var hereMs = 0L

    // What is held, and where it was when it was taken.
    private var hold: Hold? = null
    private var startX = 0f
    private var startY = 0f
    private var startOriginX = 0f
    private var startOriginY = 0f
    private var startTicks = 0
    private var lastX = 0f
    private var movedMs = 0L
    private var numbersOf: PlotArea? = null

    /** Cancels what happens when the finger has rested for a moment, and when a knob it has let go has been seen. */
    private var restComes: (() -> Unit)? = null

    /** Nothing has changed since what is held has rested for a moment. */
    private var isAtRest = false
    private var shrinkComes: (() -> Unit)? = null

    // A finger on a curve, and what it has left there.
    private val run = CurveRun(asks)
    private val runLook = RunLook(canvas.density)
    private var reading: Reading? = null
    private var places: Map<GraphLine, FoundPlaces> = emptyMap()
    private val said = DoubleArray(SAID)

    /** Something was caught as soon as the finger came down. */
    private var caughtAtOnce = false

    /** The tap that was the last thing on a curve. */
    private var tappedMs = Long.MIN_VALUE / 2
    private var tappedX = 0f
    private var tappedY = 0f

    /** It has set or removed a cross. */
    private var hasSet = false

    /** The lines of the paper it can fall into, as they are when a finger comes, and their distances; 0 where nothing is printed. */
    private var grid = canvas.grid
    private val columns get() = if (grid.printedX) grid.dx else 0f
    private val rows get() = if (grid.printedY) grid.dy else 0f

    /** What it has fallen into last: a crossing, or a tick for a tangent. NaN: nothing. */
    private var caughtX = Float.NaN
    private var caughtY = Float.NaN

    /** The pill of a handle, and that of a point on a curve: it stands above the graph. */
    private val besideHandle = PlaceBeside(PillSide.ABOVE, PILL_FROM_HANDLE_DP * canvas.density)
    private val aboveGraph = PlaceAbove()

    /** What the pill speaks of, also while it is only still there to be read. */
    private var spoken: Hold? = null

    /** The centres of the four handles on the screen, by [AxisEnd], once the view rests; for TalkBack. Empty without handles. */
    var nodes: List<Offset> by mutableStateOf(emptyList())
        private set

    /** The curves, and the sliders that are there, for a screen reader; empty as long as none listens. */
    var curves: List<CurveNode> by mutableStateOf(emptyList())
        private set
    var sliderNodes: List<SliderNode> by mutableStateOf(emptyList())
        private set
    var isListenedTo = false
        set(value) {
            if (field == value) return
            field = value
            settleNodes()
        }

    override val letsPinch: Boolean get() = hold.let { it != null && it !is Hold.End && it !is Hold.Tangent }

    /** With "Remove animations" everything is there at once, and while the pen writes nothing takes its time. */
    private val glides: Boolean get() = hold == null && glidesNow()

    private fun glidesNow() = ValueAnimator.areAnimatorsEnabled() && !canvas.isWriting

    /** How a frame of a glide or a pull asks for the room of a line; the session has no page of its own. */
    init {
        session.sliderRoom = sliders::hasRoom
        canvas.lookAround(session.originX, session.originY)
        if (session.isReopened) presence.to(1f, glide = false)
    }

    // ----------------------------------------------------------------------------- showing

    /** Only the handles come, and nothing answers a finger: the tap that opens it may still be the first of two. */
    fun answer() {
        phase = Phase.ANSWERING
        sheet = PlotSheet.of(session, drawn, exact)
        handles.to(0f, glide = false)
        handles.to(1f, ValueAnimator.areAnimatorsEnabled())
        canvas.redraw()
        canvas.requestFrame()
    }

    /** The handles go, or come back: while another graph has its own, which was tapped and is about to open in its place. */
    fun showHandles(shown: Boolean) {
        if (phase != Phase.HERE) return
        handles.to(if (shown) 1f else 0f, ValueAnimator.areAnimatorsEnabled())
        canvas.requestFrame()
    }

    /** It was the only tap: from now on the graph is shown. */
    fun open() {
        if (phase != Phase.ANSWERING) return
        phase = Phase.WAITING
        sheet = null
        sync()
    }

    /** Shows the session as it is now. Cheap when nothing is different. */
    fun sync() = sync(rests = false)

    /** [rests]: what is different comes of a finger that lies still, and it goes on resting. */
    private fun sync(rests: Boolean) {
        if (phase == Phase.ANSWERING || phase == Phase.LEAVING || phase == Phase.LANDING || phase == Phase.GONE) return
        // somebody else has dropped what is held: an undo, or the end of the graph
        if (hold.let { it != null && it !is Hold.Curve && (it !is Hold.Slide || it.moves) } && !session.isHeld) lost()
        // a graph in the hand is only drawn elsewhere; what was typed meanwhile comes when it is let go
        if (hold == Hold.Whole) return
        if (sheet != null && ink != null && (first == null || !ink.isOut)) {
            waits = true
            return
        }
        waits = false
        var next = was?.takeIf { sheet == null } ?: PlotSheet.of(session, drawn, exact) ?: return
        if (next.letters.any { it.x == null }) {
            sliders.placeNew(next.area)
            next = PlotSheet.of(session, drawn, exact) ?: return
        }
        if (next == sheet) return
        sheet = next
        glide.show(next, !haste.step(canvas.now) && glides && painter.axes != null)
        sliders.show(next, glide)
        points.removeAll { p -> next.curves.none { it.line === p.line } }
        for (c in next.curves) if (c.line is GraphLine.Tangent && points.none { it.line === c.line }) points += Point(c.line)
        // the curve below a point that nobody holds has changed
        if (reading != null && hold !is Hold.Curve) forgetReading()
        if (!rests) isAtRest = false
        ask()
        if (!rests) restLater()
        canvas.requestFrame()
    }

    /** Lets the engine draw what is to be seen now. The numbers of the axes stay while something moves under a finger, and give way to the curves when it rests. */
    private fun ask() {
        val h = hold
        val pulled = pulledLines()
        val keeps = !isAtRest && pulled != null
        glide.frame(
            if (h is Hold.End) numbersOf else null, keepsAxes = keeps, fades = h == null || isAtRest, painter.movedX, painter.movedY,
            sliders.frames(), if (keeps) pulled.orEmpty() else emptyList(), steps(),
        )?.let(drawer::draw)
    }

    /** The lines whose names go along with what a finger pulls on the page or in a line; null when it pulls nothing that leaves the axes as they are. */
    private fun pulledLines(): List<GraphLine>? {
        val h = hold
        val grip = session.pulled
        val letter = if (h is Hold.Knob) h.letter else grip?.letter
        return when {
            letter != null -> curvesWith(letter)
            h is Hold.Tangent -> emptyList()
            h != null || grip == null || grip.line is GraphLine.Axis -> null
            else -> sheet?.curves.orEmpty().filter { it.line.function === grip.line.function }.map { it.line }
        }
    }

    /** Something is held under which curves or axes move: a digit in their way is read all the same. */
    private fun isPulling() = hold.let { it is Hold.Knob || it is Hold.Tangent || it is Hold.End } || session.pulled != null

    override fun onPagesDrawn() {
        // without tiles that have its ink: what has changed meanwhile can be drawn
        if (waits && first != null && ink?.isOut == true) canvas.requestFrame()
    }

    /** The lines a slider moves. */
    private fun curvesWith(letter: Char): List<GraphLine> = sheet?.curves.orEmpty().filter { c -> PlotTerms.values(c.term).any { it[0] == letter } }.map { it.line }

    /** How many dots of the screen the x axis is long, in steps that do not change with every little zoom. */
    private fun steps(): Int {
        val r = session.range
        return (ceil((r.right - r.left) * session.tickX * canvas.scale / STEPS).toInt() * STEPS).coerceIn(STEPS, MOST_STEPS)
    }

    /** When a finger that pulls something rests for a moment, numbers and names go where they belong. */
    private fun restLater() {
        restComes?.invoke()
        restComes = null
        if (!isPulling()) return
        restComes = canvas.later(KnobPull.REST_MS) {
            restComes = null
            isAtRest = true
            if (hold is Hold.End) numbersOf = sheet?.area
            ask()
        }
    }

    /** A picture has come from the engine. */
    private fun take(picture: PlotPicture) {
        if (phase == Phase.GONE || isOld) return
        if (ink != null && first == null) {
            first = picture
            firstSheet = sheet
        }
        show(picture)
        // the session may be something else than its ink already
        if (picture === first) sync()
    }

    private fun show(picture: PlotPicture) {
        val glide = ValueAnimator.areAnimatorsEnabled()
        painter.show(picture, glide && picture.fades && !canvas.isWriting)
        sliders.take(picture.letters)
        places = picture.places
        if (phase == Phase.WAITING) {
            phase = Phase.HERE
            hereMs = canvas.now
            presence.to(1f, glide)
            settleHandles()
            onShown()
        }
        canvas.redraw()
        if (!painter.isResting || !presence.isResting) canvas.requestFrame()
        if (phase != Phase.HERE) return
        hold?.let(::lookAtPlaces)
        val before = session.crosses
        session.crossesAre(picture.crosses)
        if (session.crosses !== before) sync()
        if (this.glide.isResting && hold == null) settleHandles()
    }

    override fun step(dt: Float): Boolean {
        if (phase == Phase.GONE) return false
        var moves = false
        if (waits) sync()
        if (!glide.isResting) {
            if (glide.step(dt)) moves = true
            // also the last one, which stays
            ask()
        }
        if (painter.step(dt)) moves = true
        if (hold is Hold.Knob) {
            follow(session.waitKnob(canvas.now), 0f)
            if (session.isKnobMovingOn || canvas.now - movedMs <= KnobPull.REST_MS) moves = true
        }
        if (sliders.step(dt, ::ask)) moves = true
        if (phase == Phase.HERE && comesIn > 0f && glides) {
            comesIn -= dt
            moves = true
        } else if (presence.step(dt)) moves = true
        if (handles.step(dt)) moves = true
        if (outer.step(dt)) moves = true
        if (upper.step(dt)) moves = true
        for (i in looks.indices) if (looks[i].step(dt)) moves = true
        for (i in points.indices) if (points[i].look.step(dt)) moves = true
        if (stepReading(dt)) moves = true
        val isLanding = phase == Phase.LANDING
        if (isLanding) {
            waited += dt
            val isShown = landed?.let(canvas::isShown) ?: ink?.isBack ?: true
            if (!isShown && waited < LONGEST_LANDING_S) return true
            if (!moves) go()
        } else if (phase == Phase.LEAVING && !moves) {
            go()
        }
        return moves
    }

    private fun stepReading(dt: Float): Boolean {
        val r = reading
        var moves = false
        val view = viewOf()
        if (view != null && (r != null || hold is Hold.Tangent)) {
            val x = r?.x ?: run.point.x
            val y = r?.y ?: run.point.y
            if (runLook.step(dt, (x * view.dpX).toFloat(), (-y * view.dpY).toFloat(), glidesNow())) moves = true
        }
        if (r == null) return moves
        if (r.look.step(dt)) moves = true
        if (r.fade.step(dt)) moves = true
        if (r.fade.target == 0f && r.fade.isResting) reading = null
        return moves
    }

    private fun go() {
        phase = Phase.GONE
        drawer.close()
        mask?.recycle()
        mask = null
        canvas.redraw()
        onGone()
    }

    /** It is not wanted any more: it fades out, then [onGone] is called. Of ink that is open again only the handles go. */
    fun leave() {
        if (phase == Phase.GONE || phase == Phase.LANDING) return
        release()
        forgetReading()
        val glides = ValueAnimator.areAnimatorsEnabled()
        val old = first
        val before = firstSheet
        if (phase == Phase.ANSWERING || ink != null && old == null) {
            phase = Phase.LEAVING
            handles.to(0f, glides)
        } else if (old != null && before != null) {
            // it looks like its ink again, until the pages have that
            phase = Phase.LANDING
            isOld = true
            glide.show(before, glide = false)
            sliders.show(before, glide)
            show(old)
            land()
        } else {
            phase = Phase.LEAVING
            presence.to(0f, glides)
        }
        settleHandles()
        canvas.redraw()
        canvas.requestFrame()
    }

    /**
     * It is ink now. Its preview stays until the pages show it themselves, so that nothing
     * flickers; only the handles go. Then [onGone] is called.
     *
     * @param inserted null for ink that was open and is closed again
     */
    fun land(inserted: InsertedInk? = null) {
        release()
        forgetReading()
        if (!glide.isResting && phase == Phase.HERE) {
            glide.finish()
            ask()
        }
        phase = Phase.LANDING
        landed = inserted
        presence.to(1f, glide = false)
        handles.to(0f, ValueAnimator.areAnimatorsEnabled())
        settleHandles()
        canvas.requestFrame()
    }

    override fun draw(canvas: Canvas) {
        val page = this.canvas
        if (phase == Phase.GONE) return
        if (phase != Phase.WAITING && phase != Phase.ANSWERING && painter.axes != null) {
            canvas.save()
            landed?.let { page.clipOutShown(canvas, it) } ?: ink?.clipOut(canvas)
            canvas.translate(page.screenX(0f), page.screenY(0f))
            canvas.scale(page.scale, page.scale)
            if (page.pageWidth > 0f) canvas.clipRect(0f, 0f, page.pageWidth, page.pageHeight)
            val rim = if (isPulling()) RIM_DP * page.density / page.scale else 0f
            sliders.draw(canvas, page.ground, presence.value)
            painter.draw(canvas, page.ground, glide.curves, presence.value, exact, rim)
            canvas.restore()
        } else if (!session.isReopened) {
            return
        }
        val alpha = presence.value * handles.value
        if (alpha > 0f) {
            for (i in points.indices) drawPoint(canvas, points[i], alpha)
            drawReading(canvas, alpha)
            if (!session.adding) drawHandles(canvas, alpha)
        }
        if (phase == Phase.HERE) sliders.drawLarge(canvas, page.ground)
        followPill()
    }

    /** The point a finger has on a curve, and the small ones it can catch. */
    private fun drawReading(canvas: Canvas, alpha: Float) {
        val h = hold
        val line = (h as? Hold.Curve)?.line ?: (h as? Hold.Tangent)?.line?.function
        if (line != null) {
            val x = this.canvas.screenX(session.originX)
            val y = this.canvas.screenY(session.originY)
            runLook.drawDots(canvas, x, y, this.canvas.density, colour(line), session.paper, isLow())
        }
        val r = reading ?: return
        if (!toScreen(r.x, r.y, at)) return
        runLook.drawPoint(canvas, at[0], at[1], colour(r.line), session.paper, r.look.value, alpha * r.fade.value, isLow())
    }

    private fun colour(line: GraphLine): Int = painter.colour(line, line.function.argb)

    /** The graph is so low that a large point would hide most of what one wants to see. */
    private fun isLow() = session.range.let { it.top - it.bottom } * session.tickY * canvas.scale < RunLook.SMALL_GRAPH_DP * canvas.density

    private fun drawPoint(canvas: Canvas, point: Point, alpha: Float) {
        if (!pointAt(point.line, at)) return
        val moving = glide.curves
        for (i in moving.indices) {
            val m = moving[i]
            if (m.curve.line !== point.line) continue
            runLook.drawPoint(canvas, at[0], at[1], painter.colour(point.line, m.curve.argb), session.paper, point.look.value, alpha * m.alpha, isLow())
        }
    }

    private fun drawHandles(canvas: Canvas, alpha: Float) {
        val few = isSmall()
        if (few != (outer.target == 0f)) {
            outer.to(if (few) 0f else 1f, ValueAnimator.areAnimatorsEnabled())
            this.canvas.requestFrame()
        }
        for (end in ENDS) {
            if (!centreOf(end, at)) return
            val there = if (end == AxisEnd.LEFT || end == AxisEnd.BOTTOM) outer.value else if (end == AxisEnd.TOP) upper.value else 1f
            handle.draw(canvas, at[0], at[1], session.paper, looks[end.ordinal].value, alpha * there)
        }
    }

    /** So small on the screen that only two of the handles have room. */
    private fun isSmall() = canvas.scale < max(SMALL_PAGE * canvas.fitScale, SMALL_DP * canvas.density)

    // ------------------------------------------------------------------------------- places

    /** The centre of the handle at [end] on the screen, beside the axes as they are drawn; false before that. */
    private fun centreOf(end: AxisEnd, out: FloatArray): Boolean {
        val a = painter.axes
        if (a == null) {
            // the ink that is open again is there already
            val s = sheet?.takeIf { session.isReopened } ?: return false
            centre(end, s.area.left, s.area.top, s.area.right, s.area.bottom, s.originX, s.originY, out)
            return true
        }
        val dx = painter.movedX - a.movedX
        val dy = painter.movedY - a.movedY
        centre(end, a.area.left + dx, a.area.top + dy, a.area.right + dx, a.area.bottom + dy, a.originX + dx, a.originY + dy, out)
        return true
    }

    /** The same for axes with these ends (pt). */
    private fun centre(end: AxisEnd, left: Float, top: Float, right: Float, bottom: Float, originX: Float, originY: Float, out: FloatArray) {
        val name = nameHeight(session.tickX, session.tickY)
        val away = AWAY_DP * canvas.density
        when (end) {
            AxisEnd.LEFT -> out[0] = canvas.screenX(left) - away
            AxisEnd.RIGHT -> out[0] = canvas.screenX(right + NAME_GAP_PT + X_WIDTH * name) + away
            AxisEnd.TOP -> out[1] = canvas.screenY(top - NAME_GAP_PT - Y_HEIGHT * name) - away
            AxisEnd.BOTTOM -> out[1] = canvas.screenY(bottom) + away
        }
        if (end.horizontal) out[1] = canvas.screenY(originY) else out[0] = canvas.screenX(originX)
    }

    /** Where the point of [line] is on the screen; false where its curve has none. */
    private fun pointAt(line: GraphLine.Tangent, out: FloatArray): Boolean {
        if (!painter.point(line, out)) return false
        out[0] = canvas.screenX(out[0])
        out[1] = canvas.screenY(out[1])
        return true
    }

    /** Where a place of the graph, in units of its axes, is on the screen; false while a unit is not known. */
    private fun toScreen(x: Double, y: Double, out: FloatArray): Boolean {
        val ux = session.unitX ?: return false
        val uy = session.unitY ?: return false
        out[0] = canvas.screenX(session.originX + (x / ux.value).toFloat() * session.tickX)
        out[1] = canvas.screenY(session.originY - (y / uy.value).toFloat() * session.tickY)
        return true
    }

    private fun unitsX(x: Float) = (canvas.pageX(x) - session.originX).toDouble() / session.tickX * (session.unitX?.value ?: 1.0)
    private fun unitsY(y: Float) = (session.originY - canvas.pageY(y)).toDouble() / session.tickY * (session.unitY?.value ?: 1.0)

    /** The axes as a finger sees them; null while a unit is not known. */
    private fun viewOf(): CurveView? {
        val ux = session.unitX?.value ?: return null
        val uy = session.unitY?.value ?: return null
        val r = session.range
        val dp = (canvas.scale / canvas.density).toDouble()
        return CurveView(r.left * ux, r.right * ux, r.bottom * uy, r.top * uy, session.tickX * dp / ux, session.tickY * dp / uy, ux)
    }

    /** ([x], [y]) px lies within the axes. */
    fun isOnGraph(x: Float, y: Float): Boolean {
        val a = painter.axes ?: return false
        val px = canvas.pageX(x) - (painter.movedX - a.movedX)
        val py = canvas.pageY(y) - (painter.movedY - a.movedY)
        val name = NAME_GAP_PT + nameHeight(session.tickX, session.tickY)
        return px in a.area.left..a.area.right + name && py in a.area.top - name..a.area.bottom
    }

    override fun covers(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        if (phase == Phase.ANSWERING || phase == Phase.WAITING || phase == Phase.GONE || painter.bounds.isEmpty) return false
        val b = painter.bounds
        val around = if (session.adding) 0f else (AWAY_DP + PageHandle.HELD_DP + PageHandle.RING_DP) * canvas.density
        room.set(b.left, b.top, b.right, b.bottom)
        if (isIn(left, top, right, bottom, around)) return true
        room.setEmpty()
        sliders.addTo(room)
        return !room.isEmpty && isIn(left, top, right, bottom, 0f)
    }

    /** What [touches] looks at. It stays for the next time: an eraser asks with every event. */
    private var mask: Bitmap? = null
    private val pixels by lazy { IntArray(MASK * MASK) }

    /**
     * Whether something of the graph that is seen lies on the line through the first [n] points of [xy]
     * (page, pt), at most [radius] beside it; with [isArea] also inside of that line. Something is about
     * to happen to the ink there. A few tenths of a millisecond when it is near, nothing when it is not.
     */
    fun touches(xy: FloatArray, n: Int, radius: Float, isArea: Boolean = false): Boolean {
        if (phase != Phase.HERE && phase != Phase.WAITING || n == 0) return false
        val near = RectF(xy[0], xy[1], xy[0], xy[1])
        for (i in 1 until n) near.union(xy[2 * i], xy[2 * i + 1])
        near.inset(-radius, -radius)
        val there = RectF()
        if (painter.axes == null) sheet?.area?.let { there.set(it.left, it.top, it.right, it.bottom) } else there.set(painter.bounds)
        sliders.addTo(there)
        if (!there.intersect(near)) return false
        if (painter.axes == null) return true
        // as a small picture: whatever it is made of, and where it stands on its way, is where it is drawn
        val scale = MASK / max(there.width(), there.height())
        val picture = mask?.also { it.eraseColor(0) } ?: Bitmap.createBitmap(MASK, MASK, Bitmap.Config.ARGB_8888).also { mask = it }
        val canvas = Canvas(picture)
        canvas.scale(scale, scale)
        canvas.translate(-there.left, -there.top)
        sliders.draw(canvas, this.canvas.ground, 1f)
        painter.draw(canvas, this.canvas.ground, glide.curves, 1f, exact, 0f)
        picture.getPixels(pixels, 0, MASK, 0, 0, MASK, MASK)
        for (i in pixels.indices) {
            if (pixels[i] ushr 24 < SEEN) continue
            val x = there.left + (i % MASK + 0.5f) / scale
            val y = there.top + (i / MASK + 0.5f) / scale
            if (isNear(x, y, xy, n, radius) || isArea && isInside(x, y, xy, n)) return true
        }
        return false
    }

    private fun isNear(x: Float, y: Float, xy: FloatArray, n: Int, radius: Float): Boolean {
        for (i in 0 until max(1, n - 1)) {
            val ax = xy[2 * i]
            val ay = xy[2 * i + 1]
            val dx = if (n > 1) xy[2 * i + 2] - ax else 0f
            val dy = if (n > 1) xy[2 * i + 3] - ay else 0f
            val way = dx * dx + dy * dy
            val t = if (way > 0f) (((x - ax) * dx + (y - ay) * dy) / way).coerceIn(0f, 1f) else 0f
            if (hypot(ax + t * dx - x, ay + t * dy - y) <= radius) return true
        }
        return false
    }

    private fun isInside(x: Float, y: Float, xy: FloatArray, n: Int): Boolean {
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val yi = xy[2 * i + 1]
            val yj = xy[2 * j + 1]
            if (yi > y != yj > y && x < (xy[2 * j] - xy[2 * i]) * (y - yi) / (yj - yi) + xy[2 * i]) inside = !inside
            j = i
        }
        return inside
    }

    /** Whether [room] on the page, with [around] px, reaches into this part of the screen. */
    private fun isIn(left: Float, top: Float, right: Float, bottom: Float, around: Float) =
        left < canvas.screenX(room.right) + around && right > canvas.screenX(room.left) - around &&
            top < canvas.screenY(room.bottom) + around && bottom > canvas.screenY(room.top) - around

    // ----------------------------------------------------------------------------- touching

    override fun claim(x: Float, y: Float, kind: PointerKind): Boolean {
        if (phase != Phase.HERE || kind == PointerKind.PALM || kind == PointerKind.ERASER || isBlocked()) return false
        val isPen = kind == PointerKind.STYLUS
        // the second tap of two is that of the page
        if (!isPen && canvas.now - tappedMs < TWO_TAPS_MS && hypot(x - tappedX, y - tappedY) < TWO_TAPS_DP * canvas.density) return false
        // it is drawn twice as long as the pages have it as well
        if (ink?.isOut == false) return false
        val target = nearest(x, y, if (isPen) REACH_PEN_DP else if (canvas.isPhone) REACH_PHONE_DP else REACH_DP)
            ?: (if (isPen) null else curveAt(x, y) ?: sliderAt(x, y) ?: Hold.Whole.takeIf { !session.adding && !session.isReopened && isOnGraph(x, y) })
            ?: return false
        startX = x
        startY = y
        lastX = x
        caughtX = Float.NaN
        caughtY = Float.NaN
        caughtAtOnce = false
        hasSet = false
        tappedMs = Long.MIN_VALUE / 2
        shrinkSoon(at = 0L)
        forgetReading()
        glide.finish()
        ask() // the last picture of the glide, before anything is held
        if (spoken?.isLike(target) == false) hidePill()
        aboveGraph.begin()
        grid = canvas.grid
        hold = target
        when (target) {
            is Hold.End -> {
                startTicks = session.range[target.end]
                numbersOf = sheet?.area
                looks[target.end.ordinal].held = true
                session.held = Held.End(target.end)
            }
            is Hold.Tangent -> {
                // the finger may be beside the point: it keeps that distance
                if (pointAt(target.line, at)) {
                    startX = at[0] - x
                    startY = at[1] - y
                }
                points.firstOrNull { it.line === target.line }?.look?.held = true
                session.held = Held.Point(target.line)
                lookAtPlaces(target)
                run.begin(unitsX(x + startX), unitsY(y + startY), canvas.now)
            }
            is Hold.Knob -> {
                movedMs = canvas.now
                if (!sliders.grab(target.letter, canvas.now)) {
                    hold = null
                    return false
                }
            }
            is Hold.Curve -> {
                lookAtPlaces(target)
                run.begin(unitsX(x), unitsY(y), canvas.now)
                reading = Reading(target.line)
                caughtAtOnce = run.point.isCaught
                if (caughtAtOnce) canvas.tick(Tick.SNAP)
                read()
            }
            is Hold.Slide -> Unit
            Hold.Whole -> {
                startOriginX = session.originX
                startOriginY = session.originY
                // where it lies already it is not caught once more
                val gx = lineNear(startOriginX, grid.x0, columns)
                val gy = lineNear(startOriginY, grid.y0, rows)
                if (away(startOriginX, gx) + away(startOriginY, gy) < THERE_PT) {
                    caughtX = gx
                    caughtY = gy
                }
                session.held = Held.Graph
            }
        }
        canvas.redraw()
        canvas.requestFrame()
        return true
    }

    /** What the pill says of one of them can be said on for the other. */
    private fun Hold.isLike(other: Hold): Boolean =
        this is Hold.End && other is Hold.End && end == other.end || this is Hold.Tangent && other is Hold.Tangent && line === other.line

    /** What can be taken at ([x], [y]): the nearest handle, point or knob at most [reach] dp away. */
    private fun nearest(x: Float, y: Float, reach: Float): Hold? {
        var best = reach * canvas.density
        var found: Hold? = null
        if (!session.adding) for (end in ENDS) {
            if (isSmall() && (end == AxisEnd.LEFT || end == AxisEnd.BOTTOM) || !centreOf(end, at)) continue
            val away = hypot(at[0] - x, at[1] - y)
            if (away <= best) {
                best = away
                found = Hold.End(end)
            }
        }
        for (p in points) {
            if (!pointAt(p.line, at)) continue
            val away = hypot(at[0] - x, at[1] - y)
            if (away <= best) {
                best = away
                found = Hold.Tangent(p.line)
            }
        }
        sliders.knobAt(x, y, best, at)?.let { found = Hold.Knob(it) }
        return found
    }

    /** The curve a finger is on: the nearest one, and of two that are equally near the one whose line has the cursor. */
    private fun curveAt(x: Float, y: Float): Hold? {
        val view = viewOf() ?: return null
        val px = unitsX(x)
        val py = unitsY(y)
        val reach = if (canvas.isPhone) CURVE_PHONE_DP else CURVE_DP
        var best = Double.MAX_VALUE
        var found: GraphLine? = null
        for (c in sheet?.curves.orEmpty()) {
            val own = c.own ?: continue
            if (!asks.nearest(own, view.array, px, py, Double.NaN, 0.0, said) || said[2] > reach) continue
            val away = if (c.line === session.current) said[2] - EQUALLY_NEAR_DP else said[2]
            if (away < best) {
                best = away
                found = c.line
            }
        }
        return found?.let { Hold.Curve(it) }
    }

    private fun sliderAt(x: Float, y: Float): Hold? = sliders.partAt(x, y, SLIDER_DP * canvas.density)?.let { (letter, part) -> Hold.Slide(letter, part) }

    /** A curve is held: from now on what is known of its places can be caught. */
    private fun lookAtPlaces(h: Hold) {
        val line = (h as? Hold.Curve)?.line ?: (h as? Hold.Tangent)?.line?.function ?: return
        val sheet = sheet ?: return
        val curve = sheet.curves.firstOrNull { it.line === line } ?: return
        val question = sheet.placesOf(curve, steps()) ?: return
        val known = places[line]?.takeIf { it.question.on == question.on && it.question.from == question.from && it.question.to == question.to }
        run.on(question.term, viewOf() ?: return, known?.places ?: CurvePlaces.NONE)
        runLook.show(run)
    }

    override fun move(x: Float, y: Float) {
        when (val h = hold) {
            is Hold.End -> pull(h.end, x, y)
            is Hold.Tangent -> slide(h.line, x + startX, y + startY)
            is Hold.Knob -> {
                movedMs = canvas.now
                follow(session.moveKnob((x - startX) / canvas.density, canvas.now), x - lastX)
                lastX = x
            }
            is Hold.Curve -> {
                if (run.move(unitsX(x), unitsY(y), canvas.now)) canvas.tick(Tick.SNAP)
                read()
                canvas.redraw()
                canvas.requestFrame()
            }
            is Hold.Slide -> carry(h, x, y)
            Hold.Whole -> carry((x - startX) / canvas.scale, (y - startY) / canvas.scale)
            null -> Unit
        }
    }

    /** The knob has gone on, by the hand ([byHand] px) or by time alone. */
    private fun follow(event: KnobEvent, byHand: Float) {
        when (event) {
            KnobEvent.SNAP -> canvas.tick(Tick.SNAP)
            KnobEvent.REJECT -> canvas.tick(Tick.REJECT)
            KnobEvent.STEP, KnobEvent.NOTHING -> Unit
        }
        sliders.follow(byHand)
        // the knob goes to its tenth when the finger rests; when its numbers move on by themselves that is no rest
        sync(rests = byHand == 0f && !session.isKnobMovingOn)
        if (byHand != 0f) {
            canvas.redraw()
            canvas.requestFrame()
        }
    }

    /** Moves a slider with the finger, as soon as that has gone far enough to mean it. */
    private fun carry(h: Hold.Slide, x: Float, y: Float) {
        if (!h.moves) {
            if (hypot(x - startX, y - startY) < SLOP_DP * canvas.density) return
            h.moves = true
            session.held = Held.Slider(h.letter)
            val place = sliders.carry(h.letter) ?: return
            startOriginX = place.x
            startOriginY = place.y
            startX = x
            startY = y
            val on = lineNear(startOriginY, grid.y0, rows)
            if (away(startOriginY, on) < THERE_PT) caughtY = on
        }
        val on = sliders.put(h.letter, startOriginX + (x - startX) / canvas.scale, startOriginY + (y - startY) / canvas.scale)
        if (!on.x.isNaN() && on.x != caughtX || !on.y.isNaN() && on.y != caughtY) canvas.tick(Tick.SNAP)
        caughtX = on.x
        caughtY = on.y
        sync()
        canvas.redraw()
    }

    /** The point is where the finger has it, and the pill says where that is. */
    private fun read() {
        val r = reading ?: return
        val p = run.point
        r.x = p.x
        r.y = p.y
        speak(words(r.line) ?: return)
    }

    /** What is said of the point on the curve of [line]; null when the numbers before can stay. */
    private fun words(line: GraphLine): String? {
        val point = run.point
        val place = point.place
        if (place != null) return PointWords.of(SaidPoint(place.saidX, place.saidY, place.kind), session.decimal)
        val curve = sheet?.curves?.firstOrNull { it.line === line }?.own ?: return null
        val ux = session.unitX ?: return null
        val uy = session.unitY ?: return null
        val view = viewOf() ?: return null
        if (!asks.running(curve, point.x, decimalsOf(ux), decimalsOf(uy), view.dpY, said)) return null
        return PointWords.of(SaidPoint(number(0), number(HALF)), session.decimal)
    }

    /** One of the two numbers the engine has put into [said]. */
    private fun number(at: Int) = SaidNumber(said[at], said[at + 1].toInt(), said[at + 2].toInt(), said[at + 3] != 0.0)

    /** Lets the axis end at the tick next to the finger. */
    private fun pull(end: AxisEnd, x: Float, y: Float) {
        val tick = if (end.horizontal) session.tickX else session.tickY
        val sign = outwards(end)
        // outwards on the screen: to the right and up for the ends with an arrow
        val way = (if (end.horizontal) x - startX else startY - y) * sign / canvas.scale
        val next = PlotTicks.next(
            ticksTo(end), startTicks * sign + way / tick, PlotTicks.step(tick * canvas.scale / canvas.density),
            least(end), max(startTicks * sign, last(end)),
        )
        if (!session.setRange(end, next * sign)) return
        canvas.tick(Tick.SNAP)
        sync()
        val unit = (if (end.horizontal) session.unitX else session.unitY) ?: return
        besideHandle.side = if (end.horizontal) PillSide.ABOVE else PillSide.RIGHT
        speak(PlotWords.range(session.range, end, unit, session.decimal))
    }

    /** The last tick [end] can have on this page, counted outwards. */
    private fun last(end: AxisEnd): Int {
        if (canvas.pageWidth <= 0f) return PlotTicks.MOST
        return when (end) {
            AxisEnd.RIGHT -> PlotTicks.last(canvas.pageWidth - EDGE_PT - session.originX, PlotArea.HEAD_PT, session.tickX)
            AxisEnd.LEFT -> PlotTicks.last(session.originX - EDGE_PT, PlotArea.TAIL_PT, session.tickX)
            AxisEnd.TOP -> PlotTicks.last(session.originY - EDGE_PT, PlotArea.HEAD_PT, session.tickY)
            AxisEnd.BOTTOM -> PlotTicks.last(canvas.pageHeight - EDGE_PT - session.originY, PlotArea.TAIL_PT, session.tickY)
        }
    }

    /** Lets the tangent touch where the curve is nearest to the finger, or at what it has caught there. */
    private fun slide(line: GraphLine.Tangent, x: Float, y: Float) {
        if (run.move(unitsX(x), unitsY(y), canvas.now)) canvas.tick(Tick.SNAP)
        val p = run.point
        val place = p.place
        val changed = if (place != null) session.setTangent(line, place.x, place.term) else session.setTangent(line, p.x)
        canvas.redraw()
        canvas.requestFrame()
        if (!changed && spoken === hold) return
        sync()
        if (line.isDrawn) speak(PlotWords.slope(line.slope, session.decimal)) else hidePill()
    }

    /** Moves all of it by ([dx], [dy]) pt from where it was; the origin falls onto the lines of the paper. */
    private fun carry(dx: Float, dy: Float) {
        var x = insideX(startOriginX + dx)
        var y = insideY(startOriginY + dy)
        var gx = lineNear(x, grid.x0, columns)
        var gy = lineNear(y, grid.y0, rows)
        if (insideX(gx) != gx) gx = Float.NaN
        if (insideY(gy) != gy) gy = Float.NaN
        val caught = hypot(away(x, gx), away(y, gy)) <= CATCH_PT && !(gx.isNaN() && gy.isNaN())
        if (caught) {
            if (!gx.isNaN()) x = gx
            if (!gy.isNaN()) y = gy
            if (!same(gx, caughtX) || !same(gy, caughtY)) canvas.tick(Tick.SNAP)
        }
        caughtX = if (caught) gx else Float.NaN
        caughtY = if (caught) gy else Float.NaN
        moveTo(x, y)
    }

    private fun same(a: Float, b: Float) = a == b || a.isNaN() && b.isNaN()

    /** The printed line next to [v]; NaN where there are none. */
    private fun lineNear(v: Float, first: Float, step: Float) = if (step > 0f) first + ((v - first) / step).roundToInt() * step else Float.NaN

    private fun away(v: Float, line: Float) = if (line.isNaN()) 0f else abs(v - line)

    /** Where the origin can be without the axes coming too near to the edges of the page. */
    private fun insideX(x: Float): Float {
        if (canvas.pageWidth <= 0f) return x
        val r = session.range
        return inside(x, startOriginX, EDGE_PT + PlotArea.TAIL_PT - r.left * session.tickX, canvas.pageWidth - EDGE_PT - PlotArea.HEAD_PT - r.right * session.tickX)
    }

    private fun insideY(y: Float): Float {
        if (canvas.pageWidth <= 0f) return y
        val r = session.range
        return inside(y, startOriginY, EDGE_PT + PlotArea.HEAD_PT + r.top * session.tickY, canvas.pageHeight - EDGE_PT - PlotArea.TAIL_PT + r.bottom * session.tickY)
    }

    /** [v] between [low] and [high], or no farther out than it was when the graph has no room there. */
    private fun inside(v: Float, start: Float, low: Float, high: Float) =
        v.coerceIn(min(min(low, high), start), max(max(low, high), start))

    private fun moveTo(x: Float, y: Float) {
        val dx = x - session.originX
        val dy = y - session.originY
        if (dx == 0f && dy == 0f) return
        session.moveOrigin(x, y)
        painter.moveBy(dx, dy)
        sliders.moved()
        canvas.redraw()
    }

    /** A tap on a curve leaves the next one to the page: two of them zoom. */
    override val tapCounts: Boolean get() = hold is Hold.Curve

    override fun end(x: Float, y: Float, vx: Float, vy: Float, tap: Boolean, cancelled: Boolean) {
        val h = hold ?: return
        if (cancelled) {
            if (h == Hold.Whole) moveTo(startOriginX, startOriginY)
            sliders.letGo(dropped = true)
            // what the touch has done was never done
            if (session.isHeld) session.drop()
            release()
            forgetReading()
            hidePill()
            return
        }
        when (h) {
            is Hold.End -> sheet?.let { sliders.makeWay(it.area) }
            // a tap moves nothing, however the finger trembled
            Hold.Whole -> if (tap) moveTo(startOriginX, startOriginY) else sliders.makeWay(areaNow())
            is Hold.Knob -> {
                session.letKnobGo(canvas.now)
                shrinkSoon(at = MeasurePillState.STAY_MS)
            }
            is Hold.Curve -> if (tap) tapped(x, y) else reading?.look?.held = false
            is Hold.Slide, is Hold.Tangent -> Unit
        }
        release()
        if (h is Hold.Slide && tap && !h.moves && h.part == SliderPart.NAME) onType(h.letter)
        if (spoken != null) pill.letGo(::quiet)
    }

    /** What was large stays so until it has been read. */
    private fun shrinkSoon(at: Long) {
        shrinkComes?.invoke()
        shrinkComes = null
        if (!sliders.isLarge) return
        val shrink = {
            sliders.shrink()
            canvas.requestFrame()
        }
        if (at <= 0L) shrink() else shrinkComes = canvas.later(at) { shrinkComes = null; shrink() }
    }

    /** The pill goes: the point it speaks of goes with it, and the upper handle has its room again. */
    private fun quiet() {
        spoken = null
        if (hold !is Hold.Curve) reading?.fade?.to(0f, glidesNow())
        upper.to(1f, glidesNow())
        canvas.requestFrame()
    }

    private fun forgetReading() {
        if (reading == null) return
        reading = null
        runLook.show(null)
        if (spoken is Hold.Curve) hidePill()
        canvas.redraw()
    }

    /** A tap on a curve sets a cross, or takes away the one that is there. */
    private fun tapped(x: Float, y: Float) {
        tappedMs = canvas.now
        tappedX = x
        tappedY = y
        val r = reading ?: return
        val isFresh = canvas.now - hereMs < COMING_MS
        if (!isFresh && toScreen(r.x, r.y, at)) {
            val reach = CROSS_DP * canvas.density / canvas.scale
            val old = painter.crossAt(canvas.pageX(x), canvas.pageY(y), reach) ?: painter.crossAt(canvas.pageX(at[0]), canvas.pageY(at[1]), reach)
            if (old != null) {
                session.removeCross(old)
                canvas.tick(Tick.SOFT)
                hasSet = true
            } else if (addCross(r.line)) {
                if (!caughtAtOnce) canvas.tick(Tick.SNAP)
                hasSet = true
            }
        }
        // the cross is to be seen, and not the point on it
        reading = null
        runLook.show(null)
    }

    /** Sets a cross where the point is. False where there is nothing to set it on. */
    private fun addCross(line: GraphLine): Boolean {
        val place = run.point.place
        if (place != null) return addCross(line, place)
        val sheet = sheet ?: return false
        val curve = sheet.curves.firstOrNull { it.line === line } ?: return false
        val question = sheet.placesOf(curve, steps()) ?: return false
        // at the pair one could read
        val ux = session.unitX ?: return false
        val x = if (run.point.tick.isNaN()) sheetX(question, ux) else run.point.x
        if (!asks.value(question.term, x).isFinite() || places[line]?.places?.holes.orEmpty().any { abs(it - x) <= question.same }) return false
        return session.addCross(GraphCross(Any(), line, x, PlaceText.of(x), on = question.on)) != null
    }

    private fun addCross(line: GraphLine, place: CurvePlace): Boolean {
        val sheet = sheet ?: return false
        val question = places[line]?.question ?: return false
        val others = sheet.crossedBy(line)
        val crossed = if (place.kind == PlaceKind.CROSSING) others.indices.firstOrNull { place.isOn(it) } ?: return false else -1
        val all = places[line]?.places ?: return false
        return session.addCross(GraphCross.at(place, all, line, others.getOrNull(crossed)?.line?.function, crossed, question.on)) != null
    }

    /** The x that is said of a point nothing has caught. */
    private fun sheetX(question: PlacesQuestion, unit: TickUnit): Double {
        val view = viewOf() ?: return run.point.x
        if (!asks.running(question.term, run.point.x, decimalsOf(unit), question.decimalsY, view.dpY, said)) return run.point.x
        return PlaceText.read(number(0).copy(isRounded = false).term!!) ?: run.point.x
    }

    /** Two taps mean the page: what the first of them has done to the graph is taken back. */
    override fun onDoubleTap() {
        onTwoTaps()
        if (!hasSet || canvas.now - tappedMs > TWO_TAPS_MS * 2) return
        hasSet = false
        session.takeBackStep()
        hidePill()
        sync()
    }

    /** Somebody else has ended what is held. */
    private fun lost() {
        sliders.letGo(dropped = true)
        hold = null
        letGoLooks()
        hidePill()
    }

    private fun letGoLooks() {
        numbersOf = null
        for (l in looks) l.held = false
        for (p in points) p.look.held = false
        restComes?.invoke()
        restComes = null
        if (reading == null || hold == null) runLook.show(null)
    }

    /** Nothing is held any more; numbers go where they belong now. */
    private fun release() {
        if (hold == null) return
        hold = null
        sliders.letGo(dropped = false)
        letGoLooks()
        if (session.held != null) session.held = null
        if (phase == Phase.HERE) {
            sync()
            ask()
        }
        settleHandles()
        canvas.requestFrame()
    }

    /** The axes from tip to tip, where they are now. */
    private fun areaNow(): PlotArea = PlotSheet.of(session, drawn, exact)?.area ?: PlotArea(0f, 0f, 0f, 0f)

    /** The pen writes: whatever moves is where it was going at once, and takes no more time. */
    override fun onStrokeStarting(ps: PageSlot?): Boolean {
        if (phase == Phase.HERE && !glide.isResting) {
            glide.finish()
            ask()
        }
        return false
    }

    override fun onViewSettled() {
        settleHandles()
        // a curve that is larger now has more places a finger can tell from each other
        if (phase == Phase.HERE && hold == null) ask()
    }

    override fun onPageGone(pageId: String) {
        if (pageId == canvas.pageId && phase != Phase.GONE) onPageLost()
    }

    // --------------------------------------------------------------------------- the pill

    /** Says [text] of what is held. */
    private fun speak(text: String) {
        val h = hold ?: return
        spoken = h
        followPill()
        val place: PillPlace = if (h is Hold.End) besideHandle else aboveGraph
        if (h !is Hold.End) upper.to(0f, glidesNow())
        pill.show(text, place, form = PillForm.MATHS)
    }

    private fun hidePill() {
        if (spoken == null) return
        pill.hide()
        quiet()
    }

    /** The pill stays beside what it speaks of, also when the page is scrolled while it is still there. */
    private fun followPill() {
        when (val s = spoken) {
            is Hold.End -> {
                val a = sheet?.area ?: return
                centre(s.end, a.left, a.top, a.right, a.bottom, session.originX, session.originY, at)
                besideHandle.x = at[0]
                besideHandle.y = at[1]
                return
            }
            is Hold.Tangent -> if (!s.line.isDrawn || !toScreen(s.line.x0, s.line.y0, at)) return
            is Hold.Curve -> {
                val r = reading
                // after a tap the point is gone, and what is said of it is still there
                if (!toScreen(r?.x ?: run.point.x, r?.y ?: run.point.y, at)) return
            }
            else -> return
        }
        val a = sheet?.area ?: return
        val name = nameHeight(session.tickX, session.tickY)
        aboveGraph.x = at[0]
        aboveGraph.y = at[1]
        aboveGraph.top = canvas.screenY(a.top - NAME_GAP_PT - Y_HEIGHT * name)
        aboveGraph.left = canvas.screenX(a.left)
        aboveGraph.right = canvas.screenX(a.right + NAME_GAP_PT + X_WIDTH * name)
    }

    // ----------------------------------------------------------- the system and TalkBack

    /** The view or the axes rest: tells the system where its gestures do not begin, and TalkBack where the handles are. */
    private fun settleHandles() {
        val there = phase == Phase.HERE && !session.adding && painter.axes != null
        nodes = if (!there) emptyList() else AxisEnd.entries.map { centreOf(it, at); Offset(at[0], at[1]) }
        val half = (EXCLUDED_DP * canvas.density / 2).roundToInt()
        canvas.excludeGestures(
            if (!there || isSmall()) emptyList() else SIDES.map {
                centreOf(it, at)
                val x = at[0].roundToInt()
                val y = at[1].roundToInt()
                Rect(x - half, y - half, x + half, y + half)
            },
        )
        settleNodes()
    }

    /** The same for what else can be read and changed on the page. */
    private fun settleNodes() {
        val sheet = sheet?.takeIf { isListenedTo && phase == Phase.HERE && painter.axes != null }
        val view = if (sheet == null) null else viewOf()
        if (sheet == null || view == null) {
            if (curves.isNotEmpty()) curves = emptyList()
            if (sliderNodes.isNotEmpty()) sliderNodes = emptyList()
            return
        }
        curves = sheet.curves.mapNotNull { nodeOf(it, sheet, view) }
        sliderNodes = session.sliders.mapNotNull { s -> sliders.knob(s.letter)?.let { SliderNode(s, it) } }
    }

    private fun nodeOf(curve: PlotCurve, sheet: PlotSheet, view: CurveView): CurveNode? {
        val own = curve.own ?: return null
        val on = places[curve.line]?.places?.places.orEmpty().filter { view.has(it.y) }
        val number = (curves.firstOrNull { it.line === curve.line }?.number ?: 0).coerceIn(0, max(0, on.lastIndex))
        val place = on.getOrNull(number)
        if (place != null) toScreen(place.x, place.y, at)
        else if (!asks.nearest(own, view.array, (view.left + view.right) / 2, (view.low + view.high) / 2, Double.NaN, 0.0, said) || !toScreen(said[0], said[1], at)) return null
        return CurveNode(curve.line, on, sheet.crossedBy(curve.line).map { it.line }, number, Offset(at[0], at[1]), place != null && crossOn(curve.line, place) != null)
    }

    private fun crossOn(line: GraphLine, place: CurvePlace): GraphCross? =
        session.crosses.firstOrNull { it.line === line && it.isThere && abs(it.x - place.x) <= (places[line]?.question?.same ?: 0.0) }

    /** Another place of [node] is read: number [number] from the left. */
    fun readPlace(node: CurveNode, number: Int): Boolean {
        val next = number.coerceIn(0, max(0, node.places.lastIndex))
        if (next == node.number || curves.none { it === node }) return false
        curves = curves.map { if (it === node) CurveNode(it.line, it.places, it.others, next, it.at, it.hasCross) else it }
        settleNodes()
        return true
    }

    /** Sets a cross on the place of [node] that is read, or takes away the one that is there. */
    fun turnCross(node: CurveNode): Boolean {
        val place = node.place?.takeIf { phase == Phase.HERE && hold == null } ?: return false
        val old = crossOn(node.line, place)
        if (old != null) session.removeCross(old.id) else if (!addCross(node.line, place)) return false
        sync()
        settleNodes()
        return true
    }

    /** A curve with [letter] has values: it can be seen, or lies above or below the axes. */
    fun hasCurve(letter: Char): Boolean =
        session.lines.any { l -> l is GraphLine.Function && l.state != LineState.NoValues && l.drawn?.letters.orEmpty().contains(letter) }

    /** The value of the slider of [letter] goes on by [steps] of its steps. */
    fun count(letter: Char, steps: Int): Boolean {
        if (phase != Phase.HERE || hold != null || !session.countSlider(letter, steps)) return false
        sync()
        settleNodes()
        return true
    }

    /** What TalkBack says of the handle at [end]: the number its axis ends at. */
    fun endValue(end: AxisEnd): String =
        PlotWords.atTick(session.range[end], (if (end.horizontal) session.unitX else session.unitY) ?: TickUnit.ONE, session.decimal)

    /** How many ticks there are up to [end], counted outwards. */
    fun ticksTo(end: AxisEnd): Int = session.range[end] * outwards(end)

    /** How many there can be on this page. */
    fun ticksOf(end: AxisEnd): IntRange = least(end)..max(ticksTo(end), last(end))

    /** Lets the axis end [ticks] farther out, or nearer when negative; false when it does not go on there. */
    fun adjust(end: AxisEnd, ticks: Int): Boolean {
        if (phase != Phase.HERE || hold != null) return false
        if (!session.setRange(end, (ticksTo(end) + ticks).coerceIn(ticksOf(end)) * outwards(end))) return false
        sync()
        return true
    }

    private fun outwards(end: AxisEnd) = if (end == AxisEnd.RIGHT || end == AxisEnd.TOP) 1 else -1

    /** The arrows are at least one tick away from the origin; on the other side the axes can begin there. */
    private fun least(end: AxisEnd) = if (outwards(end) > 0) 1 else 0

    companion object {
        /** So many dots wide and high is the picture in which an eraser looks for the graph, and so opaque is what it finds. */
        private const val MASK = 96
        private const val SEEN = 16

        /** Above the set square and other things that lie on the page. */
        const val Z = 30

        /** From the outer edge of the name of an axis, or its tail, to the centre of the handle. */
        const val AWAY_DP = 15f

        /** So far from its centre a handle or point can be taken. */
        const val REACH_DP = 22f
        const val REACH_PHONE_DP = 24f

        /** The pen has to start on it. */
        private const val REACH_PEN_DP = 14f

        /** So far from a curve a finger has it. */
        private const val CURVE_DP = 14f
        private const val CURVE_PHONE_DP = 16f

        /** Two curves whose distances differ by less are equally near. */
        private const val EQUALLY_NEAR_DP = 1.0

        /** So far around a slider a finger moves it, after a way of [SLOP_DP]. */
        private const val SLIDER_DP = 14f
        private const val SLOP_DP = 8f

        /** A tap so near to a cross means that cross. */
        private const val CROSS_DP = 8f

        /** Two taps so soon after another and so near to each other are one gesture. */
        private const val TWO_TAPS_MS = 320L
        private const val TWO_TAPS_DP = 32f

        /** After the keyboard has come a tap was still meant for the curve that was ink. */
        private const val COMING_MS = 500L

        /** A menu has faded after so long. */
        private const val MENU_GOES_S = 0.09f

        /** Paper around the digits a tangent runs through. */
        private const val RIM_DP = 1.5f

        /** See [steps]; what the engine takes. */
        private const val STEPS = 256
        private const val MOST_STEPS = 4096

        /** The engine says two numbers in so many: value, decimals, twelfths of π, and whether it is rounded. */
        private const val SAID = 8
        private const val HALF = 4

        /** The side of the squares around the left and the right handle that the system leaves alone. */
        private const val EXCLUDED_DP = 48f

        /** On a page smaller than this part of the window there are two handles only. */
        private const val SMALL_PAGE = 0.4f

        /** And on one with so many dp for a pt: closer to the axes a handle lies on the knobs of the sliders. */
        private const val SMALL_DP = 0.3f

        /** Axes end at least 8 mm before the edge of the page. */
        const val EDGE_PT = 8f * 72f / 25.4f

        /** The origin falls onto a line within 1.5 mm of the page. */
        private const val CATCH_PT = 1.5f * 72f / 25.4f

        /** So near to a crossing it lies on it. */
        private const val THERE_PT = 0.05f

        /** Tiles that do not come do not keep the preview for ever. */
        private const val LONGEST_LANDING_S = 3f

        // The names of the axes, as the engine writes them (`bn-core/src/plot/axes.rs`).
        private const val NAME_GAP_PT = 3.4f
        private const val NAME_SCALE = 1.15f
        private const val DIGIT_SHARE = 0.25f
        private const val LOWEST_DIGIT_PT = 5.5f
        private const val HIGHEST_DIGIT_PT = 7.6f

        /** Width of "x" and height of "y" in heights of the names. */
        private const val X_WIDTH = 0.52f
        private const val Y_HEIGHT = 0.96f

        /** The height of "x" and "y" at axes with these ticks, in pt. */
        fun nameHeight(tickX: Float, tickY: Float): Float =
            NAME_SCALE * (DIGIT_SHARE * min(tickX, tickY)).coerceIn(LOWEST_DIGIT_PT, HIGHEST_DIGIT_PT)

        private val ENDS = AxisEnd.entries.toTypedArray()
        private val SIDES = listOf(AxisEnd.LEFT, AxisEnd.RIGHT)
    }
}

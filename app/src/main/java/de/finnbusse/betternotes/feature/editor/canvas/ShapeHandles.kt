package de.finnbusse.betternotes.feature.editor.canvas

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.chrome.PillPlace
import de.finnbusse.betternotes.feature.editor.chrome.PillRoom
import de.finnbusse.betternotes.feature.editor.chrome.PillSide
import de.finnbusse.betternotes.feature.editor.chrome.pillBeside
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The pill beside a corner that is held: outside of the shape, so that it covers neither of the sides that
 * change, and never below the corner, where the hand lies. It goes along without a jump while the corner goes
 * around the shape; only for a corner straight below it has to choose a side, and keeps that for a while.
 */
@Stable
internal class PlaceOutside(private val distance: Float) : PillPlace {
    /** The corner (px). */
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)

    /** Where it stands as seen from there: radians, 0 is above, to the right positive. */
    var turn by mutableFloatStateOf(0f)
        private set
    private var toRight = false

    /** The way out of the shape is [outward] now, radians as [turn]; [begins]: another corner is held. */
    fun turnTo(outward: Float, begins: Boolean) {
        // below, both sides are equally good
        if (begins || abs(outward) < Math.PI.toFloat() - KEEPS) toRight = outward > 0f
        turn = min(abs(outward), FARTHEST) * if (toRight) 1f else -1f
    }

    override fun at(size: IntSize, room: PillRoom): Offset {
        val dx = sin(turn)
        val dy = -cos(turn)
        val hw = size.width / 2f
        val hh = size.height / 2f
        val away = distance + abs(dx) * hw + abs(dy) * hh
        val cx = x + dx * away
        val cy = y + dy * away
        val way = room.slide(cx, cy, 1f, 0f, size)
        if (!way.isNaN() && abs(way) <= hw / 2f) return Offset(cx + way - hw, cy - hh)
        // no room up there, or at that side
        return pillBeside(x, y, if (toRight) PillSide.RIGHT else PillSide.LEFT, distance, size, room)
    }

    private companion object {
        /** It is always more above the corner than beside it (60 degrees at most). */
        const val FARTHEST = 1.047f

        /** So near to straight below (radians) it stays on its side. */
        const val KEEPS = 0.3f
    }
}

/**
 * The dots at the handles of the one figure that is selected; they are there instead of the frame. The engine says whether
 * something is a figure and what handles it has (`NativeEngine.figureState`): every node of a path, the four corners of a
 * rectangle, the ends of both axes of an ellipse. Freehand ink and ink that was cut have none.
 *
 * What goes along with a handle in the hand ([hold], [pull]), and where it catches, the engine says as well. The figure is
 * drawn as wet [ink] meanwhile, which looks as it will on the page, and says its measures ([FigureMarks]). The page
 * gets it when the handle is let go ([give]); a handle that is not to stay goes home. A figure that is moved as a whole catches
 * too ([slide]). One per selection, main thread.
 */
internal class ShapeHandles(private val c: CanvasEditorController) {
    private var id = 0L

    /** The figure as it lies on the page, as it is told, and as it is shown. */
    private var told: FloatArray? = null
    private val lying = FigureRead()
    private val shown = FigureRead()

    /** Its line on the page, `x, y` each. */
    var line = NO_LINE
        private set

    /** What the engine keeps of the figure in the hand; 0 while nothing has moved yet. */
    private var grip = 0L

    /** The handle in the hand, or the one that was there last. */
    private var held = 0
    private var startX = 0f
    private var startY = 0f
    private var gripX = 0f
    private var gripY = 0f
    private var handX = 0f
    private var handY = 0f

    /** The figure while it is not what the page has; null at all other times. */
    private var wet: WetStroke? = null
    private var isDrawn = false

    /** What is left of the way of a handle that goes home. */
    private val home = CanvasSprings.defaultSpatial()
    private var homeX = 0f
    private var homeY = 0f
    private val look = HeldLook()

    /** The selection has dots at its handles and no frame. */
    val isOn: Boolean get() = !lying.isNone

    /** It has an inside, and can be turned. */
    val isClosed: Boolean get() = lying.isClosed

    val count: Int get() = lying.count

    val isAway: Boolean get() = wet != null

    /** Where the handles lie on the page (pt). */
    val places: FloatArray get() = FloatArray(2 * lying.count) { if (it % 2 == 0) lying.x[it / 2] else lying.y[it / 2] }

    /** Reads the handles of [id], the only thing that is selected on [ps]; 0 when there is more, or something else. */
    fun read(ps: PageSlot, id: Long) {
        val ep = ps.engine
        val state = if (id == 0L || ep == null) null else c.engineCall { NativeEngine.figureState(ep.handle, id) }
        // somebody else has changed the page while it is held: that goes on
        if ((isAway || look.held || slides) && id == this.id && state != null && state.contentEquals(told)) return
        if (look.held) c.marks.hide()
        look.held = false
        letGrip()
        this.id = id
        told = state
        wet = null
        lying.read(state)
        shown.set(lying)
        line = (if (lying.isNone || ep == null) null else c.engineCall { NativeEngine.figureLine(ep.handle, id) }) ?: NO_LINE
    }

    fun forget() {
        letGrip()
        id = 0L
        told = null
        lying.clear()
        shown.clear()
        line = NO_LINE
        wet = null
        if (look.held || slides) c.marks.hide()
        look.held = false
        slides = false
        isSliding = false
    }

    fun x(i: Int): Float = shown.x[i]
    fun y(i: Int): Float = shown.y[i]

    /** How much larger the dot of the handle [i] is: 0 at rest, 1 in the hand. */
    fun held(i: Int): Float = if (i == held) look.value else 0f

    // ------------------------------------------------------------------ in the hand

    /** The handle [i] is taken hold of at ([x], [y]) (page pt). The figure says its measures also when it stays. */
    fun hold(ps: PageSlot, i: Int, x: Float, y: Float) {
        if (i !in 0 until count) return
        letGrip()
        home.snapTo(0f)
        shown.set(lying)
        isDrawn = false
        held = i
        startX = x
        startY = y
        gripX = lying.x[i] - x
        gripY = lying.y[i] - y
        handX = x
        handY = y
        look.held = true
        tell(ps)
        c.requestFrame()
    }

    /** The hand is at ([x], [y]) (page pt); it tells the handle where to be. */
    fun pull(ps: PageSlot, x: Float, y: Float) {
        if (!look.held) return
        handX = x
        handY = y
        if (grip == 0L) begin(ps)
        if (grip == 0L) return
        val hx = inside(x + gripX, ps.entity.width, lying.x[held], ps) - gripX
        val hy = inside(y + gripY, ps.entity.height, lying.y[held], ps) - gripY
        go(hx, hy, c.input.handTime())
        // what it catches on lies on the page
        if (shown.x[held] != inside(shown.x[held], ps.entity.width, lying.x[held], ps) || shown.y[held] != inside(shown.y[held], ps.entity.height, lying.y[held], ps)) go(hx, hy, Float.NaN)
        tell(ps)
    }

    /** [at] on a page that is [size] long; a handle that [lay] beside it already may lie there, and no farther. */
    private fun inside(at: Float, size: Float, lay: Float, ps: PageSlot) = if (ps.infinite) at else at.coerceIn(min(0f, lay), max(size, lay))

    private fun begin(ps: PageSlot) {
        val ep = ps.engine ?: return
        val brush = c.engineCall { NativeEngine.shapeBrush(ep.handle, id) } ?: return
        val argb = c.engineCall { NativeEngine.shapeColor(ep.handle, id) } ?: return
        val exact = (c.engineCall { NativeEngine.selectionInk(ep.handle) } ?: 0) and NativeEngine.INK_EXACT != 0
        grip = take(ps, held)
        if (grip != 0L) wet = WetStroke(ps, argb, brush == NativeEngine.BRUSH_HIGHLIGHTER, brush == NativeEngine.BRUSH_PENCIL, exact)
    }

    private fun take(ps: PageSlot, handle: Int): Long {
        val ep = ps.engine ?: return 0L
        return c.engineCall { NativeEngine.figureBegin(ep.handle, id, handle, startX, startY, glassMmPerPt(c.viewport.scale, c.density), ps.printedLines.forEngine(), c.snapOptions) } ?: 0L
    }

    /** The hand is there: the engine says what the figure is then. */
    private fun go(x: Float, y: Float, time: Float) {
        c.engineCall { NativeEngine.figureMove(grip, x, y, time) }?.let(shown::read)
        isDrawn = false
    }

    private fun letGrip() {
        if (grip != 0L) c.engineCall { NativeEngine.figureCancel(grip) }
        grip = 0L
    }

    private fun tell(ps: PageSlot) = c.marks.show(ps, shown, held, c.toScreenX(ps, handX), c.toScreenY(ps, handY), c.input.isPenDown, c.input.penLeans)

    /** The figure while it is shown otherwise than it is on the page, else null. [draw] brings it up to date. */
    val ink: WetStroke? get() = wet

    /** Brings [ink] to where the figure is shown. Once per frame, however often the hand has moved. */
    fun draw() {
        if (isDrawn || grip == 0L) return
        wet?.let { ink -> c.engineCall { NativeEngine.figureOutline(grip) }?.let(ink::apply) }
        isDrawn = true
    }

    /** One undo step: the page has the figure as it is shown. The [ink] of that is done. False when nothing is different. */
    fun give(dirty: FloatArray): Boolean {
        if (!isAway || grip == 0L) return false
        draw()
        val given = c.engineCall { NativeEngine.figureEnd(grip, dirty) } == true
        grip = 0L
        if (given) {
            lying.set(shown)
            wet = null
        }
        return given
    }

    /** Nothing is in the hand any more; [stays]: the measures can be read for a moment, and are said by TalkBack. */
    fun letGo(stays: Boolean) {
        if (!look.held) return
        look.held = false
        if (stays) {
            c.marks.letGo()
            c.travel.say(FigureWords.of(c.context.resources, shown))
        } else {
            c.marks.hide()
        }
        c.requestFrame()
    }

    /** The handle sets out for where it lies; false when it is not seen on its way: then [beHome]. */
    fun goHome(moves: Boolean): Boolean {
        homeX = shown.x[held] - lying.x[held]
        homeY = shown.y[held] - lying.y[held]
        if (grip == 0L || !moves || homeX == 0f && homeY == 0f) return false
        home.snapTo(1f)
        home.target = 0f
        c.requestFrame()
        return true
    }

    /** A handle is on its way home. */
    val isOnItsWay: Boolean get() = home.value != 0f

    /** The figure is as it lies on the page; so [ink] shows it from now on, for whoever still has that. */
    fun beHome() {
        home.snapTo(0f)
        if (grip != 0L) go(startX, startY, Float.NaN)
        draw()
        letGrip()
        shown.set(lying)
        wet = null
    }

    /** Goes on by [dt] seconds; true while something moves. */
    fun step(dt: Float): Boolean {
        val grows = look.step(dt)
        if (!isOnItsWay) return grows
        if (!home.step(dt, REST, REST_SPEED)) home.snapTo(0f)
        go(startX + homeX * home.value, startY + homeY * home.value, Float.NaN)
        return true
    }

    // ------------------------------------------------------------------ as a whole

    /** The figure is being moved as a whole. */
    private var slides = false

    /** It is moved, and where it is was said by [slide]. */
    var isSliding = false
        private set

    /**
     * The figure hangs on the hand that took hold of it at ([x], [y]) of its page and is moved by [live] (a translation, pt); the
     * hand is at ([sx], [sy]) (px). Where it catches [live] is changed to that. [isHere] is false over another page: there it does not.
     */
    fun slide(ps: PageSlot, x: Float, y: Float, live: FloatArray, sx: Float, sy: Float, isHere: Boolean) {
        isSliding = false
        if (!isOn) return
        if (!isHere) {
            if (slides) c.marks.hide()
            return
        }
        if (!slides) {
            letGrip()
            startX = x
            startY = y
            grip = take(ps, WHOLE)
            slides = true
        }
        if (grip == 0L) return
        val state = c.engineCall { NativeEngine.figureMove(grip, x + live[4], y + live[5], c.input.handTime()) } ?: return
        if (!body.read(state)) return
        isSliding = true
        live[4] = body.centreX - lying.centreX
        live[5] = body.centreY - lying.centreY
        c.marks.show(ps, body, FigureMarks.BODY, sx, sy, c.input.isPenDown)
    }

    private val body = FigureRead()

    /** It does not hang on the hand any more. */
    fun lay() {
        if (!slides) return
        slides = false
        isSliding = false
        letGrip()
        c.marks.letGo()
    }

    private companion object {
        /** The whole figure is held, and none of its handles. */
        const val WHOLE = -1

        /** The rest of the way home that nobody sees, of all of it. */
        const val REST = 0.002f
        const val REST_SPEED = 0.05f

        val NO_LINE = FloatArray(0)
    }
}

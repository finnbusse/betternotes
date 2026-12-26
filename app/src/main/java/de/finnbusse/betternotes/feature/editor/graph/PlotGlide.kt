package de.finnbusse.betternotes.feature.editor.graph

import de.finnbusse.betternotes.feature.editor.canvas.CanvasSprings
import de.finnbusse.betternotes.feature.editor.canvas.SpringAxis
import kotlin.math.abs
import kotlin.math.roundToInt

// How curves get from what was typed to what is typed now. Main thread, moved by the frames of the
// canvas; only numbers change here. What the curves look like is worked out from them elsewhere
// (PlotDrawer), once per frame and only while something moves.

/**
 * A value between 0 and 1 that comes with `defaultEffects` and goes with `fastEffects`, the springs
 * of all colours and alpha. It never overshoots.
 */
internal class Fade(start: Float) {
    private val coming = CanvasSprings.defaultEffects().stiffness
    private val going = CanvasSprings.fastEffects().stiffness
    private val spring = CanvasSprings.fastEffects().apply { snapTo(start) }

    val value: Float get() = spring.value.coerceIn(0f, 1f)

    /** So little of it is left that nobody misses the rest. */
    val isUnseen: Boolean get() = spring.target == 0f && spring.value < UNSEEN
    val target: Float get() = spring.target
    val isResting: Boolean get() = spring.value == spring.target && spring.velocity == 0f

    /** Goes to [target]; without [glide] it is there at once. [fast]: also when it becomes more. */
    fun to(target: Float, glide: Boolean, fast: Boolean = false) {
        spring.stiffness = if (target > spring.target && !fast) coming else going
        spring.target = target
        if (!glide) spring.snapTo(target)
    }

    fun step(dt: Float): Boolean = !isResting && spring.step(dt, REST, REST_SPEED)

    private companion object {
        /** Half a step of a colour channel. */
        const val REST = 0.002f
        const val REST_SPEED = 0.05f

        /** The last bit of a spring takes as long as all the rest of it. */
        const val UNSEEN = 0.05f
    }
}

/**
 * The function that is drawn for one line: a term, or a mixture of two on the way from [from] to
 * [to], [parts] thousandths of it.
 */
internal data class MixedTerm(val from: String, val to: String, val parts: Int) {
    val text: String get() = PlotTerms.mixed(from, to, parts)

    constructor(term: String) : this(term, term, PlotTerms.PARTS)
}

/**
 * One function on its way from term to term.
 *
 * Where both have a value everywhere the curve bends from one into the other: it shows
 * `(1-t)*old(x) + t*new(x)`, and t goes from 0 to 1 critically damped, so no point of it ever
 * passes its goal. Typed on in between, the mixture that is seen now becomes the old one. Where
 * one of them has gaps, there is no way between them that means something: the old curve fades out,
 * then the new one comes.
 *
 * @param isEverywhere whether a term has a value for every x (`NativeEngine.plotIsEverywhere`)
 */
internal class TermGlide(val function: GraphLine.Function, private val isEverywhere: (String) -> Boolean) {
    private val way = CanvasSprings.defaultEffects().apply { snapTo(1f) }
    private val fade = Fade(0f)
    private var from = ""

    /** What is seen, or was seen last; null before the first term. */
    private var to: String? = null

    /** The axes have changed since that was drawn: it cannot come back, not even with the same term. */
    private var isOld = false

    /** The term it is on its way to; null: to nothing. */
    var goal: String? = null
        private set

    val alpha: Float get() = fade.value

    /** Another number for each curve that comes anew: pictures of the one before are not to be seen with its alpha. */
    var generation = 0
        private set

    /** The [generation] of the curve of [goal], also while the old one is still going. */
    val nextGeneration: Int get() = if (isLeaving && goal != null) generation + 1 else generation

    /** What is to be drawn now; null when nothing was typed yet. */
    val term: MixedTerm? get() = to?.let { MixedTerm(from, it, if (way.value == 1f) PlotTerms.PARTS else (way.value * PlotTerms.PARTS).roundToInt()) }

    /** How far it has come on the way from its old term to the new one, from 0 to 1; 1 as well when there is no such way. */
    val progress: Float get() = way.value.coerceIn(0f, 1f)

    /** The two ends of the way it is on; null when it is on none. */
    val bends: Pair<String, String>? get() = if (way.value == 1f || isLeaving) null else to?.let { from to it }

    /** It is on its way out and keeps its last picture until it is gone. */
    val isLeaving: Boolean get() = fade.target == 0f

    val isResting: Boolean get() = way.value == 1f && fade.isResting && (goal == null || !isLeaving)

    /** Another [term] is to be drawn; without [glide] it is there at once. */
    fun aim(term: String?, glide: Boolean) {
        if (term == goal && (glide || isResting)) return
        goal = term
        when {
            !glide -> finish()
            term == null -> fade.to(0f, glide = true)
            to == null || fade.isUnseen -> appear(term)
            // it comes back to what is still there
            term == to && !isOld -> fade.to(1f, glide = true)
            // the old one goes, and the new one waits for that
            isLeaving -> Unit
            !bend(seen(), term) -> fade.to(0f, glide = true)
        }
    }

    /**
     * The axes below it have changed: from now on [change] of its term shows the curve where it is
     * seen now. It glides to [term] from there.
     */
    fun aim(term: String?, change: (String) -> String) {
        if (to != null && fade.value > 0f) {
            if (term != null && !isLeaving && bend(change(seen()), term)) {
                goal = term
                return
            }
            isOld = true
            fade.to(0f, glide = true)
        }
        aim(term, glide = true)
    }

    /** What is seen now as a term, or where it was going when that would become too long. */
    private fun seen(): String = term!!.text.takeIf { it.length <= PlotTerms.LONGEST } ?: to!!

    /** Sets out from [old] to [new]; false when there is no way between them. */
    private fun bend(old: String, new: String): Boolean {
        if (!isEverywhere(PlotTerms.mixed(old, new, PlotTerms.PARTS / 2))) return false
        from = old
        to = new
        way.snapTo(0f)
        way.target = 1f
        return true
    }

    private fun appear(term: String) {
        generation++
        from = term
        to = term
        isOld = false
        way.snapTo(1f)
        fade.to(0f, glide = false)
        fade.to(1f, glide = true)
    }

    /** It is where it was going, at once. */
    fun finish() {
        val term = goal
        if (term != null) {
            if (to == null || isLeaving) appear(term)
            from = term
            to = term
            isOld = false
        }
        way.snapTo(1f)
        fade.to(if (goal == null) 0f else 1f, glide = false)
    }

    /** Goes on by [dt] seconds; true while it moves. */
    fun step(dt: Float): Boolean {
        if (isResting) return false
        if (way.value != 1f) way.step(dt, REST, REST_SPEED)
        fade.step(dt)
        val next = goal
        if (next != null && fade.isUnseen) appear(next)
        return !isResting
    }

    private companion object {
        /** Closer than half of what is told apart it is there. */
        const val REST = 0.5f / PlotTerms.PARTS
        const val REST_SPEED = 0.02f
    }
}

/** Where a tangent touches, on its way from place to place. Dragged, it is always where the finger is. */
internal class PlaceGlide(place: String, x0: Double) {
    private val way = CanvasSprings.defaultEffects().apply { snapTo(1f) }
    private var from = x0
    private var to = x0
    private var text = place

    val x0: Double get() = if (way.value == 1f) to else from + (to - from) * way.value

    /** The place for the engine: as it was typed once it is there. */
    val place: String get() = if (way.value == 1f) text else PlotTerms.number(x0)

    fun aim(place: String, x0: Double, glide: Boolean) {
        if (x0 != to || !glide) {
            from = this.x0
            to = x0
            way.snapTo(if (glide && abs(from - to) > 0) 0f else 1f)
            way.target = 1f
        }
        text = place
    }

    fun step(dt: Float): Boolean = way.value != 1f && way.step(dt, REST, REST_SPEED)

    private companion object {
        const val REST = 1e-3f
        const val REST_SPEED = 0.02f
    }
}

/**
 * Whether a number is pulled so fast that nobody could follow a curve on its way from one value to the
 * next: then it is drawn at the last one, once per frame.
 */
internal class Haste {
    private val steps = LongArray(STEPS)
    private var count = 0

    /** Something else is to be seen from [ms] on. */
    fun step(ms: Long): Boolean {
        steps[count++ % STEPS] = ms
        return count >= STEPS && ms - steps[count % STEPS] <= WITHIN_MS
    }

    private companion object {
        const val STEPS = 5
        const val WITHIN_MS = 100L
    }
}

/** A line of the graph on the page, from its coming to its going. */
internal class MovingCurve(curve: PlotCurve, val function: TermGlide) {
    /** What it is to look like. */
    var curve = curve
        internal set
    val place: PlaceGlide? = curve.place?.let { PlaceGlide(it, curve.x0) }
    internal val presence = Fade(0f)
    internal val pale = Fade(if (curve.isPale) 0f else 1f)

    val alpha: Float get() = function.alpha * presence.value * (PALE + (1 - PALE) * pale.value)

    /** Nothing of it is seen any more. */
    val isGone: Boolean get() = presence.target == 0f && presence.isResting

    internal fun step(dt: Float): Boolean {
        val a = presence.step(dt)
        val b = pale.step(dt)
        val c = place?.step(dt) == true
        return a || b || c
    }

    companion object {
        /** What is left of a curve when something typed is wrong. */
        const val PALE = 0.3f
    }
}

/**
 * All curves of a graph on their way. [show] says where to, [step] moves them, [curves] is what is
 * drawn now. A derivative and the tangents bend along with their function.
 */
internal class PlotGlide(private val isEverywhere: (String) -> Boolean) {
    private val functions = ArrayList<TermGlide>()

    /** In the order in which they are drawn; those that are on their way out are among them. */
    val curves = ArrayList<MovingCurve>()

    /** Everything is where it is to be. */
    var isResting = true
        private set
    private var sheet: PlotSheet? = null

    /**
     * From now on it is to look like [sheet]. Without [glide] it does at once: while a finger pulls
     * at it, and with "Remove animations".
     */
    fun show(sheet: PlotSheet, glide: Boolean) {
        val before = this.sheet
        this.sheet = sheet
        for (c in sheet.curves) if (functions.none { it.function === c.line.function }) functions += TermGlide(c.line.function, isEverywhere)
        val change = if (glide && before != null) changeOfAxes(before, sheet) else null
        for (f in functions) {
            val term = sheet.curves.firstOrNull { it.line.function === f.function }?.term
            if (change != null) f.aim(term, change) else f.aim(term, glide)
        }
        // a line that went takes its own curve with it; an emptied function goes as a whole
        for (m in curves) if (sheet.curves.none { it.line === m.curve.line } && m.function.goal != null) m.presence.to(0f, glide)
        val old = curves.toList()
        curves.clear()
        for (c in sheet.curves) {
            var m = old.firstOrNull { it.curve.line === c.line }
            if (m == null) {
                m = MovingCurve(c, functions.first { it.function === c.line.function })
                // a new function comes with its term, what is added to it comes by itself
                if (c.kind == CurveKind.FUNCTION) m.presence.to(1f, glide = false)
            }
            m.curve = c
            m.presence.to(1f, glide)
            m.pale.to(if (c.isPale) 0f else 1f, glide, fast = true)
            if (c.place != null) m.place?.aim(c.place, c.x0, glide)
            curves += m
        }
        for (m in old) if (m !in curves) curves += m
        isResting = false
        clean()
    }

    /** It is where it was going, at once: the pen is on the page and wants the time for itself. */
    fun finish() {
        if (isResting) return
        for (f in functions) f.finish()
        for (m in curves) {
            m.presence.to(m.presence.target, glide = false)
            m.pale.to(m.pale.target, glide = false)
            m.place?.aim(m.curve.place ?: continue, m.curve.x0, glide = false)
        }
        clean()
    }

    /** The way of [function]; null when nothing of it is drawn. */
    fun wayOf(function: GraphLine.Function): TermGlide? = functions.firstOrNull { it.function === function }

    /** Goes on by [dt] seconds; true while something moves. */
    fun step(dt: Float): Boolean {
        if (isResting) return false
        var moves = false
        for (i in functions.indices) if (functions[i].step(dt)) moves = true
        for (i in curves.indices) if (curves[i].step(dt)) moves = true
        isResting = !moves
        if (isResting) clean()
        return moves
    }

    /**
     * What the engine has to draw for this moment.
     *
     * @param numbersOf see [PlotSheet.axesText]
     * @param keepsAxes see [PlotFrame.keepsAxes]
     * @param movedX and
     * @param movedY how far the graph has been moved by hand since the first picture, in pt
     * @param letters the sliders as they are now
     * @param riding see [PlotFrame.riding]
     * @param steps how many dots of the screen the x axis is long
     */
    fun frame(
        numbersOf: PlotArea? = null, keepsAxes: Boolean = false, fades: Boolean = true, movedX: Float = 0f, movedY: Float = 0f,
        letters: List<LetterFrame> = emptyList(), riding: List<GraphLine> = emptyList(), steps: Int = LEAST_STEPS,
    ): PlotFrame? {
        val sheet = sheet ?: return null
        val now = curves.map { m ->
            val f = m.function
            CurveFrame(m.curve, f.generation, if (f.isLeaving) null else f.term, m.place?.place, m.place?.x0 ?: Double.NaN)
        }
        val names = sheet.names.map { n -> NameOf(n.line, functions.first { it.function === n.line.function }.nextGeneration) }
        return PlotFrame(sheet, numbersOf, keepsAxes, now, names, fades, movedX, movedY, letters, riding, steps, isSettled = isResting && riding.isEmpty())
    }

    private fun clean() {
        curves.removeAll { it.isGone || (it.function.goal == null && it.function.isResting) }
        functions.removeAll { f -> f.isResting && curves.none { it.function === f } }
    }

    /**
     * How a term has to change so that its curve stays where it is on the page when the units, or
     * the place of the x axis, are others. Null when nothing of that has changed; a graph that was
     * moved takes its curves along.
     */
    private fun changeOfAxes(old: PlotSheet, new: PlotSheet): ((String) -> String)? {
        val area = abs(old.area.top - new.area.top) < SAME_PT && abs(old.area.bottom - new.area.bottom) < SAME_PT
        val down = if (area) (new.originY - old.originY) / new.tickY * new.unitY.value else 0.0
        if (old.unitX == new.unitX && old.unitY == new.unitY && down == 0.0) return null
        val squeeze = old.unitX.value / new.unitX.value
        val stretch = new.unitY.value / old.unitY.value
        return { PlotTerms.onAxes(it, squeeze, stretch, down) }
    }

    private companion object {
        /** Nobody asks for the places of a curve with less of the screen. */
        const val LEAST_STEPS = 256

        /** What the ends of axes can differ by when they were only worked out again, in pt. */
        const val SAME_PT = 0.01f
    }
}

package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.RectF
import android.os.Build
import android.view.HapticFeedbackConstants
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool

// What tools and helpers of the canvas can hang on to, without the canvas knowing them: things
// that lie on the page and can be touched (PageGuest) and helpers that go along with a stroke
// (StrokeAssist). Everything here is called on the main thread and in px of the canvas view unless
// it says otherwise. Without a guest or a helper every call ends at its first line; none of them
// allocates.

/** Millimetres on the glass are counted in dp: 160 of them are an inch. */
internal const val DP_PER_MM = 160f / 25.4f

/** Millimetres on the glass per pt of the page, at [scale] px per pt on a display of [density] px per dp. */
internal fun glassMmPerPt(scale: Float, density: Float): Float = scale / (density * DP_PER_MM)

/**
 * Something that lies on the page and can be touched: the set square, the handles of a graph, the
 * line of making room. It belongs to one canvas ([PageGuests]); in a split view each side has its own.
 *
 * A touch goes [claim], [move] …, [end]. Where only the way of the finger can tell what it means,
 * [isUndecided] says so and [decide] comes in between. A second finger is offered with [pairBegin]: if it is
 * taken, [pairMove] … and [pairEnd] follow, and the finger that is left goes on with [move]. Every
 * claim that was answered with true is ended by exactly one [end], unless the guest was removed
 * before.
 */
internal interface PageGuest {
    /** What lies higher is drawn later and asked first. Never changes. */
    val z: Int

    /**
     * Draws it on the overlay, above the ink; while a stroke runs over it also on top of that stroke
     * ([InkStage]). Each frame of either: no allocation.
     */
    fun draw(canvas: Canvas)

    /**
     * Draws what of it goes along with the pen, above everything else of it. It is drawn with the wet
     * ink and changes at the price of that: whoever changes it asks for the ink to be drawn.
     */
    fun drawWithInk(canvas: Canvas) = Unit

    /** Adds to [area] what [drawWithInk] paints on now. */
    fun coverWithInk(area: RectF) = Unit

    /** Whether [covered] says no for all that [drawWithInk] paints on now. Asked where [coverWithInk] is too coarse. */
    fun isInkFree(covered: Covered): Boolean = true

    /**
     * Draws what of it lies on the paper of [ps] but under the ink, a shadow for instance. It is a
     * part of the picture of the pages: whoever changes it asks for that picture too.
     */
    fun drawUnderInk(canvas: Canvas, ps: PageSlot) = Unit

    /** True when it lies over a part of the area. Wet ink there is drawn below it, as finished ink is. */
    fun covers(left: Float, top: Float, right: Float, bottom: Float): Boolean = false

    /** Moves by [dt] seconds; true while it goes on moving. The overlay is drawn again by itself, unless it [movesWithInk]. */
    fun step(dt: Float): Boolean = false

    /** Nothing of it moves but what [drawWithInk] draws: it asks for that picture itself. */
    val movesWithInk: Boolean get() = false

    /** A pointer went down; true = it is meant for this. */
    fun claim(x: Float, y: Float, kind: PointerKind): Boolean

    /**
     * Asked right after [claim] has said yes: the pointer only may be meant for this. It is followed
     * without a [move] until it has gone some dp and [decide] is asked, however long it rests before.
     */
    val isUndecided: Boolean get() = false

    /**
     * The pointer that perhaps holds this is at ([x], [y]), far enough from where it came down that its
     * way says what it means. True = it holds this. False = it never did: a cancelled [end] follows, and
     * the pointer moves the page or draws, with every point it has gone through.
     */
    fun decide(x: Float, y: Float): Boolean = true

    /** The one pointer that holds it is at a new place. */
    fun move(x: Float, y: Float)

    /** A second finger went down while the first one holds it; false = that finger does nothing. */
    fun pairBegin(x0: Float, y0: Float, x1: Float, y1: Float): Boolean = false

    /** Two fingers hold it, in the order in which they came. */
    fun pairMove(x0: Float, y0: Float, x1: Float, y1: Float) = Unit

    /** Asked before [end]: a tap on what is held counts as the first of two for the page, which zooms with the second. The guest leaves that one alone ([claim]). */
    val tapCounts: Boolean get() = false

    /** Two taps have meant the page. What the first of them has done here is taken back. */
    fun onDoubleTap() = Unit

    /** While one finger holds it like this, a second one zooms the page: the first is taken back, as everywhere. */
    val letsPinch: Boolean get() = false

    /** One of the two fingers was lifted; the other one, at ([x], [y]), goes on dragging. */
    fun pairEnd(x: Float, y: Float) = Unit

    /**
     * Let go at ([x], [y]) with a speed of ([vx], [vy]) px/s.
     *
     * @param tap it was touched for a moment and not moved; when that is [cancelled] it was a tap
     *   with several fingers, which takes back a step or returns it and means nothing to what lies here
     * @param cancelled it was not let go: the pen came, the hand lies there, or the touch was
     *   something else. What the touch began is taken back
     */
    fun end(x: Float, y: Float, vx: Float, vy: Float, tap: Boolean, cancelled: Boolean)

    /**
     * The pen or a drawing finger went down outside of every guest, on [ps] or beside the pages.
     * True when that closes something of this guest: the touch then leaves no ink if it is only a tap.
     */
    fun onStrokeStarting(ps: PageSlot?): Boolean = false

    /** A finger tapped the canvas outside of every guest; true = that was meant for this, and nothing else happens. */
    fun onTapBeside(x: Float, y: Float): Boolean = false

    /** The view rests again after a scroll or a zoom: what was only scaled can be drawn sharp. */
    fun onViewSettled() = Unit

    /** The pages were drawn. Who waits for tiles looks here: they do not become others without that. In every frame that draws pages: no allocation. */
    fun onPagesDrawn() = Unit

    /** The page was deleted, or the document is closing. */
    fun onPageGone(pageId: String) = Unit
}

/**
 * The guests of one canvas. While [readOnly] is true they are neither drawn nor asked, and come
 * back afterwards as they were. [redraw] asks for a new picture of the overlay, with true for one of
 * the pages as well: what a guest draws under the ink is a part of that.
 *
 * Guests may come and go at any time, also while one of them is being called.
 */
internal class PageGuests(private val readOnly: () -> Boolean, private val redraw: (pages: Boolean) -> Unit) {
    /** From the lowest to the highest. Never changed, only replaced. */
    private var guests = NONE
    private var held: PageGuest? = null
    private var moving = false

    val isEmpty: Boolean get() = guests.isEmpty()

    /** A pointer holds one of them. */
    val isHeld: Boolean get() = held != null

    /** See [PageGuest.tapCounts]. */
    val tapCounts: Boolean get() = held?.tapCounts ?: false

    fun onDoubleTap() {
        for (g in guests) g.onDoubleTap()
    }

    /** Two fingers zoom the page although one of them holds a guest. */
    val letsPinch: Boolean get() = held?.letsPinch ?: false

    /** Lays [guest] on the page, above those of the same height. */
    fun add(guest: PageGuest) {
        if (guest in guests) return
        val at = guests.indexOfFirst { it.z > guest.z }.let { if (it < 0) guests.size else it }
        guests = Array(guests.size + 1) { if (it < at) guests[it] else if (it == at) guest else guests[it - 1] }
        redraw(false)
    }

    /** Takes [guest] away. A pointer that still holds it does nothing from now on. */
    fun remove(guest: PageGuest) {
        if (guest !in guests) return
        guests = guests.filter { it !== guest }.toTypedArray()
        if (held === guest) held = null
        redraw(false)
    }

    /** The guest of the class [type], or null. */
    fun <T : PageGuest> find(type: Class<T>): T? {
        for (g in guests) if (type.isInstance(g)) return type.cast(g)
        return null
    }

    fun draw(canvas: Canvas) {
        if (guests.isEmpty() || readOnly()) return
        for (g in guests) g.draw(canvas)
    }

    /** What goes along with the pen, on the surface that has the wet ink. */
    fun drawWithInk(canvas: Canvas) {
        if (guests.isEmpty() || readOnly()) return
        for (g in guests) g.drawWithInk(canvas)
    }

    /** Adds to [area] what [drawWithInk] paints on now. */
    fun coverWithInk(area: RectF) {
        if (guests.isEmpty() || readOnly()) return
        for (g in guests) g.coverWithInk(area)
    }

    /** See [PageGuest.isInkFree]. */
    fun isInkFree(covered: Covered): Boolean {
        if (guests.isEmpty() || readOnly()) return true
        for (g in guests) if (!g.isInkFree(covered)) return false
        return true
    }

    /** See [PageGuest.onPagesDrawn]. */
    fun onPagesDrawn() {
        for (g in guests) g.onPagesDrawn()
    }

    fun drawUnderInk(canvas: Canvas, ps: PageSlot) {
        if (guests.isEmpty() || readOnly()) return
        for (g in guests) g.drawUnderInk(canvas, ps)
    }

    /** True when one of them lies over a part of the area: wet ink there belongs below them. Those of the class [but] are left out. */
    fun covers(left: Float, top: Float, right: Float, bottom: Float, but: Class<out PageGuest>? = null): Boolean {
        if (guests.isEmpty() || readOnly()) return false
        for (g in guests) if (but?.isInstance(g) != true && g.covers(left, top, right, bottom)) return true
        return false
    }

    /** Moves all of them by [dt] seconds and asks for their picture, the last one included; true while something moves. */
    fun step(dt: Float): Boolean {
        if (guests.isEmpty()) {
            moving = false
            return false
        }
        var again = false
        var moves = false
        for (g in guests) if (g.step(dt)) {
            again = true
            if (!g.movesWithInk) moves = true
        }
        if (moves || moving) redraw(false)
        moving = moves
        return again
    }

    /** Offers a pointer to them, from the highest to the lowest; true = one took it. */
    fun claim(x: Float, y: Float, kind: PointerKind): Boolean {
        if (guests.isEmpty() || readOnly()) return false
        val asked = guests
        for (i in asked.indices.reversed()) {
            val g = asked[i]
            if (g.claim(x, y, kind)) {
                if (g in guests) held = g
                return true
            }
        }
        return false
    }

    /** The pointer that was claimed last only may be meant for the guest that took it. */
    val isUndecided: Boolean get() = held?.isUndecided ?: false

    /** See [PageGuest.decide]. */
    fun decide(x: Float, y: Float): Boolean = held?.decide(x, y) ?: true

    fun move(x: Float, y: Float) {
        held?.move(x, y)
    }

    fun pairBegin(x0: Float, y0: Float, x1: Float, y1: Float): Boolean = held?.pairBegin(x0, y0, x1, y1) ?: false

    fun pairMove(x0: Float, y0: Float, x1: Float, y1: Float) {
        held?.pairMove(x0, y0, x1, y1)
    }

    fun pairEnd(x: Float, y: Float) {
        held?.pairEnd(x, y)
    }

    /** See [PageGuest.end]. Does nothing when no guest is held (any more). */
    fun end(x: Float, y: Float, vx: Float, vy: Float, tap: Boolean, cancelled: Boolean) {
        val g = held ?: return
        held = null
        if (cancelled) g.end(x, y, 0f, 0f, tap, cancelled = true) else g.end(x, y, vx, vy, tap, cancelled = false)
    }

    /** A stroke begins outside of them; true when one of them was closed by that. */
    fun onStrokeStarting(ps: PageSlot?): Boolean {
        if (guests.isEmpty() || readOnly()) return false
        var closed = false
        for (g in guests) if (g.onStrokeStarting(ps)) closed = true
        return closed
    }

    /** A finger tapped outside of them; true when one of them has used the tap up. */
    fun onTapBeside(x: Float, y: Float): Boolean {
        if (guests.isEmpty() || readOnly()) return false
        val asked = guests
        for (i in asked.indices.reversed()) if (asked[i].onTapBeside(x, y)) return true
        return false
    }

    fun onViewSettled() {
        for (g in guests) g.onViewSettled()
    }

    fun onPageGone(pageId: String) {
        for (g in guests) g.onPageGone(pageId)
    }

    /** What [readOnly] says has changed: a held guest is let go, and all of them go or come back. */
    fun onReadOnlyChanged() {
        if (readOnly()) end(0f, 0f, 0f, 0f, tap = false, cancelled = true)
        if (guests.isNotEmpty()) redraw(true)
    }

    private companion object {
        val NONE = emptyArray<PageGuest>()
    }
}

/**
 * The stroke that is being drawn, as helpers see it. There is one of these per canvas, and it is
 * used again for the next stroke: read it, never keep it or anything in it.
 */
internal class LiveStroke {
    /** The page it is on. */
    lateinit var ps: PageSlot
        private set

    /** Its handle in the engine, for `NativeEngine.stroke…`. */
    var handle = 0L
        private set
    lateinit var tool: Tool
        private set

    /** The kind of pen; says something only when [tool] is the pen. */
    lateinit var penStyle: PenStyle
        private set
    lateinit var kind: PointerKind
        private set

    /** What is seen of it. */
    lateinit var wet: WetStroke
        private set
    var widthPt = 0f
        private set

    /** When it began (uptime ms). The fifth value of each sample counts from here. */
    var startedAtMs = 0L
        private set

    /** Millimetres on the glass per pt of the page, at the zoom it is drawn at. */
    var glassMmPerPt = 0f
        private set

    /** The newest samples: five values each, `x, y` (page pt), pressure, tilt, ms since the start. */
    var pts = EMPTY
        private set

    /** Number of samples in [pts]. */
    var count = 0
        private set

    /**
     * It was drawn before its page was there and only now becomes ink. Helpers treat it like any
     * other stroke, but without haptics, pills and pictures: the hand is elsewhere by now.
     */
    var replayed = false

    /**
     * It was not the hand that ended it: the system has taken the pen away, or the app went on to
     * something else. What was drawn stays, and nothing else follows from it.
     */
    var cutOff = false

    /**
     * A helper leads the stroke (`NativeEngine.strokeSetGuide`): it becomes no shape, and no other
     * helper touches it. One that lets go of it takes this back; the stroke is the hand's again.
     */
    var guided = false

    val x: Float get() = pts[count * 5 - 5]
    val y: Float get() = pts[count * 5 - 4]

    /** A new stroke with its first [count] samples in [pts]. [replayed] is kept. */
    fun begin(
        ps: PageSlot, handle: Long, tool: Tool, penStyle: PenStyle, kind: PointerKind, wet: WetStroke,
        widthPt: Float, startedAtMs: Long, glassMmPerPt: Float, pts: FloatArray, count: Int,
    ) {
        this.ps = ps
        this.handle = handle
        this.tool = tool
        this.penStyle = penStyle
        this.kind = kind
        this.wet = wet
        this.widthPt = widthPt
        this.startedAtMs = startedAtMs
        this.glassMmPerPt = glassMmPerPt
        guided = false
        cutOff = false
        moved(pts, count)
    }

    fun moved(pts: FloatArray, count: Int) {
        this.pts = pts
        this.count = count
    }

    private companion object {
        val EMPTY = FloatArray(0)
    }
}

/** Goes along with strokes of the pen, highlighter and shapes tool. See [StrokeAssists] for who is asked when. */
internal interface StrokeAssist {
    /** The engine has the stroke, but no sample of it yet: a guide set now holds from its first point. */
    fun begin(s: LiveStroke) = Unit

    /** The engine has got the samples in [LiveStroke.pts]. */
    fun move(s: LiveStroke) = Unit

    /** The pen rests, for the first time ([stage] 1) or longer ([stage] 2); true = this was meant for the helper. */
    fun hold(s: LiveStroke, stage: Int): Boolean = false

    /** The stroke had become a figure, and the pen has drawn on from it: it is a drawn line again, all of it. */
    fun drawsOn(s: LiveStroke) = Unit

    /**
     * The pen leaves the glass, and the stroke is about to become ink: the last chance to set or
     * change its guide, or to add a sample. True = that was done, the stroke looks different now.
     */
    fun lifted(s: LiveStroke): Boolean = false

    /** It is ink now, the element [elementId] of its page, and can be undone. */
    fun ended(s: LiveStroke, elementId: Long) = Unit

    /** It leaves no ink, or another helper leads it from now on. */
    fun cancelled(s: LiveStroke) = Unit
}

/**
 * The helpers of one canvas, always asked in the order of [all]. As soon as one of them leads the
 * stroke ([LiveStroke.guided]) it is alone with it until the end, also when it lets go of it; those
 * before it are told that it is over for them, those behind it never hear of it.
 *
 * For each stroke: [begin] between `strokeBegin` and the first `strokeFeed`, [moved] after every
 * `strokeFeed` with new samples, [hold] when the pen rests, and at the end [lifted] and [ended], or
 * [cancelled].
 */
internal class StrokeAssists(private vararg val all: StrokeAssist) {
    val stroke = LiveStroke()

    /** Leads the stroke. */
    private var leader: StrokeAssist? = null
    private var live = false

    /** True while a helper leads the stroke: no shape is made of it. */
    val isGuided: Boolean get() = live && stroke.guided

    /** [stroke] has just begun ([LiveStroke.begin]). */
    fun begin() {
        leader = null
        live = all.isNotEmpty()
        if (!live) return
        for (i in all.indices) {
            all[i].begin(stroke)
            if (stroke.guided) {
                lead(i, begun = i)
                return
            }
        }
    }

    fun moved(pts: FloatArray, count: Int) {
        if (!live) return
        stroke.moved(pts, count)
        val l = leader
        if (l != null) {
            l.move(stroke)
            return
        }
        for (i in all.indices) {
            all[i].move(stroke)
            if (stroke.guided) {
                lead(i, begun = all.size)
                return
            }
        }
    }

    /** The pen rests; true = a helper has dealt with it or leads the stroke. */
    fun hold(stage: Int): Boolean {
        if (!live) return false
        val l = leader
        if (l != null) {
            l.hold(stroke, stage)
            return true
        }
        for (i in all.indices) {
            val done = all[i].hold(stroke, stage)
            if (stroke.guided) lead(i, begun = all.size)
            if (done || stroke.guided) return true
        }
        return false
    }

    /** See [StrokeAssist.drawsOn]. */
    fun drawsOn() {
        if (live && leader == null) for (i in all.indices) all[i].drawsOn(stroke)
    }

    /** The pen leaves the glass; true = a helper has made another stroke of it. */
    fun lifted(): Boolean {
        if (!live) return false
        val l = leader
        if (l != null) return l.lifted(stroke)
        for (i in all.indices) {
            val changed = all[i].lifted(stroke)
            if (stroke.guided) lead(i, begun = all.size)
            if (changed || stroke.guided) return changed
        }
        return false
    }

    /** The stroke has become the element [elementId]. */
    fun ended(elementId: Long) {
        if (!live) return
        live = false
        val l = leader
        leader = null
        if (l != null) l.ended(stroke, elementId) else for (a in all) a.ended(stroke, elementId)
    }

    /** The stroke was taken back, or the engine made nothing of it. */
    fun cancelled() {
        if (!live) return
        live = false
        val l = leader
        leader = null
        if (l != null) l.cancelled(stroke) else for (a in all) a.cancelled(stroke)
    }

    /** The helper at [index] leads from now on; for the others of the first [begun] the stroke is over. */
    private fun lead(index: Int, begun: Int) {
        leader = all[index]
        for (k in 0 until begun) if (k != index) all[k].cancelled(stroke)
    }
}

/**
 * Something that is shown above the pages for a moment and goes by itself: ink that fades, a line that closes.
 * It only shows what is done already. Its time is that of the frames, and drawing it allocates nothing.
 */
internal interface OverlayEffect {
    /** It lies below all that was written since, and not above it with the selection. */
    val isBelowInk: Boolean

    /** The next frame shows the same as this one: it waits for something. */
    val isStill: Boolean get() = false

    /** The next frame shows it as it is at [now] (uptime ms); false: it is over. */
    fun animate(now: Long): Boolean

    /** Draws it in px of the canvas view. */
    fun draw(canvas: Canvas)

    /** What it stands for is not true any more: the content of [ps] was changed by more than new ink. */
    fun isAbout(ps: PageSlot): Boolean

    /** The tiles of [layer] on the area [l], [t], [r], [b] (page pt) of [ps] are to go on showing what they show. */
    fun holds(ps: PageSlot, layer: Int, l: Float, t: Float, r: Float, b: Float): Boolean = false
}

/**
 * The effects of one canvas, in the order in which they began. [frames] asks for frames, in which [animate] is
 * called; [redraw] has the overlay drawn again, and the pages with it when tiles were held or are held no more.
 */
internal class OverlayEffects(private val frames: () -> Unit, private val redraw: (pages: Boolean) -> Unit) {
    private val running = ArrayList<OverlayEffect>(2)

    val isRunning: Boolean get() = running.isNotEmpty()

    fun shows(effect: OverlayEffect): Boolean = effect in running

    fun start(effect: OverlayEffect) {
        running += effect
        redraw(false)
        frames()
    }

    fun animate(now: Long) {
        var changes = false
        for (i in running.indices.reversed()) {
            val effect = running[i]
            if (!effect.animate(now)) {
                running.removeAt(i)
                changes = true
            } else if (!effect.isStill) {
                changes = true
            }
        }
        if (changes) redraw(false)
    }

    /** All of them end now, or those that are about [ps]: what they were on their way to is there. */
    fun end(ps: PageSlot? = null) {
        if (running.isEmpty()) return
        val before = running.size
        for (i in running.indices.reversed()) if (ps == null || running[i].isAbout(ps)) running.removeAt(i)
        if (running.size != before) redraw(true)
    }

    fun end(effect: OverlayEffect) {
        if (running.remove(effect)) redraw(true)
    }

    fun draw(canvas: Canvas, belowInk: Boolean) {
        for (i in running.indices) if (running[i].isBelowInk == belowInk) running[i].draw(canvas)
    }

    fun holds(ps: PageSlot, layer: Int, l: Float, t: Float, r: Float, b: Float): Boolean {
        for (i in running.indices) if (running[i].holds(ps, layer, l, t, r, b)) return true
        return false
    }
}

/** What the hand feels when something happens on the canvas: one event, one of these. */
internal enum class Tick {
    /** Something is noticed: the pen meets an edge, a change is kept. */
    SOFT,

    /** Something falls into its place: an angle, a line, a shape that is recognised, a step back. */
    SNAP,

    /** Letting go does something else from here on. */
    THRESHOLD,

    /** It is done. */
    CONFIRM,

    /** It does not go on here. */
    REJECT,

    /** Something is switched off. */
    OFF,

    /** The hold is recognised. */
    LONG_PRESS;

    /** The [HapticFeedbackConstants] to play on a device with API level [sdk]: the nearest there is. */
    fun constant(sdk: Int = Build.VERSION.SDK_INT): Int = when (this) {
        SOFT -> HapticFeedbackConstants.CLOCK_TICK
        SNAP -> if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CONTEXT_CLICK
        THRESHOLD ->
            if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.CONTEXT_CLICK
        CONFIRM -> if (sdk >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
        REJECT -> if (sdk >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
        OFF -> if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CLOCK_TICK
        LONG_PRESS -> HapticFeedbackConstants.LONG_PRESS
    }
}

/** The springs of the app's motion scheme, for what is drawn on the canvas and moves with its frames. */
internal object CanvasSprings {
    /** Small things that grow, shrink or move a little. */
    fun fastSpatial() = SpringAxis(stiffness = 800f, dampingRatio = 0.6f)

    fun defaultSpatial() = SpringAxis(stiffness = 380f, dampingRatio = 0.8f)

    /** Colours and alpha that go or change quickly. */
    fun fastEffects() = SpringAxis(stiffness = 3800f, dampingRatio = 1f)

    /** Colours and alpha that come. */
    fun defaultEffects() = SpringAxis(stiffness = 1600f, dampingRatio = 1f)
}

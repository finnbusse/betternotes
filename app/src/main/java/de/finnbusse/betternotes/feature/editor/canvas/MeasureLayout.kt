package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Finds the places of the numbers at a figure, all in px of the canvas: a length outside of the figure beside the
 * middle of its side, an angle in its corner, a radius beside the line it is measured on. Where that is
 * taken, or lies under the hand, there are second best places; and when all of those are taken the number is left out.
 *
 * Sides that share a number ([Measure.twin]) have it once, at one of them. A number keeps its place while that is any good, so
 * nothing jumps to and fro while a corner is pulled. One object per
 * canvas; it makes nothing new for a frame. [density] is px per dp.
 */
internal class MeasureLayout(private val density: Float) {
    /** Where the number of a measure stands: with its middle at ([x], [y]). */
    class Label {
        var x = 0f
        var y = 0f
        var halfWidth = 0f
        var halfHeight = 0f

        /** Which of its places it has; [NONE] while it is left out. */
        var place = NONE

        /** Of the sides that share its number it is this one that says it. */
        var holds = false

        /** Radius of the arc in the corner of an angle; 0 without one. */
        var arc = 0f

        /** The line that a radius or half an axis is measured on goes from the centre of the figure to here. */
        var endX = 0f
        var endY = 0f

        val isShown: Boolean get() = place != NONE
    }

    private val labels = Array(2 * FigureMeasures.MOST_NODES) { Label() }

    /** Its number has been looked at in this frame. */
    private val isLaid = BooleanArray(labels.size)

    operator fun get(i: Int): Label = labels[i]

    // ---- the figure on the glass
    val x = FloatArray(FigureMeasures.MOST_NODES)
    val y = FloatArray(FigureMeasures.MOST_NODES)
    var centreX = 0f
        private set
    var centreY = 0f
        private set
    private var nodes = 0

    /** Its line in short straight pieces, `x, y` each. */
    private var line = FloatArray(2 * 256)
    private var points = 0

    // ---- where no number may stand
    private var left = 0f
    private var top = 0f
    private var right = 0f
    private var bottom = 0f

    /** `left, top, right, bottom` each. */
    private var taken = FloatArray(4 * 16)
    private var takens = 0

    // ---- the best place of the label that is looked at
    private var best = NONE
    private var bestCost = 0f
    private var bestX = 0f
    private var bestY = 0f

    /** The figure is shown [scale] px per pt with the page's origin at ([originX], [originY]). */
    fun figure(f: FigureRead, scale: Float, originX: Float, originY: Float) {
        nodes = min(f.count, FigureMeasures.MOST_NODES)
        for (i in 0 until nodes) {
            x[i] = originX + scale * f.x[i]
            y[i] = originY + scale * f.y[i]
        }
        centreX = originX + scale * f.centreX
        centreY = originY + scale * f.centreY
        trace(f)
        takens = 0
    }

    /** Numbers stay inside of this. */
    fun window(left: Float, top: Float, right: Float, bottom: Float) {
        val m = MARGIN_DP * density
        this.left = left + m
        this.top = top + m
        this.right = right - m
        this.bottom = bottom - m
    }

    /** Something lies here: the chrome, the hand. */
    fun take(left: Float, top: Float, right: Float, bottom: Float) {
        if (taken.size < 4 * (takens + 1)) taken = taken.copyOf(2 * taken.size)
        val o = 4 * takens++
        taken[o] = left
        taken[o + 1] = top
        taken[o + 2] = right
        taken[o + 3] = bottom
    }

    /**
     * The hand is at ([x], [y]): a pen with the hand below it, to the side it [leans] to (-1 left, 1 right, 0 when nobody
     * knows), or a finger that covers more.
     */
    fun hand(x: Float, y: Float, isPen: Boolean, leans: Int) {
        val dp = density
        if (isPen) {
            val side = PEN_SIDE_DP * dp
            val wide = PEN_WIDE_DP * dp
            take(x - if (leans > 0) side else wide, y + PEN_BELOW_DP * dp, x + if (leans < 0) side else wide, y + HAND_DP * dp)
        } else {
            val r = FINGER_DP * dp
            take(x - r, y - r, x + r, y + HAND_DP * dp)
        }
    }

    /** All places are given anew: another figure, another hand. */
    fun forget() {
        for (l in labels) {
            l.place = NONE
            l.holds = false
        }
    }

    /** The hand is not in the way any more: every number goes to the best place at the side or corner where it is. */
    fun loosen() {
        for (l in labels) l.place = NONE
    }

    /**
     * Finds a place for every number of [m] that is said. [widths] in px, all are [height] px high. [held] is the handle that is in
     * the hand, else -1: its angle comes first, then what else the hand changes, then the rest.
     */
    fun lay(f: FigureRead, m: FigureMeasures, widths: FloatArray, height: Float, held: Int) {
        val given = takens
        isLaid.fill(false)
        for (i in 0 until nodes) if (!f.isSmooth(i)) {
            val r = HANDLE_DP * density
            take(x[i] - r, y[i] - r, x[i] + r, y[i] + r)
        }
        for (pass in 0..2) for (i in 0 until m.count) {
            val measure = m[i]
            if (pass != if (measure.kind == MeasureKind.ANGLE && measure.at == held) 0 else if (measure.changes) 1 else 2) continue
            if (isLaid[i]) continue
            val l = labels[i]
            l.halfWidth = widths[i] / 2f
            l.halfHeight = height / 2f
            l.arc = 0f
            if (!measure.isSaid) {
                l.place = NONE
                l.holds = false
                continue
            }
            if (measure.kind == MeasureKind.LENGTH) {
                sides(f, m, measure.twin, widths[i] / 2f, height / 2f)
                continue
            }
            best = NONE
            bestCost = Float.MAX_VALUE
            when (measure.kind) {
                MeasureKind.LENGTH -> Unit
                MeasureKind.ANGLE -> angle(measure, l)
                MeasureKind.RADIUS -> if (f.isRound) spokes(l, 0, 1, held) else bow(measure, l)
                MeasureKind.AXIS_A, MeasureKind.AXIS_B -> spokes(l, measure.a, 2, held)
            }
            l.place = best
            if (best == NONE) {
                l.arc = if (measure.isRight) l.arc else 0f
                continue
            }
            stand(l, bestX, bestY)
        }
        takens = given
    }

    private fun stand(l: Label, x: Float, y: Float) {
        l.x = x
        l.y = y
        val gap = BETWEEN_DP * density
        take(x - l.halfWidth - gap, y - l.halfHeight, x + l.halfWidth + gap, y + l.halfHeight)
    }

    // ------------------------------------------------------------------ the places of each kind

    /**
     * The number of all sides that share one ([Measure.twin] is [twin]), at one of them: where it is already, as long as that is
     * about as good as the others; at first rather at the upper one or the one on the right.
     */
    private fun sides(f: FigureRead, m: FigureMeasures, twin: Int, halfWidth: Float, halfHeight: Float) {
        var holder = NONE
        var holders = 0
        for (i in twin until m.count) if (m[i].twin == twin && m[i].isSaid && labels[i].holds) {
            holder = i
            holders++
        }
        // they have just become the same: as at first
        if (holders > 1) holder = NONE
        var at = NONE
        var place = NONE
        var cost = Float.MAX_VALUE
        var atX = 0f
        var atY = 0f
        for (i in twin until m.count) {
            if (m[i].kind != MeasureKind.LENGTH || m[i].twin != twin || !m[i].isSaid) continue
            val l = labels[i]
            isLaid[i] = true
            l.halfWidth = halfWidth
            l.halfHeight = halfHeight
            l.arc = 0f
            best = NONE
            bestCost = Float.MAX_VALUE
            side(f, m[i], l)
            l.place = NONE
            l.holds = false
            if (best == NONE) continue
            val c = bestCost + if (holder == i) 0f else if (holder != NONE) KEEPS else if (isBehind(m, i)) BEHIND else 0f
            if (c >= cost) continue
            at = i
            place = best
            cost = c
            atX = bestX
            atY = bestY
        }
        if (at == NONE) return
        labels[at].place = place
        labels[at].holds = true
        stand(labels[at], atX, atY)
    }

    /** Another side that shares the number of the side [i] lies more to the top or to the right. */
    private fun isBehind(m: FigureMeasures, i: Int): Boolean {
        fun height(k: Int) = 0.9f * (x[m[k].a] + x[m[k].b]) - (y[m[k].a] + y[m[k].b])
        for (k in 0 until m.count) if (k != i && m[k].kind == MeasureKind.LENGTH && m[k].twin == m[i].twin && m[k].isSaid && height(k) > height(i) + density) return true
        return false
    }

    /** Beside the side, at its middle or a little off it, on the one side or on the other. */
    private fun side(f: FigureRead, m: Measure, l: Label) {
        val ax = x[m.a]
        val ay = y[m.a]
        val dx = x[m.b] - ax
        val dy = y[m.b] - ay
        val length = hypot(dx, dy)
        if (length < 1f) return
        // a side that is shorter than its number has none
        val along = 2 * (abs(dx) * l.halfWidth + abs(dy) * l.halfHeight) / length
        if (length < along * if (l.isShown) SHORT_KEEPS else 1f) return
        val nx = dy / length
        val ny = -dx / length
        val out = outside(f, m, nx, ny)
        for (step in 0 until 5) {
            // the middle, and then to both sides of it
            val t = 0.5f + (step + 1) / 2 * (if (step % 2 == 0) STEP else -STEP)
            for (turned in 0..1) {
                val s = if (turned == 0) 1f else -1f
                val inwards = if (s * out > 0) 0f else abs(out) * INSIDE
                beside(l, 2 * step + turned, ax + t * dx, ay + t * dy, s * nx, s * ny, (step + 1) / 2 * ASIDE + inwards)
            }
        }
    }

    /** How surely ([nx], [ny]) leads out of the figure at the side of [m]: 1 out, -1 in. Of an open line it is where the rest does not lie. */
    private fun outside(f: FigureRead, m: Measure, nx: Float, ny: Float): Float {
        if (f.isClosed) {
            var area = 0f
            for (i in 0 until nodes) {
                val j = if (i + 1 == nodes) 0 else i + 1
                area += x[i] * y[j] - x[j] * y[i]
            }
            return if (area >= 0f) 1f else -1f
        }
        val mx = (x[m.a] + x[m.b]) / 2f
        val my = (y[m.a] + y[m.b]) / 2f
        var away = 0f
        var size = 1f
        for (i in 0 until nodes) {
            away -= (x[i] - mx) * nx + (y[i] - my) * ny
            size += abs((x[i] - mx) * nx + (y[i] - my) * ny)
        }
        // all on one line: above it
        return if (size < 4 * density) (if (ny > 0f || ny == 0f && nx < 0f) -1f else 1f) else away / size
    }

    /**
     * In the corner, on the line that halves the angle; beyond the tip where there is no room between the sides. An angle the hand
     * changes is not left out as long as there is room anywhere around its corner: farther in, or in any other direction, so
     * far out that it is clear of the hand.
     */
    private fun angle(m: Measure, l: Label) {
        val cx = x[m.at]
        val cy = y[m.at]
        val a = hypot(x[m.a] - cx, y[m.a] - cy)
        val b = hypot(x[m.b] - cx, y[m.b] - cy)
        val shorter = min(a, b)
        if (shorter < 1f) return
        val ax = (x[m.a] - cx) / a
        val ay = (y[m.a] - cy) / a
        val bx = (x[m.b] - cx) / b
        val by = (y[m.b] - cy) / b
        val dp = density
        val half = m.exact / 2f * (PI / 180.0).toFloat()
        val least = min(ARC_DP * dp, ARC_OF_SIDE * shorter)
        if (m.isRight) {
            // the mark says it
            l.arc = min(RIGHT_DP * dp, ARC_OF_SIDE * shorter)
            return
        }
        var ux = ax + bx
        var uy = ay + by
        val u = hypot(ux, uy)
        if (u < 1e-3f) {
            ux = -ay
            uy = ax
        } else {
            ux /= u
            uy /= u
        }
        if (m.exact > 180f) {
            ux = -ux
            uy = -uy
        }
        val gap = GAP_DP * dp
        // so far out the box is clear of both sides, and of an arc in the corner
        val reach = min(if (abs(ux) < 1e-3f) Float.MAX_VALUE else l.halfWidth / abs(ux), if (abs(uy) < 1e-3f) Float.MAX_VALUE else l.halfHeight / abs(uy))
        var t = least + ARC_GAP_DP * dp + reach
        if (m.exact < 180f) {
            val s = max(sin(half), 1e-3f)
            t = max(t, (gap + abs(ay) * l.halfWidth + abs(ax) * l.halfHeight) / s)
            t = max(t, (gap + abs(by) * l.halfWidth + abs(bx) * l.halfHeight) / s)
        }
        val farthest = FARTHEST_OF_SIDE * shorter * cos(min(half, 1f))
        for (step in 0..if (m.changes) FARTHER else 0) {
            val s = t + step * FARTHER_DP * dp
            if (s + reach * 0.5f <= farthest) offer(l, 2 * step, cx + s * ux, cy + s * uy, step * 0.5f)
        }
        val away = (HANDLE_DP + GAP_DP) * dp
        offer(l, 1, cx - (away + reach) * ux, cy - (away + reach) * uy, BEYOND)
        if (m.changes) around(l, cx, cy, away, -ux, -uy)
        if (best == NONE) return
        val isInside = best < AROUND && best % 2 == 0
        l.arc = if (isInside) max(least, min(t + best / 2 * FARTHER_DP * dp - reach - ARC_GAP_DP * dp, ARC_MOST_DP * dp)) else least
    }

    /** In any direction from ([cx], [cy]), [away] px or more from there; rather towards ([ox], [oy]). */
    private fun around(l: Label, cx: Float, cy: Float, away: Float, ox: Float, oy: Float) {
        for (i in 0 until DIRECTIONS) {
            val w = 2 * PI.toFloat() * i / DIRECTIONS
            val dx = sin(w)
            val dy = -cos(w)
            val clear = away + abs(dx) * l.halfWidth + abs(dy) * l.halfHeight
            val turned = (1 - dx * ox - dy * oy) / 2
            for (step in 0..FARTHER) {
                val s = clear + step * FARTHER_DP * density
                offer(l, AROUND + (FARTHER + 1) * i + step, cx + s * dx, cy + s * dy, BEYOND + turned + step * 0.5f)
            }
        }
    }

    /**
     * Beside a line from the centre to an end of an axis: to every [step]th from [first] on, whichever has room, or to the
     * one that is in the hand ([held]). Outside when the figure is too small for that.
     */
    private fun spokes(l: Label, first: Int, step: Int, held: Int) {
        val isHeld = held >= 0 && (held - first) % step == 0
        for (end in first until 4 step step) if (!isHeld || end == held) spoke(l, end)
        for (i in 0 until 4) {
            val ox = x[i] - centreX
            val oy = y[i] - centreY
            val o = max(hypot(ox, oy), 1f)
            val dot = HANDLE_DP * density
            beside(l, OUTSIDE + i, x[i] + dot * ox / o, y[i] + dot * oy / o, ox / o, oy / o, BEYOND + 2f + oy / o)
        }
        if (best == NONE) return
        val at = if (best < OUTSIDE) best / PER_SPOKE else best - OUTSIDE
        val end = if (isHeld) held else if ((at - first) % step == 0) at else first
        l.endX = x[end]
        l.endY = y[end]
    }

    private fun spoke(l: Label, end: Int) {
        val dx = x[end] - centreX
        val dy = y[end] - centreY
        val length = hypot(dx, dy)
        if (length < 1f) return
        // rather to the right, and rather one that is level
        val aside = TURNED * (1 - dx / length)
        val nx = dy / length
        val ny = -dx / length
        // rather above it
        val up = -ny
        for (step in 0..2) {
            val t = 0.5f + (step + 1) / 2 * (if (step % 2 == 0) STEP else -STEP) / 2
            val at = (step + 1) / 2 * ASIDE + aside
            beside(l, PER_SPOKE * end + 2 * step, centreX + t * dx, centreY + t * dy, nx, ny, at + INSIDE / 2 * (1 - up))
            beside(l, PER_SPOKE * end + 2 * step + 1, centreX + t * dx, centreY + t * dy, -nx, -ny, at + INSIDE / 2 * (1 + up))
        }
    }

    /** Beside an arc, at the node in its middle. */
    private fun bow(m: Measure, l: Label) {
        val dx = x[m.b] - x[m.a]
        val dy = y[m.b] - y[m.a]
        val length = hypot(dx, dy)
        if (length < 1f) return
        var nx = dy / length
        var ny = -dx / length
        val high = (x[m.at] - x[m.a]) * nx + (y[m.at] - y[m.a]) * ny
        if (high < 0f) {
            nx = -nx
            ny = -ny
        }
        beside(l, 0, x[m.at], y[m.at], nx, ny, 0f)
        beside(l, 1, x[m.at], y[m.at], -nx, -ny, INSIDE)
    }

    // ------------------------------------------------------------------ one place

    /** The label beside ([px], [py]), as far off in the direction ([nx], [ny]) as it takes to be clear of a line across. */
    private fun beside(l: Label, place: Int, px: Float, py: Float, nx: Float, ny: Float, cost: Float) {
        val away = GAP_DP * density + abs(nx) * l.halfWidth + abs(ny) * l.halfHeight
        offer(l, place, px + away * nx, py + away * ny, cost)
    }

    /** Takes [place] with the middle at ([cx], [cy]) if it is free, and cheaper than what there is. Where the label is already is cheaper. */
    private fun offer(l: Label, place: Int, cx: Float, cy: Float, cost: Float) {
        val keeps = l.place == place
        val c = if (keeps) cost - KEEPS else cost
        if (c >= bestCost || !isFree(cx, cy, l.halfWidth, l.halfHeight, if (keeps) KEEPS_DP * density else 0f)) return
        best = place
        bestCost = c
        bestX = cx
        bestY = cy
    }

    /** Nothing lies in the box around ([cx], [cy]) that is [less] px smaller on every side. */
    private fun isFree(cx: Float, cy: Float, halfWidth: Float, halfHeight: Float, less: Float): Boolean {
        val l = cx - halfWidth + less
        val r = cx + halfWidth - less
        val t = cy - halfHeight + less
        val b = cy + halfHeight - less
        if (l < left || t < top || r > right || b > bottom) return false
        for (i in 0 until takens) {
            val o = 4 * i
            if (l < taken[o + 2] && r > taken[o] && t < taken[o + 3] && b > taken[o + 1]) return false
        }
        for (i in 0 until points - 1) if (crosses(line[2 * i], line[2 * i + 1], line[2 * i + 2], line[2 * i + 3], l, t, r, b)) return false
        return true
    }

    /** Whether the way from a to b goes through the box. */
    private fun crosses(ax: Float, ay: Float, bx: Float, by: Float, l: Float, t: Float, r: Float, b: Float): Boolean {
        if (max(ax, bx) < l || min(ax, bx) > r || max(ay, by) < t || min(ay, by) > b) return false
        val dx = bx - ax
        val dy = by - ay
        // the corners of the box lie on both sides of the line through a and b
        val p = dx * (t - ay) - dy * (l - ax)
        val q = dx * (t - ay) - dy * (r - ax)
        val u = dx * (b - ay) - dy * (l - ax)
        val v = dx * (b - ay) - dy * (r - ax)
        return !(p > 0 && q > 0 && u > 0 && v > 0 || p < 0 && q < 0 && u < 0 && v < 0)
    }

    // ------------------------------------------------------------------ the line of the figure

    private fun trace(f: FigureRead) {
        points = 0
        if (f.isRound) {
            val ux = x[0] - centreX
            val uy = y[0] - centreY
            val vx = x[1] - centreX
            val vy = y[1] - centreY
            for (i in 0..ROUND) {
                val a = 2 * PI.toFloat() * i / ROUND
                add(centreX + cos(a) * ux + sin(a) * vx, centreY + cos(a) * uy + sin(a) * vy)
            }
            return
        }
        val last = if (f.isClosed) nodes else nodes - 1
        if (nodes == 0) return
        var from = 0
        while (from < nodes && f.isClosed && f.isSmooth(from)) from++
        if (from == nodes) from = 0
        add(x[from], y[from])
        var i = 0
        while (i < last) {
            val a = (from + i) % nodes
            val s = (a + 1) % nodes
            val b = (a + 2) % nodes
            if (i + 2 <= last && f.isSmooth(s) && !f.isSmooth(a) && !f.isSmooth(b)) {
                arc(x[a], y[a], x[s], y[s], x[b], y[b])
                i += 2
            } else {
                add(x[s], y[s])
                i++
            }
        }
    }

    private fun arc(ax: Float, ay: Float, sx: Float, sy: Float, bx: Float, by: Float) {
        val cx = Arc.centreX(ax, ay, sx, sy, bx, by)
        if (cx.isNaN()) return add(bx, by)
        val cy = Arc.centreY(ax, ay, sx, sy, bx, by)
        val turn = Arc.opening(ax, ay, sx, sy, bx, by) * (PI / 180.0).toFloat()
        val sign = if ((sx - ax) * (by - ay) - (sy - ay) * (bx - ax) > 0f) 1f else -1f
        val steps = 2 + floor(turn / ARC_STEP).toInt()
        for (i in 1..steps) {
            val w = sign * turn * i / steps
            val c = cos(w)
            val s = sin(w)
            add(cx + c * (ax - cx) - s * (ay - cy), cy + s * (ax - cx) + c * (ay - cy))
        }
    }

    private fun add(px: Float, py: Float) {
        if (line.size < 2 * (points + 1)) line = line.copyOf(2 * line.size)
        line[2 * points] = px
        line[2 * points + 1] = py
        points++
    }

    companion object {
        const val NONE = -1

        /** Between a number and the line it belongs to. */
        const val GAP_DP = 6f

        /** Between two numbers. */
        const val BETWEEN_DP = 4f
        const val MARGIN_DP = 6f

        /** The arc in a corner, and its largest size where the number can only stand farther out. */
        const val ARC_DP = 15f
        const val ARC_MOST_DP = 40f
        const val ARC_GAP_DP = 3f

        /** The mark of a right angle: so large that what is in it is seen beside the dot one pulls, and beside the ring around that. */
        const val RIGHT_DP = 28f

        /** Kept free around a corner: the dot one pulls, also in the hand. */
        const val HANDLE_DP = 7f

        /** What a hand with a pen covers, seen from the tip, and what a finger covers. */
        const val PEN_BELOW_DP = 4f
        const val PEN_SIDE_DP = 14f
        const val PEN_WIDE_DP = 64f
        const val FINGER_DP = 30f
        const val HAND_DP = 280f

        private const val ARC_OF_SIDE = 0.3f

        /** An angle is not written farther from its corner than this part of the shorter side. */
        private const val FARTHEST_OF_SIDE = 0.75f

        /** Along a side, from its middle to the next place. */
        private const val STEP = 0.16f

        // the price of a place that is not the first
        private const val ASIDE = 1f
        private const val INSIDE = 2.6f
        private const val BEYOND = 2f
        private const val TURNED = 0.4f

        /** An angle in the hand has places in so many directions, and in each so many more farther out, so far apart; the first of them. */
        private const val DIRECTIONS = 12
        private const val FARTHER = 2
        private const val FARTHER_DP = 18f
        private const val AROUND = 2 * FARTHER + 2

        /** So many places there are beside the line to one end of an axis; the first one outside of the circle or ellipse. */
        private const val PER_SPOKE = 6
        private const val OUTSIDE = 4 * PER_SPOKE

        /** Of sides that share a number, one that is not the upper or the right one. */
        private const val BEHIND = 0.5f

        /** Another place has to be so much better before a number moves there. */
        private const val KEEPS = 1.4f
        private const val KEEPS_DP = 3f
        private const val SHORT_KEEPS = 0.85f

        private const val ROUND = 48
        private const val ARC_STEP = 0.2f
    }
}

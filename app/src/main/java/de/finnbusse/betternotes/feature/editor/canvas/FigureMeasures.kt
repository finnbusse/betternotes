package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/** What a number at a figure says. */
internal enum class MeasureKind {
    /** The straight side from the handle `a` to the handle `b`, hundredths of a cm. */
    LENGTH,

    /** The angle at the handle `at` between the sides to `a` and to `b`, degrees. */
    ANGLE,

    /** The radius of a circle, or of the arc from `a` over `at` to `b`, hundredths of a cm. */
    RADIUS,

    /** The two half axes of an ellipse that is no circle. */
    AXIS_A,
    AXIS_B,
}

/** One number at a figure, see [MeasureKind]. */
internal class Measure {
    var kind = MeasureKind.LENGTH
    var a = 0
    var b = 0
    var at = 0

    /** Before rounding: pt or degrees. */
    var exact = 0f

    /** What [exact] was when the figure was read the last time; NaN when it was not. */
    var last = Float.NaN

    /** As it is said: hundredths of a cm, whole millimetres mostly (see [FigureMeasures.said]), or degrees. */
    var value = 0

    /** An angle that is right, and not only nearly. */
    var isRight = false

    /** The hand changes it. */
    var changes = false

    /** It is written, and not left out because another one says it, or because it is one of too many. */
    var isSaid = false

    /** The first measure that says the same as this one (its own number when there is none before). */
    var same = 0

    /** The first side that is parallel to this one and as long (its own number when there is none before): one number says both. */
    var twin = 0

    /** What it was when the hand took hold. */
    var before = 0f
}

/**
 * What there is to measure at a figure, as a drawing in a maths book has it. Everything follows from the handles
 * and the pieces of line between them; no kind of figure is named here.
 *
 * The numbers fit together: the angles of a closed figure add up to what they have to, what is the same says the same, and
 * parallel sides of the same length share one number ([Measure.twin]).
 * In whatever has more than [FEW] sides only what the hand changes is said, of all of it each number once, and nothing when
 * that is still more than [MOST].
 *
 * One object per canvas; it makes nothing new while a figure is pulled.
 */
internal class FigureMeasures {
    private val all = Array(2 * MOST_NODES) { Measure() }
    var count = 0
        private set

    operator fun get(i: Int): Measure = all[i]

    /** The pieces of the line between two corners: straight, an arc over one smooth node, or a curve over more. */
    private var pieces = 0

    /** The hand has got hold of something and [begin] has not been told of its measures yet. */
    private var isNew = true

    /** The angles while they are rounded together. */
    private val rounding = AngleRounding(MOST_NODES)

    /** Another figure, or another hand: what it is now is what changes are seen from. */
    fun begin() {
        isNew = true
    }

    /** Reads what [f] measures. [held] is the handle in the hand, -1 when the hand changes all of it. */
    fun read(f: FigureRead, held: Int) {
        val before = count
        count = 0
        pieces = 0
        if (f.isRound) axes(f) else if (f.count in 2..MOST_NODES) path(f)
        if (isNew || count != before) for (i in 0 until count) all[i].before = all[i].exact
        isNew = false
        round(f)
        choose(held)
    }

    /** It has one single measure (a line, an arc): that is said beside the hand and not on the figure. */
    val isSingle: Boolean get() = pieces == 1 && count == 1

    private fun add(kind: MeasureKind, a: Int, b: Int, at: Int, exact: Float) {
        val m = all[count++]
        m.kind = kind
        m.a = a
        m.b = b
        m.at = at
        m.last = if (isNew) Float.NaN else m.exact
        m.exact = exact
    }

    private fun axes(f: FigureRead) {
        val u = hypot(f.x[0] - f.centreX, f.y[0] - f.centreY)
        val v = hypot(f.x[1] - f.centreX, f.y[1] - f.centreY)
        pieces = 2
        if (abs(u - v) <= SAME_PT) {
            add(MeasureKind.RADIUS, 0, 2, 1, (u + v) / 2)
        } else {
            add(MeasureKind.AXIS_A, 0, 2, 0, u)
            add(MeasureKind.AXIS_B, 1, 3, 1, v)
        }
    }

    private fun path(f: FigureRead) {
        val n = f.count
        var from = 0
        if (f.isClosed) {
            while (from < n && f.isSmooth(from)) from++
            if (from == n) return
        }
        // first the sides, then the angles: a measure keeps its number as long as the figure keeps its nodes
        var i = from
        val last = if (f.isClosed) from + n else n - 1
        while (i < last) {
            var j = i + 1
            while (j < last && f.isSmooth(j % n)) j++
            pieces++
            val a = i % n
            val b = j % n
            if (j == i + 1) {
                add(MeasureKind.LENGTH, a, b, a, hypot(f.x[b] - f.x[a], f.y[b] - f.y[a]))
            } else if (j == i + 2 && a != b) {
                val r = radius(f, a, i + 1 - (if (i + 1 >= n) n else 0), b)
                if (!r.isNaN()) add(MeasureKind.RADIUS, a, b, (i + 1) % n, r)
            }
            i = j
        }
        val sides = count
        for (s in 0 until sides) {
            // the angle between a side and the next one, where both are straight
            val m = all[s]
            if (m.kind != MeasureKind.LENGTH) continue
            for (t in 0 until sides) {
                val next = all[t]
                if (t == s || next.kind != MeasureKind.LENGTH || next.a != m.b || !f.isClosed && m.b == n - 1) continue
                add(MeasureKind.ANGLE, m.a, next.b, m.b, 0f)
            }
        }
        angles(f, sides)
    }

    /** Radius of the arc over three nodes; NaN when they lie on one line. */
    private fun radius(f: FigureRead, a: Int, s: Int, b: Int): Float {
        val r = Arc.radius(f.x[a], f.y[a], f.x[s], f.y[s], f.x[b], f.y[b])
        return if (r.isNaN() || r > FLAT_PT) Float.NaN else r
    }

    /** The angles, those of a closed figure on its inner side. */
    private fun angles(f: FigureRead, sides: Int) {
        var area = 0f
        for (i in 0 until f.count) {
            val j = (i + 1) % f.count
            area += f.x[i] * f.y[j] - f.x[j] * f.y[i]
        }
        for (i in sides until count) {
            val m = all[i]
            val ax = f.x[m.a] - f.x[m.at]
            val ay = f.y[m.a] - f.y[m.at]
            val bx = f.x[m.b] - f.x[m.at]
            val by = f.y[m.b] - f.y[m.at]
            var angle = atan2(bx * ay - by * ax, ax * bx + ay * by) * (180.0 / PI).toFloat()
            if (f.isClosed && area < 0f || !f.isClosed && angle < 0f) angle = -angle
            if (angle < 0f) angle += 360f
            m.exact = angle
        }
    }

    // ------------------------------------------------------------------ rounding

    private fun round(f: FigureRead) {
        var angles = 0
        for (i in 0 until count) {
            val m = all[i]
            m.isRight = false
            m.same = i
            for (j in 0 until i) if (isLike(all[j], m)) {
                m.same = all[j].same
                break
            }
            m.twin = i
            for (j in 0 until i) if (isTwin(f, all[j], m)) {
                m.twin = all[j].twin
                break
            }
            if (m.kind == MeasureKind.ANGLE) {
                m.isRight = abs(m.exact - 90f) <= RIGHT_DEGREES
                angles++
            } else {
                m.value = if (m.same != i) all[m.same].value else said(m)
            }
        }
        if (angles == 0) return
        val together = f.isClosed && angles == f.count
        rounding.begin()
        for (i in 0 until count) if (all[i].kind == MeasureKind.ANGLE) rounding.add(all[i].exact, all[i].same)
        rounding.round(if (together) 180 * (angles - 2) else -1)
        var k = 0
        for (i in 0 until count) if (all[i].kind == MeasureKind.ANGLE) all[i].value = rounding.value(k++)
    }

    /**
     * A length in hundredths of a cm: rounded to millimetres, and to half ones where it stands still on one. What catches between the
     * lines of the paper is said as it is ("1,25 cm"), and a number that runs along with the hand keeps its digits.
     */
    private fun said(m: Measure): Int {
        val mm = m.exact / SetSquareShape.PT_PER_MM
        val halves = (2 * mm).roundToInt()
        val isStill = m.last.isNaN() || abs(m.exact - m.last) <= SAME_PT
        return if (isStill && abs(m.exact - halves * SetSquareShape.PT_PER_MM / 2) <= ON_PT) 5 * halves else 10 * mm.roundToInt()
    }

    private fun isLike(a: Measure, b: Measure): Boolean =
        a.kind == b.kind && abs(a.exact - b.exact) <= if (a.kind == MeasureKind.ANGLE) SAME_DEGREES else SAME_PT

    /** Two sides that are as long as each other, and so parallel that their ends lie no farther off. */
    private fun isTwin(f: FigureRead, a: Measure, b: Measure): Boolean {
        if (a.kind != MeasureKind.LENGTH || !isLike(a, b)) return false
        val cross = (f.x[a.b] - f.x[a.a]) * (f.y[b.b] - f.y[b.a]) - (f.y[a.b] - f.y[a.a]) * (f.x[b.b] - f.x[b.a])
        return abs(cross) <= SAME_PT * a.exact
    }

    // ------------------------------------------------------------------ which are said

    private fun choose(held: Int) {
        for (i in 0 until count) {
            val m = all[i]
            val moved = abs(m.exact - m.before) > if (m.kind == MeasureKind.ANGLE) SAME_DEGREES else SAME_PT
            m.changes = held < 0 || moved || held == m.a || held == m.b || held == m.at
        }
        val isFew = pieces <= FEW
        var said = 0
        for (i in 0 until count) {
            val m = all[i]
            m.isSaid = isFew || m.changes
            // with many sides that all change a number is said once, wherever it is the same
            if (m.isSaid && !isFew && held < 0 && m.same != i && all[m.same].isSaid) m.isSaid = false
            if (m.isSaid) said++
        }
        if (said > MOST) for (i in 0 until count) all[i].isSaid = false
        // the hand changes a number when it changes one of the sides that share it
        for (i in 0 until count) for (j in 0 until i) if (all[i].isSaid && all[j].isSaid && all[i].twin == all[j].twin) {
            val changes = all[i].changes || all[j].changes
            all[i].changes = changes
            all[j].changes = changes
        }
    }

    companion object {
        /** A figure with so many sides or fewer says all of them. */
        const val FEW = 4

        /** So many numbers at one figure can still be read. */
        const val MOST = 12

        /** With more nodes than this it is a drawing, and nothing is measured. */
        const val MOST_NODES = 32

        /** What the lattice of the page file makes of two sides that are the same, pt. */
        const val SAME_PT = 0.03f
        const val SAME_DEGREES = 0.06f

        /** So near to half a millimetre a length is one (pt): paper has its lines so exactly, over a hand's breadth. */
        private const val ON_PT = 0.05f
        const val RIGHT_DEGREES = 0.06f

        /** An arc with a larger radius is seen as a line, pt. */
        private const val FLAT_PT = 20_000f
    }
}

/** The circle through three points. */
internal object Arc {
    /** Its radius; NaN when they lie on one line. */
    fun radius(ax: Float, ay: Float, sx: Float, sy: Float, bx: Float, by: Float): Float {
        val x = centreX(ax, ay, sx, sy, bx, by)
        return if (x.isNaN()) x else hypot(ax - x, ay - centreY(ax, ay, sx, sy, bx, by))
    }

    fun centreX(ax: Float, ay: Float, sx: Float, sy: Float, bx: Float, by: Float): Float {
        val d = twice(ax, ay, sx, sy, bx, by)
        if (d.isNaN()) return d
        val s = square(sx - ax, sy - ay)
        val b = square(bx - ax, by - ay)
        return ax + (s * (by - ay) - b * (sy - ay)) / d
    }

    fun centreY(ax: Float, ay: Float, sx: Float, sy: Float, bx: Float, by: Float): Float {
        val d = twice(ax, ay, sx, sy, bx, by)
        if (d.isNaN()) return d
        val s = square(sx - ax, sy - ay)
        val b = square(bx - ax, by - ay)
        return ay + (b * (sx - ax) - s * (bx - ax)) / d
    }

    /** How far the arc from a over s to b goes around its centre, degrees. */
    fun opening(ax: Float, ay: Float, sx: Float, sy: Float, bx: Float, by: Float): Float {
        val x = centreX(ax, ay, sx, sy, bx, by)
        if (x.isNaN()) return x
        val y = centreY(ax, ay, sx, sy, bx, by)
        val a = atan2(ay - y, ax - x)
        val turn = 2 * PI.toFloat()
        val s = (atan2(sy - y, sx - x) - a).mod(turn)
        val b = (atan2(by - y, bx - x) - a).mod(turn)
        return (if (s <= b) b else turn - b) * (180f / PI.toFloat())
    }

    private fun twice(ax: Float, ay: Float, sx: Float, sy: Float, bx: Float, by: Float): Float {
        val d = 2 * ((sx - ax) * (by - ay) - (sy - ay) * (bx - ax))
        val size = square(bx - ax, by - ay) + square(sx - ax, sy - ay)
        return if (abs(d) <= 1e-5f * size) Float.NaN else d
    }

    private fun square(x: Float, y: Float) = x * x + y * y
}

/**
 * Rounds angles to whole degrees so that they add up to a given sum, that equal ones stay equal, and that they are as near
 * to what they were as that allows. The rest is rounded as always.
 */
internal class AngleRounding(most: Int) {
    private val exact = FloatArray(most)
    private val group = IntArray(most)
    private val values = IntArray(most)
    private var n = 0

    // one entry per different angle
    private val key = IntArray(most)
    private val mean = FloatArray(most)
    private val size = IntArray(most)
    private val cost = Array(most + 1) { FloatArray(SUMS) }
    private val step = Array(most + 1) { IntArray(SUMS) }

    fun begin() {
        n = 0
    }

    /** One more angle; those with the same [group] are the same. */
    fun add(degrees: Float, group: Int) {
        exact[n] = degrees
        this.group[n] = group
        n++
    }

    fun value(i: Int): Int = values[i]

    /** Rounds them; [sum] -1: each for itself. When the angles are not near [sum], or cannot be made to be it, as well. */
    fun round(sum: Int) {
        for (i in 0 until n) values[i] = exact[i].roundToInt()
        if (sum < 0 || n > SUMS / 4) return
        var groups = 0
        var rest = sum
        var total = 0f
        for (i in 0 until n) {
            total += exact[i]
            var g = 0
            while (g < groups && key[g] != group[i]) g++
            if (g == groups) {
                key[groups] = group[i]
                mean[groups] = exact[i]
                size[groups] = 0
                groups++
            }
            size[g]++
        }
        if (abs(total - sum) > 0.5f) return
        for (g in 0 until groups) rest -= size[g] * floor(mean[g] + EXACT).toInt()
        // the cheapest way to give away the degrees that are left, group by group
        for (c in cost) c.fill(Float.MAX_VALUE)
        cost[0][ZERO] = 0f
        for (g in 0 until groups) {
            val low = floor(mean[g] + EXACT)
            for (s in 0 until SUMS) {
                val so = cost[g][s]
                if (so == Float.MAX_VALUE) continue
                for (up in -1..2) {
                    val to = s + up * size[g]
                    if (to !in 0 until SUMS) continue
                    val off = low + up - mean[g]
                    val c = so + size[g] * off * off
                    if (c < cost[g + 1][to]) {
                        cost[g + 1][to] = c
                        step[g + 1][to] = up
                    }
                }
            }
        }
        var s = ZERO + rest
        if (s !in 0 until SUMS || cost[groups][s] == Float.MAX_VALUE) return
        for (g in groups downTo 1) {
            val up = step[g][s]
            val value = floor(mean[g - 1] + EXACT).toInt() + up
            for (i in 0 until n) if (group[i] == key[g - 1]) values[i] = value
            s -= up * size[g - 1]
        }
    }

    private companion object {
        const val SUMS = 96
        const val ZERO = 24

        /** An angle so little below a whole degree is that. */
        const val EXACT = 1e-3f
    }
}

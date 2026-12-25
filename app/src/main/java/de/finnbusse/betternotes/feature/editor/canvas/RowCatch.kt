package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.feature.pdf.PdfTextRow
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Decides whether a stroke follows a line of print, which one, and until when.
 *
 * Within its first millimetres on the glass the stroke is looked at: one that runs sideways on a
 * line is caught by it, everything else is free for good. A stroke that is shorter than that is
 * looked at when the pen is lifted. A caught stroke belongs to that line until it ends or leaves on
 * purpose, and what has left is free for good as well. The way of the hand decides, never how its
 * samples were delivered: the same samples give the same answer, one by one or all at once.
 *
 * Lengths are pt of the page. What the hand can do is counted in millimetres on the glass, what
 * the print looks like in heights of the line. Nothing here allocates.
 */
internal class RowCatch {
    private enum class State { LOOKING, CAUGHT, FREE }

    private var state = State.FREE
    private var rows: List<PdfTextRow> = emptyList()
    private var brush = 0f

    /** One millimetre on the glass. */
    private var mm = 1f

    // The way of the pen.
    private var fresh = true
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastMs = 0f
    private var minX = 0f
    private var maxX = 0f
    private var minY = 0f
    private var maxY = 0f

    /** Where the pen is, but for the trembling of a hand that rests: only what goes beyond that is a way. */
    private var wayX = 0f
    private var wayY = 0f

    /** How far the pen has gone, and the sum of the heights it was at on this way. Counted anew when it turns back on a line. */
    private var way = 0f
    private var heights = 0f

    // The line it is on.
    private var row = NOWHERE
    private var toRight = true

    /** Where the pen wanted to begin: at the beginning of a word, or in the middle of one. */
    private var beginsAt = 0f

    /** Where the mark begins, and how far it may go from there. */
    private var from = 0f
    private var to = 0f

    /** The outermost print the pen has reached at the height of the line, and what comes beside it. */
    private var first = NOWHERE
    private var last = NOWHERE
    private var beforeFirst: PdfTextRow? = null
    private var behindLast: PdfTextRow? = null

    // There and back: which way the pen is going, the farthest it came, and the height it was at on the way before.
    private var onwards = true
    private var turnX = 0f
    private var heightBefore = 0f

    /** A point the pen tows on a rope: the direction of the rope is where the hand goes, without its shaking. */
    private var towedX = 0f
    private var towedY = 0f

    /** The height of the pen without its shaking; how far that went up and down, and how far the pen went sideways. */
    private var calmY = 0f
    private var upAndDown = 0f
    private var sideways = 0f

    /** For how long the pen has been going away from the line, and for how long it is far from it or has turned away (ms). */
    private var leaving = 0f
    private var gone = 0f

    /** The stroke belongs to a line of print now. */
    val isCaught: Boolean get() = state == State.CAUGHT

    /** Nothing is going to change any more: the stroke is what the hand draws. */
    val isFree: Boolean get() = state == State.FREE

    /** A stroke as wide as [widthPt] begins on a page with the printed lines [rows]. */
    fun begin(rows: List<PdfTextRow>, widthPt: Float, glassMmPerPt: Float) {
        this.rows = rows
        brush = widthPt
        mm = 1 / glassMmPerPt
        state = if (rows.isEmpty()) State.FREE else State.LOOKING
        row = NOWHERE
        fresh = true
        way = 0f
        heights = 0f
        upAndDown = 0f
        sideways = 0f
        leaving = 0f
        gone = 0f
    }

    /** The stroke is over. */
    fun end() {
        state = State.FREE
        rows = emptyList()
        row = NOWHERE
        first = NOWHERE
        last = NOWHERE
        beforeFirst = null
        behindLast = null
    }

    /** The pen is at ([x], [y]), [ms] after the stroke began; true = [isCaught] or what [guide] says has changed. */
    fun add(x: Float, y: Float, ms: Float): Boolean {
        if (state == State.FREE) return false
        if (fresh) {
            fresh = false
            startX = x
            startY = y
            minX = x
            maxX = x
            minY = y
            maxY = y
            wayX = x
            wayY = y
            towedX = x
            towedY = y
            calmY = y
        } else {
            val far = hypot(x - wayX, y - wayY)
            val step = far - RESTING_MM * mm
            if (step > 0) {
                val dx = (x - wayX) * step / far
                wayX += dx
                wayY += (y - wayY) * step / far
                way += step
                heights += step * wayY
                sideways += abs(dx)
            }
            minX = min(minX, x)
            maxX = max(maxX, x)
            minY = min(minY, y)
            maxY = max(maxY, y)
            val shake = SHAKE_MM * mm
            val calm = calmY.coerceIn(y - shake, y + shake)
            upAndDown += abs(calm - calmY)
            calmY = calm
        }
        val passed = (ms - lastMs).coerceIn(0f, LONGEST_STEP_MS)
        lastX = x
        lastMs = ms
        return if (state == State.LOOKING) look(x, y) else follow(x, y, passed)
    }

    /**
     * The pen leaves the glass. A short stroke is caught now, and a mark ends with the word when the
     * pen did so but for a letter, for nobody lifts it exactly there. True = what [guide] says has
     * changed, and the mark goes to its end.
     */
    fun lift(): Boolean {
        if (state == State.LOOKING) {
            val long = maxX - minX
            val isLine = long >= SHORTEST_MM * mm && maxY - minY <= BULGE * long && way <= CURLED * long
            val found = if (isLine) find(heights / way, lastX, sure = true) else null
            if (found == null) {
                state = State.FREE
                return false
            }
            take(found, lastX)
            endWithTheWord()
            return true
        }
        return state == State.CAUGHT && endWithTheWord()
    }

    /** Writes the way of a caught stroke for `NativeEngine.strokeSetGuide`: `ax, ay, bx, by, width, x, y`. */
    fun guide(out: FloatArray) {
        out[0] = from
        out[1] = row.middle
        out[2] = to
        out[3] = row.middle
        out[4] = row.height.coerceIn(THINNEST, THICKEST)
        out[5] = from
        out[6] = row.middle
    }

    private fun look(x: Float, y: Float): Boolean {
        val dx = abs(x - startX)
        val dy = abs(y - startY)
        val distance = hypot(dx, dy)
        val enough = LOOK_MM * mm
        if (distance < enough) {
            if (way > SCRIBBLE * enough) state = State.FREE
            return false
        }
        if (maxY - minY > BULGE * dx || way > CURLED * distance) {
            state = State.FREE
            return false
        }
        if (dx >= SIDEWAYS * dy) {
            // a hand that comes down a little beside the line is on it a moment later
            val found = find((heights / way + y) / 2, x, sure = distance >= SURE_MM * mm)
            if (found != null) {
                take(found, x)
                return true
            }
        }
        if (distance > LONGEST_LOOK_MM * mm) state = State.FREE
        return false
    }

    /**
     * The line that a pen on its way to [x], at the height [at], came down on. Null when there is
     * none, when it is no single line that is meant, or, while not [sure], when it may be either of two.
     */
    private fun find(at: Float, x: Float, sure: Boolean): PdfTextRow? {
        var best: PdfTextRow? = null
        var off = Float.MAX_VALUE
        var nearest = Float.MAX_VALUE
        var second = Float.MAX_VALUE
        for (i in rows.indices) {
            val r = rows[i]
            if (!meets(r, x)) continue
            val d = abs(at - r.middle)
            if (d < off && d <= reach(r, at)) {
                best = r
                off = d
            }
            if (d < nearest) {
                second = nearest
                nearest = d
            } else {
                second = min(second, d)
            }
        }
        val h = (best ?: return null).height
        val isBetween = second < BETWEEN * nearest && brush / 2 > second + COVERED * h
        return if (isBetween || !sure && second - nearest < UNDECIDED * h || isPartOfFormula(best, at)) null else best
    }

    /** True when the pen came down on the line or close beside it, and goes along it. */
    private fun meets(r: PdfTextRow, x: Float): Boolean {
        val before = (BESIDE_MM * mm).coerceIn(0.35f * r.height, 1.2f * r.height)
        return if (x > startX) startX > r.l - before && x > r.l && startX < r.r - lastBit(r) else startX < r.r + before && x < r.r && startX > r.l + lastBit(r)
    }

    /** So far from its middle a stroke at the height [at] still belongs to a line. */
    private fun reach(r: PdfTextRow, at: Float): Float {
        val h = r.height
        val underlines = at > r.middle && brush < h && brush <= THIN
        return if (underlines) UNDER * h else min(ROW_REACH * h, max(brush / 2, (if (isBlock(r)) 0.5f else CORE) * h))
    }

    /** A word that is not much longer than it is high: a line of its own may be beside each part of it. */
    private fun isBlock(r: PdfTextRow): Boolean = r.r - r.l <= 2 * r.height

    /** The pen runs at the height of something else that is between the ends of this line and overlaps it: the parts of a fraction are no lines. */
    private fun isPartOfFormula(r: PdfTextRow, at: Float): Boolean {
        for (i in rows.indices) {
            val o = rows[i]
            if (o === r || o.l >= r.r || o.r <= r.l || abs(o.middle - r.middle) > INTERLACED * r.height) continue
            if (abs(at - o.middle) < AS_NEAR * abs(at - r.middle)) return true
        }
        return false
    }

    /**
     * The line that is meant when the pen came down on [r], which is as high as several lines and
     * stands beside them: the number of a task, or the first letter of a chapter.
     */
    private fun beside(r: PdfTextRow): PdfTextRow {
        if (!isBlock(r)) return r
        val at = heights / way
        var best = r
        for (i in rows.indices) {
            val o = rows[i]
            if (LARGE * o.height > r.height || abs(at - o.middle) > ROW_REACH * o.height) continue
            val gap = if (toRight) o.l - r.r else r.l - o.r
            if (gap in 0f..r.height && (best === r || abs(at - o.middle) < abs(at - best.middle))) best = o
        }
        return best
    }

    private fun take(r: PdfTextRow, x: Float) {
        state = State.CAUGHT
        toRight = x > startX
        onwards = toRight
        turnX = x
        heightBefore = Float.NaN
        row = beside(r)
        beginsAt = beginning(r)
        first = r
        last = r
        beforeFirst = neighbour(right = false)
        behindLast = neighbour(right = true)
        stretch()
    }

    /** So much of a word the pen may touch where it comes down, although the next word is meant. */
    private fun lastBit(r: PdfTextRow): Float = min(0.25f * r.height, mm)

    /** The ends of the words [w] in the order in which the pen comes to them, and growing in this order: from right to left they are negative. */
    private fun edge(w: FloatArray, i: Int): Float = if (toRight) w[i] else -w[w.size - 1 - i]

    /** A place in this order, and back. */
    private fun along(x: Float): Float = if (toRight) x else -x

    /**
     * Where the mark begins: a pen that comes down close behind the beginning of a word means the
     * whole word, one between two words the next one, and one further in only the rest of it.
     */
    private fun beginning(r: PdfTextRow): Float {
        val start = along(startX)
        for (i in r.w.indices step 2) {
            val a = edge(r.w, i)
            val b = edge(r.w, i + 1)
            if (start <= b - min(lastBit(r), 0.3f * (b - a))) return if (start - a < fewLetters(r)) along(a) else startX
        }
        return startX
    }

    /** So much of a word is left out only because the pen did not come down or was not lifted exactly at its end. */
    private fun fewLetters(r: PdfTextRow): Float = min(0.5f * r.height, NEAR_WORD_MM * mm)

    /**
     * Where the mark ends once the pen is lifted: with the word when only a few letters are
     * missing, with the word before when the next one was only touched, and otherwise where the pen
     * was. True = that is another end, or another beginning, than the pen has given it.
     */
    private fun endWithTheWord(): Boolean {
        if (abs(to) == ANYWHERE) return false
        val r = if (toRight) last else first
        val pen = along(if (toRight) maxX else minX)
        val drawn = min(pen, along(to))
        var end = drawn
        for (i in r.w.indices step 2) {
            val a = edge(r.w, i)
            val b = edge(r.w, i + 1)
            if (b <= pen) continue
            if (i > 0 && pen - a < min(TOUCHED * r.height, b - pen)) end = edge(r.w, i - 1) else if (b - pen < fewLetters(r)) end = b
            break
        }
        var begin = along(from)
        if (end <= begin) {
            // it came down on the last letter of the word it was meant for
            begin = along(startX)
            if (end <= begin) end = pen
        }
        val isOther = end != drawn || along(begin) != from
        from = along(begin)
        to = along(end)
        return isOther
    }

    private fun follow(x: Float, y: Float, passed: Float): Boolean {
        if (leaves(x, y, passed) || isOnAnother(x)) {
            state = State.FREE
            return true
        }
        return stretch()
    }

    /**
     * Lets the mark go as far as the pen has been on the line; true = its ends have changed. It
     * stops where the print stops, although the hand never does so exactly. It goes on over what
     * stands beside it, the next cell of a table or a fraction in the line, once the pen is well
     * inside that, and over empty paper once the pen is so far behind the print that something else
     * must be meant, the answer written there for instance. A pen that clearly goes back behind the
     * beginning takes the beginning along.
     */
    private fun stretch(): Boolean {
        while (true) {
            val next = behindLast ?: break
            if (maxX < next.l + wellInside(next)) break
            last = next
            behindLast = neighbour(right = true)
        }
        while (true) {
            val next = beforeFirst ?: break
            if (minX > next.r - wellInside(next)) break
            first = next
            beforeFirst = neighbour(right = false)
        }
        val left = if (minX < first.l - ON_PAPER_MM * mm) -ANYWHERE else first.l
        val right = if (maxX > last.r + ON_PAPER_MM * mm) ANYWHERE else last.r
        val back = 0.8f * row.height
        val begin = when {
            toRight -> if (minX > beginsAt - back) beginsAt else max(minX, left)
            else -> if (maxX < beginsAt + back) beginsAt else min(maxX, right)
        }
        val end = if (toRight) right else left
        if (begin == from && end == to) return false
        from = begin
        to = end
        return true
    }

    private fun wellInside(next: PdfTextRow): Float = min(2 * row.height, (next.r - next.l) / 2)

    /** The nearest print beside what the pen has reached that a mark at the height of the line would go over. */
    private fun neighbour(right: Boolean): PdfTextRow? {
        val band = SAME_HEIGHT * row.height
        var best: PdfTextRow? = null
        for (i in rows.indices) {
            val r = rows[i]
            if (r.t > row.middle + band || r.b < row.middle - band) continue
            if (right) {
                if (r.l >= last.r && (best == null || r.l < best.l)) best = r
            } else {
                if (r.r <= first.l && (best == null || r.r > best.r)) best = r
            }
        }
        return best
    }

    /** Whether the pen has turned back and is now going along another line than before. */
    private fun isOnAnother(x: Float): Boolean {
        val h = row.height
        if (if (onwards) x > turnX else x < turnX) {
            turnX = x
        } else if (abs(x - turnX) > TURNED * h) {
            heightBefore = heights / way
            heights = 0f
            way = 0f
            onwards = !onwards
            turnX = x
        }
        return way > h && abs(heights / way - heightBefore) > ANOTHER * h
    }

    /**
     * Whether the hand has left the line. A hand that rests on its elbow drifts from a long line
     * without noticing: that keeps the mark where it is. One that turns away, goes away steeply, is
     * far away or draws waves wants something else.
     */
    private fun leaves(x: Float, y: Float, passed: Float): Boolean {
        val h = row.height
        val rope = ROPE * h
        var dx = x - towedX
        var dy = y - towedY
        val length = hypot(dx, dy)
        if (length > rope) {
            dx *= rope / length
            dy *= rope / length
            towedX = x - dx
            towedY = y - dy
        }
        val off = y - row.middle
        val away = length >= 0.98f * rope && dy * off > 0
        val turned = away && abs(dy) >= abs(dx)
        if (abs(off) <= max(OUTSIDE * h, OUTSIDE_MM * mm)) leaving = 0f else if (away && STEEP * abs(dy) >= abs(dx)) leaving += passed
        if (turned || abs(off) > max(FAR * h, FAR_MM * mm)) gone += passed else gone = 0f
        return leaving >= LEAVING_MS || gone >= GONE_MS || sideways > SURE_MM * mm && upAndDown > WAVY * sideways
    }

    private companion object {
        val NOWHERE = PdfTextRow(0f, 0f, 0f, 0f, FloatArray(0))

        /** Beyond every page, and still a place the engine can calculate with. */
        const val ANYWHERE = 100_000f

        /** The height of a mark (pt), for print from footnotes to headings. */
        const val THINNEST = 6f
        const val THICKEST = 72f

        // ---- looking (mm on the glass)

        /** The way after which a stroke has a direction. */
        const val LOOK_MM = 2.5f

        /** From here on the nearer of two lines is the right one. */
        const val SURE_MM = 5f

        /** A stroke that was not caught until here is not caught any more. */
        const val LONGEST_LOOK_MM = 6.5f

        /** Sideways is so many times as far as up or down: up to 22 degrees. */
        const val SIDEWAYS = 2.5f

        /** A hand that rests trembles so far. */
        const val RESTING_MM = 0.5f

        /** What is shorter was no stroke along anything, but a point. */
        const val SHORTEST_MM = 1.5f

        /** Up and down it has been so far of the way sideways: a tick, a hook. */
        const val BULGE = 0.6f

        /** The way is so many times the distance: the hand curls, waves or scribbles. */
        const val CURLED = 1.4f
        const val SCRIBBLE = 3f

        /** So far from the middle of a line, in its heights, a stroke still belongs to it, if it would cover the middle of the letters at all. */
        const val ROW_REACH = 0.7f
        const val CORE = 0.3f

        /** The next line is so little further away (heights) that it may be meant as well. */
        const val UNDECIDED = 0.25f

        /** A brush that covers the middles of two lines (and so much more, heights) and is not so many times as far from one as from the other means both. */
        const val BETWEEN = 3f
        const val COVERED = 0.2f

        /** A brush up to this width (pt) also underlines: so far below the middle (heights) it is not on the letters any more. */
        const val THIN = 10f
        const val UNDER = 0.27f

        /** Lines are never closer to each other than this (heights); what is, belongs to one formula. */
        const val INTERLACED = 0.85f

        /** Something else is meant although it is up to so many times further away. */
        const val AS_NEAR = 1.5f

        /** So many times as high as the lines beside it. */
        const val LARGE = 1.5f

        /** So far beside the first letter the pen may come down. */
        const val BESIDE_MM = 3f
        const val NEAR_WORD_MM = 3f

        // ---- following

        /** Less of a word than this (heights) was only touched. */
        const val TOUCHED = 0.3f

        /** So far behind the print the pen no longer is there by accident. */
        const val ON_PAPER_MM = 15f

        /** So far above and below its middle (heights) nothing but the line itself and what stands beside it is met. */
        const val SAME_HEIGHT = 0.4f

        /** The pen has turned when it has come back so far (heights), and is on another line when it runs so much higher or lower. */
        const val TURNED = 1.5f
        const val ANOTHER = 0.75f

        // ---- leaving (heights of the line, but at least so many mm)

        const val ROPE = 1.3f
        const val OUTSIDE = 0.9f
        const val OUTSIDE_MM = 2f
        const val FAR = 1.6f
        const val FAR_MM = 3.5f

        /** Steep is one down to so many along. */
        const val STEEP = 3f

        /** Long enough that the flick of a pen that is lifted is no leaving. */
        const val LEAVING_MS = 50f
        const val GONE_MS = 25f

        /** No hand shakes further than this (mm). */
        const val SHAKE_MM = 0.5f

        /** Up and down is so many times as far as sideways: more than a way that was caught climbs. */
        const val WAVY = 0.45f

        /** A pen that rested has not been on its way all the time. */
        const val LONGEST_STEP_MS = 34f
    }
}

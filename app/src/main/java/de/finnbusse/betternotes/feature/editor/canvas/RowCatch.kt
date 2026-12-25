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
 * line is caught by it, everything else is free for good. A caught stroke belongs to that line
 * until it ends or leaves on purpose, and what has left is free for good as well. The way of the
 * hand decides, never how its samples were delivered: the same samples give the same answer, one
 * by one or all at once.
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
    private var lastY = 0f
    private var lastMs = 0f
    private var minX = 0f
    private var maxX = 0f
    private var way = 0f

    /** Sum of the heights the pen was at, each weighted with the way it went there. */
    private var heights = 0f

    // The line it is on.
    private var row = NOWHERE
    private var toRight = true

    /** Where the pen wanted to begin: at the beginning of a word, or in the middle of one. */
    private var beginsAt = 0f

    /** Where the mark begins, and how far it may go from there. */
    private var from = 0f
    private var to = 0f

    /** The ends of the print the pen has reached, and what comes behind them at the same height. */
    private var endLeft = 0f
    private var endRight = 0f
    private var beforeLeft: PdfTextRow? = null
    private var behindRight: PdfTextRow? = null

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
        beforeLeft = null
        behindRight = null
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
            towedX = x
            towedY = y
            calmY = y
        } else {
            val step = hypot(x - lastX, y - lastY)
            way += step
            heights += step * (y + lastY) / 2
            minX = min(minX, x)
            maxX = max(maxX, x)
            sideways += abs(x - lastX)
            val shake = SHAKE_MM * mm
            val calm = calmY.coerceIn(y - shake, y + shake)
            upAndDown += abs(calm - calmY)
            calmY = calm
        }
        val passed = (ms - lastMs).coerceIn(0f, LONGEST_STEP_MS)
        lastX = x
        lastY = y
        lastMs = ms
        return if (state == State.LOOKING) look(x, y) else follow(x, y, passed)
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
        if (dy >= dx || way > CURLED * distance) {
            state = State.FREE
            return false
        }
        if (dx >= SIDEWAYS * dy) {
            val found = find(x, y, sure = distance >= SURE_MM * mm)
            if (found != null) {
                take(found, x)
                return true
            }
        }
        if (distance > LONGEST_LOOK_MM * mm) state = State.FREE
        return false
    }

    /** The line the pen has been on since the start, null when there is none or, while not [sure], when it may be either of two. */
    private fun find(x: Float, y: Float, sure: Boolean): PdfTextRow? {
        // a hand that comes down a little beside the line is on it a moment later
        val at = (heights / way + y) / 2
        val right = x > startX
        var best: PdfTextRow? = null
        var nearest = Float.MAX_VALUE
        var second = Float.MAX_VALUE
        for (i in rows.indices) {
            val r = rows[i]
            val off = abs(at - r.middle)
            val h = r.height
            if (off > min(ROW_REACH * h, max(brush / 2, CORE * h))) continue
            val before = (BESIDE_MM * mm).coerceIn(0.35f * h, 1.2f * h)
            val meets = if (right) startX > r.l - before && x > r.l && startX < r.r - lastBit(r) else startX < r.r + before && x < r.r && startX > r.l + lastBit(r)
            if (!meets) continue
            if (off < nearest) {
                second = nearest
                nearest = off
                best = r
            } else {
                second = min(second, off)
            }
        }
        if (best != null && !sure && second - nearest < UNDECIDED * best.height) return null
        return best
    }

    private fun take(r: PdfTextRow, x: Float) {
        state = State.CAUGHT
        row = r
        toRight = x > startX
        beginsAt = beginning(r)
        endLeft = r.l
        endRight = r.r
        beforeLeft = neighbour(right = false)
        behindRight = neighbour(right = true)
        stretch()
    }

    /** So much of a word the pen may touch where it comes down, although the next word is meant. */
    private fun lastBit(r: PdfTextRow): Float = min(0.25f * r.height, mm)

    /**
     * Where the mark begins: a pen that comes down close behind the beginning of a word means the
     * whole word, one between two words the next one, and one further in only the rest of it.
     */
    private fun beginning(r: PdfTextRow): Float {
        val close = min(0.5f * r.height, NEAR_WORD_MM * mm)
        val w = r.w
        if (toRight) {
            for (i in 0 until w.size - 1 step 2) {
                if (startX > w[i + 1] - min(lastBit(r), 0.3f * (w[i + 1] - w[i]))) continue
                return if (startX - w[i] < close) w[i] else startX
            }
            return startX
        }
        for (i in w.size - 2 downTo 0 step 2) {
            if (startX < w[i] + min(lastBit(r), 0.3f * (w[i + 1] - w[i]))) continue
            return if (w[i + 1] - startX < close) w[i + 1] else startX
        }
        return startX
    }

    private fun follow(x: Float, y: Float, passed: Float): Boolean {
        if (leaves(x, y, passed)) {
            state = State.FREE
            return true
        }
        return stretch()
    }

    /**
     * Lets the mark go as far as the pen has been on the line; true = its ends have changed. It
     * stops where the print stops, although the hand never does so exactly. It goes on into the
     * next cell of a table once the pen is well inside it, and over empty paper once the pen is so
     * far behind the print that something else must be meant, the answer written there for instance.
     * A pen that clearly goes back behind the beginning takes the beginning along.
     */
    private fun stretch(): Boolean {
        val h = row.height
        while (true) {
            val next = behindRight ?: break
            if (maxX < next.l + min(2 * h, (next.r - next.l) / 2)) break
            endRight = next.r
            behindRight = neighbour(right = true)
        }
        while (true) {
            val next = beforeLeft ?: break
            if (minX > next.r - min(2 * h, (next.r - next.l) / 2)) break
            endLeft = next.l
            beforeLeft = neighbour(right = false)
        }
        val left = if (minX < endLeft - ON_PAPER_MM * mm) -ANYWHERE else endLeft - BEHIND_MM * mm
        val right = if (maxX > endRight + ON_PAPER_MM * mm) ANYWHERE else endRight + BEHIND_MM * mm
        val back = 0.8f * h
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

    /** The nearest print beside what the pen has reached, at the same height and of about the same size. */
    private fun neighbour(right: Boolean): PdfTextRow? {
        val h = row.height
        var best: PdfTextRow? = null
        for (i in rows.indices) {
            val r = rows[i]
            if (abs(r.middle - row.middle) > SAME_HEIGHT * h || r.height > 2 * h || h > 2 * r.height) continue
            if (right) {
                if (r.l >= endRight && (best == null || r.l < best.l)) best = r
            } else {
                if (r.r <= endLeft && (best == null || r.r > best.r)) best = r
            }
        }
        return best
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

        /** The way is so many times the distance: the hand curls, waves or scribbles. */
        const val CURLED = 1.4f
        const val SCRIBBLE = 3f

        /** So far from the middle of a line, in its heights, a stroke still belongs to it, if it would cover the middle of the letters at all. */
        const val ROW_REACH = 0.7f
        const val CORE = 0.3f

        /** The next line is so little further away (heights) that it may be meant as well. */
        const val UNDECIDED = 0.25f

        /** So far beside the first letter the pen may come down. */
        const val BESIDE_MM = 3f
        const val NEAR_WORD_MM = 3f

        // ---- following

        /** The mark ends at most so far behind the print. */
        const val BEHIND_MM = 1f

        /** So far behind the print the pen no longer is there by accident. */
        const val ON_PAPER_MM = 15f

        /** Print beside each other is at the same height (heights). */
        const val SAME_HEIGHT = 0.35f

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

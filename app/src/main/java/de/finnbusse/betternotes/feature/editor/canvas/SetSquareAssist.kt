package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Drawing along the set square: a stroke that begins at one of its three edges runs exactly beside
 * that edge, the millimetres it covers are inked and the pill says its length.
 *
 * It belongs in the [StrokeAssists] of its canvas, in front of those that wait for the pen to
 * rest. All of it on the main thread; between two samples nothing is allocated unless the length
 * in the pill changes. [square] is the one that lies there now, or null; [lines] is told of every
 * straight line, so that the set square knows how it lies to the last one.
 */
internal class SetSquareAssist(private val square: () -> SetSquare?, private val lines: LastLines) : StrokeAssist {
    /** The set square along which the stroke runs. */
    private var along: SetSquare? = null
    private var edge = NativeEngine.SET_SQUARE_NO_EDGE

    /** The edge for the engine: `ax, ay, bx, by, 0`. */
    private val guide = FloatArray(5)

    // Along the edge, from its middle: direction (page pt) and the part that is drawn (pt).
    private var middleX = 0f
    private var middleY = 0f
    private var dirX = 0f
    private var dirY = 0f
    private var half = 0f
    private var from = 0f
    private var to = 0f

    override fun begin(s: LiveStroke) {
        along = null
        if (s.tool != Tool.PEN && s.tool != Tool.HIGHLIGHTER && s.tool != Tool.SHAPE) return
        val q = square() ?: return
        if (q.ps !== s.ps || q.isLeaving || s.count == 0) return
        edge = NativeEngine.setSquareCatch(q.pose, s.pts[0], s.pts[1], s.glassMmPerPt, s.widthPt, guide)
        if (edge == NativeEngine.SET_SQUARE_NO_EDGE) return
        NativeEngine.strokeSetGuide(s.handle, guide)
        s.guided = true
        along = q
        middleX = (guide[0] + guide[2]) / 2
        middleY = (guide[1] + guide[3]) / 2
        val length = hypot(guide[2] - guide[0], guide[3] - guide[1])
        half = length / 2
        val turn = Math.toRadians((q.pose[2] + SetSquareShape.edgeTurn(edge)).toDouble())
        // from the left to the right as the print counts, whichever corner the engine names first
        dirX = (guide[2] - guide[0]) / length
        dirY = (guide[3] - guide[1]) / length
        if (dirX * Math.cos(turn) + dirY * Math.sin(turn) < 0) {
            dirX = -dirX
            dirY = -dirY
        }
        from = Float.MAX_VALUE
        to = -Float.MAX_VALUE
        cover(s)
        q.caught(edge, silent = s.replayed)
    }

    /** What the samples add to the line: exactly that much ink there is. */
    private fun cover(s: LiveStroke) {
        for (i in 0 until s.count) {
            val at = (s.pts[5 * i] - middleX) * dirX + (s.pts[5 * i + 1] - middleY) * dirY
            val on = min(half, max(-half, at))
            from = min(from, on)
            to = max(to, on)
        }
    }

    override fun move(s: LiveStroke) {
        val q = along ?: return
        cover(s)
        if (!s.replayed) q.drawn(edge, from / SetSquareShape.PT_PER_MM, to / SetSquareShape.PT_PER_MM)
    }

    override fun ended(s: LiveStroke, elementId: Long) {
        val q = along
        along = null
        if (q == null) {
            // a line of the shapes tool, or a stroke that was made straight
            val ends = s.ps.engine?.let { LastLines.endsOf(it.handle, elementId) }
            if (ends != null) lines.add(s.ps, elementId, LastLines.directionOf(ends), isShape = true)
            return
        }
        q.drawnTo(kept = true)
        if (s.tool != Tool.HIGHLIGHTER && to - from >= STRAIGHT_PT) {
            lines.add(s.ps, elementId, q.pose[2] + SetSquareShape.edgeTurn(edge), isShape = false)
        }
    }

    override fun cancelled(s: LiveStroke) {
        along?.drawnTo(kept = false)
        along = null
    }

    private companion object {
        /** From this length on the engine takes a stroke for a line (1 cm). */
        const val STRAIGHT_PT = 28.3465f
    }
}

/**
 * The straight lines that were drawn on this canvas since the notebook was opened, the last few of
 * them. The engine catches the direction of the last line on a page but does not say whether an
 * edge lies along it or across it; that is what this is for. Main thread.
 */
internal class LastLines {
    private val pages = arrayOfNulls<PageSlot>(KEPT)
    private val ids = LongArray(KEPT)
    private val turns = FloatArray(KEPT)
    private val shapes = BooleanArray(KEPT)
    private var next = 0

    /** The element [id] of [ps] is a line that runs at [turn] degrees; [isShape]: its ends can be moved later. */
    fun add(ps: PageSlot, id: Long, turn: Float, isShape: Boolean) {
        pages[next] = ps
        ids[next] = id
        turns[next] = turn
        shapes[next] = isShape
        next = (next + 1) % KEPT
    }

    /** The direction of the last of them that is still on [ps], in degrees; NaN when there is none. */
    fun directionOn(ps: PageSlot): Float {
        val page = ps.engine?.handle ?: return Float.NaN
        for (i in 1..KEPT) {
            val k = (next - i + KEPT) % KEPT
            // undone lines may come back: they stay in the list
            if (pages[k] !== ps || NativeEngine.elementTime(page, ids[k]) == 0L) continue
            if (!shapes[k]) return turns[k]
            return directionOf(endsOf(page, ids[k]) ?: continue)
        }
        return Float.NaN
    }

    companion object {
        private const val KEPT = 8

        /** Where the element [id] of [page] begins and ends, `x, y` each, if it is one straight line; else null. */
        fun endsOf(page: Long, id: Long): FloatArray? {
            val state = NativeEngine.figureState(page, id) ?: return null
            return if (state[1] == 0f && state[3] == 2f) floatArrayOf(state[4], state[5], state[7], state[8]) else null
        }

        /** The direction from the first to the second point, in degrees clockwise. */
        fun directionOf(ends: FloatArray): Float =
            Math.toDegrees(atan2((ends[3] - ends[1]).toDouble(), (ends[2] - ends[0]).toDouble())).toFloat()
    }
}

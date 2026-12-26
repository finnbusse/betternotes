package de.finnbusse.betternotes.feature.editor.canvas

import android.view.MotionEvent
import kotlin.math.hypot

/**
 * What a pointer did before it was known that it draws: copies of its events, from the one it came down with.
 * While it rests only the first and the last one are kept: a finger can lie on a knob for minutes, and
 * what it trembles by meanwhile is no line. Every point it has been at is there, or one nearer to it than [REST_PX].
 */
internal class KeptEvents {
    private val events = ArrayList<MotionEvent>()
    private var pointer = 0

    /** Where the rest began, and whether the last event belongs to it. */
    private var restX = 0f
    private var restY = 0f
    private var isResting = false

    val size: Int get() = events.size

    /** Keeps a copy of [e]. */
    fun add(e: MotionEvent) {
        if (events.isEmpty()) pointer = e.getPointerId(e.actionIndex)
        val at = e.findPointerIndex(pointer)
        if (at < 0) return
        val rests = events.isNotEmpty() && isAtRest(e, at)
        // the one before is between the first and this one
        if (rests && isResting) events.removeAt(events.lastIndex).recycle()
        events += MotionEvent.obtain(e)
        isResting = rests
        if (rests) return
        restX = e.getX(at)
        restY = e.getY(at)
    }

    private fun isAtRest(e: MotionEvent, at: Int): Boolean {
        for (h in 0 until e.historySize) if (!isAtRest(e.getHistoricalX(at, h), e.getHistoricalY(at, h))) return false
        return isAtRest(e.getX(at), e.getY(at))
    }

    private fun isAtRest(x: Float, y: Float) = hypot(x - restX, y - restY) <= REST_PX

    /** Calls [act] for each of them, in their order, with the place of the pointer in it. */
    inline fun forEach(act: (e: MotionEvent, at: Int) -> Unit) {
        for (i in events.indices) events[i].let { act(it, it.findPointerIndex(pointer)) }
    }

    fun clear() {
        for (i in events.indices) events[i].recycle()
        events.clear()
        isResting = false
    }

    private companion object {
        const val REST_PX = 0.5f
    }
}

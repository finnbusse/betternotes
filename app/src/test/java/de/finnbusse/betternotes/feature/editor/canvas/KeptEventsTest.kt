package de.finnbusse.betternotes.feature.editor.canvas

import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The events of a finger that may be writing: a long rest takes no room, and no place it has been at is missing. */
@RunWith(AndroidJUnit4::class)
class KeptEventsTest {
    private val kept = KeptEvents()
    private val been = ArrayList<Pt>()

    /** An event of the pointer 3; the other one, 1, is the side of a hand. */
    private fun event(action: Int, ms: Long, vararg pts: Pt): MotionEvent {
        fun coords(p: Pt) = arrayOf(MotionEvent.PointerCoords().apply { x = 900f; y = 900f + ms % 7 }, MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = p.pressure })
        val properties = Array(2) { i -> MotionEvent.PointerProperties().apply { id = if (i == 0) 1 else 3; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val e = MotionEvent.obtain(0, ms, action, 2, properties, coords(pts[0]), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        for (i in 1 until pts.size) e.addBatch(ms + i, coords(pts[i]), 0)
        return e
    }

    private fun go(ms: Long, vararg pts: Pt) {
        been += pts
        val e = event(if (kept.size == 0) MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else MotionEvent.ACTION_MOVE, ms, *pts)
        kept.add(e)
        // the system uses it again
        e.recycle()
    }

    private fun points(): List<Pt> = buildList {
        kept.forEach { e, at ->
            for (h in 0 until e.historySize) add(Pt(e.getHistoricalX(at, h), e.getHistoricalY(at, h), e.getHistoricalPressure(at, h)))
            add(Pt(e.getX(at), e.getY(at), e.getPressure(at)))
        }
    }

    @Test
    fun aFingerThatRestsForMinutesLeavesTwoEvents() {
        go(0, Pt(100f, 100f, .5f))
        for (i in 1..20_000) go(i * 8L, Pt(100f + .3f * sin(i * .7f), 100f + .3f * cos(i * .9f), .5f + i / 100_000f))
        assertEquals(2, kept.size)
        assertEquals("the first, and the last with its pressure", listOf(been.first(), been.last()), points())
        // from there it writes
        for (i in 1..20) go(160_000L + i * 8, Pt(100f + i, 100f, .7f), Pt(100.5f + i, 100f, .7f))
        assertEquals(22, kept.size)
        assertEquals(been.first(), points().first())
        assertEquals(been.takeLast(41), points().takeLast(41))
        kept.clear()
        assertEquals(0, kept.size)
    }

    @Test
    fun ofASlowLineEveryPlaceIsThere() {
        for (i in 0..2_000) go(i * 4L, Pt(100f + 5f * sin(i / 150f), 100f - i * .004f, .5f), Pt(100f + 5f * sin((i + .5f) / 150f), 100f - (i + .5f) * .004f, .5f))
        val points = points()
        assertTrue(been.all { b -> points.any { hypot(it.x - b.x, it.y - b.y) <= .5f } })
        assertEquals("in their order", points, been.filter { it in points.toSet() })
        assertEquals(been.last(), points.last())
    }
}

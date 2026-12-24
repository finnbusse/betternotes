package de.finnbusse.betternotes.testing

import android.app.Activity
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View

/** Fingers and the pen on the window of [activity], at places in px of a [View] in it: what they do goes the way of every touch. */
class WindowHand(private val activity: () -> Activity) {
    private var downTime = 0L

    /** Pointers of the kind [tool] at [at]; for [MotionEvent.ACTION_POINTER_DOWN] and `…_UP` it is the last one that comes or goes. */
    fun send(view: View, action: Int, tool: Int, vararg at: Pair<Float, Float>) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val loc = IntArray(2).also(view::getLocationInWindow)
        val props = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = tool } }
        val coords = Array(at.size) { i ->
            MotionEvent.PointerCoords().apply { x = at[i].first + loc[0]; y = at[i].second + loc[1]; pressure = 0.6f; size = 0.05f; touchMajor = 20f; touchMinor = 20f }
        }
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN
        val pointer = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) (at.size - 1) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT else 0
        val e = MotionEvent.obtain(downTime, now, action or pointer, at.size, props, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
        activity().window.decorView.dispatchTouchEvent(e)
        e.recycle()
        SystemClock.setCurrentTimeMillis(now + STEP_MS)
    }

    /** From ([x0], [y0]) to ([x1], [y1]) in [steps] moves; without [lift] it stays there. */
    fun pen(view: View, x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 30, lift: Boolean = true) =
        go(view, MotionEvent.TOOL_TYPE_STYLUS, x0, y0, x1, y1, steps, rests = 0, lift).also {
            // a hand counts as one again only some time after the pen
            if (lift) SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 3_000)
        }

    /** The same with a finger, which rests before it lets go. */
    fun finger(view: View, x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 20, lift: Boolean = true) =
        go(view, MotionEvent.TOOL_TYPE_FINGER, x0, y0, x1, y1, steps, rests = 20, lift)

    private fun go(view: View, tool: Int, x0: Float, y0: Float, x1: Float, y1: Float, steps: Int, rests: Int, lift: Boolean) {
        send(view, MotionEvent.ACTION_DOWN, tool, x0 to y0)
        for (i in 1..steps) send(view, MotionEvent.ACTION_MOVE, tool, x0 + (x1 - x0) * i / steps to y0 + (y1 - y0) * i / steps)
        repeat(rests) { send(view, MotionEvent.ACTION_MOVE, tool, x1 to y1) }
        if (lift) send(view, MotionEvent.ACTION_UP, tool, x1 to y1)
    }

    private companion object {
        const val STEP_MS = 8L
    }
}

package de.finnbusse.betternotes.testing

import android.app.Activity
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View

/**
 * Fingers and the pen on the window of [activity], at places in px of a [View] in it: what they do goes
 * the way of every touch. [touch] can also begin in a window in front of it, a sheet or a dialog.
 */
class WindowHand(private val activity: () -> Activity) {
    private var downTime = 0L

    /** What is on the glass in this moment, for [touch], [slide] and [lift]. */
    private class Contact(val id: Int, val tool: Int, var x: Float, var y: Float, val major: Float)
    private val contacts = ArrayList<Contact>()

    /** The window that gets everything from the first finger on it to the last. */
    private lateinit var glass: View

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

    // ---------------------------------------------------------------- pen and hand at once

    /**
     * Something touches the glass beside what is there already, in one stream of events, as from a
     * tablet that reports pen and hand together. [major] is how wide it is (px).
     */
    fun touch(view: View, id: Int, tool: Int, x: Float, y: Float, major: Float = 20f) {
        val at = IntArray(2).also(view::getLocationInWindow)
        if (contacts.isEmpty()) glass = view.rootView
        contacts += Contact(id, tool, x + at[0], y + at[1], major)
        sendContacts(if (contacts.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, id)
    }

    /** The contacts [to] are at other places now; the others stay where they are. */
    fun slide(view: View, vararg to: Pair<Int, Pair<Float, Float>>) {
        val at = IntArray(2).also(view::getLocationInWindow)
        for ((id, place) in to) contacts.first { it.id == id }.run {
            x = place.first + at[0]
            y = place.second + at[1]
        }
        sendContacts(MotionEvent.ACTION_MOVE, to.first().first)
    }

    /** One of them goes; [cancelled]: the system has found out that it was none. */
    fun lift(id: Int, cancelled: Boolean = false) {
        sendContacts(if (contacts.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, id, if (cancelled) MotionEvent.FLAG_CANCELED else 0)
        contacts.removeAll { it.id == id }
    }

    /** The system takes all of them away, as it does with a hand on the glass when the pen comes and has a stream of its own. */
    fun cancel() {
        sendContacts(MotionEvent.ACTION_CANCEL, contacts[0].id)
        contacts.clear()
    }

    private fun sendContacts(action: Int, id: Int, flags: Int = 0) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val props = Array(contacts.size) { i -> MotionEvent.PointerProperties().apply { this.id = contacts[i].id; toolType = contacts[i].tool } }
        val coords = Array(contacts.size) { i ->
            MotionEvent.PointerCoords().apply { x = contacts[i].x; y = contacts[i].y; pressure = 0.6f; size = 0.05f; touchMajor = contacts[i].major; touchMinor = contacts[i].major }
        }
        val pointer = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) contacts.indexOfFirst { it.id == id } shl MotionEvent.ACTION_POINTER_INDEX_SHIFT else 0
        // one stream comes from one device, whatever is on the glass: a source that changes would end the gesture on its way to the page
        val source = InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN
        val e = MotionEvent.obtain(downTime, now, action or pointer, contacts.size, props, coords, 0, 0, 1f, 1f, 0, 0, source, flags)
        glass.dispatchTouchEvent(e)
        e.recycle()
        SystemClock.setCurrentTimeMillis(now + STEP_MS)
    }

    private companion object {
        const val STEP_MS = 8L
    }
}

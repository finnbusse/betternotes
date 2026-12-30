package de.finnbusse.betternotes.feature.editor.canvas

import android.os.SystemClock

/**
 * Notices that a hand with something in it has come to rest. A hand that does not move sends nothing, so what depends on how
 * fast it is would never hear of that: [onRest] is called once, [AFTER_MS] after the last [moved]. One timer is under
 * way at most; it finds out itself that the hand has moved on since it was set. Main thread.
 */
internal class HandRest(private val c: CanvasEditorController, private val onRest: () -> Unit) {
    private val check = Runnable { look() }
    private var due = 0L
    private var isWatched = false

    /** The hand has just moved. */
    fun moved() {
        due = SystemClock.uptimeMillis() + AFTER_MS
        if (!isWatched) watch(AFTER_MS)
    }

    /** There is nothing in it any more. */
    fun stop() {
        c.host?.removeCallbacks(check)
        isWatched = false
    }

    private fun watch(ms: Long) {
        isWatched = c.host?.postDelayed(check, ms) ?: false
    }

    private fun look() {
        isWatched = false
        val left = due - SystemClock.uptimeMillis()
        if (left > 0) watch(left) else onRest()
    }

    private companion object {
        const val AFTER_MS = 120L
    }
}

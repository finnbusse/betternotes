package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.hypot

/**
 * Detects "pen held still at the end of a stroke" for hold-to-shape. Feed every sample (screen
 * px, ms); [check] returns true exactly once per stroke when the pen stayed within [radius]
 * for [holdMs] after drawing at least [minTravel], and [checkLonger] once when it has not left
 * that place until it has rested for [longMs].
 */
class HoldDetector(
    var radius: Float = 8f,
    var holdMs: Long = 450L,
    var minTravel: Float = 24f,
    var longMs: Long = 1050L,
) {
    private var anchorX = 0f
    private var anchorY = 0f
    private var anchorTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var travel = 0f
    private var started = false
    private var fired = false

    /** It has fired for the longer rest as well, or the pen has gone on after the first one. */
    private var over = false

    fun reset(x: Float, y: Float, timeMs: Long) {
        anchorX = x; anchorY = y; anchorTime = timeMs
        lastX = x; lastY = y
        travel = 0f
        started = true
        fired = false
        over = false
    }

    fun add(x: Float, y: Float, timeMs: Long) {
        if (!started) { reset(x, y, timeMs); return }
        travel += hypot(x - lastX, y - lastY)
        lastX = x; lastY = y
        if (hypot(x - anchorX, y - anchorY) > radius) {
            if (fired) over = true
            anchorX = x; anchorY = y; anchorTime = timeMs
        }
    }

    /** True once when the hold condition is met at [nowMs]. */
    fun check(nowMs: Long): Boolean {
        if (!started || fired) return false
        if (travel < minTravel) return false
        if (nowMs - anchorTime < holdMs) return false
        fired = true
        return true
    }

    /** True once after [check], when the pen still rests at [nowMs] and has for [longMs]. */
    fun checkLonger(nowMs: Long): Boolean {
        if (!started || !fired || over) return false
        if (nowMs - anchorTime < longMs) return false
        over = true
        return true
    }

    /** The first rest was recognised. */
    val hasFired: Boolean get() = fired

    /** Whatever the pen does now, nothing more is recognised in this stroke. */
    val isOver: Boolean get() = over

    fun stop() { started = false }
}

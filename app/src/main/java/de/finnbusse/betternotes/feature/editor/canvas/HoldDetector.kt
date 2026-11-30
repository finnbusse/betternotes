package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.hypot

/**
 * Detects "pen held still at the end of a stroke" for hold-to-shape. Feed every sample (screen
 * px, ms); [check] returns true exactly once per stroke when the pen stayed within [radius]
 * for [holdMs] after drawing at least [minTravel].
 */
class HoldDetector(
    var radius: Float = 8f,
    var holdMs: Long = 450L,
    var minTravel: Float = 24f,
) {
    private var anchorX = 0f
    private var anchorY = 0f
    private var anchorTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var travel = 0f
    private var started = false
    private var fired = false

    fun reset(x: Float, y: Float, timeMs: Long) {
        anchorX = x; anchorY = y; anchorTime = timeMs
        lastX = x; lastY = y
        travel = 0f
        started = true
        fired = false
    }

    fun add(x: Float, y: Float, timeMs: Long) {
        if (!started) { reset(x, y, timeMs); return }
        travel += hypot(x - lastX, y - lastY)
        lastX = x; lastY = y
        if (hypot(x - anchorX, y - anchorY) > radius) {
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

    val hasFired: Boolean get() = fired

    fun stop() { started = false }
}

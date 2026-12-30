package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.hypot

/**
 * Detects "pen held still" for hold-to-shape. Feed every sample (screen px, ms). [check] returns true once when the pen has
 * stayed within [radius] for [holdMs] after drawing at least [minTravel], and [checkLonger] once when it has not left that
 * place until it has rested for [longMs]. When the pen goes on, the next rest counts in the same way, unless the stroke has
 * become something that goes along with the pen ([keep]); that ends with [drawsOn].
 *
 * A pen that rests where it came down has drawn nothing: [checkPress] and [checkLongPress] say so after the same times.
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

    /** Nothing more is recognised before the pen goes on, or at all when it is [kept]. */
    private var over = false
    private var kept = false

    /** It has gone from the place where it came down. */
    private var left = false

    /** How often its press there has been looked at. */
    private var presses = 0

    fun reset(x: Float, y: Float, timeMs: Long) {
        anchorX = x; anchorY = y; anchorTime = timeMs
        lastX = x; lastY = y
        travel = 0f
        started = true
        fired = false
        over = false
        kept = false
        left = false
        presses = 0
    }

    fun add(x: Float, y: Float, timeMs: Long) {
        if (!started) { reset(x, y, timeMs); return }
        travel += hypot(x - lastX, y - lastY)
        lastX = x; lastY = y
        if (hypot(x - anchorX, y - anchorY) > radius) {
            fired = kept
            over = kept
            left = true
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

    /** The stroke goes along with the pen from here on, and does not become anything else. */
    fun keep() {
        kept = true
    }

    /** It does not go along any more, the pen draws again: the next rest counts. */
    fun drawsOn() {
        kept = false
        fired = false
        over = false
    }

    /** True once when it has not left the place where it came down for [holdMs] at [nowMs]. */
    fun checkPress(nowMs: Long): Boolean = pressed(1, nowMs, holdMs)

    /** True once after [checkPress], when it has not for [longMs]. */
    fun checkLongPress(nowMs: Long): Boolean = pressed(2, nowMs, longMs)

    private fun pressed(time: Int, nowMs: Long, ms: Long): Boolean {
        if (!canPress || presses != time - 1 || nowMs - anchorTime < ms) return false
        presses = time
        return true
    }

    /** There is nothing to press here. */
    fun dropPress() {
        presses = 2
    }

    /** It can still become a press, or a longer one. */
    val canPress: Boolean get() = started && !left && travel < minTravel && presses < 2

    /** The rest it is in has been recognised, and only a longer one is looked for. */
    val hasFired: Boolean get() = fired || canPress && presses == 1

    /** Nothing more is recognised before the pen goes on, or [drawsOn]. */
    val isOver: Boolean get() = over

    fun stop() { started = false }
}

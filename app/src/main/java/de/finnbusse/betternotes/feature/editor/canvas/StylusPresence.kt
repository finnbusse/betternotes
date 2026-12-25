package de.finnbusse.betternotes.feature.editor.canvas

/**
 * Where the pen is, shared by the canvases of one editor (split view). While the pen is down or
 * hovering over one canvas, or has just left it, fingers on another one are the hand that holds
 * the pen: they are ignored there, and what they had begun is taken back. Each canvas judges
 * fingers under its own pen as it always did, so a single canvas behaves the same with or without
 * others.
 *
 * What lies beside or above the pages asks as well: [isOnGlass] while the hand rests there to write,
 * [isHovering] while it only holds the pen, [isNear] for either.
 *
 * Main thread only. Plain fields and one small list: nothing is allocated per event.
 */
class StylusPresence {
    private val canvases = ArrayList<GestureClassifier>(2)
    private var owner: GestureClassifier? = null
    private var down = false
    private var hovering = false
    private var lastTime = NEVER

    /** When the pen left the glass. */
    private var liftedAt = NEVER

    internal fun join(canvas: GestureClassifier) {
        if (canvas !in canvases) canvases += canvas
    }

    internal fun leave(canvas: GestureClassifier) {
        canvases -= canvas
        if (owner === canvas) {
            owner = null
            down = false
            hovering = false
        }
    }

    /** The pen touched [canvas]. */
    internal fun penDown(canvas: GestureClassifier, timeMs: Long) {
        owner = canvas
        down = true
        hovering = false
        lastTime = timeMs
        for (i in canvases.indices) if (canvases[i] !== canvas) canvases[i].penElsewhere(down = true)
    }

    /** The pen was lifted from [canvas], or its contact ended otherwise (nothing happens when it was not down). */
    internal fun penUp(canvas: GestureClassifier, timeMs: Long) {
        if (owner !== canvas || !down) return
        down = false
        liftedAt = timeMs
        lastTime = maxOf(lastTime, timeMs)
    }

    internal fun penHovers(canvas: GestureClassifier, timeMs: Long) {
        owner = canvas
        if (down) liftedAt = timeMs
        down = false
        hovering = true
        lastTime = timeMs
        for (i in canvases.indices) if (canvases[i] !== canvas) canvases[i].penElsewhere(down = false)
    }

    /** The fingers belong to something that lies over the canvases (the divider of the split view). */
    internal fun takeFingers() {
        for (i in canvases.indices) canvases[i].dropFingers()
    }

    /** The pen no longer hovers over [canvas]. */
    internal fun penLeft(canvas: GestureClassifier) {
        if (owner === canvas) hovering = false
    }

    /** True when the pen is on another canvas than [canvas] right now. */
    internal fun isDownElsewhere(canvas: GestureClassifier): Boolean = down && owner !== canvas

    /** True when the pen hovers over another canvas than [canvas], or was there less than [graceMs] ago. */
    internal fun isNearElsewhere(canvas: GestureClassifier, timeMs: Long, graceMs: Long): Boolean =
        owner !== canvas && isRecent(timeMs, graceMs)

    /** True while the pen writes on any canvas, or has just left the glass: the hand that holds it rests on whatever is below. */
    internal fun isOnGlass(timeMs: Long): Boolean = down || timeMs - liftedAt < GRACE_MS

    /** True while the pen hovers over any canvas without having written there a moment ago: it is only held in the hand. */
    internal fun isHovering(timeMs: Long): Boolean = hovering && !isOnGlass(timeMs) && isRecent(timeMs, 0L)

    /** True while the pen is down or hovering over any canvas, or has just left it (what lies between them asks this). */
    internal fun isNear(timeMs: Long): Boolean = down || isRecent(timeMs, GRACE_MS)

    // A pen held still sends no events; one that left over the chrome may never say goodbye.
    private fun isRecent(timeMs: Long, graceMs: Long): Boolean =
        owner != null && timeMs - lastTime < if (hovering) maxOf(graceMs, HOVER_MS) else graceMs

    private companion object {
        const val NEVER = Long.MIN_VALUE / 2

        /** How long the hand stays a hand after the pen left (as [GestureClassifier.palmGraceMs]). */
        const val GRACE_MS = 400L

        /** How long a hovering pen counts as there without a new event. */
        const val HOVER_MS = 1_500L
    }
}

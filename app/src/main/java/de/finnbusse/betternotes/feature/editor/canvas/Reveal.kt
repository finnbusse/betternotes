package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.RectF
import de.finnbusse.betternotes.core.model.ScrollMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Something is this many windows away: too far to fly over what lies between. */
private const val FAR = 1.5f

/** Room (dp) between what is shown and the edge of the free part of the window. */
private const val AIR_DP = 24f

/**
 * Goes to doc point ([docX], [docY]) as [CanvasEditorController.glideTo] does. A far place is not flown
 * to past everything on the way: the page stands one window before it and comes from there, so the
 * eye still sees from which side, and no page is opened that nobody looks at.
 */
internal fun CanvasEditorController.travelTo(scale: Float, docX: Float, docY: Float, fx: Float = viewport.focusX, fy: Float = viewport.focusY) {
    val vp = viewport
    if (motionAllowed() && !input.needsStillPage) {
        val end = FloatArray(2)
        val free = FloatArray(4)
        vp.clampTarget(scale, docX, docY, fx, fy, end)
        vp.freeArea(free)
        val wayX = end[0] - vp.docX(fx)
        val wayY = end[1] - vp.docY(fy)
        val windows = max(abs(wayX) / (free[2] - free[0]), abs(wayY) / (free[3] - free[1])) * scale
        if (windows > FAR) {
            animator.stop()
            vp.place(vp.scale, end[0] - wayX / windows, end[1] - wayY / windows, fx, fy)
            onViewportChanged()
        }
    }
    glideTo(scale, docX, docY, fx, fy)
}

/** So many places further down are tried for what would lie under a panel. */
private const val PLACES = 6

/** So much (dp) has to be seen of something that is tall. */
private const val BEGINNING_DP = 48f

/**
 * More than half as high as the free part of the window, all lines below a place for instance: where it
 * begins stands for all of it. [height] and [free] in px.
 */
private fun isTall(height: Float, free: FloatArray) = height * 2f > free[3] - free[1]

/**
 * Brings [rect] (page pt) of [ps] into the free part of the window, a third of the way down and as large
 * as it is; further down, or beside it, when a panel lies there. Of something tall it is the upper edge
 * that comes there. The page stays, or goes on to where it is going, when [rect] can be seen there; each
 * direction moves only if it has to.
 */
internal fun CanvasEditorController.reveal(ps: PageSlot, rect: RectF) {
    val vp = viewport
    if (!vp.hasSize) return
    val rest = FloatArray(3)
    val free = FloatArray(4)
    animator.restsAt(rest)
    vp.freeArea(free)
    val s = rest[0]
    val x = pageLeft(ps) + rect.centerX()

    val halfX = rect.width() * s / 2f
    val freeX = free[2] - free[0]
    val airX = min(AIR_DP * density, freeX / 2f - halfX).coerceAtLeast(0f)
    val atX = x * s + rest[1]
    val restX = (vp.focusX - rest[1]) / s
    var docX = when {
        atX - halfX >= free[0] + airX && atX + halfX <= free[2] - airX -> restX
        halfX * 2 > freeX -> pageLeft(ps) + rect.left + freeX / 2f / s // from its beginning
        else -> x
    }
    val l = vp.layout
    val turned = l.mode == ScrollMode.HORIZONTAL && !l.infinite
    if (turned) {
        // pages that are turned come to rest one at a time, never between two
        val spare = l.width(ps.index) - freeX / s
        docX = if (spare <= 0f) l.centerX(ps.index) else docX.coerceIn(l.centerX(ps.index) - spare / 2f, l.centerX(ps.index) + spare / 2f)
    }

    val freeY = free[3] - free[1]
    val high = rect.height() * s
    val tall = isTall(high, free)
    val y = pageTop(ps) + if (tall) rect.top else rect.centerY()
    // how far it reaches from there
    val up = if (tall) 0f else high / 2f
    val down = if (tall) min(high, freeY * 2f / 3f) else high / 2f
    val airY = min(AIR_DP * density, (freeY - up - down) / 2f).coerceAtLeast(0f)
    val atY = y * s + rest[2]
    val restY = (vp.focusY - rest[2]) / s
    val staysY = atY - up >= free[1] + airY && atY + down <= free[3] - airY

    val end = FloatArray(2)
    /** Whether [rect] can be seen when doc point ([dx], [dy]) has come as near to ([fx], [fy]) as it can. */
    fun isSeen(dx: Float, dy: Float, fx: Float, fy: Float): Boolean {
        vp.clampTarget(s, dx, dy, fx, fy, end)
        val cx = (x - end[0]) * s + fx
        val cy = (y - end[1]) * s + fy
        return !isUnderPanel(cx - halfX, cy - up, cx + halfX, cy + down, free)
    }

    if (staysY && isSeen(docX, restY, vp.focusX, vp.focusY)) {
        if (abs(docX - restX) * s >= 1f) travelTo(s, docX, restY)
        return
    }
    val third = free[1] + max(freeY / 3f, airY + up)
    val low = max(third, free[3] - airY - down)
    val beside = if (turned || halfX * 2 > freeX) floatArrayOf() else floatArrayOf(free[0] + airX + halfX, free[2] - airX - halfX)
    for (side in -1..beside.lastIndex) {
        val dx = if (side < 0) docX else x
        val fx = if (side < 0) vp.focusX else beside[side]
        for (k in 0..PLACES) {
            val fy = third + (low - third) * k / PLACES
            if (isSeen(dx, y, fx, fy)) return travelTo(s, dx, y, fx, fy)
        }
    }
    // there is no place beside the panel
    if (staysY) travelTo(s, docX, restY) else travelTo(s, docX, y, fy = third)
}

/**
 * Whether a panel at a side lies over a part of [l], [t], [r], [b] (px of the canvas). One that reaches right
 * across the [free] part of the window, on a phone, is put away when it has been answered.
 */
private fun CanvasEditorController.isUnderPanel(l: Float, t: Float, r: Float, b: Float, free: FloatArray): Boolean {
    val ink = host?.ink ?: return false
    if (!ink.isCovered(l, t, r, b)) return false
    val edge = (free[2] - free[0]) / 4f
    return !(ink.isCovered(free[0], t, free[0] + edge, b) && ink.isCovered(free[2] - edge, t, free[2], b))
}

/** Whether so much of [rect] (page pt) of [ps] lies in the free part of the window that one sees it change: a third of it, and of something tall where it begins. */
internal fun CanvasEditorController.isNoticed(ps: PageSlot, rect: RectF): Boolean {
    val free = FloatArray(4)
    viewport.freeArea(free)
    val l = toScreenX(ps, rect.left)
    val t = toScreenY(ps, rect.top)
    val r = toScreenX(ps, rect.right)
    val b = toScreenY(ps, rect.bottom)
    val w = min(r, free[2]) - max(l, free[0])
    val h = min(b, free[3]) - max(t, free[1])
    if (w <= 0f || h <= 0f) return false
    val freeX = free[2] - free[0]
    if (isTall(b - t, free) && t >= free[1] && h >= BEGINNING_DP * density && w * 3f >= min(r - l, freeX)) return true
    return w * h * 3f >= min((r - l) * (b - t), freeX * (free[3] - free[1]))
}

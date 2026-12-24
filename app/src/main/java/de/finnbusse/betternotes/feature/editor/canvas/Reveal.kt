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

/**
 * Brings [rect] (page pt) of [ps] into the free part of the window, a third of the way down and as large
 * as it is. The page stays, or goes on to where it is going, when [rect] can be seen there; each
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

    val halfX = rect.width() * s / 2f
    val freeX = free[2] - free[0]
    val airX = min(AIR_DP * density, freeX / 2f - halfX).coerceAtLeast(0f)
    val atX = (pageLeft(ps) + rect.centerX()) * s + rest[1]
    val restX = (vp.focusX - rest[1]) / s
    var docX = when {
        atX - halfX >= free[0] + airX && atX + halfX <= free[2] - airX -> restX
        halfX * 2 > freeX -> pageLeft(ps) + rect.left + freeX / 2f / s // from its beginning
        else -> pageLeft(ps) + rect.centerX()
    }
    val l = vp.layout
    if (l.mode == ScrollMode.HORIZONTAL && !l.infinite) {
        // pages that are turned come to rest one at a time, never between two
        val spare = l.width(ps.index) - freeX / s
        docX = if (spare <= 0f) l.centerX(ps.index) else docX.coerceIn(l.centerX(ps.index) - spare / 2f, l.centerX(ps.index) + spare / 2f)
    }

    val halfY = rect.height() * s / 2f
    val freeY = free[3] - free[1]
    val airY = min(AIR_DP * density, freeY / 2f - halfY).coerceAtLeast(0f)
    val atY = (pageTop(ps) + rect.centerY()) * s + rest[2]
    val staysY = atY - halfY >= free[1] + airY && atY + halfY <= free[3] - airY
    if (staysY && abs(docX - restX) * s < 1f) return
    if (staysY) {
        travelTo(s, docX, (vp.focusY - rest[2]) / s)
    } else {
        travelTo(s, docX, pageTop(ps) + rect.centerY(), fy = free[1] + max(freeY / 3f, airY + halfY))
    }
}

/** Whether so much of [rect] (page pt) of [ps] lies in the free part of the window that one sees it change. */
internal fun CanvasEditorController.isNoticed(ps: PageSlot, rect: RectF): Boolean {
    val free = FloatArray(4)
    viewport.freeArea(free)
    val l = toScreenX(ps, rect.left)
    val t = toScreenY(ps, rect.top)
    val r = toScreenX(ps, rect.right)
    val b = toScreenY(ps, rect.bottom)
    val w = min(r, free[2]) - max(l, free[0])
    val h = min(b, free[3]) - max(t, free[1])
    return w > 0f && h > 0f && w * h * 3f >= min((r - l) * (b - t), (free[2] - free[0]) * (free[3] - free[1]))
}

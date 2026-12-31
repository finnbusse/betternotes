package de.finnbusse.betternotes.feature.welcome.setup

import android.graphics.Matrix
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The measures of a notebook in pt of its pages. (0, 0) is the upper corner of the page at the spine, x to the right, y down. */
internal object BookSize {
    const val PAGE_WIDTH = 595f
    const val PAGE_HEIGHT = 842f

    /** So far the cover stands out over the pages at the three open sides. */
    const val OVER = 9f
    const val WIDTH = PAGE_WIDTH + OVER
    const val HEIGHT = PAGE_HEIGHT + 2 * OVER

    /** How thick a cover board is, and all the pages. */
    const val BOARD = 6f
    const val PAGES = 24f
    const val THICK = PAGES + 2 * BOARD

    /** The label on the cover. */
    const val LABEL_LEFT = 104f
    const val LABEL_TOP = 128f
    const val LABEL_WIDTH = 400f
    const val LABEL_HEIGHT = 176f

    /** The line one signs on: a ruled line of the usual paper, so that both lie on each other. */
    const val SIGN_LINE = 357.2f
    const val SIGN_LEFT = 96f
    const val SIGN_RIGHT = 499f
    const val OWNER_LINE = 214f
}

/** How a notebook lies: its middle in px, [scale] px per pt, turned on the desk and tilted away from who looks at it (degrees), lifted (pt). */
internal class BookPose(var x: Float = 0f, var y: Float = 0f, var scale: Float = 1f, var turn: Float = 0f, var tilt: Float = 0f, var lift: Float = 0f) {
    fun set(from: BookPose) {
        x = from.x
        y = from.y
        scale = from.scale
        turn = from.turn
        tilt = from.tilt
        lift = from.lift
    }
}

/**
 * Where the parts of one notebook are on the screen. It is looked at from above through a lens that is a little more than twice as
 * far away as the notebook is high, so near things are larger: that is what makes a cover that opens look like one.
 */
internal class BookSpace {
    private var x = 0f
    private var y = 0f
    private var scale = 1f
    private var lift = 0f
    private var sinTurn = 0f
    private var cosTurn = 1f
    private var sinTilt = 0f
    private var cosTilt = 1f
    private val from = FloatArray(8)
    private val to = FloatArray(8)

    /** The point last asked for, in px. */
    var px = 0f
        private set
    var py = 0f
        private set

    fun look(pose: BookPose, left: Float, top: Float) {
        x = pose.x - left
        y = pose.y - top
        scale = pose.scale
        lift = pose.lift
        sinTurn = sin(pose.turn * RAD)
        cosTurn = cos(pose.turn * RAD)
        sinTilt = sin(pose.tilt * RAD)
        cosTilt = cos(pose.tilt * RAD)
    }

    /** The point ([u], [v]) of the notebook, [w] pt above the desk, into [px] and [py]. */
    fun project(u: Float, v: Float, w: Float) {
        val du = (u - BookSize.WIDTH / 2f) * scale
        val dv = (v - BookSize.PAGE_HEIGHT / 2f) * scale
        val dw = (w + lift) * scale
        val across = du * cosTurn - dv * sinTurn
        val down = du * sinTurn + dv * cosTurn
        val near = LENS / (LENS - (down * sinTilt + dw * cosTilt) / scale)
        px = x + across * near
        py = y + (down * cosTilt - dw * sinTilt) * near
    }

    /** The desk or a sheet that lies [w] above it: takes pt of the notebook to px. [moved] pt to the right and down. */
    fun lying(w: Float, out: Matrix, moved: Float = 0f): Matrix {
        corners()
        for (i in 0 until 4) put(i, from[i * 2] + moved, from[i * 2 + 1] + moved, w)
        out.setPolyToPoly(from, 0, to, 0, 4)
        return out
    }

    /**
     * The cover, turned by [open] (degrees) round the spine: takes pt of the closed cover to px. [above] pt over its outer side. When it
     * is open all the way it has come down to the desk beside the pages.
     */
    fun cover(open: Float, above: Float, out: Matrix): Matrix {
        val s = sin(open * RAD)
        val c = cos(open * RAD)
        val hinge = BookSize.THICK + (BookSize.BOARD - BookSize.THICK) * (1f - c) / 2f
        corners()
        for (i in 0 until 4) put(i, from[i * 2] * c - above * s, from[i * 2 + 1], hinge + from[i * 2] * s + above * c)
        out.setPolyToPoly(from, 0, to, 0, 4)
        return out
    }

    private fun corners() {
        from[0] = 0f
        from[1] = -BookSize.OVER
        from[2] = BookSize.WIDTH
        from[3] = -BookSize.OVER
        from[4] = BookSize.WIDTH
        from[5] = BookSize.PAGE_HEIGHT + BookSize.OVER
        from[6] = 0f
        from[7] = BookSize.PAGE_HEIGHT + BookSize.OVER
    }

    private fun put(i: Int, u: Float, v: Float, w: Float) {
        project(u, v, w)
        to[i * 2] = px
        to[i * 2 + 1] = py
    }

    companion object {
        private const val RAD = PI.toFloat() / 180f

        /** How far away the eye is (pt). */
        private const val LENS = 2.3f * BookSize.HEIGHT
    }
}

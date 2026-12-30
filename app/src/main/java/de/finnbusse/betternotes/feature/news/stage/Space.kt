package de.finnbusse.betternotes.feature.news.stage

import android.graphics.Matrix
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Where a layer lies: its middle, how high it floats, its size and how far it is turned (degrees). */
class Pose {
    var x = 0f
    var y = 0f
    var z = 0f
    var scale = 1f
    var turn = 0f

    fun set(x: Float, y: Float, z: Float, scale: Float, turn: Float) = apply {
        this.x = x
        this.y = y
        this.z = z
        this.scale = scale
        this.turn = turn
    }

    fun set(other: Pose) = set(other.x, other.y, other.z, other.scale, other.turn)

    fun setMixed(a: Pose, b: Pose, u: Float) =
        set(mix(a.x, b.x, u), mix(a.y, b.y, u), mix(a.z, b.z, u), mix(a.scale, b.scale, u), mix(a.turn, b.turn, u))
}

/** What the camera sees: see [Shot]. */
internal class View {
    var x = 0f
    var y = 0f
    var z = 0f
    var zoom = 1f
    var tilt = 40f
    var turn = 0f

    fun set(x: Float, y: Float, z: Float, zoom: Float, tilt: Float, turn: Float) = apply {
        this.x = x
        this.y = y
        this.z = z
        this.zoom = zoom
        this.tilt = tilt
        this.turn = turn
    }

    fun set(other: View) = set(other.x, other.y, other.z, other.zoom, other.tilt, other.turn)

    fun setMixed(a: View, b: View, u: Float) =
        set(mix(a.x, b.x, u), mix(a.y, b.y, u), mix(a.z, b.z, u), mix(a.zoom, b.zoom, u), mix(a.tilt, b.tilt, u), mix(a.turn, b.turn, u))
}

/**
 * The room the layers float in. x goes to the right and y down, as on a page; z goes up from it, to the one who looks. All layers
 * are flat, so each is one matrix for the canvas, and a camera with a long lens sees them.
 */
internal class Space {
    private var x = 0f
    private var y = 0f
    private var z = 0f
    private var cosTilt = 1f
    private var sinTilt = 0f
    private var cosTurn = 1f
    private var sinTurn = 0f
    private var lens = 1f
    private var scale = 1f
    private var middleX = 0f
    private var middleY = 0f
    private val values = FloatArray(9)

    /** Where the last point came to by [project], px. */
    var px = 0f
        private set
    var py = 0f
        private set

    /** The camera stands at [view]; what it looks at is at ([middleX], [middleY]) px, where a length of 1 is [unit] px at a zoom of 1. */
    fun look(view: View, middleX: Float, middleY: Float, unit: Float) {
        x = view.x
        y = view.y
        z = view.z
        cosTilt = cos(view.tilt * RAD)
        sinTilt = sin(view.tilt * RAD)
        cosTurn = cos(view.turn * RAD)
        sinTurn = sin(view.turn * RAD)
        scale = view.zoom * unit
        lens = view.zoom / DISTANCE
        this.middleX = middleX
        this.middleY = middleY
    }

    /** A point of the room to [px], [py]. */
    fun project(x: Float, y: Float, z: Float) {
        val dx = x - this.x
        val dy = y - this.y
        val dz = z - this.z
        val along = sinTurn * dx + cosTurn * dy
        val near = 1f - (along * sinTilt + dz * cosTilt) * lens
        px = middleX + (cosTurn * dx - sinTurn * dy) * scale / near
        py = middleY + (along * cosTilt - dz * sinTilt) * scale / near
    }

    /** The plane of a layer that lies at [pose], [above] it: from its own lengths to px. */
    fun lying(pose: Pose, above: Float, out: Matrix) {
        val c = cos(pose.turn * RAD) * pose.scale
        val s = sin(pose.turn * RAD) * pose.scale
        plane(pose.x, pose.y, pose.z + above, c, s, 0f, -s, c, 0f, out)
    }

    /** Any plane: through (ox, oy, oz), with one length to the right being (ux, uy, uz) and one down (vx, vy, vz). */
    fun plane(ox: Float, oy: Float, oz: Float, ux: Float, uy: Float, uz: Float, vx: Float, vy: Float, vz: Float, out: Matrix) {
        column(0, ux, uy, uz, 0f)
        column(1, vx, vy, vz, 0f)
        column(2, ox - x, oy - y, oz - z, 1f)
        out.setValues(values)
    }

    private fun column(i: Int, dx: Float, dy: Float, dz: Float, one: Float) {
        val along = sinTurn * dx + cosTurn * dy
        val near = one - (along * sinTilt + dz * cosTilt) * lens
        values[i] = (cosTurn * dx - sinTurn * dy) * scale + middleX * near
        values[i + 3] = (along * cosTilt - dz * sinTilt) * scale + middleY * near
        values[i + 6] = near
    }

    /**
     * The plane of something long and thin that begins at a point and leans along (ax, ay, az), a vector of length 1: it always
     * turns its broad side to the camera.
     */
    fun leaning(ox: Float, oy: Float, oz: Float, ax: Float, ay: Float, az: Float, out: Matrix) {
        // the way the camera looks, in the lengths of the room
        val lx = sinTurn * sinTilt
        val ly = cosTurn * sinTilt
        val lz = cosTilt
        var vx = ay * lz - az * ly
        var vy = az * lx - ax * lz
        var vz = ax * ly - ay * lx
        val n = -1f / sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(1e-4f)
        vx *= n
        vy *= n
        vz *= n
        plane(ox, oy, oz, ax, ay, az, vx, vy, vz, out)
    }

    companion object {
        const val RAD = PI.toFloat() / 180f

        /** How far the camera is away at a zoom of 1: a long lens, so that near things are not blown up. */
        private const val DISTANCE = 1250f
    }
}

package de.finnbusse.betternotes.feature.welcome.ink

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import de.finnbusse.betternotes.feature.editor.canvas.SpringAxis
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.channels.Channel

/** Something that goes on with the ink, picture by picture. */
internal interface InkGuest {
    /** [dt] s have passed. True as long as it moves. */
    fun advance(dt: Float): Boolean

    /** Everything at its end, for a system without animations. */
    fun settle()
}

/**
 * The ink of the welcome: a body of liquid at the lower edge of the window, and a drop one can pull out of it. This is what it
 * does, not how it looks ([InkStage] draws it). It rises, floods the window and drains, bulges under a finger, tears off, sways when
 * the device is tilted, and rests when nothing happens.
 *
 * Lengths are in units of half the shorter side of the window, from its middle, y down. Everything runs on the main thread.
 */
@Stable
internal class InkWell {
    /** The window in units, to each side of its middle, and one unit in px. */
    var halfWide = 1f
        private set
    var halfHigh = 1f
        private set
    var unit = 1f
        private set

    /** How high the ink stands above the lower edge, at its highest place in the middle. */
    private val level = SpringAxis(stiffness = 90f, dampingRatio = .72f)
    private val lean = SpringAxis(stiffness = 60f, dampingRatio = .28f)

    /** The drop: where it is, how large, how clear (0 ink … 1 water). */
    private val x = SpringAxis(stiffness = 700f, dampingRatio = .8f)
    private val y = SpringAxis(stiffness = 700f, dampingRatio = .8f)
    private val radius = SpringAxis(stiffness = 260f, dampingRatio = .55f)
    private val clear = SpringAxis(stiffness = 14f, dampingRatio = 1f)

    /** What the drop does. Snapshot state: what stands beside it follows. */
    var drop: Drop by mutableStateOf(Drop.NONE)
        private set

    enum class Drop {
        /** There is only the body. */
        NONE,

        /** A finger pulls it out. */
        PULLED,

        /** It was let go too early and falls back. */
        FALLS,

        /** It has torn off and is on its way to its place, or there. */
        FREE,
    }

    /** Waves run over the ink for as long as somebody may be there. Otherwise they end some seconds after the last thing that happened. */
    var isAlive = true
        set(value) {
            field = value
            wake()
        }

    /** The page is not there: around the ink one sees what lies behind the welcome. */
    var isOpen by mutableStateOf(false)

    /** Said when the pulled ink gets longer by a step (0..1: how far to the tear), and when it tears. */
    var onStretch: (Float) -> Unit = {}
    var onTear: () -> Unit = {}

    /** What lies round the ink and moves with it. */
    var guest: InkGuest? = null
        set(value) {
            field = value
            wake()
        }

    /** Changes with every picture; read it only while drawing. */
    var frame by mutableIntStateOf(0)
        private set

    var time = 0f
        private set
    private var waves = 1f
    private var awake = 0f
    private var ringX = 0f
    private var ringY = 9f
    private var ringAge = 9f
    private var ringPower = 0f
    private var invited = -1f
    private var tilted = 0f
    private var stretched = 0
    private var homeX = 0f
    private var homeY = 0f
    private var homeSize = .16f
    private var wanderX = 0f
    private var wanderY = 0f
    private var wander = 0f
    private var wanders = 0f
    private var awayX = 0f
    private var awayY = 0f

    /** A finger holds the free drop. */
    var isHeld = false
        private set
    private val touched = Channel<Unit>(Channel.CONFLATED)

    private val bodyRadius get() = halfWide * 1.25f + .6f

    /** The height at which the ink covers the window up to its corners. */
    private val full get() = 2f * halfHigh + halfWide * halfWide / (2f * bodyRadius) * 1.3f + .15f

    /** So far the ink is pulled until it tears: a move of the hand, not of the arm. */
    private val tear get() = (tearPx / unit).coerceIn(.34f, .85f)

    /** Where the surface of the ink is above ([x]), without waves. */
    fun surface(x: Float): Float {
        val r = bodyRadius
        val dx = min(abs(x), r)
        return halfHigh - level.value + r - sqrt(r * r - dx * dx)
    }

    /** How high the ink stands now, in units, and where the drop is. */
    val height: Float get() = level.value
    val dropX: Float get() = x.value
    val dropY: Float get() = y.value
    val dropRadius: Float get() = max(radius.value, 0f)

    /** How close the drop is to tearing off (0..1); 1 once it has. */
    val pull: Float
        get() = when (drop) {
            Drop.NONE -> 0f
            Drop.FREE -> 1f
            else -> ((surface(x.value) - y.value) / tear).coerceIn(0f, 1f)
        }

    /** The window has [width] x [height] px; [tearPx] is how far one has to pull. */
    fun fit(width: Float, height: Float, tearPx: Float) {
        if (width <= 0f || height <= 0f) return
        val before = halfHigh
        val wasFull = level.target >= full - .01f && level.target > 0f
        this.tearPx = tearPx
        unit = min(width, height) / 2f
        halfWide = width / 2f / unit
        halfHigh = height / 2f / unit
        if (wasFull) level.snapTo(full)
        if (before != halfHigh && drop == Drop.FREE) goTo(homeX, homeY, homeSize)
        wake()
    }

    // Raised by the size of the window: a dp is not known here.
    private var tearPx = 300f

    /** The ink goes to [height] (units above the lower edge). [isRoom]: it makes room on the page, in the same movement as what lies there. */
    fun rise(height: Float, isRoom: Boolean = false) {
        level.stiffness = if (isRoom) ROOM_STIFFNESS else 90f
        level.dampingRatio = if (isRoom) ROOM_DAMPING else .72f
        level.target = height
        wake()
    }

    /** Everything is ink. Comes back when it is. */
    suspend fun flood() {
        level.stiffness = 46f
        level.dampingRatio = 1f
        level.target = full + .3f
        ring(0f, halfHigh, 1f)
        until { level.value >= full }
    }

    /** The ink sinks to [height] and shows what is there now. Comes back when nearly there. */
    suspend fun drain(height: Float = -.4f) {
        level.stiffness = 38f
        level.dampingRatio = .92f
        level.target = height
        wake()
        until { abs(level.value - height) < .04f }
    }

    /** At once where it is to be. */
    fun snapTo(height: Float) {
        level.snapTo(height)
        wake()
    }

    private suspend fun until(done: () -> Boolean) {
        wake()
        if (!moves()) {
            level.snapTo(level.target)
            frame++
            return
        }
        while (!done()) withFrameNanos { }
    }

    /** A finger is down at ([atX], [atY]). True when it holds the ink now. */
    fun down(atX: Float, atY: Float): Boolean {
        if (drop == Drop.FREE || atY < surface(atX) - REACH) return false
        x.snapTo(atX)
        y.snapTo(max(atY, surface(atX) + .06f))
        x.velocity = 0f
        radius.snapTo(.10f)
        clear.snapTo(0f)
        drop = Drop.PULLED
        stretched = 0
        ring(atX, max(atY, surface(atX) + .02f), .55f)
        move(atX, atY)
        return true
    }

    /** The finger takes the free drop when it is on it. */
    fun take(atX: Float, atY: Float): Boolean {
        if (drop != Drop.FREE || hypot(atX - x.value, atY - y.value) > max(radius.value * 1.15f, .16f)) return false
        isHeld = true
        awayX = x.value - atX
        awayY = y.value - atY
        x.stiffness = 380f
        x.dampingRatio = .74f
        y.stiffness = 380f
        y.dampingRatio = .74f
        radius.target = homeSize * 1.12f
        move(atX, atY)
        return true
    }

    fun move(toX: Float, toY: Float) {
        if (isHeld) {
            x.target = toX + awayX
            y.target = min(toY + awayY, surface(toX + awayX) - homeSize * .4f)
            wake()
        }
        if (drop != Drop.PULLED) return
        x.target = toX
        y.target = toY
        wake()
    }

    /** The finger is gone. */
    fun up() {
        if (isHeld) {
            isHeld = false
            x.stiffness = 42f
            x.dampingRatio = .62f
            y.stiffness = 42f
            y.dampingRatio = .55f
            goTo(homeX, homeY, homeSize)
        }
        if (drop != Drop.PULLED) return
        drop = Drop.FALLS
        fallBack()
        wake()
    }

    private fun fallBack() {
        x.target = x.value
        y.target = surface(x.value) + .34f
        y.stiffness = 180f
        y.dampingRatio = .9f
        radius.target = .08f
    }

    /**
     * The drop, once it is free, has its place at ([atX], [atY]) and is [size] large. It does not stay there for long: it wanders
     * slowly over what lies on the page, [farX] and [farY] to each side.
     */
    fun place(atX: Float, atY: Float, size: Float, farX: Float = 0f, farY: Float = 0f) {
        wanderX = farX
        wanderY = farY
        homeX = atX
        homeY = atY
        homeSize = size
        if (drop == Drop.FREE) goTo(atX, atY, size)
    }

    private fun goTo(atX: Float, atY: Float, size: Float) {
        if (isHeld) return
        wander = 0f
        wanders = 0f
        x.target = atX
        y.target = atY
        radius.target = size
        wake()
    }

    /** The drop is at its place, clear, without having been pulled there. */
    fun showFree() {
        drop = Drop.FREE
        x.snapTo(homeX)
        y.snapTo(homeY)
        radius.snapTo(homeSize)
        clear.snapTo(CLEAR)
        wake()
    }

    /** The drop gets small and is gone, or falls back into the ink when that comes over it. */
    fun takeDrop() {
        if (drop != Drop.FREE) return
        isHeld = false
        radius.target = 0f
        wake()
    }

    private fun tearOff() {
        drop = Drop.FREE
        x.stiffness = 42f
        x.dampingRatio = .62f
        y.stiffness = 42f
        y.dampingRatio = .55f
        y.velocity = min(y.velocity, -1.2f)
        clear.target = CLEAR
        level.velocity -= .55f
        ring(x.value, surface(x.value), .8f)
        goTo(homeX, homeY, homeSize)
        onTear()
    }

    /** Pulls the drop out by itself, as a finger would. */
    suspend fun pullByItself() {
        if (drop != Drop.NONE && drop != Drop.FALLS) return
        if (!moves()) {
            showFree()
            onTear()
            return
        }
        val from = surface(0f) + .05f
        if (!down(0f, from)) return
        var start = 0L
        while (drop == Drop.PULLED) withFrameNanos { now ->
            if (start == 0L) start = now
            val t = ((now - start) / 1e9f / .62f).coerceAtMost(1.6f)
            move(sin(t * 2.2f) * .03f, from - (tear + .3f) * t * t)
        }
    }

    /** A small bulge that says: here. */
    fun invite() {
        if (drop == Drop.NONE && invited < 0f) invited = 0f
        wake()
    }

    /** A ring runs over the ink from ([atX], [atY]). */
    fun ring(atX: Float, atY: Float, power: Float) {
        ringX = atX
        ringY = atY
        ringAge = 0f
        ringPower = power
        wake()
    }

    /** The device leans to one side by [lean] (-1..1): the ink follows and sways. */
    fun tilt(lean: Float) {
        if (abs(lean - tilted) < .004f) return
        tilted = lean
        this.lean.target = lean.coerceIn(-1f, 1f) * .55f
        wake()
    }

    fun wake() {
        awake = 0f
        touched.trySend(Unit)
    }

    /** Waits until there is something to draw again. */
    suspend fun sleep() = touched.receive()

    /** Everything at its end, for a system without animations. */
    fun settle() {
        level.snapTo(level.target)
        waves = 0f
        ringPower = 0f
        invited = -1f
        lean.snapTo(0f)
        when (drop) {
            Drop.FREE -> if (radius.target > 0f) showFree() else {
                drop = Drop.NONE
                radius.snapTo(0f)
            }
            Drop.PULLED -> {
                x.snapTo(x.target)
                y.snapTo(y.target)
                radius.snapTo(.16f)
            }
            Drop.FALLS -> drop = Drop.NONE
            Drop.NONE -> Unit
        }
        guest?.settle()
        frame++
        // What woke it on the way is part of this one picture; it would draw for ever.
        touched.tryReceive()
    }

    /** Time goes on by [dt] s. False when nothing moves any more. */
    fun advance(dt: Float): Boolean {
        time += dt
        awake += dt
        var isMoving = level.step(dt, .0008f, .002f)
        isMoving = lean.step(dt, .0008f, .002f) || isMoving
        if (ringPower > 0f) {
            ringAge += dt
            if (ringAge > 3.2f) ringPower = 0f else isMoving = true
        }
        if (invited >= 0f) {
            invited += dt
            if (invited > INVITES) invited = -1f
            isMoving = true
        }
        when (drop) {
            Drop.NONE -> Unit
            Drop.PULLED -> {
                x.stiffness = 700f
                x.dampingRatio = .8f
                y.stiffness = 700f
                y.dampingRatio = .8f
                x.step(dt, 0f, 0f)
                y.step(dt, 0f, 0f)
                val far = (surface(x.value) - y.value) / tear
                radius.target = .10f + .11f * far.coerceIn(0f, 1f)
                radius.step(dt, 0f, 0f)
                val step = (far * STEPS).toInt().coerceIn(0, STEPS)
                if (step > stretched) onStretch(far.coerceIn(0f, 1f))
                stretched = step
                if (far >= 1f) tearOff()
                isMoving = true
            }
            Drop.FALLS -> {
                x.step(dt, 0f, 0f)
                val before = y.value
                y.step(dt, 0f, 0f)
                radius.step(dt, 0f, 0f)
                val line = surface(x.value)
                if (before < line && y.value >= line) ring(x.value, line, .9f)
                if (y.value > line + .26f) drop = Drop.NONE
                isMoving = true
            }
            Drop.FREE -> {
                if (waves > 0f && !isHeld && radius.target > 0f && (wanderX > 0f || wanderY > 0f)) {
                    // It takes a while to set out, and is slow all the way.
                    wanders += (waves - wanders) * (1f - exp(-dt * .5f))
                    wander += dt * wanders
                    x.target = homeX + sin(wander * .42f) * wanderX * wanders
                    y.target = homeY + sin(wander * .67f) * wanderY * wanders
                }
                isMoving = x.step(dt, .0006f, .002f) || isMoving
                isMoving = y.step(dt, .0006f, .002f) || isMoving
                isMoving = radius.step(dt, .0006f, .002f) || isMoving
                isMoving = clear.step(dt, .002f, .004f) || isMoving
                // Gone when it has become small, or when the ink has come over it. Ink that sinks uncovers it.
                if (radius.target == 0f && radius.value < .004f || level.target >= level.value && y.value - radius.value > surface(x.value) + .34f) {
                    drop = Drop.NONE
                    radius.snapTo(0f)
                }
            }
        }
        isMoving = guest?.advance(dt) == true || isMoving
        val wanted = if (awake < if (isAlive) STAYS_ALIVE else STAYS_AWAKE) 1f else 0f
        waves += (wanted - waves) * (1f - exp(-dt * if (wanted > waves) 3f else .9f))
        if (wanted == 0f && waves < .004f) waves = 0f
        frame++
        return isMoving || waves > 0f
    }

    /** What the picture needs, read while it is drawn. */
    fun body(out: FloatArray) {
        out[0] = 0f
        out[1] = halfHigh - level.value + bodyRadius
        out[2] = bodyRadius
        // The longer the pull, the thinner the neck.
        out[3] = if (drop == Drop.PULLED || drop == Drop.FALLS) .52f - .22f * pull else .30f
    }

    fun drop(out: FloatArray) {
        out[0] = x.value
        out[1] = y.value + if (drop == Drop.FREE && waves > 0f) sin(time * 1.15f) * .012f * waves else 0f
        out[2] = if (drop == Drop.NONE) 0f else max(radius.value, 0f)
        out[3] = clear.value.coerceIn(0f, 1f)
    }

    /** How the drop is drawn out by its own speed: direction and measure. */
    fun stretch(out: FloatArray) {
        val v = hypot(x.velocity, y.velocity)
        val much = if (drop == Drop.FREE) min(v * .07f, .28f) else 0f
        out[0] = if (v > 1e-3f) x.velocity / v else 0f
        out[1] = if (v > 1e-3f) y.velocity / v else 1f
        out[2] = much
    }

    fun ring(out: FloatArray) {
        out[0] = ringX
        out[1] = ringY
        out[2] = ringAge
        out[3] = ringPower * exp(-ringAge * 1.5f)
    }

    /** The bulge that invites: place and size. */
    fun bulge(out: FloatArray) {
        val u = if (invited < 0f) 0f else sin((invited / INVITES * Math.PI).toFloat()).let { it * it }
        out[0] = 0f
        out[1] = surface(0f) + .13f - .17f * u
        out[2] = if (u > 0f) .11f else 0f
        out[3] = 0f
    }

    val sway: Float get() = lean.value
    val swell: Float get() = waves

    companion object {
        /** So near to the ink a finger already has it (units). */
        const val REACH = .10f

        /** The movement in which everything on a page makes room for something else, a keyboard above all: heavy enough for a notebook. */
        const val ROOM_STIFFNESS = 150f
        const val ROOM_DAMPING = .8f

        /** How clear the free drop gets: a last breath of blue stays. */
        const val CLEAR = .82f
        private const val STEPS = 7
        private const val INVITES = 1.5f

        /** So long after the last thing that happened waves still run (s). */
        private const val STAYS_AWAKE = 2.5f

        /** The same where it is alive: nobody has touched or tilted it for so long, it was put aside. */
        private const val STAYS_ALIVE = 40f
    }
}

package de.finnbusse.betternotes.feature.news.stage

import android.graphics.BitmapShader
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import de.finnbusse.betternotes.feature.news.Scene
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Plays films on a stage of [width] x [height] px, one after the other. Between two of them, and from the end of one back to its
 * beginning, the layers sort themselves: what is the same thing in both ([Role]) goes from place to place, what is new comes down
 * from above, what is not needed any more rises and is gone. So a film need not lead back to its beginning.
 */
internal class Show(private val pictures: Pictures, private val width: Float, private val height: Float, private val density: Float) {
    private val unit = unitOf(width / density, height / density) * density
    private val scope = StageScope(pictures)
    private val air = arrayOfNulls<Air>(Mood.entries.size)
    private val backdrop = Paint(Paint.DITHER_FLAG)
    private val grain = Paint()

    /** The film that is shown, and its time (s). */
    private var scene: Scene? = null
    private var t = 0f

    /** What it comes from while the layers are on their way. */
    private var from: Scene? = null
    private var fromT = 0f
    private var turning = 1f
    private var next: Scene? = null

    private val before = Frame()
    private val after = Frame()
    private val startPoses = Array(Frame.MOST) { Pose() }
    private val startView = View()
    private val order = IntArray(2 * Frame.MOST)
    private val heights = FloatArray(2 * Frame.MOST)
    private val pose = Pose()
    private val look = View()
    private var life = 0f

    /** The layers are on their way. */
    val isTurning: Boolean get() = turning < 1f

    /** Every picture of [scene] is painted: a run through it that nobody sees. On any thread. */
    fun prepare(scene: Scene) {
        val nowhere = Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        val rehearsal = StageScope(pictures)
        var at = 0f
        while (at <= scene.seconds) {
            rehearsal.open(nowhere, width, height, unit, 0f)
            rehearsal.play(scene.mood, scene.draw, at)
            at += STEP
        }
    }

    /** Shows [scene]: the first one is just there, … */
    fun begin(scene: Scene, at: Float = 0f) {
        this.scene = scene
        t = at
        turning = 1f
        from = null
    }

    /** … and the layers of the one before go over into every other. */
    fun turnTo(scene: Scene) {
        val now = this.scene ?: return begin(scene)
        if (now === scene && next == null) return
        // A change that has just begun is seen to the point where nothing of the old film is left.
        if (isTurning && turning < FADED) {
            next = scene
            return
        }
        leave(now, scene)
    }

    private fun leave(now: Scene, scene: Scene) {
        // The layers set off from where they are, also in the middle of a way.
        if (isTurning) {
            val u = ease(turning)
            gather(now, t, after)
            for (i in 0 until after.count) startPoses[i].setMixed(startOf(i), after.poses[i], u)
            startView.setMixed(before.view, after.view, u)
            gather(now, t, before)
            for (i in 0 until before.count) before.poses[i].set(startPoses[i])
            before.view.set(startView)
        } else {
            gather(now, t, before)
        }
        from = now
        fromT = t
        this.scene = scene
        t = 0f
        turning = 0f
        next = null
    }

    /** Where layer [i] of the film that is shown came from on the present way. */
    private fun startOf(i: Int): Pose {
        val role = after.roles[i] ?: return after.poses[i]
        val partner = before.of(role)
        return if (partner >= 0) before.poses[partner] else after.poses[i]
    }

    private fun gather(scene: Scene, t: Float, into: Frame) = scope.play(scene.mood, scene.draw, t, into = into)

    /** Time goes on by [dt] s. */
    fun advance(dt: Float) {
        life += dt
        val scene = scene ?: return
        if (isTurning) {
            turning = min(1f, turning + dt / TURN)
            if (turning >= FADED) next?.let { next -> return leave(scene, next) }
            if (turning < SETS_OFF) return
            if (turning >= 1f) {
                from = null
                pictures.tidy()
            }
        }
        t += dt
        if (t >= scene.seconds + REST) leave(scene, scene)
    }

    /** Draws the moment. */
    fun draw(canvas: Canvas) {
        val scene = scene ?: return
        val from = from
        if (from == null || !isTurning) {
            ground(canvas, scene.mood, 1f)
            scope.open(canvas, width, height, unit, life)
            return scope.play(scene.mood, scene.draw, min(t, scene.seconds))
        }
        val u = ease(turning)
        val fade = part(turning, .04f, FADED)
        ground(canvas, from.mood, 1f)
        if (scene.mood != from.mood) ground(canvas, scene.mood, u)
        scope.open(canvas, width, height, unit, life)
        gather(scene, t, after)
        look.setMixed(before.view, after.view, u)
        // From the lowest layer to the highest; where two lie at one height the old one is below.
        var count = 0
        for (i in 0 until before.count) count = sortIn(i, heightOf(before, i, after, u, true), count)
        for (i in 0 until after.count) count = sortIn(Frame.MOST + i, heightOf(after, i, before, u, false), count)
        for (k in 0 until count) {
            val i = order[k]
            if (i < Frame.MOST) old(from, i, u, fade) else new(scene, i - Frame.MOST, u, fade)
        }
    }

    private fun heightOf(frame: Frame, i: Int, other: Frame, u: Float, isOld: Boolean): Float {
        val partner = other.of(frame.roles[i]!!)
        val z = frame.poses[i].z
        if (partner < 0) return z
        val w = other.poses[partner].z
        return if (isOld) mix(z, w, u) else mix(w, z, u)
    }

    private fun sortIn(i: Int, z: Float, count: Int): Int {
        var k = count
        while (k > 0 && heights[k - 1] > z) {
            heights[k] = heights[k - 1]
            order[k] = order[k - 1]
            k--
        }
        heights[k] = z
        order[k] = i
        return count + 1
    }

    private fun old(from: Scene, i: Int, u: Float, fade: Float) {
        val partner = after.of(before.roles[i]!!)
        if (partner >= 0) {
            pose.setMixed(before.poses[i], after.poses[partner], u)
            // The new picture comes over it. What was drawn on it goes.
            val same = same(before, i, after, partner)
            scope.play(from.mood, from.draw, fromT, i, pose, look, pictureFade = if (same || fade >= 1f) 0f else 1f, blockFade = 1f - fade)
        } else {
            pose.set(before.poses[i])
            pose.z += RISE * u
            pose.y -= RISE * .6f * u
            val left = 1f - part(turning, 0f, .5f)
            if (left > 0f) scope.play(from.mood, from.draw, fromT, i, pose, look, left, left)
        }
    }

    private fun new(scene: Scene, i: Int, u: Float, fade: Float) {
        val partner = before.of(after.roles[i]!!)
        if (partner >= 0) {
            pose.setMixed(before.poses[partner], after.poses[i], u)
            scope.play(scene.mood, scene.draw, t, i, pose, look, if (same(before, partner, after, i)) 1f else fade, fade)
        } else {
            pose.set(after.poses[i])
            pose.z += RISE * (1f - u)
            val come = part(turning, .3f, .85f)
            if (come > 0f) scope.play(scene.mood, scene.draw, t, i, pose, look, come, come)
        }
    }

    private fun same(a: Frame, i: Int, b: Frame, k: Int) = a.pictures[i] != null && a.pictures[i] === b.pictures[k] && a.kinds[i] == b.kinds[k] && a.alphas[i] > .99f && b.alphas[k] > .99f

    private fun ease(u: Float): Float = u * u * u * (u * (u * 6f - 15f) + 10f)

    // ------------------------------------------------------------------ the air

    private inner class Air(mood: Mood) {
        private val tones = mood.air(pictures.colors.dark)
        val high = LinearGradient(0f, 0f, width * .06f, height * HORIZON, tones, floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        val light = RadialGradient(0f, 0f, 1f, intArrayOf(tones[2] and 0xFFFFFF or (0xA0 shl 24), tones[2] and 0xFFFFFF or (0x40 shl 24), tones[2] and 0xFFFFFF), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
    }

    private val place = Matrix()

    /** What lies behind the layers: a deep colour, and low in it a light that wanders. */
    private fun ground(canvas: Canvas, mood: Mood, alpha: Float) {
        val air = air[mood.ordinal] ?: Air(mood).also { air[mood.ordinal] = it }
        val a = (255 * alpha + .5f).toInt()
        backdrop.shader = air.high
        backdrop.alpha = a
        canvas.drawRect(0f, 0f, width, height, backdrop)
        val r = max(width, height)
        place.setScale(r * .85f, r * .42f)
        place.postRotate(-10f)
        place.postTranslate(width * (.60f + .07f * sin(life * .21f)), height * (.34f + .03f * cos(life * .17f)))
        air.light.setLocalMatrix(place)
        backdrop.shader = air.light
        canvas.drawRect(0f, 0f, width, height, backdrop)
        // a grain so fine that one feels it rather than sees it; it also hides the steps of dark gradients
        if (grain.shader == null) grain.shader = grainShader()
        grain.alpha = a
        canvas.drawRect(0f, 0f, width, height, grain)
    }

    private fun grainShader(): Shader {
        val random = Random(7)
        val px = IntArray(GRAIN * GRAIN) {
            val n = random.nextInt(-9, 10)
            (if (n < 0) -n else n) shl 24 or if (n < 0) 0 else 0xFFFFFF
        }
        return BitmapShader(Bitmap.createBitmap(px, GRAIN, GRAIN, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    companion object {
        /** How long the layers need to sort themselves, and the rest after a film (s). */
        const val TURN = 1.05f
        const val REST = 1.6f

        /** At this part of the way nothing is left of the old film, … */
        private const val FADED = .34f

        /** … and at this one the new one begins to play. */
        private const val SETS_OFF = .72f
        private const val RISE = 90f

        /** Where in the height of the stage the air is brightest. */
        private const val HORIZON = .46f
        private const val STEP = .2f
        private const val GRAIN = 128

        /** How large a point of a page is in a room of [width] x [height] dp: the way the films were made for, and a little more in a larger room. */
        fun unitOf(width: Float, height: Float): Float {
            val a = width / 384f
            val b = height / 330f
            return .92f * min(a, b).pow(.7f) * max(a, b).pow(.3f)
        }
    }
}

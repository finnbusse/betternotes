package de.finnbusse.betternotes.feature.news.stage

import android.graphics.BitmapShader
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.util.Log
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.Scene
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Plays films on a stage of [width] x [height] px, one after the other. Between two of them, and from the end of one back to its
 * beginning, the layers sort themselves: what is the same thing in both ([Role]) goes from place to place, what is new comes down
 * from above, what is not needed any more rises and is gone. Only pages and whatever else lies on the ground come and go below the
 * others or are pulled aside, so that the ground does not shine through. So a film need not lead back to its beginning.
 */
internal class Show(private val pictures: Pictures, private val width: Float, private val height: Float, private val density: Float) {
    private val unit = unitOf(width / density, height / density) * density
    private var scope = StageScope(pictures)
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
    private val order = IntArray(2 * Frame.MOST)
    private val heights = FloatArray(2 * Frame.MOST)
    private val pose = Pose()
    private val look = View()
    private var life = 0f

    /** Two sheets with different roles that are one and the same on the way: the one of the film before and the one it becomes. */
    private var parted: Role? = null
    private var heir: Role? = null

    /** From this height on all of the old film is pulled aside, by so much; what comes lies below it already. */
    private var pulled = Float.MAX_VALUE
    private var aside = 0f

    /** The layers are on their way. */
    val isTurning: Boolean get() = turning < 1f

    /** What is shown where a film cannot be: a calm picture. */
    @Volatile
    var calm: Scene? = null

    /** The films that failed. They are not tried again. */
    private val broken: MutableSet<Scene> = ConcurrentHashMap.newKeySet()

    /**
     * Every picture of [scene] is painted: a run through it that nobody sees, or only its [Scene.still] moment. On any thread. Says
     * what can be shown now: [scene], or what stands in for it.
     */
    fun prepare(scene: Scene, onlyStill: Boolean = false): Scene {
        var film = scene
        while (true) {
            if (film !in broken && tried(film) { rehearse(film, onlyStill) }) return film
            film = after(film) ?: return bare(scene.mood)
        }
    }

    private fun rehearse(scene: Scene, onlyStill: Boolean) {
        pictures.cloth()
        val nowhere = Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        val rehearsal = StageScope(pictures)
        var at = if (onlyStill) scene.still else 0f
        do {
            rehearsal.open(nowhere, width, height, unit, 0f)
            rehearsal.play(scene.draw, at)
            at += STEP
        } while (!onlyStill && at <= scene.seconds)
    }

    /** What comes when [failed] cannot be shown; null when nothing is left to try. */
    private fun after(failed: Scene): Scene? = calm?.takeIf { it !== failed && it !in broken }

    /**
     * Does [what] and says whether it worked. A film is decoration: whatever goes wrong in it, be it that there is no room for its
     * pictures, must not end the app. So everything is caught here, errors too.
     */
    private inline fun tried(film: Scene?, what: () -> Unit): Boolean = try {
        what()
        true
    } catch (e: Throwable) {
        Log.w("BnNews", "a film cannot be shown", e)
        if (film != null) broken += film
        // twice: whatever is not in use now
        if (e is OutOfMemoryError) repeat(2) { pictures.tidy() }
        false
    }

    /** Shows [scene]: the first one is just there, … */
    fun begin(scene: Scene, at: Float = 0f) {
        this.scene = scene
        t = at
        turning = 1f
        from = null
    }

    /** … and the layers of the one before go over into every other. One that comes while they are on their way waits, and they hurry. */
    fun turnTo(scene: Scene) {
        if (this.scene == null || !attempt { turn(scene) }) begin(scene)
    }

    private fun turn(scene: Scene) {
        val now = this.scene
        next = if (now === scene) null else scene
        if (!isTurning && now != null && now !== scene) leave(now, scene)
    }

    private fun leave(now: Scene, scene: Scene) {
        from = now
        fromT = min(t, now.seconds)
        gather(now, fromT, before)
        gather(scene, 0f, after)
        pair(isBack = scene === now)
        this.scene = scene
        t = 0f
        turning = 0f
        next = null
    }

    /**
     * The sheet the next film begins with is the one of the film before with the same [Role], or another when that lies there already:
     * the page behind the one that was turned becomes the first page again, where it is.
     */
    private fun pair(isBack: Boolean) {
        parted = null
        heir = null
        pulled = Float.MAX_VALUE
        val page = nearest(after, after.view.x, after.view.y)
        if (page >= 0) {
            val pose = after.poses[page]
            val own = before.of(after.roles[page]!!)
            val near = nearest(before, pose.x, pose.y)
            if (near >= 0 && near != own && (own < 0 || before.poses[own].far(pose.x, pose.y) - before.poses[near].far(pose.x, pose.y) > Sheet.WIDTH / 2f)) {
                parted = before.roles[near]
                heir = after.roles[page]
            }
        }
        // A page on top of others, and everything when nothing that lies on the ground stays, goes aside and does not fade: a page
        // through which something dark shines is grey.
        val stays = (0 until before.count).any { before.lies(it) && next(it) >= 0 }
        for (i in 0 until before.count) {
            val goes = if (before.lies(i)) !stays else before.pictures[i] is PaperTemplate && before.poses[i].scale > .5f && next(i) < 0
            if (goes && before.alphas[i] > .01f && before.poses[i].z < pulled + LEVEL) pull(i, isBack)
        }
    }

    /** [i] goes to the left as a page that is turned, or to the right [isBack], until it is beside the stage. */
    private fun pull(i: Int, isBack: Boolean) {
        val pose = before.poses[i]
        val picture = before.pictures[i]
        val half = (if (picture is Picture) picture.width else Sheet.WIDTH) * pose.scale / 2f
        val room = width / unit / 2f + BESIDE
        val way = if (isBack) max(before.view.x, after.view.x) + room - (pose.x - half) else min(before.view.x, after.view.x) - room - (pose.x + half)
        if (pulled == Float.MAX_VALUE || abs(way) > abs(aside)) aside = way
        pulled = min(pulled, pose.z - LEVEL)
    }

    /** The sheet of [frame] with its middle nearest to ([x], [y]), of two at one place the upper one, or -1. */
    private fun nearest(frame: Frame, x: Float, y: Float): Int {
        var best = -1
        for (i in 0 until frame.count) {
            if (frame.pictures[i] !is PaperTemplate || frame.alphas[i] < .99f) continue
            val nearer = if (best < 0) 0f else frame.poses[best].far(x, y) - frame.poses[i].far(x, y)
            if (best < 0 || nearer > 1f || nearer > -1f && frame.poses[i].z > frame.poses[best].z) best = i
        }
        return best
    }

    private fun Pose.far(x: Float, y: Float) = hypot(this.x - x, this.y - y)

    private fun Role.other(): Role = if (this == parted) heir!! else if (this == heir) parted!! else this

    private fun isPulled(i: Int) = before.poses[i].z >= pulled

    /** What the layer [i] of the film before becomes, or -1. */
    private fun next(i: Int): Int = if (isPulled(i)) -1 else after.of(before.roles[i]!!.other())

    /** What the layer [i] of the new film was, or -1. */
    private fun last(i: Int): Int = before.of(after.roles[i]!!.other()).let { if (it >= 0 && isPulled(it)) -1 else it }

    private fun gather(scene: Scene, t: Float, into: Frame) = scope.play(scene.draw, t, into = into)

    /** Time goes on by [dt] s. */
    fun advance(dt: Float) {
        life += dt
        attempt { goOn(dt) }
    }

    private fun goOn(dt: Float) {
        val scene = scene ?: return
        if (isTurning) {
            turning = min(1f, turning + dt / TURN * if (next == null) 1f else HURRY)
            if (turning < 1f) {
                if (turning >= SETS_OFF) t += dt
                return
            }
            from = null
            pictures.tidy()
            next?.let { return leave(scene, it) }
        }
        t += dt
        if (t >= scene.seconds + REST) leave(scene, scene)
    }

    /** Draws the moment, or what can still be drawn when the film fails: a calm picture, the bare sheet, at least the ground. */
    fun draw(canvas: Canvas) {
        if (scene == null) return
        val before = canvas.save()
        while (scene != null) {
            if (attempt { moment(canvas) }) break
            canvas.restoreToCount(before)
            canvas.save()
        }
        if (scene == null) tried(null) { ground(canvas, look) }
        canvas.restoreToCount(before)
    }

    /** Does [what] with the film that is shown. When that fails, something calmer takes its place. */
    private inline fun attempt(what: () -> Unit): Boolean {
        val film = scene ?: return true
        if (tried(film, what)) return true
        // it was left in the middle of a layer
        scope = StageScope(pictures)
        val mood = film.mood
        val other = after(film) ?: bare(mood).takeIf { film.draw !== BARE }
        if (other != null) begin(other, other.still) else scene = null
        return false
    }

    private fun moment(canvas: Canvas) {
        val scene = scene ?: return
        val from = from
        if (from == null || !isTurning) {
            val now = min(t, scene.seconds)
            scope.open(canvas, width, height, unit, life)
            gather(scene, now, after)
            canvas.save()
            scope.hiddenBySheet(after)?.let(canvas::clipOutPath)
            ground(canvas, after.view)
            canvas.restore()
            return scope.play(scene.draw, now)
        }
        val u = ease(turning)
        val fade = part(turning, .04f, FADED)
        scope.open(canvas, width, height, unit, life)
        gather(scene, t, after)
        look.setMixed(before.view, after.view, u)
        ground(canvas, look)
        // From the lowest layer to the highest; where two lie at one height the old one is below.
        var count = 0
        for (i in 0 until before.count) count = sortIn(i, oldHeight(i, u), count)
        for (i in 0 until after.count) count = sortIn(Frame.MOST + i, newHeight(i, u), count)
        for (k in 0 until count) {
            val i = order[k]
            if (i < Frame.MOST) old(from, i, u, fade) else new(from, scene, i - Frame.MOST, u, fade)
        }
    }

    private fun oldHeight(i: Int, u: Float): Float {
        val z = before.poses[i].z
        val partner = next(i)
        return if (isPulled(i)) z + FAR else if (partner >= 0) mix(z, after.poses[partner].z, u) else if (before.lies(i)) z - DEEP * u else z
    }

    private fun newHeight(i: Int, u: Float): Float {
        val z = after.poses[i].z
        val partner = last(i)
        return if (partner >= 0) mix(before.poses[partner].z, z, u) else if (after.lies(i)) z - DEEP * (1f - u) else z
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
        val partner = next(i)
        if (partner >= 0) {
            pose.setMixed(before.poses[i], after.poses[partner], u)
            if (same(before, i, after, partner)) return
            scope.play(from.draw, fromT, i, pose, look, underNew(), 1f - fade)
        } else {
            pose.set(before.poses[i])
            if (isPulled(i)) {
                val way = ease(part(turning, .12f, 1f))
                pose.x += aside * way
                pose.z += RISE * .4f * way
                return scope.play(from.draw, fromT, i, pose, look)
            }
            val lies = before.lies(i)
            if (lies) pose.z -= DEEP * u else {
                pose.z += RISE * u
                pose.y -= RISE * .6f * u
            }
            val left = 1f - if (lies) part(turning, .6f, .95f) else part(turning, 0f, .5f)
            if (left > 0f) scope.play(from.draw, fromT, i, pose, look, left, left)
        }
    }

    /** How much is left of an old picture the new one comes over: when that is all there, its shadow goes too. */
    private fun underNew(): Float = 1f - part(turning, FADED, FADED + .3f)

    private fun new(from: Scene, scene: Scene, i: Int, u: Float, fade: Float) {
        val partner = last(i)
        if (partner >= 0) {
            pose.setMixed(before.poses[partner], after.poses[i], u)
            if (same(before, partner, after, i)) {
                // it stays: only what is drawn on it goes over, and the light of the lamp over that
                scope.play(scene.draw, t, i, pose, look, 1f, 0f, lampFade = 0f)
                scope.play(from.draw, fromT, partner, pose, look, 0f, 1f - fade, lampFade = 0f)
                scope.play(scene.draw, t, i, pose, look, 0f, fade, lampFade = 1f)
            } else {
                scope.play(scene.draw, t, i, pose, look, fade, fade)
            }
        } else {
            pose.set(after.poses[i])
            val isUnder = pulled < Float.MAX_VALUE
            if (after.lies(i)) pose.z -= DEEP * (1f - u) else if (!isUnder) pose.z += RISE * (1f - u)
            val come = if (isUnder) part(turning, 0f, .2f) else if (after.lies(i)) part(turning, 0f, .3f) else part(turning, .3f, .85f)
            if (come > 0f) scope.play(scene.draw, t, i, pose, look, come, come)
        }
    }

    private fun same(a: Frame, i: Int, b: Frame, k: Int) = a.pictures[i] != null && a.pictures[i] === b.pictures[k] && a.kinds[i] == b.kinds[k] && a.alphas[i] > .99f && b.alphas[k] > .99f

    private fun ease(u: Float): Float = u * u * u * (u * (u * 6f - 15f) + 10f)

    // ------------------------------------------------------------------ the air

    /** What lies behind the layers for the camera at [view]. */
    private fun ground(canvas: Canvas, view: View) {
        pictures.cloth().draw(canvas, width, height, view.x / FAR, view.y / FAR, life)
        // a grain so fine that one feels it rather than sees it; it also hides the steps of dark gradients
        if (grain.shader == null) grain.shader = grainShader()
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
        /** A sheet of squared paper and nothing else. */
        private val BARE: StageScope.(Float) -> Unit = {
            camera(FROM)
            sheet(PaperTemplate.GRID)
        }
        private val FROM = Shot(0f, 0f, y = -20f, zoom = 1.3f, tilt = 42f, turn = -8f)

        private fun bare(mood: Mood) = Scene(mood, seconds = 6f, still = 0f, BARE)

        /** How long the layers need to sort themselves, and the rest after a film (s). */
        const val TURN = 1.05f
        const val REST = 1.6f

        /** At this part of the way nothing is left of the old film, … */
        private const val FADED = .34f

        /** … and at this one the new one begins to play. */
        private const val SETS_OFF = .72f

        /** So much faster they go when the next film waits. */
        private const val HURRY = 2.2f
        private const val RISE = 90f

        /** What lies on the ground does not come from above: it is there early, so far below the other sheets. */
        private const val DEEP = 14f

        /** What is no higher than this above another layer lies beside it, and not on it. */
        const val LEVEL = .05f

        /** So far beside the stage nothing of a page is seen, however the camera is turned. */
        private const val BESIDE = 140f

        /** So far the camera goes until the ground has moved as far as it can. */
        private const val FAR = 420f
        private const val STEP = .2f
        private const val GRAIN = 128

        /** How large a point of a page is in a room of [width] x [height] dp: the way the films were made for, and a little more in a larger room. */
        fun unitOf(width: Float, height: Float): Float {
            val a = width / 384f
            val b = height / 330f
            return .92f * min(a, b).pow(.85f) * max(a, b).pow(.15f)
        }
    }
}

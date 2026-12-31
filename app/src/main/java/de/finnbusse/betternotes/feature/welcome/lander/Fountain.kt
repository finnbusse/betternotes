package de.finnbusse.betternotes.feature.welcome.lander

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import de.finnbusse.betternotes.feature.editor.canvas.SpringAxis
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.StageColors
import de.finnbusse.betternotes.feature.welcome.ink.InkWell
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The [things] that come out of the drop, fly to their places and float there. They follow a finger that takes one, make room for it,
 * and can be thrown. Lengths are those of the [ink].
 */
internal class Fountain(private val ink: InkWell, private val things: List<Thing>) {
    /** How a thing looks in the light and in the size of this window. */
    private class Look(val picture: Bitmap, val shadow: Bitmap, val scale: Float)

    /** One thing on its way. */
    private inner class Flying(val thing: Thing, var look: Look, number: Int) {
        val x = SpringAxis(26f, .55f)
        val y = SpringAxis(26f, .55f)
        val size = SpringAxis(60f, .62f)
        val turn = SpringAxis(22f, .45f)
        val reach get() = max(thing.width, thing.height) / 2f * look.scale / ink.unit
        val begins = .05f + number * .075f
        val phase = number * 2.4f
        val depth = .5f + .5f * ((number * 7) % 5) / 4f
        var homeX = 0f
        var homeY = 0f
    }

    private var flying: List<Flying> = emptyList()

    /** What has been painted since the things got their places. */
    private var painted: List<Look>? = null
    private var time = -1f
    private var held: Flying? = null
    private var gone = false
    private val matrix = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    val isOut: Boolean get() = time >= 0f

    /** Paints what fits into the room above the words, [scale] px per dp of a thing. Not on the main thread; [spread] takes it from there. */
    fun prepare(context: Context, colors: StageColors, scale: Float, count: Int) {
        painted = things.take(count).map { thing ->
            val edge = 3
            val w = ceil(thing.width * scale).toInt() + 2 * edge
            val h = ceil(thing.height * scale).toInt() + 2 * edge
            val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(picture)
            canvas.translate(w / 2f, h / 2f)
            canvas.scale(scale, scale)
            thing.paint(Painter(canvas, colors, context))
            Look(picture, shadowOf(picture, scale), scale)
        }
    }

    /** Its soft shadow, in a quarter of the size. */
    private fun shadowOf(picture: Bitmap, scale: Float): Bitmap {
        val room = 14f * scale
        val small = Bitmap.createBitmap(((picture.width + 2 * room) / SOFT).toInt() + 1, ((picture.height + 2 * room) / SOFT).toInt() + 1, Bitmap.Config.ALPHA_8)
        val canvas = Canvas(small)
        canvas.scale(1f / SOFT, 1f / SOFT)
        val shape = picture.extractAlpha()
        canvas.drawBitmap(shape, room, room, Paint(Paint.FILTER_BITMAP_FLAG).apply { maskFilter = BlurMaskFilter(7f * scale, BlurMaskFilter.Blur.NORMAL) })
        shape.recycle()
        return small
    }

    /**
     * Gives every thing its place in the room between [top] and [bottom]: spread as if somebody had laid them there, none over another
     * where there is room. Those that are out already only change their looks, and glide there from where they are; what is new
     * among them comes out of the drop.
     */
    fun spread(top: Float, bottom: Float) {
        painted?.let { looks ->
            flying = looks.mapIndexed { i, look -> flying.getOrNull(i)?.also { it.look = look } ?: Flying(things[i], look, i) }
            painted = null
        }
        val wide = min(ink.halfWide * .95f, 1.70f)
        val chance = Random(5)
        val high = (bottom - top).coerceAtLeast(.1f)
        // As the seeds in a sunflower, stretched over the room: that is even without being a pattern.
        flying.forEachIndexed { i, it ->
            val far = sqrt((i + .6f) / flying.size)
            val turn = i * 2.39996f + 2.6f
            it.homeX = cos(turn) * far * wide + (chance.nextFloat() - .5f) * .08f
            it.homeY = (top + bottom) / 2f + sin(turn) * far * high * .56f + (chance.nextFloat() - .5f) * .08f
        }
        repeat(160) {
            for (a in flying) {
                for (b in flying) if (a !== b) {
                    val dx = a.homeX - b.homeX
                    val dy = a.homeY - b.homeY
                    val d = hypot(dx, dy).coerceAtLeast(1e-3f)
                    val near = (a.reach + b.reach) * .94f - d
                    if (near > 0f) {
                        a.homeX += dx / d * near * .24f
                        a.homeY += dy / d * near * .24f
                    }
                }
                a.homeX = a.homeX.coerceIn(min(a.reach * .95f - wide, 0f), max(wide - a.reach * .95f, 0f))
                a.homeY = a.homeY.coerceIn(top + a.reach * .85f, max(bottom - a.reach * 1.06f, top + a.reach * .85f))
            }
        }
        for (it in flying) if (it !== held) {
            it.x.target = it.homeX
            it.y.target = it.homeY
        }
        ink.wake()
    }

    /** They come out of the drop. */
    fun begin() {
        if (time >= 0f) return
        time = 0f
        gone = false
        flying.forEachIndexed { i, it ->
            it.x.snapTo(ink.dropX)
            it.y.snapTo(ink.dropY)
            it.size.snapTo(0f)
            it.turn.snapTo(it.thing.turn + if (i % 2 == 0) 80f else -80f)
        }
        ink.wake()
    }

    /** They lie at their places at once. */
    fun showStill() {
        time = 100f
        gone = false
        for (it in flying) {
            it.x.snapTo(it.homeX)
            it.y.snapTo(it.homeY)
            it.size.snapTo(1f)
            it.turn.snapTo(it.thing.turn)
        }
    }

    /** They fall back into the ink that rises. */
    fun end() {
        gone = true
    }

    fun advance(dt: Float): Boolean {
        if (time < 0f) return false
        time += dt
        for (it in flying) {
            if (time < it.begins) continue
            if (it.size.target == 0f && !gone) {
                // thrown out upwards, each a little to its own side
                it.x.snapTo(ink.dropX)
                it.y.snapTo(ink.dropY)
                it.x.target = it.homeX
                it.y.target = it.homeY
                it.x.velocity = (it.homeX - ink.dropX) * 1.2f
                it.y.velocity = -2.6f
                it.size.target = 1f
                it.turn.target = it.thing.turn
            }
            it.x.step(dt, 0f, 0f)
            it.y.step(dt, 0f, 0f)
            it.size.step(dt, 0f, 0f)
            it.turn.step(dt, 0f, 0f)
        }
        return true
    }

    /** The finger is down at ([x], [y]): it takes the thing that lies there. */
    fun down(x: Float, y: Float): Boolean {
        val at = flying.lastOrNull { it.size.value > .6f && hypot(it.x.value - x, it.y.value - y) < max(it.reach * .85f, .09f) } ?: return false
        held = at
        at.x.stiffness = 420f
        at.y.stiffness = 420f
        at.x.dampingRatio = .8f
        at.y.dampingRatio = .8f
        at.size.target = 1.14f
        move(x, y)
        return true
    }

    fun move(x: Float, y: Float) {
        val at = held ?: return
        at.x.target = x
        at.y.target = y
        at.turn.target = at.thing.turn + (at.x.velocity * 7f).coerceIn(-24f, 24f)
        // the others make room
        for (it in flying) if (it !== at) {
            val dx = it.x.value - at.x.value
            val dy = it.y.value - at.y.value
            val d = hypot(dx, dy).coerceAtLeast(1e-3f)
            val near = it.reach + at.reach - d
            if (near > 0f) {
                it.x.velocity += dx / d * near * 2.2f
                it.y.velocity += dy / d * near * 2.2f
            }
        }
        ink.wake()
    }

    fun up() {
        val at = held ?: return
        held = null
        at.x.stiffness = 26f
        at.y.stiffness = 26f
        at.x.dampingRatio = .55f
        at.y.dampingRatio = .55f
        at.x.target = at.homeX
        at.y.target = at.homeY
        at.size.target = 1f
        at.turn.target = at.thing.turn
        ink.wake()
    }

    /** Draws them in px, the origin in the middle of the window. */
    fun draw(canvas: Canvas, shade: Int) {
        if (time < 0f) return
        for (it in flying) {
            val s = it.size.value
            if (s <= .02f) continue
            val bob = if (ink.swell > 0f) ink.swell * .011f else 0f
            val px = (it.x.value + ink.sway * it.depth * .22f + sin(ink.time * .9f + it.phase) * bob) * ink.unit
            val py = (it.y.value + cos(ink.time * 1.1f + it.phase * 1.7f) * bob) * ink.unit
            val turn = it.turn.value + sin(ink.time * .7f + it.phase) * bob * 160f
            if (abs(px) > ink.halfWide * ink.unit * 1.6f) continue
            val held = it === held
            paint.color = shade
            paint.alpha = ((if (held) 84 else 62) * min(s, 1f)).toInt()
            matrix.setTranslate(-it.look.shadow.width / 2f, -it.look.shadow.height / 2f)
            matrix.postScale(s * SOFT, s * SOFT)
            matrix.postRotate(turn)
            matrix.postTranslate(px, py + (if (held) 14f else 7f) * it.look.scale)
            canvas.drawBitmap(it.look.shadow, matrix, paint)
            paint.color = -0x1
            matrix.setTranslate(-it.look.picture.width / 2f, -it.look.picture.height / 2f)
            matrix.postScale(s, s)
            matrix.postRotate(turn)
            matrix.postTranslate(px, py)
            canvas.drawBitmap(it.look.picture, matrix, paint)
        }
    }

    private companion object {
        const val SOFT = 4f
    }
}

package de.finnbusse.betternotes.feature.news

import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.feature.news.stage.Books
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Painter
import de.finnbusse.betternotes.feature.news.stage.Pencil
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Role
import de.finnbusse.betternotes.feature.news.stage.Sheet
import de.finnbusse.betternotes.feature.news.stage.Shelf
import de.finnbusse.betternotes.feature.news.stage.Shot
import de.finnbusse.betternotes.feature.news.stage.Writing
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The films of version 1.6. */
internal val films16: Map<String, () -> Scene> = mapOf(
    "willkommen" to ::welcome,
)

/**
 * A drop of ink falls on an empty page and runs to its edges: that is the cover of a notebook, and a name is written on its label. Then
 * it lies down among the others in the library, and the ink runs back until only the spine is left of it. The page that rises from
 * there when the film begins again is the empty one.
 */
private fun welcome(): Scene {
    val shelf = Shelf.shelf(R.string.library_nav_notes, listOf(Books.biology, null, Books.physics, Books.history, Books.english, Books.chemistry))
    val title = Picture(Shelf.WIDE, 24f, shadow = false) { text(string(R.string.welcome_first_notebook), -Shelf.WIDE / 2f + 2f, 0f, 14.5f, weight = 600) }
    val page = Picture(W, H, CORNER, near = 1f) { paper(0f, 0f, W - 2f, H - 2f, CORNER) }
    val name = Prop { signature() }
    val shade = Picture(2 * DROP, 2 * DROP, DROP) {}
    val drop = Picture(2 * DROP + 4f, 2 * DROP + 4f, shadow = false, near = 1.8f) { drop() }
    val sheen = Picture(300f, 300f, shadow = false, near = .3f) {
        paint.shader = RadialGradient(0f, 0f, 150f, intArrayOf(-0x1, 0x70FFFFFF, 0xFFFFFF), floatArrayOf(0f, .4f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(0f, 0f, 150f, paint)
        paint.shader = null
    }

    val frame = Pencil.frame(0f, 0f, W, H, CORNER, 240)
    val spine = FloatArray(frame.size) { if (it % 2 == 0) min(frame[it], -W / 2f + SPINE) else frame[it] }
    val cover = FloatArray(frame.size)
    val spill = Spill(frame)

    val home = 1
    val shots = arrayOf(
        Shot(0f, 0f, x = 8f, y = -30f, z = 70f, zoom = 1.32f, tilt = TILT, turn = TURNED),
        Shot(.4f, .8f, x = 6f, y = -18f, z = 46f, zoom = 1.42f, tilt = TILT, turn = TURNED),
        Shot(.98f, 1.6f, x = 8f, y = Shelf.y(home) - 2f, z = 60f, zoom = 1f, tilt = 34f, turn = 4f),
        Shot(4.1f, 1.7f, x = -8f, y = Shelf.y(home) + 20f, zoom = .95f, tilt = 34f, turn = -3f),
    )
    return Scene(Mood.NIGHT, 6.2f, 3.95f) { t ->
        camera(t, shots)
        val far = soft(t, .97f, 2.3f)
        val lies = soft(t, 4.3f, 5.15f)
        val back = soft(t, 4.8f, 5.7f)
        layer(Role.TOOLS, shelf, z = 0f) { picture(title, Shelf.x(home), Shelf.y(home) + Shelf.HIGH / 2f + 18f, alpha = soft(t, 5.2f, 5.6f)) }

        val scale = mix(mix(1f, HELD, far), Shelf.SMALL, lies)
        val y = mix(0f, Shelf.y(home), far)
        val z = mix(HIGH, 3f, lies) + 16f * sin(PI.toFloat() * lies)
        val turn = -5f * far * (1f - lies)
        // the cover is what it is once the ink has come to the edges
        val bound = soft(t, 2f, 2.5f) * (1f - part(back, 0f, .3f))
        if (bound > 0f) layer(Role.PAGE_2, page, 6f * scale * bound, y + 9f * scale * bound, z - 4f * bound, scale, turn) { evening(W, H, CORNER, 1f - lies) }
        layer(Role.PAGE, page, 0f, y, z, scale, turn) {
            for (i in 0 until LINES) line(-W / 2f + 1f, FIRST + APART * i, W / 2f - 1f, FIRST + APART * i, .9f, mood.ruling, mix(.42f, .2f, lies))
            val since = t - LANDS
            if (since > 0f && back < 1f) {
                if (back > 0f) {
                    recede(cover, frame, back)
                    area(cover, mood.ink)
                } else {
                    spill.run(this, since, mood.ink, mood.pale)
                    if (bound < 1f) picture(sheen, IMPACT_X - 46f - 70f * since, IMPACT_Y - 62f - 120f * since, .5f + 1.5f * since, alpha = .34f * part(since, .06f, .3f) * (1f - soft(t, 1.7f, 2.4f)))
                }
                if (bound > 0f) {
                    picture(sheen, -W * .16f, -H * .26f, 2.1f, alpha = .13f * bound)
                    area(spine, mood.night, .30f * bound)
                    line(-W / 2f + SPINE, -H / 2f + 1f, -W / 2f + SPINE, H / 2f - 1f, 2f, mood.pale, .35f * bound)
                    rect(W / 2f - 58f, 0f, 13f, H, 0f, mood.night, .38f * bound)
                    trace(frame, 1f, 2f, mood.pale, .5f * bound, closed = true)
                }
                val opens = spring(t - 2.15f, .6f, .8f)
                if (opens > 0f && back < .95f) rect(LABEL_X, LABEL_Y, LABEL * opens, LABEL_HIGH * mix(.3f, 1f, opens), 24f, -0x1, part(opens, 0f, .2f))
            }
            if (back > 0f) area(spine, mood.ink, back)
            write(name, written(t))
            evening(W, H, CORNER, 1f - lies)
        }

        // the drop hangs there, falls and is gone in what it has become
        val since = t - LANDS
        val falls = part(t, .5f, LANDS)
        val down = falls * falls
        if (since < SINKS) {
            val flat = part(since, 0f, SINKS)
            val long = .16f * down * (1f - flat)
            layer(
                Role.CHIP, shade, IMPACT_X, IMPACT_Y, HIGH + mix(HANGS + 5f * sin(2.4f * t), DROP * .7f, down) * (1f - .7f * flat), turn = -TURNED, alpha = 1f - flat,
            ) { stretched(1f - long * .6f + .7f * flat, (1f + long - .5f * flat) / cos(TILT * RAD)) { picture(drop) } }
        }

        val tip = tip(name, written(t))
        val c = cos(turn * RAD) * scale
        val s = sin(turn * RAD) * scale
        pen(tip[0] * c - tip[1] * s, y + tip[0] * s + tip[1] * c, tip[2] * scale, here = spring(t - 2.3f, .7f) - soft(t, 3.95f, 4.55f), sway = 5f * t, on = z)
    }
}

/** How far the name is written. */
private fun written(t: Float) = mix(part(t, 2.85f, 3.95f), soft(t, 2.85f, 3.95f), .5f)

/** The ink that runs over a page from where the drop fell, to its edge that goes along [frame] and no further. */
private class Spill(private val frame: FloatArray) {
    private val edge = FloatArray(ROUND) { i -> reach(cos(2f * PI.toFloat() * i / ROUND), sin(2f * PI.toFloat() * i / ROUND)) }
    private val most = edge.max()
    private val ink = FloatArray(2 * ROUND)
    private val rim = FloatArray(2 * ROUND)

    /** How far it is from the drop to the edge of the page in the direction ([c], [s]). */
    private fun reach(c: Float, s: Float): Float {
        for (i in 0 until frame.size / 2 - 1) {
            val ax = frame[2 * i] - IMPACT_X
            val ay = frame[2 * i + 1] - IMPACT_Y
            val dx = frame[2 * i + 2] - IMPACT_X - ax
            val dy = frame[2 * i + 3] - IMPACT_Y - ay
            val across = c * dy - s * dx
            if (abs(across) < 1e-6f) continue
            val far = (ax * dy - ay * dx) / across
            val at = (ax * s - ay * c) / across
            if (far > 0f && at in -.001f..1.001f) return far
        }
        return 0f
    }

    /** Draws what the ink covers [since] the drop landed, its bright edge, and the rings that go out over it. */
    fun run(on: Pencil, since: Float, color: Int, pale: Int) {
        val u = part(since, 0f, RUNS)
        // fast when it lands, then calmer
        val far = mix(DROP * .4f, 1.16f * most, 1f - (1f - u) * sqrt(1f - u))
        for (i in 0 until BLOTS) {
            val at = spring(since - .04f - .02f * i, .3f, .8f)
            if (at > 0f && u < 1f) on.disc(IMPACT_X + BLOT_X[i], IMPACT_Y + BLOT_Y[i], BLOT_R[i] * at, color)
        }
        if (u < 1f) {
            line(ink, far, since)
            on.area(ink, color)
            line(rim, far - 5f, since, 5f)
            on.trace(rim, 1f, 2.6f, pale, .5f * (1f - part(u, .7f, 1f)), closed = true)
        } else {
            on.area(frame, color)
        }
        for (i in 0 until 3) {
            val w = part(since, .1f + .2f * i, 1.1f + .2f * i)
            if (w <= 0f || w >= 1f) continue
            val radius = 12f + 250f * w * (2f - w)
            val left = (1f - w) * (1f - w) * part(w, 0f, .1f)
            on.ring(IMPACT_X, IMPACT_Y, radius, 3.4f * (1f - w) + 1.6f, pale, .46f * left)
            on.ring(IMPACT_X, IMPACT_Y, radius + 4f, 4f * (1f - w) + 2f, NIGHT, .18f * left)
        }
    }

    /** The edge of the ink [far] from where the drop fell, [within] the edge of the page. It is no circle: it runs. */
    private fun line(points: FloatArray, far: Float, since: Float, within: Float = 0f) {
        for (i in 0 until ROUND) {
            val w = 2f * PI.toFloat() * i / ROUND
            val runs = .055f * sin(2f * w + .6f) + .04f * sin(3f * w + 1.9f + .5f * since) + .022f * sin(5f * w + 4f - since)
            val r = min(far * (1f + runs), edge[i] - within)
            points[2 * i] = IMPACT_X + r * cos(w)
            points[2 * i + 1] = IMPACT_Y + r * sin(w)
        }
    }
}

/** The cover when the ink has run back to the spine by [back]: its edge is a wave that comes to rest there. */
private fun recede(points: FloatArray, frame: FloatArray, back: Float) {
    val edge = mix(W / 2f + 60f, -W / 2f + SPINE, back)
    for (i in 0 until frame.size / 2) {
        val y = frame[2 * i + 1]
        val wave = (26f * sin(y * .0105f + 1f + 3f * back) + 12f * sin(y * .023f + 5f * back)) * (1f - back)
        points[2 * i] = min(frame[2 * i], edge + wave)
        points[2 * i + 1] = y
    }
}

/** What stands on the label: the name somebody has given the app, or the first of its words, or [other] where the hand cannot write that. */
internal fun labelFor(name: String, other: String): String {
    val own = name.trim()
    return sequenceOf(own, own.substringBefore(' ')).firstOrNull { it.length in 1..LONGEST && Writing.knows(it) } ?: other
}

/** The writing on the label, as large as it has room for. */
private fun Painter.signature(): Writing {
    val words = labelFor(context.appContainer.settings.settings.value.displayName, string(R.string.welcome_first_notebook))
    val size = min(LARGEST, LARGEST * (LABEL - 70f) / Writing(words, 0f, 0f, LARGEST).end)
    return Writing(words, LABEL_X - Writing(words, 0f, 0f, size).end / 2f, LABEL_Y + size * .24f, size, Pencil.COLOURED)
}

/** A drop of ink: nearly black where it is deep, and its colour where the light comes out of it again. */
private fun Painter.drop() {
    val light = colors.light
    fun a(color: Int, alpha: Int) = color and 0xFFFFFF or (alpha shl 24)
    paint.style = Paint.Style.FILL
    paint.shader = RadialGradient(0f, -DROP * .28f, DROP * 1.34f, intArrayOf(light.night, light.ink, light.pale), floatArrayOf(.12f, .74f, 1f), Shader.TileMode.CLAMP)
    canvas.drawCircle(0f, 0f, DROP, paint)
    paint.shader = RadialGradient(-DROP * .32f, -DROP * .5f, DROP * .42f, intArrayOf(a(-0x1, 235), a(-0x1, 120), a(-0x1, 0)), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
    canvas.drawOval(-DROP * .70f, -DROP * .78f, DROP * .10f, -DROP * .22f, paint)
    paint.shader = null
}

private const val W = Sheet.WIDTH
private const val H = Sheet.HEIGHT
private const val RAD = PI.toFloat() / 180f

/** As round as a card of the library when it lies there, and with such a spine. */
private const val CORNER = 13f / Shelf.SMALL
private const val SPINE = 7f / Shelf.SMALL

/** The lines of the page: the third of them carries the name. */
private const val APART = 25.5f
private const val FIRST = -Sheet.HEIGHT / 2f + 70f
private const val LINES = 30

/** The page lies so high above the library, … */
private const val HIGH = 46f

/** … and the notebook is so large while a name is written on it. */
private const val HELD = .5f

private const val DROP = 27f

/** So high the drop hangs above the page, where and when (s) it lands, and how long it is seen after that. */
private const val HANGS = 118f
private const val IMPACT_X = 6f
private const val IMPACT_Y = -14f
private const val LANDS = .95f
private const val SINKS = .14f

/** So long the ink runs until it is everywhere (s), and the points round its edge. */
private const val RUNS = 1.1f
private const val ROUND = 240
private const val NIGHT = 0xFF05081C.toInt()
private const val TILT = 36f
private const val TURNED = -6f

/** What splashes away from the drop. */
private const val BLOTS = 5
private val BLOT_X = floatArrayOf(-74f, 66f, 92f, -46f, 24f)
private val BLOT_Y = floatArrayOf(-30f, -52f, 34f, 62f, 84f)
private val BLOT_R = floatArrayOf(5f, 3.6f, 4.6f, 3.2f, 4f)

private const val LABEL = 390f
private const val LABEL_HIGH = 176f
private const val LABEL_X = 4f
private const val LABEL_Y = -196f
private const val LARGEST = 150f
private const val LONGEST = 14

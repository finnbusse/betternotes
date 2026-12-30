package de.finnbusse.betternotes.feature.news.tryout

import androidx.annotation.StringRes
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.stage.Prop
import de.finnbusse.betternotes.feature.news.stage.Writing
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.zigzag
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A word on a line: whoever scribbles over it has erased it. Then the next word writes itself, to be scribbled over. */
internal class Scribbling : Trial() {
    override val seconds = 5.6f
    override val still = 2.35f

    private val words = listOf(R.string.film_nucleus, R.string.film_sugar_word, R.string.film_moon).map { Written(large(it)) }
    private var at = 0

    /** How far the word is written; how long ago (s) it was erased, or a negative number while it is there. */
    private var written = 1f
    private var gone = THERE

    private val ink = Ink()
    private var isDrawing = false
    private var isEnough = false
    private var fades = 0f
    private var dim = 0f
    private val point = FloatArray(3)

    /** What flies away: where each spark begins. */
    private val dust = FloatArray(2 * DUST)
    private var path = FloatArray(4)

    private val word get() = words[at]
    private val length get() = word.writing.end
    private val baseline = 16f

    override fun prepare(glow: Glow) {
        words.forEach { it.prepare(glow) }
        path = zigzag(-words[0].writing.end / 2f - 6f, words[0].writing.end / 2f + 6f, MIDDLE, 2.1f)
    }

    override fun hand(t: Float, hand: Hand) {
        val u = part(t, 1.0f, 2.35f) * (path.size / 2 - 1)
        val i = u.toInt().coerceAtMost(path.size / 2 - 2)
        hand.at(t, 1.0f, 2.45f, path[2 * i] + (path[2 * i + 2] - path[2 * i]) * (u - i), path[2 * i + 1] + (path[2 * i + 3] - path[2 * i + 1]) * (u - i))
    }

    override fun isMine(x: Float, y: Float) = abs(x) < length / 2f + 34f && abs(y - MIDDLE) < 52f

    override fun begin() {
        ink.clear()
        fades = 0f
        if (gone >= 0f || at != 0) next(0)
    }

    private fun next(to: Int) {
        at = to
        written = 0f
        gone = THERE
        dim = 0f
    }

    override fun down(x: Float, y: Float) {
        // a word that is still being written is there at once
        if (gone >= 0f) next((at + 1) % words.size)
        written = 1f
        ink.clear()
        ink.add(x, y)
        fades = 0f
        isDrawing = true
        isEnough = false
    }

    override fun move(x: Float, y: Float) {
        if (!isDrawing) return
        ink.add(x, y)
        if (!isEnough && isScribble(ink, length)) {
            isEnough = true
            onCatch()
        }
    }

    override fun up() {
        if (!isDrawing) return
        if (!isEnough) return cancel()
        isDrawing = false
        gone = 0f
        for (i in 0 until DUST) {
            // most of it comes from the word, some from the scribble
            if (i % 4 == 3) {
                val k = (ink.count - 1) * i / DUST
                dust[2 * i] = ink.points[2 * k]
                dust[2 * i + 1] = ink.points[2 * k + 1]
            } else {
                word.writing.tip((i + .5f) / DUST, point)
                dust[2 * i] = point[0] - length / 2f
                dust[2 * i + 1] = point[1] + baseline
            }
        }
        onCatch()
    }

    override fun cancel() {
        if (!isDrawing) return
        isDrawing = false
        isEnough = false
        fades = 1f
    }

    override fun advance(dt: Float): Boolean {
        if (fades > 0f) fades = (fades - dt * 2.4f).coerceAtLeast(0f)
        dim += ((if (isEnough && isDrawing) 1f else 0f) - dim) * (dt * 10f).coerceAtMost(1f)
        if (gone >= 0f) {
            gone += dt
            if (gone > FLIES) next((at + 1) % words.size)
            return true
        }
        if (written < 1f) {
            written = (written + dt / WRITES).coerceAtMost(1f)
            return true
        }
        return isDrawing || fades > 0f || dim > .01f
    }

    override fun draw(glow: Glow) = with(glow) {
        // ruled paper: the word stands on one of its lines
        for (i in -6..6) pencil.line(-halfWide, baseline + 5f + i * RULED, halfWide, baseline + 5f + i * RULED, 1f, pale, if (i == 0) .34f else .20f)
        val x = -length / 2f
        val left = if (gone < 0f) 1f else 1f - soft(gone, 0f, .28f)
        word.draw(this, x, baseline, written, left * (1f - .5f * dim))
        if (written < 1f) {
            word.writing.tip(written, point)
            spark(point[0] + x, point[1] + baseline, 40f, .8f)
        }
        val scribble = if (isDrawing) 1f else if (fades > 0f) soft(fades, 0f, 1f) else if (gone in 0f..1f) left else 0f
        if (scribble > 0f && ink.count > 0) {
            light(ink.points, ink.count, width = 3f, power = scribble)
            if (isDrawing) spark(ink.points[2 * ink.count - 2], ink.points[2 * ink.count - 1], 46f, .85f)
        }
        if (gone >= 0f) fly(this)
    }

    /** The word goes up in sparks. */
    private fun fly(glow: Glow) {
        val u = part(gone, 0f, FLIES * .8f)
        if (u >= 1f) return
        val far = 1f - (1f - u) * (1f - u)
        for (i in 0 until DUST) {
            val turn = i * 2.39996f
            val own = .45f + .55f * ((i * 37) % 23) / 22f
            val x = dust[2 * i] + far * own * (26f * cos(turn) + 14f * sin(PI.toFloat() * u + turn))
            val y = dust[2 * i + 1] + far * own * (20f * sin(turn) - 58f)
            val seen = (1f - u) * soft(u, 0f, .08f) * own
            glow.spark(x, y, (20f - 10f * u) * own, .8f * seen)
            glow.pencil.disc(x, y, 2.3f * own * (1f - .6f * u), -0x1, seen)
        }
    }

    companion object {
        private const val THERE = -1f
        private const val RULED = 46f

        /** The middle of the small letters. */
        private const val MIDDLE = 2f
        private const val DUST = 84
        private const val FLIES = 1.5f
        private const val WRITES = 1.25f

        /** A word as large as there is room for on a phone. */
        private fun large(@StringRes text: Int): Prop<Writing> = Prop {
            val words = string(text)
            val size = 72f
            Writing(words, 0f, 0f, min(size, size * 262f / Writing(words, 0f, 0f, size).end))
        }

        /** [ink] goes to and fro often enough, over enough of a word that is [wide] and lies round the middle. */
        fun isScribble(ink: Ink, wide: Float): Boolean {
            var turns = 0
            var way = 0
            var far = ink.points[0]
            var left = far
            var right = far
            // both ways count: from side to side as well as up and down
            var upDown = 0
            var wayUp = 0
            var high = ink.points[1]
            for (i in 1 until ink.count) {
                val x = ink.points[2 * i]
                val y = ink.points[2 * i + 1]
                left = min(left, x)
                right = max(right, x)
                val to = if (x > far + TURN) 1 else if (x < far - TURN) -1 else 0
                if (to != 0 && to != way) turns++
                if (to != 0) way = to
                if (to != 0 || way == 1 && x > far || way == -1 && x < far) far = x
                val up = if (y > high + TURN) 1 else if (y < high - TURN) -1 else 0
                if (up != 0 && up != wayUp) upDown++
                if (up != 0) wayUp = up
                if (up != 0 || wayUp == 1 && y > high || wayUp == -1 && y < high) high = y
            }
            val covered = min(right, wide / 2f) - max(left, -wide / 2f)
            return max(turns, upDown) >= 5 && covered > .45f * wide
        }

        private const val TURN = 9f
    }
}

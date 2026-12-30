package de.finnbusse.betternotes.feature.news.tryout

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import com.materialkolor.ktx.toColor
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.feature.news.stage.Picture
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/** Paper that fills the picture: a tap on a colour lets it run over the page, and at a crossing one pulls the squares larger. */
internal class Papering : Trial() {
    override val seconds = 4.6f
    override val still = 4.5f

    /** The tone that is chosen, the one that is still there round it, and how long ago (s) it was tapped. */
    var chosen = FIRST
        private set
    private var before = FIRST
    private var since = 9f

    /** How far the lines are apart (mm) where the finger is, and what is seen of it. */
    private var apart = FIRST_MM
    private var lag = 0f

    /** The distance that stands in the label: it goes in steps, as in the app. */
    val distance: Float get() = Math.round(apart * 2f) / 2f
    private var isHeld = false
    private var isChoosing = false
    private var grabX = 0f
    private var grabY = 0f
    private var held = 0f

    private val words = Words()
    private val round = Path()
    private val deep = IntArray(TONES.size)
    private val ruling = IntArray(TONES.size)
    private val bar = Picture(BAR + 4f, 58f, 28f, shadow = false) { surface(BAR, 56f, 28f) }
    private val under = Picture(BAR + 80f, 140f, near = .4f, shadow = false) {
        paint.style = Paint.Style.FILL
        paint.color = 0x66060816
        paint.maskFilter = BlurMaskFilter(17f, BlurMaskFilter.Blur.NORMAL)
        canvas.drawRoundRect(-BAR / 2f, -28f, BAR / 2f, 28f, 28f, 28f, paint)
        paint.maskFilter = null
    }

    private val left get() = -halfWide + 36f
    private val top get() = -halfHigh + 14f
    private val barY get() = halfHigh - 44f

    override fun prepare(glow: Glow) {
        for (i in TONES.indices) {
            // the evening of the films falls over every paper, and each keeps some of its own colour in the shade
            val own = deepOf(TONES[i])
            deep[i] = if (PaperColors.isDark(TONES[i])) own else Glow.blend(own, glow.pictures.colors.light.dusk, if (TONES[i] == PaperColors.IVORY) .16f else .38f)
            ruling[i] = if (PaperColors.isDark(TONES[i])) glow.pale else Glow.blend(own, glow.pictures.colors.light.ruling, .6f)
        }
        glow.pictures[bar]
        glow.pictures[under]
    }

    private fun handleX(mm: Float) = left + ACROSS * mm * MM
    private fun handleY(mm: Float) = top + DOWN * mm * MM
    private fun dot(i: Int) = (i - (TONES.size - 1) / 2f) * STEP

    override fun hand(t: Float, hand: Hand) {
        val way = soft(t, 1.15f, 1.85f)
        val mm = mix(FIRST_MM, 7.5f, soft(t, 2.1f, 3.0f))
        hand.x = mix(dot(SHOWN), handleX(mm), way)
        hand.y = mix(barY, handleY(mm), way)
        hand.here = spring(t - .1f, .7f).coerceIn(0f, 1f) * (1f - soft(t, 3.4f, 4f))
        hand.isDown = t in .75f..<1f || t in 1.95f..<3.25f
    }

    private fun isOnBar(x: Float, y: Float) = abs(x) < BAR / 2f + 6f && abs(y - barY) < 36f

    override fun isMine(x: Float, y: Float) = isOnBar(x, y) || hypot(x - handleX(distance), y - handleY(distance)) < REACH

    override fun begin() {
        choose(FIRST)
        lag += apart - FIRST_MM
        apart = FIRST_MM
        isHeld = false
    }

    private fun choose(tone: Int) {
        if (tone == chosen) return
        before = chosen
        chosen = tone
        since = 0f
        onCatch()
    }

    override fun down(x: Float, y: Float) {
        isChoosing = isOnBar(x, y)
        if (isChoosing) return choose(at(x))
        isHeld = true
        grabX = handleX(apart) - x
        grabY = handleY(apart) - y
    }

    private fun at(x: Float) = Math.round(x / STEP + (TONES.size - 1) / 2f).coerceIn(TONES.indices)

    override fun move(x: Float, y: Float) {
        if (isChoosing) return choose(at(x))
        if (!isHeld) return
        // along the way from the corner of the page through the crossing
        val along = ((x + grabX - left) * ACROSS + (y + grabY - top) * DOWN) / (ACROSS * ACROSS + DOWN * DOWN)
        val was = distance
        apart = (along / MM).coerceIn(LEAST, MOST)
        if (distance != was) onCatch()
    }

    override fun up() {
        isChoosing = false
        if (!isHeld) return
        isHeld = false
        lag += apart - distance
        apart = distance
    }

    override fun advance(dt: Float): Boolean {
        since += dt
        lag *= exp(-dt * 13f)
        if (abs(lag) < .004f) lag = 0f
        held += ((if (isHeld) 1f else 0f) - held) * (dt * 14f).coerceAtMost(1f)
        return isHeld || since < RUNS || lag != 0f || held > .01f
    }

    override fun draw(glow: Glow) = with(glow) {
        val mm = apart + lag
        val u = soft(since, 0f, RUNS)
        page(this, if (u < 1f) before else chosen, mm)
        if (u < 1f) {
            // the new colour runs out from the dot that was tapped, with a little light at its edge
            val far = 20f + 1.15f * u * hypot(halfWide + abs(dot(chosen)), 2f * halfHigh)
            canvas.save()
            round.rewind()
            round.addCircle(dot(chosen), barY, far, Path.Direction.CW)
            canvas.clipPath(round)
            page(this, chosen, mm)
            canvas.restore()
            pencil.ring(dot(chosen), barY, far, 9f, -0x1, .16f * (1f - u))
            pencil.ring(dot(chosen), barY, far, 2.4f, -0x1, .75f * (1f - u))
        }
        handle(this, mm)
        tones(this)
    }

    private fun page(glow: Glow, tone: Int, mm: Float) = with(glow) {
        val isDark = PaperColors.isDark(TONES[tone])
        val s = mm * MM
        pencil.rect(0f, 0f, wide + 2f, high + 2f, 0f, TONES[tone])
        veil(deep[tone], if (isDark) .8f else 1f, if (isDark) .16f else .9f)
        grid(s, left, top, if (isDark) .30f else .40f, ruling[tone], 1.2f)
        pencil.line(left, -halfHigh, left, halfHigh, 1.5f, 0xFFE0596B.toInt(), .75f)
    }

    /** The crossing one pulls at, and the square before it, so that one sees what grows. */
    private fun handle(glow: Glow, mm: Float) = with(glow) {
        val s = mm * MM
        val x = handleX(mm)
        val y = handleY(mm)
        val isDark = PaperColors.isDark(TONES[chosen])
        pencil.rect(x - s / 2f, y - s / 2f, s, s, 0f, -0x1, (if (isDark) .10f else .34f) + .1f * held)
        light(x - s, y, x, y, 2f, .75f)
        light(x, y - s, x, y, 2f, .75f)
        light(x - s, y - s, x, y - s, 2f, .75f)
        light(x - s, y - s, x - s, y, 2f, .75f)
        pencil.disc(x, y + 1.5f, 11f + 2f * held, 0xFF060816.toInt(), .18f)
        pencil.disc(x, y, 9f + 2f * held, -0x1)
        pencil.ring(x, y, 9f + 2f * held, 2.4f, pictures.colors.light.ink)
        words.clear().add(distance, 1, comma).add(" mm")
        label(words, (x + 62f).coerceAtMost(halfWide - 48f), y - 30f - 6f * held, size = 16f)
    }

    private fun tones(glow: Glow) = with(glow) {
        pencil.picture(under, 0f, barY + 11f)
        pencil.picture(bar, 0f, barY)
        for (i in TONES.indices) {
            val x = dot(i)
            pencil.disc(x, barY, 13f, TONES[i])
            pencil.ring(x, barY, 13f, 1f, pictures.colors.quiet, .55f)
            val here = if (i == chosen) spring(since, .4f, .6f) else if (i == before) 1f - soft(since, 0f, .2f) else 0f
            if (here > 0f) pencil.ring(x, barY, 13f + 5f * here, 2.2f, pictures.colors.text, here.coerceAtMost(1f))
        }
    }

    private companion object {
        /** So much is 1 mm; squares of 5 mm are as large as in the other try-outs. */
        const val MM = 6.4f
        const val LEAST = 4f
        const val MOST = 10f
        const val FIRST_MM = 5f

        /** At which crossing one pulls, counted from the margin and the top. */
        const val ACROSS = 4
        const val DOWN = 3
        const val REACH = 46f
        const val BAR = 246f
        const val STEP = 45f

        /** So long (s) a colour needs to run over the page. */
        const val RUNS = .85f
        val TONES = intArrayOf(PaperColors.IVORY, PaperColors.MINT, PaperColors.SKY, PaperColors.ROSE, PaperColors.SLATE)
        const val FIRST = 0
        const val SHOWN = 2

        /** The shade in the folds of the light on such paper. */
        fun deepOf(tone: Int): Int = Hct.fromInt(tone).let {
            when {
                PaperColors.isDark(tone) -> Hct.from(it.hue, 18.0, 5.0)
                // ivory is yellow, but its shade is brown, not green
                tone == PaperColors.IVORY -> Hct.from(62.0, 40.0, 60.0)
                else -> Hct.from(it.hue, 48.0, 55.0)
            }
        }.toColor().toArgb()
    }
}

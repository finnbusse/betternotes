package de.finnbusse.betternotes.feature.news.stage

import com.materialkolor.hct.Hct
import com.materialkolor.ktx.toColor
import androidx.compose.ui.graphics.toArgb

/**
 * The one colour of a film: the air behind the layers, the light at its horizon and the shade that falls over the paper where the
 * lamp does not reach. [hue], [between] and [glow] are hues of HCT from the top of the air to its horizon, [chroma] says how strong
 * they are.
 */
internal enum class Mood(private val hue: Double, private val between: Double, private val glow: Double, private val chroma: Double) {
    NIGHT(276.0, 266.0, 250.0, 48.0),
    DAWN(284.0, 344.0, 54.0, 44.0),
    PLUM(312.0, 334.0, 4.0, 42.0),
    PINE(196.0, 176.0, 146.0, 32.0),
    CLAY(16.0, 36.0, 66.0, 44.0),
    SEA(248.0, 226.0, 196.0, 38.0),
    ;

    /** The air above, in the middle and at the horizon. */
    fun air(dark: Boolean): IntArray =
        if (dark) intArrayOf(tone(hue, chroma, 20.0), tone(between, chroma, 40.0), tone(glow, chroma * 1.1, 68.0))
        else intArrayOf(tone(hue, chroma, 44.0), tone(between, chroma, 62.0), tone(glow, chroma, 82.0))

    /** What lies over the paper away from the lamp. */
    fun shade(dark: Boolean): Int = tone(hue, chroma * .9, if (dark) 18.0 else 32.0)

    /** The colour of shadows. */
    fun shadow(dark: Boolean): Int = if (dark) tone(hue, chroma * .5, 3.0) else tone(hue, chroma * .7, 14.0)

    /** A coloured ink that goes with it and is read on white paper. */
    val ink: Int = tone(hue, 64.0, 38.0)

    /** Its paler sister, for the ring of the pen and the like. */
    val pale: Int = tone(hue, 26.0, 84.0)

    /** The barrel of the pen, from its bright edge to its dark one. */
    internal fun barrel(): IntArray = intArrayOf(tone(hue, 16.0, 76.0), tone(hue, 20.0, 58.0), tone(hue, 24.0, 30.0), tone(hue, 24.0, 15.0), tone(hue, 20.0, 9.0), tone(hue, 22.0, 26.0))

    private fun tone(hue: Double, chroma: Double, tone: Double): Int = Hct.from(hue, chroma, tone).toColor().toArgb()
}

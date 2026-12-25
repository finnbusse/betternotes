package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

// Which slider of a page a finger means, and what its first way says. Nothing here knows a canvas;
// places and lengths are pt of the page unless a name says dp.

/**
 * A slider on a page, as `NativeEngine.plotKnobs` finds it.
 *
 * @property x the middle of its knob, and
 * @property y its line
 * @property box name and value; null when they are rubbed out
 * @property isPullable its knob is whole; if not, only the value can be tapped
 */
@Immutable
internal class KnobSpot(val letter: Char, val x: Float, val y: Float, val radius: Float, val box: Rect?, val isPullable: Boolean) {
    /** How much longer the slider is than it was drawn. */
    val stretch: Float get() = radius / RADIUS

    /** A place at which `NativeEngine.plotAt` finds it, whatever is left of it. */
    val askX: Float get() = if (isPullable || box == null) x else box.center.x
    val askY: Float get() = if (isPullable || box == null) y else box.center.y

    /** From the first tick, below the left end of the name, over as many ticks as nearly every slider has. */
    private val from: Float get() = box?.left ?: x
    private val to: Float get() = max(x, from + TICKS * CENTIMETRE * stretch)

    /** How far ([px], [py]) is from its line, up or down; infinite beside its ends. */
    fun offLine(px: Float, py: Float, reach: Float): Float =
        if (px < minOf(from, x) - reach || px > to + reach) Float.POSITIVE_INFINITY else abs(py - y)

    companion object {
        /** The radius of a knob that was not stretched. */
        const val RADIUS = 5f
        private const val TICKS = 6

        /** So many numbers `plotKnobs` says about each. */
        private const val NUMBERS = 11

        fun read(numbers: FloatArray): List<KnobSpot> {
            if (numbers.size < NUMBERS) return emptyList()
            return List(numbers.size / NUMBERS) { i ->
                val n = i * NUMBERS
                KnobSpot(
                    letter = numbers[n].toInt().toChar(),
                    x = numbers[n + 2], y = numbers[n + 3], radius = numbers[n + 4],
                    box = if (numbers[n + 6].isNaN()) null else Rect(numbers[n + 6], numbers[n + 7], numbers[n + 8], numbers[n + 9]),
                    isPullable = numbers[n + 10] == 1f,
                )
            }
        }
    }
}

/**
 * What a finger has come down on.
 *
 * @property onKnob its way may pull the knob
 * @property onValue lifted without a pull it means the value; otherwise the knob
 */
@Immutable
internal class KnobTouch(val spot: KnobSpot, val onKnob: Boolean, val onValue: Boolean)

/** The rules by which a touch on a page is one on a slider. */
internal object KnobReach {
    const val TABLET_DP = 22f
    const val PHONE_DP = 24f

    /** Of a pointer that draws otherwise. */
    const val DRAWING_DP = 14f

    /** Around the ink of the knob where a stroke sideways moves the page. */
    const val SIDEWAYS_DP = 10f

    /** Above and below name and value. */
    private const val VALUE_DP = 8f

    /** With a shorter centimetre a tenth of a tick is less than a finger can find. */
    const val LEAST_CM_DP = 16f

    /** So much further sideways than up or down the way of a pull is. */
    private const val SIDEWAYS = 2f

    /** On pages that move sideways the finger rests so long on the knob first. */
    const val REST_MS = 180L

    /**
     * The slider of [spots] that is touched at ([x], [y]), null for none. Of two sliders the one with the
     * nearer line has the finger, and then the nearest knob.
     *
     * @param dpPerPt how large the page is shown
     * @param reachDp from the middle of a knob, or (when [fromInk]) from its edge
     */
    fun find(spots: List<KnobSpot>, x: Float, y: Float, dpPerPt: Float, reachDp: Float, fromInk: Boolean = false): KnobTouch? {
        var best: KnobTouch? = null
        var nearest = Float.POSITIVE_INFINITY
        for (s in spots) {
            if (CENTIMETRE * s.stretch * dpPerPt < LEAST_CM_DP) continue
            val reach = reachDp / dpPerPt + if (fromInk) s.radius else 0f
            val away = hypot(x - s.x, y - s.y)
            val onKnob = s.isPullable && away <= reach
            val above = VALUE_DP / dpPerPt
            val onValue = s.box?.let { x in it.left..it.right && y in it.top - above..it.bottom + above } ?: false
            if (!onKnob && !onValue || away >= nearest) continue
            val off = abs(y - s.y)
            if (spots.any { it !== s && it.offLine(x, y, reach) < off }) continue
            best = KnobTouch(s, onKnob, onValue)
            nearest = away
        }
        return best
    }

    /** Whether the way of a finger by ([dx], [dy]) pulls a knob and does not move the page. */
    fun pulls(dx: Float, dy: Float): Boolean = abs(dx) >= SIDEWAYS * abs(dy)
}

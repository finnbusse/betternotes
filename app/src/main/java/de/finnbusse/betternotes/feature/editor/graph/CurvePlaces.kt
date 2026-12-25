package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import de.finnbusse.betternotes.core.engine.NativeEngine
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

// Everything on a curve that has a name: high and low points, where it bends, crosses another one or
// an axis. The engine finds them (`NativeEngine.plotPlaces`); here is what the finger, the crosses and
// the pill make of them. Nothing here knows the canvas or Compose.

/**
 * What a place of a curve is. The first of them that is true gives it its letter and its rank.
 *
 * @property word what a cross on it is called in the ink of a graph; null where the curve cannot take it along
 */
internal enum class PlaceKind(val bit: Int, val word: Char?, val rank: Int) {
    HIGH(NativeEngine.PLOT_HIGH, 'h', 1),
    LOW(NativeEngine.PLOT_LOW, 't', 1),
    BEND(NativeEngine.PLOT_BEND, 'w', 2),
    CROSSING(NativeEngine.PLOT_CROSSING, 's', 3),
    ZERO(NativeEngine.PLOT_ZERO, 'n', 4),
    Y_AXIS(NativeEngine.PLOT_Y_AXIS, null, 5),
}

/**
 * A number as the pill says it.
 *
 * @property twelfths so many twelfths of π, or 0: then [value] with [decimals]
 * @property isRounded it is said with ≈
 */
@Immutable
internal data class SaidNumber(val value: Double, val decimals: Int, val twelfths: Int = 0, val isRounded: Boolean = false) {
    fun written(decimal: Char): String {
        val text = if (twelfths != 0) TickUnit.ofPi(twelfths, 12) else plain
        return (if (isRounded) "≈" else "") + text.replace('-', MINUS).replace('.', decimal)
    }

    /** With all its decimals, also when they are 0. */
    private val plain: String get() = BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString()

    /** As a term, when it is no rounded number. */
    val term: String? get() = if (isRounded) null else if (twelfths != 0) TickUnit.ofPi(twelfths, 12) else plain

    private companion object {
        const val MINUS = '−'
    }
}

/** One place of a curve. [bits] are those of `NativeEngine.PLOT_*`. */
@Immutable
internal class CurvePlace(val x: Double, val y: Double, val bits: Int, val saidX: SaidNumber, val saidY: SaidNumber) {
    val kind: PlaceKind = PlaceKind.entries.first { bits and it.bit != 0 }
    val isSaddle: Boolean get() = bits and NativeEngine.PLOT_SADDLE != 0

    fun isA(kind: PlaceKind): Boolean = bits and kind.bit != 0

    /** It lies on the curve with the index [other] among those that were asked for. */
    fun isOn(other: Int): Boolean = bits and (NativeEngine.PLOT_WITH shl other) != 0

    /** x as a term, as exactly as it is known. */
    val term: String get() = saidX.term ?: PlaceText.of(x)
}

/** A place on the x axis as a term: with all its digits, and never with an exponent. */
internal object PlaceText {
    private val OF_PI = Regex("(-?)(\\d*)π(?:/(\\d+))?")

    /** The number [text] stands for, when it is one that is written here or in [SaidNumber.term]. */
    fun read(text: String): Double? = OF_PI.matchEntire(text)?.destructured?.let { (sign, above, below) ->
        (if (sign.isEmpty()) 1 else -1) * (above.toIntOrNull() ?: 1) * PI / (below.toIntOrNull() ?: 1)
    } ?: text.toDoubleOrNull()

    fun of(x: Double): String = BigDecimal.valueOf(x).let { if (it.signum() == 0) "0" else it.stripTrailingZeros().toPlainString() }
}

/**
 * The places of one curve between the ends of its x axis, from left to right.
 *
 * @property holes where a single value is missing: a ring is drawn there, and nothing stops there
 * @property dense where places lie closer together than a finger can tell
 */
@Immutable
internal class CurvePlaces(val places: List<CurvePlace>, val holes: List<Double> = emptyList(), val dense: List<ClosedFloatingPointRange<Double>> = emptyList()) {
    /** Those a cross of [kind] can go with; [other] is the index of the curve that is crossed. */
    private fun of(kind: PlaceKind, other: Int): List<CurvePlace> = places.filter { it.isA(kind) && (kind != PlaceKind.CROSSING || it.isOn(other)) }

    fun nth(kind: PlaceKind, other: Int, number: Int): CurvePlace? = of(kind, other).getOrNull(number)

    /** The one of [kind] nearest to [x]. */
    fun nearest(kind: PlaceKind, other: Int, x: Double): CurvePlace? = of(kind, other).minByOrNull { abs(it.x - x) }

    /** Which of its [kind] [place] is, counted from the left. */
    fun numberOf(place: CurvePlace, kind: PlaceKind, other: Int): Int = of(kind, other).indexOf(place)

    /** The place at [x], at most [off] beside it; null when that is an ordinary point. */
    fun at(x: Double, off: Double): CurvePlace? = places.filter { abs(it.x - x) <= off }.minByOrNull { abs(it.x - x) }

    companion object {
        val NONE = CurvePlaces(emptyList())
        private const val HEAD = 3
        private const val PLACE = 11

        /** What `NativeEngine.plotPlaces` returns. */
        fun read(found: DoubleArray): CurvePlaces {
            val n = found[0].toInt()
            val holes = found[1].toInt()
            fun number(at: Int) = SaidNumber(found[at], found[at + 1].toInt(), found[at + 2].toInt(), found[at + 3] != 0.0)
            val behind = HEAD + n * PLACE
            return CurvePlaces(
                List(n) { i -> (HEAD + i * PLACE).let { CurvePlace(found[it], found[it + 1], found[it + 2].toInt(), number(it + 3), number(it + 7)) } },
                List(holes) { found[behind + 2 * it] },
                List(found[2].toInt()) { i -> (behind + 2 * holes + 2 * i).let { found[it]..found[it + 1] } },
            )
        }
    }
}

/** Decimals of the numbers of an axis one tick of which stands for [unit]. */
internal fun decimalsOf(unit: TickUnit): Int = when {
    unit.isPi -> 2
    unit.value < 0.5 -> 3
    unit.value < 10 -> 2
    unit.value < 100 -> 1
    else -> 0
}

/** The small points on the curve under a finger. */
internal object Beads {
    /** Closer to each other than this only the one of the higher rank is drawn; closer to the point none. */
    const val APART_DP = 9f

    /** With more than [MOST] on the curve only those this near to the point are drawn. */
    const val NEAR_DP = 48f
    const val MOST = 12

    /** One that could be drawn: its place on the screen in dp. */
    class Bead(val place: CurvePlace, val x: Float, val y: Float)

    /** Those of [all] that keep apart from each other. That does not depend on where the point is. */
    fun apart(all: List<Bead>): List<Bead> {
        val kept = ArrayList<Bead>(all.size)
        for (bead in all.sortedBy { it.place.kind.rank }) if (kept.none { hypot(it.x - bead.x, it.y - bead.y) < APART_DP }) kept += bead
        return kept
    }

    /** Whether [bead], one of [count], is seen while the point is at ([x], [y]). */
    fun isSeen(bead: Bead, count: Int, x: Float, y: Float): Boolean {
        val way = hypot(bead.x - x, bead.y - y)
        return way >= APART_DP && (count <= MOST || way <= NEAR_DP)
    }
}

/**
 * What a point that runs along a curve catches: its places, and whole ticks while the finger is slow.
 * All ways in dp of the screen. The finger's own place on the curve goes on underneath, so letting go of
 * one place never jumps past the next.
 *
 * @param tickDp how long a tick of the x axis is
 */
internal class CurveCatch(private val tickDp: Float) {
    /** What the point stands on: a place, or a tick (in ticks from the origin, halves too); null while it runs free. */
    var place: CurvePlace? = null
        private set
    var tick: Double = Double.NaN
        private set
    val isCaught: Boolean get() = place != null || !tick.isNaN()

    private val tickReach = minOf(TICK_DP, tickDp / 12)
    private val parts = if (tickDp >= HALVES_DP) 2 else 1

    /**
     * The finger is over the point ([x], [y]) of the curve, [ticks] from the origin along the x axis.
     *
     * @param beads the places that can be caught
     * @param speed of the finger in dp/s
     * @param isFree whether a tick can be caught: the curve has a value there
     * @return true when something was caught that was not before
     */
    fun move(x: Float, y: Float, ticks: Double, beads: List<Beads.Bead>, speed: Float, isFree: (Double) -> Boolean): Boolean {
        val before = place
        val tickBefore = tick
        val held = before?.let { now -> beads.firstOrNull { it.place === now } }
        val near = beads.minByOrNull { hypot(it.x - x, it.y - y) }?.takeIf { hypot(it.x - x, it.y - y) <= PLACE_DP }
        place = near?.place ?: held?.takeIf { hypot(it.x - x, it.y - y) <= PLACE_LETS_GO_DP }?.place
        tick = Double.NaN
        if (place != null) return place !== before
        val nearest = Math.round(ticks * parts) / parts.toDouble()
        val off = abs(ticks - nearest) * tickDp
        val stays = nearest == tickBefore && off <= tickReach * TICK_LETS_GO
        if (stays || off <= tickReach && speed < SLOW_DP_S && isFree(nearest)) tick = nearest
        return !tick.isNaN() && tick != tickBefore
    }

    companion object {
        const val PLACE_DP = 8f
        const val PLACE_LETS_GO_DP = 12f
        private const val TICK_DP = 4f
        private const val TICK_LETS_GO = 1.5f
        private const val HALVES_DP = 40f
        const val SLOW_DP_S = 120f
    }
}

/** How fast a finger is: over the last [SPAN_MS], so that one late event is not a fast one. */
internal class FingerSpeed {
    private val ms = LongArray(KEPT)
    private val x = FloatArray(KEPT)
    private val y = FloatArray(KEPT)
    private var count = 0

    fun clear() {
        count = 0
    }

    /** The finger is at ([dpX], [dpY]) at [at]. Its speed in dp/s. */
    fun add(dpX: Float, dpY: Float, at: Long): Float {
        var last = count++ % KEPT
        ms[last] = at
        x[last] = dpX
        y[last] = dpY
        var way = 0f
        var since = at
        for (back in 1 until minOf(count, KEPT)) {
            val before = (count - 1 - back).mod(KEPT)
            if (at - ms[before] > SPAN_MS) break
            way += hypot(x[last] - x[before], y[last] - y[before])
            since = ms[before]
            last = before
        }
        return if (since == at) 0f else way * MS / (at - since)
    }

    private companion object {
        const val SPAN_MS = 60L
        const val KEPT = 16
        const val MS = 1000f
    }
}

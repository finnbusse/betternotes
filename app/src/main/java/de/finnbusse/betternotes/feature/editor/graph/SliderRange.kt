package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// The numbers of sliders: values, the line a value stands on, and what a pull makes of both. Nothing
// here knows a canvas or a clock; lengths are dp and ticks, times are milliseconds somebody hands in.

/**
 * The value of a letter: a whole number of ten-thousandths. So 0,1 + 0,2 is 0,3, and whether a value
 * is the same as before is a plain question.
 */
@JvmInline
@Immutable
internal value class Exact(val parts: Int) : Comparable<Exact> {
    val value: Double get() = parts / ONE.toDouble()

    /** As it stands in a term: "-1.5". */
    val term: String get() = BigDecimal.valueOf(parts.toLong(), DECIMALS).let { if (parts == 0) "0" else it.stripTrailingZeros().toPlainString() }

    /** As it is read: "−1,5". */
    fun written(decimal: Char): String = term.replace('-', '−').replace('.', decimal)

    override fun compareTo(other: Exact) = parts.compareTo(other.parts)

    companion object {
        /** So many parts are 1. */
        const val ONE = 10_000
        const val DECIMALS = 4

        /** The largest value that can be typed; the smallest is the same below 0. */
        val MOST = Exact(9_999 * ONE)
        val ZERO = Exact(0)

        fun of(whole: Int) = Exact(whole * ONE)

        /** The value nearest to [value]. */
        fun of(value: Double) = Exact(Math.round(value * ONE).toInt())

        /** The number in [text], with a point or a comma; null for one that is none, has more than four decimals or is too large. */
        fun read(text: String): Exact? {
            val number = text.replace('−', '-').replace(',', '.').toBigDecimalOrNull() ?: return null
            val parts = runCatching { number.setScale(DECIMALS, RoundingMode.UNNECESSARY).unscaledValue().intValueExact() }.getOrNull() ?: return null
            return Exact(parts).takeIf { abs(it.parts) <= MOST.parts }
        }
    }
}

/**
 * Where a letter stands in a term, which says what its slider begins with.
 *
 * @property value and
 * @property line what it begins with
 * @property isWhole it goes in whole numbers: a broken exponent takes the left half of the curve
 *   away, and it would flicker while the knob is pulled
 */
internal enum class LetterRole(val value: Exact, val line: SliderLine, val isWhole: Boolean) {
    /** Alone in the exponent over a base with x: xⁿ, (x − 1)ⁿ. */
    EXPONENT(Exact.of(2), SliderLine(0, 6), true),

    /** The base under an exponent with x: kˣ. With 1 it would be a level line, and below 0 there is no curve. */
    BASE(Exact.of(2), SliderLine(0, 6), false),

    ELSEWHERE(Exact.of(1), SliderLine(-3, 3), false);

    companion object {
        private val X = Sign.Plain('x')

        /** The role [letter] has where it first stands in [formula]. */
        fun of(formula: Formula, letter: Char): LetterRole {
            val signs = formula.signs
            val at = signs.indexOf(Sign.Plain(letter))
            if (at < 0) return ELSEWHERE
            fun hasX(from: Int, to: Int) = (from until to).any { signs[it] == X }
            if (signs.getOrNull(at + 1) == Sign.Up && hasX(at + 2, formula.partner(at + 1))) return BASE
            if (signs.getOrNull(at - 1) != Sign.Up || signs.getOrNull(at + 1) != Sign.Down || at < 2) return ELSEWHERE
            val base = at - 2
            val from = if (signs[base] is Sign.Close) formula.partner(base) else base
            return if (from >= 0 && hasX(from, base + 1)) EXPONENT else ELSEWHERE
        }
    }
}

/** The line of a slider: ticks from [from], 0 or less, to [to], 0 or more, each of which stands for [tick]. */
@Immutable
internal data class SliderLine(val from: Int, val to: Int, val tick: Exact = Exact(Exact.ONE)) {
    val low: Exact get() = Exact(from * tick.parts)
    val high: Exact get() = Exact(to * tick.parts)
    val ticks: Int get() = to - from

    /** What the knob goes by: a tenth of a tick, for a letter with whole numbers nothing smaller than 1. */
    fun step(isWhole: Boolean): Exact {
        val tenth = tick.parts / STEPS
        return Exact(if (isWhole && tick.parts >= Exact.ONE) max(tenth, Exact.ONE) else max(tenth, 1))
    }

    operator fun contains(value: Exact) = value in low..high

    /** [value] with [steps] steps more, or fewer; from between two of them to the next. It ends where the line does, and no value is larger than [Exact.MOST]. */
    fun counted(value: Exact, steps: Int, isWhole: Boolean): Exact {
        if (steps == 0) return value
        val step = step(isWhole).parts
        val from = if (steps > 0) Math.floorDiv(value.parts, step) else -Math.floorDiv(-value.parts, step)
        val ends = max(min(low.parts, value.parts), -Exact.MOST.parts)..min(max(high.parts, value.parts), Exact.MOST.parts)
        return Exact(((from + steps.toLong()) * step).coerceIn(ends.first.toLong(), ends.last.toLong()).toInt())
    }

    /**
     * The line that shows a [value] somebody has typed. It stays when the knob can stand there and be
     * told from 0. It grows in whole ticks of 1 where there is [room], a question about its ends in
     * ticks. Otherwise a tick becomes worth more or less.
     */
    fun typed(value: Exact, room: (from: Int, to: Int) -> Boolean): SliderLine {
        val size = abs(value.parts)
        if (size == 0 || value in this && size * STEPS >= tick.parts) return this
        val plain = if (tick.parts == Exact.ONE) this else SliderLine(if (from == 0) 0 else -LESS, if (from == 0) LESS * 2 else LESS)
        if (size * STEPS >= Exact.ONE) {
            val longer = plain.copy(
                from = min(plain.from, floor(value.value).toInt()),
                to = max(plain.to, ceil(value.value).toInt()),
            )
            if (longer == plain || longer.ticks <= MOST_TICKS && room(longer.from, longer.to)) return longer
        }
        var ten = LEAST_TICK
        while (true) {
            for (one in intArrayOf(1, 2, 5)) if (size.toLong() <= LESS.toLong() * one * ten) {
                return if (from == 0 && value.parts > 0) SliderLine(0, LESS * 2, Exact(one * ten)) else SliderLine(-LESS, LESS, Exact(one * ten))
            }
            ten *= 10
        }
    }

    companion object {
        const val STEPS = 10

        /** So long a line can become by pulling. */
        const val MOST_TICKS = 10

        /** So many ticks lie to each side of 0. */
        private const val LESS = 3

        /** A tick is worth at least 0,001: then a step is the smallest value there is. */
        private const val LEAST_TICK = Exact.ONE / 1000
    }
}

/** What a knob has done with a movement of the finger, to be felt. */
internal enum class KnobEvent {
    NOTHING,

    /** The value is another one. */
    STEP,

    /** It stands on a tick now, or the line or its numbers have moved on. */
    SNAP,

    /** The numbers go no further. Comes once. */
    REJECT,
}

/**
 * What stands when a finger has let go of a knob.
 *
 * @property zero how many ticks the 0 mark lies further right on the page than before the pull; less
 *   than 0 when it lies further left
 */
@Immutable
internal data class KnobRest(val value: Exact, val line: SliderLine, val zero: Int)

/**
 * A pull at the knob of a slider. The knob follows the finger without steps; its value is the
 * nearest tenth, and goes on to be that when the finger rests or lets go.
 *
 * Whole numbers hold a slow finger a little. What is left of a tick is spread evenly over the other
 * nine tenths, so that none is skipped. Beyond an end the line grows by a tick where there is room;
 * where there is none the line stays and its numbers move on.
 *
 * @param tickDp how long a tick is on the screen
 * @param room whether the line may reach between two ticks, counted from where the 0 mark was at the start
 */
internal class KnobPull(
    private val startValue: Exact,
    private val startLine: SliderLine,
    private val isWhole: Boolean,
    private val tickDp: Float,
    startMs: Long,
    private val room: (from: Int, to: Int) -> Boolean,
) {
    private class Moment(val ms: Long, val rest: KnobRest)
    private class Finger(val ms: Long, val dp: Float)

    var value = startValue
        private set
    var line = startLine
        private set

    /** See [KnobRest.zero]. */
    var zero = 0
        private set

    /** Where the knob is drawn, in ticks from the 0 mark of now. */
    var position = startValue.parts.toFloat() / startLine.tick.parts
        private set

    private val startTicks = position
    private val fingers = ArrayDeque<Finger>().apply { add(Finger(startMs, 0f)) }
    private val moments = ArrayDeque<Moment>().apply { add(Moment(startMs, KnobRest(startValue, startLine, 0))) }

    /** Ticks the line has grown by in this pull. */
    private var grownLeft = 0
    private var grownRight = 0

    private var dp = 0f
    private var restDp = 0f
    private var restMs = startMs

    /** Since when the finger is beyond an end at which the numbers move on; -1 when it is not. */
    private var beyondMs = -1L
    private var hasRejected = false

    /** The numbers go on moving although the finger does not: [wait] is to be called. */
    val isMovingOn: Boolean get() = beyondMs >= 0 && !hasRejected

    /** The finger has gone more than one step: only then the value changes, so taking hold never does. */
    private var hasLeft = false

    /** The finger is [dp] to the right of where the pull began. */
    fun move(dp: Float, ms: Long): KnobEvent {
        if (abs(dp - restDp) > REST_DP) {
            restDp = dp
            restMs = ms
        }
        this.dp = dp
        if (ms > fingers.last().ms) fingers += Finger(ms, dp)
        while (fingers.size > 1 && fingers[1].ms <= ms - SPEED_MS) fingers.removeFirst()
        return work(ms)
    }

    /** Time goes by while the finger does not move. To be called with every frame of a pull. */
    fun wait(ms: Long): KnobEvent = move(dp, ms)

    /** The finger is gone: what stood a moment before counts, because a finger that lifts slips. */
    fun release(ms: Long): KnobRest {
        val rest = (moments.lastOrNull { it.ms <= ms - LIFT_MS } ?: moments.first()).rest
        // of what the line has grown it keeps what the value needs
        var line = rest.line
        while (line.to > max(startLine.to - rest.zero, 0) && rest.value.parts <= (line.to - 1) * line.tick.parts) line = line.copy(to = line.to - 1)
        while (line.from < min(startLine.from - rest.zero, 0) && rest.value.parts >= (line.from + 1) * line.tick.parts) line = line.copy(from = line.from + 1)
        return rest.copy(line = line)
    }

    private fun work(ms: Long): KnobEvent {
        val before = line
        val valueBefore = value
        val rejected = end(ms)
        val most = Exact.MOST.parts.toFloat() / line.tick.parts
        val at = ticks().coerceIn(max(line.from.toFloat(), -most), min(line.to.toFloat(), most))
        val step = line.step(isWhole)
        if (abs(dp / tickDp) * line.tick.parts > step.parts) hasLeft = true
        val isSlow = speed(ms) < HOLDS_BELOW
        value = if (hasLeft) shown(at, step, isSlow) else startValue
        val there = value.parts.toFloat() / line.tick.parts
        val isHeld = isSlow && value.parts % line.tick.parts == 0 && abs(at - there) <= HOLDS
        position = if (isWhole || isHeld || ms - restMs >= REST_MS) there else at
        moments += Moment(ms, KnobRest(value, line, zero))
        while (moments.size > 1 && moments[1].ms <= ms - LIFT_MS) moments.removeFirst()
        return when {
            rejected -> KnobEvent.REJECT
            line != before -> KnobEvent.SNAP
            value == valueBefore -> KnobEvent.NOTHING
            value.parts % line.tick.parts == 0 -> KnobEvent.SNAP
            else -> KnobEvent.STEP
        }
    }

    /** Where the finger has the knob, in ticks from the 0 mark of now, also beyond the ends. */
    private fun ticks() = startTicks + dp / tickDp - zero

    /** Lets the line grow, shrink or its numbers move on. True when they cannot, and it is to be said. */
    private fun end(ms: Long): Boolean {
        while (grownRight > 0 && ticks() <= line.to - 1) line = line.copy(to = line.to - 1).also { grownRight-- }
        while (grownLeft > 0 && ticks() >= line.from + 1) line = line.copy(from = line.from + 1).also { grownLeft-- }
        while (true) {
            val right = ticks() - line.to >= PAST
            if (!right && line.from - ticks() < PAST) {
                beyondMs = -1
                hasRejected = false
                return false
            }
            val longer = if (right) line.copy(to = line.to + 1) else line.copy(from = line.from - 1)
            // there is no value to go on to
            val isMost = (if (right) line.high else Exact(-line.low.parts)) >= Exact.MOST
            if (!isMost && longer.ticks <= SliderLine.MOST_TICKS && room(longer.from + zero, longer.to + zero)) {
                line = longer
                if (right) grownRight++ else grownLeft++
                continue
            }
            val isLast = isMost || if (right) line.from == 0 else line.to == 0
            if (isLast) {
                if (hasRejected || beyondMs >= 0 && ms - beyondMs < MOVES_ON_MS) return false
                hasRejected = true
                return true
            }
            if (beyondMs < 0) beyondMs = ms
            if (ms - beyondMs < MOVES_ON_MS) return false
            beyondMs += MOVES_ON_MS
            // the 0 mark goes the other way, so the line and the knob at its end stay where they are
            val by = if (right) 1 else -1
            line = line.copy(from = line.from + by, to = line.to + by)
            zero -= by
        }
    }

    private fun shown(at: Float, step: Exact, isSlow: Boolean): Exact {
        val steps = line.tick.parts / step.parts
        val whole = floor(at)
        val part = at - whole
        val n = when {
            steps == 1 -> part.roundToInt()
            part <= HOLDS || part >= 1 - HOLDS -> if (isSlow) part.roundToInt() * steps else (part * steps).roundToInt()
            else -> 1 + ((part - HOLDS) / (1 - 2 * HOLDS) * (steps - 1)).toInt().coerceAtMost(steps - 2)
        }
        return Exact((whole.toInt() * steps + n) * step.parts).coerceIn(Exact(-Exact.MOST.parts), Exact.MOST)
    }

    private fun speed(ms: Long): Float {
        val from = fingers.first()
        return if (ms <= from.ms) 0f else abs(dp - from.dp) / (ms - from.ms) * 1000
    }

    companion object {
        /** A whole number holds the finger so far beside it, in ticks, when it is slower than [HOLDS_BELOW] dp per second. */
        const val HOLDS = 0.12f
        const val HOLDS_BELOW = 120f

        /** So far beyond an end something happens there, in ticks. */
        const val PAST = 0.6f

        /** The numbers move on by a tick in this time. */
        const val MOVES_ON_MS = 400L

        /** After so long without a movement the knob goes to the tenth that is shown. */
        const val REST_MS = 120L

        /** So long before the finger lifts the value counts. */
        const val LIFT_MS = 60L

        /** The speed is that of this time. */
        private const val SPEED_MS = 50L

        /** A finger that lies still trembles by less than this. */
        private const val REST_DP = 1f
    }
}

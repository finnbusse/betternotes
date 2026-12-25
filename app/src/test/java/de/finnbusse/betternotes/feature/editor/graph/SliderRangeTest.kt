package de.finnbusse.betternotes.feature.editor.graph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SliderRangeTest {
    private val none = { _: Int, _: Int -> false }
    private val much = { _: Int, _: Int -> true }

    private fun exact(text: String) = Exact.read(text)!!
    private fun formula(text: String) = keys(text).fold(Formula.EMPTY) { formula, key -> formula.typed(key) }

    // -------------------------------------------------------------------------------- values

    @Test
    fun aValueIsAWholeNumberOfTenThousandths() {
        assertEquals("0,1 + 0,2 is 0,3", exact("0,3"), Exact(exact("0,1").parts + exact("0,2").parts))
        assertEquals("a sum of doubles is not, but its value is", exact("0,3"), Exact.of(0.1 + 0.2))
        for ((text, term) in listOf("−1,5" to "-1.5", "0" to "0", "-0" to "0", "2,50" to "2.5", "0,0001" to "0.0001", "9999" to "9999", "100" to "100")) {
            assertEquals(text, term, exact(text).term)
        }
        assertEquals("−1,5", exact("-1.5").written(','))
        assertEquals("−1.5", exact("-1.5").written('.'))
        for (none in listOf("", "−", "1,2,3", "0,00001", "10000", "−9999,1", "x")) assertNull(none, Exact.read(none))
    }

    // ---------------------------------------------------------------------- what it begins with

    @Test
    fun whereALetterStandsSaysWhatItsSliderBeginsWith() {
        val roles = listOf(
            Triple("x xⁿ n", 'n', LetterRole.EXPONENT),
            Triple("( x − 1 ) xⁿ n", 'n', LetterRole.EXPONENT),
            Triple("3 x xⁿ n + 1", 'n', LetterRole.EXPONENT),
            Triple("| x ) xⁿ n", 'n', LetterRole.EXPONENT),
            Triple("k xⁿ x", 'k', LetterRole.BASE),
            Triple("b xⁿ ( 2 x )", 'b', LetterRole.BASE),
            Triple("a · k xⁿ x", 'a', LetterRole.ELSEWHERE),
            Triple("a x² + b", 'b', LetterRole.ELSEWHERE),
            Triple("x xⁿ 2 n", 'n', LetterRole.ELSEWHERE),
            Triple("x xⁿ − n", 'n', LetterRole.ELSEWHERE),
            Triple("2 xⁿ n", 'n', LetterRole.ELSEWHERE),
            Triple("e xⁿ n", 'n', LetterRole.ELSEWHERE),
            Triple("a xⁿ 2", 'a', LetterRole.ELSEWHERE),
            Triple("a + x xⁿ a", 'a', LetterRole.ELSEWHERE),
            Triple("a", 'a', LetterRole.ELSEWHERE),
        )
        for ((typed, letter, role) in roles) assertEquals(typed, role, LetterRole.of(formula(typed), letter))
        assertEquals("2, 0 to 6, whole numbers", Triple(Exact.of(2), SliderLine(0, 6), Exact.of(1)), LetterRole.EXPONENT.run { Triple(value, line, line.step(isWhole)) })
        assertEquals("2, 0 to 6, tenths", Triple(Exact.of(2), SliderLine(0, 6), exact("0,1")), LetterRole.BASE.run { Triple(value, line, line.step(isWhole)) })
        assertEquals("1, -3 to 3, tenths", Triple(Exact.of(1), SliderLine(-3, 3), exact("0,1")), LetterRole.ELSEWHERE.run { Triple(value, line, line.step(isWhole)) })
    }

    // -------------------------------------------------------------------------- a typed value

    @Test
    fun aTypedValueFindsItsLine() {
        val usual = SliderLine(-3, 3)
        class Row(val typed: String, val room: Boolean, val tick: String, val low: String, val high: String, val step: String)
        val rows = listOf(
            Row("0", false, "1", "−3", "3", "0,1"),
            Row("1,25", false, "1", "−3", "3", "0,1"),
            Row("0,3", false, "1", "−3", "3", "0,1"),
            Row("0,02", true, "0,01", "−0,03", "0,03", "0,001"),
            Row("0,001", true, "0,001", "−0,003", "0,003", "0,0001"),
            Row("7", true, "1", "−3", "7", "0,1"),
            Row("7", false, "5", "−15", "15", "0,5"),
            Row("50", true, "20", "−60", "60", "2"),
            Row("1000", true, "500", "−1500", "1500", "50"),
            Row("9999", true, "5000", "−15000", "15000", "500"),
            // and to the other side
            Row("−7", true, "1", "−7", "3", "0,1"),
            Row("−6,2", true, "1", "−7", "3", "0,1"),
            Row("−0,02", false, "0,01", "−0,03", "0,03", "0,001"),
            Row("0,1", false, "1", "−3", "3", "0,1"),
            Row("0,0999", false, "0,05", "−0,15", "0,15", "0,005"),
            Row("0,0001", false, "0,001", "−0,003", "0,003", "0,0001"),
        )
        for (row in rows) {
            val line = usual.typed(exact(row.typed), if (row.room) much else none)
            val what = "${row.typed}, room: ${row.room}"
            assertEquals(what, listOf(row.tick, row.low, row.high, row.step), listOf(line.tick, line.low, line.high, line.step(false)).map { it.written(',') })
            assertTrue(what, exact(row.typed) in line)
        }
    }

    @Test
    fun aLineThatBeginsWithZeroStaysOne() {
        val line = LetterRole.EXPONENT.line
        assertEquals(SliderLine(0, 6, Exact.of(20)), line.typed(Exact.of(50), none))
        assertEquals(SliderLine(0, 9), line.typed(Exact.of(9), much))
        assertEquals("0,5 for a whole number is allowed", line, line.typed(exact("0,5"), none))
        assertEquals("below 0 it cannot", SliderLine(-3, 3), line.typed(Exact.of(-2), none))
        assertEquals(SliderLine(-2, 6), line.typed(Exact.of(-2), much))
    }

    @Test
    fun aLineOfOtherTicksComesBackToOne() {
        val small = SliderLine(-3, 3, exact("0,01"))
        assertEquals(small, small.typed(exact("0,025"), none))
        assertEquals("0,3 stands on the usual line again", SliderLine(-3, 3), small.typed(exact("0,3"), none))
        assertEquals(SliderLine(-3, 5), small.typed(exact("4,5"), much))
        val large = SliderLine(-3, 3, Exact.of(5))
        assertEquals("7 lies on it", large, large.typed(Exact.of(7), much))
        assertEquals("0,3 is less than a step", SliderLine(-3, 3), large.typed(exact("0,3"), none))
    }

    @Test
    fun everyValueThatCanBeTypedCanBeShown() {
        for (from in listOf(SliderLine(-3, 3), SliderLine(0, 6), SliderLine(-3, 7), SliderLine(-1, 5))) for (room in listOf(none, much)) {
            for (parts in listOf(1, 2, 9, 10, 11, 99, 101, 999, 1000, 1001, 9999, 12345, 30001, 69999, 70001, 100001, 123456, 9999999, 99989999, 99990000)) for (sign in listOf(1, -1)) {
                val value = Exact(parts * sign)
                val line = from.typed(value, room)
                assertTrue("$value on $line", value in line && line.from <= 0 && line.to >= 0)
                assertTrue("$value is told from 0 on $line", parts * 10 >= line.tick.parts)
                assertTrue("$line", line.ticks <= SliderLine.MOST_TICKS)
            }
        }
    }

    @Test
    fun noValueGoesBeyondTheLargestOne() {
        for (sign in listOf(1, -1)) {
            val most = Exact(sign * Exact.MOST.parts)
            val line = SliderLine(-3, 3).typed(most) { _, _ -> true }
            assertTrue("the line itself goes on: $line", (if (sign > 0) line.high else line.low).parts * sign > Exact.MOST.parts)
            assertEquals(most, line.counted(most, sign, isWhole = false))
            assertEquals(most, line.counted(Exact.of(sign * 9000), sign * 400, isWhole = false))
            val pull = KnobPull(most, line, isWhole = false, tickDp = 48f, startMs = 0) { _, _ -> true }
            var ms = 0L
            val felt = (1..200).map { pull.move(sign * 6f * it, ms.also { ms += 8 }) }
            assertEquals(most, pull.value)
            assertEquals("said once", 1, felt.count { it == KnobEvent.REJECT })
            assertTrue("the knob stays there", pull.position * line.tick.parts * sign <= Exact.MOST.parts + 1)
            assertEquals(most, pull.release(ms).value)
        }
    }

    @Test
    fun countingGoesFromStepToStepAndEndsWithTheLine() {
        val line = SliderLine(-3, 3)
        assertEquals(exact("1,1"), line.counted(Exact.of(1), 1, false))
        assertEquals(exact("0,7"), line.counted(Exact.of(1), -3, false))
        assertEquals("between two steps to the next", exact("1,3"), line.counted(exact("1,25"), 1, false))
        assertEquals(exact("1,2"), line.counted(exact("1,25"), -1, false))
        assertEquals(exact("-1,2"), line.counted(exact("-1,25"), 1, false))
        assertEquals(exact("-1,3"), line.counted(exact("-1,25"), -1, false))
        assertEquals(exact("1,25"), line.counted(exact("1,25"), 0, false))
        assertEquals(Exact.of(3), line.counted(exact("2,9"), 40, false))
        assertEquals(Exact.of(3), LetterRole.EXPONENT.line.counted(Exact.of(2), 1, true))
    }

    // --------------------------------------------------------------------------------- a pull

    /** Fingers in his window: 1 cm of paper is 47.7 dp. */
    private val cm = 47.7f

    private inner class Hand(value: String = "0", line: SliderLine = SliderLine(-3, 3), isWhole: Boolean = false, room: (Int, Int) -> Boolean = { _, _ -> false }) {
        var ms = 1000L
        var dp = 0f
        val pull = KnobPull(exact(value), line, isWhole, cm, ms, room)
        val felt = ArrayList<KnobEvent>()

        /** Goes on to [ticks] from the start with [speed] dp per second, a sample every 8 ms. */
        fun to(ticks: Float, speed: Float = 60f): Hand = apply {
            val goal = ticks * cm
            while (dp != goal) {
                val by = speed * 0.008f
                dp = if (goal > dp) minOf(goal, dp + by) else maxOf(goal, dp - by)
                ms += 8
                felt += pull.move(dp, ms)
            }
        }

        fun rest(time: Long): Hand = apply { repeat((time / 8).toInt()) { ms += 8; felt += pull.wait(ms) } }
        fun value() = pull.value.written(',')
        fun up() = pull.release(ms)
    }

    @Test
    fun theKnobFollowsWithoutSteps() {
        val hand = Hand("0,5")
        hand.to(0.29f, speed = 300f)
        assertEquals(0.79f, hand.pull.position, 1e-4f)
        assertEquals("its name says the nearest tenth", "0,8", hand.value())
        hand.rest(112)
        assertEquals("not yet", 0.79f, hand.pull.position, 1e-4f)
        hand.rest(16)
        assertEquals("at rest it goes there", 0.8f, hand.pull.position, 1e-4f)
        hand.to(0.36f, speed = 300f)
        assertEquals("and on with the finger", 0.86f, hand.pull.position, 1e-4f)
    }

    @Test
    fun toThreeTenthsAndBackIsNoChange() {
        val hand = Hand("0").to(0.3f).rest(200)
        assertEquals("0,3", hand.value())
        hand.to(0f).rest(200)
        assertEquals(KnobRest(Exact.ZERO, SliderLine(-3, 3), 0), hand.up())
    }

    @Test
    fun takingHoldNeverChangesTheValue() {
        for (value in listOf("1,25", "1,2", "1", "−0,0731")) {
            val hand = Hand(value).rest(400).to(0.09f).rest(400).to(-0.09f, 400f).rest(400)
            assertEquals(value, hand.value())
            assertEquals(exact(value), hand.up().value)
            assertTrue(hand.felt.all { it == KnobEvent.NOTHING })
        }
    }

    @Test
    fun wholeNumbersHoldASlowFinger() {
        for (beside in listOf(-0.11f, 0f, 0.11f)) {
            val slow = Hand("0,5").to(0.5f + beside, speed = 40f)
            assertEquals("$beside", "1", slow.value())
            assertEquals("the knob stands on the tick", 1f, slow.pull.position, 1e-4f)
        }
        assertEquals("0,9", Hand("0,5").to(0.5f - 0.13f, speed = 40f).value())
        assertEquals("1,1", Hand("0,5").to(0.5f + 0.13f, speed = 40f).value())
        val fast = Hand("0,5").to(0.5f + 0.08f, speed = 200f)
        assertEquals("a fast one is not held", "1,1", fast.value())
        assertEquals(1.08f, fast.pull.position, 1e-4f)
        fast.rest(64)
        assertEquals("until it stops", "1", fast.value())
        val zero = Hand("0,5").to(-0.45f, speed = 40f)
        assertEquals("0 like all others", "0", zero.value())
        assertTrue("it is felt", KnobEvent.SNAP in zero.felt)
    }

    @Test
    fun noTenthIsSkippedAndAllAreAsWide() {
        val hand = Hand("0")
        val ways = LinkedHashMap<String, Int>()
        repeat(400) { i ->
            hand.to(0.2f + i / 200f, speed = 50f)
            ways.merge(hand.value(), 1, Int::plus)
        }
        val tenths = listOf("0,1", "0,2", "0,3", "0,4", "0,5", "0,6", "0,7", "0,8", "0,9", "1", "1,1", "1,2", "1,3", "1,4", "1,5", "1,6", "1,7", "1,8", "1,9", "2", "2,1")
        assertEquals(tenths, ways.keys.toList())
        for (tenth in tenths.subList(1, 19) - "1") assertEquals(tenth, 17f, ways.getValue(tenth).toFloat(), 1.5f)
        assertEquals(48f, ways.getValue("1").toFloat(), 2f)
    }

    @Test
    fun whatStoodBeforeTheFingerLiftedCounts() {
        val hand = Hand("0,5").to(0.2f).rest(200)
        assertEquals("0,7", hand.value())
        hand.to(0.4f, speed = 600f)
        assertEquals("the finger slips as it lifts", "0,9", hand.value())
        assertEquals("0,7", hand.up().value.written(','))
        assertEquals("a touch shorter than that is none", "0,5", Hand("0,5").to(0.4f, speed = 600f).up().value.written(','))
    }

    @Test
    fun beyondItsEndTheLineGrowsWhereThereIsRoom() {
        val asked = ArrayList<Pair<Int, Int>>()
        val hand = Hand("2", room = { from, to -> asked += from to to; to <= 5 })
        hand.to(1.5f)
        assertEquals("half a tick beyond it stands at the end", SliderLine(-3, 3) to 3f, hand.pull.line to hand.pull.position)
        hand.to(1.62f)
        assertEquals(SliderLine(-3, 4), hand.pull.line)
        assertTrue("it is felt", hand.felt.last() == KnobEvent.SNAP || KnobEvent.SNAP in hand.felt)
        hand.to(2.7f)
        assertEquals(SliderLine(-3, 5), hand.pull.line)
        hand.to(1.4f)
        assertEquals("back again it becomes shorter", SliderLine(-3, 4), hand.pull.line)
        hand.to(0.5f)
        assertEquals("but never than it was", SliderLine(-3, 3), hand.pull.line)
        hand.to(2.7f).to(2.3f).rest(200)
        assertEquals("it keeps what the value needs", KnobRest(exact("4,3"), SliderLine(-3, 5), 0), hand.up())
        assertEquals(listOf(-3 to 4, -3 to 5), asked.distinct())
        val left = Hand("−2", room = much).to(-1.75f).rest(200)
        assertEquals(KnobRest(exact("−3,8"), SliderLine(-4, 3), 0), left.up())
    }

    @Test
    fun aLineHasAtMostTenTicks() {
        val hand = Hand("3", room = much).to(6f, speed = 3000f)
        assertEquals(SliderLine(-3, 7), hand.pull.line)
        hand.rest(400)
        assertEquals("then its numbers move on", SliderLine(-2, 8), hand.pull.line)
    }

    @Test
    fun withoutRoomTheNumbersMoveOn() {
        val hand = Hand("2,5")
        assertFalse(hand.pull.isMovingOn)
        hand.to(1.2f, speed = 200f)
        assertEquals(SliderLine(-3, 3), hand.pull.line)
        assertTrue("time alone goes on with it", hand.pull.isMovingOn)
        hand.rest(408)
        assertEquals(SliderLine(-2, 4), hand.pull.line)
        assertEquals("the knob stays at the end", 4f, hand.pull.position, 1e-4f)
        assertEquals("the 0 mark lies a tick further left", -1, hand.pull.zero)
        assertEquals("4", hand.value())
        hand.rest(408)
        assertEquals(SliderLine(-1, 5), hand.pull.line)
        hand.rest(408)
        assertEquals(SliderLine(0, 6), hand.pull.line)
        assertFalse(KnobEvent.REJECT in hand.felt)
        hand.rest(1600)
        assertEquals("0 is always on it", SliderLine(0, 6), hand.pull.line)
        assertEquals("said once", 1, hand.felt.count { it == KnobEvent.REJECT })
        assertFalse("and nothing more comes", hand.pull.isMovingOn)
        assertEquals(KnobRest(Exact.of(6), SliderLine(0, 6), -3), hand.up())
        val left = Hand("−2,5").to(-1.2f).rest(2000)
        assertEquals(KnobRest(Exact.of(-6), SliderLine(-6, 0), 3), left.up())
    }

    @Test
    fun aWholeNumberStaysOne() {
        val hand = Hand("2", LetterRole.EXPONENT.line, isWhole = true)
        val seen = LinkedHashSet<String>()
        repeat(35) { i ->
            hand.to(i / 10f)
            seen += hand.value()
            assertEquals("the knob stands on whole numbers too", hand.pull.value.value.toFloat(), hand.pull.position, 1e-4f)
        }
        assertEquals(listOf("2", "3", "4", "5"), seen.toList())
    }

    @Test
    fun aPullMakesOnlyValuesOfTheStep() {
        for (tick in listOf("0,001", "0,05", "1", "20", "5000")) {
            val line = SliderLine(-3, 3, exact(tick))
            val hand = Hand("0", line)
            for (goal in listOf(1.37f, -2.2f, 0.61f, 2.94f)) {
                hand.to(goal, speed = 90f)
                // the largest value there is ends the row wherever the steps lie
                val isEnd = kotlin.math.abs(hand.pull.value.parts) == Exact.MOST.parts
                assertTrue(tick, isEnd || hand.pull.value.parts % line.step(false).parts == 0)
                assertTrue(tick, hand.pull.value in line)
            }
        }
    }
}

package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What fingers, pens and the side of a hand do on the keys, without a screen. All ways are in dp, all times are played. */
@RunWith(AndroidJUnit4::class)
class KeyPressesTest {
    private class Table(val test: TestScope, scope: CoroutineScope, val form: KeyboardForm, val session: GraphSession) : KeyEcho {
        private val place = KeysPlace(form, 1, Density(1f))
        private val row = form.lettersAt(1)
        val held = KeysHeld()
        val lit = LinkedHashSet<Cap>()
        val felt = ArrayList<String>()
        val presses = KeyPresses(
            session, form.block.caps.map { it.cap }, held, this, scope,
            capAt = place::capAt,
            letterAt = { x, y -> form.letters.letterAt(x.dp - row.x, y.dp - row.y, form.capHeight(1)) },
            middleOf = { place.caps[it].let { rect -> (rect.left + rect.right) / 2f } },
        )

        override fun light(cap: Int, on: Boolean) {
            if (on) lit += presses.caps[cap] else lit -= presses.caps[cap]
        }
        override fun tick() { felt += "tick" }
        override fun confirm() { felt += "confirm" }
        override fun holds() { felt += "holds" }
        override fun done() { felt += "done" }
        override fun cancel() { felt += "cancel" }

        fun rect(cap: Cap) = place.caps[presses.caps.indexOf(cap)]
        private fun cap(name: String): Cap = when (name) {
            "‹|›" -> Cap.Cursor
            "abc" -> Cap.Letter
            "Fertig" -> Cap.Done
            "Abbrechen" -> Cap.Cancel
            else -> Cap.Write(KEYS.getValue(name))
        }

        fun down(name: String, finger: Long = 1, dx: Float = 0f, sense: TouchSense = TouchSense.KEY) =
            rect(cap(name)).let { presses.down(finger, (it.left + it.right) / 2f + dx, (it.top + it.bottom) / 2f, test.currentTime, sense) }

        fun move(name: String, dx: Float, dy: Float = 0f, finger: Long = 1) =
            rect(cap(name)).let { presses.move(finger, (it.left + it.right) / 2f + dx, (it.top + it.bottom) / 2f + dy) }

        fun up(name: String, finger: Long = 1, dx: Float = 0f, dy: Float = 0f) =
            rect(cap(name)).let { presses.up(finger, (it.left + it.right) / 2f + dx, (it.top + it.bottom) / 2f + dy, test.currentTime) }

        fun tap(name: String, dx: Float = 0f) {
            down(name, dx = dx)
            up(name, dx = dx)
        }

        fun after(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        /** Goes with the finger below [letter] of the row. */
        fun over(letter: Char, lift: Boolean = false) {
            val line = form.letters.lines.indexOfFirst { letter in it }
            val x = (row.x + LetterRow.EDGE + form.letters.cellWidth * form.letters.lines[line].indexOf(letter) + form.letters.cellWidth / 2).value
            val high = if (form.letters == LetterRow.WIDE) 72f else 48f
            val y = (row.y + LetterRow.EDGE).value + high * line + high / 2 + LetterRow.FINGER.value - if (form.letters == LetterRow.WIDE) 4f else 0f
            if (lift) presses.up(1, x, y, test.currentTime) else presses.move(1, x, y)
        }

        val line get() = seen(session.current.typed!!)
        val ticks get() = felt.count { it == "tick" }
    }

    private fun table(window: KeyboardForm = KeyboardForm(1707.dp, 971.dp), session: GraphSession = testSession(), act: Table.() -> Unit) =
        runTest { Table(this, backgroundScope, window, session).act() }

    private val phone = KeyboardForm(412.dp, 915.dp)

    @Test
    fun aKeyWritesAtTheTouch() = table {
        down("x")
        assertEquals("x", line)
        assertEquals(setOf(Cap.Write(GraphKey.X)), lit)
        assertTrue(held.isPressed)
        up("x")
        assertEquals("x", line)
        assertTrue(lit.isEmpty())
        assertFalse(held.isPressed)
        assertEquals(listOf("tick"), felt)
    }

    @Test
    fun twoFastFingersWriteInTheOrderInWhichTheyComeDown() = table {
        down("a", finger = 1)
        down("x²", finger = 2)
        up("a", finger = 1)
        up("x²", finger = 2)
        assertEquals("a·x{2}", line)
        assertEquals(2, ticks)
        // also when the second one is lifted first
        down("+", finger = 3)
        down("3", finger = 4)
        assertEquals(2, lit.size)
        up("3", finger = 4)
        up("+", finger = 3)
        assertEquals("a·x{2}+3", line)
    }

    @Test
    fun slidingToAnotherKeyWritesNothingMore() = table {
        down("7")
        move("7", dx = 96f)
        up("7", dx = 96f)
        assertEquals("7", line)
    }

    @Test
    fun aKeyThatCanDoNothingTakesTheTouchSilently() = table {
        down(")")
        assertTrue(lit.isEmpty())
        assertTrue(felt.isEmpty())
        assertTrue("it lies on the keys all the same", held.isPressed)
        up(")")
        assertEquals("", line)
    }

    @Test
    fun whatEndsSomethingWaitsForTheReleaseAndSlidingOffCancels() = table(phone) {
        down("Fertig")
        assertTrue(felt.isEmpty())
        assertEquals(setOf(Cap.Done), lit)
        move("Fertig", dx = 0f, dy = -90f)
        assertTrue("it goes out where it would do nothing", lit.isEmpty())
        up("Fertig", dy = -90f)
        assertTrue(felt.isEmpty())
        tap("Fertig")
        assertEquals(listOf("confirm", "done"), felt)
        tap("Abbrechen")
        assertEquals(listOf("confirm", "done", "cancel"), felt)
    }

    @Test
    fun fertigLeadsToAMistake() = table {
        session.press("x² − · 3")
        val mistake = session.current.state as LineState.Mistake
        tap("Fertig")
        assertTrue(felt.isEmpty())
        assertEquals("the cursor stands in the gap in which something is missing", mistake.signs.first, session.current.typed!!.cursor)
    }

    @Test
    fun aHeldDeleteGoesOnAndGetsFaster() = table {
        session.press("1 2 3 4 5 6 7 8 9 1 2 3 4 5 6 7 8 9")
        down("⌫")
        assertEquals("123456789" + "12345678", line)
        after(399)
        assertEquals(17, line.length)
        after(1)
        assertEquals(16, line.length)
        after(90 * 8)
        assertEquals("ten are gone", 8, line.length)
        after(90 + 60 * 2)
        assertEquals("after them one every 60 ms", 5, line.length)
        up("⌫")
        after(1000)
        assertEquals(5, line.length)
        session.undo()
        assertEquals("one step for the whole press", 18, line.length)
    }

    @Test
    fun aHeldDeleteStopsAtAnEmptyLineAndOnlyANewPressRemovesIt() = table {
        session.press("x")
        session.addFunction()
        session.press("1 2")
        down("⌫")
        after(3000)
        up("⌫")
        assertEquals(2, session.lines.size)
        assertEquals("", line)
        tap("⌫")
        assertEquals(1, session.lines.size)
    }

    @Test
    fun aHeldCOffersTheOtherLetters() = table {
        session.press("x xⁿ 3").moveCursor(1)
        session.press("−")
        down("c")
        assertEquals("x{3}−c", line)
        after(399)
        assertNull(held.letters)
        after(1)
        assertEquals('c', held.letters?.chosen)
        assertTrue(held.letters!!.offered.toSet().containsAll("cdkmnpqt".toSet()))
        assertEquals("holds", felt.last())
        // below 8 dp it is a finger that lies there
        move("c", dx = 7f)
        assertEquals('c', held.letters?.chosen)
        over('k')
        assertEquals('k', held.letters?.chosen)
        assertEquals("x{3}−k", line)
        val before = ticks
        over('k')
        assertEquals("one tick for each new letter", before, ticks)
        over('m', lift = true)
        assertNull(held.letters)
        assertEquals("x{3}−k", line)
        session.undo()
        assertEquals("it is one step", "x{3}−", line)
    }

    @Test
    fun farAwayFromTheRowTheLetterIsTakenBack() = table {
        session.press("x +")
        down("c")
        after(400)
        over('d')
        assertEquals("x+d", line)
        move("c", dx = 0f, dy = -250f)
        assertNull(held.letters!!.chosen)
        assertEquals("x+", line)
        over('d')
        assertEquals("the finger can come back", "x+d", line)
        move("c", dx = 0f, dy = -250f)
        up("c", dy = -250f)
        assertEquals("also the one the touch wrote is gone", "x+", line)
        assertEquals("", session.usedLetters)
    }

    @Test
    fun withFiveLettersTheRowOffersThoseAlone() = table {
        session.press("a x² + b x + d + k + m")
        down("c")
        assertEquals("c is one too many", "a·x{2}+b·x+d+k+m", line)
        assertTrue(felt.isEmpty())
        after(400)
        assertNull("nothing is chosen until he goes to one that can be", held.letters!!.chosen)
        assertEquals("abdkm".toSet(), held.letters!!.offered.toSet())
        over('n')
        assertNull(held.letters!!.chosen)
        over('k')
        assertEquals('k', held.letters!!.chosen)
        up("c")
        assertEquals("a·x{2}+b·x+d+k+m·k", line)
    }

    @Test
    fun theOneLetterKeyOfAPhoneKeepsWhatWasChosen() = table(phone) {
        down("abc")
        assertEquals("a", line)
        after(400)
        over('m')
        assertEquals("m", line)
        up("abc")
        assertEquals('m', session.letterKey)
        tap("+")
        tap("abc")
        assertEquals("m+m", line)
    }

    @Test
    fun aHeldBracketBecomesABarWhereThatHasNoKey() = table(phone) {
        down("(")
        assertEquals("()", line)
        after(400)
        assertEquals("||", line)
        assertTrue(held.isBar)
        assertEquals(listOf("tick", "holds"), felt)
        up("(")
        assertFalse(held.isBar)
        session.undo()
        assertEquals("", line)
    }

    @Test
    fun onTheWideKeyboardAHeldBracketStaysOne() = table {
        down("(")
        after(2000)
        assertEquals("()", line)
        assertFalse(held.isBar)
    }

    @Test
    fun aTapMovesTheCursorToTheSideThatWasTouched() = table {
        session.press("1 2 3")
        fun cursor() = session.current.typed!!.cursor
        down("‹|›", dx = -30f)
        assertTrue(held.isCursor)
        assertEquals("it could still become a way", 3, cursor())
        up("‹|›", dx = -30f)
        assertFalse(held.isCursor)
        assertEquals(2, cursor())
        tap("‹|›", dx = 30f)
        assertEquals(3, cursor())
        tap("‹|›", dx = 30f)
        assertEquals("at the end it stops, and nothing is felt", 3, cursor())
        assertEquals(2, ticks)
    }

    @Test
    fun slidingTakesTheCursorAlongAPlaceForEveryTwelveDp() = table {
        session.press("1 2 3 4 5 6")
        fun cursor() = session.current.typed!!.cursor
        down("‹|›")
        move("‹|›", dx = -7f)
        move("‹|›", dx = -19f)
        assertEquals(6, cursor())
        move("‹|›", dx = -20f)
        assertEquals(5, cursor())
        move("‹|›", dx = -44f)
        assertEquals(3, cursor())
        move("‹|›", dx = -20f)
        assertEquals("and back", 5, cursor())
        // far beyond the beginning, but the way back begins at once
        move("‹|›", dx = -300f)
        assertEquals(0, cursor())
        move("‹|›", dx = -286f)
        assertEquals(1, cursor())
        up("‹|›", dx = -286f)
        after(1000)
        assertEquals("lifting moves nothing", 1, cursor())
    }

    @Test
    fun aHeldArrowRepeatsUntilTheFingerIsLifted() = table {
        session.press("1 2 3 4 5 6")
        fun cursor() = session.current.typed!!.cursor
        down("‹|›", dx = -30f)
        after(400)
        assertEquals(5, cursor())
        after(180)
        assertEquals(3, cursor())
        up("‹|›", dx = -30f)
        after(500)
        assertEquals(3, cursor())
    }

    @Test
    fun anotherKeyEndsWhatAHeldOneRepeats() = table {
        session.press("1 2 3 4 5 6")
        down("⌫", finger = 1)
        after(400)
        down("7", finger = 2)
        after(1000)
        assertEquals("12347", line)
    }

    @Test
    fun whileAPlaceIsHeldNoKeyAnswers() = table {
        session.press("x − 3")
        assertTrue(session.gripsIn(session.f).isNotEmpty())
        session.grab(session.gripsIn(session.f).last())
        tap("7")
        tap("‹|›", dx = -30f)
        tap("Fertig")
        assertTrue(felt.isEmpty())
        session.drop()
        assertEquals("x−3", line)
    }

    @Test
    fun aHandThatWritesAboveRestsOnTheKeysWithoutWriting() {
        fun sense(mm: Float, pen: PenNear, finger: Boolean = true, rejects: Boolean = true) = TouchSense.of(finger, mm, pen, rejects)
        assertEquals(TouchSense.KEY, sense(9f, PenNear.AWAY))
        assertEquals("a palm is one without a pen too", TouchSense.HAND, sense(23f, PenNear.AWAY))
        assertEquals(TouchSense.HAND, sense(9f, PenNear.WRITES))
        assertEquals(TouchSense.PERHAPS, sense(9f, PenNear.HOVERS))
        assertEquals(TouchSense.HAND, sense(14f, PenNear.HOVERS))
        assertEquals("the pen itself types", TouchSense.KEY, sense(0f, PenNear.WRITES, finger = false))
        assertEquals("he has turned that off", TouchSense.KEY, sense(30f, PenNear.WRITES, rejects = false))
        table {
            down("7", sense = TouchSense.HAND)
            up("7")
            assertEquals("", line)
        }
    }

    @Test
    fun beneathAHoveringPenOnlyAShortTouchOfOneFingerWrites() = table {
        down("7", sense = TouchSense.PERHAPS)
        assertEquals("", line)
        after(200)
        up("7")
        assertEquals("7", line)
        down("8", sense = TouchSense.PERHAPS)
        after(300)
        up("8")
        assertEquals("7", line)
        down("8", sense = TouchSense.PERHAPS)
        presses.spread(1, 15f)
        up("8")
        assertEquals("7", line)
        // two at once are a hand, on every key
        for (key in listOf("8", "‹|›", "Fertig")) {
            down(key, finger = 1, dx = -30f, sense = TouchSense.PERHAPS)
            down("x", finger = 2, sense = TouchSense.PERHAPS)
            up(key, finger = 1, dx = -30f)
            up("x", finger = 2)
            assertEquals("7", line)
            assertEquals(1, session.current.typed!!.cursor)
        }
        assertEquals(listOf("tick"), felt)
        assertFalse(held.isPressed)
    }

    @Test
    fun aTouchThatTurnsOutToBeAPalmTakesItsSignBack() = table {
        session.press("x +")
        down("7")
        assertEquals("x+7", line)
        presses.spread(1, 25f)
        assertEquals("x+", line)
        assertTrue(lit.isEmpty())
        up("7")
        assertEquals("x+", line)
    }

    @Test
    fun whatTakesTheFingerAwayEndsItsPress() = table {
        session.press("1 2 3 4 5 6")
        down("⌫")
        presses.cancelAll()
        after(2000)
        assertEquals("12345", line)
        assertTrue(lit.isEmpty())
        down("Fertig")
        presses.cancel(1)
        up("Fertig")
        assertFalse("done" in felt)
    }

    @Test
    fun aScreenReaderPressesWithoutAFinger() = table {
        fun click(key: GraphKey) = presses.click(presses.caps.indexOf(Cap.Write(key)))
        assertTrue(click(GraphKey.X))
        assertFalse(click(GraphKey.CLOSE))
        assertEquals("x", line)
        assertTrue(presses.click(presses.caps.indexOf(Cap.Done)))
        assertEquals(listOf("tick", "confirm", "done"), felt)
    }

    @Test
    fun aStepIsTwelveDpAfterTheFirstEight() {
        val steps = listOf(0f, 8f, 19f, 20f, 31f, 32f, -20f, -31f, -44f).map(KeyPresses::stepsOf)
        assertEquals(listOf(0, 0, 0, 1, 1, 2, -1, -1, -3), steps)
    }

    /** Between two keys there is no place that does nothing, and none that belongs to a key further away. */
    @Test
    fun halfOfEveryGapBelongsToTheKeyBesideIt() {
        for (form in listOf(KeyboardForm(1707.dp, 971.dp), KeyboardForm(1067.dp, 1610.dp), phone, KeyboardForm(915.dp, 412.dp))) {
            val place = KeysPlace(form, 1, Density(1f))
            for ((i, cap) in place.caps.withIndex()) {
                val half = form.gap.value / 2 - .6f
                val y = (cap.top + cap.bottom) / 2f
                val x = (cap.left + cap.right) / 2f
                assertEquals(i, place.capAt(x, y))
                assertEquals(i, place.capAt(cap.left - half, y))
                assertEquals(i, place.capAt(cap.right + half, y))
                assertEquals(i, place.capAt(x, cap.top - half))
                assertEquals(i, place.capAt(x, cap.bottom + half))
            }
            // the last column goes on to the edge of the window
            val last = place.caps.maxBy { it.right }
            assertEquals(last, place.caps[place.capAt(form.width.value - 1f, (last.top + last.bottom) / 2f)])
            assertEquals(form.width.value.toInt(), place.reach.right)
        }
    }
}

package de.finnbusse.betternotes.feature.editor.graph

import android.content.Context
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** Where the signs of a formula stand: under the finger, below each other and in another size. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetFormulaTest {
    private val density = Density(1.5f)
    private val type = FormulaType(TextMeasurer(createFontFamilyResolver(ApplicationProvider.getApplicationContext<Context>()), density, LayoutDirection.Ltr), density)

    private fun formula(keys: String): Formula = testSession().press(keys).f.formula
    private fun set(keys: String, size: Float = 90f, column: Float = 0f, lead: Lead = Lead.Function('f')) =
        SetFormula(type, size, lead, formula(keys), ',', cursor = true, column = column)

    /** The height of a finger that means the sign beside gap [gap]. */
    private fun SetFormula.middle(gap: Int) = cursorRaise(gap) + 90f * if (cursorRaise(gap) > 0f) .25f else .3f

    @Test
    fun aTapOnAGapFindsThisGap() {
        for (keys in listOf("x² − 3", "2 sin x + 1", "0 , 5 x xⁿ 3", "| x − 2 ) + 1", "a x² + b x + c", "e xⁿ − k x")) {
            val set = set(keys)
            for (gap in 0..formula(keys).signs.size) {
                val found = set.gapAt(set.x(gap), set.middle(gap))
                // where a sign begins that takes no room of its own, two gaps are one place
                assertTrue("$keys: $gap is $found", found == gap || set.x(found) == set.x(gap) && set.cursorRaise(found) == set.cursorRaise(gap))
            }
        }
    }

    @Test
    fun gapsNeverGoBack() {
        for (keys in listOf("√ x + 1 ) / 2", "1 / 2 x", "3 a x · 4", "| x )", "π x xⁿ 1 0", "ln x ) − e")) {
            val set = set(keys)
            for (gap in 1..formula(keys).signs.size) assertTrue("$keys at $gap", set.x(gap) >= set.x(gap - 1))
            assertTrue("$keys ends behind its last gap", set.width >= set.x(formula(keys).signs.size))
        }
    }

    /** So a line on its way to another size can be scaled instead of being set again. */
    @Test
    fun inAnotherSizeEverythingStandsInTheSameProportion() {
        val large = set("0 , 5 x xⁿ 3 − 2 x + 1", size = 90f)
        val small = set("0 , 5 x xⁿ 3 − 2 x + 1", size = 45f)
        for (gap in 0..formula("0 , 5 x xⁿ 3 − 2 x + 1").signs.size) assertEquals("gap $gap", large.x(gap) / 2, small.x(gap), .4f)
        assertEquals(large.width / 2, small.width, .4f)
    }

    @Test
    fun linesBelowEachOtherShareTheColumnOfTheirEquals() {
        val leads = listOf(Lead.Function('f'), Lead.Function('g'), Lead.Derivative('f', equals = true), Lead.Place)
        val begins = leads.map { set("2 x", column = SetFormula.COLUMN_WITH_DERIVATIVE, lead = it).x(0) }
        for (begin in begins) assertEquals(begins.first(), begin, .01f)
        assertTrue("the longest name ends before it", SetFormula(type, 90f, Lead.Derivative('g', equals = false), null, ',', cursor = false).width < SetFormula.COLUMN_WITH_DERIVATIVE * 90f)
    }

    /** A cursor beside a bar must not be taken for another one. */
    @Test
    fun aBarOfAnAbsoluteValueHasRoomOnBothSides() {
        val set = set("| x )")
        assertEquals(.45f * 90, set.x(1) - set.x(0), .01f)
        assertEquals(.45f * 90, set.x(3) - set.x(2), .01f)
    }

    @Test
    fun theGroundOfANumberLiesBehindAllOfItAndCoversNoNeighbour() {
        val set = set("1 2 − 3 4")
        val first = set.ground(0..1)
        val second = set.ground(2..4)
        assertTrue(first.left < set.x(0) && first.right > set.x(2))
        assertTrue(second.left < set.x(3) && second.right > set.x(5))
        val minus = second.left + .115f * 90
        assertTrue("$first and $minus", first.right < minus)
        assertTrue("digits are .69 em high and stand on the line", first.top < -.69f * 90 && first.bottom > 0)
        assertEquals((first.left + first.right) / 2, set.middle(0..1), .05f * 90)
    }

    /** So much is left of the ink and so much right of it. */
    @Test
    fun theGroundHasTheSameAirOnBothSides() {
        val set = set("7 x + 7 · 2")
        val near = set.ground(0..0)
        val free = set.ground(3..3)
        // a digit has .05 em of its own at each side
        fun air(box: Rect, from: Int) = set.x(from) - box.left to box.right - set.x(from + 1)
        val (left, right) = air(near, 0)
        assertTrue("the x stands close, so there is less at the left too: $left and $right", left < .11f * 90 && left - right < .06f * 90)
        val (before, after) = air(free, 3)
        assertEquals("nothing is near", before, after, .02f * 90)
        assertTrue(before > left)
    }

    @Test
    fun largeNumbersStandInGroupsOfThree() {
        val eight = set("8 8").let { it.x(1) - it.x(0) }
        val comma = set("8 , 8").let { it.x(2) - it.x(1) }
        fun groups(keys: String): String {
            val set = set(keys)
            return keys.split(' ').withIndex().joinToString("") { (i, key) -> key + if (set.x(i + 1) - set.x(i) > (if (key == ",") comma else eight) * 1.1f) " " else "" }
        }
        assertEquals("four digits are read at a glance", "8888", groups("8 8 8 8"))
        assertEquals("88 888", groups("8 8 8 8 8"))
        assertEquals("888 888", groups("8 8 8 8 8 8"))
        assertEquals("8 888 888", groups("8 8 8 8 8 8 8"))
        assertEquals("only in front of the comma", "88 888,88888", groups("8 8 8 8 8 , 8 8 8 8 8"))
        val gap = set("8 8 8 8 8")
        assertEquals("a tap on it finds the cursor there", 2, gap.gapAt(gap.x(2), gap.middle(2)))
    }

    /** The end of an exponent and what comes behind it share a place: the height of the tap decides. */
    @Test
    fun anExponentIsMeantByATapAboveTheLetters() {
        val set = set("x xⁿ 3")
        val end = formula("x xⁿ 3").signs.size
        val above = set.middle(end - 1)
        assertTrue(set.isRaised(above) && !set.isRaised(set.middle(end)))
        assertEquals("behind the raised 3", end - 1, set.gapAt(set.x(end), above))
        assertEquals("behind the whole", end, set.gapAt(set.x(end), set.middle(end)))
    }
}

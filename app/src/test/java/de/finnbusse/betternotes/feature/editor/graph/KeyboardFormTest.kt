package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the keyboard stands in windows of all sizes. */
class KeyboardFormTest {
    private class Row(
        val width: Int, val height: Int, val inset: Int, val shape: KeyboardShape,
        val capWidth: Double, val capHeight: Int, val keyboard: Int, val lines: Int,
    ) {
        val form = KeyboardForm(width.dp, height.dp, inset.dp)
    }

    private val table = listOf(
        Row(1707, 971, 0, KeyboardShape.BESIDE, 88.0, 72, 344, 5),
        Row(1366, 1024, 0, KeyboardShape.BESIDE, 80.0, 72, 344, 5),
        Row(1280, 800, 0, KeyboardShape.BESIDE, 72.0, 60, 288, 4),
        Row(1067, 1610, 0, KeyboardShape.STACK, 100.0, 64, 432, 6),
        Row(853, 971, 0, KeyboardShape.STACK, 77.0, 56, 400, 2),
        Row(1024, 768, 0, KeyboardShape.STACK, 95.0, 48, 360, 1),
        Row(412, 915, 24, KeyboardShape.PHONE, 51.3, 48, 412, 2),
        Row(360, 780, 24, KeyboardShape.PHONE, 44.0, 48, 412, 1),
        Row(915, 412, 0, KeyboardShape.SIDE, 49.0, 54, 412, 2),
    )

    private fun assertDp(message: String, expected: Double, actual: Dp) = assertEquals(message, expected, actual.value.toDouble(), 0.5)

    @Test
    fun theWindowDecidesFormCapsAndHeight() {
        for (row in table) {
            val name = "${row.width} x ${row.height}"
            assertEquals(name, row.shape, row.form.shape)
            assertDp("$name width of a cap", row.capWidth, row.form.capWidth)
            assertDp("$name height of a cap", row.capHeight.toDouble(), row.form.capHeight(1))
            assertDp("$name keyboard", row.keyboard.toDouble(), row.form.heightInWindow(1))
            assertEquals("$name lines in view", row.lines, row.form.linesInView)
        }
    }

    @Test
    fun formsChangeWhereTheWindowBecomesTooSmall() {
        fun shape(width: Int, height: Int) = KeyboardForm(width.dp, height.dp).shape
        assertEquals(KeyboardShape.BESIDE, shape(1279, 480))
        assertEquals(KeyboardShape.STACK, shape(1278, 480))
        assertEquals(KeyboardShape.STACK, shape(600, 480))
        assertEquals(KeyboardShape.PHONE, shape(599, 480))
        assertEquals("a low window has no room below the page", KeyboardShape.SIDE, shape(1707, 479))
    }

    @Test
    fun noCapIsTooWideOrTooNarrow() {
        for (width in 360..2600) for (height in listOf(400, 560, 780, 1000, 1700)) {
            if (height < 480 && width < 396) continue // no phone is as small as that when it lies down
            val form = KeyboardForm(width.dp, height.dp)
            val isTight = form.shape == KeyboardShape.SIDE && width < 594
            assertTrue("$width x $height: ${form.capWidth}", form.capWidth in (if (isTight) 40.dp else 44.dp)..100.dp)
            assertTrue("$width x $height: the lines are at least as wide as a phone", form.linesWidth >= 344.dp - 1.dp || form.shape == KeyboardShape.PHONE || isTight)
            assertTrue("$width x $height", form.blockLeft >= 7.9.dp && form.blockLeft + form.blockWidth <= width.dp - 7.9.dp)
        }
    }

    /** A window of a tablet that has been made small: low, and not as wide as a phone that lies. */
    @Test
    fun atTheSideAThirdOfTheWindowIsLeftToThePage() {
        for (width in 498..2000) KeyboardForm(width.dp, 420.dp).let { assertTrue("$width: ${it.surface}", width.dp - it.surface >= width.dp / 3 - .01.dp) }
        assertEquals("a phone that lies keeps its keys", 396.dp, KeyboardForm(594.dp, 412.dp).surface)
        assertEquals("they do not become smaller than a finger finds", 40f, KeyboardForm(440.dp, 420.dp).capWidth.value, .4f)
    }

    @Test
    fun furtherLinesMakeItHigherOnlyWhereTheyStandAboveTheKeys() {
        val beside = KeyboardForm(1707.dp, 971.dp)
        assertEquals(344.dp, beside.heightInWindow(9))
        val stack = KeyboardForm(1067.dp, 1610.dp)
        assertEquals(listOf(432.dp, 496.dp, 560.dp), (1..3).map { stack.heightInWindow(it) })
        assertEquals("never higher than half of the window", stack.heightInWindow(6), stack.heightInWindow(7))
        val phone = KeyboardForm(412.dp, 915.dp, 24.dp)
        assertEquals("the second line takes 40, for both become lower", listOf(412.dp, 452.dp, 452.dp), (1..3).map { phone.heightInWindow(it) })
        // the keys never move: from the lower edge they stand where they stood
        for (form in listOf(stack, phone)) for (lines in 1..form.linesInView) {
            assertEquals(form.heightInWindow(1) - form.blockTop(1), form.heightInWindow(lines) - form.blockTop(lines))
        }
        val side = KeyboardForm(915.dp, 412.dp)
        assertEquals("there the caps give way", listOf(54.dp, 45.dp, 45.dp), (1..3).map { side.capHeight(it) })
        assertEquals(396.dp, side.surface)
    }

    @Test
    fun allPartsFitIntoTheHeight() {
        for (row in table) for (lines in 1..row.form.linesInView) {
            val form = row.form
            val name = "${row.width} x ${row.height}, $lines"
            val end = form.blockTop(lines) + form.blockHeight(lines) + form.padding + form.inset
            // at the side a cap is as high as whole dp allow
            val rest = (form.heightInWindow(lines) - end).value
            assertTrue("$name: $rest", rest in -0.01f..(if (form.shape == KeyboardShape.SIDE) 5f else 0.01f))
            assertTrue(name, form.slotMiddle(lines) - 24.dp >= form.padding)
        }
    }

    @Test
    fun theCapsOfALargeTabletLieWhereTheyWereDrawn() {
        val form = KeyboardForm(1707.dp, 971.dp)
        val caps = form.block.caps.zip(form.capsIn(1f, 1)).associate { (cell, at) -> cell.cap to at.translate(form.blockLeft.value.toInt(), 0) }
        fun left(key: String) = caps.getValue(Cap.Write(KEYS.getValue(key))).left
        assertEquals(listOf(774, 870, 966, 1062, 1166, 1262, 1358, 1462, 1566), listOf("x", "x²", "xⁿ", "√", "7", "8", "9", "/", "⌫").map { left(it) })
        assertEquals(88, caps.getValue(Cap.Write(GraphKey.X)).width)
        fun size(cap: Cap) = caps.getValue(cap).let { it.width to it.height }
        assertEquals(125 to 152, size(Cap.Write(GraphKey.DELETE)))
        assertEquals(125 to 72, size(Cap.Cursor))
        assertEquals(125 to 72, size(Cap.Done))
        assertEquals(184 to 72, size(Cap.Write(GraphKey.D0)))
        assertEquals(917.0, form.blockWidth.value.toDouble(), 0.5)
        assertEquals(312.dp, form.blockHeight(1))
        assertEquals(734.dp.value, form.linesWidth.value, 0.5f)
    }

    @Test
    fun allGapsAreTheSameOnTheScreen() {
        for (row in table) for (density in listOf(1f, 1.5f, 2f, 2.625f, 3f)) {
            val form = row.form
            val at = form.block.caps.zip(form.capsIn(density, 1))
            val gaps = HashSet<Int>()
            val wide = HashSet<Int>()
            for ((a, box) in at) for ((b, next) in at) {
                if (b.column == a.lastColumn + 1 && b.row <= a.lastRow && b.lastRow >= a.row) (if (b.column in form.block.groups) wide else gaps) += next.left - box.right
                if (b.row == a.lastRow + 1 && b.column <= a.lastColumn && b.lastColumn >= a.column) gaps += next.top - box.bottom
            }
            assertEquals("${row.width} at $density: $gaps", 1, gaps.size)
            assertTrue("${row.width} at $density: $wide", wide.size <= 1)
        }
    }

    @Test
    fun everyKeyIsOnTheWideBlockAndEveryButOnTheNarrowOne() {
        fun written(block: KeyBlock) = block.caps.map { it.cap }.filterIsInstance<Cap.Write>().map { it.key }
        val wide = written(KeyBlock.WIDE)
        assertEquals("no key twice", wide.size, wide.toSet().size)
        val held = setOf(GraphKey.CLEAR) + GraphKey.entries.filter { it.isLetter }
        assertEquals(GraphKey.entries.toSet() - held, wide.toSet() - held)
        assertEquals("three letters of their own", listOf(GraphKey.A, GraphKey.B, GraphKey.C), wide.filter { it.isLetter })
        assertFalse(KeyBlock.WIDE.caps.any { it.cap == Cap.Cancel || it.cap == Cap.Letter })
        val narrow = written(KeyBlock.NARROW)
        assertEquals("|x| is a held bracket, e and π have their keys", wide.toSet() - setOf(GraphKey.BAR, GraphKey.A, GraphKey.B, GraphKey.C), narrow.toSet())
        assertTrue(KeyBlock.NARROW.caps.map { it.cap }.containsAll(listOf(Cap.Letter, Cap.Cursor, Cap.Cancel, Cap.Done)))
        for (block in KeyBlock.entries) {
            val cells = block.caps.sumOf { (it.lastColumn - it.column + 1) * (it.lastRow - it.row + 1) }
            assertEquals("no cell is empty", block.rows * block.columns, cells)
        }
        assertEquals("groups end after letters and functions, digits, operators", listOf(4, 7, 8), KeyBlock.WIDE.groups)
    }

    @Test
    fun oneFunctionAloneIsWrittenLarge() {
        for ((form, field, type) in listOf(
            Triple(KeyboardForm(1707.dp, 971.dp), 152.dp, 60.dp),
            Triple(KeyboardForm(1280.dp, 800.dp), 128.dp, 50.dp),
            Triple(KeyboardForm(1280.dp, 600.dp), 104.dp, 40.dp),
        )) {
            val grid = form.grid(1, pale = true)
            assertEquals(field to type, grid.first!!.field to grid.first!!.type)
            assertEquals("the pale line stands in the third row of the keys", form.capHeight(1).value * 2.5f + form.gap.value * 2, grid.middle(1).value, 2f)
            assertFalse(grid.rolls)
        }
        val grid = KeyboardForm(1707.dp, 971.dp).grid(1, pale = true)
        // an equals sign has its middle .223 of its type above the base line
        assertEquals("the equals sign in the window of a large tablet", 726.3f, 971 - 344 + 16 + grid.middle(0).value + (LineGrid.BASE - .223f) * grid.first!!.type.value, 0.5f)
        for (form in listOf(KeyboardForm(1067.dp, 1610.dp), KeyboardForm(412.dp, 915.dp), KeyboardForm(915.dp, 412.dp))) assertNull(form.grid(1).first)
    }

    @Test
    fun moreLinesStandOnTheRowsOfTheKeysAsLongAsTheyFit() {
        fun of(height: Int, items: Int) = KeyboardForm(1300.dp, height.dp).grid(items - 1, pale = true, isAlone = false).let { listOf(it.pitch, it.type, it.rolls) }
        assertEquals(listOf(80.dp, 44.dp, false), of(971, 2))
        assertEquals(listOf(80.dp, 44.dp, false), of(971, 3))
        assertEquals(listOf(60.dp, 36.dp, false), of(971, 4))
        assertEquals(listOf(48.dp, 30.dp, false), of(971, 5))
        assertEquals(listOf(48.dp, 30.dp, true), of(971, 6))
        assertEquals(listOf(68.dp, 38.dp, false), of(800, 3))
        assertEquals(listOf(51.dp, 32.dp, false), of(800, 4))
        assertEquals(listOf(48.dp, 30.dp, true), of(800, 5))
        assertEquals(listOf(56.dp, 32.dp, false), of(600, 3))
        assertEquals(listOf(48.dp, 30.dp, true), of(600, 4))
        assertEquals("fields are 8 apart, dense ones 4", listOf(72.dp, 56.dp, 44.dp), listOf(3, 4, 5).map { KeyboardForm(1707.dp, 971.dp).grid(it, isAlone = false).field })
        val stack = KeyboardForm(1067.dp, 1610.dp).grid(3)
        assertEquals(listOf(64.dp, 40.dp, false), listOf(stack.pitch, stack.type, stack.rolls))
        val phone = KeyboardForm(412.dp, 915.dp, 24.dp)
        assertEquals(listOf(56.dp to 30.dp, 48.dp to 30.dp), listOf(1, 2).map { phone.grid(it).let { grid -> grid.pitch to grid.type } })
        assertTrue(phone.grid(3).rolls)
    }

    @Test
    fun withARealKeyboardOnlyTheLinesStay() {
        val form = KeyboardForm(1707.dp, 971.dp, hasKeys = false)
        assertEquals(listOf(104.dp, 184.dp, 196.dp, 252.dp), (1..4).map { form.heightInWindow(it) })
        assertFalse("what can be added is a chip there", form.isRoomy)
        assertEquals("the chips stand in the row of the last line", 104.dp / 2, form.slotMiddle(1))
        assertEquals(16.dp + 80.dp + 36.dp, form.slotMiddle(2))
        assertNull(form.grid(1).first)
        assertEquals(44.dp, form.grid(1).type)
        val stack = KeyboardForm(1067.dp, 1610.dp, hasKeys = false)
        assertEquals("the lines, and the chips 12 below their field", 32.dp + 64.dp + 48.dp + 6.dp, stack.heightInWindow(1))
        val low = KeyboardForm(915.dp, 412.dp, hasKeys = false)
        assertEquals("the page is above it on a phone lying down too", KeyboardShape.STACK, low.shape)
        assertEquals(915.dp to 142.dp, low.surface to low.heightInWindow(1))
        for (width in 1279..2600 step 7) for (scale in listOf(1f, 1.3f, 2f)) KeyboardForm(width.dp, 800.dp, typeScale = scale, hasKeys = false).let {
            assertEquals("$width: between the field and the chips", 12f, (it.slotLeft - it.linesLeft - it.linesWidth).value, .01f)
            assertTrue("$width at $scale: ${it.linesWidth}", it.linesWidth >= 400.dp)
        }
    }

    /** With a line that is cut in half, half of a sign of the line above would stand over the first one. */
    @Test
    fun whatIsInViewAreWholeLines() {
        for (row in table) for (scale in listOf(1f, 2f)) for (items in 1..14) {
            val form = row.form.copy(typeScale = scale)
            val grid = form.grid(items, isAlone = false)
            val name = "${row.width} x ${row.height}, $items lines at $scale"
            val seen = form.linesHeight(items)
            if (items <= form.linesInView) assertTrue(name, seen >= grid.height(items) - .01.dp) else {
                val lines = (seen - grid.field) / grid.pitch + 1
                assertEquals("$name: $lines", lines.roundToInt().toFloat(), lines, .001f)
            }
            assertTrue("$name: they end above the chips", form.padding + seen <= form.slotMiddle(items) - form.chip / 2)
        }
    }

    @Test
    fun theNextFunctionHasALineAsLongAsThereIsRoomForOne() {
        val large = KeyboardForm(1707.dp, 971.dp)
        assertEquals(listOf(true, true, true, true, false, false), (1..6).map { large.showsNext(it) })
        assertEquals(listOf(true, true, true, false), (1..4).map { KeyboardForm(1280.dp, 800.dp).showsNext(it) })
        assertFalse(KeyboardForm(412.dp, 915.dp).showsNext(1))
        assertFalse(large.copy(hasKeys = false).showsNext(1))
    }

    /** The middle of digits lies a little above that of the cap, by the same part of their size everywhere. */
    @Test
    fun facesStayInTheMiddleOfTheirCapsHoweverLargeTheyAre() {
        for (row in table) for (scale in listOf(1f, 1.3f, 2f)) for (lines in 1..row.form.linesInView) {
            val form = row.form.copy(typeScale = scale)
            // a digit has 30 dp on a cap 72 dp high and is .7 of that high
            val above = 30 * .35f * form.faces(lines) - form.faceBase(lines).value
            assertEquals("${row.width} x ${row.height}, $lines, $scale", (if (form.isSmall) 2.4f else 1.5f) * form.faces(lines), above, 0.01f)
        }
        assertEquals("in the window of a large tablet they stand where they were drawn", .625f * 72, 36 + KeyboardForm(1707.dp, 971.dp).faceBase(1).value, .01f)
    }

    @Test
    fun largeTypeMakesRowsOfTypeHigherButNotTheCaps() {
        val plain = KeyboardForm(1707.dp, 971.dp)
        val large = plain.copy(typeScale = 2f)
        assertEquals(plain.heightInWindow(1), large.heightInWindow(1))
        assertEquals(plain.capWidth to plain.capHeight(1), large.capWidth to large.capHeight(1))
        assertEquals(listOf(1.3f, 1.25f, 1.14f), listOf(large.words, large.done, large.formulas))
        assertEquals(44.dp to 52.dp, plain.chip to large.chip)
        assertEquals("large already", 63f, large.grid(1).first!!.type.value, 0.01f)
        assertEquals(44 * 1.14f, large.grid(2).type.value, 0.01f)
        val phone = KeyboardForm(412.dp, 915.dp, 24.dp)
        assertEquals("a line and the chips take 8 dp more", phone.heightInWindow(1) + 16.dp, phone.copy(typeScale = 2f).heightInWindow(1))
        assertEquals("where no line can be higher formulas stay as they are", 30.dp, KeyboardForm(915.dp, 412.dp, typeScale = 2f).grid(1).type)
    }

    @Test
    fun theLettersOverAKeyGrowWithTheTypeAsFarAsTheWindowHasRoom() {
        val large = KeyboardForm(1707.dp, 971.dp, typeScale = 2f)
        assertEquals(48 * 1.3f, large.letterCell.value, .01f)
        val phone = KeyboardForm(412.dp, 915.dp, typeScale = 2f)
        assertEquals("five of them and the edges fill the window", 412f - 16 - 8, phone.letterCell.value * 5, .01f)
        assertEquals(48 * 1.3f, phone.letterHigh.value, .01f)
        for (form in listOf(large, phone, KeyboardForm(1280.dp, 800.dp, typeScale = 2f), KeyboardForm(915.dp, 412.dp, typeScale = 2f))) {
            val at = form.lettersAt(1)
            assertTrue("$form", at.x >= 7.99.dp && at.x + form.letters.width(form.letterCell) <= form.width - 7.99.dp)
            assertTrue("$form", form.height - form.heightInWindow(1) + at.y >= 0.dp)
            // the finger is over the middle of a cell of the lowest line
            val row = form.letters
            val y = row.height(form.capHeight(1), form.letterHigh) - 10.dp + LetterRow.FINGER
            assertEquals(row.lines.last()[2], row.letterAt(LetterRow.EDGE + form.letterCell * 2.5f, y, form.capHeight(1), form.letterCell, form.letterHigh))
        }
    }

    @Test
    fun theRowOfLettersStandsOverItsKeyAndInTheWindow() {
        val form = KeyboardForm(1707.dp, 971.dp)
        // c over the key c, as high as a cap, over the row of keys above
        assertEquals(DpOffset(966.dp + 20.dp - 4.dp, 16.dp + 160.dp), form.lettersAt(1).let { DpOffset(it.x.value.toInt().dp, it.y) })
        assertEquals(392.dp, form.letters.width)
        val phone = KeyboardForm(360.dp, 780.dp, 24.dp)
        assertEquals(328.dp to 104.dp, phone.letters.width to phone.letters.height(48.dp))
        assertEquals("its left edge at the key", phone.blockLeft, phone.lettersAt(1).x)
        val narrow = KeyboardForm(600.dp, 1000.dp)
        assertTrue(narrow.lettersAt(1).x + narrow.letters.width <= 592.dp)
        val small = KeyboardForm(320.dp, 640.dp)
        assertEquals("a window narrower than the row gets narrower cells", 8.dp, small.lettersAt(1).x)
        assertEquals(304.0, small.letters.width(small.letterCell).value.toDouble(), .01)
    }

    /** "1 cm auf der x-Achse sind": the value moves on as the words in front of it get larger, but keeps its own room. */
    @Test
    fun theValueOfAUnitMakesRoomForLargeWords() {
        fun value(width: Int, height: Int, scale: Float) = KeyboardForm(width.dp, height.dp, typeScale = scale).run { value to linesWidth }
        assertEquals(236.dp, value(1707, 971, 1f).first)
        assertEquals(236f * 1.3f, value(1707, 971, 2f).first.value, .01f)
        for ((width, height) in listOf(1280 to 800, 1067 to 1610, 412 to 915, 360 to 780, 915 to 412)) {
            val (usual, _) = value(width, height, 1f)
            val (large, room) = value(width, height, 2f)
            assertTrue("$width: $large", large >= usual)
            assertTrue("$width: $large of $room", large == usual || room - large >= 131.dp)
        }
    }

    @Test
    fun theLetterAboveTheFingerIsChosen() {
        val row = LetterRow.WIDE
        fun at(x: Int, y: Int) = row.letterAt(x.dp, y.dp, 72.dp)
        assertEquals("cdkmnpqt", (0..7).map { at(4 + 48 * it + 24, 36 + 56) }.joinToString(""))
        assertEquals("the finger is still on its key", 'c', at(28, 110))
        assertEquals("one cell beyond the end is near enough", 't', at(392 + 40, 92))
        assertNull(at(392 + 60, 92))
        assertNull(at(-60, 92))
        assertEquals('c', at(28, 56 - 60))
        assertNull("far above", at(28, 56 - 70))
        val phone = LetterRow.NARROW
        assertEquals(listOf('a', 'k', 'm', 't'), listOf(36 to 28, 292 to 28, 36 to 80, 292 to 80).map { (x, y) -> phone.letterAt(x.dp, (y + 56).dp, 48.dp) })
        assertEquals("with narrower cells", 'k', phone.letterAt(280.dp, 84.dp, 48.dp, 59.2f.dp))
        assertEquals("all but r and s, which only a real keyboard has", (Formula.LETTERS.toSet() - setOf('r', 's')), phone.lines.joinToString("").toSet())
    }
}

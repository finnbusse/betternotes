package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import kotlin.math.floor
import kotlin.math.min as least
import kotlin.math.roundToInt

// How the formula keyboard stands in its window. Only the size of the window decides, never the device.
// Everything here follows from numbers, so that the panel, the page behind it and the tests work with the same ones.

/** What a cap of the keyboard does. */
@Immutable
internal sealed interface Cap {
    /** It writes, or deletes. */
    data class Write(val key: GraphKey) : Cap

    /** Where there is room for one letter only: it writes [GraphSession.letterKey]. */
    data object Letter : Cap

    /** ‹ | › */
    data object Cursor : Cap
    data object Cancel : Cap

    /** "Fertig" */
    data object Done : Cap
}

/** Where a cap lies in its block, in rows and columns counted from 0. A cap can go over several cells. */
@Immutable
internal data class CapCells(val cap: Cap, val column: Int, val row: Int, val lastColumn: Int, val lastRow: Int)

/**
 * Which keys there are and in which order.
 *
 * @property groups after so many columns the gap is wider
 * @property last how many times as wide as the others the last column is
 */
internal enum class KeyBlock(text: String, val groups: List<Int>, val last: Float) {
    /** With *a*, *b* and *c* at places of their own, so that nobody has to look for them. */
    WIDE(
        """
        x   x²  xⁿ  √   7   8   9   /   del
        (   )   |x| e   4   5   6   ·   del
        sin cos tan ln  1   2   3   −   cur
        a   b   c   π   0   0   ,   +   ok
        """,
        groups = listOf(4, 7, 8), last = 1.42f,
    ),
    NARROW(
        """
        x   x²  xⁿ  7   8   9   del
        √   (   )   4   5   6   /
        sin cos tan 1   2   3   ·
        e   ln  π   0   ,   +   −
        abc cur cur no  no  ok  ok
        """,
        groups = emptyList(), last = 1f,
    ),
    ;

    private val names = text.trim().lines().map { it.trim().split(Regex(" +")) }
    val rows: Int = names.size
    val columns: Int = names.first().size

    /** All caps, row by row. A name that stands in several cells is one cap over all of them. */
    val caps: List<CapCells> = names.flatten().distinct().map { name ->
        val cells = names.indices.flatMap { row -> names[row].indices.filter { names[row][it] == name }.map { it to row } }
        CapCells(cap(name), cells.minOf { it.first }, cells.minOf { it.second }, cells.maxOf { it.first }, cells.maxOf { it.second })
    }

    private fun cap(name: String): Cap = when (name) {
        "abc" -> Cap.Letter
        "cur" -> Cap.Cursor
        "no" -> Cap.Cancel
        "ok" -> Cap.Done
        "x²" -> Cap.Write(GraphKey.SQUARE)
        "xⁿ" -> Cap.Write(GraphKey.POWER)
        "|x|" -> Cap.Write(GraphKey.BAR)
        "(" -> Cap.Write(GraphKey.OPEN)
        ")" -> Cap.Write(GraphKey.CLOSE)
        "del" -> Cap.Write(GraphKey.DELETE)
        else -> Cap.Write(GraphKey.entries.first { it.char?.toString() == name || it.opens == name })
    }
}

/** The letters a held letter key offers, in one line or two. The first cell stands over the key it comes from. */
internal enum class LetterRow(val lines: List<String>, val cellWidth: Dp, val cellHeight: Dp, val corner: Dp) {
    WIDE(listOf("cdkmnpqt"), 48.dp, 72.dp, 18.dp),
    NARROW(listOf("abcdk", "mnpqt"), 64.dp, 48.dp, 24.dp),
    ;

    val width: Dp get() = width(cellWidth)

    /** With cells of [cell], narrower than usual in a narrow window. */
    fun width(cell: Dp): Dp = cell * lines.first().length + EDGE * 2

    /** On a cap of [cap] in the wide block it is as high as that, so that it covers one row of keys. The other one has cells [high] high. */
    fun height(cap: Dp, high: Dp = cellHeight): Dp = if (this == WIDE) cap else high * lines.size + EDGE * 2

    /**
     * The letter chosen by a finger at ([x], [y]), seen from the upper left corner of the row; [cap] and
     * [high] as in [height], [cell] as in [width]. What counts is a point above the finger, so that it never
     * covers the letter it chooses. Null where nothing is: too far above the row or beside it.
     */
    fun letterAt(x: Dp, y: Dp, cap: Dp, cell: Dp = cellWidth, high: Dp = cellHeight): Char? {
        val at = y - FINGER
        if (at < -BEYOND || x < EDGE - cell || x > width(cell) - EDGE + cell) return null
        val line = lines[floor((at - EDGE) / ((height(cap, high) - EDGE * 2) / lines.size)).toInt().coerceIn(lines.indices)]
        return line[floor((x - EDGE) / cell).toInt().coerceIn(line.indices)]
    }

    companion object {
        /** Between the cells and the edge of the row. */
        val EDGE = 4.dp

        /** So far above the finger lies the point that counts. */
        val FINGER = 56.dp

        /** Farther than this above the row nothing is chosen. */
        val BEYOND = 64.dp

        /** So far the finger has to move before it chooses anything but the letter of its key. */
        val SLOP = 8.dp
    }
}

internal enum class KeyboardShape {
    /** The lines at the left of the keys. */
    BESIDE,

    /** The lines above them. */
    STACK,

    /** The same with fewer and larger keys. */
    PHONE,

    /** A phone lying down: at the right edge, as high as the window. */
    SIDE,
}

/**
 * How the lines stand.
 *
 * @property pitch from one line to the next
 * @property field height of the ground below the line with the cursor
 * @property type size of the formulas in dp; [least] is how small one may become before it rolls sideways
 * @property first pitch of the first line, where that stands alone
 * @property rolls not all lines are in view at once
 */
@Immutable
internal data class LineGrid(val pitch: Dp, val field: Dp, val type: Dp, val least: Dp, val first: LineAlone?, val rolls: Boolean) {
    /** The middle of line [line], from the top of the first one, before it has rolled. */
    fun middle(line: Int): Dp = if (first == null) pitch * line + field / 2 else if (line == 0) first.field / 2 else first.field + GAP + pitch * (line - 1) + field / 2

    /** How high all of [lines] lines are. */
    fun height(lines: Int): Dp = middle(lines - 1) + (if (lines == 1 && first != null) first.field else field) / 2

    companion object {
        /** Between a line that stands alone and the pale one below it. */
        private val GAP = 8.dp

        /** The base line of every formula lies so far below the middle of its line, in parts of its type. */
        const val BASE = 0.344f

        /** Height of the cursor in parts of the type. */
        const val CURSOR = 1.12f
    }
}

/** One function alone is written large. */
@Immutable
internal data class LineAlone(val field: Dp, val type: Dp, val least: Dp)

/**
 * The formula keyboard in a window of [width] x [height] with a system bar of [inset] at its lower edge.
 *
 * @property typeScale the size of type the person has chosen in the system. Formulas are large already and
 *   grow a little, faces and words more; caps stay as they are, so that the page keeps its room
 * @property hasKeys false while a real keyboard is there: then only the lines and what can be added stand there
 */
@Immutable
internal data class KeyboardForm(
    val width: Dp,
    val height: Dp,
    val inset: Dp = 0.dp,
    val typeScale: Float = 1f,
    val hasKeys: Boolean = true,
) {
    val shape: KeyboardShape = when {
        // without keys a row at the lower edge leaves room for the page in every window
        hasKeys && height < LOW -> KeyboardShape.SIDE
        width < PHONE -> KeyboardShape.PHONE
        width < BESIDE -> KeyboardShape.STACK
        else -> KeyboardShape.BESIDE
    }

    /** On a phone all that is written is a little smaller. */
    val isSmall: Boolean get() = !isWide

    /** The next function has a line of its own, and the choices of units a row. */
    val isRoomy: Boolean get() = shape == KeyboardShape.BESIDE && hasKeys

    /** Whether the next function has its line below [lines] others. Where all places are taken it is a chip, as in the small forms. */
    fun showsNext(lines: Int): Boolean = isRoomy && lines < linesInView

    /** A phone has no room for all chips in one row when there is no row of keys that has "Fertig" and "Abbrechen": what is about the whole graph then has a second one. */
    val hasTwoSlots: Boolean get() = shape == KeyboardShape.PHONE && !hasKeys

    /** From the middle of the first row of chips to that of the second one. */
    val slotPitch: Dp get() = slot + 4.dp

    private val isWide = shape == KeyboardShape.BESIDE || shape == KeyboardShape.STACK
    private val isStacked get() = shape == KeyboardShape.STACK || shape == KeyboardShape.PHONE

    val block: KeyBlock = if (isWide) KeyBlock.WIDE else KeyBlock.NARROW
    val letters: LetterRow = if (isWide) LetterRow.WIDE else LetterRow.NARROW

    /** The width of a letter in the row over a held key: it grows with the type as far as the window has room for it. */
    val letterCell: Dp get() = min(letters.cellWidth * words, (width - TO_LETTERS * 2 - LetterRow.EDGE * 2) / letters.lines.first().length)

    /** The height of one where there are two lines of them. */
    val letterHigh: Dp get() = letters.cellHeight * words

    /** Width of the surface. At the side of a narrow window it leaves a third of that to the page, as long as a finger finds the caps. */
    val surface: Dp = if (shape == KeyboardShape.SIDE) min(min(SIDE, width), max(width * 2 / 3, NARROWEST)) else width

    /** Above the lines and below the keys. */
    val padding: Dp = if (!isWide) 8.dp else if (height < HIGH) 12.dp else 16.dp
    val gap: Dp = if (isWide) 8.dp else 6.dp
    private val groupGap: Dp = if (isWide) 16.dp else gap

    /** Width of a cap in the exact sum. On the screen all edges lie on whole pixels ([capsIn]). */
    val capWidth: Dp = when (shape) {
        KeyboardShape.BESIDE -> min(88.dp, floor((width - 600.dp) / 9.42.dp / 4).dp * 4)
        KeyboardShape.STACK -> min(100.dp, floor((width - 120.dp) / 9.42.dp).dp)
        KeyboardShape.PHONE -> thirds((width - 52.dp) / 7)
        KeyboardShape.SIDE -> thirds((surface - 52.dp) / 7)
    }

    /** On the glass of most phones that is a whole number of pixels, so all caps are equally wide. */
    private fun thirds(width: Dp): Dp = floor(width.value * 3).dp / 3

    /** Height of the row between the lines and the keys, or of the one it stands in. It is always there, so nothing moves when its content changes. */
    val slot: Dp = when (shape) {
        KeyboardShape.BESIDE -> if (hasKeys) capHeight(1) else CHIP
        KeyboardShape.STACK -> 48.dp
        else -> CHIP
    } + if (shape == KeyboardShape.BESIDE) 0.dp else large

    /** Height of the chips in it; what can be touched is never less than 48 dp high. */
    val chip: Dp get() = min((if (isWide) CHIP else 40.dp) + large, slot)

    /** What rows of type get higher by when the type of the system is large. */
    private val large: Dp get() = ((typeScale.coerceIn(1f, MOST_WORDS) - 1f) / (MOST_WORDS - 1f) * LARGE).roundToInt().dp

    /** So much larger are words and the faces of the keys, … */
    val words: Float get() = typeScale.coerceAtMost(MOST_WORDS)

    /** … the word on "Fertig", … */
    val done: Float get() = typeScale.coerceAtMost(1.25f)

    /** … and formulas, but not at the side of a window that is so low that no line can be higher. */
    val formulas: Float get() = typeScale.coerceAtMost(if (shape == KeyboardShape.SIDE) 1f else 1.14f)
    private val alone: Float get() = typeScale.coerceAtMost(1.05f)

    /**
     * Height of a cap with [lines] lines above it. Only on a phone lying down it depends on them: there
     * the keys share what the lines leave.
     */
    fun capHeight(lines: Int): Dp = when (shape) {
        KeyboardShape.BESIDE -> if (height >= HIGH) 72.dp else if (height >= 700.dp) 60.dp else 48.dp
        KeyboardShape.STACK -> if (height >= 1200.dp) 64.dp else if (height >= HIGH) 56.dp else 48.dp
        KeyboardShape.PHONE -> 48.dp
        KeyboardShape.SIDE -> capHeightInSide(lines.coerceIn(1, linesInView))
    }

    private fun capHeightInSide(lines: Int): Dp =
        floor(((height - inset - padding * 2 - linePitch(2) * lines - (CHIP + large)) / block.rows - gap).value).dp

    /** Size of the faces of the keys, in parts of what they have on a cap 72 dp high. */
    fun faces(lines: Int): Float = when {
        shape == KeyboardShape.BESIDE || shape == KeyboardShape.STACK -> capHeight(lines) / 72.dp
        else -> least(.74f, capHeight(lines) / 64.dp)
    } * words

    /** So far below the middle of a cap is the base line of all letters and digits: it goes with their size, so they stay in the middle. */
    fun faceBase(lines: Int): Dp = (if (isWide) 9.dp else 8.1f.dp) * faces(lines)

    /** Corner of a cap. */
    fun corner(lines: Int): Dp = (16 * least(1f, capHeight(lines) / 72.dp) + 2).roundToInt().dp

    /** Height of the keys with the gaps between them. */
    fun blockHeight(lines: Int): Dp = if (hasKeys) capHeight(lines) * block.rows + gap * (block.rows - 1) else 0.dp

    /** Width of the block of keys. */
    val blockWidth: Dp get() = columnStart(block.columns - 1) + lastColumn

    private val lastColumn: Dp get() = (capWidth.value * block.last * 3).roundToInt().dp / 3

    private fun columnStart(column: Int): Dp = (capWidth + gap) * column + (groupGap - gap) * block.groups.count { it <= column }

    /** Left edge of the keys in the window. */
    val blockLeft: Dp
        get() = when (shape) {
            KeyboardShape.BESIDE -> width - EDGE - blockWidth
            KeyboardShape.SIDE -> width - surface + (surface - blockWidth) / 2
            else -> (width - blockWidth) / 2
        }

    /** Left edge of the lines in the window, and how wide they are. */
    val linesLeft: Dp get() = if (shape == KeyboardShape.BESIDE) EDGE else blockLeft
    val linesWidth: Dp get() = if (shape == KeyboardShape.BESIDE && hasKeys) blockLeft - TO_KEYS - EDGE else if (shape == KeyboardShape.BESIDE) width - EDGE * 2 - chips - TO_ROW else blockWidth

    /** Left edge of the row of the chips, and how wide it is. With a real keyboard it stands at the right of the last line. */
    val slotLeft: Dp get() = if (shape == KeyboardShape.BESIDE && !hasKeys) width - EDGE - chips else linesLeft
    val slotWidth: Dp get() = if (shape == KeyboardShape.BESIDE && !hasKeys) chips else linesWidth

    /** So much all chips of that row need, "Einpassen" too: a line is long enough without it. */
    private val chips: Dp get() = CHIPS + CHIPS_LARGE * ((words.coerceAtLeast(1f) - 1f) / (MOST_WORDS - 1f))

    /** From the left edge of a line to the middle of its sign, … */
    val sign: Dp get() = if (isWide) 28.dp else 22.dp

    /** … to its formula, when it [isAlone] or not, … */
    fun formula(isAlone: Boolean): Dp = if (!isWide) 42.dp else if (isAlone && isRoomy) 62.dp else 56.dp

    /** … and to the value behind words, where units are typed: these need more the larger they are, but a value has its room as well. */
    val value: Dp get() = (if (isWide) 236.dp else 214.dp).let { min(it * words, max(it, linesWidth - VALUE)) }

    /** Lines stand on the grid of the rows of keys, as long as these are enough for them. */
    private fun linePitch(lines: Int): Dp = when {
        shape == KeyboardShape.BESIDE -> {
            val row = capHeight(lines) + gap
            if (!hasKeys) (if (lines < 3) row else min(row, 56.dp)) else if (lines < 4) row else (row * 3 / lines).coerceAtLeast(48.dp)
        }
        shape == KeyboardShape.STACK -> 64.dp
        lines == 1 && shape == KeyboardShape.PHONE -> 56.dp
        else -> 48.dp
    } + if (isStacked) large else 0.dp

    /** The ground below the line with the cursor. Beside the keys it is as high as one of them. */
    private fun fieldOf(pitch: Dp): Dp = pitch - if (shape == KeyboardShape.BESIDE && pitch > 60.dp) 8.dp else 4.dp

    /**
     * How [lines] lines stand. [pale] adds the one for the next function, which only a roomy keyboard shows;
     * [isAlone] says that the first is a function and there is no other line, and no units are typed.
     */
    fun grid(lines: Int, pale: Boolean = false, isAlone: Boolean = lines == 1): LineGrid {
        val items = lines + if (pale && isRoomy) 1 else 0
        val pitch = linePitch(if (isAlone && isRoomy) 2 else items)
        val type = when {
            shape == KeyboardShape.STACK -> 40.dp
            !isWide -> 30.dp
            else -> {
                val row = capHeight(lines)
                val sizes = if (row >= 72.dp) listOf(44.dp, 36.dp) else if (row >= 60.dp) listOf(38.dp, 32.dp) else listOf(32.dp, 30.dp)
                if (pitch > 60.dp || pitch >= row + gap) sizes[0] else if (pitch > 48.dp) sizes[1] else DENSE
            }
        }
        val field = fieldOf(pitch)
        val single = if (!isAlone || !isRoomy) null else {
            val row = capHeight(1)
            val size = if (row >= 72.dp) 60.dp to 44.dp else if (row >= 60.dp) 50.dp to 38.dp else 40.dp to 32.dp
            // in a narrow window a formula of the fourth degree still fits with its name
            LineAlone(row * 2 + gap, size.first * alone, (if (linesWidth < TIGHT) FAR else size.second) * alone)
        }
        return LineGrid(pitch, field, type * formulas, type * formulas * .8f, single, rolls = lines > linesInView || single == null && isRoomy && pitch * items > rowsForLines)
    }

    /**
     * How high the lines are that can be seen of [items]: as long as all have their place the whole of it,
     * otherwise only whole ones. A line that is cut in half looks like a fault.
     */
    fun linesHeight(items: Int, isAlone: Boolean = false): Dp {
        val grid = grid(items, isAlone = isAlone)
        val seen = min(grid.height(items), grid.pitch * linesInView - (grid.pitch - grid.field))
        return if (items > linesInView) seen else if (isRoomy) max(grid.height(items), rowsForLines - gap) else grid.height(items)
    }

    /** What the lines have beside the keys: three rows of them. The fourth is the slot. */
    private val rowsForLines: Dp get() = (capHeight(1) + gap) * 3

    /** So many lines are in view at once. With more they roll, the one with the cursor in view. */
    val linesInView: Int
        get() {
            if (isRoomy) return floor(rowsForLines / 48.dp).toInt()
            if (shape == KeyboardShape.SIDE) return (MANY downTo 1).firstOrNull { capHeightInSide(it) >= LEAST_CAP } ?: 1
            // never higher than half the window, but one line is always there
            return (MANY downTo 1).firstOrNull { heightWith(it) <= height / 2 } ?: 1
        }

    /** Height of the keyboard with [lines] lines, the pale one not counted; the bar of the system is part of it. */
    fun heightWith(lines: Int): Dp {
        if (shape == KeyboardShape.SIDE) return height
        val body = when {
            isRoomy -> blockHeight(lines)
            shape == KeyboardShape.BESIDE -> linePitch(lines).let { it * (lines - 1) + fieldOf(it) }
            hasKeys -> linePitch(lines) * lines + slot + TO_SLOT + blockHeight(lines)
            else -> linePitch(lines) * lines + TO_CHIPS + slot + if (hasTwoSlots) slotPitch else 0.dp
        }
        return padding * 2 + body + inset
    }

    /** The same, but no more than there is room for. */
    fun heightInWindow(lines: Int): Dp = heightWith(lines.coerceIn(1, if (isRoomy) MANY else linesInView))

    /** From the upper edge of the keyboard to the row of the chips. */
    fun slotTop(lines: Int): Dp = when {
        isRoomy -> padding + rowsForLines
        // in the row of the last line, at its right
        shape == KeyboardShape.BESIDE -> heightInWindow(lines) - inset - padding - (fieldOf(linePitch(lines)) + slot) / 2
        else -> padding + lines.coerceIn(1, linesInView).let { linePitch(it) * it } + if (hasKeys) 0.dp else TO_CHIPS
    }

    /** From the upper edge of the keyboard to the middle of the chips: in the middle between what is above and below them. */
    fun slotMiddle(lines: Int): Dp {
        val inside = slotTop(lines) + slot / 2
        if (shape == KeyboardShape.BESIDE || !hasKeys) return inside
        val pitch = linePitch(lines.coerceIn(1, linesInView))
        return (slotTop(lines) - (pitch - fieldOf(pitch)) + blockTop(lines)) / 2
    }

    /** From the upper edge of the keyboard to the keys. */
    fun blockTop(lines: Int): Dp = if (shape == KeyboardShape.BESIDE) padding else slotTop(lines) + slot + if (shape == KeyboardShape.SIDE) gap else TO_SLOT

    /**
     * Upper left corner of the row of letters over the key it comes from, in the window and from the upper
     * edge of the keyboard: the letter of the key stands over it, but the row stays in the window.
     */
    fun lettersAt(lines: Int): DpOffset {
        val key = block.caps.first { it.cap == Cap.Letter || it.cap == Cap.Write(GraphKey.C) }
        val left = blockLeft + columnStart(key.column)
        val top = blockTop(lines) + (capHeight(lines) + gap) * key.row - TO_LETTERS - letters.height(capHeight(lines), letterHigh)
        val over = if (letters == LetterRow.WIDE) left + (capWidth - letterCell) / 2 - LetterRow.EDGE else left
        return DpOffset(max(TO_LETTERS, min(over, width - TO_LETTERS - letters.width(letterCell))), top)
    }

    /**
     * Where the caps lie in the block, in the order of [KeyBlock.caps], in pixels at [density]. Every edge is
     * rounded from the exact sum, and the gaps are the same everywhere: a cap can be a pixel wider than
     * another one, but no gap is.
     */
    fun capsIn(density: Float, lines: Int): List<IntRect> {
        val between = (gap.value * density).roundToInt()
        val more = (groupGap.value * density).roundToInt()
        fun left(column: Int) = (columnStart(column).value * density).roundToInt()
        fun right(column: Int) = if (column == block.columns - 1) (blockWidth.value * density).roundToInt() else left(column + 1) - if (column + 1 in block.groups) more else between
        val row = ((capHeight(lines) + gap).value * density)
        fun top(at: Int) = (row * at).roundToInt()
        return block.caps.map { IntRect(left(it.column), top(it.row), right(it.lastColumn), top(it.lastRow + 1) - between) }
    }

    companion object {
        /** A window lower than this has no room for keys below a page: a phone lying down. */
        val LOW = 480.dp
        private val PHONE = 600.dp
        private val BESIDE = 1279.dp
        private val HIGH = 900.dp

        /** Width of the keyboard at the side, … */
        private val SIDE = 396.dp

        /** … and the least it can have: caps of 40 dp, 46 from one to the next. */
        private val NARROWEST = 332.dp
        private val EDGE = 16.dp
        private val TO_KEYS = 24.dp
        private val TO_SLOT = 8.dp
        private val CHIP = 44.dp

        /** What the chips of a row without keys need, and how much more with the largest type. */
        private val CHIPS = 712.dp
        private val CHIPS_LARGE = 112.dp

        /** Between them and the line beside them, or above them besides what lies between two lines. */
        private val TO_ROW = 12.dp
        private val TO_CHIPS = 6.dp

        /** Lines narrower than this have less room around and between what stands there. */
        val TIGHT = 640.dp

        /** The type of lines that stand close. */
        private val DENSE = 30.dp

        /** How small a line that stands alone may become in a narrow window. */
        private val FAR = 28.dp

        /** A value of a unit has so much room behind the words in front of it. */
        private val VALUE = 132.dp

        /** From the row of letters to its key, and to the edges of the window. */
        private val TO_LETTERS = 8.dp

        /** At the side a further line makes the caps lower, down to this. */
        private val LEAST_CAP = 44.dp

        private const val MOST_WORDS = 1.3f
        private const val LARGE = 8f

        /** More lines than a graph can have in view. */
        private const val MANY = 12
    }
}

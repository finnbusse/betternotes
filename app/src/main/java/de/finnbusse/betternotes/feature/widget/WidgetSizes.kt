package de.finnbusse.betternotes.feature.widget

import android.appwidget.AppWidgetManager
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.roundToInt

/** The size of a widget on the home screen in dp. */
data class WidgetSize(val width: Int, val height: Int)

/** How a notebook is laid out, see [notebookPlan]. */
internal enum class NotebookStyle {
    /** The page and, where it can be read, a strip with the title. */
    SMALL,

    /** The page at the left, the words beside it. */
    BESIDE,

    /** The page over the whole widget with a label on it. */
    PAGE,
}

/** Where the button for a fresh page is. */
internal enum class PlusPlace {
    NONE,

    /** At the end of the words. */
    BESIDE,

    /** On the page above the label: beside the words of a narrow label it would leave them no room. */
    ABOVE,
}

/** What the words of a notebook take: the width in dp of its title for a size in sp, and that of the line below it. */
internal class NotebookWords(val title: (sp: Int) -> Int, val detail: Int)

/**
 * @param page the room of the page
 * @param title the size of the title in sp, 0 where there is no room to read it
 * @param lines how many lines the title may have
 * @param detail whether the second line (the page) fits below it
 * @param words the width title and page have
 * @param label the width of the label where that is only as wide as its words, else 0
 * @param strip the height of the strip with the title below a small page
 * @param side the air beside the words
 */
internal data class NotebookPlan(
    val style: NotebookStyle,
    val page: WidgetSize,
    val title: Int = 14,
    val lines: Int = 1,
    val detail: Boolean = false,
    val words: Int = 0,
    val plus: PlusPlace = PlusPlace.NONE,
    val label: Int = 0,
    val strip: Int = 0,
    val side: Int = 0,
)

/**
 * How notebooks stand on a shelf, see [WidgetSizes.shelfPlan].
 *
 * @param padding from the edge of the widget to the covers
 * @param cover the size of a cover
 * @param beside whether the names stand beside the covers instead of beneath them
 * @param words the width a name has
 */
internal data class ShelfPlan(val columns: Int, val rows: Int, val padding: Int, val cover: WidgetSize, val beside: Boolean, val words: Int) {
    val count: Int get() = columns * rows
}

/** How the quick access is laid out, see [WidgetSizes.quickPlan]. */
internal enum class QuickStyle {
    /** The button for a new notebook alone. */
    PLUS,

    /** A pill, lying or standing, with round buttons; the first ones may have a label. */
    PILL,

    /** Tiles with an icon and its label below. */
    TILES,
}

/**
 * @param labels how many of the buttons say what they do
 * @param side the free space left and right of it
 * @param above the free space above and below it
 * @param padding from its edge to the buttons
 * @param large whether tiles have room for a label as large as a title
 */
internal data class QuickPlan(val style: QuickStyle, val columns: Int, val rows: Int, val labels: Int, val side: Int, val above: Int, val padding: Int, val large: Boolean = false) {
    val count: Int get() = columns * rows
}

/** Which layout a widget of a given size gets. Pure; every number is in dp. */
internal object WidgetSizes {
    /** The label on a page, the space around it, and what it has for its lines. */
    const val LABEL_HEIGHT = 56
    const val LABEL_GAP = 8
    private const val LABEL_ROOM = 50

    /** The coloured spine of a notebook. */
    const val SPINE = 4

    /**
     * The layout of a single notebook with [words] and a page that is [aspect] times as wide as
     * high. [canAdd] is false for whiteboards, which have no pages to add.
     */
    fun notebookPlan(size: WidgetSize, fontScale: Float, words: NotebookWords, aspect: Float = 0.7f, canAdd: Boolean = true, spine: Boolean = false): NotebookPlan {
        val (w, h) = size
        return when {
            w >= 120 && w >= h * 1.6f && h < 150 -> beside(size, fontScale, words, aspect, canAdd)
            w < 120 || h < 150 -> small(size, fontScale, words, if (spine) SPINE else 0)
            else -> onPage(size, fontScale, words, canAdd, if (spine) SPINE else 0)
        }
    }

    private fun beside(size: WidgetSize, fontScale: Float, words: NotebookWords, aspect: Float, canAdd: Boolean): NotebookPlan {
        val (w, h) = size
        val page = minOf(h * aspect.coerceAtLeast(0.6f), w * 0.45f).roundToInt()
        val plus = canAdd && w >= 240 && h >= 64
        val side = if (h < 64) 12 else 16
        val room = w - page - 12 - if (plus) 16 + 48 + 16 else side
        val (lines, detail) = lines(words, room, h - 16, fontScale)
        return NotebookPlan(NotebookStyle.BESIDE, WidgetSize(page, h), lines = lines, detail = detail, words = room, plus = if (plus) PlusPlace.BESIDE else PlusPlace.NONE, side = side)
    }

    /**
     * The title as large as it fits on one line; one that is too long for that is set a little
     * smaller, then on two lines. The page keeps more than half of the height.
     */
    private fun small(size: WidgetSize, fontScale: Float, words: NotebookWords, spine: Int): NotebookPlan {
        val (w, h) = size
        fun plan(sp: Int, lines: Int, side: Int): NotebookPlan? {
            val strip = maxOf(if (sp == 14) 32 else 28, lines * lineHeight(sp, fontScale) + 12)
            return if (strip > h * 0.45f) null else NotebookPlan(NotebookStyle.SMALL, WidgetSize(w, h - strip), sp, lines, words = w - spine - 2 * side, strip = strip, side = side)
        }
        fun NotebookPlan.holds() = words.title(title) <= this.words
        val large = if (w >= 120) 14 else 12
        val less = if (w >= 120) 12 else 11
        return plan(large, 1, 8)?.takeIf { it.holds() }
            ?: plan(less, 1, 6)?.takeIf { it.holds() }
            ?: plan(less, 2, 6)
            ?: plan(large, 1, 8)?.takeIf { w >= 64 }
            ?: NotebookPlan(NotebookStyle.SMALL, size, title = 0)
    }

    private fun onPage(size: WidgetSize, fontScale: Float, words: NotebookWords, canAdd: Boolean, spine: Int): NotebookPlan {
        val (w, h) = size
        val room = w - 2 * LABEL_GAP - spine - 12
        val plus = when {
            !canAdd -> PlusPlace.NONE
            room - 56 >= 76 * fontScale.coerceAtLeast(1f) -> PlusPlace.BESIDE
            h >= 170 -> PlusPlace.ABOVE
            room - 56 >= 60 -> PlusPlace.BESIDE
            else -> PlusPlace.NONE
        }
        // On a large page a label from edge to edge would be a bar: there it ends with its words.
        val wide = w >= 320
        val end = if (plus != PlusPlace.BESIDE) 12 else if (wide) 64 else 56
        val (lines, detail) = lines(words, room - end, LABEL_ROOM, fontScale)
        val label = if (wide) 12 + minOf(room - end, maxOf(words.title(14), if (detail) words.detail else 0)) + end else 0
        return NotebookPlan(NotebookStyle.PAGE, size, lines = lines, detail = detail, words = room - end, plus = plus, label = label)
    }

    /** How many lines a title of 14sp gets in [width] x [height], and whether the page fits below: a whole title comes first. */
    private fun lines(words: NotebookWords, width: Int, height: Int, fontScale: Float): Pair<Int, Boolean> {
        val title = lineHeight(14, fontScale)
        val lines = if (words.title(14) > width && 2 * title <= height) 2 else 1
        return lines to (lines * title + 2 + lineHeight(12, fontScale) <= height)
    }

    /** Between two covers on a shelf, in both directions. */
    const val SHELF_GAP = 12

    /**
     * As many covers as stand well on a shelf of [size]: a cell is between 88 and 140dp wide, and
     * a cover has about the shape of a page. Where there is no room for that the names stand
     * beside smaller covers.
     */
    fun shelfPlan(size: WidgetSize, fontScale: Float): ShelfPlan {
        val padding = if (size.height < 72) 8 else 12
        val width = size.width - 2 * padding
        val height = size.height - 2 * padding
        fun cell(room: Int, count: Int) = (room - (count - 1) * SHELF_GAP) / count
        val name = 6 + lineHeight(12, fontScale)
        val beneath = (1..MAX_COLUMNS).filter { cell(width, it) in 88..140 }.flatMap { columns ->
            (1..MAX_ROWS).map { rows -> ShelfPlan(columns, rows, padding, WidgetSize(cell(width, columns), cell(height, rows) - name), beside = false, words = cell(width, columns) - 2) }
        }.filter { it.cover.height.toFloat() / it.cover.width in 0.6f..1.65f }
        beneath.minByOrNull { abs(ln(it.cover.height / (it.cover.width * 1.2f))) + 1.5f * abs(it.cover.width - 116) / 116f }?.let { return it }

        val rows = (1..MAX_ROWS).minBy { abs(cell(height, it) - 72) }
        val columns = (1..MAX_COLUMNS).last { it == 1 || cell(width, it) >= 116 }
        val coverHeight = cell(height, rows).coerceAtLeast(1)
        val coverWidth = minOf(coverHeight * 0.72f, cell(width, columns) * 0.42f).roundToInt().coerceAtLeast(1)
        return ShelfPlan(columns, rows, padding, WidgetSize(coverWidth, coverHeight), beside = true, words = cell(width, columns) - coverWidth - 10)
    }

    /** Between two buttons of the quick access. */
    const val QUICK_GAP = 8

    /**
     * The quick access: a pill in a single row, tiles where there is height for them, and as many
     * buttons as can be hit well. [label] and [tileLabel] are the widths of the longest label
     * beside an icon and in a tile.
     */
    fun quickPlan(size: WidgetSize, label: Int, tileLabel: Int): QuickPlan {
        val (w, h) = size
        if (maxOf(w, h) < 120) {
            val disc = minOf(w, h, 72)
            return QuickPlan(QuickStyle.PLUS, 1, 1, 0, (w - disc) / 2, (h - disc) / 2, 0)
        }
        fun cell(room: Int, count: Int) = (room - 16 - (count - 1) * QUICK_GAP) / count
        val named = tileLabel + 12
        val tiles = buildList {
            if (cell(w, 4) >= named && (h >= 112 || (w >= 440 && h >= 96))) add(QuickPlan(QuickStyle.TILES, 4, 1, 4, 0, 0, 8))
            if (cell(w, 2) >= named && cell(h, 2) >= 60) add(QuickPlan(QuickStyle.TILES, 2, 2, 4, 0, 0, 8))
            if (cell(w, 2) in 48 until named && cell(h, 2) >= 48) add(QuickPlan(QuickStyle.TILES, 2, 2, 0, 0, 0, 8))
        }
        tiles.minByOrNull { abs(ln(cell(w, it.columns) / (cell(h, it.rows) * 1.5f))) }?.let { return it.copy(large = cell(w, it.columns) >= label + 40) }

        val long = maxOf(w, h)
        val short = minOf(w, h)
        // Half of the gap belongs to the buttons, so they can be hit in 48dp even in a low cell.
        val padding = ((short - 48) / 2).coerceIn(4, 8)
        val pill = ICON_AND_LABEL + label
        val room = long - 2 * padding - 3 * QUICK_GAP
        val labels = if (w > h) (4 downTo 1).firstOrNull { room >= it * pill + (4 - it) * 48 } ?: 0 else 0
        val count = if (labels > 0) 4 else ((long - 2 * padding + QUICK_GAP) / (48 + QUICK_GAP)).coerceIn(2, 4)
        val most = if (labels > 0) (room - labels * (pill + 12)) / maxOf(4 - labels, 1) else (long - 2 * padding - (count - 1) * QUICK_GAP) / count
        val button = minOf(short - 2 * padding, if (labels == 4) 64 else maxOf(most, 48), 64)
        val along = if (labels > 0) 0 else (long - 2 * padding - count * button - (count - 1) * QUICK_GAP).coerceAtLeast(0) / 2
        // Rounded up, or the buttons would come out a little larger than there is room for all of them.
        val across = ((short - 2 * padding - button).coerceAtLeast(0) + 1) / 2
        return if (w > h) QuickPlan(QuickStyle.PILL, count, 1, labels, along, across, padding) else QuickPlan(QuickStyle.PILL, 1, count, 0, across, along, padding)
    }

    /** The icon, the gap to the label and the air at both ends of a pill. */
    private const val ICON_AND_LABEL = 24 + 6 + 36

    private const val MAX_COLUMNS = 16
    private const val MAX_ROWS = 10

    /** The height of a line of text of [sp]. */
    fun lineHeight(sp: Int, fontScale: Float): Int = ceil(sp * fontScale * 1.18f).toInt()

    /**
     * The sizes a widget has on this device, one for each way the device is held. From Android 12
     * on the launcher names them; before, it gives the range between portrait and landscape.
     */
    fun of(options: Bundle, fallback: WidgetSize): List<WidgetSize> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            val exact = options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES).orEmpty()
                .filter { it.width >= 1f && it.height >= 1f }
                .map { WidgetSize(it.width.toInt(), it.height.toInt()) }
                .distinct()
            if (exact.isNotEmpty()) return exact.take(MAX_SIZES)
        }
        // Some launchers name only one end of the range: then it is the other one as well.
        fun either(key: String, other: String) = options.getInt(key).takeIf { it > 0 } ?: options.getInt(other)
        val portrait = WidgetSize(
            either(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH),
            either(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
        )
        val landscape = WidgetSize(
            either(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
            either(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
        )
        return listOf(portrait, landscape).filter { it.width > 0 && it.height > 0 }.distinct().ifEmpty { listOf(fallback) }
    }

    /** More than any device has; the system refuses a map with more than 16. */
    private const val MAX_SIZES = 8
}

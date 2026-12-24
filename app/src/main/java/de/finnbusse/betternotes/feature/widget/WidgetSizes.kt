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

/**
 * @param title whether there is room to read the title
 * @param lines how many lines the title may have
 * @param detail whether the second line (the page) fits below it
 * @param plus whether there is room for the button for a fresh page
 * @param wide whether the label would be a bar across the page: then it is as wide as its words
 */
internal data class NotebookPlan(val style: NotebookStyle, val title: Boolean, val detail: Boolean, val plus: Boolean, val wide: Boolean = false, val lines: Int = 1)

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

/** Which layout a widget of a given size gets. Pure; every number is in dp. */
internal object WidgetSizes {
    /** What a label of 56dp has for its lines. */
    private const val LABEL_ROOM = 48

    /** The layout of a single notebook. [canAdd] is false for whiteboards, which have no pages to add. */
    fun notebookPlan(size: WidgetSize, fontScale: Float, canAdd: Boolean = true): NotebookPlan {
        val (w, h) = size
        val twoLines = lineHeight(14, fontScale) + 2 + lineHeight(12, fontScale)
        return when {
            w >= 120 && w >= h * 1.6f && h < 150 ->
                NotebookPlan(NotebookStyle.BESIDE, title = true, detail = twoLines <= h - 16, plus = canAdd && w >= 240 && h >= 64, lines = if (twoLines + lineHeight(14, fontScale) <= h - 24) 2 else 1)
            w < 120 || h < 120 ->
                NotebookPlan(NotebookStyle.SMALL, title = w >= 64 && h >= 72 && lineHeight(12, fontScale) <= 24, detail = false, plus = false)
            else ->
                NotebookPlan(NotebookStyle.PAGE, title = true, detail = twoLines <= LABEL_ROOM, plus = canAdd && w >= 148 && h >= 140, wide = w >= 320)
        }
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
        val portrait = WidgetSize(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT))
        val landscape = WidgetSize(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT))
        return listOf(portrait, landscape).filter { it.width > 0 && it.height > 0 }.distinct().ifEmpty { listOf(fallback) }
    }

    /** More than any device has; the system refuses a map with more than 16. */
    private const val MAX_SIZES = 8
}

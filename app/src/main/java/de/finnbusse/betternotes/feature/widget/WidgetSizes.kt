package de.finnbusse.betternotes.feature.widget

import android.appwidget.AppWidgetManager
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import kotlin.math.ceil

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
 * @param detail whether the second line (the page) fits below it
 * @param plus whether there is room for the button for a fresh page
 * @param wide whether the label would be a bar across the page: then it is as wide as its words
 */
internal data class NotebookPlan(val style: NotebookStyle, val title: Boolean, val detail: Boolean, val plus: Boolean, val wide: Boolean = false)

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
                NotebookPlan(NotebookStyle.BESIDE, title = true, detail = twoLines <= h - 16, plus = canAdd && w >= 240 && h >= 64)
            w < 120 || h < 120 ->
                NotebookPlan(NotebookStyle.SMALL, title = w >= 64 && h >= 72 && lineHeight(12, fontScale) <= 24, detail = false, plus = false)
            else ->
                NotebookPlan(NotebookStyle.PAGE, title = true, detail = twoLines <= LABEL_ROOM, plus = canAdd && w >= 148 && h >= 140, wide = w >= 320)
        }
    }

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

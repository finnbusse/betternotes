package de.finnbusse.betternotes.feature.widget

import android.app.PendingIntent
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.text.TextPaint
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.accentColorScheme
import de.finnbusse.betternotes.core.ui.theme.brandColorScheme
import de.finnbusse.betternotes.feature.library.components.NEUTRAL_COLOR
import kotlin.math.roundToInt

/** The ink colour of the app with what is written on it, for both looks of the home screen. */
internal data class WidgetInk(val light: Int, val onLight: Int, val dark: Int, val onDark: Int) {
    companion object {
        /**
         * The accent the app has with [settings]; null for plain ink. Before Android 12 a widget
         * cannot carry one colour for each look, so there it is always plain ink.
         */
        fun of(context: Context, settings: AppSettings): WidgetInk? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
            if (!settings.dynamicColor && settings.accent == AccentColor.INK) return null
            val wallpaper = Color(context.getColor(android.R.color.system_accent1_500))
            fun scheme(dark: Boolean) = if (settings.dynamicColor) accentColorScheme(wallpaper, dark) else brandColorScheme(settings.accent, dark)
            val light = scheme(false)
            val dark = scheme(true)
            return WidgetInk(light.primary.toArgb(), light.onPrimary.toArgb(), dark.primary.toArgb(), dark.onPrimary.toArgb())
        }
    }
}

/** Where a page stands in a widget: its [size], what a label covers of its [foot] (both in dp), and its [corners]. */
internal data class PageArea(val size: WidgetSize, val foot: Int, val corners: Corners)

/** Puts what a widget shows into views the launcher can draw. Knows nothing about the library. */
internal class WidgetPainter(private val context: Context, private val ink: WidgetInk?) {
    private val resources = context.resources
    private val density = resources.displayMetrics.density

    fun px(dp: Int): Int = (dp * density).roundToInt()

    /** Before Android 12 the launcher does not cut widgets to shape: their pictures are round themselves. */
    private val pictureRadius: Float = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) resources.getDimension(R.dimen.widget_radius) else 0f

    /** One set of views for each size the widget has; the launcher takes the one that fits. */
    fun sized(views: Map<WidgetSize, RemoteViews>): RemoteViews {
        if (views.size == 1) return views.values.first()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return RemoteViews(views.mapKeys { (size, _) -> SizeF(size.width.toFloat(), size.height.toFloat()) })
        }
        val wide = views.maxBy { (size, _) -> size.width }.value
        val narrow = views.minBy { (size, _) -> size.width }.value
        return RemoteViews(wide, narrow)
    }

    // ----------------------------------------------------------------- one notebook

    /** The page in a notebook widget of [size]; [aspect] is width by height of the page. */
    fun pageArea(face: NotebookFace, plan: NotebookPlan, size: WidgetSize, aspect: Float): PageArea {
        val r = pictureRadius
        return when (plan.style) {
            NotebookStyle.PAGE -> PageArea(size, if (plan.wide) 0 else LABEL_HEIGHT + LABEL_GAP, Corners(r))
            NotebookStyle.SMALL -> if (plan.title) PageArea(size.copy(height = size.height - STRIP_HEIGHT), 0, Corners(topLeft = r, topRight = r)) else PageArea(size, 0, Corners(r))
            NotebookStyle.BESIDE -> {
                val ratio = if (face.type == DocumentType.WHITEBOARD) 1.33f else aspect.coerceIn(0.7f, 1.3f)
                PageArea(WidgetSize((size.height * ratio).coerceAtMost(size.width * 0.45f).roundToInt(), size.height), 0, Corners(topLeft = r, bottomLeft = r))
            }
        }
    }

    fun notebook(face: NotebookFace, plan: NotebookPlan, size: WidgetSize, page: PageArea, picture: Bitmap, open: PendingIntent?, newPage: PendingIntent?): RemoteViews {
        val views = RemoteViews(
            context.packageName,
            when {
                plan.style == NotebookStyle.SMALL -> R.layout.widget_notebook_small
                plan.style == NotebookStyle.BESIDE -> R.layout.widget_notebook_beside
                plan.wide -> R.layout.widget_notebook_page_wide
                else -> R.layout.widget_notebook_page
            },
        )
        views.setImageViewBitmap(R.id.widget_page, picture)
        val spine = spine(views, face)
        views.setTextViewText(R.id.widget_title, face.title)
        if (plan.style == NotebookStyle.SMALL) {
            views.show(R.id.widget_label, plan.title)
        } else {
            views.setTextViewText(R.id.widget_detail, place(face, wordsWidth(plan, size, page, spine)))
            views.show(R.id.widget_detail, plan.detail)
            views.show(R.id.widget_plus, plan.plus)
            if (plan.plus) {
                ink(views, R.id.widget_plus_disc, R.id.widget_plus_icon)
                views.onTap(R.id.widget_plus, newPage)
                views.setContentDescription(R.id.widget_plus, context.getString(R.string.widget_new_page_in, face.title))
            }
        }
        // Without the button the words end where they begin. A label as wide as its words gives them air.
        if (plan.style == NotebookStyle.PAGE && !plan.plus) views.setViewPadding(R.id.widget_label, px(12), 0, px(12), 0)
        if (plan.wide && plan.plus) views.setViewPadding(R.id.widget_words, 0, 0, px(8), 0)
        // The label stands in the middle of the paper, not of paper and spine.
        if (plan.style == NotebookStyle.PAGE && spine) {
            val start = px(LABEL_GAP) + resources.getDimensionPixelSize(R.dimen.widget_spine_width)
            views.setViewPadding(R.id.widget_label_space, start, px(LABEL_GAP), px(LABEL_GAP), px(LABEL_GAP))
        }
        views.onTap(android.R.id.background, open)
        views.setContentDescription(android.R.id.background, "${face.title}, ${place(face)}")
        return views
    }

    /** The width in dp the two lines have; the numbers are those of the layouts. */
    private fun wordsWidth(plan: NotebookPlan, size: WidgetSize, page: PageArea, spine: Boolean): Int = when {
        plan.style == NotebookStyle.BESIDE -> size.width - page.size.width - 12 - (if (plan.plus) 80 else 16)
        else -> size.width - 2 * LABEL_GAP - (if (spine) 4 else 0) - 12 - (if (plan.plus) 56 else 12)
    }

    /** A widget without its notebook: [title] says why, [detail] what a tap does. */
    fun withoutNotebook(size: WidgetSize, title: String, detail: String, choose: PendingIntent?): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_notebook_none)
        val words = size.width >= 120
        views.show(R.id.widget_label, words)
        views.show(R.id.widget_icon, !words)
        views.setTextViewText(R.id.widget_title, title)
        views.setTextViewText(R.id.widget_detail, detail)
        views.onTap(android.R.id.background, choose)
        views.setContentDescription(android.R.id.background, "$title. $detail")
        return views
    }

    /** Where one is in the notebook: "Seite 12 von 24", or "Seite 12" when [width] dp are too few for it. */
    private fun place(face: NotebookFace, width: Int = Int.MAX_VALUE): String {
        if (face.type == DocumentType.WHITEBOARD) return context.getString(R.string.type_whiteboard)
        if (face.pageCount == 1) return resources.getQuantityString(R.plurals.page_count, 1, 1)
        val all = context.getString(R.string.widget_page_of, face.pageNumber, face.pageCount)
        return if (detailPaint.measureText(all) <= width * density) all else context.getString(R.string.widget_page, face.pageNumber)
    }

    private val detailPaint = TextPaint().apply { textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics) }

    /** Colours the spine like the cards of the app do; false for a notebook that has none. */
    private fun spine(views: RemoteViews, face: NotebookFace): Boolean {
        val shown = face.coverColor != NEUTRAL_COLOR && face.type != DocumentType.WHITEBOARD
        views.show(R.id.widget_spine, shown)
        if (!shown) return false
        val light = BnPalette.tone(face.coverColor, dark = false).accent.toArgb()
        val dark = BnPalette.tone(face.coverColor, dark = true).accent.toArgb()
        tint(views, R.id.widget_spine, light, dark)
        return true
    }

    private fun ink(views: RemoteViews, disc: Int, icon: Int) {
        val ink = ink ?: return
        tint(views, disc, ink.light, ink.dark)
        tint(views, icon, ink.onLight, ink.onDark)
    }

    private fun tint(views: RemoteViews, id: Int, light: Int, dark: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setColorInt(id, "setColorFilter", light, dark)
        } else {
            views.setInt(id, "setColorFilter", if (isNight(context)) dark else light)
        }
    }

    private fun RemoteViews.show(id: Int, shown: Boolean) = setViewVisibility(id, if (shown) View.VISIBLE else View.GONE)

    /** Without an [action] (a picture of a widget) the view cannot be pressed either. */
    private fun RemoteViews.onTap(id: Int, action: PendingIntent?) {
        if (action != null) setOnClickPendingIntent(id, action)
    }

    companion object {
        private const val LABEL_GAP = 8
        private const val LABEL_HEIGHT = 56
        private const val STRIP_HEIGHT = 28

        fun isNight(context: Context): Boolean =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
}

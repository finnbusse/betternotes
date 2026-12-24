package de.finnbusse.betternotes.feature.widget

import android.app.PendingIntent
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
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
import kotlin.math.ceil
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

/**
 * Puts what a widget shows into views the launcher can draw. Knows nothing about the library.
 *
 * The launcher applies an update to the views it has when their layout is the same. So whatever is
 * set in one case is set in every case: what is only left out stays as the last update had it.
 */
internal class WidgetPainter(private val context: Context, private val ink: WidgetInk?) {
    private val resources = context.resources
    private val density = resources.displayMetrics.density

    fun px(dp: Int): Int = (dp * density).roundToInt()

    /** From Android 12 on the launcher cuts widgets and what is in them to shape; before, their pictures are round themselves. */
    private val cutsToShape = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    private val pictureRadius: Float = if (cutsToShape) 0f else resources.getDimension(R.dimen.widget_radius)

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

    /** The layout for [face] at [size]; [aspect] is width by height of its page. */
    fun notebookPlan(face: NotebookFace, size: WidgetSize, aspect: Float): NotebookPlan {
        val board = face.cover.type == DocumentType.WHITEBOARD
        val words = NotebookWords(title = { sp -> width(face.cover.title, titlePaint(sp.toFloat())) }, detail = width(place(face), detailPaint))
        return WidgetSizes.notebookPlan(size, resources.configuration.fontScale, words, if (board) 1.33f else aspect, canAdd = !board, spine = face.cover.hasSpine)
    }

    /** Where the page of [cover] stands in a widget laid out by [plan], in px. */
    fun pageArea(cover: Cover, plan: NotebookPlan): PageArea {
        val r = pictureRadius
        val area = PageArea(px(plan.page.width), px(plan.page.height), spine = spineWidth(cover), mirrored = mirrored)
        return when (plan.style) {
            NotebookStyle.PAGE -> area.copy(
                foot = if (plan.label > 0) 0 else px(WidgetSizes.LABEL_HEIGHT + WidgetSizes.LABEL_GAP),
                // To the middle of the label.
                covered = Covered(
                    width = if (plan.label > 0) plan.label + 2f * WidgetSizes.LABEL_GAP else plan.page.width.toFloat(),
                    height = WidgetSizes.LABEL_GAP + WidgetSizes.LABEL_HEIGHT / 2f,
                    fade = 20f,
                ).scaled(density),
                corners = Corners(r),
            )
            NotebookStyle.SMALL -> area.copy(head = px(SMALL_HEAD), corners = if (plan.strip > 0) Corners(topLeft = r, topRight = r) else Corners(r))
            NotebookStyle.BESIDE -> area.copy(head = px(SMALL_HEAD), corners = if (mirrored) Corners(topRight = r, bottomRight = r) else Corners(topLeft = r, bottomLeft = r))
        }
    }

    fun notebook(face: NotebookFace, plan: NotebookPlan, picture: Bitmap, open: PendingIntent?, newPage: PendingIntent?): RemoteViews {
        val views = RemoteViews(
            context.packageName,
            when {
                plan.style == NotebookStyle.SMALL -> R.layout.widget_notebook_small
                plan.style == NotebookStyle.BESIDE -> R.layout.widget_notebook_beside
                plan.label > 0 -> R.layout.widget_notebook_page_wide
                plan.plus == PlusPlace.ABOVE -> R.layout.widget_notebook_page_narrow
                else -> R.layout.widget_notebook_page
            },
        )
        views.setImageViewBitmap(R.id.widget_page, picture)
        spine(views, face.cover)
        val spine = spineWidth(face.cover)
        views.setTextViewText(R.id.widget_title, face.cover.title)
        views.setInt(R.id.widget_title, "setMaxLines", plan.lines)
        if (plan.style == NotebookStyle.SMALL) {
            views.show(R.id.widget_label, plan.strip > 0)
            if (plan.strip > 0) {
                views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, plan.title.toFloat())
                // The round corners come closest to the lower one of two lines.
                val lift = if (plan.lines > 1) px(2) else 0
                views.setViewPadding(R.id.widget_label, px(plan.side) + spine, 0, px(plan.side), lift)
                views.setInt(R.id.widget_title, "setMinHeight", px(plan.strip) - lift)
            }
        } else {
            views.setTextViewText(R.id.widget_detail, place(face, plan.words))
            views.show(R.id.widget_detail, plan.detail)
            views.show(R.id.widget_plus, plan.plus != PlusPlace.NONE)
            if (plan.plus != PlusPlace.NONE) {
                ink(views, R.id.widget_plus_disc, R.id.widget_plus_icon)
                views.onTap(R.id.widget_plus, newPage)
                views.setContentDescription(R.id.widget_plus, context.getString(R.string.widget_new_page_in, face.cover.title))
            }
        }
        when (plan.style) {
            NotebookStyle.SMALL -> Unit
            NotebookStyle.BESIDE -> views.setViewPadding(android.R.id.background, 0, 0, px(plan.side), 0)
            NotebookStyle.PAGE -> {
                // Without the button the words end where they begin. A label as wide as its words gives them air.
                val beside = plan.plus == PlusPlace.BESIDE
                views.setViewPadding(R.id.widget_label, px(12), 0, px(if (beside) 4 else 12), 0)
                views.setViewPadding(R.id.widget_words, 0, 0, px(if (plan.label > 0 && beside) 8 else 0), 0)
                // The label stands in the middle of the paper, not of paper and spine.
                val gap = px(WidgetSizes.LABEL_GAP)
                views.setViewPadding(R.id.widget_label_space, gap + spine, gap, gap, gap)
            }
        }
        views.onTap(android.R.id.background, open)
        views.setContentDescription(android.R.id.background, "${face.cover.title}, ${place(face)}")
        return views
    }

    /** A widget without what it is to show: [title] says why, [detail] what a tap does. It keeps the surface of its kind. */
    fun withoutNotebook(size: WidgetSize, title: String, detail: String, shelf: Boolean, choose: PendingIntent?): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_notebook_none)
        views.setInt(android.R.id.background, "setBackgroundResource", if (shelf) R.drawable.widget_pane else R.drawable.widget_card)
        val words = size.width >= 120
        views.show(R.id.widget_label, words)
        views.show(R.id.widget_icon, !words)
        views.setTextViewText(R.id.widget_title, title)
        views.setTextViewText(R.id.widget_detail, detail)
        for (line in listOf(R.id.widget_title, R.id.widget_detail)) views.setInt(line, "setMaxLines", if (size.height >= 90) 2 else 1)
        views.onTap(android.R.id.background, choose)
        views.setContentDescription(android.R.id.background, "$title. $detail")
        return views
    }

    // ----------------------------------------------------------------- several notebooks

    /** Of a cover on a shelf in px: concentric with the widget's corners, but a small cover still has the shape of a page. */
    private fun coverRadius(plan: ShelfPlan): Float =
        (resources.getDimension(R.dimen.widget_radius) - px(plan.padding)).coerceIn(px(4).toFloat(), maxOf(px(plan.cover.width) / 4f, px(4).toFloat()))

    /** Where the page of [cover] stands on a shelf laid out by [plan], in px, with a hairline around it. */
    fun coverArea(cover: Cover, plan: ShelfPlan): PageArea {
        val round = Corners(coverRadius(plan))
        return PageArea(px(plan.cover.width), px(plan.cover.height), spine = spineWidth(cover), mirrored = mirrored, corners = if (cutsToShape) Corners() else round, edge = Edge(density, round))
    }

    fun shelf(covers: List<Cover>, plan: ShelfPlan, pictures: Map<Cover, Bitmap>, open: (Cover) -> PendingIntent?): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_shelf)
        val around = px(plan.padding) - px(WidgetSizes.SHELF_GAP) / 2
        views.setViewPadding(android.R.id.background, around, around, around, around)
        views.removeAllViews(android.R.id.background)
        for (row in 0 until plan.rows) {
            val shelf = RemoteViews(context.packageName, R.layout.widget_shelf_row)
            shelf.removeAllViews(R.id.widget_row)
            for (column in 0 until plan.columns) {
                val cover = covers.getOrNull(row * plan.columns + column)
                shelf.addView(R.id.widget_row, if (cover == null) RemoteViews(context.packageName, R.layout.widget_shelf_space) else onShelf(cover, plan, pictures.getValue(cover), open(cover)))
            }
            views.addView(android.R.id.background, shelf)
        }
        return views
    }

    private fun onShelf(cover: Cover, plan: ShelfPlan, picture: Bitmap, open: PendingIntent?): RemoteViews {
        val views = RemoteViews(context.packageName, if (plan.beside) R.layout.widget_shelf_beside else R.layout.widget_shelf_cover)
        views.setImageViewBitmap(R.id.widget_page, picture)
        views.setTextViewText(R.id.widget_title, cover.title)
        views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, if (plan.beside && plan.words >= 88) 14f else 12f)
        spine(views, cover)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) views.setViewOutlinePreferredRadius(R.id.widget_cover, coverRadius(plan), TypedValue.COMPLEX_UNIT_PX)
        views.onTap(R.id.widget_cell, open)
        views.setContentDescription(R.id.widget_cell, cover.title)
        return views
    }

    /** A shelf without notebooks: a [line] that says how it fills, with what a tap on it does. */
    fun emptyShelf(size: WidgetSize, line: String, tap: PendingIntent?): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_shelf_empty)
        views.show(R.id.widget_new, false)
        views.show(R.id.widget_line, true)
        views.setTextViewText(R.id.widget_line, line)
        views.setTextViewTextSize(R.id.widget_line, TypedValue.COMPLEX_UNIT_SP, if (size.height < 100 || size.width < 180) 12f else 14f)
        views.onTap(android.R.id.background, tap)
        views.setContentDescription(android.R.id.background, line)
        return views
    }

    /** A shelf of someone who has no notebook yet: a button for the first one, and around it the way to the library. */
    fun firstNotebook(size: WidgetSize, create: PendingIntent?, library: PendingIntent?): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_shelf_empty)
        views.show(R.id.widget_line, false)
        views.show(R.id.widget_new, true)
        newNotebook(views, label = size.width >= 160, create)
        views.onTap(android.R.id.background, library)
        views.setContentDescription(android.R.id.background, context.getString(R.string.widget_none))
        return views
    }

    /** The ink button for a new notebook, a pill with its [label] or round without. */
    private fun newNotebook(views: RemoteViews, label: Boolean, create: PendingIntent?) {
        views.show(R.id.widget_new_label, label)
        views.setViewPadding(R.id.widget_new_content, px(if (label) 16 else 12), 0, px(if (label) 20 else 12), 0)
        ink(views, R.id.widget_new_pill, R.id.widget_new_icon)
        inkText(views, R.id.widget_new_label)
        views.onTap(R.id.widget_new, create)
        views.setContentDescription(R.id.widget_new, context.getString(R.string.widget_new_notebook))
    }

    // ----------------------------------------------------------------- the quick access

    /** The quick access at [size]; [tap] is what an action does. */
    fun quick(size: WidgetSize, tap: (QuickAction) -> PendingIntent?): RemoteViews {
        val plan = WidgetSizes.quickPlan(size, label = labelWidth(14f), tileLabel = labelWidth(12f))
        val views = RemoteViews(context.packageName, if (plan.style == QuickStyle.PLUS) R.layout.widget_quick_plus else R.layout.widget_quick)
        views.setViewPadding(R.id.widget_space, px(plan.side), px(plan.above), px(plan.side), px(plan.above))
        if (plan.style == QuickStyle.PLUS) {
            quickInk(views, label = false)
            views.onTap(android.R.id.background, tap(QuickAction.NOTEBOOK))
            views.setContentDescription(android.R.id.background, context.getString(QuickAction.NOTEBOOK.description))
            return views
        }
        views.setInt(android.R.id.background, "setBackgroundResource", if (plan.style == QuickStyle.TILES) R.drawable.widget_quick_sheet else R.drawable.widget_quick_pill)
        val padding = px(plan.padding - WidgetSizes.QUICK_GAP / 2)
        views.setViewPadding(android.R.id.background, padding, padding, padding, padding)
        views.removeAllViews(android.R.id.background)
        QuickAction.entries.take(plan.count).chunked(plan.columns).forEachIndexed { row, actions ->
            val line = RemoteViews(context.packageName, R.layout.widget_shelf_row)
            line.removeAllViews(R.id.widget_row)
            actions.forEachIndexed { column, action -> line.addView(R.id.widget_row, quickButton(action, plan, row * plan.columns + column < plan.labels, tap(action))) }
            views.addView(android.R.id.background, line)
        }
        return views
    }

    private fun quickButton(action: QuickAction, plan: QuickPlan, label: Boolean, tap: PendingIntent?): RemoteViews {
        val main = action == QuickAction.NOTEBOOK
        val views = RemoteViews(
            context.packageName,
            when {
                plan.style == QuickStyle.TILES -> if (main) R.layout.widget_quick_tile_main else R.layout.widget_quick_tile
                label -> if (main) R.layout.widget_quick_labelled_main else R.layout.widget_quick_labelled
                else -> if (main) R.layout.widget_quick_round_main else R.layout.widget_quick_round
            },
        )
        views.setImageViewResource(R.id.widget_action_icon, action.icon)
        val named = plan.style == QuickStyle.TILES || label
        if (named) {
            views.setTextViewText(R.id.widget_action_label, context.getString(action.label))
            views.show(R.id.widget_action_label, label)
            views.setTextViewTextSize(R.id.widget_action_label, TypedValue.COMPLEX_UNIT_SP, if (plan.style == QuickStyle.PILL || plan.large) 14f else 12f)
        }
        if (main) quickInk(views, named)
        views.onTap(R.id.widget_action, tap)
        views.setContentDescription(R.id.widget_action, context.getString(action.description))
        return views
    }

    private fun quickInk(views: RemoteViews, label: Boolean) {
        ink(views, R.id.widget_action_shape, R.id.widget_action_icon)
        if (label) inkText(views, R.id.widget_action_label)
    }

    /** The width in dp of the longest label of the quick access in [sp]. */
    private fun labelWidth(sp: Float): Int = titlePaint(sp).let { paint -> QuickAction.entries.maxOf { width(context.getString(it.label), paint) } }

    // --------------------------------------------------------------------- the rest

    /** Where one is in the notebook: "Seite 12 von 24", or "Seite 12" when [width] dp are too few for it. */
    private fun place(face: NotebookFace, width: Int = Int.MAX_VALUE): String {
        if (face.cover.type == DocumentType.WHITEBOARD) return context.getString(R.string.type_whiteboard)
        if (face.pageCount == 1) return resources.getQuantityString(R.plurals.page_count, 1, 1)
        val all = context.getString(R.string.widget_page_of, face.pageNumber, face.pageCount)
        return if (width(all, detailPaint) <= width) all else context.getString(R.string.widget_page, face.pageNumber)
    }

    private val detailPaint = textPaint(12f, Typeface.DEFAULT)

    private fun titlePaint(sp: Float) = textPaint(sp, Typeface.create("sans-serif-medium", Typeface.NORMAL))

    private fun textPaint(sp: Float, face: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = face
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
    }

    /** The width in dp [text] needs. */
    private fun width(text: String, paint: TextPaint): Int = ceil(paint.measureText(text) / density).toInt()

    private val mirrored = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

    private val Cover.hasSpine: Boolean get() = coverColor != NEUTRAL_COLOR && type != DocumentType.WHITEBOARD

    private fun spineWidth(cover: Cover): Int = if (cover.hasSpine) resources.getDimensionPixelSize(R.dimen.widget_spine_width) else 0

    /** Colours the spine like the cards of the app do. */
    private fun spine(views: RemoteViews, cover: Cover) {
        views.show(R.id.widget_spine, cover.hasSpine)
        if (!cover.hasSpine) return
        val light = BnPalette.tone(cover.coverColor, dark = false).accent.toArgb()
        val dark = BnPalette.tone(cover.coverColor, dark = true).accent.toArgb()
        tint(views, R.id.widget_spine, light, dark)
    }

    /** Gives a button the accent of the app, or plain ink. */
    private fun ink(views: RemoteViews, shape: Int, icon: Int) {
        ink(views, shape, "setColorFilter", R.color.widget_ink, ink?.light, ink?.dark)
        ink(views, icon, "setColorFilter", R.color.widget_on_ink, ink?.onLight, ink?.onDark)
    }

    private fun inkText(views: RemoteViews, label: Int) = ink(views, label, "setTextColor", R.color.widget_on_ink, ink?.onLight, ink?.onDark)

    private fun ink(views: RemoteViews, id: Int, method: String, plain: Int, light: Int?, dark: Int?) {
        // Before Android 12 there is only plain ink, and that is what the layouts have.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (light != null && dark != null) views.setColorInt(id, method, light, dark) else views.setColor(id, method, plain)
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
        /** A small page has a small margin, but the corner of a widget is as round as on a large one. */
        private const val SMALL_HEAD = 8

        fun isNight(context: Context): Boolean =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
}

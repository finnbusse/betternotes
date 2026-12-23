package de.finnbusse.betternotes.feature.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAppWidgetManager

/** The home screen as the widgets know it: places them, remembers what was sent, draws and taps it. */
internal class Launcher(private val context: Context) {
    val manager: AppWidgetManager = AppWidgetManager.getInstance(context)
    val shadow: ShadowAppWidgetManager = shadowOf(manager)
    private var next = 1

    init {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_APP_WIDGETS, true)
        for (kind in WidgetKind.entries) shadow.addInstalledProvider(info(ComponentName(context, kind.provider)))
    }

    private fun info(provider: ComponentName) = AppWidgetProviderInfo().also { it.provider = provider }

    fun ids(kind: WidgetKind): List<Int> = manager.getAppWidgetIds(ComponentName(context, kind.provider)).toList()

    /** A widget of [kind] on the home screen that has [sizes]; nothing was sent to it yet. */
    fun place(kind: WidgetKind, vararg sizes: WidgetSize = arrayOf(WidgetSize(176, 196))): Int = place(ComponentName(context, kind.provider), *sizes)

    fun place(provider: ComponentName, vararg sizes: WidgetSize): Int {
        val id = next++
        shadow.addBoundWidget(id, info(provider))
        resize(id, *sizes)
        return id
    }

    fun resize(id: Int, vararg sizes: WidgetSize) = manager.updateAppWidgetOptions(
        id,
        Bundle().apply { putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, ArrayList(sizes.map { SizeF(it.width.toFloat(), it.height.toFloat()) })) },
    )

    /** What was sent to [id] last; null when nothing was. The same object as long as nothing new is sent. */
    fun sent(id: Int): RemoteViews? {
        val infos = ShadowAppWidgetManager::class.java.getDeclaredField("widgetInfos").apply { isAccessible = true }.get(shadow) as Map<*, *>
        val info = infos[id]!!
        return info.javaClass.getDeclaredField("lastRemoteViews").apply { isAccessible = true }.get(info) as RemoteViews?
    }

    fun draw(id: Int, size: WidgetSize): ViewGroup = draw(context, sent(id)!!, size)

    companion object {
        /** Inflates [views] the way a launcher does and lays them out at [size]. */
        fun draw(context: Context, views: RemoteViews, size: WidgetSize): ViewGroup {
            val density = context.resources.displayMetrics.density
            val host = FrameLayout(context)
            host.addView(views.apply(context, host), FrameLayout.LayoutParams(-1, -1))
            val w = (size.width * density).toInt()
            val h = (size.height * density).toInt()
            host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, w, h)
            return host
        }
    }
}

/** This view and everything in it that can be seen. */
internal fun View.shown(): List<View> =
    if (visibility != View.VISIBLE) emptyList() else listOf(this) + ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).shown() } }.orEmpty())

internal fun View.texts(): List<String> = shown().filterIsInstance<TextView>().map { it.text.toString() }

package de.finnbusse.betternotes.feature.widget

import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.view.drawToBitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    private val hosts = HashMap<Int, Host>()

    /** The widget [id] as it is on the home screen now, after everything that was drawn before. */
    fun draw(id: Int, size: WidgetSize): ViewGroup = hosts.getOrPut(id) { Host(context) }.show(sent(id)!!, size)

    /**
     * The view a home screen has for one widget. It stays for as long as the widget is there: an
     * update with the same layout is applied to what is there already, so whatever an update does
     * not say is left as an earlier one had it. [show] makes sure that nothing is.
     */
    class Host(private val context: Context) {
        private val view = AppWidgetHostView(context)

        fun show(views: RemoteViews, size: WidgetSize): ViewGroup {
            put(view, views, size)
            val fresh = draw(context, views, size)
            assertEquals("words of an earlier state", fresh.texts(), view.texts())
            assertEquals("left of an earlier state", fresh.touchable(), view.touchable())
            assertTrue("something looks as in an earlier state: ${view.texts()}", fresh.drawToBitmap().sameAs(view.drawToBitmap()))
            return view
        }

        private fun View.touchable() = shown().map { listOf(it.id, it.contentDescription, it.hasOnClickListeners(), it.left, it.top, it.width, it.height) }
    }

    companion object {
        /** Inflates [views] the way a launcher does and lays them out at [size]. */
        fun draw(context: Context, views: RemoteViews, size: WidgetSize): ViewGroup = AppWidgetHostView(context).also { put(it, views, size) }

        private fun put(host: AppWidgetHostView, views: RemoteViews, size: WidgetSize) {
            fun lay() {
                val density = host.resources.displayMetrics.density
                val w = (size.width * density).toInt()
                val h = (size.height * density).toInt()
                host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                host.layout(0, 0, w, h)
            }
            // It takes the views for the size it knows. What Robolectric has for updateAppWidget would
            // inflate them anew each time; this is what the system does in there.
            lay()
            AppWidgetHostView::class.java.getDeclaredMethod("applyRemoteViews", RemoteViews::class.java, Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(host, views, false)
            lay()
        }
    }
}

/** This view and everything in it that can be seen. */
internal fun View.shown(): List<View> =
    if (visibility != View.VISIBLE) emptyList() else listOf(this) + ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).shown() } }.orEmpty())

internal fun View.texts(): List<String> = shown().filterIsInstance<TextView>().map { it.text.toString() }

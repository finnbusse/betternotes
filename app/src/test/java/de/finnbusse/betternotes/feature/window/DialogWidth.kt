package de.finnbusse.betternotes.feature.window

import android.content.Context
import android.content.res.Resources
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.TYPE_APPLICATION

/**
 * Robolectric gives the window of a dialog all the width of the display. A device gives it no more
 * than the system prefers for dialogs, and that is less than a phone has. Measured with both widths
 * by turns, a dialog with a text field never comes to rest here either.
 */
internal object DialogWidth {
    /** From now on the dialogs of the running test are as wide as on a device. */
    fun asOnADevice(context: Context) {
        val preferred = Resources.getSystem().run { getDimensionPixelSize(getIdentifier("config_prefDialogWidth", "dimen", "android")) }
        // Where there is more room, the width of the dialog itself is the limit.
        if (context.resources.configuration.smallestScreenWidthDp >= 600) return
        val global = Class.forName("android.view.WindowManagerGlobal")
        val views = global.getDeclaredField("mViews").apply { isAccessible = true }
        val instance = global.getMethod("getInstance").invoke(null)
        @Suppress("UNCHECKED_CAST")
        views.set(instance, Windows(preferred, views.get(instance) as Collection<View>))
    }

    /** The windows of the app; a dialog gets its width when it comes to them, before it is laid out. */
    private class Windows(private val width: Int, open: Collection<View>) : ArrayList<View>(open) {
        override fun add(element: View): Boolean {
            val params = element.layoutParams as? WindowManager.LayoutParams
            if (params?.type == TYPE_APPLICATION && params.width == WRAP_CONTENT) params.width = width
            return super.add(element)
        }
    }
}

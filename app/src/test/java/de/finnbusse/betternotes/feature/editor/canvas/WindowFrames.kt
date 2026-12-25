package de.finnbusse.betternotes.feature.editor.canvas

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import org.robolectric.Shadows.shadowOf

/**
 * The frames of an activity's window, drawn as the system draws them: the listeners before the
 * drawing, then the views that have changed, then the whole picture from what every view has
 * recorded. Tells which views were drawn again and how much of the window that is.
 */
internal class WindowFrames(private val activity: Activity) {
    private val window: View get() = activity.window.decorView

    /** The canvas views in the window, from left to right. */
    fun canvases(): List<CanvasHostView> = all().filterIsInstance<CanvasHostView>().sortedBy { place(it).left }

    /** Small views that are drawn in beside a canvas. */
    private fun smallViews(): List<View> {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        return (0 until content.childCount).map(content::getChildAt).filterIsInstance<LayerView>()
    }

    /** Those for wet ink, one for every canvas. They are square; beside each there is one for the number in the pill. */
    fun inkViews(): List<View> = smallViews().filter { it.width == it.height }

    /** What was drawn again in the latest frame. */
    var pagesDrawn = false
        private set
    var overlayDrawn = false
        private set
    var inkViewDrawn = false
        private set

    /** Pixels of the window that the latest frame had to draw again: all of them unless only small views have changed. */
    var damaged = 0L
        private set

    private var smallWereAt = emptyList<Rect>()

    /** Where a view is in the window, moved and scaled as it is. */
    fun place(v: View): Rect {
        val at = IntArray(2).also(v::getLocationInWindow)
        return Rect(at[0], at[1], at[0] + (v.width * v.scaleX).toInt(), at[1] + (v.height * v.scaleY).toInt())
    }

    private fun all(): List<View> {
        val out = ArrayList<View>()
        fun add(v: View) {
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) add(v.getChildAt(i))
        }
        add(window)
        return out
    }

    /** Something has changed since the latest frame. */
    val isDue: Boolean get() = all().any { it !is ViewGroup && it.isDirty }

    /** A frame nobody looks at. A picture is as large as the window: what is not needed must not pile up. */
    fun skip() = next().recycle()

    /** Frame after frame, with whatever happens on the main thread between them, until nothing changes any more on [h]. */
    fun rest(h: CanvasHarness, each: (Bitmap) -> Unit = {}) {
        val looper = shadowOf(Looper.getMainLooper())
        val end = System.currentTimeMillis() + 60_000
        while (true) {
            check(System.currentTimeMillis() < end) { "it never comes to rest" }
            when {
                isDue -> next().let { each(it); it.recycle() }
                !looper.isIdle -> looper.runOneTask()
                !h.controller.isRenderIdle -> Thread.sleep(1)
                h.controller.animator.isRunning -> h.advance(8)
                else -> return
            }
        }
    }

    fun next(): Bitmap {
        window.viewTreeObserver.dispatchOnPreDraw()
        val small = smallViews()
        val hosts = canvases()
        val smallAt = small.map(::place)
        val dirty = small.map { it.isDirty }
        val others = all().any { it !is ViewGroup && it !in small && it.isDirty }
        pagesDrawn = hosts.any { it.getChildAt(0).isDirty }
        overlayDrawn = hosts.any { it.getChildAt(1).isDirty }
        inkViewDrawn = inkViews().any { it.isDirty }
        val whole = window.width.toLong() * window.height
        damaged = if (others) whole else {
            val area = Rect()
            for (i in small.indices) if (dirty[i]) {
                area.union(smallAt[i])
                smallWereAt.getOrNull(i)?.let(area::union)
            }
            if (area.intersect(0, 0, window.width, window.height)) area.width().toLong() * area.height() else 0
        }
        smallWereAt = smallAt
        return picture()
    }

    /**
     * What is on the screen; draws whatever is still to be drawn. The looper stands still: nothing
     * else happens between two frames unless the test lets it.
     */
    private fun picture(): Bitmap {
        val bmp = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(activity.window, bmp, {}, Handler(Looper.getMainLooper()))
        return bmp
    }
}

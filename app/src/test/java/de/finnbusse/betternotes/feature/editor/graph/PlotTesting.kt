package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.Rect
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.render.InkGround
import java.util.concurrent.Executor
import kotlin.math.ceil

/** Works at once, on the thread that asks. */
internal val AtOnce = Executor { it.run() }

/** A canvas without anything on it: an A4 page at ([left], [top]) px, and a count of all that was asked for. */
internal class TestPlotCanvas(
    override var scale: Float = 3.38f,
    var left: Float = 200f,
    var top: Float = 100f,
    override val density: Float = 2f,
) : PlotCanvas {
    override val pageId = "page"
    override var isPhone = false
    override var fitScale = 3.38f
    override var pageWidth = 595f
    override var pageHeight = 842f
    override var ground = InkGround(PaperColors.WHITE, null, true)
    override var isWriting = false

    override fun screenX(pageX: Float) = left + pageX * scale
    override fun screenY(pageY: Float) = top + pageY * scale
    override fun pageX(screenX: Float) = (screenX - left) / scale
    override fun pageY(screenY: Float) = (screenY - top) / scale

    var frameAsked = false
    var redraws = 0
    val ticks = ArrayList<Tick>()
    var excluded = emptyList<Rect>()
    var inserted: String? = null
    var wentTo: InsertedInk? = null
    var refuses = false
    var shows = false

    override fun requestFrame() {
        frameAsked = true
    }

    override fun redraw() {
        redraws++
    }

    override fun tick(tick: Tick) {
        ticks += tick
    }

    override fun excludeGestures(areas: List<Rect>) {
        excluded = areas
    }

    override fun insert(spec: String): InsertedInk? {
        if (refuses) return null
        inserted = spec
        return InsertedInk(0f, 0f, 100f, 100f, 7L)
    }

    override fun goTo(ink: InsertedInk) {
        wentTo = ink
    }

    override fun isShown(ink: InsertedInk) = shows
    override fun clipOutShown(canvas: Canvas, ink: InsertedInk) = Unit

    /** The frames of the canvas as long as one is asked for, up to [ms]; how many there were. [each] runs after each of them. */
    fun frames(guests: PageGuests, ms: Int = 2_000, stepMs: Int = 16, each: (Int) -> Unit = {}): Int {
        var n = 0
        while (frameAsked && n < ceil(ms.toFloat() / stepMs)) {
            frameAsked = false
            if (guests.step(stepMs / 1000f)) frameAsked = true
            each(++n)
        }
        return n
    }
}

/** An engine that remembers what it was asked for. */
internal class CountingOutlines : PlotOutlines by PlotOutlines.Native {
    val asked = ArrayList<String>()

    override fun preview(spec: String): ByteArray {
        asked += spec
        return PlotOutlines.Native.preview(spec)
    }

    /** The terms of the curves that were drawn since the last call. */
    fun curves(): List<String> = asked.filter { "\naxes" !in it }.map { it.trim().lines().last() }.also { asked.clear() }
}

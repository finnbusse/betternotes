package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.Rect
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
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
    override var isNarrow = false
    override var fitScale = 3.38f
    override var pageWidth = 595f
    override var pageHeight = 842f
    override var grid = PLAIN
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

    override var now = 10_000L
    private val coming = ArrayList<Pair<Long, () -> Unit>>()

    override fun later(ms: Long, act: () -> Unit): () -> Unit {
        val it = now + ms to act
        coming += it
        return { coming -= it }
    }

    override var sliderPage = SliderPage(595f, 842f, PrintedGrid.of(PaperTemplate.GRID, 28.3465f / 2, 595f, 842f)) { 0f }
    var looked = 0

    override fun lookAround(x: Float, y: Float) {
        looked++
    }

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

    /**
     * [ms] go by, with a frame whenever one is asked for; how many there were. [each] runs after each of them.
     * When nothing is to come any more the rest of the time is left out.
     */
    fun frames(guests: PageGuests, ms: Int = 2_000, stepMs: Int = 16, each: (Int) -> Unit = {}): Int {
        var n = 0
        val end = now + ceil(ms.toFloat() / stepMs).toInt() * stepMs
        while (now < end && (frameAsked || coming.isNotEmpty())) {
            now += stepMs
            coming.filter { it.first <= now }.forEach { if (coming.remove(it)) it.second() }
            if (!frameAsked) continue
            frameAsked = false
            if (guests.step(stepMs / 1000f)) frameAsked = true
            each(++n)
        }
        return n
    }

    /** [ms] go by, whether something happens or not. */
    fun wait(guests: PageGuests, ms: Int) {
        val end = now + ms
        frames(guests, ms)
        now = maxOf(now, end)
    }
}

/** An engine that remembers what it was asked for. */
internal class CountingOutlines : PlotOutlines by PlotOutlines.Native {
    val asked = ArrayList<String>()

    /** How often it has looked for the places of a curve. */
    var looked = 0
        private set

    override fun preview(spec: String): ByteArray {
        asked += spec
        return PlotOutlines.Native.preview(spec)
    }

    override fun places(question: PlacesQuestion): CurvePlaces {
        looked++
        return PlotOutlines.Native.places(question)
    }

    /** The terms of the curves that were drawn since the last call. */
    fun curves(): List<String> = asked.filter { "\naxes" !in it }.map { it.trim().lines().last() }.also { asked.clear() }
}

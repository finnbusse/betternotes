package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.Rect
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.render.InkGround

/**
 * The canvas and the page a graph lies on, as far as the graph needs to know them. Main thread.
 * Screen means px of the canvas view, page means pt of the page.
 */
internal interface PlotCanvas {
    val pageId: String

    /** px per dp. */
    val density: Float

    /** Handles are a little easier to hit, and stay away from the edges the system listens at. */
    val isPhone: Boolean

    /** The window is no wider than a graph, as that of a phone held upright: the sliders come to stand below it. */
    val isNarrow: Boolean

    /** px per pt now, and when all of the page is seen in the window. */
    val scale: Float
    val fitScale: Float

    /** The size of the page; 0 for a board without an end. */
    val pageWidth: Float
    val pageHeight: Float

    /** The lines printed on it now: its paper can be changed while a graph is open. */
    val grid: PrintedGrid

    /** What its ink is seen on. */
    val ground: InkGround

    /** A stroke is being drawn: nothing else takes time. */
    val isWriting: Boolean

    fun screenX(pageX: Float): Float
    fun screenY(pageY: Float): Float
    fun pageX(screenX: Float): Float
    fun pageY(screenY: Float): Float

    /** Now, in ms, as touches count it. */
    val now: Long

    /** Calls [act] in [ms], unless what it returns is called before. */
    fun later(ms: Long, act: () -> Unit): () -> Unit

    /** The page as sliders look for their places on it. Its ink is what [lookAround] has seen last; before that there is none. */
    val sliderPage: SliderPage

    /** Looks at the ink of the page anew, beside the main thread; on a board only around ([x], [y]). */
    fun lookAround(x: Float, y: Float)

    /** Asks for a frame with `PageGuests.step`. */
    fun requestFrame()

    /** Asks for a new picture of the overlay. */
    fun redraw()
    fun tick(tick: Tick)

    /** Gestures of the system do not begin in [areas] (screen); an empty list gives everything back. */
    fun excludeGestures(areas: List<Rect>)

    /** Adds the plot [spec] to the page as one undo step; null when nothing was added. */
    fun insert(spec: String): InsertedInk?

    /** Takes the page to where [ink] is seen, when nothing of it is in view. */
    fun goTo(ink: InsertedInk)

    /** The pages show [ink] themselves everywhere in view. */
    fun isShown(ink: InsertedInk): Boolean

    /** Takes out of what is drawn next on [canvas] (screen) where the pages show [ink] themselves already. */
    fun clipOutShown(canvas: Canvas, ink: InsertedInk)
}

/** Ink that was just added: where it is on the page (pt), and the first revision of the page that has it. */
internal class InsertedInk(val left: Float, val top: Float, val right: Float, val bottom: Float, val revision: Long)

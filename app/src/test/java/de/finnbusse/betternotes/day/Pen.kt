package de.finnbusse.betternotes.day

import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.TileGrid
import org.junit.Assert.assertEquals
import kotlin.math.sin
import kotlin.random.Random

/**
 * Somebody who writes on the [tablet]: lines of eight words with four to eight strokes, a stroke
 * every 0.4 seconds, up to a minute of listening after each line and now and then some more. The same
 * seed writes the same. The events go to the window and from there the way they go on a tablet.
 */
internal class Pen(private val tablet: Tablet) {
    /** How many strokes the pages have that were written on, and what notebooks they belong to. */
    val expected = HashMap<String, Int>()
    val notebooks = HashMap<String, String>()

    /** Strokes that were written in all. */
    var strokes = 0
        private set

    /** What the strokes have cost while they were drawn and in the moment after: frames, and pixels above the page in them. */
    var strokeFrames = 0L
        private set
    var strokePixels = 0L
        private set

    /** How often the pages were drawn anew while nobody touched them. */
    var redrawnAtRest = 0L
        private set

    /** Places of tiles that the strokes touch, added up over all of them. */
    var touchedTiles = 0L
        private set

    /** A stroke whose ink is not known to be on the disk yet: the page has it from [revision] on. */
    private class Unsafe(val page: Long, val revision: Long, val since: Long)

    private val unsafe = ArrayDeque<Unsafe>()
    private var longest = 0L

    /** The longest time from the pen leaving the paper to the ink being on the disk. */
    val longestUnsafe: Long get() = maxOf(longest, unsafe.firstOrNull()?.let { SystemClock.uptimeMillis() - it.since } ?: 0)
    var isDown = false
        private set
    private var lastAt = Long.MIN_VALUE / 2

    /** The pen writes, or has just done so. */
    val isBusy: Boolean get() = isDown || SystemClock.uptimeMillis() - lastAt < 1_000

    /** Asks whether what was written is on the disk by now. */
    fun look() {
        unsafe.removeAll { stroke ->
            val safe = (tablet.logged[stroke.page] ?: 0) >= stroke.revision
            if (safe) longest = maxOf(longest, SystemClock.uptimeMillis() - stroke.since)
            safe
        }
    }

    /** A line of a lesson at [top] of the page in the middle of [canvas], and what comes after it. */
    fun line(canvas: CanvasHostView, random: Random, top: Float, left: Float = LEFT, words: Int = WORDS, listen: LongRange = 3_000L..60_000L) {
        repeat(words) { i ->
            word(canvas, random, top, left + i * WORD)
            VirtualDay.advance(random.nextLong(200, 700))
        }
        VirtualDay.advance(SETTLED_MS)
        val before = tablet.costs()
        VirtualDay.advance(random.nextLong(listen.first, listen.last))
        redrawnAtRest += (tablet.costs() - before)[Count.DRAW_PAGES]
        if (random.nextInt(100) < 3) VirtualDay.advance(random.nextLong(120_000, 300_000))
    }

    /** A word; its last stroke has just been written. Without [ink]: the same with a tool that leaves none. */
    fun word(canvas: CanvasHostView, random: Random, top: Float, left: Float = LEFT, ink: Boolean = true) {
        val page = canvas.shownPage
        val strokes = random.nextInt(4, 9)
        repeat(strokes) { i ->
            if (i > 0) VirtualDay.advance(random.nextLong(80, 250))
            stroke(canvas, page, random, left + i * LETTER, top, random.nextLong(120, 350), ink)
        }
    }

    /** One stroke of a letter that takes [ms], from ([x], [y]) on. */
    fun stroke(canvas: CanvasHostView, page: PageSlot, random: Random, x: Float, y: Float, ms: Long, ink: Boolean = true) {
        val height = 5f + random.nextFloat() * 6f
        val phase = random.nextFloat() * 6f
        val samples = (ms / SAMPLE_MS).toInt()
        val ground = RectF(x - INK, y - height - INK, x + LETTER * 1.2f + INK, y + height + INK)
        draw(canvas, page, samples, ink, ground, { x + LETTER * 1.2f * it / samples }, { y + height * sin(phase + it * 6f / samples) })
    }

    /** Marks from ([left], [y]) to [right] with the tool that is chosen, as fast as one does that; the hand trembles. */
    fun mark(canvas: CanvasHostView, left: Float, right: Float, y: Float) {
        val samples = (60 + (right - left) / 2).toInt()
        val wide = canvas.controller.toolState.value.highlighterWidth
        draw(canvas, canvas.shownPage, samples, ink = true, RectF(left - wide, y - wide, right + wide, y + wide), { left + (right - left) * it / samples }, { y + sin(it * 0.4f) })
    }

    /** A stroke of [samples] at ([dx], [dy]), whose ink stays within [ground]. */
    private fun draw(canvas: CanvasHostView, page: PageSlot, samples: Int, ink: Boolean, ground: RectF, dx: (Int) -> Float, dy: (Int) -> Float) {
        val controller = canvas.controller
        if (ink) expected.getOrPut(page.id) { strokesOn(page) }
        notebooks[page.id] = controller.docId
        val at = IntArray(2).also(canvas::getLocationInWindow)
        val before = tablet.costs()
        val down = SystemClock.uptimeMillis()
        fun coords(i: Int) = MotionEvent.PointerCoords().apply {
            this.x = at[0] + controller.toScreenX(page, dx(i))
            this.y = at[1] + controller.toScreenY(page, dy(i))
            pressure = 0.4f + 0.3f * sin(i * 0.4f)
            size = 0.05f
        }
        fun event(action: Int, i: Int, time: Long) = event(action, down, time, coords(i))
        fun send(event: MotionEvent) {
            lastAt = SystemClock.uptimeMillis()
            tablet.activity.dispatchTouchEvent(event)
            event.recycle()
        }
        isDown = true
        send(event(MotionEvent.ACTION_DOWN, 0, down))
        var i = 1
        while (i <= samples) {
            val last = minOf(samples, i + BATCH - 1)
            VirtualDay.advance((last - i + 1) * SAMPLE_MS)
            val move = event(MotionEvent.ACTION_MOVE, i, down + i * SAMPLE_MS)
            for (k in i + 1..last) move.addBatch(down + k * SAMPLE_MS, arrayOf(coords(k)), 0)
            send(move)
            i = last + 1
        }
        VirtualDay.advance(Tablet.FRAME_MS)
        val drawn = tablet.costs() - before
        val handle = page.engine!!.handle
        val revision = NativeEngine.pageRevision(handle)
        send(event(MotionEvent.ACTION_UP, samples, SystemClock.uptimeMillis()))
        isDown = false
        if (!ink) return
        strokeFrames += drawn.frames
        strokePixels += drawn[Count.OVERLAY_PIXELS]
        check(NativeEngine.pageRevision(handle) > revision) { "the stroke is not on the page" }
        unsafe += Unsafe(handle, NativeEngine.pageRevision(handle), SystemClock.uptimeMillis())
        strokes++
        expected.merge(page.id, 1, Int::plus)
        val size = TileGrid.tileSizePt(controller.renderLevel)
        val columns = TileGrid.index(ground.left, size)..TileGrid.index(ground.right, size)
        val rows = TileGrid.index(ground.top, size)..TileGrid.index(ground.bottom, size)
        touchedTiles += columns.count().toLong() * rows.count()
    }

    /** The pen touches the page in the middle of [canvas] at ([x], [y]). */
    fun tap(canvas: CanvasHostView, x: Float, y: Float) {
        val at = place(canvas, x, y)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = event(action, down, SystemClock.uptimeMillis(), at)
            tablet.activity.dispatchTouchEvent(event)
            event.recycle()
            VirtualDay.advance(40)
        }
    }

    /** The pen is held above the page. */
    fun hover(canvas: CanvasHostView, x: Float, y: Float) = hover(canvas, x, y, if (hovers) MotionEvent.ACTION_HOVER_MOVE else MotionEvent.ACTION_HOVER_ENTER)

    fun hoverAway(canvas: CanvasHostView) = hover(canvas, 0f, 0f, MotionEvent.ACTION_HOVER_EXIT)

    private var hovers = false

    private fun hover(canvas: CanvasHostView, x: Float, y: Float, action: Int) {
        hovers = action != MotionEvent.ACTION_HOVER_EXIT
        val now = SystemClock.uptimeMillis()
        val event = event(action, now, now, place(canvas, x, y).apply { pressure = 0f })
        tablet.activity.dispatchGenericMotionEvent(event)
        event.recycle()
    }

    private fun place(canvas: CanvasHostView, x: Float, y: Float): MotionEvent.PointerCoords {
        val at = IntArray(2).also(canvas::getLocationInWindow)
        val page = canvas.shownPage
        return MotionEvent.PointerCoords().apply {
            this.x = at[0] + canvas.controller.toScreenX(page, x)
            this.y = at[1] + canvas.controller.toScreenY(page, y)
            pressure = 0.5f
            size = 0.05f
        }
    }

    private fun event(action: Int, down: Long, time: Long, at: MotionEvent.PointerCoords) = MotionEvent.obtain(
        down, time, action, 1, arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }), arrayOf(at),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN, 0,
    )

    /** The page on the screen has every stroke that was written on it. */
    fun checkInk(canvas: CanvasHostView) = assertEquals(expected.getValue(canvas.shownPage.id), strokesOn(canvas.shownPage))

    private fun strokesOn(page: PageSlot) = NativeEngine.pageElementCount(page.engine!!.handle, NativeEngine.KIND_STROKE)

    private val CanvasHostView.shownPage: PageSlot get() = controller.run { slots[viewport.centerPage()] }

    companion object {
        private const val SAMPLE_MS = 8L

        /** Eight samples to an event, more than a tablet has: a frame draws a longer piece of the stroke, and the test takes less time. */
        private const val BATCH = 8
        private const val WORDS = 8
        const val LEFT = 50f
        private const val WORD = 62f
        private const val LETTER = 7f

        /** After this time a stroke has become part of the page. */
        private const val SETTLED_MS = 1_500L

        /** So far around the line the ink may reach. */
        private const val INK = 3f

        /** Where the lines of a page are. */
        val LINES = List(25) { 60f + it * 30f }
    }
}

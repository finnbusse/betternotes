package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.RectF
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * What a pen does without another tool: ink it scribbles through goes, a line that ends in a rest
 * becomes a clean shape, and resting on selects what that shape encloses. The engine decides what
 * is a scribble and what is a shape, [PenLoop] what is a line around something.
 *
 * It belongs behind the other helpers in the [StrokeAssists] of its canvas: a stroke that one of them
 * has led is none of these. While the pen writes, only its way is kept.
 */
internal class PenGestures(private val c: CanvasEditorController) : StrokeAssist {
    /** The way of the pen, `x, y` in pt of the page. */
    private var way = FloatArray(512)
    private var n = 0

    /** The stroke is held as a shape. */
    private var isShape = false

    private val below = PrintBelow(c)
    private val dirty = FloatArray(4)
    private var explained = false

    /** Scribbles that are being decided about, and pictures of ink that goes. */
    private var inTheWorks = 0
    val isIdle: Boolean get() = inTheWorks == 0

    private var closing: LoopClose? = null

    /** A line closes round what it has selected, and the frame of the selection comes out of it. */
    val isClosing: Boolean get() = closing.let { it != null && c.effects.shows(it) }

    override fun begin(s: LiveStroke) {
        n = 0
        isShape = false
    }

    override fun move(s: LiveStroke) {
        if (s.tool != Tool.PEN || !c.tools.holdToShape) return
        for (i in 0 until s.count) follow(s.pts[5 * i], s.pts[5 * i + 1])
    }

    private fun follow(x: Float, y: Float) {
        if (n > 0 && hypot(x - way[2 * n - 2], y - way[2 * n - 1]) * c.viewport.scale < STEP_PX) return
        if (way.size < 2 * n + 2) way = way.copyOf(2 * way.size)
        way[2 * n] = x
        way[2 * n + 1] = y
        n++
    }

    override fun hold(s: LiveStroke, stage: Int): Boolean {
        if (s.tool != Tool.PEN) return false
        if (stage == 1) {
            val shape = c.engineCall { NativeEngine.strokeSnapShape(s.handle, NativeEngine.SHAPE_MASK_ALL) } ?: NativeEngine.SHAPE_NONE
            isShape = shape != NativeEngine.SHAPE_NONE
            if (isShape) {
                c.feel(Tick.SNAP)
                c.input.showShape()
                return true
            }
            return PenLoop.of(way, n, s.glassMmPerPt)?.let(::encircle) ?: false
        }
        if (!isShape) return false
        val line = c.engineCall { NativeEngine.strokeShapeLine(s.handle) } ?: return false
        return PenLoop.isClosed(line) && encircle(line)
    }

    /** Selects what lies within [line], if anything does. */
    private fun encircle(line: FloatArray): Boolean {
        val ink = c.input.encircle(line, line.size / 2) ?: return false
        c.feel(Tick.LONG_PRESS)
        val count = c.selectionState.count
        c.host?.say(c.context.resources.getQuantityString(R.plurals.editor_pages_selected, count, count))
        if (c.motionAllowed()) closing = LoopClose(c, ink, line, c.selectionState.frame).also(c.effects::start)
        return true
    }

    override fun ended(s: LiveStroke, elementId: Long) {
        if (s.tool != Tool.PEN || s.penStyle == PenStyle.PENCIL || isShape || s.cutOff || !c.tools.scratchToErase) return
        val page = s.ps.engine ?: return
        decide(s.ps, page, elementId, s.glassMmPerPt, isNew = !s.replayed, late = false)
    }

    /**
     * What goes with the stroke [scratch], if it is a scribble. The hand has just drawn it when it [isNew]; by the
     * time it is [late] the pen may write again.
     */
    private fun decide(ps: PageSlot, page: EnginePage, scratch: Long, glass: Float, isNew: Boolean, late: Boolean) {
        if (ps.engine !== page || c.readOnly || isGraphOn(ps)) return
        if (waitsForLines(ps, page, scratch, glass, isNew)) return
        val samples = c.engineCall { NativeEngine.scratchNear(page.handle, scratch, glass, dirty) } ?: 0
        if (samples == 0) return
        val area = RectF(dirty[0], dirty[1], dirty[2], dirty[3])
        val isPrinted = below.isOn(ps, area)
        val under = if (isPrinted) below.atHand(ps, area, glass) else null
        val first = if (samples <= AT_ONCE) plan(page, scratch, glass, under) else null
        if (first != null && (first.isEmpty() || !isPrinted || under != null)) {
            scratchOut(ps, page, scratch, first, felt = isNew, seen = isNew && !(late && c.isDrawing.value))
            return
        }
        // Over a page full of ink, or where the print has to be drawn, it takes longer than a frame: all of it stays until that is decided.
        inTheWorks++
        c.scope.launch {
            try {
                var ids = first ?: withContext(Dispatchers.Default) { plan(page, scratch, glass, under) }
                if (isPrinted && under == null && ids.isNotEmpty()) {
                    val drawn = below.draw(ps, area, glass)
                    ids = if (drawn == null) NOTHING else withContext(Dispatchers.Default) { plan(page, scratch, glass, drawn) }
                }
                // the pen may write again by now, and nothing runs beside it
                if (ps.engine === page && !c.readOnly && !isGraphOn(ps) && !waitsForLines(ps, page, scratch, glass, isNew)) {
                    scratchOut(ps, page, scratch, ids, felt = isNew, seen = isNew && !c.isDrawing.value)
                }
            } finally {
                inTheWorks--
            }
        }
    }

    /**
     * Ink that goes from one page to another is seen where it will be, and is in the page it came from until it is safe there:
     * a scribble goes through what one sees, so it is decided about when all of it lies where it is seen. False when nothing is on its way.
     */
    private fun waitsForLines(ps: PageSlot, page: EnginePage, scratch: Long, glass: Float, isNew: Boolean): Boolean {
        val waits = SharedPages.movesLines(c.docId)?.defer(undo = false) {
            inTheWorks--
            decide(ps, page, scratch, glass, isNew, late = true)
        } == true
        if (waits) inTheWorks++
        return waits
    }

    /** What lies under a graph that is being worked on is hard to see, and what it stands on is not to go. */
    private fun isGraphOn(ps: PageSlot) = SharedPages.graphOn(c.docId, ps.id) != null || SharedPages.hasNewGraph(c.docId, ps.id, below = -Float.MAX_VALUE)

    /** The ink the scribble [scratch] goes through, where [under] is printed below it; on any thread. */
    private fun plan(page: EnginePage, scratch: Long, glassMmPerPt: Float, under: PrintBelow.Picture?): LongArray = c.engineCall {
        NativeEngine.scratchPlan(
            page.handle, scratch, glassMmPerPt, under?.pixels, under?.width ?: 0, under?.height ?: 0, under?.left ?: 0f, under?.top ?: 0f, under?.pxPerPt ?: 0f,
        )
    } ?: NOTHING

    /** [ids], the ink under the scribble [scratch], goes with it; it is [felt] when the hand has just drawn it, and [seen] to fade. */
    private fun scratchOut(ps: PageSlot, page: EnginePage, scratch: Long, ids: LongArray, felt: Boolean, seen: Boolean) {
        if (ids.isEmpty()) return
        val count = c.engineCall { NativeEngine.scratchErase(page.handle, scratch, ids, dirty) } ?: 0
        if (count == 0) return
        val revision = c.engineCall { NativeEngine.pageRevision(page.handle) } ?: 0L
        if (felt) c.feel(Tick.SNAP)
        if (seen && c.motionAllowed()) fade(ps, page, revision)
        // the scratch is a step of its own: undone once, what was under it is back, and it lies on it as ink
        c.applied(ps, dirty, 1, layer = TileGrid.LAYER_INK)
        // some of it may have been selected while it was decided
        if (c.selectionState.slot === ps) c.selectionState.verify(ps)
        tell()
    }

    private fun fade(ps: PageSlot, page: EnginePage, revision: Long) {
        val area = RectF(dirty[0], dirty[1], dirty[2], dirty[3])
        if (!c.renderer.cutToView(ps, area)) return
        val fade = ScratchFade(c, ps, page, area, revision)
        c.effects.start(fade)
        inTheWorks++
        c.scope.launch {
            try {
                fade.prepare()
            } finally {
                inTheWorks--
            }
        }
    }

    /** The first time it is said what has happened, and where to turn it off. */
    private fun tell() {
        if (explained || c.settings.scratchExplained) {
            c.host?.say(c.context.getString(R.string.gestures_scratched_spoken))
            return
        }
        explained = true
        c.app.scope.launch { c.app.settings.update { it.copy(scratchExplained = true) } }
        c.emit(EditorEvent.ScratchedOut(c.history.latest))
    }

    private companion object {
        /** Shorter steps of the pen (px) do not change what lies within its line. */
        const val STEP_PX = 2f

        /** A scribble through ink of so many samples, a hundred letters, is decided between two frames, also on a slow tablet. */
        const val AT_ONCE = 4000

        val NOTHING = LongArray(0)
    }
}

/** Which ways of the pen lead around something. */
internal object PenLoop {
    /** A loop that is no clean shape is at least so large on the glass, corner to corner: smaller ones are letters. */
    private const val MIN_MM = 12f

    /** The end comes so close to the beginning, as a share of the size. */
    private const val GAP = 0.15f

    /** The end may lie beside this first part of the way: a hand goes on a little beyond where it began. */
    private const val BEGINNING = 0.25f

    /** A way this much longer than the four sides around it goes to and fro, or round more than once. */
    private const val MOST = 1.35f

    /**
     * The part of the way [way] (`x, y` for each of [n] points, pt) that goes around something, null when it does not.
     * [glassMmPerPt] says how large it is for the hand.
     */
    fun of(way: FloatArray, n: Int, glassMmPerPt: Float): FloatArray? {
        if (n < 4) return null
        var l = way[0]; var t = way[1]; var r = l; var b = t
        var length = 0f
        for (i in 1 until n) {
            l = min(l, way[2 * i]); r = max(r, way[2 * i])
            t = min(t, way[2 * i + 1]); b = max(b, way[2 * i + 1])
            length += step(way, i)
        }
        val size = hypot(r - l, b - t)
        if (size * glassMmPerPt < MIN_MM) return null
        val x = way[2 * n - 2]
        val y = way[2 * n - 1]
        var from = 0
        var gap = Float.MAX_VALUE
        var gone = 0f
        for (i in 0 until n) {
            if (i > 0) gone += step(way, i)
            if (gone > BEGINNING * length) break
            val d = hypot(x - way[2 * i], y - way[2 * i + 1])
            if (d < gap) {
                gap = d
                from = i
            }
        }
        if (gap > GAP * size) return null
        if (length > MOST * 2 * (r - l + b - t)) return null
        return way.copyOfRange(2 * from, 2 * n)
    }

    /** Whether the line of a shape ends where it begins, with room in it. */
    fun isClosed(line: FloatArray): Boolean = line.size >= 8 && line[0] == line[line.size - 2] && line[1] == line[line.size - 1]

    private fun step(way: FloatArray, i: Int) = hypot(way[2 * i] - way[2 * i - 2], way[2 * i + 1] - way[2 * i - 1])
}

package de.finnbusse.betternotes.feature.welcome.tour

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.inkInView
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
import de.finnbusse.betternotes.feature.handwriting.InkParser
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Something somebody has written or drawn, as it is seen: where it lies and its lines (px of the canvas, `x, y` for each point). */
internal class TourThing(val bounds: Rect, val lines: List<FloatArray>, val isFigure: Boolean)

/** The page one looks at, when it is open. */
internal val CanvasEditorController.tourPage: PageSlot?
    get() = slots.getOrNull(viewport.centerPage())?.takeIf { it.engine != null }

/** The part of the page in the middle that is seen and that no bar covers; nothing below [bottom] (px of the canvas) counts. */
internal fun CanvasEditorController.pageInSight(ps: PageSlot, bottom: Float = Float.MAX_VALUE): Rect {
    val free = FloatArray(4).also(viewport::freeArea)
    val area = Rect(free[0], free[1], free[2], min(free[3], bottom))
    if (ps.infinite) return area
    return area.intersect(Rect(toScreenX(ps, 0f), toScreenY(ps, 0f), toScreenX(ps, ps.clipW), toScreenY(ps, ps.clipH)))
}

/**
 * The words on the page [ps], the last one first. A word is what stands close together in a line. What is as small as a dot is none:
 * a scribble needs something to go through.
 */
internal fun CanvasEditorController.wordsOn(ps: PageSlot): List<TourThing> {
    val page = ps.engine ?: return emptyList()
    val ink = InkParser.parse(engineCall { NativeEngine.handwritingLines(page.handle, false) })
    class Word(val lines: ArrayList<FloatArray>, var bounds: Rect, var newest: Long)
    val words = ArrayList<Word>()
    for (line in ink) {
        val gap = line.bounds.height * WORD_GAP * viewport.scale
        val strokes = line.strokes.filter { it.points.isNotEmpty() }.map { s ->
            val at = FloatArray(s.points.size * 2) { i -> s.points[i / 2].let { if (i % 2 == 0) toScreenX(ps, it.x) else toScreenY(ps, it.y) } }
            Word(arrayListOf(at), boundsOf(at), s.id)
        }.sortedBy { it.bounds.left }
        var word: Word? = null
        for (s in strokes) {
            val w = word
            if (w == null || s.bounds.left - w.bounds.right > gap) {
                word = s.also { words += it }
            } else {
                w.lines += s.lines
                w.bounds = w.bounds.with(s.bounds)
                w.newest = max(w.newest, s.newest)
            }
        }
    }
    val least = LEAST_DP * density
    return words.filter { max(it.bounds.width, it.bounds.height) > least }.sortedByDescending { it.newest }.map { TourThing(it.bounds, it.lines, isFigure = false) }
}

/** The shapes on the page [ps], the last one first. */
internal fun CanvasEditorController.figuresOn(ps: PageSlot): List<TourThing> {
    val page = ps.engine ?: return emptyList()
    return (engineCall { NativeEngine.elementIds(page.handle) } ?: return emptyList()).reversed().take(MOST).mapNotNull { id ->
        val line = engineCall { NativeEngine.figureLine(page.handle, id) }?.takeIf { it.size >= 4 } ?: return@mapNotNull null
        val at = FloatArray(line.size) { if (it % 2 == 0) toScreenX(ps, line[it]) else toScreenY(ps, line[it]) }
        TourThing(boundsOf(at), listOf(at), isFigure = true)
    }
}

/** Where something of [width] x [height] px covers nothing on [ps] and is not far from where one begins to write; within [area]. */
internal suspend fun CanvasEditorController.freePlace(ps: PageSlot, width: Float, height: Float, area: Rect): Rect {
    val w = min(width, area.width)
    val h = min(height, area.height)
    val ink = inkInView(ps)
    val wishX = area.left + (area.width - w) * WISH_X
    val wishY = area.top + (area.height - h) * WISH_Y
    return withContext(Dispatchers.Default) {
        val map = ink.grown(ROOM_DP * density)
        val step = STEP_DP * density
        var best = Rect(Offset(wishX, wishY), Size(w, h))
        var least = Float.MAX_VALUE
        var y = area.top
        while (y <= area.bottom - h + 1f) {
            var x = area.left
            while (x <= area.right - w + 1f) {
                val away = hypot(x - wishX, 1.4f * (y - wishY)) / hypot(area.width, area.height)
                if (away < least) {
                    val at = Rect(x, y, x + w, y + h)
                    val cost = away + COVERS * map.under(at)
                    if (cost < least) {
                        least = cost
                        best = at
                    }
                }
                x += step
            }
            y += step
        }
        best
    }
}

/** The printed line nearest to the height [y] on [ps] (px of the canvas), and how far they are apart: hands write on them. Null without lines. */
internal fun CanvasEditorController.lineNear(ps: PageSlot, y: Float): Pair<Float, Float>? {
    val lines = ps.printedLines.forEngine() ?: return null
    val apart = lines[3]
    if (apart <= 0f) return null
    val at = toPageY(ps, y)
    val row = max(0f, round((at - lines[1]) / apart))
    return toScreenY(ps, lines[1] + row * apart) to apart * viewport.scale
}

private fun boundsOf(at: FloatArray): Rect {
    var l = Float.MAX_VALUE
    var t = Float.MAX_VALUE
    var r = -Float.MAX_VALUE
    var b = -Float.MAX_VALUE
    for (i in at.indices step 2) {
        l = min(l, at[i])
        r = max(r, at[i])
        t = min(t, at[i + 1])
        b = max(b, at[i + 1])
    }
    return Rect(l, t, r, b)
}

internal fun Rect.with(other: Rect) = Rect(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

/** Whether all of it can be seen in [area]. */
internal fun Rect.isIn(area: Rect): Boolean = abs(intersect(area).width - width) < 1f && abs(intersect(area).height - height) < 1f

/** Two strokes of one word are at most this share of the height of their line apart. */
private const val WORD_GAP = .45f

/** Smaller than this is a dot. */
private const val LEAST_DP = 14f

/** Only so many of the last things are looked at. */
private const val MOST = 24

/** Where one begins to write: a little left of the middle, in the upper half. */
private const val WISH_X = .38f
private const val WISH_Y = .32f
private const val STEP_DP = 16f

/** Free round something new. */
private const val ROOM_DP = 14f

/** How much worse it is to cover something than to be far away. */
private const val COVERS = 12f

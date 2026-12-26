package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Ink that is selected, changed, copied or let go changes over between the tiles and the picture
 * that floats above them. In every frame on the way each pixel is as it was before or as it will be:
 * nothing is missing for a moment, and nothing is there twice.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SelectionFramesE2ETest : BackdropCanvas() {
    private lateinit var frames: WindowFrames
    private val c get() = h.controller
    private val wrong = ArrayList<String>()

    private enum class Ink { FELT, PENCIL, TRANSLUCENT, HIGHLIGHTER, BLACK }

    private fun take(ink: Ink) = tools {
        val pen = it.copy(active = Tool.PEN, holdToShape = false, highlighterStraighten = false)
        when (ink) {
            Ink.FELT -> pen.copy(penStyle = PenStyle.FELT).withPen(PenConfig(0xFFB3261E.toInt(), 6f))
            Ink.BLACK -> pen.copy(penStyle = PenStyle.FELT).withPen(PenConfig(black, 5f))
            Ink.TRANSLUCENT -> pen.copy(penStyle = PenStyle.FELT).withPen(PenConfig(0x80B3261E.toInt(), 6f))
            Ink.PENCIL -> pen.copy(penStyle = PenStyle.PENCIL).withPen(PenConfig(black, 3f))
            Ink.HIGHLIGHTER -> pen.copy(active = Tool.HIGHLIGHTER)
        }
    }

    private fun wave(y: Float) = (0..120).map { i -> Pt(40f + 4f * i, y + 8f * sin(i * 0.5f), 0.5f, tilt = 0.4f) }

    /**
     * A page with a line of every kind of ink, at rest, and the lasso in the hand. The lines are so
     * far apart that they do not meet when they are moved by [MOVED]: highlighters and ink change
     * over apart from each other, and where they cross that is neither before nor after.
     */
    private fun open(vararg inks: Ink = Ink.entries.toTypedArray()) {
        openNotebook(PaperColors.WHITE)
        frames = WindowFrames(h.activity)
        h.view.ink.covers = CanvasCovers()
        // the lines and handles around the selection are there at once and would cross ink that is not
        c.colors = c.colors.copy(inkOnLight = 0, handleOnLight = 0)
        for ((i, ink) in inks.withIndex()) {
            take(ink)
            h.stroke(wave(100f + 2 * MOVED * i))
        }
        tools { it.copy(active = Tool.LASSO) }
        h.advance(1_000)
        frames.rest(h)
    }

    /** Number of pixels of [shown] that are neither as in [a] nor as in [b] nor between the two. */
    private fun neither(shown: Bitmap, a: Bitmap, b: Bitmap): Int {
        val (ps, pa, pb) = List(3) { IntArray(shown.width) }
        var n = 0
        for (y in 0 until shown.height) {
            shown.getPixels(ps, 0, shown.width, 0, y, shown.width, 1)
            a.getPixels(pa, 0, shown.width, 0, y, shown.width, 1)
            b.getPixels(pb, 0, shown.width, 0, y, shown.width, 1)
            for (x in ps.indices) {
                if (ps[x] == pa[x] || ps[x] == pb[x]) continue
                val out = (0..16 step 8).any { s ->
                    val p = pa[x] ushr s and 0xFF
                    val q = pb[x] ushr s and 0xFF
                    (ps[x] ushr s and 0xFF) !in min(p, q) - EDGE..max(p, q) + EDGE
                }
                if (out) n++
            }
        }
        return n
    }

    /** Does [action]; every frame until all is at rest again lies between the picture before it and the one after it. */
    private fun during(what: String, action: () -> Unit) {
        h.advance(1_000)
        frames.rest(h)
        val before = frames.next()
        action()
        val between = ArrayList<Bitmap>()
        frames.rest(h) { if (between.size < MOST) between += it.copy(Bitmap.Config.ARGB_8888, false) }
        val after = frames.next()
        assertTrue("$what: a frame at least", between.isNotEmpty())
        val worst = between.withIndex().map { (i, shown) -> i to neither(shown, before, after) }.maxBy { it.second }
        if (worst.second > 0) {
            wrong += "$what: ${worst.second} px in frame ${worst.first + 1} of ${between.size}"
            saveForInspection(between[worst.first], "selection_$what")
        }
        (between + before + after).forEach(Bitmap::recycle)
    }

    private fun assertNothingWrong() = assertEquals(emptyList<String>(), wrong)

    private fun drag(from: Pt, dx: Float, dy: Float) = h.stroke((0..10).map { i -> Pt(from.x + dx * i / 10, from.y + dy * i / 10) })

    @Test
    fun selectedAndLetGo() {
        open()
        during("selected") { c.selectAllOnCurrentPage() }
        during("let_go") { c.clearSelection() }
        during("selected_again") { c.selectAllOnCurrentPage() }
        during("let_go_at_once") { c.clearSelection(); c.selectAllOnCurrentPage(); c.clearSelection() }
        assertNothingWrong()
    }

    @Test
    fun changedWhileItIsSelected() {
        open()
        c.selectAllOnCurrentPage()
        during("recoloured") { c.recolorSelection(0xFF1E8E5A.toInt()) }
        during("wider") { c.scaleSelectionStrokeWidth(1.5f) }
        drag(Pt(250f, 180f), 60f, MOVED)
        during("let_go_after_the_drag") { c.clearSelection() }
        during("drag_undone") { c.undo() }
        during("width_undone") { c.undo() }
        c.selectAllOnCurrentPage()
        frames.rest(h)
        drag(Pt(250f, 180f), 40f, MOVED)
        during("undone_while_selected") { c.undo() }
        assertNothingWrong()
    }

    @Test
    fun copiedAndDeleted() {
        open()
        c.selectAllOnCurrentPage()
        during("duplicated") { c.duplicateSelection() }
        during("deleted") { c.deleteSelection() }
        during("back") { c.undo() }
        c.selectAllOnCurrentPage()
        c.copySelection()
        c.clearSelection()
        during("pasted") { c.paste(null) }
        assertNothingWrong()
    }

    /** Tiles out of view were drawn without the selected ink as well: it is not forgotten before they have it. */
    @Test
    fun letGoCloseUpItIsThereFromAfar() {
        open()
        c.selectAllOnCurrentPage()
        frames.rest(h)
        c.setZoom(6f, animate = false)
        frames.rest(h)
        c.clearSelection()
        assertTrue("above the page until the tiles have it", c.selectionState.isSeen)
        frames.rest(h)
        assertFalse("and then let go", c.selectionState.isSeen)
        val between = ArrayList<Bitmap>()
        c.setZoom(1f, animate = false)
        frames.rest(h) { between += it.copy(Bitmap.Config.ARGB_8888, false) }
        val after = frames.next()
        val missing = between.map { it.missing(after) }
        assertTrue("$missing px of ink were missing", missing.all { it < 200 })
        (between + after).forEach(Bitmap::recycle)
    }

    /** Pixels that show paper where [after] has ink. */
    private fun Bitmap.missing(after: Bitmap): Int {
        val mine = IntArray(width)
        val its = IntArray(width)
        var n = 0
        for (y in 0 until height) {
            getPixels(mine, 0, width, 0, y, width, 1)
            after.getPixels(its, 0, width, 0, y, width, 1)
            for (x in mine.indices) if (mine[x] == Color.WHITE && Color.blue(its[x]) < 150) n++
        }
        return n
    }

    private companion object {
        /** The edges of ink are not quite the same in a tile and in the picture above the page: one has the pixels of a zoom level. */
        const val EDGE = 48
        const val MOVED = 30f
        const val MOST = 60
    }
}

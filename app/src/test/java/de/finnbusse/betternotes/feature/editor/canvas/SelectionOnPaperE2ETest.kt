package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.testing.Devices
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Neutral ink is shown for the paper it lies on. So it is while it is pulled over paper of another tone. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SelectionOnPaperE2ETest : SelectionPages() {
    private val board = 0xFF1B1B1B.toInt()

    /** A letter N, 60 x 50 pt, stands on the first of the pages with these [papers], is selected, and the app is in its dark theme. */
    private fun openWithInk(vararg papers: Int, mode: ScrollMode = ScrollMode.VERTICAL, argb: Int = black, left: Float = 200f) {
        open(papers.size, mode, papers = papers.toList())
        c.colors = c.colors.copy(backdrop = 0xFF12110F.toInt(), ink = 0xFFF4F1EA.toInt(), inkOnLight = 0xFF1C1B19.toInt(), inkOnDark = 0xFFF4F1EA.toInt(), pageShadow = 0)
        tools { it.withPen(PenConfig(argb, 5f)) }
        lookBetween()
        val top = if (mode == ScrollMode.HORIZONTAL) 300f else 700f
        h.stroke(trace(left, top + 50f, left, top, left + 60f, top + 50f, left + 60f, top))
        lasso()
        h.advance(20_000)
        select()
    }

    /** The colour of the left stem of the letter whose middle is at ([mx], [my]) px, and that of what is beside it. */
    private fun look(mx: Float, my: Float, bmp: Bitmap = shot()): Pair<Int, Int> =
        bmp.getPixel((mx - 30f).toInt(), (my + 8f).toInt()) to bmp.getPixel((mx - 18f).toInt(), (my + 16f).toInt())

    private fun inHand(bmp: Bitmap = shot()) = look(x, y - grip, bmp)

    /** The other look has been made, off the main thread, and has taken the place of the one before. */
    private fun settle() {
        waitUntil(message = "the other look") { h.advance(8); sel.isIdle }
        repeat(50) { h.advance(8) }
    }

    private fun apart(look: Pair<Int, Int>) = abs(InkContrast.luminance(look.first) - InkContrast.luminance(look.second))

    /** While it is pulled about ([each] is given to that) the ink stands out from what is below it, but for the moment in which its colour changes. */
    private fun seenAllTheWay(message: String, pulled: (each: () -> Unit) -> Unit) {
        var faint = 0
        var frames = 0
        pulled {
            frames++
            val look = inHand()
            faint = if (apart(look) < 0.4f) faint + 1 else 0
            if (faint > 6) saveForInspection(shot(), "selection_on_paper")
            assertTrue("$message, frame $frames: ${hex(look.first)} on ${hex(look.second)}", faint <= 6)
        }
    }

    private fun assertAlike(message: String, wanted: Pair<Int, Int>, now: Pair<Int, Int>) {
        assertEquals("$message: the ink, ${hex(now.first)} for ${hex(wanted.first)}", InkContrast.luminance(wanted.first), InkContrast.luminance(now.first), 0.06f)
        assertEquals("$message: the paper, ${hex(now.second)} for ${hex(wanted.second)}", InkContrast.luminance(wanted.second), InkContrast.luminance(now.second), 0.03f)
    }

    /** There and back: what one sees in the hand is what lies there afterwards. */
    private fun toAndFro(vararg papers: Int) {
        openWithInk(*papers)
        val home = look(h.sx(230f), h.sy(725f))
        take()
        seenAllTheWay("there") { pullTo(1, 330f, 140f, steps = 40, each = it) }
        settle()
        val there = inHand()
        assertEquals("the paper of that page", hex(papers[1]), hex(there.second))
        seenAllTheWay("back") { pullTo(0, 330f, 700f, steps = 40, each = it) }
        settle()
        assertAlike("over its own page", home, inHand())
        seenAllTheWay("there again") { pullTo(1, 330f, 140f, steps = 40, each = it) }
        settle()
        assertAlike("there again", there, inHand())
        h.lift()
        seenAllTheWay("let go") { each -> repeat(60) { each(); h.advance(8); Thread.sleep(2) } }
        rest()
        assertSame(h.slot(1), sel.slot)
        assertAlike("as in the hand", there, inHand())
        sel.clear()
        rest()
        assertAlike("and in the page", there, inHand())
        undo()
        assertAlike("back at home", home, look(h.sx(230f), h.sy(725f)))
    }

    @Test
    fun blackInkIsSeenOverADarkPage() = toAndFro(PaperColors.WHITE, board)

    @Test
    fun lightInkIsSeenOverAWhitePage() = toAndFro(board, PaperColors.WHITE)

    /** Let go in the moment it comes there, before anybody could make a picture of it. */
    @Test
    fun letGoAtOnceItIsSeenAsWell() {
        openWithInk(PaperColors.WHITE, board)
        take()
        pullTo(1, 330f, 140f, steps = 1)
        h.lift()
        seenAllTheWay("let go") { each -> repeat(60) { each(); h.advance(8); Thread.sleep(2) } }
        rest()
        assertEquals(listOf(0, 1), counts())
        assertTrue(apart(inHand()) > 0.6f)
    }

    /** What reaches over a page of the other tone has the paper with it that its ink is made for, and so has what lies beside the pages. */
    @Test
    fun whereAPageHasAnotherToneItHasItsPaperWithIt() {
        openWithInk(PaperColors.WHITE, board, PaperColors.WHITE, mode = ScrollMode.HORIZONTAL, left = 480f)
        fun paper(px: Float, index: Int) = hex(shot().getPixel(h.sx(px, index).toInt(), h.sy(310f, index).toInt()))
        take()
        // its middle is over its own page still, and a part of it over the dark one
        pullTo(0, 588f, 325f)
        assertSame(h.slot(0), travel.target)
        settle()
        saveForInspection(shot(), "selection_paper_white")
        assertEquals("white below it on the dark page", hex(PaperColors.WHITE), paper(9f, 1))
        assertEquals("and in the gap", hex(PaperColors.WHITE), paper(-5f, 1))
        assertEquals("the page itself is as it was", hex(board), paper(80f, 1))
        pullTo(1, 4f, 325f)
        assertSame(h.slot(1), travel.target)
        settle()
        saveForInspection(shot(), "selection_paper_dark")
        assertEquals("dark in the gap", hex(board), paper(-5f, 1))
        assertEquals("and on the white page", hex(board), paper(592f, 0))
        h.cancel()
        rest()
        assertEquals(hex(PaperColors.WHITE), paper(592f, 0))
        assertEquals(hex(board), paper(9f, 1))
    }

    /** Nobody takes it: on its way home it takes its own look again. */
    @Test
    fun onItsWayHomeItLooksAsAtHome() {
        openWithInk(PaperColors.WHITE, board)
        val home = look(h.sx(230f), h.sy(725f))
        take()
        pullTo(1, 330f, 140f)
        settle()
        h.cancel()
        rest()
        assertEquals(listOf(1, 0), counts())
        assertAlike("selected", home, look(h.sx(230f), h.sy(725f)))
        sel.clear()
        rest()
        assertAlike("in the page", home, look(h.sx(230f), h.sy(725f)))
    }

    /** Text follows the same rule, and is no picture. */
    @Test
    fun textIsSeenOverADarkPage() {
        open(2, papers = listOf(PaperColors.WHITE, board))
        lookBetween()
        text("HHHHHHHH", 200f, 640f, 120f, 24f)
        lasso()
        h.advance(20_000)
        select()
        // its frame is light on this ground too
        fun letters(bmp: Bitmap) = h.countPixels(bmp, 250f, 190f, 350f, 210f, 1) { InkContrast.luminance(it) > 0.6f }
        take()
        pullTo(1, 300f, 200f)
        settle()
        val hand = letters(shot())
        assertTrue("$hand px", hand > 200)
        drop()
        assertEquals("as in the hand", hand.toFloat(), letters(shot()).toFloat(), hand * 0.1f)
    }

    /** Who wants exact black gets it, and a colour stays that colour: it looks in the hand as it will on the page. */
    @Test
    fun exactInkAndColoursKeepTheirColour() {
        openWithInk(PaperColors.WHITE, board, argb = 0xFF2040C0.toInt())
        fun pulled(message: String, argb: Int) {
            take()
            pullTo(1, 330f, 140f)
            settle()
            assertEquals("$message in the hand", hex(argb) to hex(board), inHand().let { hex(it.first) to hex(it.second) })
            drop()
            assertEquals("$message on the page", hex(argb) to hex(board), inHand().let { hex(it.first) to hex(it.second) })
            undo()
            select()
        }
        pulled("blue", 0xFF2040C0.toInt())
        c.recolorSelection(black)
        c.setSelectionAdapts(false)
        rest()
        pulled("exact black", black)
    }
}

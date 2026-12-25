package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.editor.canvas.differentPixels
import de.finnbusse.betternotes.feature.editor.canvas.saveForInspection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A pull frame by frame, as it is on the screen while tiles and pictures are still being made. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class KnobFilmTest : KnobPage() {
    /** What is on the screen now, whatever is still on its way. */
    private fun now(): Bitmap {
        val b = Bitmap.createBitmap(h.view.width, h.view.height, Bitmap.Config.ARGB_8888)
        h.controller.renderer.drawPages(Canvas(b))
        h.controller.renderer.drawOverlay(Canvas(b))
        return b
    }

    private fun isBlue(c: Int) = Color.blue(c) > 170 && Color.red(c) < 90
    private fun isRed(c: Int) = Color.red(c) > 150 && Color.blue(c) < 90

    /** Curve and name of f, and the straight line that has nothing to do with the letter, in px of a page as it is now. */
    private fun count(b: Bitmap) = h.countPixels(b, 105f, 195f, 310f, 395f, predicate = ::isBlue) to h.countPixels(b, 105f, 195f, 310f, 395f, predicate = ::isRed)

    @Test
    fun theCurveIsNeverMissingAndNeverThereTwice() {
        open()
        val (blue, red) = count(now())
        assertTrue("$blue $red", blue > 3_000 && red > 3_000)
        touchKnob()
        val seen = ArrayList<Pair<Int, Int>>()
        fun step(dx: Float) {
            x += dx
            h.slide(x, y)
            // no waiting: the canvas shows what is ready
            h.advance(16)
            seen += count(now())
        }
        repeat(3) { step(3 * dp) }
        repeat(8) { step(-tick / 16) }
        repeat(8) { h.advance(16); Thread.sleep(3); seen += count(now()) }
        h.lift()
        repeat(12) { h.advance(16); Thread.sleep(3); seen += count(now()) }
        for ((i, s) in seen.withIndex()) {
            // from a = 1,5 to a = 1 the curve gets a little shorter
            assertTrue("frame $i: curve ${s.first} of $blue", s.first in (blue * 0.75f).toInt()..(blue * 1.15f).toInt())
            assertTrue("frame $i: line ${s.second} of $red", s.second in (red * 0.95f).toInt()..(red * 1.06f).toInt())
        }
    }

    @Test
    fun whatIsShownWhenTheFingerLiftsIsTheInkThatStays() {
        open()
        take(ticks = -1.4f)
        val pulled = h.renderScreen()
        h.lift()
        rest()
        frame(1500)
        val ink = h.renderScreen()
        // around the axes: the sliders are larger while they are held
        fun Bitmap.axes(): Bitmap {
            val l = h.sx(100f).toInt()
            val t = h.sy(180f).toInt()
            return Bitmap.createBitmap(this, l, t, h.sx(315f).toInt() - l, h.sy(400f).toInt().coerceAtMost(height) - t)
        }
        // tiles are a part of a px beside what is drawn here; a whole px would be seen
        val n = differentPixels(pulled.axes(), ink.axes(), 180)
        if (n > 0) saveForInspection(pulled, "film-pulled").also { saveForInspection(ink, "film-ink") }
        assertEquals("pixels that change", 0, n)
        // and it is all in the tiles again
        assertEquals(false, knobs.showsInk)
        assertEquals("nothing is above the page", 0, h.countPixels(h.renderOverlay(), 0f, 0f, 595f, 380f) { it ushr 24 > 0 })
    }
}

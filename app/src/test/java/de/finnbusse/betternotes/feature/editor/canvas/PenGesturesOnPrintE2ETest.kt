package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.HandLettering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Shading a field that is printed leaves what is written in it, and on the same sheet a word can still be scribbled out. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class PenGesturesOnPrintE2ETest : PenGesturesBase() {
    /** Fields with a word that belongs in each. */
    private val fields = listOf(
        RectF(80f, 100f, 180f, 150f) to "nase",
        RectF(80f, 250f, 200f, 330f) to "rhein",
        RectF(300f, 100f, 420f, 220f) to "atlas",
        RectF(300f, 300f, 360f, 340f) to "ruhr",
    )
    private val print = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 1f }

    /** The fields, and below them lines to write on. */
    private fun sheet(canvas: Canvas) {
        for ((f, _) in fields) canvas.drawRect(f, print)
        for (k in 0..3) canvas.drawLine(60f, 423f + 24f * k, 535f, 423f + 24f * k, print)
    }

    private fun put(text: String, x: Float, y: Float): Int {
        val n = PenHand.write(h.handle, text, x, y, SIZE).size
        h.controller.applied(h.slot(), floatArrayOf(x - 5f, y - 40f, x + 90f, y + 20f), n)
        h.renderPages()
        h.advance(1000)
        return n
    }

    private fun decided() = waitUntil(message = "it is decided") { h.idle(); h.controller.gestures.isIdle }

    /** To and fro in [f] from side to side, as one fills a field: a run every 3 mm of the page. */
    private fun shading(f: RectF): List<Pt> {
        val runs = ((f.height() - 6f) / 7f).toInt()
        val corners = FloatArray(2 * (runs + 1)) { i -> if (i % 2 == 0) (if (i % 4 == 0) f.left + 2f else f.right - 2f) else f.top + 3f + (i / 2) * 7f }
        return trace(*corners, step = 2.2f / glass)
    }

    private fun shadeTheFields() {
        for ((f, text) in fields) {
            val before = h.count()
            val written = put(text, f.centerX() - HandLettering.width(text, SIZE) / 2, f.centerY() + 6f)
            val way = shading(f)
            go(way)
            lift(way.last())
            decided()
            assertEquals("what is written in $f stays under what is shaded", before + written + 1, h.count())
            h.advance(1000)
        }
    }

    /** A word on the first of the lines at the bottom goes with the scribble over it, and comes back. */
    private fun scratchOnALine() {
        val before = h.count()
        val written = put(word, 100f, 420f)
        val way = scratch.map { it.copy(y = it.y + 200f) }
        go(way)
        lift(way.last())
        decided()
        assertEquals("the word is gone", before, h.count())
        h.controller.undo()
        assertEquals("as everywhere", before + written + 1, h.count())
        h.controller.undo()
        assertEquals(before + written, h.count())
        h.controller.undo()
        assertEquals(before, h.count())
        h.advance(1000)
    }

    @Test
    fun aFieldOfAWorksheetIsShaded() {
        open { openPdf(::sheet) }
        screen()
        assertNotNull(h.slot().pdfPreview)
        shadeTheFields()
        scratchOnALine()
        assertEquals("decided in the moment the pen was lifted", 1, events.count { it is EditorEvent.ScratchedOut })
    }

    @Test
    fun closeUpWhereThePageHasToBeDrawnForIt() {
        open { openPdf(::sheet) }
        h.pinch(h.sx(130f), h.sy(125f), 200f, 900f)
        h.advance(1000)
        screen()
        val (f, text) = fields[0]
        val written = put(text, f.centerX() - HandLettering.width(text, SIZE) / 2, f.centerY() + 6f)
        val way = shading(f)
        val area = RectF(f).apply { inset(-5f, -5f) }
        assertNull("what is shown first is too coarse", PrintBelow(h.controller).atHand(h.slot(), area, glass))
        go(way)
        lift(way.last())
        decided()
        assertEquals(written + 1, h.count())
    }

    @Test
    fun onAnImageItIsTheSame() {
        open()
        val picture = Bitmap.createBitmap(1190, 1000, Bitmap.Config.ARGB_8888)
        Canvas(picture).apply {
            drawColor(Color.WHITE)
            scale(2f, 2f)
            sheet(this)
        }
        image("sheet.png", picture, 0f, 0f, 595f, 500f)
        screen()
        shadeTheFields()
        scratchOnALine()
    }

    /** A photo of a sheet has shadows and noise, and its words do not help it. */
    @Test
    fun onAPictureFullOfThingsAWordIsScribbledOut() {
        open()
        image("sheet.png", Backdrops.worksheet(1190, 1000), 0f, 0f, 595f, 500f)
        screen()
        scratchOnALine()
    }

    /** What the hand scribbles on while the page has not been drawn yet is decided when it is. */
    @Test
    fun beforeTheSheetIsShown() {
        open { openPdf(::sheet) }
        screen()
        val (f, text) = fields[1]
        val written = put(text, f.centerX() - HandLettering.width(text, SIZE) / 2, f.centerY() + 6f)
        h.slot().pdfPreview = null
        val way = shading(f)
        go(way)
        lift(way.last())
        decided()
        assertEquals(written + 1, h.count())
    }

    /** Nobody knows what is printed there: ink stays. */
    @Test
    fun onASheetThatCannotBeReadNothingGoes() {
        open { openPdf(::sheet) }
        screen()
        (app.pdfSource as Backdrops.FakePdf).isReadable = false
        h.slot().pdfPreview = null
        val written = put(word, 100f, 420f)
        val way = scratch.map { it.copy(y = it.y + 200f) }
        go(way)
        lift(way.last())
        decided()
        assertEquals(written + 1, h.count())
    }
}

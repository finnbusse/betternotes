package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Ink is readable on what lies under it at each place, not on the paper of the page: a white
 * image on dark paper, a dark photo on white paper, sticky notes, printed and dark PDF pages.
 * Driven through the real canvas and engine; wet ink, tiles, thumbnails and exports agree.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class InkOnBackdropE2ETest : BackdropCanvas() {
    @Test
    fun blackInkIsReadableOnAWhiteImageOnDarkPaper() {
        openNotebook(PaperColors.INK)
        pen(black)
        // written before the image arrives: across the place where it will lie
        line(60f, 200f, 540f, 200f)
        assertInk("dark paper", InkContrast.ON_DARK, 100f to 200f, 300f to 200f)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        assertInk("on the image, written before", black, 300f to 200f, 450f to 200f)
        assertInk("beside the image", InkContrast.ON_DARK, 100f to 200f, 180f to 200f)
        // and written after
        val wet = line(60f, 320f, 540f, 320f, 100f to 320f, 300f to 320f)
        assertEquals(listOf(InkContrast.ON_DARK, black).map(::hex), wet.map(::hex))
        assertInk("on the image, written after", black, 300f to 320f, 450f to 320f)
        assertInk("beside the image", InkContrast.ON_DARK, 100f to 320f, 180f to 320f)
    }

    @Test
    fun whiteInkStaysWhiteOnADarkPhotoOnWhitePaper() {
        openNotebook(PaperColors.WHITE)
        pen(black)
        line(60f, 200f, 540f, 200f)
        image("night.png", Backdrops.nightPhoto(), 200f, 120f, 330f, 230f)
        assertInk("black ink on the photo", InkContrast.ON_DARK, 300f to 200f, 380f to 200f)
        assertInk("black ink on the paper", black, 100f to 200f)
        // white is what one takes for a photo: it stays white there
        pen(white)
        val wet = line(230f, 320f, 500f, 320f, 300f to 320f)
        assertEquals(hex(white), hex(wet[0]))
        assertInk("white ink on the photo", white, 300f to 320f, 450f to 320f)
    }

    @Test
    fun inkOnAStickyNoteFollowsTheNote() {
        openNotebook(PaperColors.SLATE)
        val note = TextPayload(text = "", background = 0xFFFFF3B0.toInt(), cornerRadius = 6f)
        box(NativeEngine.KIND_TEXT, ElementJson.encodeToString(TextPayload.serializer(), note), 200f, 120f, 200f, 200f)
        pen(black)
        val wet = line(230f, 200f, 370f, 200f, 300f to 200f)
        assertEquals(hex(black), hex(wet[0]))
        assertInk("on the note", black, 300f to 200f)
        line(60f, 200f, 180f, 200f)
        assertInk("beside the note", InkContrast.ON_DARK, 120f to 200f)
    }

    @Test
    fun aPrintedPdfPageIsLight() {
        openPdf { Backdrops.printedPage(it) }
        pen(black)
        val wet = line(100f, 300f, 400f, 300f, 250f to 300f)
        assertEquals(hex(black), hex(wet[0]))
        assertInk("printed page", black, 150f to 300f, 250f to 300f, 350f to 300f)
        // white ink on white print is shown dark, wherever a letter lies under it
        pen(white)
        line(100f, 350f, 400f, 350f)
        assertInk("printed page", InkContrast.ON_LIGHT, 150f to 350f, 250f to 350f, 350f to 350f)
    }

    @Test
    fun aDarkPdfPageIsDark() {
        openPdf { Backdrops.printedPage(it, background = 0xFF161B2E.toInt(), ink = 0xFFE8E8F0.toInt()) }
        pen(black)
        line(100f, 300f, 400f, 300f)
        assertInk("black ink on a dark slide", InkContrast.ON_DARK, 150f to 300f, 250f to 300f, 350f to 300f)
        pen(white)
        val wet = line(100f, 350f, 400f, 350f, 250f to 350f)
        assertEquals(hex(white), hex(wet[0]))
        assertInk("white ink on a dark slide", white, 150f to 350f, 250f to 350f, 350f to 350f)
    }
}

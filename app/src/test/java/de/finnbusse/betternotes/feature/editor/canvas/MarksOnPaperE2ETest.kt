package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.widget.EditText
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.TextFormat
import de.finnbusse.betternotes.testing.Devices
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What lies on the paper for a moment is drawn in ink that is seen on it, whatever the theme. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class MarksOnPaperE2ETest : BackdropCanvas() {
    @get:Rule
    val compose = createComposeRule()

    private val dark = 0xFF0000AA.toInt()
    private val light = 0xFFFFFF77.toInt()

    private fun contrast(a: Color, b: Color): Float = listOf(a.luminance(), b.luminance()).sorted().let { (low, high) -> (high + 0.05f) / (low + 0.05f) }

    @Test
    fun theInkOfAMarkIsSeenOnEveryPaperInEveryTheme() {
        val inks = mutableListOf<Triple<String, Int, Color>>()
        compose.setContent {
            for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) for (accent in AccentColor.entries) for (dynamic in listOf(false, true)) {
                BetterNotesTheme(mode, dynamic, accent) {
                    for (paper in PaperColors.all) inks += Triple("$mode $accent $dynamic ${paper.toHexString()}", paper, BnTheme.paperInk(paper))
                }
            }
        }
        compose.waitForIdle()
        assertTrue(inks.size >= 2 * PaperColors.all.size)
        for ((where, paper, ink) in inks) contrast(ink, Color(paper)).let { assertTrue("$where: $it", it >= 4.5f) }
    }

    private fun open(paper: Int) {
        openNotebook(paper)
        h.controller.colors = h.controller.colors.copy(ink = 0xFFFF00FF.toInt(), handleOnDark = 0xFF224422.toInt(), inkOnLight = dark, inkOnDark = light)
    }

    /** The pixels in [argb], those too that a line covers in part: a frame seldom lies on whole ones. */
    private fun Bitmap.count(argb: Int) = h.countPixels(this, 0f, 0f, 595f, 842f) { seen ->
        seen ushr 24 > 0x40 && listOf(16, 8, 0).all { abs((seen shr it and 0xFF) - (argb shr it and 0xFF)) <= 6 }
    }

    @Test
    fun frameHandlesAndLassoFollowThePaper() {
        for ((paper, ink, fill) in listOf(Triple(PaperColors.WHITE, dark, PaperColors.WHITE), Triple(PaperColors.INK, light, 0xFF224422.toInt()))) {
            open(paper)
            tools { it.copy(active = Tool.PEN) }
            h.stroke(trace(150f, 150f, 400f, 300f))
            tools { it.copy(active = Tool.LASSO) }
            var line = 0
            h.stroke(trace(100f, 100f, 450f, 100f, 450f, 350f, 100f, 350f, step = 12f), during = { line = h.renderOverlay().count(ink) })
            assertTrue("the line of the lasso", line > 100)
            h.controller.selectAllOnCurrentPage()
            h.advance(200)
            val seen = h.renderOverlay()
            assertTrue("the frame", seen.count(ink) > 200)
            assertTrue("the handles", seen.count(fill) > 8 * 40)
            assertEquals("nothing in the ink of the bars", 0, seen.count(0xFFFF00FF.toInt()))
            harness!!.close()
            harness = null
        }
    }

    @Test
    fun theCursorIsInkAndAsWideAsEverywhere() {
        open(PaperColors.WHITE)
        val c = h.controller
        c.insertText(TextPayload(text = "Photosynthese"), Offset(400f, 400f))
        h.idle()
        val field = (0 until h.view.childCount).map { h.view.getChildAt(it) }.filterIsInstance<EditText>().single()
        fun cursor() = field.textCursorDrawable as GradientDrawable
        fun assertCursor(message: String) {
            assertEquals(message, dark, cursor().color!!.defaultColor)
            val seen = cursor().intrinsicWidth * field.scaleX / c.density
            assertTrue("$message: $seen dp", seen in 1.2f..3f)
        }
        assertCursor("at first")
        assertEquals("what is marked", (dark and 0x00FFFFFF) or 0x4D000000, field.highlightColor)
        // on a dark note the cursor is light
        c.applyTextFormat(TextFormat.Background(PaperColors.SLATE))
        h.idle()
        assertEquals(light, cursor().color!!.defaultColor)
    }
}

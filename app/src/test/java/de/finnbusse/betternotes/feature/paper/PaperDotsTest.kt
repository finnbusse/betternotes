package de.finnbusse.betternotes.feature.paper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

/** Every dot of a small picture has the same pixels, at any density and wherever it stands. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaperDotsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun oneDotIsLikeTheOther() {
        for (density in listOf(1.5f, 2.625f, 3f)) for (step in listOf(4f, 4.3f, 6.77f, 11f)) for (dark in listOf(false, true)) {
            val picture = Bitmap.createBitmap((49.3f * density).roundToInt(), (69 * density).roundToInt(), Bitmap.Config.ARGB_8888)
            picture.eraseColor(if (dark) Color.BLACK else Color.WHITE)
            PaperDots().draw(Canvas(picture), picture.width.toFloat(), picture.height.toFloat(), step * density, 0f, dark, density)
            picture.hasEqualDots("density $density, $step dp apart", (step * density).roundToInt())
        }
    }

    @Test
    fun soItIsInATile() {
        val dotted = PaperStandards(pattern = PaperPattern.DOTTED).chosen()
        val app = testContainer()
        var density by mutableFloatStateOf(1.5f)
        compose.setContent {
            TestApp(app) {
                CompositionLocalProvider(LocalDensity provides Density(density)) {
                    PaperPicture(dotted, Modifier.testTag("tile").size(49.dp, 69.dp), commonScale(listOf(dotted), 49.dp, density), corner = 0.dp)
                }
            }
        }
        for (one in listOf(1.5f, 2.625f, 3f)) {
            density = one
            compose.waitForIdle()
            val picture = compose.onNodeWithTag("tile").captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
            picture.hasEqualDots("a tile at $one", (dotted.spacing * commonScale(listOf(dotted), 49.dp, one) * one).roundToInt())
        }
    }

    /** All squares of [step] px around a dot are the same, round, grey, and as many as there is room for. */
    private fun Bitmap.hasEqualDots(what: String, step: Int) {
        val across = width / step
        val down = height / step
        val left = (width - across * step) / 2
        val top = (height - down * step) / 2
        assertTrue("$what: $across x $down", across >= 4 && down >= 4)
        // The line around a picture of white paper lies on the outermost ones.
        val dots = buildSet {
            for (row in 1 until down - 1) for (column in 1 until across - 1) add(IntArray(step * step).also { getPixels(it, 0, step, left + column * step, top + row * step, step, step) }.toList())
        }
        assertEquals("$what: kinds of dots", 1, dots.size)
        val dot = dots.single()
        val ground = dot.first()
        assertEquals("$what: nothing between them", ground, dot[step - 1])
        val strongest = dot.maxOf { abs(Color.red(it) - Color.red(ground)) }
        assertTrue("$what: grey and not lost, $strongest", strongest in 40..130)
        // As far as edges are smoothed: across a line that is a little finer than down.
        for (y in 0 until step) for (x in 0 until step) assertEquals("$what: round", Color.red(dot[y * step + x]).toFloat(), Color.red(dot[x * step + y]).toFloat(), 10f)
        assertTrue("$what: more than a point", dot.count { it != ground } >= 4)
    }
}

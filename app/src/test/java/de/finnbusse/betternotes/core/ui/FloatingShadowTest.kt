package de.finnbusse.betternotes.core.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.floatingShadowParts
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The shadow of the floating bars on white paper: what [floatingShadowParts] says, on every side,
 * whatever size the bar has and wherever in the window it lies.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
class FloatingShadowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val density = 1.5f

    /** Bars, cards and round buttons, in the corners and in the middle of his window. */
    private val places = listOf(
        DpRect(60.dp, 48.dp, 360.dp, 104.dp) to 28f,
        DpRect(1560.dp, 48.dp, 1616.dp, 104.dp) to 28f,
        DpRect(700.dp, 300.dp, 1040.dp, 600.dp) to 28f,
        DpRect(60.dp, 860.dp, 260.dp, 900.dp) to 20f,
        DpRect(1200.dp, 840.dp, 1540.dp, 904.dp) to 20f,
        DpRect(400.dp, 700.dp, 444.dp, 744.dp) to 22f,
    )

    private fun seen(): Bitmap {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    /** How dark (of 255) the shadow of a surface is meant to be around it, by the formula; [reach] px more on every side. */
    private fun meant(width: Int, height: Int, radius: Float, dark: Boolean, reach: Int): Array<FloatArray> {
        val w = width + 2 * reach
        val h = height + 2 * reach
        val left = Array(h) { FloatArray(w) { 1f } }
        for (part in floatingShadowParts(dark)) {
            val drop = part.drop * density
            val mask = Array(h) { y -> FloatArray(w) { x -> (0.5f - outside(x + 0.5f - reach, y + 0.5f - reach - drop, width, height, radius)).coerceIn(0f, 1f) } }
            val deviation = part.blur / 2 * density
            val n = ceil(3.5f * deviation).toInt()
            val weights = FloatArray(2 * n + 1) { exp(-(it - n) * (it - n) / (2 * deviation * deviation)) }.let { all -> all.map { it / all.sum() } }
            val across = Array(h) { y -> FloatArray(w) { x -> (-n..n).sumOf { (mask[y].getOrElse(x + it) { 0f } * weights[it + n]).toDouble() }.toFloat() } }
            for (y in 0 until h) for (x in 0 until w) {
                left[y][x] *= 1 - part.alpha * (-n..n).sumOf { ((across.getOrNull(y + it)?.get(x) ?: 0f) * weights[it + n]).toDouble() }.toFloat()
            }
        }
        return Array(h) { y -> FloatArray(w) { x -> (1 - left[y][x]) * 255 } }
    }

    /** How far a point lies outside of the surface (px, negative within). */
    private fun outside(x: Float, y: Float, width: Int, height: Int, radius: Float): Float {
        val dx = abs(x - width / 2f) - (width / 2f - radius)
        val dy = abs(y - height / 2f) - (height / 2f - radius)
        return hypot(max(dx, 0f), max(dy, 0f)) + min(max(dx, dy), 0f) - radius
    }

    private fun check(dark: Boolean) {
        compose.setContent {
            BetterNotesTheme(if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    for ((at, radius) in places) BnFloatingSurface(Modifier.offset(at.left, at.top).size(at.width, at.height), RoundedCornerShape(radius.dp)) {}
                }
            }
        }
        val picture = seen()
        captureScreenRoboImage("build/outputs/roborazzi/shadow_${if (dark) "dark" else "light"}.png")
        val reach = 36
        for ((at, r) in places) {
            val width = (at.width.value * density).roundToInt()
            val height = (at.height.value * density).roundToInt()
            val x0 = (at.left.value * density).roundToInt()
            val y0 = (at.top.value * density).roundToInt()
            val meant = meant(width, height, r * density, dark, reach)
            var darkest = 0
            fun shade(x: Int, y: Int) = 255 - (picture.getPixel(x0 + x - reach, y0 + y - reach) and 0xFF)
            for (y in 0 until height + 2 * reach) for (x in 0 until width + 2 * reach) {
                val away = outside(x + 0.5f - reach, y + 0.5f - reach, width, height, r * density) / density
                if (away !in 1f..12f) continue
                val shade = shade(x, y)
                darkest = max(darkest, shade)
                // close to the edge a pixel more or less of it counts
                assertTrue("$at, $away dp away at $x, $y: $shade, not ${meant[y][x]}", abs(shade - meant[y][x]) <= if (away < 4f) 5f else 3f)
                val other = shade(width + 2 * reach - 1 - x, y)
                assertTrue("$at, both sides at $x, $y: $shade and $other", abs(shade - other) <= 2)
            }
            assertTrue("$at has a shadow: $darkest", darkest >= 12)
        }
    }

    @Test
    fun itIsTheSameOnEverySideInTheLight() = check(dark = false)

    @Test
    fun andInTheDark() = check(dark = true)

    @Test
    fun aSurfaceThatGrowsKeepsItAtEverySize() {
        var height by mutableStateOf(56.dp)
        compose.setContent {
            BetterNotesTheme(ThemeMode.DARK, dynamicColor = false) {
                Box(Modifier.fillMaxSize().background(Color.White)) { BnFloatingSurface(Modifier.offset(200.dp, 200.dp).size(300.dp, height), RoundedCornerShape(28.dp)) {} }
            }
        }
        var before = -1
        for (dp in 56..140 step 3) {
            height = dp.dp
            val picture = seen()
            // under the middle of the lower edge, where it is darkest
            val shade = 255 - (picture.getPixel((350 * density).toInt(), ((200 + dp + 4) * density).toInt()) and 0xFF)
            assertTrue("$dp dp: $shade after $before", shade in 20..36 && (before < 0 || abs(shade - before) <= 2))
            before = shade
        }
    }
}

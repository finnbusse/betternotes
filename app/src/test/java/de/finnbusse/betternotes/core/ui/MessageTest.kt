package de.finnbusse.betternotes.core.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.theme.accentColorScheme
import de.finnbusse.betternotes.core.ui.theme.brandColorScheme
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** The short messages: in the dark like the floating bars of the editor, in the light as a snackbar is. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class MessageTest {
    private val corners = RoundedCornerShape(20.dp)

    private class Shot(val width: Int, private val px: IntArray) {
        operator fun get(x: Int, y: Int) = px[y * width + x]
        val height = px.size / width

        /** Where [color] is, from its first to its last pixel. */
        fun boundsOf(color: Int): Rect {
            val at = px.indices.filter { px[it] == color }
            return Rect(at.minOf { it % width }, at.first() / width, at.maxOf { it % width } + 1, at.last() / width + 1)
        }
    }

    /** What is seen of [content] on a white page once it has come to rest. */
    @OptIn(ExperimentalTestApi::class)
    private fun shot(dark: Boolean, content: @Composable () -> Unit): Shot {
        lateinit var shot: Shot
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { TestApp(testContainer(), dark) { Box(Modifier.fillMaxSize().background(Color.White)) { content() } } }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            val window = activity!!.window
            val bmp = Bitmap.createBitmap(window.decorView.width, window.decorView.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(window, bmp, {}, Handler(Looper.getMainLooper()))
            shot = Shot(bmp.width, IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) })
        }
        return shot
    }

    @Composable
    private fun Said(text: String = "Page deleted", host: @Composable (SnackbarHostState, Modifier) -> Unit) = Box(Modifier.fillMaxSize()) {
        val state = remember { SnackbarHostState() }
        LaunchedEffect(state) { state.showSnackbar(text, "Undo", withDismissAction = true, duration = SnackbarDuration.Indefinite) }
        host(state, Modifier.align(Alignment.BottomCenter))
    }

    /** The snackbar of the library, as it is in the light. */
    @Composable
    private fun Plain(state: SnackbarHostState, modifier: Modifier) = SnackbarHost(state, modifier) {
        Snackbar(it, shape = corners, actionColor = MaterialTheme.colorScheme.inversePrimary)
    }

    @Test
    fun inTheDarkItIsAFloatingSurface() {
        val floating = brandColorScheme(AccentColor.INK, dark = true).surfaceContainerHigh.toArgb()
        val message = shot(dark = true) { Said { state, modifier -> BnSnackbarHost(state, modifier) } }
        val at = message.boundsOf(floating)
        // The hairline lies around what has the colour of the surface.
        at.inset(-1, -1)
        val surface = shot(dark = true) {
            BnFloatingSurface(Modifier.absoluteOffset(at.left.dp, at.top.dp), corners) { Box(Modifier.size(at.width().dp, at.height().dp)) }
        }
        val words = Rect(at).apply { inset(8, 2) }
        fun differ(a: Int, b: Int) = listOf(16, 8, 0).maxOf { abs((a shr it and 0xFF) - (b shr it and 0xFF)) }
        val most = (0 until message.height).maxOf { y ->
            (0 until message.width).maxOf { x -> if (words.contains(x, y)) 0 else differ(message[x, y], surface[x, y]) }
        }
        // Two layers are rounded once more than one.
        assertTrue("the edge, the hairline and the shadow are those of the bars, $at: $most", most <= 2)
    }

    /** Neither the place nor the size of a message depends on the theme, with short words and with long ones. */
    @Test
    fun itLiesWhereItLiesInTheLight() {
        for (text in listOf("Page deleted", "Page deleted. ".repeat(12))) {
            val dark = brandColorScheme(AccentColor.INK, dark = true)
            val here = shot(dark = true) { Said(text) { state, modifier -> BnSnackbarHost(state, modifier) } }.boundsOf(dark.surfaceContainerHigh.toArgb())
            here.inset(-1, -1)
            val there = shot(dark = true) { Said(text) { state, modifier -> Plain(state, modifier) } }.boundsOf(dark.inverseSurface.toArgb())
            assertEquals(there, here)
        }
    }

    @Test
    fun inTheLightItStaysAsItIs() {
        val here = shot(dark = false) { Said { state, modifier -> BnSnackbarHost(state, modifier) } }
        val there = shot(dark = false) { Said { state, modifier -> Plain(state, modifier) } }
        val others = (0 until here.height).sumOf { y -> (0 until here.width).count { x -> here[x, y] != there[x, y] } }
        assertEquals(0, others)
    }

    @Test
    fun itsWordsAndItsActionCanBeRead() {
        fun contrast(a: Color, b: Color) = listOf(a.luminance() + 0.05f, b.luminance() + 0.05f).sorted().let { (low, high) -> high / low }
        // The accents of the app, and what a wallpaper can bring: every hue.
        val hues = (0 until 360 step 15).map { accentColorScheme(Color.hsv(it.toFloat(), 0.8f, 0.7f), dark = true) }
        for (scheme in AccentColor.entries.map { brandColorScheme(it, dark = true) } + hues) {
            assertTrue("the words", contrast(scheme.onSurface, scheme.surfaceContainerHigh) >= 4.5f)
            assertTrue("the action", contrast(scheme.primary, scheme.surfaceContainerHigh) >= 4.5f)
            assertTrue("what closes it", contrast(scheme.onSurfaceVariant, scheme.surfaceContainerHigh) >= 4.5f)
        }
    }
}

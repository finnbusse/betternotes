package de.finnbusse.betternotes.core.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** What is seen of a page on its way, frame by frame, with a library and an editor of plain colours. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w800dp-h600dp-land-mdpi")
class FlyingTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val flights = PageFlights()

    /** What is shown: 0 is the library, every other number an editor that was opened. */
    private var screen by mutableIntStateOf(0)

    /** Where one is; not the same as [screen] while a back gesture only pulls. */
    private var entry by mutableIntStateOf(0)

    /** Where the editor shows its page. */
    private var place by mutableStateOf(Rect(0f, 0f, 800f, 800f))
    private var ground = Color.White
    private var endless = false
    private var spine = Color.Unspecified

    private var backdrop = 0
    private val inEditor = ArrayList<Offset>()
    private var inLibrary = 0

    @Before
    fun setUp() = warmUpNativeGraphics()

    private fun show(dark: Boolean = false) {
        val picture = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until 200) for (x in 0 until 200) picture.setPixel(x, y, (if (x < 100) Color.Blue else Color.Red).toArgb())
        compose.setContent {
            BetterNotesTheme(if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false, accent = AccentColor.INK) {
                backdrop = BnTheme.backdrop.toArgb()
                // as in the navigation of the app, whoever goes back finds the library under the editor
                fun way(to: Int) = ContentTransform(EnterTransition.None, ExitTransition.None, to.toFloat(), sizeTransform = null)
                AnimatedContent(screen, Modifier.fillMaxSize(), transitionSpec = { way(targetState) }, label = "screens") { at ->
                    if (at == 0) UnderFlights(flights) { Library(picture) } else Flying(flights, "doc", isGone = entry != at) { Editor() }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    @Composable
    private fun Library(picture: Bitmap) = Box(Modifier.fillMaxSize().background(Color.Green).touched { inLibrary++ }) {
        // the card shows the upper part of the page
        Box(Modifier.offset(CARD.left.dp, CARD.top.dp).size(CARD.width.dp, CARD.height.dp).flightPicture("doc", picture, Color.White, 1f, endless, spine).halves())
    }

    @Composable
    private fun Editor() {
        val page = LocalFlightPage.current!!
        page.place = { FlightPage.Place(place, isPictured = true) }
        Box(Modifier.fillMaxSize().background(ground).onPlaced { page.canvas = it }.touched { inEditor += it }) {
            Box(Modifier.offset(place.left.dp, place.top.dp).size(place.width.dp, place.height.dp).halves())
        }
    }

    /** What the page and the picture of it show. */
    private fun Modifier.halves() = drawBehind {
        drawRect(Color.Blue, size = Size(size.width / 2f, size.height))
        drawRect(Color.Red, Offset(size.width / 2f, 0f), Size(size.width / 2f, size.height))
    }

    private fun Modifier.touched(at: (Offset) -> Unit) = pointerInput(Unit) {
        awaitPointerEventScope { while (true) at(awaitPointerEvent(PointerEventPass.Initial).changes.first().position) }
    }

    /** One goes to [to]; the flight has [frames] from then on, each of which is looked at. */
    private fun go(to: Int, fromCard: Boolean = true, frames: Int = 60, seen: (Bitmap) -> Unit = {}) {
        compose.runOnUiThread {
            if (to != 0 && fromCard) {
                flights.touched = CARD.center
                flights.openFromCard("doc")
            }
            screen = to
            entry = to
        }
        play(frames, seen)
    }

    private fun play(frames: Int, seen: (Bitmap) -> Unit = {}) = repeat(frames) {
        compose.mainClock.advanceTimeByFrame()
        seen(shot())
    }

    private fun touch(block: TouchInjectionScope.() -> Unit) = compose.onRoot().performTouchInput(block)

    private fun shot(): Bitmap {
        val view = compose.activity.window.decorView
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
            // on a canvas in memory, what has changed in a layer is seen only when it is drawn again
            compose.runOnUiThread { repeat(2) { _ -> view.draw(Canvas(it)) } }
        }
    }

    private fun red(argb: Int) = argb shr 16 and 0xFF
    private fun green(argb: Int) = argb shr 8 and 0xFF
    private fun blue(argb: Int) = argb and 0xFF

    /** Through the middle of the card: what follows on what there, 'b' and 'r' for the halves of a page. */
    private fun row(b: Bitmap): List<Pair<Char, Int>> {
        val runs = ArrayList<Pair<Char, Int>>()
        for (x in 0 until b.width) {
            val c = b.getPixel(x, ROW)
            val of = if (green(c) > 60) '-' else if (blue(c) > red(c)) 'b' else 'r'
            if (runs.lastOrNull()?.first != of) runs += of to x
        }
        return runs
    }

    @Test
    fun aPageThatMovesInTheEditorWhileItLeavesIsNotReadTwice() {
        // of two notebooks side by side the other one goes, or the keyboard does
        place = Rect(0f, 0f, 400f, 400f)
        show()
        go(1)
        go(0, frames = 3)
        compose.runOnUiThread { place = Rect(0f, 0f, 800f, 800f) }
        var n = 0
        play(60) { b ->
            n++
            val mixed = (0 until 400).count { x -> b.getPixel(x, ROW).let { green(it) < 60 && red(it) > 60 && blue(it) > 60 } }
            assertTrue("frame $n: $mixed px show two things", mixed <= 3)
            val middle = row(b).first { it.first == 'r' }.second
            assertTrue("frame $n: the middle of the page lies at $middle", middle in 190..210)
        }
    }

    @Test
    fun aBoardHasNoFrame() {
        endless = true
        place = Rect(250f, 200f, 450f, 400f)
        show(dark = true)
        var n = 0
        fun noFrame(b: Bitmap) {
            n++
            var ground = 0
            for (y in 0 until b.height step 2) for (x in 0 until b.width step 2) if (b.getPixel(x, y) == backdrop) ground++
            assertEquals("frame $n", 0, ground)
        }
        go(1, seen = ::noFrame)
        go(0, seen = ::noFrame)
    }

    @Test
    fun theSpineStaysAtThePageAsLongAsThatIsSmall() {
        spine = Color.Red
        show()
        /** How red the page is at its left edge. */
        fun spine(b: Bitmap): Int = (0 until 300).first { green(b.getPixel(it, ROW)) < 60 }.let { x -> (x + 1..x + 2).maxOf { red(b.getPixel(it, ROW)) } }
        assertEquals("in the card", 255, spine(shot()))
        val out = ArrayList<Int>()
        go(1, frames = 12) { out += spine(it) }
        assertTrue("it lifts off with it: $out", out.first() > 180)
        assertTrue("and goes: $out", out.zipWithNext().all { (a, b) -> b <= a } && out.last() == 0)
        play(60)
        val back = ArrayList<Int>()
        go(0) { back += spine(it) }
        assertTrue("it comes: $back", back.zipWithNext().all { (a, b) -> b >= a && b - a < 90 } && back.last() == 255)
    }

    @Test
    fun aCardThatIsTappedAgainTakesThePageFromWhereItIs() {
        show()
        for (n in 1..5 step 2) {
            go(n)
            /** The left edge of the page. */
            fun edge(b: Bitmap) = row(b).first { it.first != '-' }.second.toFloat()
            var before = 0f
            go(0, frames = 2 + 2 * n) { before = edge(it) }
            var frame = 0
            go(n + 1, frames = 60) { b ->
                frame++
                val page = row(b)
                assertTrue("$n, frame $frame: one page: $page", page.count { it.first == 'b' } == 1 && page.count { it.first == 'r' } == 1)
                if (frame == 1) assertEquals("$n: it does not jump", before, edge(b), 15f)
            }
            // and it is where it belongs, in both directions
            assertEquals(listOf('b' to 0, 'r' to 400), row(shot()))
            go(0)
            assertEquals(listOf('-' to 0, 'b' to 100, 'r' to 200, '-' to 300), row(shot()))
        }
    }

    @Test
    fun withoutACardTheOldGoesBeforeTheNewComes() {
        ground = Color.Red
        place = Rect(0f, 0f, 1f, 1f)
        show()
        /** Something green and something red at the same place. */
        fun both(b: Bitmap) = b.getPixel(600, 500).let { abs(red(it) - blue(it)) > 20 && abs(green(it) - blue(it)) > 20 }
        var n = 0
        go(1, fromCard = false) { assertTrue("frame ${++n}", !both(it)) }
        assertEquals("the editor", Color.Red.toArgb(), shot().getPixel(600, 500))
        compose.runOnUiThread { flights.pictures.toList().forEach { it.docId = "another" } }
        go(0) { assertTrue("back, frame ${++n}", !both(it)) }
        assertEquals("the library", Color.Green.toArgb(), shot().getPixel(600, 500))
    }

    @Test
    fun whoTouchesTheEditorKeepsItWhereItIsUntilTheHandIsGone() {
        show()
        go(1)
        touch { down(Offset(400f, 300f)) }
        // a back gesture that is taken back
        compose.runOnUiThread { screen = 0 }
        play(4)
        touch { moveTo(Offset(410f, 300f)) }
        assertEquals("pulled", Offset(410f, 300f), inEditor.last())
        compose.runOnUiThread { screen = 1 }
        play(4)
        touch { moveTo(Offset(420f, 300f)) }
        assertEquals("let go of", Offset(420f, 300f), inEditor.last())
        // and one that is not
        go(0, frames = 3)
        touch { moveTo(Offset(430f, 300f)) }
        assertEquals("left", Offset(430f, 300f), inEditor.last())
        touch { up() }
        assertEquals("to the end", Offset(430f, 300f), inEditor.last())
        play(1)
        val n = inEditor.size
        assertEquals(0, inLibrary)
        touch { down(Offset(500f, 300f)); up() }
        assertTrue("from here on the library has the touches", inLibrary > 0 && inEditor.size == n)
    }

    private companion object {
        val CARD = Rect(100f, 100f, 300f, 225f)
        const val ROW = 160
    }
}

package de.finnbusse.betternotes.feature.editor.chrome

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.core.ui.components.LocalCanvasCovers
import de.finnbusse.betternotes.feature.editor.canvas.PageGuide
import de.finnbusse.betternotes.feature.editor.canvas.PageHandle
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.screenshot
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

/** The pill that says a measure: where it stands, how it comes and goes, and that it is not in the way. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class MeasurePillTest {
    private val window = Rect(0f, 0f, 1280f, 800f)
    private val size = IntSize(120, 44)

    private fun room(vararg obstacles: Rect) = PillRoom(window, obstacles.toList(), Density(1f))
    private fun area(at: Offset) = Rect(at.x, at.y, at.x + size.width, at.y + size.height)

    @Test
    fun itStandsBesideWhatIsHeld() {
        assertEquals(Offset(440f, 220f), pillBeside(500f, 300f, PillSide.ABOVE, 36f, size, room()))
        assertEquals(Offset(536f, 278f), pillBeside(500f, 300f, PillSide.RIGHT, 36f, size, room()))
        assertEquals(Offset(348f, 278f), pillBeside(500f, 300f, PillSide.LEFT, 32f, size, room()))
        // near the edge it moves in, still above the handle
        assertEquals(Offset(12f, 220f), pillBeside(20f, 300f, PillSide.ABOVE, 36f, size, room()))
        assertEquals(Offset(1148f, 220f), pillBeside(1260f, 300f, PillSide.ABOVE, 36f, size, room()))
        // no room above, then to the right; no room there, to the left
        assertEquals(Offset(536f, 58f), pillBeside(500f, 80f, PillSide.ABOVE, 36f, size, room()))
        assertEquals(Offset(1012f, 278f), pillBeside(1168f, 300f, PillSide.RIGHT, 36f, size, room()))
    }

    @Test
    fun itKeepsItsDistanceFromTheChrome() {
        // 12 dp from the pills at the top: beside them as long as it is still above the handle
        val pills = room(Rect(16f, 16f, 428f, 72f))
        assertEquals(Offset(440f, 40f), pillBeside(500f, 120f, PillSide.ABOVE, 36f, size, pills))
        assertEquals(Offset(440f, 40f), pillBeside(460f, 120f, PillSide.ABOVE, 36f, size, pills))
        assertEquals(Offset(436f, 98f), pillBeside(400f, 120f, PillSide.ABOVE, 36f, size, pills))
        // something large at the right
        assertEquals(Offset(748f, 378f), pillBeside(904f, 400f, PillSide.RIGHT, 36f, size, room(Rect(960f, 300f, 1264f, 700f))))
        // the right end of an axis beside it: on the axis are its numbers, the pill stays above them
        assertEquals(Offset(828f, 320f), pillBeside(950f, 400f, PillSide.ABOVE, 36f, size, room(Rect(960f, 300f, 1264f, 700f))))
        // between two obstacles that leave no room at all: in the window, above
        val all = Rect(0f, 0f, 1280f, 800f)
        assertEquals(Offset(440f, 220f), pillBeside(500f, 300f, PillSide.ABOVE, 36f, size, room(all)))
    }

    /** Whatever lies around it: if there is a place beside the handle, the pill is clear of everything and not under the hand. */
    @Test
    fun itIsNeverUnderTheHand() {
        val random = Random(4)
        var placed = 0
        repeat(4000) {
            val obstacles = List(random.nextInt(5)) {
                val l = random.nextInt(1200).toFloat()
                val t = random.nextInt(760).toFloat()
                Rect(l, t, l + 20 + random.nextInt(400), t + 20 + random.nextInt(300))
            }
            val room = room(*obstacles.toTypedArray())
            val x = random.nextInt(1280).toFloat()
            val y = random.nextInt(800).toFloat()
            val side = PillSide.entries[random.nextInt(3)]
            val r = area(pillBeside(x, y, side, 36f, size, room))
            val clear = r.left >= 11.9f && r.top >= 11.9f && r.right <= 1268.1f && r.bottom <= 788.1f && obstacles.none { it.inflate(11.9f).overlaps(r) }
            assertTrue("in the window", r.left >= 11.9f && r.top >= 11.9f && r.right <= 1268.1f && r.bottom <= 788.1f)
            if (!clear) return@repeat
            placed++
            assertTrue("beside $x, $y: $r", r.bottom <= y - 35.9f || r.left >= x + 35.9f || r.right <= x - 35.9f)
        }
        assertTrue("$placed of 4000 were free", placed > 3600)
    }

    @Test
    fun alongAnEdgeItSlidesOnThatLine() {
        assertEquals(Offset(440f, 278f), pillAlong(500f, 300f, 1f, 0f, size, room()))
        // down a slope of 30 degrees, away from the pills at the top
        val dx = 0.8660254f
        val pills = Rect(400f, 0f, 700f, 72f)
        val at = pillAlong(500f, 60f, dx, 0.5f, size, room(pills))
        val r = area(at)
        assertFalse(pills.inflate(11.9f).overlaps(r))
        assertEquals("still on the line", (r.center.x - 500f) * 0.5f, (r.center.y - 60f) * dx, 0.1f)
        assertEquals("just clear", 84f, r.top, 0.1f)
        // the whole line is out of view
        val out = area(pillAlong(-400f, 900f, 1f, 0f, size, room(Rect(0f, 700f, 140f, 800f))))
        assertEquals(Rect(152f, 744f, 272f, 788f), out)
    }

    /** A graph from 300 to 700 across, whose letter y begins at 250, held at ([x], [y]). */
    private fun above(x: Float, y: Float, top: Float = 250f) = PlaceAbove().also {
        it.x = x
        it.y = y
        it.top = top
        it.left = 300f
        it.right = 700f
    }

    @Test
    fun aboveAGraphItMovesOnlySideways() {
        val place = above(500f, 400f)
        assertEquals("8 dp above the letter", Offset(440f, 198f), place.at(size, room()))
        place.x = 620f
        place.y = 700f
        assertEquals("along with the point, however low that is", Offset(560f, 198f), place.at(size, room()))
        // 12 dp from the edge of the window, from the page panel, from whatever else is there
        assertEquals(12f, above(30f, 400f).at(size, room()).x, 0f)
        assertEquals(Offset(748f, 198f), above(900f, 400f).at(size, room(Rect(880f, 24f, 1264f, 780f))))
    }

    @Test
    fun wherePillsAreInTheWayItStandsBelowThem() {
        val tabs = Rect(16f, 16f, 900f, 72f)
        val place = above(500f, 400f, top = 100f)
        assertEquals("8 dp below the tabs", Offset(440f, 80f), place.at(size, room(tabs)))
        assertEquals("they are beside the graph", Offset(440f, 48f), above(500f, 400f, top = 100f).at(size, room(tabs.copy(left = 900f, right = 1200f))))
        assertEquals("the graph goes on above the window", Offset(440f, 8f), above(500f, 400f, top = -200f).at(size, room()))
        // the point comes up to it: it steps aside bit by bit, and is never on it
        var before = place.at(size, room(tabs)).x
        for (y in 399 downTo 80) {
            place.y = y.toFloat()
            val r = area(place.at(size, room(tabs)))
            assertTrue("no jump at $y", abs(r.left - before) < 4f)
            assertFalse("not on the point at $y", r.inflate(9f).contains(Offset(500f, y.toFloat())))
            before = r.left
        }
    }

    @Test
    fun aPointRightBelowTheChromeHasItsPillBesideIt() {
        val tabs = Rect(16f, 16f, 900f, 72f)
        val place = above(500f, 150f, top = 100f)
        assertEquals("its middle 96 dp to the right", Offset(536f, 80f), place.at(size, room(tabs)))
        place.y = 400f
        assertEquals("that stays as long as the finger is down", Offset(536f, 80f), place.at(size, room(tabs)))
        place.begin()
        assertEquals(Offset(440f, 80f), place.at(size, room(tabs)))
        assertEquals("no room to the right", Offset(544f, 80f), above(700f, 150f, top = 100f).at(size, room(tabs, Rect(800f, 90f, 1264f, 780f))))
    }

    @Test
    fun numbersAreWrittenAsInSchool() {
        val de = Locale.GERMANY
        assertEquals("6,3", measureNumber(6.34, 1, locale = de))
        assertEquals("6,0", measureNumber(6.04, 1, always = 1, locale = de))
        assertEquals("6", measureNumber(6.04, 1, locale = de))
        assertEquals("\u22125", measureNumber(-5.0, 2, locale = de))
        assertEquals("0,05", measureNumber(0.05, 2, locale = de))
        assertEquals("no minus before nothing", "0", measureNumber(-0.004, 2, locale = de))
        assertEquals("1.25", measureNumber(1.25, 2, locale = Locale.US))
        assertEquals("37", measureNumber(36.6, 0, locale = de))
    }

    private class Look(val alpha: Float, val left: Int, val right: Int, val top: Int, val bottom: Int) {
        val width get() = right - left
        override fun toString() = "%.2f %d..%d %d..%d".format(alpha, left, right, top, bottom)
    }

    /** How the pill looks on a green canvas: paper white has red in it. */
    private fun AndroidComposeUiTest<ComponentActivity>.look(): Look {
        val bmp = onRoot().captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        val px = IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }
        var most = 0
        for (p in px) most = maxOf(most, AndroidColor.red(p))
        if (most < 3) return Look(0f, 0, 0, 0, 0)
        var l = bmp.width; var r = 0; var t = bmp.height; var b = 0
        for (i in px.indices) if (AndroidColor.red(px[i]) > most / 2) {
            val x = i % bmp.width
            val y = i / bmp.width
            l = minOf(l, x); r = maxOf(r, x + 1); t = minOf(t, y); b = maxOf(b, y + 1)
        }
        return Look(most / 255f, l, r, t, b)
    }

    /** Something happens at the canvas, and the next frame shows it. */
    private fun AndroidComposeUiTest<ComponentActivity>.then(what: () -> Unit) {
        runOnUiThread(what)
        waitForIdle()
        mainClock.advanceTimeByFrame()
        waitForIdle()
    }

    private fun onCanvas(
        state: MeasurePillState,
        obstacles: () -> List<Rect> = { emptyList() },
        covers: CanvasCovers = CanvasCovers(),
        below: @Composable () -> Unit = {},
        block: AndroidComposeUiTest<ComponentActivity>.() -> Unit,
    ) {
        val container = testContainer()
        runAndroidComposeUiTest<ComponentActivity> {
            setContent {
                TestApp(container) {
                    CompositionLocalProvider(LocalCanvasCovers provides covers) {
                        Box(Modifier.fillMaxSize().background(Color(0xFF00FF00))) {
                            below()
                            MeasurePillHost(state, obstacles, insets = WindowInsets(0, 0, 0, 0))
                        }
                    }
                }
            }
            waitForIdle()
            block()
        }
        container.db.close()
    }

    @Test
    fun itComesStaysAndGoes() {
        val state = MeasurePillState()
        val covers = CanvasCovers()
        val place = PlaceBeside(PillSide.ABOVE, PILL_FROM_HANDLE_DP).apply { x = 500f; y = 300f }
        onCanvas(state, covers = covers) {
            assertEquals(0f, look().alpha, 0f)
            mainClock.autoAdvance = false
            var told = 0
            runOnUiThread { state.show("37\u00B0", place) }
            waitForIdle()
            val coming = List(40) { mainClock.advanceTimeByFrame(); waitForIdle(); look() }
            val rest = coming.last()
            assertEquals("fully there: $coming", 1f, rest.alpha, 0.01f)
            assertEquals("36 dp above the handle", 264f, rest.bottom.toFloat(), 1f)
            assertEquals(500f, (rest.left + rest.right) / 2f, 1f)
            assertEquals(64, rest.width)
            assertTrue("it fades in: $coming", coming.zipWithNext().all { (a, b) -> b.alpha >= a.alpha - 0.005f } && coming.count { it.alpha in 0.05f..0.95f } >= 3)
            assertTrue("it grows: $coming", coming.first { it.alpha > 0.2f }.width in 59..63 && coming.maxOf { it.width } <= 66)
            assertTrue("wet ink goes below it", covers.touch(490f, 240f, 510f, 250f))

            // the number changes and the handle moves: no animation, and no frames when nothing changes
            then { state.show("38\u00B0", place); place.x = 640f }
            assertEquals(640f, look().let { (it.left + it.right) / 2f }, 1f)
            mainClock.autoAdvance = true
            waitForIdle()
            val before = mainClock.currentTime
            waitForIdle()
            assertEquals("still", before, mainClock.currentTime)
            mainClock.autoAdvance = false

            then { state.letGo { told++ } }
            mainClock.advanceTimeBy(860); waitForIdle()
            assertEquals(1f, look().alpha, 0.01f)
            assertEquals(0, told)
            mainClock.advanceTimeBy(48); waitForIdle()
            assertEquals("the marks go with it", 1, told)
            val going = List(12) { mainClock.advanceTimeByFrame(); waitForIdle(); look() }
            assertEquals("gone: $going", 0f, going.last().alpha, 0.01f)
            assertTrue("it fades: $going", going.any { it.alpha in 0.05f..0.95f })
            mainClock.advanceTimeBy(300); waitForIdle()
            assertEquals(MeasurePillState.Phase.AWAY, state.phase)
            assertFalse("nothing lies there any more", covers.touch(0f, 0f, 1280f, 800f))
            assertEquals(1, told)
        }
    }

    @Test
    fun takenUpAgainItStays() {
        val state = MeasurePillState()
        val place = PlaceBeside(PillSide.ABOVE, PILL_FROM_HANDLE_DP).apply { x = 500f; y = 300f }
        onCanvas(state) {
            mainClock.autoAdvance = false
            var told = 0
            then { state.show("37\u00B0", place) }
            mainClock.advanceTimeBy(800); waitForIdle()
            then { state.letGo { told++ } }
            mainClock.advanceTimeBy(700); waitForIdle()
            then { state.show("36\u00B0", place) }
            mainClock.advanceTimeBy(1500); waitForIdle()
            assertEquals(1f, look().alpha, 0.01f)
            assertEquals("the same one shows it again", 0, told)
            // let go twice: the 900 ms are counted from the last time
            then { state.letGo { told++ } }
            mainClock.advanceTimeBy(500); waitForIdle()
            then { state.show("35\u00B0", place); state.letGo { told++ } }
            mainClock.advanceTimeBy(700); waitForIdle()
            assertTrue(state.isShown)
            // another one speaks: the first is told, and there is only one pill
            val other = PlaceBeside(PillSide.RIGHT, PILL_FROM_HANDLE_DP).apply { x = 700f; y = 500f }
            then { state.show("6,3 cm", other) }
            assertEquals(1, told)
            mainClock.advanceTimeBy(1500); waitForIdle()
            assertEquals("at the other place, and it stays", 736f, look().left.toFloat(), 1f)
        }
    }

    @Test
    fun whileAStrokeRunsItIsThereOrNot() {
        val state = MeasurePillState()
        val place = PlaceAlong().apply { x = 500f; y = 300f }
        onCanvas(state) {
            mainClock.autoAdvance = false
            var told = 0
            then { state.prepare(); state.show("37\u00B0", place) }
            mainClock.advanceTimeBy(800); waitForIdle()
            then { state.letGo { told++ } }
            // the pen comes down
            then { state.still = true }
            assertEquals(1, told)
            assertEquals("gone at once", 0f, look().alpha, 0f)
            then { state.show("0,4 cm", place) }
            val first = look()
            assertEquals("there at once", 1f, first.alpha, 0.01f)
            assertEquals("at its full size", 44, first.bottom - first.top)
            mainClock.advanceTimeBy(500); waitForIdle()
            assertEquals(first.toString(), look().toString())
            then { state.hide() }
            assertEquals(0f, look().alpha, 0f)
            // the length stays to be read after the stroke, and fades as always
            then { state.show("6,3 cm", place); state.still = false; state.letGo() }
            mainClock.advanceTimeBy(800); waitForIdle()
            assertEquals(1f, look().alpha, 0.01f)
            mainClock.advanceTimeBy(600); waitForIdle()
            assertEquals(0f, look().alpha, 0f)
        }
    }

    @Test
    fun penAndFingersGoThroughIt() {
        val state = MeasurePillState()
        val place = PlaceAlong().apply { x = 500f; y = 300f }
        val touches = ArrayList<String>()
        onCanvas(state, below = {
            AndroidView({ context ->
                object : View(context) {
                    override fun onTouchEvent(event: MotionEvent): Boolean {
                        touches += "${event.actionMasked} ${event.x.toInt()},${event.y.toInt()}"
                        return true
                    }
                }
            }, Modifier.fillMaxSize())
        }) {
            runOnIdle { state.show("6,3 cm", place) }
            waitForIdle()
            assertTrue(state.isShown)
            onRoot().performTouchInput { down(Offset(500f, 300f)); moveTo(Offset(505f, 302f)); up() }
            waitForIdle()
            assertEquals("0 500,300", touches.first())
            assertEquals("1 505,302", touches.last())
        }
    }

    @Test
    fun itStandsClearOfTheChromeOnTheScreen() {
        val state = MeasurePillState()
        val place = PlaceBeside(PillSide.ABOVE, PILL_FROM_HANDLE_DP).apply { x = 300f; y = 128f }
        onCanvas(state, obstacles = { listOf(Rect(16f, 16f, 300f, 72f)) }) {
            runOnIdle { state.show("\u22125 \u2264 x \u2264 6", place) }
            waitForIdle()
            val r = look()
            assertTrue("$r", r.left >= 312 || r.top >= 84)
            assertEquals(44, r.bottom - r.top)
        }
    }

    private val all: List<Triple<String, MeasureSign?, String?>> = listOf(
        Triple("37\u00B0", null, null), Triple("90\u00B0", MeasureSign.PARALLEL, null), Triple("53\u00B0", MeasureSign.PERPENDICULAR, null),
        Triple("6,3 cm", null, null),
        Triple("+2 Zeilen", null, null), Triple("+3 Zeilen", null, "2 auf neue Seite"),
    )

    @Composable
    private fun Papers(content: @Composable BoxScope.(paper: Int) -> Unit) {
        Row(Modifier.fillMaxSize()) {
            for (paper in listOf(PaperColors.WHITE, PaperColors.INK)) Box(Modifier.weight(1f).fillMaxHeight()) {
                Canvas(Modifier.fillMaxSize()) {
                    drawIntoCanvas {
                        val s = 2.11f * density
                        it.nativeCanvas.save()
                        it.nativeCanvas.scale(s, s)
                        PaperPainter().draw(it.nativeCanvas, PaperTemplate.GRID, 14.17f, paper, 595f, 842f, 0f, 0f, 595f, 842f, s)
                        it.nativeCanvas.restore()
                    }
                }
                content(paper)
            }
        }
    }

    private fun pills(name: String, dark: Boolean) = screenshot(name, dark = dark) {
        Papers { paper ->
            Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(10.dp)) {
                for ((text, sign, more) in all) MeasurePill(remember { MeasurePillState().apply { show(text, PlaceAlong(), sign, more) } })
            }
            Column(Modifier.fillMaxSize().padding(start = 140.dp, top = 24.dp), Arrangement.spacedBy(10.dp)) {
                for (text in listOf("H(−1 | 2)", "N(≈1,73 | 0)", "W(π/4 | 1)", "−5 ≤ x ≤ 6", "(1,40 | −1,46)")) {
                    MeasurePill(remember { MeasurePillState().apply { show(text, PlaceAlong(), form = PillForm.MATHS) } })
                }
            }
            Canvas(Modifier.align(Alignment.TopEnd).size(120.dp, 300.dp)) {
                drawIntoCanvas {
                    val handle = PageHandle(density)
                    handle.draw(it.nativeCanvas, 60.dp.toPx(), 60.dp.toPx(), paper, 0f)
                    handle.draw(it.nativeCanvas, 60.dp.toPx(), 110.dp.toPx(), paper, 1f)
                    handle.drawPoint(it.nativeCanvas, 60.dp.toPx(), 160.dp.toPx(), PageGuide.color(paper), paper, 1f)
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "de-w640dp-h480dp-land-xhdpi")
    fun pictures() {
        pills("kit_pill_light", dark = false)
        pills("kit_pill_dark", dark = true)
    }

    @Test
    @Config(qualifiers = "de-w640dp-h200dp-land-xhdpi")
    fun pictureOfTheIcons() {
        for (dark in listOf(false, true)) screenshot(if (dark) "kit_icons_dark" else "kit_icons_light", dark = dark) {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(16.dp), Arrangement.spacedBy(16.dp)) {
                val icons = listOf(R.drawable.ic_set_square, R.drawable.ic_axes_curve, R.drawable.ms_height, R.drawable.ms_backspace, R.drawable.ms_undo)
                for (size in listOf(22.dp, 24.dp, 72.dp)) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    for (icon in icons) Icon(painterResource(icon), null, Modifier.size(size))
                }
            }
        }
    }

    @Test
    fun theDistanceOfARoomIsInDp() {
        val room = PillRoom(window, emptyList(), Density(2f))
        assertEquals(24f, room.clear, 0f)
        assertTrue(abs(pillBeside(40f, 300f, PillSide.ABOVE, 72f, size, room).x - 24f) < 0.01f)
    }
}

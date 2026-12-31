package de.finnbusse.betternotes.feature.welcome

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Parcel
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.NEUTRAL_COLOR
import de.finnbusse.betternotes.feature.welcome.setup.BookPaper
import de.finnbusse.betternotes.feature.welcome.setup.BookPlay
import de.finnbusse.betternotes.feature.welcome.setup.BookSize
import de.finnbusse.betternotes.feature.welcome.setup.BookTint
import de.finnbusse.betternotes.feature.welcome.setup.BookWish
import de.finnbusse.betternotes.feature.welcome.setup.WelcomeBook
import de.finnbusse.betternotes.feature.welcome.setup.coverColors
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The notebook of the setup: what one writes on it, what it shows, and that everything is there at once without animations. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w1280dp-h900dp-land-mdpi")
class WelcomeBookTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: AppContainer = testContainer()
    private var room by mutableStateOf(DpRect(60.dp, 40.dp, 760.dp, 800.dp))
    private var ground by mutableStateOf<ComposeColor?>(null)
    private var state by mutableStateOf(WelcomeState(WelcomePlace.NAME, name = "Finn"))

    private fun animate(scale: Float) = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)

    @Before
    fun standStill() {
        animate(0f)
        runBlocking { app.settings.update { it.withPaper(PaperStandards()) } }
    }

    @After
    fun goOn() {
        animate(1f)
    }

    private fun start() = compose.setContent {
        CompositionLocalProvider(LocalAppContainer provides app) {
            BetterNotesTheme(ThemeMode.LIGHT, dynamicColor = false, accent = AccentColor.INDIGO) {
                Box(Modifier.fillMaxSize().background(ground ?: BnTheme.backdrop)) {
                    key(state) {
                        WelcomeBook(state, foot = 0.dp, isOverAnswers = true, modifier = Modifier.offset(room.left, room.top).size(room.right - room.left, room.bottom - room.top))
                    }
                }
            }
        }
    }

    private fun picture(): Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()

    private fun draw(way: List<Offset>) {
        compose.onRoot().performTouchInput {
            down(way.first())
            way.drop(1).forEach { moveTo(it) }
            up()
        }
        compose.waitForIdle()
    }

    @Test
    fun aLineStaysUnderTheFingerAndIsInPointsOfThePage() {
        state.go(WelcomePlace.PEN)
        start()
        // large, for a phone upright where the page runs out below, and low
        for (it in listOf(DpRect(60.dp, 40.dp, 760.dp, 800.dp), DpRect(30.dp, 100.dp, 414.dp, 420.dp), DpRect(300.dp, 300.dp, 700.dp, 520.dp))) {
            room = it
            compose.runOnIdle { state.signed.clear() }
            compose.waitForIdle()
            val x = (it.left + it.right).value / 2f + 20f
            val y = (it.top + it.bottom).value / 2f
            val before = picture()
            draw(listOf(Offset(x, y), Offset(x + 20f, y), Offset(x + 60f, y), Offset(x + 80f, y)))
            val line = state.signed.single()
            assertEquals(false, state.usesPen)
            val after = picture()
            assertNotEquals("no ink under the finger in $it", before.getPixel(x.toInt() + 40, y.toInt()), after.getPixel(x.toInt() + 40, y.toInt()))
            assertEquals("ink where nobody was in $it", before.getPixel(x.toInt() + 40, y.toInt() + 12), after.getPixel(x.toInt() + 40, y.toInt() + 12))
            // The page is white from edge to edge: its width on the screen says how large a point is.
            var left = x.toInt()
            while (isPaper(before.getPixel(left - 1, y.toInt() + 20))) left--
            var right = x.toInt()
            while (isPaper(before.getPixel(right + 1, y.toInt() + 20))) right++
            val scale = (right - left) / 595f
            val p = line.points
            val end = (line.size - 1) * 4
            assertEquals("length in $it", 80f / scale, p[end] - p[0], 3f)
            assertEquals("level in $it", p[1], p[end + 1], .5f)
            assertEquals("place in $it", (x - left) / scale, p[0], 12f)
            assertTrue(p[2] == .5f && p[3] == 0f)
        }
    }

    /** White, or the shade in the fold or the line of the margin, but neither the blue cover nor what lies round it. */
    private fun isPaper(color: Int): Boolean = Color.blue(color) - Color.red(color) < 20 && Color.red(color) > 100 && !isBackdrop(color)

    /** The page round the notebook, and the shadow on it, are a little yellow. */
    private fun isBackdrop(color: Int): Boolean = Color.red(color) - Color.blue(color) in 4..12 && Color.red(color) < 246

    @Test
    fun whatIsTooLargeForItsRoomFadesAndTakesNothingWithIt() {
        ground = ComposeColor.Red
        start()
        for (place in listOf(WelcomePlace.NAME, WelcomePlace.PEN)) {
            compose.runOnIdle { state.go(place) }
            room = DpRect(60.dp, 40.dp, 760.dp, 800.dp)
            compose.waitForIdle()
            assertNotEquals("$place: the notebook is there", Color.RED, picture().getPixel(420, 600))
            room = DpRect(300.dp, 300.dp, 700.dp, 450.dp)
            compose.waitForIdle()
            val seen = picture()
            for (y in 0 until 900) assertEquals("$place: the page beside it, at $y", Color.RED, seen.getPixel(1100, y))
            for (x in 0 until 1280) assertEquals("$place: under its room, at $x", Color.RED, seen.getPixel(x, 452))
            assertNotEquals("$place: in its room", Color.RED, seen.getPixel(480, 380))
        }
        // It begins with nothing and not with a line, also where that is between two pixels.
        compose.runOnIdle { state.go(WelcomePlace.NAME) }
        for (height in 210..222 step 3) {
            room = DpRect(300.dp, 300.dp, 700.dp, (300 + height).dp)
            compose.waitForIdle()
            val seen = picture()
            val last = (899 downTo 0).first { seen.getPixel(500, it) != Color.RED }
            assertTrue("in a room of $height its last row is ${Integer.toHexString(seen.getPixel(500, last))}", Color.red(seen.getPixel(500, last)) > 215)
        }
    }

    @Test
    fun nothingIsCutOffWhileAKeyboardComesOrGoes() {
        val play = BookPlay {}
        play.show(BookWish(WelcomePlace.NAME, "Finn", emptyList(), BookTint(Color.BLUE, Color.BLUE), false, BookPaper(PaperTemplate.BLANK, 0f, Color.WHITE)), atOnce = true)
        play.room(60f, 120f, 700f, 760f, 1f, 24f)
        // upright the question gets shorter with it
        for ((top, height, foot) in listOf(Triple(90f, 330f, 420f), Triple(120f, 760f, 24f))) {
            play.room(60f, top, 700f, height, 1f, foot)
            repeat(80) {
                play.advance(.016f)
                val half = BookSize.HEIGHT * .97f / 2f * play.own.pose.scale
                val middle = play.own.pose.y - play.top
                assertTrue("over $foot its lower edge after $it frames", middle + half < play.floor + 2f)
                assertTrue("over $foot its upper edge after $it frames", middle - half > play.ceiling - 2f)
            }
            assertEquals(height, play.floor, .5f)
            assertEquals(0f, play.ceiling, .5f)
        }
    }

    @Test
    fun aPenGoesBeforeTheHand() {
        state.go(WelcomePlace.PEN)
        start()
        compose.waitForIdle()
        val at = Offset(430f, 380f)
        val palm = Offset(560f, 520f)
        event(MotionEvent.ACTION_DOWN, listOf(palm to false))
        event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(palm to false, at to true))
        for (i in 1..5) event(MotionEvent.ACTION_MOVE, listOf(palm + Offset(i * 4f, 0f) to false, at + Offset(i * 12f, 0f) to true))
        event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(palm to false, at + Offset(60f, 0f) to true))
        event(MotionEvent.ACTION_UP, listOf(palm to false))
        compose.waitForIdle()
        assertEquals(true, state.usesPen)
        val line = state.signed.single()
        assertEquals("the pressure of the pen", .8f, line.points[2], .01f)
        draw(listOf(palm, palm + Offset(30f, 0f)))
        assertEquals("the hand rests on the page", 1, state.signed.size)
    }

    private fun event(action: Int, pointers: List<Pair<Offset, Boolean>>) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(
            now, now, action, pointers.size,
            Array(pointers.size) { MotionEvent.PointerProperties().apply { id = it; toolType = if (pointers[it].second) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER } },
            Array(pointers.size) { MotionEvent.PointerCoords().apply { x = pointers[it].first.x; y = pointers[it].first.y; pressure = if (pointers[it].second) .8f else 1f; size = 1f } },
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        compose.runOnUiThread { compose.activity.window.decorView.dispatchTouchEvent(event) }
        event.recycle()
    }

    @Test
    fun withoutAnimationsEveryPlaceIsThereAtOnce() {
        state.toggle(Subject.MATHS)
        state.toggle(Subject.ART)
        start()
        compose.waitForIdle()
        for (place in WelcomePlace.entries.drop(1) + WelcomePlace.entries.drop(1).reversed()) {
            compose.runOnIdle { state.go(place) }
            compose.waitForIdle()
            assertEquals("$place", place == WelcomePlace.READY, state.isLaidOut)
            val first = picture()
            compose.mainClock.advanceTimeBy(2_000)
            compose.waitForIdle()
            assertTrue("$place moves", first.sameAs(picture()))
        }
    }

    @Test
    fun whatWasSaidIsThereAgain() {
        state.go(WelcomePlace.PEN)
        start()
        compose.waitForIdle()
        draw(listOf(Offset(360f, 330f), Offset(400f, 380f), Offset(470f, 300f)))
        state.toggle(Subject.PHYSICS)
        state.add("Gitarre")
        state.add("Theater")
        state.toggle(state.own.last())
        for (place in listOf(WelcomePlace.PEN, WelcomePlace.READY)) {
            compose.runOnIdle { state.go(place) }
            compose.waitForIdle()
            val before = picture()
            val saved = with(WelcomeState.Saver) { SaverScope { true }.save(state) }!!
            compose.runOnIdle { state = WelcomeState.Saver.restore(saved)!! }
            compose.waitForIdle()
            assertTrue("$place", before.sameAs(picture()))
            assertEquals(place == WelcomePlace.READY, state.isLaidOut)
            assertEquals(listOf("", "Gitarre"), state.notebooks.map { it.title })
            assertEquals("also what is not chosen now", listOf("Gitarre", "Theater"), state.own.map { it.title })
        }
    }

    /** The system ends an app that wants it to keep more than about 500 KB. */
    @Test
    fun aSheetFullOfInkIsNotTooMuchToKeep() {
        val lines = List(90) { n -> SignedLine(FloatArray(480 * 4) { i -> n + i * .1f }) }
        val saved = with(WelcomeState.Saver) { SaverScope { true }.save(WelcomeState(signed = lines)) }!!
        val parcel = Parcel.obtain()
        parcel.writeValue(saved)
        assertTrue("${parcel.dataSize()} bytes", parcel.dataSize() < 300_000)
        parcel.recycle()
        val kept = WelcomeState.Saver.restore(saved)!!.signed
        assertEquals("every line, as long as it was", lines.map { it.points.take(4) + it.points.takeLast(4) }, kept.map { it.points.take(4) + it.points.takeLast(4) })
    }

    @Test
    fun itSaysWhatIsSeen() {
        start()
        compose.onNodeWithContentDescription("Finn").assertIsDisplayed()
        compose.runOnIdle { state.go(WelcomePlace.PEN) }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.welcome_pen_sheet)).assertIsDisplayed()
        compose.runOnIdle {
            state.toggle(Subject.MATHS)
            state.toggle(Subject.ART)
            state.go(WelcomePlace.NOTEBOOKS)
        }
        compose.onNodeWithContentDescription("2", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.subject_art), substring = true).assertIsDisplayed()
    }

    @Test
    fun ownTitlesHaveColoursOfTheirOwn() {
        val chosen = Subject.entries.take(6).map { FirstNotebook(it.name, it) } + List(4) { FirstNotebook("own $it", null, "Title $it") }
        val colors = coverColors(chosen)
        assertEquals(chosen.size, colors.toSet().size)
        assertEquals("what comes later changes nothing", colors.take(7), coverColors(chosen.take(7)))
        assertEquals("the one without a colour comes last", NEUTRAL_COLOR, colors.last())
        val many = coverColors(List(30) { FirstNotebook("own $it", null, "Title $it") })
        assertFalse(many.zipWithNext().any { (a, b) -> a == b })
    }
}

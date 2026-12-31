package de.finnbusse.betternotes.feature.news.tryout

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.Feature
import de.finnbusse.betternotes.feature.news.FilmStrips
import de.finnbusse.betternotes.feature.news.News
import de.finnbusse.betternotes.feature.news.NewsWindow
import de.finnbusse.betternotes.feature.news.Version
import de.finnbusse.betternotes.feature.news.steps
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.waitFor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A try-out in its place: who gets a touch, when it is drawn, and that nothing which goes wrong in it reaches the app. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-port-mdpi")
class TryoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = testContainer()
    private val probe = Probe()
    private val broken = ArrayList<String>()
    private var dragged = 0f

    private fun animate(scale: Float) = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)

    @After
    fun goOn() {
        animate(1f)
    }

    /** Something 80 wide in the middle that says what is done with it, and goes wrong [at] a certain moment. */
    private class Probe : Trial() {
        override val seconds = .2f
        override val still = .1f
        var at = ""
        val touches = StringBuilder()

        /** How often it went on, which is once for every frame, and how often from the beginning. */
        var frames = 0
        var begun = 0

        private fun maybe(now: String) {
            if (at == now) throw OutOfMemoryError("no room for a picture while $now")
        }

        override fun prepare(glow: Glow) = maybe("painting")

        override fun hand(t: Float, hand: Hand) = hand.at(t, 9f, 10f, 0f, 0f)
        override fun isMine(x: Float, y: Float) = x in -40f..40f && y in -40f..40f
        override fun down(x: Float, y: Float) {
            maybe("touched")
            touches.append('d')
        }

        override fun move(x: Float, y: Float) {
            if (!touches.endsWith("m")) touches.append('m')
        }

        override fun up() {
            touches.append('u')
        }

        override fun begin() {
            begun++
        }

        override fun advance(dt: Float): Boolean {
            frames++
            return false
        }

        override fun draw(glow: Glow) = maybe("drawing")
    }

    private fun show(moves: Boolean = false) {
        animate(if (moves) 1f else 0f)
        compose.setContent {
            TestApp(app, dark = true) {
                // The surface of the app makes what lies in it as large as itself: the outer box takes that.
                Box {
                    Box(Modifier.size(384.dp, 316.dp).testTag(PLACE).draggable(rememberDraggableState { dragged += it }, Orientation.Horizontal)) {
                        Tryout("probe", Modifier.fillMaxSize(), make = { probe.takeIf { _ -> it == "probe" } }, onBroken = { broken += it })
                    }
                }
            }
        }
        if (probe.at != "painting") compose.waitFor("it is there") {
            compose.mainClock.advanceTimeBy(50)
            probe.frames > 0
        }
    }

    private fun swipeFrom(x: Float, y: Float) = compose.onNodeWithTag(PLACE).performTouchInput { swipe(Offset(x, y), Offset(x - 120f, y), 200) }

    @Test
    fun aTouchOnTheThingIsItsOwnAndEveryOtherOneGoesOn() {
        show()
        swipeFrom(192f, 158f)
        compose.waitForIdle()
        assertEquals("dmu", probe.touches.toString())
        assertEquals("nothing is left for the window", 0f, dragged, 0f)
        swipeFrom(330f, 158f)
        compose.waitForIdle()
        assertEquals("dmu", probe.touches.toString())
        assertTrue("the window goes on by $dragged", dragged < -50f)
    }

    /** Without animations it is the finished picture; a touch changes it all the same, and that is drawn. */
    @Test
    fun withoutMovementItCanStillBeTouched() {
        show()
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        val before = probe.frames
        compose.mainClock.advanceTimeBy(20_000)
        compose.waitForIdle()
        assertEquals("nothing is drawn while nobody touches it", before, probe.frames)
        assertEquals("and no hand comes", 0, probe.begun)
        swipeFrom(192f, 158f)
        compose.waitForIdle()
        assertEquals("dmu", probe.touches.toString())
        assertTrue(probe.frames > before)
    }

    /** When nothing moves nothing is drawn; after a while the hand shows it again. */
    @Test
    fun itRestsUntilTheHandComesAgain() {
        show(moves = true)
        var before = -1
        compose.waitFor("it comes to rest") {
            before = probe.frames
            compose.mainClock.advanceTimeBy(500)
            before == probe.frames
        }
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("it rests", before, probe.frames)
        assertEquals(0, probe.begun)
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals("the hand comes again", 1, probe.begun)
        assertTrue(probe.frames > before)
    }

    private fun breaksWhile(at: String, then: () -> Unit = {}) {
        probe.at = at
        show()
        then()
        compose.waitFor("it says that it is broken") {
            compose.mainClock.advanceTimeBy(50)
            compose.onNodeWithTag(PLACE).captureToImage()
            broken.isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals("probe", broken.distinct().single())
    }

    @Test
    fun anErrorWhilePaintingIsNoEnd() = breaksWhile("painting")

    @Test
    fun anErrorWhileDrawingIsNoEnd() = breaksWhile("drawing")

    @Test
    fun anErrorWhileTouchedIsNoEnd() = breaksWhile("touched") { swipeFrom(192f, 158f) }

    /** From a film to a try-out and on to a film in one place, and it is never an empty surface. */
    @Test
    fun filmsAndTryoutsTakeTurnsInOnePlace() {
        animate(0f)
        val features = News.all.flatMap { it.features }
        val tryout = features.first { it.id == "einrasten" }
        var feature by mutableStateOf<Feature>(features.first { it.id !in Tryouts.ids })
        compose.setContent {
            TestApp(app, dark = true) { Box { Box(Modifier.size(384.dp, 316.dp).testTag(PLACE)) { FeatureStage(feature, Modifier.fillMaxSize()) } } }
        }
        fun middle(): Int = compose.onNodeWithTag(PLACE).captureToImage().asAndroidBitmap().getPixel(192, 40)
        val film = middle()
        compose.runOnIdle { feature = tryout }
        compose.waitFor("the try-out is there") {
            compose.mainClock.advanceTimeBy(100)
            val now = middle()
            now != film && (now and 0xFF) > (now shr 16 and 0xFF) + 40
        }
        compose.runOnIdle { feature = features.last { it.id !in Tryouts.ids } }
        repeat(10) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
        }
        assertNotEquals("there is something", 0, middle())
    }

    /** What is not painted yet is not there: no dark surface before a light picture, whether a film comes first or a try-out. */
    @Test
    fun nothingIsSeenBeforeTheFirstPicture() {
        animate(1f)
        val features = News.all.flatMap { it.features }
        var feature by mutableStateOf<Feature?>(null)
        compose.setContent {
            TestApp(app, dark = true) {
                Box {
                    Box(Modifier.size(384.dp, 316.dp).testTag(PLACE).background(Color.Magenta)) {
                        key(feature) { feature?.let { FeatureStage(it, Modifier.fillMaxSize(), ahead = features.first { it.id !in Tryouts.ids }) } }
                    }
                }
            }
        }
        fun middle(): Int = compose.onNodeWithTag(PLACE).captureToImage().asAndroidBitmap().getPixel(192, 200)
        compose.mainClock.autoAdvance = false
        for (first in listOf(features.first { it.id !in Tryouts.ids }, features.first { it.id in Tryouts.ids })) {
            compose.runOnUiThread { feature = first }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            assertEquals("what is below ${first.id}", Color.Magenta.toArgb(), middle())
            compose.waitFor("${first.id} is there") {
                compose.mainClock.advanceTimeBy(300)
                middle() shr 8 and 0xFF > 40
            }
        }
    }

    /** Finger and pen, on a phone and in both windows of a tablet: each of them changes what is there, and the window gets nothing of it. */
    @Test
    @Config(qualifiers = "w600dp-h800dp-port-mdpi")
    fun everyOneTakesAFingerAndAPen() {
        animate(0f)
        var id by mutableStateOf("")
        var room by mutableStateOf(IntSize.Zero)
        compose.setContent {
            TestApp(app, dark = true) {
                Box {
                    Box(Modifier.size(room.width.dp, room.height.dp).testTag(PLACE).draggable(rememberDraggableState { dragged += it }, Orientation.Horizontal)) {
                        key(id, room) { if (id.isNotEmpty()) Tryout(id, Modifier.fillMaxSize(), onBroken = { broken += it }) }
                    }
                }
            }
        }
        fun seen(): Bitmap = compose.onNodeWithTag(PLACE).captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        for (size in listOf(IntSize(384, 316), IntSize(440, 480), IntSize(560, 304))) for (name in Tryouts.ids) {
            compose.runOnIdle { room = size; id = name }
            compose.waitFor("$name is there") {
                compose.mainClock.advanceTimeBy(500)
                val px = seen()
                (0 until px.width step 2).any { x -> (0 until px.height step 2).any { y -> px.getPixel(x, y) and 0xFFFFFF == 0xFFFFFF } }
            }
            val unit = Glow.unitOf(size.width.toFloat(), size.height.toFloat(), 1f)
            val w = size.width / 2f / unit
            val h = size.height / 2f / unit
            for (tool in listOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_STYLUS)) {
                val pen = tool == MotionEvent.TOOL_TYPE_STYLUS
                val (from, to) = when (name) {
                    "einrasten" -> if (pen) Offset(60f, -60f) to Offset(60f, 60f) else Offset(0f, -60f) to Offset(60f, 0f)
                    "aendern" -> if (pen) Offset(-128f, 64f) to Offset(-80f, 40f) else Offset(0f, -64f) to Offset(50f, -96f)
                    "regler" -> if (pen) Offset(-60f, h - 42f) to Offset(90f, h - 42f) else Offset(39f, h - 42f) to Offset(-60f, h - 42f)
                    "anpassen" -> if (pen) Offset(90f, h - 44f) to Offset(92f, h - 44f) else Offset(-w + 228f, -h + 158f) to Offset(-w + 260f, -h + 182f)
                    else -> Offset(-60f, 0f) to Offset(60f, 4f)
                }
                val before = seen()
                val during = touch(tool, (from + Offset(w, h)) * unit, (to + Offset(w, h)) * unit) { seen() }
                assertFalse("$name in $size takes ${if (pen) "a pen" else "a finger"}", before.sameAs(during))
            }
        }
        assertEquals(emptyList<String>(), broken)
        assertEquals("nothing is left for the window", 0f, dragged, 0f)
    }

    /** In the window of the news itself, with everything that moves there: the thing takes the finger, and beside it a swipe goes on to the next step. */
    @Test
    @Config(qualifiers = "w384dp-h832dp-port-xhdpi")
    fun inTheWindowTheThingTakesTheFinger() {
        animate(1f)
        val steps = News.all.first { it.version == Version(1, 5) }.steps()
        assertEquals("einrasten", steps.first().feature.id)
        compose.setContent { TestApp(app, dark = true) { NewsWindow(steps, onClose = {}) } }
        val close = compose.activity.getString(R.string.action_close)
        val window = compose.onNode(isRoot() and hasAnyDescendant(hasContentDescription(close)))
        // The window is one of its own: a picture of the screen would show what is behind it.
        fun seen(): Bitmap = (window.fetchSemanticsNode().root as ViewRootForTest).view.let { view ->
            compose.runOnUiThread { Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) } }
        }
        fun isAt(step: Int) =
            compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.news_step, step, steps.size)).fetchSemanticsNodes().isNotEmpty()
        var before = seen()
        compose.waitFor("the hand has shown it and it rests") {
            compose.mainClock.advanceTimeBy(1_000)
            val last = before
            before = seen()
            last.sameAs(before) && (0 until before.width).any { Color.red(before.getPixel(it, before.height / 5)) > 0x80 }
        }
        // from now on time goes by only as told: a finger that stays down keeps the picture moving
        compose.mainClock.autoAdvance = false
        fun swipe(fromX: Dp, toX: Dp, meanwhile: () -> Unit = {}) {
            val button = compose.onNodeWithContentDescription(close).fetchSemanticsNode().boundsInRoot
            with(compose.density) {
                val y = button.top + 134.dp.toPx()
                val left = button.left - 16.dp.toPx()
                window.performTouchInput { down(Offset(left + fromX.toPx(), y)) }
                for (step in 1..10) {
                    window.performTouchInput { moveTo(Offset(left + (fromX + (toX - fromX) * (step / 10f)).toPx(), y)) }
                    compose.mainClock.advanceTimeBy(16)
                }
                meanwhile()
                window.performTouchInput { up() }
                compose.mainClock.advanceTimeBy(1_500)
            }
        }
        swipe(192.dp, 80.dp) {
            val under = seen()
            assertFalse("the line is seen under the finger", before.sameAs(under))
            FilmStrips.save("tryouts_window", listOf(before, under), 2, 2f)
        }
        assertTrue("the window stays where it is", isAt(1))
        swipe(376.dp, 120.dp)
        assertTrue("beside the thing one goes on", isAt(2))
        assertEquals(emptyList<String>(), broken)
    }

    /** A touch from [from] to [to] with a [tool], as the screen reports it; [look] while it is still down. */
    private fun <T> touch(tool: Int, from: Offset, to: Offset, look: () -> T): T {
        val view = compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, at: Offset, after: Long) = compose.runOnUiThread {
            val finger = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
            val where = MotionEvent.PointerCoords().apply { x = at.x; y = at.y; pressure = .5f; size = .1f }
            val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
            view.dispatchTouchEvent(MotionEvent.obtain(start, start + after, action, 1, arrayOf(finger), arrayOf(where), 0, 0, 1f, 1f, 0, 0, source, 0))
        }
        send(MotionEvent.ACTION_DOWN, from, 0)
        for (i in 1..12) send(MotionEvent.ACTION_MOVE, from + (to - from) * (i / 12f), 16L * i)
        compose.waitForIdle()
        return look().also {
            send(MotionEvent.ACTION_UP, to, 210)
            compose.waitForIdle()
        }
    }

    private companion object {
        const val PLACE = "place"
    }
}

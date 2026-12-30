package de.finnbusse.betternotes.feature.news.tryout

import android.animation.ValueAnimator
import androidx.activity.ComponentActivity
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.news.Feature
import de.finnbusse.betternotes.feature.news.News
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.waitFor
import org.junit.After
import org.junit.Assert.assertEquals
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

    private companion object {
        const val PLACE = "place"
    }
}

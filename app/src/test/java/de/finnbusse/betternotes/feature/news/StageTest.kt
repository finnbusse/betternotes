package de.finnbusse.betternotes.feature.news

import android.animation.ValueAnimator
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.Shot
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** When the stage plays and when it stands still. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp-port-xhdpi")
class StageTest {
    @get:Rule
    val compose = createComposeRule()

    /** The moments of the film that were on the screen. */
    private val shown = ArrayList<Float>()
    private val scene = Scene(Mood.SEA, seconds = 4f, still = 1.25f) { t -> if (isOnTheScreen()) shown += t }

    /** A film is painted beside the main thread, and drawn on it. */
    private fun isOnTheScreen() = Looper.myLooper() == Looper.getMainLooper()

    @After
    fun animationsAreBack() = moveBy(1f)

    private fun moveBy(scale: Float) {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)
    }

    private fun show(scene: Scene = this.scene, calm: Scene? = null, playing: () -> Boolean = { true }) {
        compose.mainClock.autoAdvance = false
        compose.setContent { Stage(scene, Modifier.size(384.dp, 330.dp), playing(), calm) }
        // the pictures are painted beside the main thread
        repeat(20) {
            Thread.sleep(20)
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    private fun pass(ms: Long) {
        compose.mainClock.advanceTimeBy(ms)
        compose.onRoot().captureToImage()
    }

    @Test
    fun aFilmPlaysOnlyWhileItIsSeen() {
        var isSeen by mutableStateOf(true)
        show { isSeen }
        pass(500)
        val early = shown.last()
        pass(500)
        assertTrue("$early, then ${shown.last()}", shown.last() > early + .3f)
        isSeen = false
        pass(100)
        val held = shown.last()
        pass(800)
        assertEquals(held, shown.last(), 0f)
        isSeen = true
        // it sets off with the main thread's next turn, not within this frame
        pass(50)
        val again = shown.last()
        pass(500)
        assertTrue("$held, $again, then ${shown.last()}", again < held + .2f && shown.last() > again + .3f)
    }

    @Test
    fun withoutAnimationsItStandsStillAtTheMomentThatSaysMost() {
        moveBy(0f)
        assertTrue(!ValueAnimator.areAnimatorsEnabled())
        show()
        pass(1500)
        assertTrue(shown.isNotEmpty())
        assertEquals(setOf(1.25f), shown.toSet())
    }

    /** There is white paper on a ground of another colour, not one plain surface. */
    private fun assertThereIsPaper() {
        val seen = compose.onRoot().captureToImage().toPixelMap()
        val colors = HashSet<Int>()
        var white = 0
        for (y in 0 until seen.height step 9) for (x in 0 until seen.width step 9) seen[x, y].let {
            colors += it.toArgb()
            if (it.luminance() > .5f) white++
        }
        assertTrue("${colors.size} colours, $white white", colors.size > 50 && white > 50)
    }

    /** Until the film is painted one sees what is below the stage, not something darker or lighter that then jumps to the film. */
    private fun nothingBeforeTheFilmIsPainted() {
        val mayPaint = CountDownLatch(1)
        val film = Scene(Mood.SEA, 4f, 1f) {
            if (!isOnTheScreen()) mayPaint.await(20, TimeUnit.SECONDS)
            camera(Shot(0f, 0f))
            sheet()
        }
        fun colours() = compose.onRoot().captureToImage().toPixelMap().let { px ->
            (8 until 300 step 20).flatMap { y -> (8 until 360 step 20).map { x -> px[x, y].toArgb() } }.toSet()
        }
        try {
            compose.mainClock.autoAdvance = false
            compose.setContent { Stage(film, Modifier.size(384.dp, 330.dp).background(Color.Magenta)) }
            repeat(5) { compose.mainClock.advanceTimeBy(100) }
            assertEquals(setOf(Color.Magenta.toArgb()), colours())
        } finally {
            mayPaint.countDown()
        }
        val end = System.nanoTime() + 20_000_000_000
        while (colours().size < 50 && System.nanoTime() < end) compose.mainClock.advanceTimeBy(100)
        compose.mainClock.advanceTimeBy(COMES.toLong())
        assertThereIsPaper()
    }

    @Test
    fun nothingIsSeenBeforeTheFilmIsPainted() = nothingBeforeTheFilmIsPainted()

    @Test
    fun norWithoutAnimations() {
        moveBy(0f)
        nothingBeforeTheFilmIsPainted()
    }

    /** What a film does wrong must not end the app: the calm picture is there instead of it. */
    private fun calmInsteadOf(film: () -> Unit) {
        show(Scene(Mood.SEA, 4f, 1f) { film() }, calm = scene)
        pass(1500)
        assertTrue("the calm picture is shown", shown.isNotEmpty())
    }

    @Test
    fun aFilmThatCannotBePaintedLeavesTheCalmPicture() = calmInsteadOf { if (!isOnTheScreen()) throw OutOfMemoryError("no room") }

    @Test
    fun aFilmThatCannotBeDrawnLeavesTheCalmPicture() = calmInsteadOf { if (isOnTheScreen()) error("no film") }

    @Test
    fun whenNothingCanBeDrawnThePaperIsStillThere() {
        val fails = { Scene(Mood.SEA, 4f, 1f) { if (isOnTheScreen()) error("no film") } }
        show(fails(), calm = fails())
        pass(1500)
        assertThereIsPaper()
    }
}

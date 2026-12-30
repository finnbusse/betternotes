package de.finnbusse.betternotes.feature.news

import android.animation.ValueAnimator

import android.os.Looper
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.news.stage.Mood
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
    private val scene = Scene(Mood.SEA, seconds = 4f, still = 1.25f) { t -> if (Looper.myLooper() == Looper.getMainLooper()) shown += t }

    @After
    fun animationsAreBack() = moveBy(1f)

    private fun moveBy(scale: Float) {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)
    }

    private fun show(playing: () -> Boolean = { true }) {
        compose.mainClock.autoAdvance = false
        compose.setContent { Stage(scene, Modifier.size(384.dp, 330.dp), playing()) }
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
        pass(500)
        assertTrue(shown.last() > held + .2f)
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
}

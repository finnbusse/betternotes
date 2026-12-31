package de.finnbusse.betternotes.testing

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * A test may end in the middle of an animation: the next one does not notice, see [ComposeAfterReset]. Both tests are the
 * same, so whichever comes second has the other one before it.
 */
@RunWith(AndroidJUnit4::class)
class ComposeAfterResetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun oneEndsInTheMiddle() = endsInTheMiddle()

    @Test
    fun andTheOtherAfterIt() = endsInTheMiddle()

    private fun endsInTheMiddle() {
        val moving = Animatable(0f)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LaunchedEffect(Unit) { moving.animateTo(1f, tween(10_000)) }
            Text("${moving.value}")
        }
        compose.mainClock.advanceTimeBy(500)

        assertEquals("what the app writes beside Compose is told on the main thread", 1, told())
        assertTrue("it still moves", moving.isRunning)
    }

    /** How often it is told that a state was written, with nothing but the main looper going on. */
    private fun told(): Int {
        val state = mutableIntStateOf(0)
        Snapshot.sendApplyNotifications()
        var told = 0
        val observer = Snapshot.registerApplyObserver { changed, _ -> if (state in changed) told++ }
        state.intValue = 1
        shadowOf(Looper.getMainLooper()).idle()
        observer.dispose()
        return told
    }
}

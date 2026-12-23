package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.audio.AudioController
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.testing.Compositions
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * What the pen, a running recording, a selection that is dragged and a save compose around the
 * canvas: nothing of the shell. `EditorScaffold` and the layout in it are about a thousand lines;
 * on a slow tablet running them is the difference between a frame kept and a frame lost, and the
 * first dot of a stroke is in the same frame.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class ShellCompositionTest : SplitViewTestBase() {
    /** Says it records or plays, as the test wants. */
    private class StandInAudio(real: AudioController, override val state: MutableStateFlow<AudioState>) : AudioController by real

    private val audio = MutableStateFlow<AudioState>(AudioState.Idle)

    @Before
    fun setUp() {
        setUp(ink = true)
        AppContainer::class.java.getDeclaredField("audio\$delegate").apply { isAccessible = true }
            .set(app, lazyOf(StandInAudio(app.audio, audio)))
    }

    /** The pen is away for a while: every clock goes on. */
    private fun rest(ms: Long = 2_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    /** A stroke with a frame after each of its events. */
    private fun writeSlowly(points: List<Pt>) = write(left(), points) { compose.waitForIdle() }

    private fun assertShellStays(what: String, block: () -> Unit): Compositions {
        val ran = Compositions.during {
            block()
            compose.waitForIdle()
        }
        assertEquals("$what:\n$ran\n", listOf(0, 0), listOf(ran.of(SHELL), ran.of("$SHELL.<anonymous>")))
        return ran
    }

    @Test
    fun aStrokeComposesNothingOfTheShell() {
        show(SplitViewState())
        // The first stroke lights up "undo".
        write(left(), line(100f))
        rest()
        val before = count(left())
        val ran = assertShellStays("ten strokes") {
            repeat(10) { i ->
                writeSlowly(line(120f + 15f * i))
                rest()
            }
        }
        assertEquals(before + 10, count(left()))
        assertEquals("and nothing in the shell either", "", ran.toString())
    }

    @Test
    fun aRunningRecordingComposesNothingOfTheShell() {
        show(SplitViewState())
        val recording = RecordingEntity("r", a.id, null, title = "", fileName = "r.m4a", startedAt = 1_000, durationMs = 60_000)
        for (tick in listOf<(Int) -> AudioState>(
            { AudioState.Recording(a.id, "r", 1_000, 50L * it, it / 20f) },
            { AudioState.Playing(recording, 50L * it, true, 1f) },
        )) {
            audio.value = tick(0)
            rest()
            assertShellStays("20 ticks") {
                for (i in 1..20) {
                    audio.value = tick(i)
                    compose.mainClock.advanceTimeBy(50)
                    compose.waitForIdle()
                }
            }
        }
    }

    @Test
    fun aSelectionComposesNothingOfTheShellWhileItIsDragged() {
        show(SplitViewState())
        val c = left().controller
        c.selectTool(Tool.LASSO)
        c.selectAllOnCurrentPage()
        waitUntil(message = "selection") { c.selection.value != null }
        rest()
        val delete = text(R.string.action_delete)
        compose.onNodeWithContentDescription(delete).assertIsDisplayed()
        val bounds = c.selection.value!!.bounds
        val bar = barBounds(delete)
        assertShellStays("a drag") { writeSlowly(trace(200f, 200f, 200f, 330f)) }
        assertNotEquals(bounds, c.selection.value!!.bounds)
        rest()
        // The bar is back, and it is where the selection is now.
        compose.onNodeWithContentDescription(delete).assertIsDisplayed()
        assertTrue(barBounds(delete).top > bar.top + 50f)
        assertShellStays("the page scrolls under the selection") {
            repeat(20) { c.viewport.panBy(0f, -4f); c.onViewportChanged(); compose.waitForIdle() }
        }
    }

    private fun barBounds(button: String): Rect = compose.onNodeWithContentDescription(button).fetchSemanticsNode().boundsInRoot

    @Test
    fun aSaveComposesNothingOfTheShell() {
        show(SplitViewState())
        val c = left().controller
        write(left(), line(100f))
        runBlocking { app.pageStore.flushAll() }
        rest()
        repeat(5) { i ->
            write(left(), line(120f + 15f * i))
            rest(700)
            val version = c.pages.value[0].thumbVersion
            assertShellStays("save $i") {
                runBlocking { app.pageStore.flushAll() }
                waitUntil(message = "saved") { c.pages.value[0].thumbVersion > version }
                rest()
            }
        }
    }

    private companion object {
        const val SHELL = "feature.editor.EditorScaffold"
    }
}

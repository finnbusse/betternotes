package de.finnbusse.betternotes.feature.audio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The times beside the line of the player. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class AudioBarTimesTest {
    @get:Rule
    val compose = createComposeRule()

    private var position by mutableStateOf(0L)
    private var long by mutableStateOf(0L)
    private var width by mutableStateOf(0.dp)
    private var fontScale by mutableStateOf(1f)

    private fun time(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(results)
        return results.single()
    }

    private val line: Rect get() = compose.onNodeWithContentDescription("Playback position", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test
    fun noTimeIsCutAndTheLineStandsStill() {
        compose.setContent {
            BetterNotesTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Box(Modifier.width(width)) {
                        val playing = AudioState.Playing(RecordingEntity("a", "d", null, "Lecture", "a.m4a", 0, long, 1), position, playing = true)
                        AudioBarContent(playing, "d", AudioBarActions())
                    }
                }
            }
        }
        val lengths = listOf(95_000L to listOf(0L, 61_000L), 1_832_000L to listOf(5_000L, 599_000L, 1_655_000L), 4_265_000L to listOf(7_000L, 1_655_000L, 3_725_000L))
        for (w in listOf(360.dp, 700.dp)) for (scale in listOf(1f, 1.3f, 2f)) for ((duration, positions) in lengths) {
            width = w
            fontScale = scale
            long = duration
            position = positions.first()
            compose.waitForIdle()
            val place = line
            for (at in positions) {
                position = at
                compose.waitForIdle()
                for (text in listOf(formatClock(at), formatClock(duration))) time(text).let {
                    assertTrue("$text at $w, font x$scale: ${it.size}, ${it.getLineRight(0)}", it.getLineRight(0) - it.getLineLeft(0) <= it.size.width + 0.5f)
                    assertFalse("$text at $w, font x$scale: its height", it.didOverflowHeight)
                    assertEquals(1, it.lineCount)
                }
                assertEquals("$w, font x$scale, ${formatClock(at)}", place, line)
            }
        }
    }

    @Test
    fun theRoomIsThatOfTheLastDigitOfALongRecording() {
        assertEquals("00:00", widestClock(95_000))
        assertEquals("00:00", widestClock(1_832_000))
        assertEquals("0:00:00", widestClock(4_265_000))
        assertEquals("00:00:00", widestClock(40_000_000))
    }
}

package de.finnbusse.betternotes.feature.audio

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The bars of the level meter come from the same spring as ever, only that nobody waits for frames any more. */
class LevelSpringTest {
    private val specs = mapOf<String, FiniteAnimationSpec<Float>>(
        "calm" to spring(dampingRatio = 1f, stiffness = 3_800f, visibilityThreshold = 0.0001f),
        "with an overshoot" to spring(dampingRatio = 0.6f, stiffness = 800f, visibilityThreshold = 0.0001f),
    )

    /** Levels of somebody who speaks and falls silent, a tick each. */
    private val voice = Random(3).let { random -> List(60) { random.nextFloat() } + List(20) { 0f } + List(40) { random.nextFloat() / 2 } }

    /** What an animation has at every tick that is told the level at the one before, on a display that is fast enough to miss nothing. */
    private fun animated(spec: FiniteAnimationSpec<Float>): List<Float> {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Dispatchers.Unconfined + clock)
        val seen = ArrayList<Float>()
        val level = Animatable(0f)
        for ((i, target) in voice.withIndex()) {
            seen += level.value
            scope.launch { level.animateTo(target, spec) }
            for (step in 0..TICK_MS * FRAMES_PER_MS) clock.sendFrame((i * TICK_MS * FRAMES_PER_MS + step) * 1_000_000 / FRAMES_PER_MS)
        }
        scope.cancel()
        return seen
    }

    @Test
    fun itIsWhereTheAnimationWouldBe() {
        for ((name, spec) in specs) {
            val spring = LevelSpring(spec, 0f, 0)
            val levels = voice.mapIndexed { i, target ->
                spring.follow(target, i * TICK_MS)
                spring.level
            }
            val expected = animated(spec)
            for (i in voice.indices) assertEquals("$name, tick $i", expected[i], levels[i], 0.002f)
            assertTrue("$name: it moves", levels.max() > 0.5f)
        }
    }

    @Test
    fun ticksThatNobodySawAreMadeUpForInOne() {
        val spring = LevelSpring(specs.getValue("calm"), 0f, 0)
        spring.follow(0.8f, 0)
        spring.follow(0.1f, 60_000)
        assertEquals("the display was off for a minute", 0.8f, spring.level, 0.0001f)
        spring.follow(0.1f, 60_050)
        assertTrue("on its way: ${spring.level}", spring.level in 0.1f..0.3f)
    }

    /** A pause ends the file; the next one begins at zero. */
    @Test
    fun afterAPauseItBeginsAtRest() {
        val spring = LevelSpring(specs.getValue("calm"), 0f, 0)
        spring.follow(0.9f, 1_000)
        spring.follow(0.9f, 1_050)
        spring.follow(0f, 1_050)
        spring.follow(0f, 0)
        assertEquals(0f, spring.level, 0f)
        spring.follow(0.5f, 50)
        assertEquals(0f, spring.level, 0f)
    }

    private companion object {
        const val TICK_MS = 50L
        const val FRAMES_PER_MS = 10L
    }
}

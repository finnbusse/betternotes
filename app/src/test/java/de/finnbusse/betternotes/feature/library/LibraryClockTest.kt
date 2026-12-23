package de.finnbusse.betternotes.feature.library

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** How often the library looks at the clock, for "5 min ago" and the greeting. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-w1280dp-h800dp-land-mdpi")
class LibraryClockTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** Goes with the clock of the composition, from a Monday, 19:20. */
    private inner class WatchedClock : Clock() {
        var looks = 0

        fun now(): Long = Instant.parse("2026-11-30T19:20:00Z").toEpochMilli() + compose.mainClock.currentTime

        override fun millis(): Long = now().also { looks++ }
        override fun instant(): Instant = Instant.ofEpochMilli(millis())
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }

    private val clock = WatchedClock()
    private lateinit var app: AppContainer

    /** A library with one notebook, changed [ago] before now. */
    private fun show(ago: Duration) {
        app = testContainer()
        runBlocking {
            val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Mechanik", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
            app.db.documentDao().touch(doc.id, clock.now() - ago.toMillis())
        }
        compose.setContent {
            TestApp(app) {
                CompositionLocalProvider(LocalLibraryClock provides clock) { LibraryShell(LibraryNavigator(), onOpenDocument = { _, _ -> }) }
            }
        }
        waitUntil(message = "the library") { compose.waitForIdle(); compose.onAllNodesWithText("Mechanik").fetchSemanticsNodes().isNotEmpty() }
        pass(Duration.ofSeconds(1))
    }

    private fun pass(time: Duration) {
        var left = time.toMillis()
        while (left > 0) {
            val step = minOf(left, 5_000)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
            compose.mainClock.advanceTimeBy(step)
            left -= step
        }
        compose.waitForIdle()
    }

    private fun looksDuring(time: Duration): Int {
        val before = clock.looks
        pass(time)
        return clock.looks - before
    }

    private fun assertSays(age: String) =
        assertEquals(age, 1, compose.onAllNodesWithText(age, substring = true).fetchSemanticsNodes().size)

    @Test
    fun anOldNotebookNeedsTheClockOnceAnHour() {
        show(Duration.ofDays(3))
        assertSays("3 days ago")
        // At the full hour the greeting may change.
        assertEquals(1, looksDuring(Duration.ofHours(1)))
        assertEquals(1, looksDuring(Duration.ofHours(1)))
    }

    @Test
    fun theAgeOfAFreshNotebookIsRightEveryMinute() {
        show(Duration.ofMinutes(5))
        assertSays("5 min ago")
        val looks = looksDuring(Duration.ofSeconds(59))
        assertSays("6 min ago")
        for (minute in 7..16) {
            pass(Duration.ofMinutes(1))
            assertSays("$minute min ago")
        }
        assertEquals(1, looks)
    }

    @Test
    fun aCoveredLibrarySleepsAndIsRightWhenItIsBack() {
        show(Duration.ofMinutes(5))
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(0, looksDuring(Duration.ofMinutes(30)))
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        pass(Duration.ofMillis(100))
        assertSays("35 min ago")
    }
}

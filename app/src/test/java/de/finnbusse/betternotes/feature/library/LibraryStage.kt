package de.finnbusse.betternotes.feature.library

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performTouchInput
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.LibraryLayout
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The library with [LibraryTestData] under a clock that is held, for what is seen on the way from one state to the next. */
internal class LibraryStage(private val rule: AndroidComposeTestRule<*, *>) {
    lateinit var app: AppContainer
        private set
    lateinit var ids: LibraryTestData.Ids
        private set
    lateinit var nav: LibraryNavigator
        private set

    /** Titles of the documents that were opened. */
    val opened = ArrayList<String>()
    val felt = ArrayList<HapticFeedbackType>()

    fun show(nav: LibraryNavigator = LibraryNavigator(LibrarySection.NOTES), list: Boolean = false, before: suspend AppContainer.() -> Unit = {}) {
        this.nav = nav
        app = testContainer()
        ids = LibraryTestData.seed(app)
        runBlocking {
            // The settings outlive a test: another one may have switched the feedback off or changed an order.
            val fresh = AppSettings()
            app.settings.update {
                it.copy(
                    libraryLayout = if (list) LibraryLayout.LIST else LibraryLayout.GRID,
                    librarySort = fresh.librarySort,
                    startSort = fresh.startSort,
                    hapticFeedback = true,
                )
            }
            app.before()
        }
        val hand = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                felt += hapticFeedbackType
            }
        }
        rule.setContent {
            TestApp(app) {
                CompositionLocalProvider(LocalLibraryClock provides LibraryTestData.clock, LocalHapticFeedback provides hand) {
                    LibraryShell(nav, onOpenDocument = { id, _ -> opened += runBlocking { app.library.getDocument(id)!!.title } })
                }
            }
        }
        settle(30)
    }

    /** Lets everything arrive, then holds the clock. */
    fun settle(rounds: Int = 12) {
        rule.mainClock.autoAdvance = true
        repeat(rounds) {
            rule.waitForIdle()
            Thread.sleep(20)
            ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    /** One picture further; what the database says in the meantime is heard. */
    fun frame() {
        rule.mainClock.advanceTimeByFrame()
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        rule.waitForIdle()
    }

    /** Frames until [condition] holds. */
    fun framesUntil(message: String, max: Int = 200, condition: () -> Boolean) {
        repeat(max) {
            if (condition()) return
            frame()
            Thread.sleep(2)
        }
        throw AssertionError("waited $max frames for $message")
    }

    /** How often the recomposer changed something while [block] ran. */
    fun changes(block: () -> Unit): Long {
        fun count() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
        val before = count()
        block()
        return count() - before
    }

    fun first(text: String): SemanticsNodeInteraction = rule.onAllNodesWithText(text).onFirst()
    fun last(text: String): SemanticsNodeInteraction = rule.onAllNodesWithText(text).onLast()
    fun button(label: String): SemanticsNodeInteraction = rule.onAllNodesWithContentDescription(label).onFirst()

    fun count(text: String): Int = rule.onAllNodesWithText(text).fetchSemanticsNodes(false).size
    fun has(text: String): Boolean = count(text) > 0
    fun says(description: String): Int = rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes(false).size

    /** Where [text] is; where it shows more than once, the one furthest to the right (the navigation lies left). */
    fun at(text: String): Rect? = rule.onAllNodesWithText(text).fetchSemanticsNodes(false).map { it.boundsInRoot }.filter { !it.isEmpty }.maxByOrNull { it.left }

    /** A finger comes down and up at [place] without the clock moving on. */
    fun tap(place: Offset) = rule.onAllNodes(isRoot()).onFirst().performTouchInput {
        down(place)
        up()
    }

    /** A finger pulls the list by [distance] and stays before it lets go, so that nothing glides on. */
    fun pull(distance: Float) = rule.onAllNodes(isRoot()).onFirst().performTouchInput {
        down(Offset(width * 0.6f, if (distance < 0f) height * 0.85f else height * 0.25f))
        repeat(20) { moveBy(Offset(0f, distance / 20f)) }
        repeat(5) { advanceEventTime(50); moveBy(Offset.Zero) }
        up()
    }

    /** A finger stays at [place] until the long press is felt. */
    fun hold(place: Offset) {
        finger { down(place) }
        repeat(34) { frame() }
    }

    /** The finger that is down moves on by [distance], a frame for each of the [steps]. */
    fun drag(distance: Offset, steps: Int = 14) = repeat(steps) {
        finger { moveBy(distance / steps.toFloat()) }
        frame()
    }

    fun release() = finger { up() }

    private fun finger(block: TouchInjectionScope.() -> Unit) = rule.onAllNodes(isRoot()).onFirst().performTouchInput(block).let {}

    fun openMenuOf(title: String) {
        last(title).performTouchInput {
            down(center)
            advanceEventTime(700)
            up()
        }
        settle(6)
    }

    fun document(title: String): DocumentEntity = runBlocking { app.library.observeDocuments().first().first { it.title == title } }
}

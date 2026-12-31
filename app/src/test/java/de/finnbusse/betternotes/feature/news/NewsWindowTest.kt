package de.finnbusse.betternotes.feature.news

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.SettingsPage
import de.finnbusse.betternotes.feature.library.LibraryShell
import de.finnbusse.betternotes.feature.library.LibraryTestData
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.waitFor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The list behind the version, the window that shows a feature, and what comes by itself after an update (`news_*.png`). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = NewsWindowTest.PHONE)
class NewsWindowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    private val app: AppContainer = testContainer().also(::resetSettings)
    private val context: Context get() = compose.activity
    private val nav = LibraryNavigator()
    private val opened = ArrayList<String>()

    /** Without animations the stage stands still: otherwise a test would wait for the end of its film. */
    private fun animate(scale: Float) = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)

    @Before
    fun standStill() {
        animate(0f)
    }

    @After
    fun goOn() {
        animate(1f)
    }

    /** The app as it is after an update from 1.4.1, or as [version]. */
    private fun start(version: String = "1.4.2", updated: Boolean = true, used: Boolean = true, forSomething: Boolean = false, dark: Boolean = true, accent: AccentColor = AccentColor.OCEAN) {
        val news = UpdateNews({ File(folder.root, "news-seen") }, { updated }, checkNotNull(Version.of(version)))
        AppContainer::class.java.getDeclaredField("news\$delegate").apply { isAccessible = true }.set(app, lazyOf(news))
        news.isOpenedForSomething = forSomething
        if (used) LibraryTestData.seed(app)
        compose.setContent { TestApp(app, dark, accent) { LibraryShell(nav, onOpenDocument = { id, _ -> opened += id }) } }
        compose.waitForIdle()
    }

    private fun text(id: Int, vararg with: Any) = context.getString(id, *with)
    private fun node(id: Int): SemanticsNodeInteraction = compose.onNodeWithText(text(id))
    private fun isThere(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Whether somebody rests is told by the real clock, but the wait until then runs on the clock of the test, which stands still by itself. */
    private fun awaitNews() = compose.waitFor("the news come") {
        compose.mainClock.advanceTimeBy(100)
        app.news.open.isNotEmpty()
    }

    private fun picture(name: String) {
        // The films are made on another thread.
        repeat(10) {
            compose.waitForIdle()
            Thread.sleep(50)
            compose.mainClock.advanceTimeBy(100)
        }
        captureScreenRoboImage("build/outputs/roborazzi/news_$name.png")
    }

    /** Longer than somebody rests before the news come. */
    private fun giveItTime() = repeat(20) {
        Thread.sleep(100)
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
    }

    private fun showList(version: String = "1.4.2", dark: Boolean = true, accent: AccentColor = AccentColor.OCEAN) {
        nav.openSettings(SettingsPage.NEWS)
        start(version, updated = false, dark = dark, accent = accent)
    }

    /** What scrolls cuts off what stands above it, and "Übersichtliche Einstellungen" began with a U. */
    @Test
    fun theFirstLineKeepsItsDots() {
        start("1.5.1")
        awaitNews()
        val title = node(R.string.news_settings).fetchSemanticsNode().boundsInWindow
        assertTrue(text(R.string.news_settings).startsWith("Ü"))
        picture("update_umlaut")
        val screen = BitmapFactory.decodeFile("build/outputs/roborazzi/news_update_umlaut.png")
        val dp = compose.density.density
        val left = title.left.toInt()
        // Row by row over the first letter: its dots, nothing, then the letter itself.
        val rows = (title.top - 8 * dp).toInt()..(title.top + 30 * dp).toInt()
        val inked = rows.map { y -> (left until left + (16 * dp).toInt()).any { x -> Color.luminance(screen.getPixel(x, y)) > 0.4f } }
        assertEquals("the dots and the letter", 2, inked.zipWithNext().count { (above, here) -> !above && here })
    }

    @Test
    fun afterAnUpdateTheStepsComeOnce() {
        start()
        awaitNews()
        compose.onNodeWithText(text(R.string.news_new_in, "1.4.2")).assertIsDisplayed()
        node(R.string.news_changelog).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.news_step, 1, 5)).assertExists()
        picture("update_phone")
        node(R.string.news_next).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.news_new_in, "1.4")).assertIsDisplayed()
        node(R.string.news_scratch_out).assertIsDisplayed()
        picture("update_phone_2")
        // By swiping, on the words and on the stage.
        node(R.string.news_scratch_out).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        node(R.string.news_encircle).assertIsDisplayed()
        repeat(2) {
            node(R.string.news_next).performClick()
            compose.waitForIdle()
        }
        node(R.string.news_shape_corners).assertIsDisplayed()
        assertFalse("the last one has nothing to skip", isThere(text(R.string.news_skip)))
        picture("update_phone_last")
        node(R.string.action_done).performClick()
        compose.waitFor("closed") { app.news.open.isEmpty() && !isThere(text(R.string.news_shape_corners)) }
        giveItTime()
        assertTrue("never again", app.news.open.isEmpty())
        assertEquals("1.4.2 0", File(folder.root, "news-seen").readText())
    }

    @Test
    fun skippedIsSeen() {
        start()
        awaitNews()
        node(R.string.news_skip).performClick()
        compose.waitFor("closed") { app.news.open.isEmpty() }
        compose.waitFor("noted") { File(folder.root, "news-seen").readText() == "1.4.2 0" }
    }

    @Test
    fun theLastStepLeadsToTheList() {
        start()
        awaitNews()
        repeat(4) {
            node(R.string.news_next).performClick()
            compose.waitForIdle()
        }
        node(R.string.news_all).performClick()
        compose.waitFor("the list") { nav.settingsPage == SettingsPage.NEWS && isThere(text(R.string.news_title)) }
        assertEquals(LibrarySection.SETTINGS, nav.section)
        compose.waitFor("closed") { app.news.open.isEmpty() }
    }

    @Test
    fun backClosesThem() {
        start()
        awaitNews()
        compose.onNodeWithContentDescription(text(R.string.action_close)).performClick()
        compose.waitFor("closed") { app.news.open.isEmpty() }
        assertEquals(LibrarySection.HOME, nav.section)
    }

    @Test
    fun nothingComesAfterTheFirstInstallation() {
        start(updated = false, used = false)
        giveItTime()
        LibraryTestData.seed(app)
        giveItTime()
        assertTrue(app.news.open.isEmpty())
    }

    @Test
    fun aLibraryFromAnOlderVersionBringsThem() {
        start(updated = false)
        giveItTime()
        assertTrue(app.news.open.isEmpty())
        runBlocking { app.news.onLibraryFrom("1.4.1") }
        awaitNews()
        assertEquals(listOf("1.4.2", "1.4"), app.news.open.map { it.version.toString() })
    }

    @Test
    fun theyWaitForPeace() {
        nav.open(LibrarySection.TRASH)
        start()
        giveItTime()
        assertTrue("not over the trash", app.news.open.isEmpty())
        runBlocking { app.restoreLock.lock() }
        compose.runOnIdle { nav.open(LibrarySection.NOTES) }
        giveItTime()
        assertTrue("not while a library is brought back", app.news.open.isEmpty())
        app.restoreLock.unlock()
        awaitNews()
    }

    @Test
    fun notWhenTheAppWasOpenedForSomething() {
        start(forSomething = true)
        giveItTime()
        assertTrue(app.news.open.isEmpty())
        // The activity takes it back when it is put aside: the next time they come.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        app.news.isOpenedForSomething = false
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        awaitNews()
    }

    @Test
    fun whoHadTheVersionBeforeSeesOnlyTheNewOneAndOnce() {
        File(folder.root, "news-seen").writeText("1.4.2 0")
        start("1.5")
        awaitNews()
        assertEquals(listOf("1.5"), app.news.open.map { it.version.toString() })
        compose.onNodeWithText(text(R.string.news_new_in, "1.5")).assertIsDisplayed()
        node(R.string.news_shapes_snap).assertIsDisplayed()
        picture("update_15_phone")
        node(R.string.news_skip).performClick()
        giveItTime()
        assertTrue(app.news.open.isEmpty())
    }

    @Test
    fun theListIsAPageOfTheSettings() {
        nav.open(LibrarySection.SETTINGS)
        start(updated = false)
        compose.onNodeWithText(text(R.string.news_title), substring = true).performScrollTo()
        picture("row_phone")
        compose.onNodeWithText(text(R.string.news_title), substring = true).performClick()
        compose.waitForIdle()
        assertTrue(nav.settingsPage == SettingsPage.NEWS)
        node(R.string.news_scratch_out).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        compose.waitForIdle()
        assertFalse(nav.settingsPage == SettingsPage.NEWS)
        assertEquals(LibrarySection.SETTINGS, nav.section)
        compose.onNodeWithText(text(R.string.news_title), substring = true).assertIsDisplayed()
    }

    @Test
    fun anEntryOpensAtItsStepAndGoesOnWithinItsVersion() {
        showList()
        node(R.string.news_encircle).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(text(R.string.news_step, 2, 4)).assertExists()
        node(R.string.news_encircle_text).assertIsDisplayed()
        assertFalse("whoever chose it does not skip it", isThere(text(R.string.news_skip)))
        picture("entry_phone")
        repeat(2) {
            node(R.string.news_next).performClick()
            compose.waitForIdle()
        }
        node(R.string.action_done).performClick()
        compose.waitFor("closed") { !isThere(text(R.string.news_shape_corners_text)) }
        assertTrue(nav.settingsPage == SettingsPage.NEWS)
    }

    @Test
    fun whatIsBeingMadeIsNotInTheList() {
        showList()
        assertFalse(isThere(text(R.string.news_shapes_snap)))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text(R.string.news_search)))
        node(R.string.news_search).assertIsDisplayed()
    }

    @Test
    fun listOnThePhone() {
        showList()
        picture("list_phone_dark")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text(R.string.news_1_2_3_also)))
        picture("list_phone_dark_2")
    }

    @Test
    fun listOnThePhoneLight() {
        showList(dark = false, accent = AccentColor.INK)
        picture("list_phone_light")
        node(R.string.news_scratch_out).performClick()
        picture("entry_phone_light")
    }

    @Test
    @Config(qualifiers = SMALL, fontScale = 1.5f)
    fun smallPhoneWithLargeLetters() {
        showList()
        picture("list_small_large")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text(R.string.news_scratch_out)))
        node(R.string.news_scratch_out).performClick()
        picture("entry_small_large")
    }

    @Test
    @Config(qualifiers = TABLET)
    fun onTheTablet() {
        showList()
        picture("list_tablet_dark")
        node(R.string.news_encircle).performClick()
        picture("entry_tablet_dark")
    }

    @Test
    @Config(qualifiers = TABLET)
    fun afterAnUpdateOnTheTablet() {
        start(dark = false, accent = AccentColor.INDIGO)
        awaitNews()
        picture("update_tablet_light")
        repeat(4) {
            node(R.string.news_next).performClick()
            compose.waitForIdle()
        }
        picture("update_tablet_light_last")
    }

    @Test
    @Config(qualifiers = HALF)
    fun inHalfOfTheTablet() {
        showList()
        picture("list_half_dark")
        node(R.string.news_encircle).performClick()
        picture("entry_half_dark")
    }

    @Test
    @Config(qualifiers = LYING)
    fun onAPhoneThatLies() {
        start()
        awaitNews()
        picture("update_lying")
    }

    /** The welcome in every form of the window: its own word on the filled button, and beside it what leads on. */
    @Test
    fun aWayOnThePhone() {
        showList("1.6")
        picture("list_16_phone")
        node(R.string.news_welcome).performClick()
        node(R.string.news_welcome_go).assertIsDisplayed()
        node(R.string.action_done).assertIsDisplayed()
        picture("way_phone")
    }

    @Test
    fun aWayAfterAnUpdateOnThePhone() {
        openAfter("1.5", dark = false, accent = AccentColor.INK)
        node(R.string.news_welcome_go).assertIsDisplayed()
        node(R.string.news_next).assertIsDisplayed()
        picture("way_phone_light")
    }

    @Test
    @Config(qualifiers = TABLET)
    fun aWayOnTheTablet() {
        openAfter("1.5.1")
        node(R.string.news_welcome_go).assertIsDisplayed()
        node(R.string.news_all).assertIsDisplayed()
        picture("way_tablet")
    }

    @Test
    @Config(qualifiers = SMALL, fontScale = 2f)
    fun aWayWithLargeLetters() {
        openAfter("1.5")
        node(R.string.news_welcome_go).assertIsDisplayed()
        node(R.string.news_next).assertIsDisplayed()
        picture("way_small_large")
    }

    @Test
    @Config(qualifiers = LYING)
    fun aWayOnAPhoneThatLies() {
        openAfter("1.5.1")
        node(R.string.news_welcome_go).assertIsDisplayed()
        node(R.string.news_all).assertIsDisplayed()
        picture("way_lying")
    }

    private fun openAfter(seen: String, dark: Boolean = true, accent: AccentColor = AccentColor.OCEAN) {
        File(folder.root, "news-seen").writeText("$seen 0")
        start("1.6", dark = dark, accent = accent)
        awaitNews()
    }

    companion object {
        const val PHONE = "de-w384dp-h832dp-port-xxhdpi"
        const val SMALL = "de-w360dp-h740dp-port-xxhdpi"
        const val LYING = "de-w832dp-h384dp-land-xxhdpi"
        const val TABLET = "de-w1707dp-h971dp-land-hdpi"
        const val HALF = "de-w853dp-h971dp-port-hdpi"
    }
}

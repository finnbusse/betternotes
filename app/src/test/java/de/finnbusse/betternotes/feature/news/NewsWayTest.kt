package de.finnbusse.betternotes.feature.news

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.BetterNotesApp
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.waitFor
import java.io.File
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

/** From the news of 1.6 into the welcome and back, in the whole app. Without animations: everything is at its end at once. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewsWayTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val note get() = File(folder.root, "news-seen")
    private lateinit var app: AppContainer

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        animations(0f)
        app = context.appContainer
        runBlocking { (context as BetterNotesApp).startUp.join() }
        resetSettings(app)
        configure(app, { it.copy(onboardingDone = true, displayName = "Finn", themeMode = ThemeMode.DARK, accent = AccentColor.OCEAN, dynamicColor = false) })
        runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Physik") }
    }

    @After
    fun animationsAsBefore() = animations(1f)

    /** The setting as well: the first window takes the scale from there. */
    private fun animations(scale: Float) {
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)
    }

    /** The app as it is in version 1.6, for somebody who has seen the news up to [seen]. */
    private fun open(seen: String, then: ActivityScenario<MainActivity>.() -> Unit) {
        note.writeText("$seen 0")
        AppContainer::class.java.getDeclaredField("news\$delegate").apply { isAccessible = true }.set(app, lazyOf(UpdateNews({ note }, { true }, Version(1, 6))))
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)).use { it.then() }
    }

    private fun text(id: Int, vararg with: Any) = context.getString(id, *with)
    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    private fun waitFor(text: String) = compose.waitFor(text) { shows(text) }

    private fun tap(text: String) {
        waitFor(text)
        compose.onAllNodes(hasText(text) and hasClickAction()).onFirst().performClick()
        compose.waitForIdle()
    }

    /** Longer than somebody rests before the news come. */
    private fun awaitNews() = compose.waitFor("the news come") {
        compose.mainClock.advanceTimeBy(100)
        app.news.open.isNotEmpty()
    }

    private fun windows() = WindowInspector.getGlobalWindowViews().size

    /** The opening of the welcome is there, alone, and leads back to where one was. */
    private fun ActivityScenario<MainActivity>.assertOpeningAndBack(back: String) {
        waitFor(text(R.string.welcome_pull))
        assertFalse("nothing of the news is left over it", shows(text(R.string.news_welcome_text)))
        assertEquals("only the window of the app", 1, windows())
        assertTrue(app.welcome.isAgain)
        onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(back)
        assertFalse(app.welcome.isAgain)
        assertFalse(shows(text(R.string.news_welcome_text)))
        compose.waitFor("what is stored is shown again") { app.settings.settings.value.displayName == "Finn" }
    }

    @Test
    @Config(qualifiers = NewsWindowTest.TABLET)
    fun fromTheEntryInTheList() = open(seen = "1.6") {
        waitFor("Physik")
        tap(text(R.string.library_nav_settings))
        waitFor(text(R.string.news_title))
        compose.onAllNodesWithText(text(R.string.news_title)).onFirst().performScrollTo()
        tap(text(R.string.news_title))
        tap(text(R.string.news_welcome))
        waitFor(text(R.string.news_welcome_text))
        assertTrue("closed without going there", shows(text(R.string.action_done)))
        assertFalse(shows(text(R.string.news_next)) || shows(text(R.string.news_skip)))
        tap(text(R.string.news_welcome_go))
        assertOpeningAndBack(text(R.string.news_welcome_line))
    }

    @Test
    @Config(qualifiers = NewsWindowTest.PHONE)
    fun afterTheUpdateItCountsAsSeen() = open(seen = "1.5.1") {
        awaitNews()
        waitFor(text(R.string.news_welcome_text))
        assertTrue("the last step leads to the list", shows(text(R.string.news_all)))
        assertFalse(shows(text(R.string.action_done)) || shows(text(R.string.news_skip)))
        tap(text(R.string.news_welcome_go))
        assertOpeningAndBack("Physik")
        assertEquals("1.6 0", note.readText())
        assertTrue(app.news.open.isEmpty())
    }

    @Test
    @Config(qualifiers = NewsWindowTest.PHONE)
    fun afterSeveralVersionsOneGoesOnPastIt() = open(seen = "1.5") {
        awaitNews()
        assertEquals(listOf("1.6", "1.5.1"), app.news.open.map { it.version.toString() })
        waitFor(text(R.string.news_welcome_go))
        assertFalse(shows(text(R.string.news_all)))
        tap(text(R.string.news_next))
        waitFor(text(R.string.news_settings))
        compose.waitFor("the way belongs to its step") { !shows(text(R.string.news_welcome_go)) }
        assertTrue(shows(text(R.string.action_done)) && shows(text(R.string.news_all)))
    }
}

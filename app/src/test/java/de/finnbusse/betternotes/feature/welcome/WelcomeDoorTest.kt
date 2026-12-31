package de.finnbusse.betternotes.feature.welcome

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.finnbusse.betternotes.BetterNotesApp
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.waitFor
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Who is met by the welcome, who is not, and where it lets one out. Without animations: everything is at its end at once. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class WelcomeDoorTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppContainer

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        animations(0f)
        app = context.appContainer
        runBlocking { (context as BetterNotesApp).startUp.join() }
        nothingIsSet()
    }

    private fun nothingIsSet() = configure(app, { AppSettings() }, { ToolState() })

    @After
    fun animationsAsBefore() = animations(1f)

    /** The setting as well: the first window takes the scale from there. */
    private fun animations(scale: Float) {
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)
    }

    private fun open(intent: Intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN), then: ActivityScenario<MainActivity>.() -> Unit) =
        ActivityScenario.launch<MainActivity>(intent).use {
            assertFalse("without animations", ValueAnimator.areAnimatorsEnabled())
            it.then()
        }

    private fun asked(action: String) = Intent(context, MainActivity::class.java).setAction(action)

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun waitFor(text: String) = compose.waitFor(text) { shows(text) }

    private fun tap(text: String) {
        waitFor(text)
        compose.onAllNodes(hasText(text) and hasClickAction()).onFirst().performClick()
        compose.waitForIdle()
    }

    private fun documents() = runBlocking { app.library.observeDocuments().first() }

    private fun addNotebook(title: String = "Physik") = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, title).id }

    private fun isDone() = runBlocking { app.settings.loaded().onboardingDone }

    private fun ActivityScenario<MainActivity>.back() = onActivity { it.onBackPressedDispatcher.onBackPressed() }

    private fun ActivityScenario<MainActivity>.canvas(): CanvasHostView? {
        var found: CanvasHostView? = null
        fun find(v: View) {
            if (v is CanvasHostView && v.isAttachedToWindow) found = v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
        }
        onActivity { find(it.window.decorView) }
        return found
    }

    /** Pulls the ink up, as TalkBack does it. */
    private fun pull() {
        waitFor(PULL)
        compose.onAllNodesWithText(PULL).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        waitFor(START)
    }

    /** Through all questions without an answer, to the last page. */
    private fun throughTheQuestions() {
        tap(START)
        repeat(5) {
            compose.waitFor("a question") { NEXT.any(::shows) }
            tap(NEXT.first(::shows))
        }
        waitFor(BEGIN)
    }

    // ---------------------------------------------------------------- who is new

    /** What the system shows at a start is held until it is known who comes in, and never longer. */
    @Test
    fun theWindowIsDrawnAsSoonAsTheOpeningIsThere() = open {
        waitFor(PULL)
        onActivity { assertFalse("the first frame is held", it.window.decorView.viewTreeObserver.dispatchOnPreDraw()) }
    }

    @Test
    fun somebodyNewIsMetByTheWelcome() = open {
        waitFor(PULL)
        assertFalse("nothing of the library is there", shows(LIBRARY))
        pull()
        assertFalse(isDone())
        assertEquals("to somebody new nothing is new, whatever is made now", emptyList<Any>(), runBlocking { app.news.due(isUsed = true) })
    }

    @Test
    fun whoHasNotebooksGoesInAndIsNeverMetByIt() {
        val id = addNotebook()
        open {
            waitFor("Physik")
            assertFalse(shows(PULL))
        }
        assertTrue(isDone())
        runBlocking { app.library.deleteDocumentsPermanently(listOf(id)) }
        open {
            waitFor(LIBRARY)
            assertFalse(shows(PULL))
        }
    }

    @Test
    fun aFolderOrSomethingInTheTrashIsUseAsWell() {
        runBlocking { app.library.trashDocuments(listOf(addNotebook())) }
        assertFalse(runBlocking { app.meetsSomebodyNew() })
        nothingIsSet()
        runBlocking { app.library.deleteDocumentsPermanently(app.library.observeTrash().first().map { it.id }) }
        assertTrue(runBlocking { app.meetsSomebodyNew() })
        runBlocking { app.library.createFolder("Schule") }
        assertFalse(runBlocking { app.meetsSomebodyNew() })
    }

    /** After an update, or on a new device to which the system has brought the settings but not the library. */
    @Test
    fun whoHasSetSomethingHasUsedTheApp() {
        configure(app, { it.copy(displayName = "Finn", stylusSeen = true) })
        open {
            waitFor(LIBRARY)
            assertFalse(shows(PULL))
        }
        assertTrue(isDone())
    }

    @Test
    fun whoOpensItForTheFirstTimeAfterAnUpdateIsNew() {
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).run {
            firstInstallTime = 1_000
            lastUpdateTime = 2_000
        }
        open { waitFor(PULL) }
    }

    @Test
    fun whoWantsSomethingGetsThatAndIsAskedTheNextTime() {
        open(asked(MainActivity.ACTION_SEARCH)) {
            compose.waitFor("the app") { !shows(PULL) && compose.onAllNodes(hasClickAction()).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
            assertFalse(isDone())
        }
        open { waitFor(PULL) }
    }

    @Test
    fun duringARestoreNobodyIsNew() {
        val journal = File(context.filesDir, "restore.journal")
        journal.writeText("{}")
        try {
            assertFalse(runBlocking { app.meetsSomebodyNew() })
            assertFalse("it is not known yet", isDone())
        } finally {
            journal.delete()
        }
        assertTrue(runBlocking { app.meetsSomebodyNew() })
    }

    // ---------------------------------------------------------------- on the way

    @Test
    fun brokenOffInTheMiddleItGoesOnThere() = open {
        pull()
        recreate()
        waitFor(START)
        assertFalse(shows(LIBRARY))
        tap(START)
        compose.waitFor("the first question") { NEXT.any(::shows) }
        recreate()
        compose.waitFor("the first question") { NEXT.any(::shows) }
        assertFalse(shows(LIBRARY) || shows(START))
        assertEquals("nothing is made before the end", 0, documents().size)
    }

    @Test
    fun aWidgetTappedMeanwhileOpensAtOnce() = open {
        pull()
        outside(MainActivity.ACTION_NEW_NOTEBOOK)
        compose.waitFor("the new notebook") { canvas()?.controller?.docId.let { it != null && it == documents().singleOrNull()?.id } }
        assertFalse(shows(START))
        back()
        waitFor(LIBRARY)
    }

    @Test
    fun whoStartsAgainNeedNotSayTheNameOnceMore() {
        open {
            pull()
            tap(START)
            waitFor("Ohne Namen weiter")
            compose.onNode(hasSetTextAction()).performTextInput("Kim")
            compose.waitFor("stored") { runBlocking { app.settings.loaded() }.displayName == "Kim" }
        }
        open {
            pull()
            tap(START)
            compose.waitFor("the first question") { NEXT.any(::shows) }
            assertTrue(shows("Kim"))
        }
    }

    @Test
    fun whatWasChosenIsMadeWhenSomethingElseIsOpenedMeanwhile() = open {
        pull()
        chooseMaths()
        outside(MainActivity.ACTION_NEW_NOTEBOOK)
        compose.waitFor("the new notebook") { canvas()?.controller?.docId != null }
        compose.waitFor("what was chosen") { isDone() }
        assertEquals(setOf("Heft", "Mein erstes Heft", "Mathe"), documents().map { it.title }.toSet())
    }

    private fun chooseMaths() {
        tap(START)
        repeat(4) {
            compose.waitFor("a question") { NEXT.any(::shows) }
            tap(NEXT.first(::shows))
        }
        tap("Mathe")
    }

    private fun ActivityScenario<MainActivity>.outside(action: String) =
        onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, asked(action)) }

    // -------------------------------------------------------------------- the end

    @Test
    fun whoTurnsBackToFetchNotebooksKeepsTheChosenOnes() = open {
        pull()
        chooseMaths()
        repeat(5) {
            back()
            compose.waitForIdle()
        }
        tap(HAVE)
        waitFor("Backup wiederherstellen")
        assertEquals(listOf("Mein erstes Heft", "Mathe"), documents().map { it.title })
    }

    @Test
    fun atTheEndTheLibraryIsThereWithTheFirstNotebook() = open {
        pull()
        throughTheQuestions()
        tap(BEGIN)
        waitFor(LIBRARY)
        waitFor("Mein erstes Heft")
        assertFalse(shows(START))
        assertTrue(isDone())
        assertEquals(1, documents().size)
        assertNull(app.tour.docId)
        recreate()
        waitFor("Mein erstes Heft")
        assertEquals(1, documents().size)
    }

    @Test
    fun theTourGoesThroughTheFirstNotebook() = open {
        pull()
        throughTheQuestions()
        tap(TOUR)
        compose.waitFor("the tour") { app.tour.docId != null }
        val first = documents().single()
        assertEquals("Mein erstes Heft", first.title)
        assertEquals(first.id, app.tour.docId)
        assertFalse(app.tour.isAgain)
        compose.waitFor("the notebook") { canvas()?.controller?.docId == first.id }
        assertTrue(isDone())
        app.tour.end()
        back()
        waitFor(LIBRARY)
    }

    @Test
    fun whoHasNotebooksElsewhereComesToWhereTheyAreBroughtBack() = open {
        pull()
        tap(HAVE)
        waitFor("Backup wiederherstellen")
        assertEquals("no notebook that nobody asked for", 0, documents().size)
        assertTrue(isDone())
        back()
        waitFor(LIBRARY)
    }

    // --------------------------------------------------------------------- again

    /** The settings of somebody who has a notebook and has found "Debugging", and the welcome from there. */
    private fun again(then: ActivityScenario<MainActivity>.() -> Unit) {
        configure(app, { it.copy(onboardingDone = true, displayName = "Finn", themeMode = ThemeMode.DARK, accent = AccentColor.FOREST, dynamicColor = false, showsDebugging = true) })
        addNotebook()
        open {
            waitFor("Physik")
            tap("Einstellungen")
            waitFor(DEBUGGING)
            compose.onAllNodesWithText(DEBUGGING).onFirst().performScrollTo()
            tap(DEBUGGING)
            tap(SETUP)
            waitFor(PULL)
            then()
        }
    }

    private fun stored() = runBlocking { app.settings.stored() } to documents()

    /** What is stored, and what the app shows, is as it was. */
    private fun assertNothingChanged(before: Any) {
        compose.waitFor("what is stored is shown again") { app.settings.settings.value to app.settings.toolState.value == runBlocking { app.settings.stored() } }
        assertEquals(before, stored())
    }

    @Test
    fun goneThroughAgainItAsksEverythingAndStoresNothing() = again {
        val before = stored()
        assertFalse("the app under it is not there for TalkBack", shows(SETUP) || shows("Physik"))
        assertEquals("as somebody new", "" to ThemeMode.SYSTEM, app.settings.settings.value.run { displayName to themeMode })
        pull()
        tap(START)
        waitFor("Ohne Namen weiter")
        compose.onNode(hasSetTextAction()).performTextInput("Kim")
        tap("Weiter")
        tap("Hell")
        compose.waitFor("the look one chose") { app.settings.settings.value.run { displayName == "Kim" && themeMode == ThemeMode.LIGHT } }
        recreate()
        waitFor("Hell")
        assertEquals("still the same rehearsal", "Kim", app.settings.settings.value.displayName)
        repeat(4) {
            compose.waitFor("a question") { NEXT.any(::shows) }
            tap(NEXT.first(::shows))
        }
        tap(BEGIN)
        waitFor(SETUP)
        assertFalse(shows(START))
        assertNothingChanged(before)
        assertNull(app.tour.docId)
    }

    @Test
    fun goneThroughAgainOneMayLeaveAtOnce() = again {
        val before = stored()
        pull()
        tap(HAVE)
        waitFor(SETUP)
        assertFalse(shows(START) || shows("Backup wiederherstellen"))
        tap(SETUP)
        waitFor(PULL)
        // Back closes what is on top, not the page below it.
        back()
        waitFor(SETUP)
        assertNothingChanged(before)
    }

    @Test
    fun goneThroughAgainItLeadsIntoTheTourInANotebookOfItsOwn() = again {
        val physics = documents().single().id
        val before = stored().first
        pull()
        throughTheQuestions()
        tap(TOUR)
        compose.waitFor("the tour") { app.tour.docId != null }
        assertTrue(app.tour.isAgain)
        compose.waitFor("the tour has begun") { runBlocking { app.settings.stored() }.first.scratchExplained }
        val (settings, tools) = runBlocking { app.settings.stored() }
        fun fields(s: AppSettings) = s.toString().split(Regex(", (?=\\w+=)")).toSet()
        // The tour shows itself how one scribbles something away, and keeps the app from explaining it meanwhile.
        assertEquals("nothing that was chosen", listOf("scratchExplained=true"), (fields(settings) - fields(before.first)).toList())
        assertEquals(before.second, tools)
        val trial = documents().single { it.id != physics }
        assertEquals("Ausprobieren", trial.title)
        assertEquals(trial.id, app.tour.docId)
        assertEquals(trial.id, canvas()?.controller?.docId)
        back()
        waitFor(SETUP)
    }

    @Test
    fun whatIsOpenedFromOutsideEndsTheRehearsal() = again {
        val before = stored().first
        pull()
        outside(MainActivity.ACTION_SEARCH)
        compose.waitFor("the app") { !shows(START) }
        compose.waitFor("what is stored") { app.settings.settings.value to app.settings.toolState.value == before }
    }

    @Test
    fun aNotebookMadeMeanwhileHasThePaperOneReallyHas() = again {
        back()
        waitFor(SETUP)
        val paper = PaperStandards(pattern = PaperPattern.DOTTED, width = PaperSize.A5.width, height = PaperSize.A5.height)
        configure(app, { it.withPaper(paper) })
        tap(SETUP)
        pull()
        outside(MainActivity.ACTION_NEW_NOTEBOOK)
        compose.waitFor("the new notebook") { documents().size == 2 && canvas()?.controller?.docId != null }
        val made = documents().single { it.title != "Physik" }
        assertEquals(PaperSize.A5.width, runBlocking { app.pages.getFirstPage(made.id)!!.width })
    }

    @Test
    fun itEndsWithItsWindow() {
        again { pull() }
        compose.waitFor("what is stored") { app.settings.settings.value.displayName == "Finn" }
        open {
            waitFor("Physik")
            assertFalse(shows(PULL) || shows(START))
        }
    }

    /** A sheet is a window of its own: back goes one step in it, and does not close it. */
    @Test
    fun afterItASheetHasItsOwnWayBackAgain() = again {
        pull()
        tap(HAVE)
        waitFor(SETUP)
        compose.onAllNodesWithText("Open-Source-Lizenzen").onFirst().performScrollTo()
        tap("Open-Source-Lizenzen")
        tap("Newsreader")
        compose.waitFor("the licence alone") { !shows("Caveat") }
        val sheet = WindowInspector.getGlobalWindowViews().last()
        onActivity { activity ->
            assertNotSame(activity.window.decorView, sheet)
            listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach { sheet.dispatchKeyEvent(KeyEvent(it, KeyEvent.KEYCODE_BACK)) }
        }
        waitFor("Caveat")
    }

    private companion object {
        const val PULL = "Zieh die Tinte nach oben"
        const val START = "Los geht’s"
        const val HAVE = "Ich habe schon Hefte"
        const val DEBUGGING = "Debugging"
        const val SETUP = "Einrichtung starten"
        const val LIBRARY = "Neues Heft"
        const val BEGIN = "Direkt loslegen"
        const val TOUR = "Zeig mir, wie es geht"
        val NEXT = listOf("Weiter", "Ohne Namen weiter", "Ohne Unterschrift weiter", "Ohne Hefte weiter")
    }
}

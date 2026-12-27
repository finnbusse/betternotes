package de.finnbusse.betternotes.feature.editor

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.chrome.EditorLayoutState
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.feature.editor.graph.press
import de.finnbusse.betternotes.feature.editor.graph.seen
import de.finnbusse.betternotes.feature.share.Arrival
import de.finnbusse.betternotes.feature.share.ShareArrivals
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A graph that was typed and has gone, because it was thrown away, or its notebook, its page or the app
 * was closed: it comes back when it is wanted, whatever has been begun since, and there is one keyboard.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredGoneGraphE2ETest : WiredEditorBase() {
    private lateinit var split: SplitViewState
    private var route by mutableStateOf("")

    /** The editor as the app hosts it, with "Mechanik" and [second] beside it. */
    private fun host(second: String? = null): CanvasEditorController {
        split = if (second == null) SplitViewState() else SplitViewState(second)
        route = a.id
        show(split) { EditorScreen(route, null, onBack = {}, onSwitchDocument = { switched += it; route = it }, split = split) }
        rest()
        return left().controller
    }

    /** Begins a graph with [keys] while a snackbar is still there: nothing waits that does not have to. */
    private fun begin(c: CanvasEditorController, vararg keys: String) {
        c.scope.launch { c.graphDesk.start(barBottom = 0f, isNarrow = false) }
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        compose.waitForIdle()
        for (key in keys) tapKey(key)
    }

    private fun formula(c: CanvasEditorController) = c.graphs.session?.let { seen((it.lines[0] as GraphLine.Function).formula) }

    /** What is typed in each of the canvases, from the left to the right. */
    private fun open() = canvases().map { formula(it.controller) }
    private fun offers(text: String = "Graph verworfen") = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size
    private fun keyboards() = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Formeltastatur")).fetchSemanticsNodes().size

    private fun undoOffered() {
        compose.onNode(hasText("Rückgängig")).performClick()
        rest()
    }

    /** The same, and one looks as soon as [formula] is there: the next offer does not wait for long. */
    private fun undoOffered(formula: String) {
        compose.onNode(hasText("Rückgängig")).performClick()
        waitUntil(message = "$formula is back") { canvases().any { formula(it.controller) == formula } }
        compose.waitForIdle()
    }

    // ---------------------------------------------------------------- the offer

    @Test
    fun theOfferBringsBackWhatItSpeaksOf() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        tapKey("Abbrechen")
        begin(c, "7", "x", "plus", "1", "2")
        assertEquals(1, offers())
        undoOffered()
        assertEquals("the one that was thrown away, not the one that was open", "0,5x", formula(c))
        assertEquals("and now that one is offered", 1, offers())
        undoOffered()
        assertEquals("7x+12", formula(c))
        assertEquals(1, keyboards())
    }

    @Test
    fun aGraphOfOneSignSpoilsNoOffer() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        tapKey("Abbrechen")
        begin(c, "7")
        tapKey("Abbrechen")
        assertEquals(1, offers())
        undoOffered()
        assertEquals("0,5x", formula(c))
    }

    @Test
    fun ofTwoGraphsEachIsOfferedInItsTurn() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        tapKey("Abbrechen")
        begin(c, "7", "x", "plus", "1", "2")
        tapKey("Abbrechen")
        // the first offer ends by itself
        compose.mainClock.advanceTimeBy(4_500)
        compose.waitForIdle()
        assertEquals(1, offers())
        undoOffered()
        assertEquals("7x+12", formula(c))
    }

    /** One moment later the keyboard answers as always: it is the graph that had just been ended. */
    @Test
    fun itCanBeFinishedAtOnce() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        tapKey("Abbrechen")
        compose.onNode(hasText("Rückgängig")).performClick()
        waitUntil(message = "it is back") { c.graphs.session != null }
        compose.waitForIdle()
        tapKey("Fertig")
        assertNull("it is ink", c.graphs.session)
    }

    /** Back in the library before the offer had its time, and in again: it still stands. */
    @Test
    fun whoComesBackFromTheLibraryHasTheOfferAgain() = withTheLibraryInBetween(20_000) {
        assertEquals(1, offers())
        undoOffered()
        assertEquals("0,5x", formula(left().controller))
    }

    /** Whoever comes back later than that has long forgotten a graph that was thrown away on purpose. */
    @Test
    fun aGraphThatWasThrownAwayIsNotOfferedAWeekLater() = withTheLibraryInBetween(7L * 24 * 3_600_000) {
        assertEquals(0, offers())
    }

    /** One that was still being built was not thrown away: its notebook reminds of it whenever it is opened. */
    @Test
    fun aGraphThatWasLeftIsOfferedAWeekLater() = withTheLibraryInBetween(7L * 24 * 3_600_000, isThrownAway = false) {
        assertEquals(1, offers())
        undoOffered()
        assertEquals("0,5x", formula(left().controller))
    }

    /** A graph is built in "Mechanik", and thrown away or not when the notebook is closed; after [ms] it is opened again, and [then] follows. */
    private fun withTheLibraryInBetween(ms: Long, isThrownAway: Boolean = true, then: () -> Unit) {
        setUp()
        val layout = EditorLayoutState()
        var isOpen by mutableStateOf(true)
        show(SplitViewState()) { if (isOpen) EditorScreen(a.id, null, onBack = {}, onSwitchDocument = {}, layout = layout) }
        rest()
        openGraph(left().controller, "0,5x")
        if (isThrownAway) {
            tapKey("Abbrechen")
            assertEquals(1, offers())
        }
        isOpen = false
        waitUntil(message = "the notebook is closed") { compose.waitForIdle(); canvases().isEmpty() }
        compose.runOnUiThread { layout.reset(pagePanelOpen = false) }
        pause(ms)
        isOpen = true
        waitForCanvases(1)
        rest()
        then()
    }

    // ---------------------------------------------------------------- something else has to be said

    /** Something shared arrives in "Mechanik", and that is said at once. */
    private fun arrive(docId: String) {
        val page = runBlocking { app.pages.getPages(docId) }.first().id
        compose.runOnUiThread { ShareArrivals.of(app).announce(Arrival("sent to $docId", docId, pageIds = listOf(page))) }
        compose.waitForIdle()
        waitUntil(message = "it is said") { offers("1 Seite eingefügt") == 1 }
        assertEquals(0, offers())
    }

    /** What arrives is said in the place of the offer, and after that the offer comes again. */
    @Test
    fun whatArrivesTakesNoOfferAway() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        tapKey("Abbrechen")
        assertEquals(1, offers())
        arrive(a.id)
        compose.mainClock.advanceTimeBy(11_000)
        compose.waitForIdle()
        assertEquals(1, offers())
        undoOffered()
        assertEquals("0,5x", formula(c))
    }

    @Test
    fun whatArrivesTakesNoGraphOfAnotherNotebookAway() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        route = b.id
        waitUntil(message = "the other notebook") { compose.waitForIdle(); canvases().singleOrNull()?.controller?.docId == b.id && offers() == 1 }
        arrive(b.id)
        compose.mainClock.advanceTimeBy(11_000)
        compose.waitForIdle()
        assertEquals(1, offers())
        undoOffered()
        waitUntil(message = "it is back") { open() == listOf("0,5x") }
    }

    /** An offer that was seen for its time is over, also when something is said after it. */
    @Test
    fun anOfferThatHadItsTimeDoesNotComeAgain() {
        setUp()
        val c = host()
        openGraph(c, "0,5x")
        tapKey("Abbrechen")
        compose.mainClock.advanceTimeBy(4_500)
        compose.waitForIdle()
        assertEquals(0, offers())
        arrive(a.id)
        compose.mainClock.advanceTimeBy(11_000)
        compose.waitForIdle()
        assertEquals(0, offers())
    }

    // ---------------------------------------------------------------- two halves

    @Test
    fun thereIsOneKeyboardForBothHalves() {
        setUp()
        host(b.id)
        val (one, two) = canvases().map { it.controller }
        openGraph(one, "0,5x")
        tapKey("Abbrechen")
        compose.runOnUiThread { split.secondActive = true }
        compose.waitForIdle()
        begin(two, "7", "x", "plus", "1", "2")
        undoOffered()
        assertEquals(listOf("0,5x", null), open())
        assertEquals(1, keyboards())
        undoOffered()
        assertEquals("the other one was not lost for it", listOf(null, "7x+12"), open())
    }

    @Test
    fun aGraphIsWantedBackBesideAnotherOne() = wantedBackBesideAnotherOne(isRightActive = false)

    @Test
    fun aGraphIsWantedBackInTheHalfOfAnotherOne() = wantedBackBesideAnotherOne(isRightActive = true)

    /** The notebook with a graph makes way for another tab, and a graph is begun in the other half before anybody wants it back. */
    private fun wantedBackBesideAnotherOne(isRightActive: Boolean) {
        setUp()
        host(b.id)
        openGraph(left().controller, "0,5x")
        val third = notebook("Physik", PaperTemplate.RULED)
        compose.runOnUiThread { route = third.id }
        waitUntil(message = "the third") { canvases().size == 2 && left().controller.docId == third.id }
        compose.waitForIdle()
        compose.runOnUiThread { split.secondActive = true }
        compose.waitForIdle()
        begin(right().controller, "7", "x", "plus", "1", "2")
        compose.runOnUiThread { split.secondActive = isRightActive }
        compose.waitForIdle()
        assertEquals("the offer is still there", 1, offers())
        undoOffered("0,5x")
        assertEquals("one is open", 1, open().filterNotNull().size)
        assertEquals("and the other one is offered", 1, offers())
        undoOffered("7x+12")
        assertEquals("and there is still one", 1, open().filterNotNull().size)
    }

    /** The one that is wanted opens faster than the notebook in its place fades: what was begun in that is offered all the same. */
    @Test
    fun aGraphOnItsWayOutIsNotThrownAwayForTheOneThatComes() {
        setUp()
        host(b.id)
        openGraph(left().controller, "0,5x")
        val third = notebook("Physik", PaperTemplate.RULED)
        compose.runOnUiThread { route = third.id }
        waitUntil(message = "the third") { canvases().size == 2 && left().controller.docId == third.id }
        compose.waitForIdle()
        compose.runOnUiThread { split.secondActive = true }
        compose.waitForIdle()
        begin(right().controller, "7", "x", "plus", "1", "2")
        hold(hasText("Rückgängig"))
        val limit = System.nanoTime() + 10_000_000_000
        while (canvases().none { it.controller.docId == a.id && formula(it.controller) == "0,5x" } && System.nanoTime() < limit) {
            // the disk has its time, the notebook that goes has little of it
            Thread.sleep(60)
            frame()
        }
        assertEquals("the one before is still seen", 3, canvases().size)
        end()
        assertEquals(1, offers())
        undoOffered("7x+12")
    }

    /** What was thrown away in one half is offered there for as long as that is open, whatever comes into the other one meanwhile. */
    @Test
    fun anOfferStaysWhenTheNotebookBesideItChanges() {
        setUp()
        host(b.id)
        compose.runOnUiThread { split.secondActive = true }
        compose.waitForIdle()
        val right = right().controller
        openGraph(right, "0,5x")
        tapKey("Abbrechen")
        val third = notebook("Physik", PaperTemplate.RULED)
        compose.runOnUiThread { split.secondActive = false }
        compose.waitForIdle()
        compose.runOnUiThread { route = third.id }
        waitUntil(message = "the third") { canvases().size == 2 && left().controller.docId == third.id }
        compose.waitForIdle()
        assertEquals(1, offers())
        undoOffered("0,5x")
        assertEquals("0,5x", formula(right))
    }

    // ---------------------------------------------------------------- reading

    @Test
    fun aGraphOfAnotherNotebookIsWantedBackWhileReading() {
        setUp()
        host()
        openGraph(left().controller, "0,5x")
        compose.runOnUiThread { route = b.id }
        waitUntil(message = "the other tab") { compose.waitForIdle(); canvases().singleOrNull()?.controller?.docId == b.id }
        waitForCanvases(1)
        compose.onNodeWithContentDescription("Mehr").performClick()
        click("Lesemodus")
        waitUntil(message = "read mode") { left().controller.readOnly }
        compose.waitForIdle()
        undoOffered()
        waitUntil(message = "its tab") { compose.waitForIdle(); canvases().singleOrNull()?.controller?.docId == a.id }
        waitForCanvases(1)
        rest()
        assertEquals("0,5x", formula(left().controller))
        assertEquals("one can build on it", false, left().controller.readOnly)
    }

    // ---------------------------------------------------------------- its page

    @Test
    fun itComesBackWithItsPage() {
        setUp()
        writtenNotebook(3)
        val c = host()
        openGraph(c, "0,5x")
        withoutItsPage(c) {
            assertNull("it has gone with its page", c.graphs.session)
            assertEquals(0, keyboards())
        }
        assertEquals("0,5x", formula(c))
        assertEquals(1, keyboards())
    }

    @Test
    fun itsPageComesBackBesideAnotherGraph() {
        setUp()
        writtenNotebook(3)
        val c = host()
        openGraph(c, "0,5x")
        withoutItsPage(c) { begin(c, "7", "x") }
        assertEquals("nobody loses what he is writing", "7x", formula(c))
        assertEquals(1, offers())
        undoOffered()
        assertEquals("0,5x", formula(c))
    }

    /** The page of the graph on [c] is deleted, something happens [meanwhile], and it is put back. */
    private fun withoutItsPage(c: CanvasEditorController, meanwhile: () -> Unit) {
        val page = c.graphs.pageId!!
        val deletion = runBlocking { app.pages.deletePages(a.id, listOf(page)) }
        waitUntil(message = "the page is gone") { compose.waitForIdle(); c.slot(page) == null }
        compose.waitForIdle()
        meanwhile()
        runBlocking { app.pages.restorePages(deletion) }
        waitUntil(message = "the page is back") { compose.waitForIdle(); c.slot(page) != null }
        rest()
    }

    // ---------------------------------------------------------------- the end of the app

    private var kept by mutableStateOf<SaveableStateRegistry?>(null)

    @Test
    fun whatWasChangedBeforeTheAppEndedIsOfferedAfterwards() {
        setUp()
        compose.setContent {
            kept?.let { registry ->
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    TestApp(app) { EditorScreen(a.id, null, onBack = {}, onSwitchDocument = {}) }
                }
            }
        }
        fun shown(saved: Map<String, List<Any?>>?): CanvasEditorController {
            kept = SaveableStateRegistry(saved) { true }
            waitForCanvases(1)
            rest()
            return left().controller
        }
        val c = shown(null)
        openGraph(c)
        compose.runOnUiThread { c.graphs.session!!.run { press("x² − 3"); moveOrigin(200f, 300f) } }
        rest()
        tapKey("Fertig")
        rest()
        pause()
        c.view(0, 200f)
        contact(c.toScreenX(c.slots[0], 200f + CENTIMETRE), c.toScreenY(c.slots[0], 300f + 2 * CENTIMETRE), 0f, FINGER)
        pause(400)
        waitUntil(message = "it is open") { c.graphs.session != null }
        rest()
        compose.runOnUiThread { c.graphs.session!!.press("⌫ 1 + 0 , 5 x") }
        rest()
        val changed = formula(c)
        val saved = compose.runOnUiThread { kept!!.performSave() }
        kept = null
        compose.waitForIdle()
        val again = shown(saved)
        waitUntil(message = "it is open again") { again.graphs.session != null }
        rest()
        assertEquals(changed, formula(again))
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        rest()
        assertNull(again.graphs.session)
        assertEquals(1, offers("Änderung verworfen"))
        undoOffered()
        assertEquals(changed, formula(again))
    }
}

package de.finnbusse.betternotes.feature.library

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibrarySort
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.StartSort
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The options of the notes and of Start: what a list is narrowed to and its order, behind the menu; what is narrowed says so above the list. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class ListOptionsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = LibraryStage(compose)

    private val density get() = compose.activity.resources.displayMetrics.density

    /** Something of the menu, which is a window of its own. */
    private fun option(name: String): SemanticsNodeInteraction = compose.onNode(inMenu(hasText(name) and hasClickAction()))
    private fun inMenu(what: SemanticsMatcher) = what and hasAnyAncestor(isPopup())
    private fun offered(name: String) = compose.onAllNodes(inMenu(hasText(name))).fetchSemanticsNodes(false).isNotEmpty()
    private fun menus() = compose.onAllNodes(isPopup()).fetchSemanticsNodes(false).size

    private fun options(vararg way: String) = with(stage) {
        button("Sortieren und mehr").performClick()
        settle(6)
        for (step in way) {
            option(step).performClick()
            settle(6)
        }
    }

    /** The chips over the list, as they stand. */
    private fun chips(): List<String> = compose.onAllNodes(chip).fetchSemanticsNodes(false).sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left }))
        .map { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text } }
    private val chip = SemanticsMatcher("takes a filter away") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Filter entfernen" }
    private fun chip(name: String) = compose.onNode(chip and hasText(name))

    private fun list(): Rect = compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().maxBy { it.boundsInRoot.width }.boundsInRoot
    private fun top(title: String): Float = stage.first(title).fetchSemanticsNode().boundsInRoot.top

    private fun back() {
        val view = (compose.onNode(isPopup()).fetchSemanticsNode().root as ViewRootForTest).view.rootView
        compose.runOnUiThread {
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        stage.settle(6)
    }

    @Test
    fun theNotebooksBeginRightUnderTheTitle() = with(stage) {
        show()
        assertEquals(list().top, top("Ideen"), 1f)
        options("Filtern", "Whiteboards")
        assertEquals(listOf("Whiteboards"), chips())
        assertTrue("they make room for the filter", top("Ideen") > list().top + 40 * density)
        chip("Whiteboards").performClick()
        settle()
        assertEquals(emptyList<String>(), chips())
        assertEquals("and leave no gap", list().top, top("Ideen"), 1f)
    }

    @Test
    fun aKindAndTagsNarrowTogetherAndEachIsTakenAwayAlone() = with(stage) {
        show()
        options("Filtern", "Klausur")
        assertEquals("a choice closes the menu", 0, menus())
        assertTrue(has("Übungsblatt 7") && has("Analysis II – Vorlesung") && !has("Biologie LK"))
        options("Filtern", "Wichtig")
        assertTrue("both tags", has("Analysis II – Vorlesung") && !has("Übungsblatt 7"))
        options("Filtern", "Hefte")
        assertEquals("the kind first, then the tags in their order", listOf("Hefte", "Klausur", "Wichtig"), chips())
        assertEquals(DocumentType.NOTEBOOK, nav.filter.type)
        options("Filtern", "PDFs")
        assertEquals("one kind at a time", listOf("PDFs", "Klausur", "Wichtig"), chips())
        assertTrue(has("Keine Treffer"))
        chip("Klausur").performClick()
        settle()
        assertEquals(listOf("PDFs", "Wichtig"), chips())
        assertTrue(has("Skript Experimentalphysik") && !has("Analysis II – Vorlesung"))
        chip("PDFs").performClick()
        settle()
        assertTrue(has("Skript Experimentalphysik") && has("Analysis II – Vorlesung"))
    }

    @Test
    fun whatIsChosenHasTheTickAndChoosingItAgainTakesItOut() = with(stage) {
        show()
        options("Filtern")
        option("Klausur").assertIsOff()
        option("Klausur").performClick()
        settle()
        options()
        val tile = compose.onNode(inMenu(hasText("Filtern"))).fetchSemanticsNode()
        assertEquals("the tile says what is on", "Klausur", tile.config.getOrNull(SemanticsProperties.StateDescription))
        option("Filtern").performClick()
        settle(6)
        option("Klausur").assertIsOn()
        option("Wichtig").assertIsOff()
        option("Klausur").performClick()
        settle()
        assertFalse(nav.filter.isActive)
        assertTrue(has("Einkaufsliste"))
    }

    @Test
    fun nothingFoundLeadsBackToEverything() = with(stage) {
        show()
        nav.filter = DocumentFilter(DocumentType.PDF, setOf(tag("Idee")))
        settle()
        assertEquals(listOf("PDFs", "Idee"), chips())
        last("Filter zurücksetzen").performClick()
        settle()
        assertEquals(emptyList<String>(), chips())
        assertTrue(has("Einkaufsliste"))
    }

    /** Back goes from the page to the front and then out; a tap beside the menu leaves it from anywhere; it always begins in front. */
    @Test
    fun oneStepBackOrOutOfTheMenu() = with(stage) {
        show()
        options("Sortieren")
        assertTrue(offered("Titel") && !offered("Auswählen"))
        back()
        assertTrue(offered("Auswählen") && !offered("Titel"))
        back()
        assertEquals(0, menus())
        options("Filtern")
        compose.onNode(inMenu(hasContentDescription("Zurück"))).performClick()
        settle(6)
        assertTrue(offered("Auswählen") && !offered("PDFs"))
        option("Filtern").performClick()
        settle(6)
        // Beside it: the popup hears of a touch outside of its window.
        leave()
        assertEquals(0, menus())
        options()
        assertTrue(offered("Auswählen") && !offered("PDFs"))
    }

    private fun leave() {
        val view = (compose.onNode(isPopup()).fetchSemanticsNode().root as ViewRootForTest).view.rootView
        compose.runOnUiThread {
            val now = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_OUTSIDE, -50f, 900f, 0))
        }
        stage.settle(6)
    }

    @Test
    fun theOrderIsSetBehindTheRowThatNamesIt() = with(stage) {
        show()
        options()
        assertTrue(offered("Zuletzt geändert") && !offered("Erstellungsdatum"))
        option("Sortieren").performClick()
        settle(6)
        option("Titel").performClick()
        settle()
        assertEquals(LibrarySort.TITLE, runBlocking { app.settings.settings.first().librarySort })
        assertEquals(0, menus())
        options()
        assertTrue(offered("Titel"))
    }

    @Test
    fun aFolderHasItsOwnPage() = with(stage) {
        show(LibraryNavigator(LibrarySection.NOTES))
        options()
        assertFalse(offered("Ordner"))
        leave()
        nav.openFolder(ids.privat)
        settle()
        options("Privat")
        assertEquals("in the same window", 1, menus())
        assertTrue(offered("Umbenennen") && offered("Verschieben") && offered("Löschen"))
        // Not "Umbenennen": in a dialog of a narrow window Compose's text field stays marked as to be laid out, and a test waits for that.
        option("Löschen").performClick()
        settle()
        assertEquals(0, menus())
        assertTrue(has("„Privat“ löschen?"))
    }

    private fun tag(name: String) = runBlocking { stage.app.library.observeTags().first().first { it.name == name }.id }

    private suspend fun AppContainer.fill(count: Int) = repeat(count) {
        library.createDocument(DocumentType.NOTEBOOK, "Heft ${it + 100}", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
    }

    /** Wherever a filter comes from and wherever the list was: what it is narrowed to is in sight. */
    @Test
    fun everyWayToAFilterShowsIt() = with(stage) {
        show { fill(60) }
        fun down() = repeat(3) {
            pull(-500f * density)
            settle(3)
        }
        down()
        assertNull("the list is scrolled", at("Ideen"))
        options("Filtern", "Hefte")
        chip("Hefte").assertIsDisplayed()
        // Back from a place where it was scrolled.
        down()
        assertTrue("the filter scrolls with the list", chips().isEmpty())
        first("Start").performClick()
        settle()
        // The first one is the heading over the folders.
        last("Notizen").performClick()
        settle()
        chip("Hefte").assertIsDisplayed()
        // The drawer.
        down()
        button("Navigation öffnen").performClick()
        settle()
        last("Wichtig").performClick()
        settle()
        assertEquals(listOf("Wichtig"), chips())
        chip("Wichtig").assertIsDisplayed()
        // One kind, from Start.
        compose.runOnUiThread { nav.openFolder(null) }
        settle()
        down()
        first("Start").performClick()
        settle()
        options("Filtern", "PDFs")
        assertEquals(listOf("PDFs"), chips())
        last("Alle anzeigen").performClick()
        settle()
        assertEquals(LibrarySection.NOTES, nav.section)
        chip("PDFs").assertIsDisplayed()
        assertEquals(listOf("PDFs"), chips())
    }

    @Test
    fun aListThatIsNarrowedCanBeScrolled() = with(stage) {
        show { fill(60) }
        options("Filtern", "Hefte")
        pull(-500f * density)
        settle()
        assertFalse("nothing asks for the filter", nav.showsFilter)
        assertTrue(chips().isEmpty())
    }

    @Test
    fun aTagThatIsDeletedNoLongerNarrows() = with(stage) {
        show()
        nav.openTag(tag("Klausur"))
        settle()
        assertFalse(has("Einkaufsliste"))
        runBlocking { app.library.deleteTag(tag("Klausur")) }
        settle()
        assertFalse(nav.filter.isActive)
        assertTrue(has("Einkaufsliste"))
    }

    /** The menu stays under its button and in the window; its name stays while its choices scroll. */
    @Test
    fun manyTagsScrollInAMenuThatStaysInPlace() = with(stage) {
        show { repeat(22) { library.createTag("Thema ${it + 10}", it % 9) } }
        options()
        val front = menu()
        option("Filtern").performClick()
        settle(6)
        val page = menu()
        assertEquals("under its button", front.top, page.top, 1f)
        assertEquals(front.right, page.right, 1f)
        assertTrue("in the window: $page", page.bottom < 915 * density - 40 * density)
        assertTrue(page.height > 600 * density)
        compose.mainClock.autoAdvance = true
        compose.onNode(inMenu(hasText("Tags verwalten"))).assertIsNotDisplayed().performScrollTo().assertIsDisplayed()
        compose.onNode(inMenu(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))).assertIsDisplayed()
        option("Tags verwalten").performClick()
        settle()
        assertTrue(has("Neuer Tag"))
    }

    private fun menu(): Rect = compose.onNode(isPopup()).fetchSemanticsNode().let { onScreen(it.root!!, it.boundsInWindow) }

    private fun onScreen(root: RootForTest, bounds: Rect): Rect {
        val at = IntArray(2).also { (root as ViewRootForTest).view.getLocationOnScreen(it) }
        return bounds.translate(Offset(at[0].toFloat(), at[1].toFloat()))
    }

    @Test
    fun startHasTheSamePagesInTwoRows() = with(stage) {
        show(LibraryNavigator(LibrarySection.HOME))
        options()
        assertTrue("what is shown, and in which order", offered("Alle") && offered("Zuletzt geöffnet"))
        option("Filtern").performClick()
        settle(6)
        assertFalse("Start knows no tags", offered("Klausur") || offered("Tags verwalten"))
        option("Whiteboards").performClick()
        settle()
        assertEquals(listOf("Whiteboards"), chips())
        assertFalse(has("Einkaufsliste"))
        options()
        assertTrue(offered("Whiteboards"))
        option("Filtern").performClick()
        settle(6)
        option("Whiteboards").assertIsOn().performClick()
        settle()
        assertEquals(emptyList<String>(), chips())
        options("Sortieren", "Titel")
        assertEquals(StartSort.TITLE, runBlocking { app.settings.settings.first().startSort })
        assertTrue(has("Nach Titel"))
    }

    /** The filter comes softly while the list makes room, and neither jumps. */
    @Test
    fun theListGlidesWhenAFilterComesAndGoes() = with(stage) {
        show()
        options("Filtern")
        option("Whiteboards").performClick()
        val tops = ArrayList<Float>()
        repeat(60) {
            frame()
            at("Ideen")?.let { tops += it.top }
        }
        val steps = tops.zipWithNext { a, b -> b - a }
        assertTrue("it moves: $tops", tops.last() - tops.first() > 40 * density)
        assertTrue("in small steps: $steps", steps.all { abs(it) < 14 * density })
        settle()
        chip("Whiteboards").performClick()
        val changes = changes { repeat(60) { frame() } }
        assertTrue("moved by drawing: $changes", changes < 25)
    }
}

private const val PHONE = "de-w412dp-h915dp-port-xhdpi"

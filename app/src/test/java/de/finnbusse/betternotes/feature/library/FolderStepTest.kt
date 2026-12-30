package de.finnbusse.betternotes.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibraryLayout
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The way from one list to the next: into a folder and back, to a tag, to the other layout, out of the search. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class FolderStepTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = LibraryStage(compose)

    /** Frame by frame until [old] is gone all at once; [new] is there from the first frame on. */
    private fun assertKeepsUntilGone(old: List<String>, new: String) = with(stage) {
        frame()
        var frames = 0
        while (has(old.first())) {
            assertTrue("the new one is there right away", has(new))
            old.forEach { assertEquals("$it stays until the list is gone", 1, count(it)) }
            frame()
            assertTrue("it goes in the end", ++frames < 100)
        }
        assertTrue("it left softly", frames > 3)
        old.forEach { assertEquals(it, 0, count(it)) }
    }

    @Test
    fun aListKeepsItsNotebooksUntilItIsGone() = with(stage) {
        show()
        last("Uni").performClick()
        assertKeepsUntilGone(listOf("Einkaufsliste", "Biologie LK", "Rezepte"), new = "Projektplan Bachelorarbeit")
        last("Analysis II").performClick()
        settle()
        // A tag leads out of the folder. What is left does not take on the filter of what comes.
        first("Klausur").performClick()
        assertKeepsUntilGone(listOf("Formelsammlung"), new = "Lineare Algebra – Zusammenfassung")
        settle()
        // At the top level it narrows the list that is there.
        first("Wichtig").performClick()
        frame()
        assertEquals("one list", 1, count("Analysis II – Vorlesung"))
        settle()
        assertTrue(has("Skript Experimentalphysik") && !has("Lineare Algebra – Zusammenfassung"))
    }

    @Test
    fun backCanBePressedBeforeTheFolderHasArrived() = with(stage) {
        show()
        last("Uni").performClick()
        repeat(3) { frame() }
        button("Zurück").performClick()
        val changes = changes {
            frame()
            // The list that comes back takes touches at once.
            opened.clear()
            tap(at("Einkaufsliste")!!.center)
            assertEquals(listOf("Einkaufsliste"), opened)
            repeat(40) { frame() }
        }
        assertTrue("moved by drawing, not by composing: $changes", changes < 15)
        assertNull(nav.folderId)
        assertFalse(has("Projektplan Bachelorarbeit"))
        assertEquals(0, says("Zurück"))
    }

    @Test
    fun aSearchThatIsOpenedAgainBeforeItWasGoneIsANewOne() = with(stage) {
        show(LibraryNavigator())
        for (frames in listOf(1, 3, 10)) {
            compose.runOnUiThread { nav.open(LibrarySection.SEARCH) }
            settle()
            compose.onNode(hasSetTextAction()).performTextInput("Ableit")
            settle()
            assertTrue(has("Ableitungen üben"))
            button("Zurück").performClick()
            repeat(frames) { frame() }
            compose.runOnUiThread { nav.open(LibrarySection.SEARCH) }
            repeat(3) { frame() }
            compose.onNode(hasSetTextAction()).assert(hasText("Ableit").not())
            settle(4)
            compose.onNode(hasSetTextAction()).assert(hasText("Ableit").not())
            assertFalse(has("Ableitungen üben"))
            // Left with back it is over, once.
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            settle()
            assertEquals(LibrarySection.HOME, nav.section)
        }
    }

    private suspend fun AppContainer.fill(count: Int) = repeat(count) {
        library.createDocument(DocumentType.NOTEBOOK, "Heft ${it + 100}", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
    }

    /** The notebooks in sight, the ones furthest up first. */
    private fun inSight(): List<String> = (100 until 160).map { "Heft $it" }
        .mapNotNull { title -> stage.at(title)?.let { title to it } }
        .filter { it.second.top in 90f..700f }.sortedWith(compareBy({ it.second.top }, { it.second.left })).map { it.first }

    private fun scrollDown() = with(stage) {
        repeat(3) {
            pull(-500f)
            settle(3)
        }
    }

    @Test
    fun aFolderAndBackLeavesTheListWhereItWas() = with(stage) {
        show { fill(60) }
        scrollDown()
        val before = inSight()
        assertNull("scrolled away from the top", at("Ideen"))
        compose.runOnUiThread { nav.openFolder(ids.uni) }
        settle()
        assertTrue(has("Projektplan Bachelorarbeit"))
        button("Zurück").performClick()
        settle()
        assertEquals(before, inSight())
    }

    @Test
    fun theOtherLayoutBeginsWhereThisOneStood() = with(stage) {
        show { fill(60) }
        scrollDown()
        val first = inSight().first()
        fun switch(to: LibraryLayout) {
            runBlocking { app.settings.update { it.copy(libraryLayout = to) } }
            settle()
        }
        switch(LibraryLayout.LIST)
        assertTrue("$first is in sight: ${inSight()}", first in inSight().take(5))
        pull(-300f)
        settle()
        val row = inSight().first()
        switch(LibraryLayout.GRID)
        assertTrue("$row is in sight: ${inSight()}", row in inSight().take(6))
    }

    @Test
    fun theSearchLeavesWithItsResultsAndTheNextOneIsEmpty() = with(stage) {
        show(LibraryNavigator(LibrarySection.SEARCH))
        compose.onNodeWithText("Titel, Text und Handschrift durchsuchen").performTextInput("Ableit")
        settle()
        assertTrue(has("Ableitungen üben"))
        button("Zurück").performClick()
        frame()
        assertTrue("the results go with the screen", has("Ableitungen üben") && has("Ableit"))
        settle()
        assertEquals(LibrarySection.HOME, nav.section)
        button("Suche").performClick()
        frame()
        assertFalse("a new search from its first frame on", has("Ableit"))
        assertTrue(has("Titel, Text und Handschrift durchsuchen"))
    }
}

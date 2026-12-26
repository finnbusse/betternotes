package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A sheet of the library and one of the editor cannot be told apart by where their title and their content stand. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w412dp-h915dp-port-mdpi")
class SheetLinesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun allSheetsHaveTheirTitleAndTheirContentAtTheSameHeight() {
        var which by mutableIntStateOf(0)
        val app = testContainer()
        compose.setContent {
            TestApp(app) {
                val content = Modifier.fillMaxWidth().height(200.dp)
                when (which) {
                    0 -> LibrarySheet("Titel", {}) { Text("Inhalt", content) }
                    1 -> LibrarySheet("Titel", {}, onBack = {}) { Text("Inhalt", content) }
                    2 -> EditorSheet({}) { SheetHeader("Titel"); Text("Inhalt", content) }
                    3 -> EditorSheet({}, glides = false) { SheetHeader("Titel", onBack = {}); Text("Inhalt", content) }
                    4 -> EditorSheet({}) { SheetHeader("Titel") { PrimaryButton("Ein ziemlich langer Knopf", {}) }; Text("Inhalt", content) }
                }
            }
        }
        fun at(text: String): Rect = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
        fun handle(): Rect = compose.onNodeWithContentDescription("Ziehpunkt").fetchSemanticsNode().boundsInRoot
        fun arrow(): Rect = compose.onNodeWithContentDescription("Zurück").fetchSemanticsNode().boundsInRoot
        val lines = List(5) {
            which = it
            compose.waitForIdle()
            (at("Titel").top - handle().bottom) to (at("Inhalt").top - handle().bottom)
        }
        val (title, content) = lines[0]
        assertTrue("$lines", content > title + 30f)
        for (line in lines) {
            assertEquals("the title in $lines", title, line.first, 1f)
            assertEquals("the content in $lines", content, line.second, 1f)
        }
        // A button in the header begins below the handle, also where it reaches under it.
        val button = compose.onNode(hasText("Ein ziemlich langer Knopf") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("$button, ${handle()}", button.left < handle().right && button.top >= handle().bottom - 0.5f)
        // The arrow stands on the same place in both, too, and the round behind it ends below the bar of the handle.
        which = 3
        compose.waitForIdle()
        val inEditor = arrow().center - at("Titel").topLeft
        assertTrue("${arrow()}", arrow().top > handle().top + 26f)
        which = 1
        compose.waitForIdle()
        val inLibrary = arrow().center - at("Titel").topLeft
        assertEquals(inLibrary.x, inEditor.x, 1f)
        assertEquals(inLibrary.y, inEditor.y, 1f)
    }
}

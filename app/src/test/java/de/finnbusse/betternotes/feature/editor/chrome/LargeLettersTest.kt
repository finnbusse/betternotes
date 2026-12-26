package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TABLET = "w1707dp-h971dp-land-hdpi"

/** Menus and options with larger letters and in another language: whole words, and tiles of one height. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-$TABLET")
class LargeLettersTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int) = compose.activity.getString(id)

    private fun show(content: @Composable () -> Unit) {
        val app = testContainer()
        compose.setContent { TestApp(app) { Box { Box(Modifier.testTag("all")) { content() } } } }
        compose.waitForIdle()
    }

    private fun words(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(results)
        return results.single()
    }

    private fun assertWhole(label: String) {
        val seen = words(compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode())
        assertFalse(label, (0 until seen.lineCount).any(seen::isLineEllipsized))
        // a second line begins with a word, not in the middle of one
        for (line in 1 until seen.lineCount) assertEquals(label, ' ', label[seen.getLineStart(line) - 1])
    }

    private val tiles = listOf(R.string.editor_menu_split, R.string.editor_menu_focus, R.string.editor_paper_title)

    private fun tiles(): List<Float> {
        show { PopoverMenu { TileRow { tiles.forEach { MenuTile(R.drawable.ms_search, text(it), onClick = {}) } } } }
        tiles.forEach { assertWhole(text(it)) }
        return tiles.map { with(compose.density) { compose.onNode(hasText(text(it)) and hasClickAction()).fetchSemanticsNode().size.height.toDp().value } }
    }

    @Test
    fun aTileIsAsHighAsEver() = tiles().forEach { assertEquals(76f, it, 0.5f) }

    @Test
    @Config(qualifiers = "en-$TABLET", fontScale = 1.3f)
    fun largeTilesInEnglish() = tiles().let { heights -> assertTrue("$heights", heights.all { it == heights.first() && it >= 76f }) }

    private fun penKinds() {
        show { ToolOptions(Tool.PEN, ToolState(), onUpdate = {}) }
        for (kind in listOf(R.string.editor_pen_fountain, R.string.editor_pen_ballpoint, R.string.editor_pen_felt, R.string.editor_pen_pencil)) assertWhole(text(kind))
    }

    @Test
    fun theKindsOfPen() {
        penKinds()
        assertEquals(344.dp, with(compose.density) { compose.onNodeWithTag("all").fetchSemanticsNode().size.width.toDp() })
    }

    @Test
    @Config(qualifiers = "en-$TABLET", fontScale = 1.3f)
    fun theKindsOfPenInLargeEnglish() = penKinds()
}

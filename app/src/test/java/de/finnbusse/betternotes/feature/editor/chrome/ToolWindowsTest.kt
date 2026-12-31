package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The windows of the pen and of the shapes: in front what one changes while writing, behind it what one sets once. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w412dp-h915dp-port-xhdpi")
class ToolWindowsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: AppContainer = testContainer()
    private var state by mutableStateOf(ToolState())
    private var setSquare by mutableStateOf(false)
    private var graphs = 0

    private fun text(id: Int, vararg values: Any) = compose.activity.getString(id, *values)

    private fun show(tool: Tool, strip: Boolean, dark: Boolean = false, adapts: Boolean = true, tiles: Boolean = true) {
        runBlocking { app.settings.update { AppSettings(adaptInk = adapts) } }
        compose.waitUntil(10_000) { app.settings.settings.value.adaptInk == adapts }
        state = state.copy(active = tool)
        compose.setContent {
            TestApp(app, dark) {
                Box(Modifier.padding(16.dp)) {
                    BnFloatingSurface(Modifier.width(344.dp).testTag("window"), shape = RoundedCornerShape(28.dp)) {
                        ToolOptions(
                            tool,
                            state,
                            onUpdate = { state = it(state) },
                            stripShown = strip,
                            setSquare = setSquare,
                            onSetSquare = if (tiles) { on -> setSquare = on } else null,
                            onAxes = if (tiles) { -> graphs++ } else null,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    private fun nodes(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes()

    private val row get() = compose.onNode(hasText(text(R.string.editor_pen_adjust)) and hasClickAction())

    private fun switch(title: Int) = compose.onNode(hasText(text(title)) and isToggleable())

    private fun swatches(): List<Rect> = nodes(hasContentDescription(text(R.string.editor_color_value, ""), substring = true)).map { it.boundsInRoot }

    private fun widths(): List<Rect> = nodes(hasContentDescription(text(R.string.editor_width_value, "1").substringBefore(" 1"), substring = true) and hasClickAction()).map { it.boundsInRoot }

    private fun lines(words: String): Int {
        val seen = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(seen)
        return seen.single().lineCount
    }

    private val isSwitch = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    private val isChoice = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    private val isSlider = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    @Test
    fun whatIsSetOnceLiesBehindOneRowThatSaysWhatIsOn() {
        show(Tool.PEN, strip = true)
        shot("window_pen")
        assertEquals("nothing to switch in front", 0, nodes(isSwitch).size)
        assertEquals("the strip has them already", 0, swatches().size + widths().size)
        val all = "${text(R.string.editor_shape_hold_short)} · Einrasten · Immer lesbar"
        assertEquals("one line says it", 1, lines(all))
        row.assert(hasText(all)).performClick()
        compose.waitForIdle()
        shot("window_pen_adjust")
        assertEquals(3, nodes(isSwitch).size)
        switch(R.string.editor_shape_hold).assertIsOn().performClick().assertIsOff()
        assertFalse(state.holdToShape)
        switch(R.string.editor_shape_snap).assertIsOn().performClick().assertIsOff()
        assertFalse(state.snapFigures)
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        compose.waitForIdle()
        row.assert(hasText("Immer lesbar"))
        state = state.copy(adaptInk = false)
        compose.waitForIdle()
        row.assert(hasText("Alles aus"))
    }

    /** It is about black and white, so it means something with a blue pen in the hand, too. */
    @Test
    fun alwaysReadableCanBeSetWithAColouredPen() {
        state = state.withPen(state.pen.copy(color = 0xFF1B4FD8.toInt()))
        show(Tool.PEN, strip = true, dark = true)
        row.performClick()
        compose.waitForIdle()
        shot("window_pen_adjust_dark")
        switch(R.string.editor_adapt).assertIsEnabled().assertIsOn().performClick().assertIsOff()
        assertFalse(state.adaptInk)
    }

    @Test
    fun whereNothingAdaptsAtAllThereIsNoSwitchThatDoesNothing() {
        show(Tool.PEN, strip = true, adapts = false)
        row.assert(hasText("${text(R.string.editor_shape_hold_short)} · Einrasten")).performClick()
        compose.waitForIdle()
        assertEquals(2, nodes(isSwitch).size)
        assertEquals(0, nodes(hasText(text(R.string.editor_adapt))).size)
    }

    /** One row for colours and widths, its first and last dot in line with what stands above. */
    private fun assertQuickRow() {
        val colours = swatches()
        val widths = widths()
        assertEquals(state.penPalette.size, colours.size)
        assertEquals(state.penWidths.size, widths.size)
        val all = colours + widths
        assertEquals("$all", 1, all.map { it.top }.distinct().size)
        val dp = compose.density.density
        assertTrue("to be hit: $all", all.all { it.width >= 38 * dp && it.height >= 48 * dp })
        val dot = 12 * dp
        assertEquals("the first dot", (16 + 20) * dp, colours.first().center.x - dot, 2f)
        assertEquals("the last", (16 + 344 - 20) * dp, widths.last().center.x + dot, 2f)
        all.sortedBy { it.left }.zipWithNext { a, b -> assertTrue("$a over $b", b.left >= a.right - 1f) }
    }

    @Test
    fun withoutTheStripThePenHasColoursAndWidthsInOneRow() {
        show(Tool.PEN, strip = false)
        shot("window_pen_no_strip")
        assertQuickRow()
        compose.onNodeWithContentDescription(text(R.string.editor_width_value, formatWidth(state.penWidths[2]))).performClick()
        assertEquals(state.penWidths[2], state.pen.width)
        compose.onNodeWithContentDescription(text(R.string.editor_color_value, colorToHex(state.penPalette[3]))).performClick()
        assertEquals(state.penPalette[3], state.pen.color)
    }

    @Test
    fun shapesHaveTwoTilesAndTheColoursAndWidthsOfThePen() {
        show(Tool.SHAPE, strip = true)
        shot("window_shapes")
        assertQuickRow()
        assertEquals("no slider", 0, nodes(isSlider).size)
        assertEquals("nothing is switched but the set square", 1, nodes(isSwitch).size)
        val square = switch(R.string.set_square).assertIsOff()
        square.performClick().assertIsOn()
        assertTrue(setSquare)
        shot("window_shapes_set_square")
        square.performClick().assertIsOff()
        compose.onNode(hasText(text(R.string.graph_axes_title))).performClick()
        assertEquals(1, graphs)
    }

    @Test
    fun oneRowAloneIsAPillLikeTheBarsBesideIt() {
        show(Tool.SHAPE, strip = true, dark = true, tiles = false)
        shot("window_shapes_alone_dark")
        val window = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        val dp = compose.activity.resources.displayMetrics.density
        assertEquals("as high as a bar", ChromeDefaults.PillHeight.value, window.height / dp, 0.6f)
        val dots = swatches() + widths()
        for (dot in dots) {
            assertEquals("in the middle", window.center.y, dot.center.y, dp)
            assertEquals("enough to touch", 48f, dot.height / dp, 0.6f)
        }
        assertEquals("the first dot has its middle where that of the round end is", window.height / 2, dots.minOf { it.center.x } - window.left, dp)
        assertEquals("and the last one", window.height / 2, window.right - dots.maxOf { it.center.x }, dp)
    }

    @Test
    fun underTheTilesTheColoursHaveTheSameRoomOnEverySide() {
        show(Tool.SHAPE, strip = true, dark = true)
        shot("window_shapes_dark")
        val window = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        val dp = compose.activity.resources.displayMetrics.density
        val dots = swatches() + widths()
        assertEquals("beside the first dot and below it", dots.minOf { it.center.x } - window.left, window.bottom - dots.maxOf { it.center.y }, 5 * dp)
    }

    /** What has a field of its own is 8 dp from the edge, so its corners of 20 run along with those of 28; what has none is 20 dp from it. */
    @Test
    fun allWindowsOfToolsKeepTheSameDistances() {
        var tool by mutableStateOf(Tool.PEN)
        var strip by mutableStateOf(true)
        compose.setContent {
            TestApp(app, dark = true) {
                Box(Modifier.padding(16.dp)) {
                    BnFloatingSurface(Modifier.width(344.dp).testTag("window"), shape = RoundedCornerShape(28.dp)) {
                        ToolOptions(tool, state, onUpdate = { state = it(state) }, stripShown = strip, onSetSquare = {}, onAxes = {}, onRoom = {})
                    }
                }
            }
        }
        val dp = compose.density.density
        for (shown in listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.LASSO, Tool.SHAPE, Tool.LASER)) for (beside in listOf(true, false)) {
            tool = shown
            strip = beside
            compose.waitForIdle()
            val name = "window_family_${shown.name.lowercase()}${if (beside) "" else "_no_strip"}"
            shot(name)
            val window = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
            val names = nodes(hasText(" pt", substring = true))
            assertEquals("$name: each slider says what it sets", nodes(isSlider).size, names.size)
            for (it in names) assertEquals("$name: the name of the slider", 20f, (it.boundsInRoot.left - window.left) / dp, 0.6f)
            val fields = nodes(hasClickAction() or isToggleable()).map { it.boundsInRoot }.filter { it.width > 250 * dp }
            for (field in fields) {
                assertEquals("$name: $field", 8f, (field.left - window.left) / dp, 0.6f)
                assertEquals("$name: $field", 8f, (window.right - field.right) / dp, 0.6f)
            }
            val choice = nodes(isChoice).map { it.boundsInRoot }.filter { it.height < 44 * dp }
            if (choice.isNotEmpty()) {
                assertEquals("$name: above the choice", 8f, (choice.minOf { it.top } - window.top) / dp, 0.6f)
                assertEquals("$name: beside it", 8f, (choice.minOf { it.left } - window.left) / dp, 0.6f)
                assertEquals("$name: and beside it", 8f, (window.right - choice.maxOf { it.right }) / dp, 0.6f)
            }
            fields.maxOfOrNull { it.bottom }?.let { last -> if (shown != Tool.SHAPE) assertEquals("$name: below", 8f, (window.bottom - last) / dp, 0.6f) }
        }
    }

    @Test
    fun withoutTheStripTheKindsOfShapeAreInTheWindow() {
        show(Tool.SHAPE, strip = false, dark = true)
        shot("window_shapes_no_strip_dark")
        for (kind in listOf(R.string.editor_shape_auto, R.string.editor_shape_line, R.string.editor_shape_triangle)) {
            assertEquals(text(kind), 1, nodes(hasText(text(kind)) and hasClickAction()).size)
        }
        assertQuickRow()
    }

    @Test
    fun aHeldColourAndTheChosenOneOpenTheirEditor() {
        show(Tool.SHAPE, strip = true)
        fun swatch(index: Int) = compose.onNodeWithContentDescription(text(R.string.editor_color_value, colorToHex(state.penPalette[index])))
        fun editorIsOpen() = nodes(hasText(text(R.string.editor_color_edit))).isNotEmpty()
        swatch(2).performTouchInput { longClick() }
        compose.waitForIdle()
        assertTrue(editorIsOpen())
        shot("window_colour")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertFalse(editorIsOpen())
        swatch(1).performClick()
        compose.waitForIdle()
        assertFalse("the first tap chooses it", editorIsOpen())
        swatch(1).performClick()
        compose.waitForIdle()
        assertTrue(editorIsOpen())
    }
}

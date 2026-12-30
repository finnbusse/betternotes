package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.InkAdaption
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The places of the editor in the whole window of a narrow phone and of a wide tablet, reached by
 * touch as somebody would reach them, and all of each in sight.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class EditorPlacesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val chrome = EditorChromeState()

    private fun named(id: Int): SemanticsMatcher {
        val name = compose.activity.getString(id)
        return (hasText(name) or hasContentDescription(name)) and hasClickAction()
    }

    private fun tap(id: Int) {
        compose.onAllNodes(named(id)).onFirst().performClick()
        compose.waitForIdle()
    }

    private fun open(tool: Tool = Tool.PEN, selection: SelectionInfo? = null) {
        val fixture = EditorFixture()
        // Settings outlive a test within a process.
        runBlocking { fixture.container.settings.update { AppSettings() } }
        val controller = fixture.controller(tool, selection)
        compose.setContent {
            TestApp(fixture.container, dark = true) {
                EditorScaffold(
                    docId = fixture.document.id,
                    controller = controller,
                    onBack = {},
                    onSwitchDocument = {},
                    chrome = chrome,
                    canvas = { modifier, padding -> PagePlaceholder(modifier, padding) },
                )
            }
        }
        compose.waitForIdle()
    }

    /** Takes the picture, once each of [ids] is there and wholly inside the window. */
    private fun sees(picture: String, vararg ids: Int) {
        val window = compose.onRoot().fetchSemanticsNode().boundsInRoot
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/place_$picture.png")
        ids.forEach { id ->
            val name = compose.activity.getString(id)
            val nodes = compose.onAllNodes(named(id)).fetchSemanticsNodes()
            assertTrue("$picture: $name", nodes.isNotEmpty())
            val whole = nodes.any { node ->
                val at = Rect(node.positionInRoot, node.size.toSize())
                at.left >= window.left && at.top >= window.top && at.right <= window.right && at.bottom <= window.bottom
            }
            assertTrue("$picture: all of $name is in sight", whole)
        }
    }

    private fun menu(size: String) {
        open()
        tap(R.string.action_more)
        sees("menu_$size", R.string.editor_menu_find, R.string.editor_menu_export, R.string.editor_read_mode, R.string.editor_pages_adjust)
        tap(R.string.editor_pages_adjust)
        sees("menu_adjust_$size", R.string.editor_paper_title, R.string.editor_menu_scroll, R.string.editor_menu_finger)
    }

    private fun pen(size: String) {
        open()
        tap(R.string.editor_tool_pen)
        sees("pen_$size", R.string.editor_pen_ballpoint, R.string.editor_pen_adjust)
        tap(R.string.editor_pen_adjust)
        sees("pen_adjust_$size", R.string.editor_shape_hold, R.string.editor_shape_snap, R.string.editor_adapt)
    }

    private fun shapes(size: String) {
        open(Tool.SHAPE)
        tap(R.string.editor_tool_shape)
        sees("shapes_$size", R.string.set_square, R.string.graph_axes_title)
    }

    private fun selection(size: String, bounds: Rect) {
        open(Tool.LASSO, SelectionInfo("p", 3, NativeEngine.KIND_STROKE, bounds, strokeColor = 0xFF1F1F1F.toInt(), strokeWidth = 1.6f, adaption = InkAdaption.AUTOMATIC))
        sees("selection_$size", R.string.editor_selection_color, R.string.action_more)
        tap(R.string.editor_selection_color)
        sees("selection_colour_$size", R.string.editor_selection_thinner, R.string.editor_selection_thicker)
    }

    @Test
    fun theMenuOnAPhone() = menu("phone")

    @Test
    @Config(qualifiers = TABLET)
    fun theMenuOnATablet() = menu("tablet")

    @Test
    fun thePenOnAPhone() = pen("phone")

    @Test
    @Config(qualifiers = TABLET)
    fun thePenOnATablet() = pen("tablet")

    @Test
    fun theShapesOnAPhone() = shapes("phone")

    @Test
    @Config(qualifiers = TABLET)
    fun theShapesOnATablet() = shapes("tablet")

    @Test
    fun theSelectionOnAPhone() = selection("phone", Rect(220f, 1000f, 900f, 1400f))

    @Test
    @Config(qualifiers = TABLET)
    fun theSelectionOnATablet() = selection("tablet", Rect(1100f, 600f, 1500f, 800f))
}

private const val PHONE = "de-w384dp-h832dp-port-xxhdpi"
private const val TABLET = "de-w1707dp-h971dp-land-hdpi"

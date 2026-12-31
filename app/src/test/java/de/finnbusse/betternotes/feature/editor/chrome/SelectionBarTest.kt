package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.feature.editor.InkAdaption
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bar of a selection: colour and width of ink behind one button, everything seldom behind "more". */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w411dp-h891dp-port-420dpi")
class SelectionBarTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: AppContainer = testContainer()
    private val felt = ArrayList<HapticFeedbackType>()
    private var info by mutableStateOf(ink())

    /** What the page answers to thinner and thicker. */
    private var goesOn = true

    private fun ink(kinds: Int = NativeEngine.KIND_STROKE, adaption: InkAdaption = InkAdaption.AUTOMATIC, image: Long = 0) =
        SelectionInfo("p", 3, kinds, Rect(200f, 900f, 700f, 1200f), singleImageId = image, strokeColor = 0xFF1F1F1F.toInt(), strokeWidth = 1.6f, adaption = adaption)

    private fun text(id: Int, vararg values: Any) = compose.activity.getString(id, *values)

    private fun named(id: Int): SemanticsMatcher = (hasText(text(id)) or hasContentDescription(text(id))) and hasClickAction()

    private fun there(id: Int) = compose.onAllNodes(named(id)).fetchSemanticsNodes().isNotEmpty()

    private fun place(id: Int) = compose.onNode(named(id)).fetchSemanticsNode().boundsInRoot

    private fun tap(id: Int) {
        compose.onNode(named(id)).performClick()
        compose.waitForIdle()
    }

    private fun show(dark: Boolean = false, adapts: Boolean = true, content: @Composable () -> Unit) {
        runBlocking { app.settings.update { AppSettings(adaptInk = adapts, hapticFeedback = true) } }
        compose.waitUntil(10_000) { app.settings.settings.value.adaptInk == adapts }
        val hand = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                felt += hapticFeedbackType
            }
        }
        compose.setContent { TestApp(app, dark) { CompositionLocalProvider(LocalHapticFeedback provides hand, content = content) } }
        compose.waitForIdle()
    }

    private fun bar(dark: Boolean = false) = show(dark) {
        val actions = SelectionActions(
            onRecolor = { info = info.copy(strokeColor = it) },
            onScaleWidth = { factor ->
                if (goesOn) info = info.copy(strokeWidth = info.strokeWidth * factor)
                goesOn
            },
            onDuplicate = {},
            onCopy = {},
            onCut = {},
            onDelete = {},
            onCrop = {},
            onMore = {},
        )
        ContextBarLayout(bounds = { info.bounds }) { SelectionBar(info, ToolState().penPalette, actions) }
    }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    private val isScroller = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)

    /** How far the row of colours can be pushed: 0 where all of it is in sight. */
    private fun hidden() = compose.onAllNodes(isScroller).fetchSemanticsNodes().single().config[SemanticsProperties.HorizontalScrollAxisRange].maxValue()

    private fun coloursAndWidths(dark: Boolean = false, name: String) {
        bar(dark)
        assertTrue("one button for both", !there(R.string.editor_selection_thinner))
        tap(R.string.editor_selection_color)
        shot(name)
    }

    @Test
    fun coloursAndWidthsStandInOneRow() {
        coloursAndWidths(name = "selection_colour_411")
        assertEquals("all of it is in sight", 0f, hidden(), 0f)
        val thinner = place(R.string.editor_selection_thinner)
        val thicker = place(R.string.editor_selection_thicker)
        assertEquals(thinner.top, thicker.top, 0f)
        assertEquals("in one line with the way back", place(R.string.action_back).center.y, thinner.center.y, 1f)
        assertTrue(place(R.string.action_back).right < thinner.left)
        assertEquals("room for a finger on each", 48f, (thicker.center.x - thinner.center.x) / compose.density.density, 0.6f)
    }

    @Test
    @Config(qualifiers = "de-w384dp-h832dp-port-450dpi")
    fun theyDoOnANarrowerPhone() {
        coloursAndWidths(dark = true, name = "selection_colour_384_dark")
        assertEquals("all of it is in sight", 0f, hidden(), 0f)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h780dp-port-480dpi")
    fun onTheNarrowestPhoneTheyStandALittleCloser() {
        coloursAndWidths(name = "selection_colour_360")
        assertEquals("all of it is in sight", 0f, hidden(), 0f)
    }

    @Test
    @Config(qualifiers = "de-w320dp-h780dp-port-480dpi")
    fun whereTheyHaveNoRoomTheyScrollAndTheWayBackStays() {
        coloursAndWidths(name = "selection_colour_320")
        assertTrue(hidden() > 0f)
        val back = place(R.string.action_back)
        compose.onNode(named(R.string.editor_selection_thicker)).performScrollTo()
        tap(R.string.editor_selection_thicker)
        assertEquals(back, place(R.string.action_back))
        assertEquals("reached by scrolling", 2f, info.strokeWidth, 0.01f)
    }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun onATablet() = coloursAndWidths(name = "selection_colour_tablet")

    @Test
    fun aStepIsFeltAndTheEndOfItOtherwise() {
        coloursAndWidths(name = "selection_colour")
        compose.onNode(named(R.string.editor_selection_thicker) and hasStateDescription(text(R.string.editor_width_value, "1,6"))).fetchSemanticsNode()
        felt.clear()
        tap(R.string.editor_selection_thicker)
        assertEquals(listOf(HapticFeedbackType.SegmentTick), felt)
        compose.onNode(named(R.string.editor_selection_thicker) and hasStateDescription(text(R.string.editor_width_value, "2,0"))).fetchSemanticsNode()
        tap(R.string.editor_selection_thinner)
        assertEquals("one back is where it was", 1.6f, info.strokeWidth, 0.001f)
        goesOn = false
        felt.clear()
        tap(R.string.editor_selection_thinner)
        assertEquals(listOf(HapticFeedbackType.Reject), felt)
        assertTrue("and nothing else happens", there(R.string.editor_selection_thinner))
    }

    @Test
    fun textHasAColourButNoWidthAndAnImageNeither() {
        info = ink(NativeEngine.KIND_TEXT)
        coloursAndWidths(name = "selection_colour_text")
        assertTrue(!there(R.string.editor_selection_thicker))
        info = ink(NativeEngine.KIND_IMAGE, InkAdaption.NONE, image = 7)
        compose.waitForIdle()
        shot("selection_image")
        assertTrue(there(R.string.editor_selection_crop) && !there(R.string.editor_selection_color))
    }

    private var graphs: Boolean = false

    private fun more(dark: Boolean = false, adapts: Boolean = true) = show(dark, adapts) {
        val actions = SelectionMoreActions(
            onToFront = {},
            onToBack = {},
            onConvertToText = {},
            onSaveSticker = {},
            onShareImage = {},
            onAdapt = { info = info.copy(adaption = if (it) InkAdaption.AUTOMATIC else InkAdaption.EXACT) },
            onGraph = if (graphs) ({}) else null,
            changesGraph = graphs,
        )
        Box { BnFloatingSurface(Modifier.width(264.dp), shape = RoundedCornerShape(28.dp)) { SelectionMoreMenu(info, actions) } }
    }

    @Test
    fun moreHasTheGraphFirstAndAlwaysReadableLast() {
        graphs = true
        more()
        shot("selection_more")
        val order = listOf(
            R.string.graph_change, R.string.editor_selection_to_text, R.string.editor_selection_share, R.string.editor_selection_sticker,
            R.string.editor_selection_front, R.string.editor_selection_back, R.string.editor_adapt_short,
        ).map { place(it).top }
        assertEquals(order.sorted(), order)
        val switch = compose.onNode(hasText(text(R.string.editor_adapt_short)) and isToggleable()).assertIsOn()
        switch.performClick().assertIsOff()
        assertEquals(InkAdaption.EXACT, info.adaption)
    }

    /** Coloured ink never changes: no switch that could not do anything. */
    @Test
    fun colouredInkHasNoSwitch() {
        info = ink(adaption = InkAdaption.NONE)
        more(dark = true)
        shot("selection_more_coloured_dark")
        assertTrue(!there(R.string.editor_adapt_short) && there(R.string.editor_selection_front))
    }

    @Test
    fun norHasAnythingWhileItIsOffInTheSettings() {
        more(adapts = false)
        assertTrue(!there(R.string.editor_adapt_short) && there(R.string.editor_selection_front))
    }
}

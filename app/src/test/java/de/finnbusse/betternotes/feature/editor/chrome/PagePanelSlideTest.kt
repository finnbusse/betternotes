package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The page panel's slide re-lays out the editor each frame but recomposes nothing per frame. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PagePanelSlideTest {
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun openingThePanelDoesNotRecomposeTheEditorOnEveryFrame() {
        val fixture = EditorFixture()
        kotlinx.coroutines.runBlocking { fixture.container.settings.update { it.copy(pagePanelExpanded = false) } }
        val chrome = EditorChromeState()
        var canvasCompositions = 0
        var endPadding = 0.dp
        val endPaddings = mutableListOf<Dp>()
        runAndroidComposeUiTest<ComponentActivity> {
            setContent {
                TestApp(fixture.container) {
                    EditorScaffold(
                        docId = fixture.document.id,
                        controller = fixture.controller(),
                        onBack = {},
                        onSwitchDocument = {},
                        onOpenInNewWindow = {},
                        chrome = chrome,
                        dockState = ToolbarDockState(ToolbarAnchor.BOTTOM),
                        canvas = { modifier, padding -> CountingCanvas(modifier, padding, { canvasCompositions++ }) { endPadding = it } },
                    )
                }
            }
            repeat(4) {
                mainClock.advanceTimeBy(500)
                waitForIdle()
            }
            val closedEnd = endPadding
            mainClock.autoAdvance = false
            val canvasBefore = canvasCompositions
            val changesBefore = recomposerChanges()
            chrome.pagePanelOpen = true
            val frames = 60
            repeat(frames) {
                mainClock.advanceTimeByFrame()
                waitForIdle()
                endPaddings += endPadding
            }
            mainClock.autoAdvance = true
            waitForIdle()
            val canvasDuring = canvasCompositions - canvasBefore
            val changesDuring = recomposerChanges() - changesBefore

            // the page still follows the panel frame by frame and ends beside it
            assertTrue("the slide took several frames: $endPaddings", endPaddings.distinct().size > 5)
            assertEquals(closedEnd + pagePanelWidth(false, 1280.dp) + ChromeDefaults.Margin, endPadding)
            // but the canvas is not recomposed per frame, nor is the rest of the editor
            assertTrue("canvas composed $canvasDuring times in $frames frames", canvasDuring <= 2)
            // (other work, such as thumbnails arriving in the panel, may compose now and then)
            assertTrue("compositions applied in $changesDuring of $frames frames", changesDuring < frames * 2 / 3)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = Devices.PHONE)
    fun backIsNotSwallowedByAPanelTheCompactWindowHides() {
        val fixture = EditorFixture()
        val chrome = EditorChromeState().apply { pagePanelOpen = true }
        var fellThrough = 0
        runAndroidComposeUiTest<ComponentActivity> {
            activity!!.onBackPressedDispatcher.addCallback { fellThrough++ }
            setContent {
                TestApp(fixture.container) {
                    EditorScaffold(
                        docId = fixture.document.id,
                        controller = fixture.controller(),
                        onBack = {},
                        onSwitchDocument = {},
                        onOpenInNewWindow = {},
                        chrome = chrome,
                    )
                }
            }
            waitForIdle()
            runOnUiThread { activity!!.onBackPressedDispatcher.onBackPressed() }
            waitForIdle()
            assertEquals("the first back reached the screen below", 1, fellThrough)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun backClosesTheShownPanel() {
        val fixture = EditorFixture()
        val chrome = EditorChromeState().apply { pagePanelOpen = true }
        var fellThrough = 0
        runAndroidComposeUiTest<ComponentActivity> {
            activity!!.onBackPressedDispatcher.addCallback { fellThrough++ }
            setContent {
                TestApp(fixture.container) {
                    EditorScaffold(
                        docId = fixture.document.id,
                        controller = fixture.controller(),
                        onBack = {},
                        onSwitchDocument = {},
                        onOpenInNewWindow = {},
                        chrome = chrome,
                    )
                }
            }
            waitForIdle()
            runOnUiThread { activity!!.onBackPressedDispatcher.onBackPressed() }
            waitForIdle()
            assertFalse(chrome.pagePanelOpen)
            assertEquals(0, fellThrough)
        }
    }

    @Test
    fun thePanelShowsOnlyOnWideWindowsOutsideFocusMode() {
        assertTrue(pagePanelShown(open = true, windowWidth = 600.dp, focusMode = false))
        assertFalse(pagePanelShown(open = true, windowWidth = 599.dp, focusMode = false))
        assertFalse(pagePanelShown(open = true, windowWidth = 1280.dp, focusMode = true))
        assertFalse(pagePanelShown(open = false, windowWidth = 1280.dp, focusMode = false))
    }

    private fun recomposerChanges(): Long = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
}

/** Stand-in canvas: counts its compositions and reports the end padding it gets while laid out. */
@androidx.compose.runtime.Composable
private fun CountingCanvas(modifier: Modifier, padding: PaddingValues, onComposed: () -> Unit, onEnd: (Dp) -> Unit) {
    SideEffect(onComposed)
    Box(
        modifier.layout { measurable, constraints ->
            onEnd(padding.calculateRightPadding(LayoutDirection.Ltr))
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        },
    )
}

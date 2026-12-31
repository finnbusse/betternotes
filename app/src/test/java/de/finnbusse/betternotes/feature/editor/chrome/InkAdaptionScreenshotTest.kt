package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.InkAdaption
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.feature.editor.TextEditInfo
import de.finnbusse.betternotes.feature.editor.TextFormat
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.SettingsPage
import de.finnbusse.betternotes.feature.settings.SettingsScreen
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The three places where the user overrules the colour of his ink: settings, pen options, selection. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-" + Devices.TABLET)
class InkAdaptionScreenshotTest {
    private val label = "Schwarz und Weiß immer lesbar"

    private fun show(container: AppContainer, dark: Boolean, content: @Composable () -> Unit, block: AndroidComposeUiTest<ComponentActivity>.() -> Unit) {
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { TestApp(container, dark, content = content) }
            settle()
            block()
        }
    }

    private fun AndroidComposeUiTest<ComponentActivity>.settle() = repeat(4) {
        mainClock.advanceTimeBy(500)
        waitForIdle()
    }

    private fun AndroidComposeUiTest<ComponentActivity>.shot(name: String) = onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    private fun setting(container: AppContainer, on: Boolean) = runBlocking {
        container.settings.update { AppSettings(adaptInk = on, stylusSeen = true) }
        while (container.settings.settings.value.adaptInk != on) Thread.sleep(5)
    }

    @Composable
    private fun Editor(fixture: EditorFixture, controller: FakeEditorController, chrome: EditorChromeState) = EditorScaffold(
        docId = fixture.document.id,
        controller = controller,
        onBack = {},
        onSwitchDocument = {},
        chrome = chrome,
        canvas = { modifier, padding -> PagePlaceholder(modifier, padding) },
    )

    private fun settings(dark: Boolean) {
        val container = testContainer()
        setting(container, true)
        show(container, dark, { SettingsScreen(LibraryNavigator(LibrarySection.SETTINGS, settingsPage = SettingsPage.PEN)) }) {
            val row = onNodeWithText(label)
            row.performScrollTo()
            // and the row after it, so the switch is not at the very edge of the picture
            onNodeWithText("Strichvorhersage").performScrollTo()
            settle()
            shot(if (dark) "adapt_settings_dark" else "adapt_settings")
            row.performClick()
            waitUntil(timeoutMillis = 10_000) { waitForIdle(); !container.settings.settings.value.adaptInk }
            settle()
            row.performClick()
            waitUntil(timeoutMillis = 10_000) { waitForIdle(); container.settings.settings.value.adaptInk }
        }
    }

    @Test
    fun settingsSwitch() = settings(dark = false)

    @Test
    fun settingsSwitchDark() = settings(dark = true)

    private fun pen(dark: Boolean) {
        val fixture = EditorFixture()
        setting(fixture.container, true)
        val controller = fixture.controller(Tool.PEN)
        controller.updateTools { ToolState(active = Tool.PEN).withPen(PenConfig(0xFF1F1F1F.toInt(), 1.6f)) }
        val state = EditorChromeState().apply { popover = ChromePopover.ToolOptions(Tool.PEN) }
        show(fixture.container, dark, { Editor(fixture, controller, state) }) {
            onNode(hasText("Stift anpassen") and hasClickAction()).assert(hasText("Immer lesbar", substring = true)).performClick()
            settle()
            val row = onNode(hasText(label) and isToggleable())
            row.assertIsOn()
            shot(if (dark) "adapt_pen_dark" else "adapt_pen")
            row.performClick()
            settle()
            row.assertIsOff()
            assertFalse(controller.toolState.value.adaptInk)
            // it is about black and white: with coloured ink in the pen it can be set just as well
            controller.updateTools { it.withPen(PenConfig(0xFF1B4FD8.toInt(), 1.6f)) }
            settle()
            row.assertIsEnabled().performClick()
            settle()
            assertTrue(controller.toolState.value.adaptInk)
            // switched off for everything there is nothing to set; the screen is told by another thread, in its own time
            setting(fixture.container, false)
            waitUntil(timeoutMillis = 10_000) { waitForIdle(); onAllNodes(hasText(label) and isToggleable()).fetchSemanticsNodes().isEmpty() }
        }
    }

    @Test
    fun penOptions() = pen(dark = false)

    @Test
    fun penOptionsDark() = pen(dark = true)

    private fun selection(dark: Boolean, bounds: Rect = Rect(430f, 330f, 760f, 470f), name: String = "") {
        val fixture = EditorFixture()
        setting(fixture.container, true)
        for (adaption in InkAdaption.entries) {
            val info = SelectionInfo("p", 3, NativeEngine.KIND_STROKE, bounds, strokeColor = 0xFF1F1F1F.toInt(), adaption = adaption)
            show(fixture.container, dark, { Editor(fixture, fixture.controller(Tool.LASSO, info), EditorChromeState()) }) {
                onAllNodesWithContentDescription("Mehr").onLast().performClick()
                settle()
                val toggle = onNode(hasText("Immer lesbar") and isToggleable())
                when (adaption) {
                    InkAdaption.AUTOMATIC -> toggle.assertIsEnabled().assertIsOn()
                    InkAdaption.EXACT -> toggle.assertIsEnabled().assertIsOff()
                    // Coloured ink never changes: no switch that could not do anything.
                    InkAdaption.NONE -> toggle.assertDoesNotExist()
                }
                shot("adapt_selection_${adaption.name.lowercase()}$name" + if (dark) "_dark" else "")
            }
        }
    }

    @Test
    fun selectionMenu() = selection(dark = false)

    @Test
    fun selectionMenuDark() = selection(dark = true)

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun selectionMenuOnAPhone() = selection(dark = false, Rect(200f, 700f, 760f, 900f), "_phone")

    private fun text(name: String, dark: Boolean, bounds: Rect, anchor: Rect, pageText: Boolean) {
        val fixture = EditorFixture()
        setting(fixture.container, true)
        for (adaption in InkAdaption.entries) {
            val state = EditorChromeState().apply { popover = ChromePopover.TextMenu(TextMenuKind.COLOR, anchor) }
            val formats = ArrayList<TextFormat>()
            val info = TextEditInfo("p", 1, bounds, pageText = pageText, adaption = adaption, color = if (adaption == InkAdaption.NONE) 0xFFD9483B.toInt() else 0xFF1F1F1F.toInt())
            val controller = object : FakeEditorController(fixture.document, fixture.pages, tool = Tool.TEXT, textEdit = info) {
                override fun applyTextFormat(format: TextFormat) { formats += format }
            }
            show(fixture.container, dark, { Editor(fixture, controller, state) }) {
                val row = onNode(hasText(label) and isToggleable())
                shot("adapt_text_${adaption.name.lowercase()}_$name")
                when (adaption) {
                    InkAdaption.AUTOMATIC -> row.assertIsOn().performClick()
                    InkAdaption.EXACT -> row.assertIsOff().performClick()
                    InkAdaption.NONE -> row.assertIsNotEnabled()
                }
                settle()
                assertEquals(if (adaption == InkAdaption.NONE) emptyList() else listOf(TextFormat.Adapt(adaption == InkAdaption.EXACT)), formats)
            }
        }
    }

    @Test
    fun textColourMenu() = text("light", false, Rect(420f, 380f, 820f, 460f), Rect(560f, 312f, 604f, 356f), pageText = false)

    @Test
    fun textColourMenuDark() = text("dark", true, Rect(120f, 160f, 1100f, 1500f), Rect(560f, 312f, 604f, 356f), pageText = true)

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun textColourMenuOnAPhone() = text("phone", false, Rect(100f, 700f, 700f, 900f), Rect(500f, 560f, 588f, 648f), pageText = false)
}

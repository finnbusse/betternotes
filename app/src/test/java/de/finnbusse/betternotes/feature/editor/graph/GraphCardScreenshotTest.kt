package de.finnbusse.betternotes.feature.editor.graph

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.EditorFixture
import de.finnbusse.betternotes.feature.editor.chrome.PagePlaceholder
import de.finnbusse.betternotes.feature.editor.chrome.SwitchRow
import de.finnbusse.betternotes.feature.editor.chrome.ToolbarDockState
import de.finnbusse.betternotes.feature.editor.chrome.rows.AxesRow
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The size of a sheet with eight cards, each card where it stands on the sheet of the design. */
private const val SHEET = "de-w1560dp-h902dp-land-xhdpi"
private const val SHEET_ENGLISH = "en-w1560dp-h902dp-land-xhdpi"

private class Shown(val title: String, val card: GraphCardState)

private fun state(dark: Boolean, session: GraphSession = session(dark), build: GraphCardState.() -> Unit): GraphCardState = GraphCardState(session).apply(build)

private fun session(dark: Boolean) = testSession(if (dark) PaperColors.INK else PaperColors.WHITE)

private val GraphCardState.f get() = session.lines.first() as GraphLine.Function

/** The eight states of the sheet, made by pressing keys. */
private fun states(dark: Boolean): List<Shown> = listOf(
    Shown("Leer", state(dark) {}),
    Shown("Offene Klammern schließen sich blass von selbst", state(dark) { session.press("3 ( 2 ( x + 1") }),
    Shown("Im Exponenten", state(dark) { session.press("e xⁿ − 0 , 5 x") }),
    Shown("Etwas fehlt", state(dark) { session.press("x² − · 3") }),
    Shown("Zwei Funktionen", state(dark) { session.press("x² − 3").apply { addFunction() }.press("0 , 5 x + 1") }),
    Shown("Ableitung", state(dark) { session.press("x² − 3").addDerivative(f) }),
    Shown("Tangente", state(dark) { session.press("x² − 3").apply { addTangent(f) }.press("⌫ 1") }),
    Shown(
        "Einheiten",
        state(dark) {
            session.press("x² − 3").setUnits(TickUnit.ONE, TickUnit(2.0))
            openUnits()
        },
    ),
)

/** What else the slot and the lines can show. */
private fun moreStates(dark: Boolean): List<Shown> = listOf(
    Shown("Farben", state(dark) { session.press("x² − 3"); openColors(f) }),
    Shown("Außerhalb", state(dark) { session.press("x² + 9") }),
    Shown("Keine Werte", state(dark) { session.press("ln − x² − 1") }),
    Shown("Alle Zeichen", state(dark) { session.press("√ x + 1 ) − | x ) · sin 2 π x ) / e xⁿ x² + 1") }),
    Shown("Keine Tangente", state(dark) { session.press("ln x").apply { addTangent(f) }.press("⌫ − 1") }),
    Shown("Lange Formel, gerundete Tangente", state(dark) { session.press("sin x ) + cos 2 x ) · x xⁿ 3 xⁿ − 2 , 7 5").apply { addTangent(f) }.press("⌫ 1") }),
    Shown("Einheit nicht lesbar", state(dark, testSession(if (dark) PaperColors.INK else PaperColors.WHITE, drawn = 1, unitY = null)) { session.press("x²") }),
    Shown("Einheiten der y-Achse, andere Reihe", state(dark) { session.press("x² − 3").setUnits(TickUnit.PI_UNIT, TickUnit(50.0)); openUnits() }),
)

@Composable
private fun Sheet(cards: List<Shown>) {
    Box(Modifier.fillMaxSize()) {
        cards.forEachIndexed { i, shown ->
            val x = (24 + i % 4 * 384).dp
            val bottom: Dp = if (i < 4) 384.dp else 854.dp
            Box(Modifier.absoluteOffset(x, 0.dp).width(360.dp).height(bottom), Alignment.BottomStart) {
                GraphCard(shown.card, GraphCardPlace(360.dp, 46.dp, 0.dp, 0.dp, 454.dp), {}, {})
            }
            Text(shown.title, Modifier.absoluteOffset(x + 16.dp, bottom + 14.dp).width(340.dp), style = MaterialTheme.typography.titleSmallEmphasized)
        }
    }
}

/** Pictures of the card, beside those of the design at the same size. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GraphCardScreenshotTest {
    private fun shot(
        name: String,
        dark: Boolean = false,
        container: AppContainer = testContainer(),
        act: AndroidComposeUiTest<ComponentActivity>.() -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { TestApp(container, dark, content = content) }
            repeat(3) {
                mainClock.advanceTimeBy(500)
                waitForIdle()
            }
            act()
            onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
        }
    }

    @Test
    @Config(qualifiers = SHEET)
    fun allStatesLight() = states(false).let { cards -> shot("graph_card_de") { Sheet(cards) } }

    @Test
    @Config(qualifiers = SHEET)
    fun allStatesDark() = states(true).let { cards -> shot("graph_card_de_dark", dark = true) { Sheet(cards) } }

    @Test
    @Config(qualifiers = SHEET)
    fun moreStatesLight() = moreStates(false).let { cards -> shot("graph_card_de_more") { Sheet(cards) } }

    @Test
    @Config(qualifiers = SHEET)
    fun moreStatesDark() = moreStates(true).let { cards -> shot("graph_card_de_more_dark", dark = true) { Sheet(cards) } }

    @Test
    @Config(qualifiers = SHEET_ENGLISH)
    fun allStatesEnglish() = states(false).let { cards -> shot("graph_card_en") { Sheet(cards) } }

    @Test
    @Config(qualifiers = SHEET)
    fun largeType() {
        for ((name, scale) in listOf("graph_card_de_large" to 1.3f, "graph_card_de_largest" to 2f)) {
            val cards = states(false)
            shot(name) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) { Sheet(cards) }
            }
        }
    }

    @Test
    @Config(qualifiers = "de-w400dp-h400dp-xhdpi")
    fun aHeldBracket() {
        val card = state(false) { session.press("2") }
        shot(
            "graph_card_de_held",
            act = {
                mainClock.autoAdvance = false
                onNodeWithContentDescription("Klammer auf").performTouchInput { down(center) }
                mainClock.advanceTimeBy(800)
            },
        ) {
            Box(Modifier.fillMaxSize().padding(20.dp), Alignment.BottomCenter) { GraphCard(card, GraphCardPlace(360.dp, 46.dp, 0.dp, 0.dp, 454.dp), {}, {}) }
        }
    }

    /** The card in the editor, where the scaffold will lay it. */
    private fun editor(name: String, card: GraphCardState, dark: Boolean, anchor: ToolbarAnchor, place: (DpSize) -> GraphCardPlace, size: DpSize) {
        val fixture = EditorFixture()
        shot(name, dark, fixture.container) {
            EditorScaffold(
                docId = fixture.document.id,
                controller = fixture.controller(),
                onBack = {},
                onSwitchDocument = {},
                onOpenInNewWindow = {},
                chrome = EditorChromeState(),
                dockState = ToolbarDockState(anchor),
                canvas = { modifier, padding -> PagePlaceholder(modifier, padding) },
            )
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) { GraphCardHost(card, place(size), {}, {}) }
        }
    }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun onATablet() {
        for ((name, dark) in listOf("graph_card_de_tablet" to false, "graph_card_de_tablet_dark" to true)) {
            editor(
                name,
                state(dark) { session.press("x² − 3").apply { addFunction() }.press("0 , 5 x + 1") },
                dark,
                ToolbarAnchor.BOTTOM,
                { GraphCardPlace.of(it, compact = false, low = false, ToolbarAnchor.BOTTOM, top = 80.dp, dock = 64.dp) },
                DpSize(1280.dp, 800.dp),
            )
        }
    }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun besideAToolbarAtTheEnd() = editor(
        "graph_card_de_tablet_end",
        state(false) { session.press("x² − 3") },
        false,
        ToolbarAnchor.END,
        { GraphCardPlace.of(it, compact = false, low = false, ToolbarAnchor.END, top = 80.dp, dock = 0.dp) },
        DpSize(1280.dp, 800.dp),
    )

    @Test
    @Config(qualifiers = "de-" + Devices.PHONE)
    fun onAPhone() {
        for ((name, dark) in listOf("graph_card_de_phone" to false, "graph_card_de_phone_dark" to true)) {
            val card = state(dark) { session.press("x² − 3") }
            shot(name, dark) {
                Box(Modifier.fillMaxSize()) {
                    GraphCardHost(card, GraphCardPlace.of(DpSize(412.dp, 915.dp), compact = true, low = false, ToolbarAnchor.BOTTOM, top = 72.dp, dock = 64.dp), {}, {})
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "de-w320dp-h568dp-xhdpi")
    fun onASmallPhone() {
        val card = state(false) { session.press("sin x ) + 0 , 5 x²") }
        shot("graph_card_de_phone_small") {
            Box(Modifier.fillMaxSize()) {
                GraphCardHost(card, GraphCardPlace.of(DpSize(320.dp, 568.dp), compact = true, low = false, ToolbarAnchor.BOTTOM, top = 72.dp, dock = 64.dp), {}, {})
            }
        }
    }

    @Test
    @Config(qualifiers = "de-w915dp-h412dp-land-xhdpi")
    fun onAPhoneLyingDown() {
        val card = state(false) { session.press("x² − 3").apply { addFunction() }.press("0 , 5 x + 1") }
        shot("graph_card_de_phone_lying") {
            Box(Modifier.fillMaxSize()) {
                GraphCardHost(card, GraphCardPlace.of(DpSize(915.dp, 412.dp), compact = false, low = true, ToolbarAnchor.BOTTOM, top = 80.dp, dock = 64.dp), {}, {})
            }
        }
    }

    @Test
    @Config(qualifiers = "de-w384dp-h282dp-xhdpi")
    fun theRowInTheOptionsOfTheShapes() {
        for ((name, dark) in listOf("graph_axes_row_de" to false, "graph_axes_row_de_dark" to true)) {
            shot(name, dark) {
                Box(Modifier.fillMaxSize().padding(20.dp)) {
                    BnFloatingSurface(Modifier.width(344.dp), ChromeDefaults.PopoverShape) {
                        Column(Modifier.padding(20.dp)) {
                            SwitchRow("Geodreieck", checked = true, onCheckedChange = {}, supporting = "Maßstabsgetreu, führt den Stift", icon = R.drawable.ms_shapes)
                            Box(Modifier.height(16.dp))
                            AxesRow({})
                            Box(Modifier.height(16.dp))
                            SwitchRow("Automatisch anpassen", checked = false, onCheckedChange = {}, supporting = "Schwarz und Weiß immer lesbar", icon = R.drawable.ms_contrast)
                        }
                    }
                }
            }
        }
    }
}

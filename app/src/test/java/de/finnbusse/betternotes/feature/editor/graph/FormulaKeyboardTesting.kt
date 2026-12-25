package de.finnbusse.betternotes.feature.editor.graph

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.Dispatchers

/** The window of the owner: a tablet lying down, with the bar of the system at its lower edge. */
internal const val WINDOW = "de-w1707dp-h971dp-land-hdpi"
internal const val TABLET = "de-w1280dp-h800dp-land-xhdpi"
internal const val UPRIGHT = "de-w1067dp-h1610dp-port-hdpi"
internal const val PHONE = "de-w412dp-h915dp-port-xxhdpi"
internal const val PHONE_LYING = "de-w915dp-h412dp-land-xxhdpi"

/** The formula keyboard alone in a window, with nothing behind it. */
@OptIn(ExperimentalTestApi::class)
internal class KeyboardOnTable(
    val ui: AndroidComposeUiTest<ComponentActivity>,
    first: GraphSession?,
    val state: FormulaKeyboardState = FormulaKeyboardState(Dispatchers.Unconfined),
) {
    var session by mutableStateOf(first)
    var done = 0
    var cancelled = 0
    var pen = PenNear.AWAY
    var rejectsPalms = true
    var hasRealKeyboard by mutableStateOf(false)

    @Composable
    fun Content(inset: Dp = 0.dp) = FormulaKeyboard(
        session, { done++ }, { cancelled++ }, state = state, pen = { pen }, rejectsPalms = { rejectsPalms }, inset = inset, hasRealKeyboard = hasRealKeyboard,
    )

    /** Lets everything come to rest. */
    fun rest() = repeat(3) {
        ui.mainClock.advanceTimeBy(600)
        ui.waitForIdle()
    }

    fun node(name: String): SemanticsNodeInteraction = ui.onNodeWithContentDescription(name)

    /** With a clock that stands still: what follows is seen frame by frame. */
    fun touch(name: String, act: TouchInjectionScope.() -> Unit) = node(name).performTouchInput(act)

    /** A finger at ([x], [y]) dp of the window. */
    fun window(act: TouchInjectionScope.(at: (Float, Float) -> Offset) -> Unit) =
        ui.onRoot().performTouchInput { act { x, y -> Offset(x * density, y * density) } }

    fun key(event: KeyEvent): Boolean = ui.runOnUiThread { state.onKey(event) }
}

@OptIn(ExperimentalTestApi::class)
internal fun withKeyboard(
    session: GraphSession? = testSession(PaperColors.INK),
    dark: Boolean = true,
    inset: Dp = 0.dp,
    typeScale: Float = 1f,
    hasRealKeyboard: Boolean = false,
    container: AppContainer = testContainer(),
    act: KeyboardOnTable.() -> Unit,
) = runAndroidComposeUiTest<ComponentActivity> {
    val table = KeyboardOnTable(this, session)
    table.hasRealKeyboard = hasRealKeyboard
    setContent {
        TestApp(container, dark) {
            OfTheOwner(dark) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, typeScale)) { table.Content(inset) }
            }
        }
    }
    table.rest()
    table.act()
}

/** The accent the wallpaper of the owner gives his dark theme. */
@Composable
private fun OfTheOwner(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    MaterialTheme(if (dark) scheme.copy(primary = Color(0xFFCAD6FF), onPrimary = Color(0xFF152147)) else scheme, MaterialTheme.motionScheme, MaterialTheme.shapes, MaterialTheme.typography, content)
}

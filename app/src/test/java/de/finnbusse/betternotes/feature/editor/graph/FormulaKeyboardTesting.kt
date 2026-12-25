package de.finnbusse.betternotes.feature.editor.graph

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** The window of the owner: a tablet lying down, with the bar of the system at its lower edge. */
internal const val WINDOW = "de-w1707dp-h971dp-land-hdpi"
internal const val TABLET = "de-w1280dp-h800dp-land-xhdpi"
internal const val UPRIGHT = "de-w1067dp-h1610dp-port-hdpi"
internal const val PHONE = "de-w412dp-h915dp-port-xxhdpi"
internal const val PHONE_LYING = "de-w915dp-h412dp-land-xxhdpi"

/** What a screen reader calls the keys, in German. */
private val SPOKEN = mapOf(
    "x²" to "x Quadrat", "xⁿ" to "x hoch", "√" to "Wurzel", "(" to "Klammer auf", ")" to "Klammer zu", "|" to "Betrag",
    "sin" to "Sinus", "cos" to "Kosinus", "tan" to "Tangens", "ln" to "natürlicher Logarithmus", "π" to "Pi", "," to "Komma", "⌫" to "Löschen",
    "+" to "plus", "−" to "minus", "·" to "mal", "/" to "geteilt durch", "‹|›" to "Cursor nach rechts",
) + "abckmnpqt".associate { it.toString() to "Buchstabe $it" }

private val HasPlace = SemanticsMatcher("has a place") { it.layoutInfo.isPlaced }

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
    var inset by mutableStateOf(0.dp)

    /** A window smaller than the one of the test, at its upper left corner. */
    var window by mutableStateOf<DpSize?>(null)
    var typeScale by mutableStateOf(1f)

    /** How long a finger has to be held for the system, in ms. */
    var longPressMs by mutableStateOf(400L)
    val felt = ArrayList<HapticFeedbackType>()
    lateinit var inputs: InputModeManager

    /** The editor around it hands over the keys of a real keyboard, before anything else gets them. */
    @Composable
    fun Content() {
        val haptics = remember {
            object : HapticFeedback {
                override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                    felt += hapticFeedbackType
                }
            }
        }
        inputs = LocalInputModeManager.current
        val touches = LocalViewConfiguration.current
        val held = remember(touches, longPressMs) {
            object : ViewConfiguration by touches {
                override val longPressTimeoutMillis = longPressMs
            }
        }
        CompositionLocalProvider(LocalHapticFeedback provides haptics, LocalViewConfiguration provides held) {
            Box(Modifier.fillMaxSize().onPreviewKeyEvent(state::onKey).focusable()) {
                Box(window?.let { Modifier.size(it) } ?: Modifier.fillMaxSize()) {
                    FormulaKeyboard(
                        session, { done++ }, { cancelled++ },
                        state = state, pen = { pen }, rejectsPalms = { rejectsPalms }, inset = inset, hasRealKeyboard = hasRealKeyboard,
                    )
                }
            }
        }
    }

    /** Lets everything come to rest. */
    fun rest() = repeat(3) {
        ui.mainClock.advanceTimeBy(600)
        ui.waitForIdle()
    }

    /**
     * A key, a chip or a line. Keys by what they show, everything else by what a screen reader calls it.
     * What has no place is not found by one, so it is not there here either.
     */
    fun node(name: String): SemanticsNodeInteraction = ui.onNode(hasContentDescription(SPOKEN[name] ?: name) and HasPlace)
    fun bounds(name: String): Rect = node(name).fetchSemanticsNode().boundsInRoot

    /** With a clock that stands still: what follows is seen frame by frame. */
    fun touch(name: String, act: TouchInjectionScope.() -> Unit) = node(name).performTouchInput(act)

    /** Presses keys one after the other, as a finger does. */
    fun tap(names: String) = names.split(' ').forEach { name ->
        touch(name) {
            down(center)
            up()
        }
        ui.waitForIdle()
    }

    fun tapOn(name: String) {
        touch(name) {
            down(center)
            advanceEventTime(40)
            up()
        }
        rest()
    }

    /** A finger at places of the window in dp. */
    fun window(act: TouchInjectionScope.(at: (Float, Float) -> Offset) -> Unit) =
        ui.onRoot().performTouchInput { act { x, y -> Offset(x * density, y * density) } }

    /** A contact as the glass reports it, [wide] mm across: down at [from], [ms] later up at [to]. */
    fun contact(from: Offset, wide: Float, to: Offset = from, ms: Long = 60) {
        val began = SystemClock.uptimeMillis()
        fun send(action: Int, at: Offset, after: Long) = ui.runOnUiThread {
            val root = ui.activity!!.window.decorView
            val coords = MotionEvent.PointerCoords().apply {
                x = at.x
                y = at.y
                pressure = 1f
                touchMajor = wide * root.resources.displayMetrics.xdpi / 25.4f
                touchMinor = touchMajor
            }
            val finger = MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_FINGER }
            val event = MotionEvent.obtain(began, began + after, action, 1, arrayOf(finger), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            root.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, from, 0)
        for (part in 1..4) if (to != from) send(MotionEvent.ACTION_MOVE, from + (to - from) * (part / 4f), ms * part / 5)
        send(MotionEvent.ACTION_UP, to, ms)
        ui.waitForIdle()
    }

    fun keys(act: KeyInjectionScope.() -> Unit) {
        ui.onRoot().performKeyInput(act)
        ui.waitForIdle()
    }

    /** A key of a real keyboard as the window gets it, the [repeat]th time while it is held; it writes [char]. True when it was taken. */
    fun type(code: Int, char: Int = 0, repeat: Int = 0, meta: Int = 0): Boolean {
        fun send(action: Int, repeat: Int) = ui.runOnUiThread {
            ui.activity!!.window.decorView.dispatchKeyEvent(
                object : KeyEvent(0L, 0L, action, code, repeat, meta) {
                    override fun getUnicodeChar() = char
                    override fun getUnicodeChar(metaState: Int) = char
                },
            )
        }
        return send(KeyEvent.ACTION_DOWN, repeat).also {
            send(KeyEvent.ACTION_UP, 0)
            ui.waitForIdle()
        }
    }

    /** Types [text] on a keyboard with a German layout, where ^ is an accent that waits. Returns what nobody has taken. */
    fun typed(text: String): String = text.filterNot { char ->
        val code = when (char) {
            in 'a'..'z' -> KeyEvent.KEYCODE_A + (char - 'a')
            in '0'..'9' -> KeyEvent.KEYCODE_0 + (char - '0')
            ' ' -> KeyEvent.KEYCODE_SPACE
            else -> KeyEvent.KEYCODE_UNKNOWN
        }
        // the third sign of a key
        val meta = if (char in "²³|") KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON else 0
        type(code, if (char == '^') KeyCharacterMap.COMBINING_ACCENT or 'ˆ'.code else char.code, meta = meta)
    }

    fun form(): KeyboardForm = with(ui.density) {
        val size = ui.onRoot().fetchSemanticsNode().size
        val all = window ?: DpSize(size.width.toDp(), size.height.toDp())
        KeyboardForm(all.width, all.height, inset, typeScale, hasKeys = !hasRealKeyboard || state.wantsKeys)
    }

    /** The line with the cursor, as it is seen. */
    val line: String get() = seen(session!!.current.typed!!)

    /** The editor opens or closes it while the clock stands still. */
    fun show(session: GraphSession?) = ui.runOnUiThread {
        this.session = session
        Snapshot.sendApplyNotifications()
    }

    fun frame(count: Int = 1) = repeat(count) { ui.mainClock.advanceTimeByFrame() }

    /** How many scopes were composed while [act] ran; the clock stands still before and after it. */
    fun composed(act: () -> Unit): Long {
        fun changes() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
        val before = changes()
        act()
        return changes() - before
    }
}

/**
 * @param window a smaller window than the one of the test
 * @param motion 0 as with "animations removed"
 */
@OptIn(ExperimentalTestApi::class)
internal fun withKeyboard(
    session: GraphSession? = testSession(PaperColors.INK),
    dark: Boolean = true,
    inset: Dp = 0.dp,
    typeScale: Float = 1f,
    hasRealKeyboard: Boolean = false,
    window: DpSize? = null,
    motion: Float = 1f,
    container: AppContainer = testContainer(),
    act: KeyboardOnTable.() -> Unit,
) {
    runBlocking { container.settings.update { it.copy(hapticFeedback = true) } }
    val scale = if (motion == 1f) EmptyCoroutineContext else object : MotionDurationScale {
        override val scaleFactor = motion
    }
    runAndroidComposeUiTest<ComponentActivity>(effectContext = scale) {
        val table = KeyboardOnTable(this, session)
        table.hasRealKeyboard = hasRealKeyboard
        table.inset = inset
        table.window = window
        table.typeScale = typeScale
        setContent {
            TestApp(container, dark) {
                OfTheOwner(dark) {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, table.typeScale)) { table.Content() }
                }
            }
        }
        table.rest()
        table.act()
    }
}

/** The accent the wallpaper of the owner gives his dark theme. */
@Composable
private fun OfTheOwner(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    MaterialTheme(if (dark) scheme.copy(primary = Color(0xFFCAD6FF), onPrimary = Color(0xFF152147)) else scheme, MaterialTheme.motionScheme, MaterialTheme.shapes, MaterialTheme.typography, content)
}

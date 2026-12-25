package de.finnbusse.betternotes.feature.editor.graph

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.testing.Compositions
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val EDITOR = "editor"

/** What a screen reader calls the keys, in English. */
private val NAMES = mapOf(
    "x²" to "x squared", "xⁿ" to "x to the power", "√" to "root", "(" to "open bracket", ")" to "close bracket", "|" to "open bracket",
    "sin" to "sine", "cos" to "cosine", "tan" to "tangent", "ln" to "natural logarithm", "π" to "pi", "," to "decimal point", "⌫" to "delete",
    "+" to "plus", "−" to "minus", "·" to "times", "/" to "divided by",
)

/** The real card with its real keys, pressed where a finger would press them. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class GraphCardTest {
    private val felt = ArrayList<HapticFeedbackType>()
    private var card: GraphCardState? by mutableStateOf(GraphCardState(testSession()))
    private val session get() = card!!.session
    private val f get() = session.lines.first() as GraphLine.Function
    private var inserted = 0
    private var cancelled = 0

    private val place = GraphCardPlace.of(DpSize(1280.dp, 800.dp), compact = false, low = false, ToolbarAnchor.BOTTOM, top = 80.dp, dock = 64.dp)

    private fun onCard(place: GraphCardPlace = this.place, fontScale: Float = 1f, block: AndroidComposeUiTest<ComponentActivity>.() -> Unit) {
        val container = testContainer()
        runBlocking { container.settings.update { it.copy(hapticFeedback = true) } }
        val haptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                felt += hapticFeedbackType
            }
        }
        runAndroidComposeUiTest<ComponentActivity> {
            setContent {
                TestApp(container) {
                    CompositionLocalProvider(
                        LocalHapticFeedback provides haptics,
                        LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    ) {
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        Box(
                            Modifier.fillMaxSize().testTag(EDITOR).focusRequester(focus).focusable()
                                .onPreviewKeyEvent { event -> card?.onKey(event, { inserted++ }, { cancelled++ }) == true },
                        ) {
                            GraphCardHost(card, place, { inserted++ }, { cancelled++ })
                        }
                    }
                }
            }
            waitForIdle()
            block()
        }
    }

    private fun AndroidComposeUiTest<ComponentActivity>.key(name: String): SemanticsNodeInteraction = onNodeWithContentDescription(NAMES[name] ?: name)

    private fun AndroidComposeUiTest<ComponentActivity>.press(keys: String) {
        for (name in keys.split(' ')) if (name == "|") key(name).performTouchInput { longClick() } else key(name).performClick()
    }

    private fun AndroidComposeUiTest<ComponentActivity>.bounds(name: String): Rect = key(name).fetchSemanticsNode().boundsInRoot

    @Test
    fun pressedKeysWriteTheTable() = onCard {
        for ((keys, formula) in KEY_TABLE) {
            press(keys)
            waitForIdle()
            assertEquals(keys, formula, seen(f.formula))
            assertEquals(keys, LineState.Valid, f.state)
            key("⌫").performTouchInput { longClick() }
            waitForIdle()
            assertTrue("holding the delete key empties the line", f.formula.isEmpty)
        }
        assertEquals(KEY_TABLE.size + 1, felt.count { it == HapticFeedbackType.LongPress })
        assertEquals(KEY_TABLE.sumOf { (keys, _) -> keys.split(' ').count { it != "|" } }, felt.count { it == HapticFeedbackType.SegmentTick })
    }

    @Test
    fun aHeldBracketShowsWhatItBecomes() = onCard {
        key("(").performTouchInput { down(center) }
        mainClock.advanceTimeBy(300)
        onNodeWithText("|x|", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(f.formula.isEmpty)
        mainClock.advanceTimeBy(400)
        waitForIdle()
        assertEquals("||", seen(f.formula))
        assertEquals(listOf(HapticFeedbackType.LongPress), felt)
        key("(").performTouchInput { up() }
        waitForIdle()
        assertEquals("letting go writes nothing more", "||", seen(f.formula))
        press("x )")
        assertEquals("|x|", seen(f.formula))
        assertNull("it closes the bar", f.formula.signs.firstOrNull { it == Sign.Close(bar = false) })
    }

    @Test
    fun keysPressedAcrossEachOtherBothCount() = onCard {
        val first = bounds("7").center
        val second = bounds("8").center
        onRoot().performTouchInput {
            down(0, first)
            down(1, second)
            up(0)
            up(1)
        }
        waitForIdle()
        assertEquals("78", seen(f.formula))
    }

    @Test
    fun keysNeverMoveWhileTheCardGrows() = onCard {
        press("x²")
        waitForIdle()
        val names = listOf("x", "7", "/", "e", "⌫", "+")
        val before = names.map { bounds(it) }
        val line = onNodeWithContentDescription("f of x equals x squared").fetchSemanticsNode().boundsInRoot
        mainClock.autoAdvance = false
        onNodeWithContentDescription("Add g of x").performClick()
        var typed = ""
        repeat(40) { frame ->
            mainClock.advanceTimeByFrame()
            assertEquals("frame $frame", before, names.map { bounds(it) })
            // he types on while it grows
            if (frame % 8 == 4) {
                key("7").performTouchInput {
                    down(center)
                    up()
                }
                typed += "7"
            }
        }
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(before, names.map { bounds(it) })
        assertEquals(typed, seen((session.lines[1] as GraphLine.Function).formula))
        assertEquals("the line above rises by one line", line.top - 48f, onNodeWithContentDescription("f of x equals x squared").fetchSemanticsNode().boundsInRoot.top, 0.5f)
    }

    @Test
    fun aKeyComposesOnlyWhatChanges() = onCard {
        press("x² − 0 ,")
        waitForIdle()
        val scope = "feature.editor.graph"
        val before = GraphKey.entries.map { session.can(it) }
        val one = Compositions.during {
            press("3")
            waitForIdle()
        }
        assertEquals(one.toString(), 1, one.of("$scope.Line"))
        assertEquals(one.toString(), 1, one.of("$scope.FormulaLine"))
        for (still in listOf("GraphCard", "GraphKeypad", "Lines", "Units", "Actions", "Label", "Dot", "Chip")) assertEquals("$still\n$one", 0, one.of("$scope.$still"))
        val changed = GraphKey.entries.map { session.can(it) }.zip(before).count { (now, was) -> now != was }
        assertEquals("keys that begin or cease to have an effect: $one", changed, one.of("$scope.Key"))
        // a second one, of which no key changes
        val two = Compositions.during {
            press("3")
            waitForIdle()
        }
        assertEquals(two.toString(), 0, two.of("$scope.Key"))
        assertEquals(two.toString(), 0, two.of("$scope.Slot"))
    }

    @Test
    fun theSlotSaysWhatIsWrongAndInsertWaits() = onCard {
        onNodeWithText("Axes only without a function").assertExists()
        onNodeWithText("Insert").assertIsEnabled()
        press("x² −")
        onNodeWithText("Insert").assertIsNotEnabled()
        onNodeWithContentDescription("Tangent to f").assertExists("the chips stay while something is missing")
        press("·")
        waitForIdle()
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        onNodeWithText("Missing between − and ·").assert(polite)
        onNodeWithContentDescription("Tangent to f").assertDoesNotExist()
        press("⌫ 3")
        waitForIdle()
        onNodeWithText("Insert").assertIsEnabled().performClick()
        assertEquals(1, inserted)
        assertTrue(HapticFeedbackType.Confirm in felt)
        onNodeWithText("Cancel").performClick()
        assertEquals(1, cancelled)
    }

    /** Also the first one after a notebook was opened, whose place in the editor is made with it. */
    @Test
    fun theCardComesSoftly() = runAndroidComposeUiTest<ComponentActivity> {
        mainClock.autoAdvance = false
        setContent { TestApp(testContainer()) { Box(Modifier.fillMaxSize()) { GraphCardHost(card, place, {}, {}) } } }
        fun picture() = onRoot().captureToImage().toPixelMap()
        repeat(2) { mainClock.advanceTimeByFrame() }
        val first = picture()
        mainClock.advanceTimeBy(2_000)
        // the darkest of it
        val button = onNodeWithText("Insert").fetchSemanticsNode().boundsInRoot
        fun PixelMap.seen() = this[button.left.toInt() + 2, button.center.y.toInt()].luminance()
        val early = first.seen()
        val whole = picture().seen()
        assertTrue("nearly nothing is seen of it yet: $early, later $whole", early > whole + 0.5f)
        runOnIdle { card = null }
        val late = List(10) {
            mainClock.advanceTimeByFrame()
            picture().seen()
        }
        assertTrue("and it goes softly: $late", late.any { it > whole + 0.2f && it < early - 0.2f })
    }

    /** Nobody looks for what is missing: the card says in which line it is, and "Insert" leads there. */
    @Test
    fun insertLeadsToWhatIsMissing() = onCard {
        press("x² −")
        onNodeWithContentDescription("Add g of x").performClick()
        press("0 , 5 x")
        waitForIdle()
        onNodeWithText("f(x): Something is missing at the end").assertExists()
        felt.clear()
        onNodeWithText("Insert").assertIsNotEnabled().performTouchInput { click() }
        waitForIdle()
        assertEquals(0, inserted)
        assertFalse("that was no insert", HapticFeedbackType.Confirm in felt)
        assertSame(f, session.current)
        assertEquals("behind the minus", f.formula.signs.size, f.formula.cursor)
        onNodeWithText("f(x): Something is missing at the end").assertDoesNotExist()
        // where it is written nothing more is said, and nothing happens
        onNodeWithText("Insert").performTouchInput { click() }
        assertSame(f, session.current)
        press("3")
        waitForIdle()
        onNodeWithText("Insert").assertIsEnabled().performClick()
        assertEquals(1, inserted)
        // the key of a keyboard does the same
        press("·")
        runOnUiThread { session.select(session.lines[1]) }
        onNodeWithTag(EDITOR).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertSame(f, session.current)
        assertEquals(1, inserted)
    }

    @Test
    fun insertAsksForTheUnitsOfDrawnAxes() {
        card = GraphCardState(testSession(drawn = 1, unitY = null))
        onCard {
            press("x")
            waitForIdle()
            onNodeWithText("Insert").performTouchInput { click() }
            waitForIdle()
            assertTrue(card!!.units)
            assertEquals(0, inserted)
        }
    }

    @Test
    fun aCurveOutsideCanBeFitted() = onCard {
        press("x² + 9")
        waitForIdle()
        assertEquals(LineState.OutOfRange, f.state)
        onNodeWithText("The curve lies outside").assertExists()
        onNodeWithText("Fit").performClick()
        waitForIdle()
        assertEquals(LineState.Valid, f.state)
        onNodeWithText("The curve lies outside").assertDoesNotExist()
    }

    private fun AndroidComposeUiTest<ComponentActivity>.words(text: String): Pair<Rect, TextLayoutResult> {
        val node = onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val set = ArrayList<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(set)
        return node.boundsInRoot to set.single()
    }

    @Test
    fun aSentenceMakesRoomForItsAction() {
        val narrow = GraphCardPlace.of(DpSize(320.dp, 700.dp), compact = true, low = false, ToolbarAnchor.BOTTOM, top = 72.dp, dock = 64.dp)
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        for (language in listOf("de", "en")) for ((place, fontScale) in listOf(place to 1f, place to 1.3f, narrow to 1f, narrow to 1.3f)) {
            RuntimeEnvironment.setQualifiers("+$language")
            val case = "$language ${place.width} $fontScale"
            card = GraphCardState(testSession())
            onCard(place, fontScale) {
                for ((sentence, action, keys) in listOf(
                    Triple(R.string.graph_outside, R.string.graph_fit, "x² + 9"),
                    Triple(R.string.graph_units_unreadable, R.string.graph_units_set, "x²"),
                )) {
                    card = GraphCardState(if (action == R.string.graph_fit) testSession() else testSession(drawn = 1, unitY = null))
                    session.press(keys)
                    waitForIdle()
                    val (text, set) = words(resources.getString(sentence))
                    val (button, label) = words(resources.getString(action))
                    assertTrue("$case: $text and $button", text.right <= button.left)
                    assertFalse("$case: cut off", set.isLineEllipsized(0))
                    assertEquals("$case: one line", text.top + set.firstBaseline, button.top + label.firstBaseline, 1f)
                }
            }
        }
    }

    @Test
    fun aSentenceIsSetSmallerBeforeItIsCutOff() {
        val narrow = GraphCardPlace.of(DpSize(320.dp, 700.dp), compact = true, low = false, ToolbarAnchor.BOTTOM, top = 72.dp, dock = 64.dp)
        for ((place, fontScale) in listOf(place to 1.3f, narrow to 1f)) {
            card = GraphCardState(testSession().press("x² − · 3"))
            onCard(place, fontScale) { assertFalse("${place.width}", words("Missing between − and ·").second.isLineEllipsized(0)) }
        }
    }

    @Test
    fun whatIsSaidStaysWhileItGoes() = onCard {
        press("x²")
        waitForIdle()
        mainClock.autoAdvance = false
        onNodeWithContentDescription("Add g of x").performClick()
        repeat(30) { frame ->
            onNodeWithContentDescription("Add h of x").assertDoesNotExist()
            if (frame == 0) onNodeWithContentDescription("Add g of x").assertExists()
            mainClock.advanceTimeByFrame()
        }
        onNodeWithContentDescription("Add g of x").assertDoesNotExist()
        assertEquals(2, session.lines.size)
    }

    @Test
    fun theColourOfALineIsSeenOnEveryPaper() {
        val container = testContainer()
        for (dark in listOf(false, true)) runAndroidComposeUiTest<ComponentActivity> {
            lateinit var scheme: ColorScheme
            var ground = Color.Unspecified
            setContent {
                TestApp(container, dark) {
                    scheme = MaterialTheme.colorScheme
                    ground = BnTheme.floating
                }
            }
            waitForIdle()
            for (paper in PaperColors.all) testSession(paper).run {
                for (stored in colors + pen) {
                    val color = Color(shown(stored))
                    val (ring, edge) = dotColors(color, ground, scheme)
                    assertTrue("ring, dark $dark, paper ${paper.toHexString()}, ${stored.toHexString()}", contrast(ring, ground) >= 2f)
                    assertTrue("dot, dark $dark, paper ${paper.toHexString()}", maxOf(contrast(color, ground), contrast(edge, ground)) >= 2f)
                }
            }
        }
    }

    @Test
    fun aMarkOutOfSightLeavesNothingBehind() {
        val long = keys("· 3 x + sin 2 x ) + cos 4 x ) + sin 6 x ) + cos 8 x )").fold(Formula.EMPTY) { formula, key -> formula.typed(key) }
        fun picture(cursor: Int, marked: IntRange?): Bitmap {
            var picture: Bitmap? = null
            runAndroidComposeUiTest<ComponentActivity> {
                setContent {
                    TestApp(testContainer()) {
                        Box {
                            FormulaLine(
                                rememberFormulaType(), Lead.Function('f'), long.at(cursor), ',', 300.dp, Modifier.height(48.dp).testTag("line"),
                                cursor = true, marked = marked, ground = BnTheme.backdrop,
                            )
                        }
                    }
                }
                waitForIdle()
                picture = onNodeWithTag("line").captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
            }
            return picture!!
        }
        assertTrue("the first sign is out of sight", picture(long.signs.size, 0..0).sameAs(picture(long.signs.size, null)))
        assertFalse("the first sign is seen", picture(0, 0..0).sameAs(picture(0, null)))
    }

    @Test
    fun aTapSetsTheCursor() = onCard {
        press("x² − 3 x")
        val line = onNodeWithContentDescription("f of x equals x squared minus 3 x")
        val end = f.formula.signs.size
        line.performTouchInput { click(Offset(12f, centerY)) }
        waitForIdle()
        assertEquals("far in front: the first gap", 0, f.formula.cursor)
        press("2")
        assertEquals("2x{2}−3x", seen(f.formula))
        line(3).performTouchInput { click(Offset(width - 2f, centerY)) }
        waitForIdle()
        assertEquals(end + 1, f.formula.cursor)
        press("⌫")
        assertEquals("2x{2}−3", seen(f.formula))
    }

    /** The only line there is, whatever it says. */
    private fun AndroidComposeUiTest<ComponentActivity>.line(@Suppress("UNUSED_PARAMETER") signs: Int) =
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and SemanticsMatcher("is f") { node ->
            node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.any { it.startsWith("f of x") }
        })

    @Test
    fun anotherLineIsChosenByATap() = onCard {
        press("x²")
        onNodeWithContentDescription("Add g of x").performClick()
        waitForIdle()
        onNodeWithContentDescription("g of x equals empty").assertIsSelected()
        onNodeWithContentDescription("f of x equals x squared").performClick()
        waitForIdle()
        assertEquals(session.lines[0], session.current)
        onNodeWithContentDescription("Derivative of f").performClick()
        waitForIdle()
        onNodeWithContentDescription("f prime of x equals 2 x").assertIsSelected()
        onNodeWithContentDescription("Derivative of f").assertDoesNotExist()
        press("⌫")
        waitForIdle()
        onNodeWithContentDescription("f prime of x equals 2 x").assertDoesNotExist()
    }

    @Test
    fun aTangentSwitchesOffWhatHasNoMeaningInANumber() = onCard {
        press("x² − 3")
        onNodeWithContentDescription("Tangent to f").performClick()
        waitForIdle()
        onNodeWithContentDescription("Tangent to f at x equals 2").assertIsSelected()
        onNodeWithContentDescription("t of x equals 4 x minus 7").assertExists()
        for (off in listOf("x", "x²", "xⁿ", "sin", "cos", "ln")) key(off).assertIsNotEnabled()
        for (on in listOf("√", "(", "e", "π", "7", ",", "−")) key(on).assertIsEnabled()
        press("⌫ 1")
        waitForIdle()
        onNodeWithContentDescription("t of x equals 2 x minus 4").assertExists()
    }

    @Test
    fun coloursAreChosenInTheSlot() = onCard {
        press("x²")
        onNodeWithContentDescription("Colour of f").performClick()
        waitForIdle()
        onNodeWithContentDescription("Colour #1F1F1F").assertIsSelected()
        onNodeWithContentDescription("Colour #D9483B").performClick()
        waitForIdle()
        assertEquals(RED, f.argb)
        onNodeWithContentDescription("Colour #D9483B").assertDoesNotExist()
        onNodeWithContentDescription("Tangent to f").assertExists()
    }

    @Test
    fun backLeavesTheUnitsFirst() = onCard {
        press("x² − 3")
        val card = onNodeWithContentDescription("f of x equals x squared minus 3").fetchSemanticsNode().boundsInRoot
        onNodeWithContentDescription("Units").performClick()
        waitForIdle()
        onNodeWithText("1 cm on the y-axis is").assertExists()
        assertEquals("the card keeps its size", card, onNodeWithContentDescription("f of x equals x squared minus 3").fetchSemanticsNode().boundsInRoot)
        onNodeWithText("20").performClick()
        waitForIdle()
        assertEquals(TickUnit(20.0), session.unitY)
        runOnUiThread { activity!!.onBackPressedDispatcher.onBackPressed() }
        waitForIdle()
        assertEquals(0, cancelled)
        key("7").assertExists()
        runOnUiThread { activity!!.onBackPressedDispatcher.onBackPressed() }
        waitForIdle()
        assertEquals(1, cancelled)
        // and it is gone for the page once the session is
        this@GraphCardTest.card = null
        waitForIdle()
        key("7").assertDoesNotExist()
        runOnUiThread { assertFalse(activity!!.onBackPressedDispatcher.hasEnabledCallbacks()) }
    }

    @Test
    fun aRealKeyboardWritesToo() = onCard {
        val editor = onNodeWithTag(EDITOR)
        editor.performKeyInput {
            pressKey(Key.Zero)
            pressKey(Key.Comma)
            pressKey(Key.Five)
            pressKey(Key.X)
            withKeyDown(Key.ShiftLeft) { pressKey(Key.Six) }
            pressKey(Key.Two)
            pressKey(Key.Minus)
            pressKey(Key.Three)
        }
        waitForIdle()
        assertEquals("0,5x{2}−3", seen(f.formula))
        editor.performKeyInput {
            pressKey(Key.DirectionLeft)
            pressKey(Key.One)
            pressKey(Key.MoveEnd)
            pressKey(Key.Backspace)
        }
        waitForIdle()
        assertEquals("0,5x{2}−1", seen(f.formula))
        editor.performKeyInput { pressKey(Key.L) }
        assertEquals("a name on its way", LineState.Unfinished, f.state)
        editor.performKeyInput { pressKey(Key.Enter) }
        assertEquals("nothing is inserted that is not complete", 0, inserted)
        editor.performKeyInput {
            pressKey(Key.Backspace)
            pressKey(Key.S)
            pressKey(Key.I)
            pressKey(Key.N)
            pressKey(Key.X)
            pressKey(Key.Enter)
        }
        assertEquals("0,5x{2}−1sin(x)", seen(f.formula))
        assertEquals(1, inserted)
        card!!.openUnits()
        waitForIdle()
        editor.performKeyInput { pressKey(Key.Escape) }
        assertEquals(0, cancelled)
        assertFalse(card!!.units)
        editor.performKeyInput { pressKey(Key.Escape) }
        assertEquals(1, cancelled)
        editor.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        assertEquals("combinations are for the editor", "0,5x{2}−1sin(x)", seen(f.formula))
    }

    @Test
    fun aScreenReaderFindsEverything() = onCard {
        press("x² − 0 , 5")
        onNodeWithContentDescription("f of x equals x squared minus 0,5").assertIsSelected()
        val hold = key("(").fetchSemanticsNode().config[SemanticsActions.OnLongClick]
        assertEquals("absolute value", hold.label)
        assertEquals("delete the whole line", key("⌫").fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)
        key("⌫").fetchSemanticsNode().config[SemanticsActions.OnLongClick].action!!.invoke()
        waitForIdle()
        onNodeWithContentDescription("f of x equals empty").assertExists()
        key("⌫").assertIsNotEnabled()
    }

    @Test
    fun manyLinesScroll() {
        val low = place.copy(maxHeight = 454.dp)
        assertEquals(144.dp, low.maxLines)
        onCard(low) {
            press("x²")
            val key = bounds("7")
            repeat(2) {
                onNodeWithContentDescription("Tangent to f").performClick()
                waitForIdle()
                onNodeWithContentDescription("f of x equals x squared").performClick()
                waitForIdle()
            }
            onNodeWithContentDescription("Add g of x").performClick()
            waitForIdle()
            assertEquals(4, session.lines.size)
            assertEquals(key, bounds("7"))
            val g = onNodeWithContentDescription("g of x equals empty").fetchSemanticsNode().boundsInRoot
            assertEquals("the line that is typed in is seen", 48f, g.height, 0.5f)
            assertTrue(g.bottom <= key.top)
        }
    }

    @Test
    fun whereTheCardStands() {
        val tablet = DpSize(1280.dp, 776.dp)
        fun of(anchor: ToolbarAnchor, dock: Int = 0) = GraphCardPlace.of(tablet, compact = false, low = false, anchor, top = 80.dp, dock = dock.dp)
        assertEquals(GraphCardPlace(360.dp, 46.dp, end = 16.dp, bottom = 84.dp, maxHeight = 612.dp), of(ToolbarAnchor.BOTTOM, dock = 64))
        assertEquals("above a toolbar in two rows", 148.dp, of(ToolbarAnchor.BOTTOM, dock = 128).bottom)
        assertEquals("12 dp beside it", 84.dp, of(ToolbarAnchor.END).end)
        assertEquals(16.dp, of(ToolbarAnchor.START).end)
        assertEquals(48.dp, of(ToolbarAnchor.BOTTOM, dock = 64).keyWidth)

        val phone = GraphCardPlace.of(DpSize(412.dp, 867.dp), compact = true, low = false, ToolbarAnchor.BOTTOM, top = 72.dp, dock = 64.dp)
        assertEquals(396.dp, phone.width)
        assertEquals(8.dp to 8.dp, phone.end to phone.bottom)
        assertEquals(48.dp, phone.keyHeight)
        assertEquals("one line makes it 366 dp high", 366.dp, phone.maxHeight - phone.maxLines + 48.dp)

        val lying = GraphCardPlace.of(DpSize(867.dp, 388.dp), compact = false, low = true, ToolbarAnchor.BOTTOM, top = 80.dp, dock = 64.dp)
        assertEquals(372.dp, lying.maxHeight)
        assertEquals(46.dp, lying.keyHeight)
        val small = GraphCardPlace.of(DpSize(700.dp, 336.dp), compact = false, low = true, ToolbarAnchor.BOTTOM, top = 80.dp, dock = 64.dp)
        assertTrue("lower keys when there is no room", small.keyHeight < 40.dp && small.maxLines >= 48.dp)
    }
}

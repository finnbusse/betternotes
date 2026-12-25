package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.core.model.PaperColors
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pictures of the formula keyboard in its windows, each at the pixels of the design. The page above it is
 * left out.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FormulaKeyboardScreenshotTest {
    private fun shot(
        name: String,
        dark: Boolean = true,
        inset: Dp = 0.dp,
        typeScale: Float = 1f,
        hasRealKeyboard: Boolean = false,
        paper: Int = PaperColors.WHITE,
        act: KeyboardOnTable.() -> Unit = {},
        write: GraphSession.() -> Unit,
    ) = withKeyboard(testSession(paper).apply(write), dark, inset, typeScale, hasRealKeyboard) {
        act()
        picture(name)
    }

    private fun KeyboardOnTable.picture(name: String) = ui.onRoot().captureRoboImage("build/outputs/roborazzi/formula_keyboard_$name.png")

    /** Holds the key [name] and stops there. */
    private fun KeyboardOnTable.hold(name: String, ms: Long = 200) {
        ui.mainClock.autoAdvance = false
        touch(name) { down(center) }
        ui.mainClock.advanceTimeBy(ms)
    }

    @Test
    @Config(qualifiers = WINDOW)
    fun aParabola() = shot("01") { press("x² − 3") }

    @Test
    @Config(qualifiers = WINDOW)
    fun aKeyIsPressed() = shot("02", act = { hold("3") }) { press("a x² −") }

    @Test
    @Config(qualifiers = WINDOW)
    fun threeFunctionsAndATangent() = shot("07") {
        press("x² − 3").addFunction()
        press("k x + 1").addFunction()
        press("2 sin x )")
        addTangent(f)
        press("⌫ 1")
    }

    @Test
    @Config(qualifiers = WINDOW)
    fun aValueIsTyped() = shot("08") { press("a x² − 3").apply { openValue('a') }.press("1 , 5").apply { closeValue() }.openValue('a') }

    @Test
    @Config(qualifiers = WINDOW)
    fun aHeldLetter() = shot("09", act = {
        hold("c", 700)
        overLetter('k', "c")
    }) { press("x xⁿ 3").moveCursor(1); press("−") }

    @Test
    @Config(qualifiers = TABLET)
    fun aHeldLetterInTheLight() = shot("09b", dark = false, act = {
        hold("c", 700)
        overLetter('k', "c")
    }) { press("x xⁿ 3").moveCursor(1); press("−") }

    @Test
    @Config(qualifiers = WINDOW)
    fun aMistake() = shot("10", act = { hold("3") }) { press("a x² − ·") }

    @Test
    @Config(qualifiers = WINDOW)
    fun units() = shot("11") { press("x² − 3").setUnits(TickUnit.ONE, TickUnit(2.0)); openUnits() }

    @Test
    @Config(qualifiers = TABLET)
    fun unitsInTheLight() = shot("11b", dark = false) { press("x² − 3").setUnits(TickUnit.ONE, TickUnit(2.0)); openUnits() }

    @Test
    @Config(qualifiers = TABLET)
    fun aTabletInTheLight() = shot("12", dark = false) { press("a x² − 3") }

    @Test
    @Config(qualifiers = PHONE)
    fun aPhone() = shot("14", inset = 24.dp) { press("a x² + b"); letterKey = 'b' }

    @Test
    @Config(qualifiers = PHONE_LYING)
    fun aPhoneLyingDown() = shot("15") { press("a x² − 3") }

    @Test
    @Config(qualifiers = WINDOW)
    fun aRealKeyboard() = shot("18", hasRealKeyboard = true) { press("a x² − 3") }

    @Test
    @Config(qualifiers = WINDOW)
    fun largeType() = shot("27", typeScale = 2f) { press("a x² − 3") }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun aTabletUpright() = shot("28") { press("a x² − 3") }

    // The states of one keyboard, each a picture of its own.

    @Test
    @Config(qualifiers = WINDOW)
    fun empty() = shot("21a") {}

    @Test
    @Config(qualifiers = WINDOW)
    fun unfinished() = shot("21b", act = {
        ui.mainClock.autoAdvance = false
        tap("−")
        ui.mainClock.advanceTimeBy(400)
    }) { press("x²") }

    @Test
    @Config(qualifiers = WINDOW)
    fun aBracketIsOpen() = shot("21c") { press("2 sin x + 1") }

    @Test
    @Config(qualifiers = WINDOW)
    fun aMistakeAfterAnotherKey() = shot("21d") { press("x² − · 3") }

    @Test
    @Config(qualifiers = WINDOW)
    fun aNumberIsPulled() = shot("21e", act = { pull("−3, Zahl in f(x)", 32f) }) { press("x² − 3") }

    @Test
    @Config(qualifiers = WINDOW)
    fun aLetterIsPulled() = shot("21f", act = { pull("a gleich 1,4, in f(x)", 20f) }) {
        press("a x² − 3").apply { openValue('a') }.press("1 , 4").closeValue()
        moveCursor(9)
    }

    @Test
    @Config(qualifiers = WINDOW)
    fun theCursorIsPushed() = shot("21g", act = {
        ui.mainClock.autoAdvance = false
        touch("‹|›") { down(center - Offset(30f, 0f)) }
        ui.mainClock.advanceTimeBy(300)
    }) { press("0 , 5 x xⁿ 3").moveCursor(1); press("− 2 x + 1").moveCursor(-3) }

    @Test
    @Config(qualifiers = WINDOW)
    fun coloursToChoose() = shot("21h") {
        press("x² − 3").addFunction()
        press("0 , 5 x + 1").openColors(current)
    }

    @Test
    @Config(qualifiers = WINDOW)
    fun fiveLines() = shot("21i") {
        press("x² − 3").addDerivative(f)
        addTangent(f)
        press("⌫ 1").addFunction()
        press("k x + 1")
    }

    @Test
    @Config(qualifiers = WINDOW)
    fun nothingToSee() = shot("21j") { press("x² + 4 0") }

    @Test
    @Config(qualifiers = WINDOW)
    fun noTangentThere() = shot("21k") { press("| x )").addTangent(f); press("⌫ 0") }

    @Test
    @Config(qualifiers = WINDOW)
    fun fiveLettersAreInUse() = shot("21l", act = { hold("c", 700) }) {
        press("m sin b x + c ) + d").addFunction()
        press("k x")
    }

    @Test
    @Config(qualifiers = WINDOW)
    fun keysAtRestPressedAndOff() {
        for (dark in listOf(true, false)) {
            val name = if (dark) "22" else "22_hell"
            shot(name + "a", dark) { press("x²") }
            shot(name + "b", dark, act = {
                ui.mainClock.autoAdvance = false
                val five = bounds("5").center
                val x = bounds("x").center
                window { _ -> down(1, five); down(2, x) }
                ui.mainClock.advanceTimeBy(300)
            }) { press("x² +") }
            shot(name + "c", dark) { press("x²").addTangent(f) }
            shot(name + "d", dark) { press("x² −") }
        }
    }

    @Test
    @Config(qualifiers = "en-w1707dp-h971dp-land-hdpi")
    fun inEnglish() {
        shot("en_a") { press("x² − · 3") }
        shot("en_b") { press("x² − 3").openUnits() }
    }

    @Test
    @Config(qualifiers = "en-w412dp-h915dp-port-xxhdpi")
    fun inEnglishOnAPhone() = shot("en_c") { press("x² − 3").openUnits() }

    /** What has no room: a long formula, more lines than are in view, a sentence beside chips. */
    @Test
    @Config(qualifiers = TABLET)
    fun whatHasNoRoom() {
        shot("room_a") { press("2 x xⁿ 4").moveCursor(1); press("− 3 x xⁿ 3").moveCursor(1); press("+ 5 x² − 7 x + 1 2").moveCursor(-100) }
        shot("room_b") {
            press("x² − 3").addDerivative(f)
            addTangent(f)
            press("⌫ 1").addFunction()
            press("k x + 1").addFunction()
            press("5 0 0 0 0 0 x")
        }
        shot("room_c", dark = false) { press("x² − · 3") }
        shot("room_d", typeScale = 2f) { press("x² + 4 0") }
    }

    @Test
    @Config(qualifiers = TABLET)
    fun aRealKeyboardAtASmallTablet() = shot("real_a", dark = false, hasRealKeyboard = true) { press("x² + 4 0").addFunction(); press("2 x + 1 0 0") }

    @Test
    @Config(qualifiers = PHONE_LYING)
    fun aRealKeyboardAtAPhoneLyingDown() = shot("real_b", hasRealKeyboard = true) { press("a x² − 3") }

    @Test
    @Config(qualifiers = PHONE)
    fun aRealKeyboardAtAPhone() = shot("real_c", inset = 24.dp, hasRealKeyboard = true) { press("x² − · 3") }

    @Test
    @Config(qualifiers = WINDOW)
    fun aHeldLetterInLargeType() = shot("27_letters", typeScale = 2f, act = {
        hold("c", 700)
        overLetter('k', "c")
    }) { press("x² −") }

    @Test
    @Config(qualifiers = PHONE)
    fun largeTypeOnAPhone() = shot("27_phone", typeScale = 2f) { press("x² − 3").addFunction(); press("2 x + 1").addFunction(); press("5") }

    /** Windows between those of the design, the last ones with type of 200 %. */
    @Test
    @Config(qualifiers = "de-w1300dp-h960dp-land-hdpi")
    fun windowsInBetween() {
        val write: GraphSession.() -> Unit = { press("x² + 4 0") }
        for ((name, size, type) in listOf(
            Triple("a", DpSize(320.dp, 640.dp), 1f), Triple("b", DpSize(640.dp, 360.dp), 1f), Triple("c", DpSize(700.dp, 500.dp), 1f), Triple("d", DpSize(900.dp, 600.dp), 1f),
            Triple("e", DpSize(320.dp, 640.dp), 2f), Triple("f", DpSize(640.dp, 360.dp), 2f), Triple("g", DpSize(700.dp, 500.dp), 2f), Triple("h", DpSize(900.dp, 600.dp), 2f),
        )) {
            withKeyboard(testSession().apply(write), typeScale = type, window = size) { picture("between_$name") }
        }
    }

    /** Takes hold of a number or a letter and goes [dp] to the right with it. */
    private fun KeyboardOnTable.pull(name: String, dp: Float) {
        ui.mainClock.autoAdvance = false
        val at = bounds(name).center
        window { _ -> down(at); moveBy(Offset(dp * density, 0f)) }
        ui.mainClock.advanceTimeBy(600)
    }

    /** Goes with the finger that holds [key] to [letter] in the row over it. */
    private fun KeyboardOnTable.overLetter(letter: Char, key: String) {
        val form = form()
        val at = form.lettersAt(1)
        val row = form.letters
        val top = form.height - form.heightInWindow(1)
        val i = row.lines.first().indexOf(letter)
        val density = ui.density.density
        val x = (at.x + LetterRow.EDGE + form.letterCell * i + form.letterCell / 2).value * density
        val y = (top + at.y + row.height(form.capHeight(1), form.letterHigh) / 2).value * density
        val node = node(key).fetchSemanticsNode().positionInRoot
        touch(key) { moveTo(Offset(x, y) - node) }
        ui.mainClock.advanceTimeBy(400)
    }
}

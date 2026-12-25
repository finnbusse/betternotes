package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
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
        hold("Buchstabe c", 700)
        overLetter('k', "Buchstabe c")
    }) { press("x xⁿ 3").moveCursor(1); press("−") }

    @Test
    @Config(qualifiers = TABLET)
    fun aHeldLetterInTheLight() = shot("09b", dark = false, act = {
        hold("Buchstabe c", 700)
        overLetter('k', "Buchstabe c")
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

    /** Goes with the finger that holds [key] to [letter] in the row over it. */
    private fun KeyboardOnTable.overLetter(letter: Char, key: String) {
        val form = form()
        val at = form.lettersAt(1)
        val row = form.letters
        val top = form.height - form.heightInWindow(1)
        val i = row.lines.first().indexOf(letter)
        val density = ui.density.density
        val x = (at.x + LetterRow.EDGE + row.cellWidth * i + row.cellWidth / 2).value * density
        val y = (top + at.y + row.height(form.capHeight(1)) / 2).value * density
        val node = node(key).fetchSemanticsNode().positionInRoot
        touch(key) { moveTo(androidx.compose.ui.geometry.Offset(x, y) - node) }
        ui.mainClock.advanceTimeBy(400)
    }

    private fun KeyboardOnTable.form(): KeyboardForm {
        val size = ui.onRoot().fetchSemanticsNode().size
        return with(ui.density) { KeyboardForm(size.width.toDp(), size.height.toDp()) }
    }
}

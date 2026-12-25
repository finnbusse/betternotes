package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What somebody hears who does not see the screen, and what they can do without holding or sliding. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
class FormulaKeyboardSpokenTest {
    private fun KeyboardOnTable.config(name: String) = node(name).fetchSemanticsNode().config
    private fun KeyboardOnTable.isTyped(name: String) = config(name).any { it.key.name == "TextEntryKey" }
    private fun KeyboardOnTable.actions(name: String) = config(name).getOrNull(SemanticsActions.CustomActions).orEmpty()
    private fun KeyboardOnTable.act(name: String, action: String) {
        ui.runOnUiThread { assertTrue(actions(name).single { it.label == action }.action()) }
        ui.waitForIdle()
    }

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }

    @Test
    fun itSaysWhatItIsAndBeginsAtTheLineWithTheCursor() = withKeyboard(session = testSession().press("x²").also { it.addFunction() }.press("3")) {
        ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Formeltastatur")).assertExists()
        node("g von x gleich 3").assertIsFocused().assertIsSelected()
    }

    @Test
    fun keysCanBeTypedByLiftingTheFinger() = withKeyboard(session = testSession().press("x +")) {
        for (name in listOf("x", "x²", "7", "sin", "a", "⌫", "‹|›", ",")) assertTrue(name, isTyped(name))
        for (name in listOf("Fertig", "Abbrechen")) assertFalse(name, isTyped(name))
        node("7").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("x+7", line)
    }

    @Test
    fun afterAKeyTheEndOfTheFormulaIsSaid() = withKeyboard {
        tap("x² −")
        val said = ui.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("x Quadrat minus")),
        )
        said.assertExists()
        // digits are one number, however many keys that were
        tap("1 2")
        ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single().let {
            assertTrue(it, it.endsWith("12"))
        }
    }

    @Test
    fun aMistakeIsSaidWithoutInterrupting() = withKeyboard(session = testSession().press("x² − · 3")) {
        assertEquals(LiveRegionMode.Polite, config("Zwischen − und · fehlt etwas")[SemanticsProperties.LiveRegion])
    }

    @Test
    fun numbersAndLettersCanBeCountedWithoutPulling() = withKeyboard(session = testSession().press("a x² − 3")) {
        fun count(name: String, to: Float) {
            node(name).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }
            ui.waitForIdle()
        }
        count("−3, Zahl in f(x)", 1f)
        assertEquals("a·x{2}−2", line)
        assertEquals("−2", config("−2, Zahl in f(x)")[SemanticsProperties.StateDescription])
        count("a gleich 1, in f(x)", -1f)
        assertEquals("a=0.9", session!!.values)
        node("a gleich 0,9, in f(x)").assertExists()
        assertEquals("one step each", true, session!!.canUndo())
        session!!.undo()
        assertEquals("a=1", session!!.values)
    }

    @Test
    fun whatIsHeldOrSlidOtherwiseIsAnAction() = withKeyboard(session = testSession().press("x + 1 2")) {
        assertEquals(listOf("d", "k", "m", "n", "p", "q", "t").map { "Buchstabe $it" }, actions("c").map { it.label })
        act("c", "Buchstabe k")
        assertEquals("x+12k", line)
        act("‹|›", "Cursor nach links")
        assertEquals(4, session!!.f.formula.cursor)
        act("‹|›", "Cursor nach rechts")
        assertEquals(5, session!!.f.formula.cursor)
        node("‹|›").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        assertEquals(2, session!!.f.formula.cursor)
        act("⌫", "Zeile leeren")
        assertEquals("", line)
    }

    @Test
    fun aBarIsAnActionOfTheBracketWhereItHasNoKey() = withKeyboard(window = DpSize(412.dp, 915.dp)) {
        act("(", "Betrag")
        assertEquals("||", line)
        assertEquals(listOf("a", "b", "c", "d", "k", "m", "n", "p", "q", "t").filter { it != "a" }.map { "Buchstabe $it" }, actions("a").map { it.label })
        act("a", "Buchstabe m")
        node("Buchstabe m").assertExists("the key keeps the letter that was chosen")
    }

    @Test
    fun oneComesFromTheLinesToTheChipsAndThenToTheKeysRowByRow() = withKeyboard(session = testSession().press("x²")) {
        val names = ui.onRoot().fetchSemanticsNode().all().mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() }
        fun at(name: String) = names.indexOf(name).also { assertTrue("$name in $names", it >= 0) }
        val order = listOf("f von x gleich x Quadrat", "g von x ergänzen", "Ableitung von f", "Tangente an f", "Einheiten", "Abbrechen", "Buchstabe x".takeIf { it in names } ?: "x", "Löschen", "Klammer auf", "Sinus", "Buchstabe a", "Fertig")
        assertEquals(order, order.sortedBy { at(it) })
    }

    @Test
    fun everyColourSaysWhoseItIs() = withKeyboard(session = testSession().press("x²").apply { addDerivative(f); addTangent(f) }) {
        for (name in listOf("Farbe von f", "Farbe von f Strich", "Farbe der Tangente an f")) assertTrue(name, bounds(name).width > 0)
    }

    @Test
    fun theEquationOfATangentIsReadAndSaysWhenItIsRounded() = withKeyboard(session = testSession().press("x²").apply { addTangent(f) }) {
        val said = ui.onRoot().fetchSemanticsNode().all().mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() }
        assertEquals("$said", 1, said.count { it == "t von x gleich 4 x minus 4" })
        session = testSession().press("sin x )").apply { addTangent(f) }
        rest()
        assertEquals(1, ui.onRoot().fetchSemanticsNode().all().mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() }.count { it.startsWith("t von x ungefähr minus 0,4") })
    }

    @Test
    fun theColoursOfALineAreAChoice() = withKeyboard(session = testSession().press("x²")) {
        tapOn("Farbe von f")
        val chosen = ui.onRoot().fetchSemanticsNode().all().filter { it.config.getOrNull(SemanticsProperties.Selected) == true }.mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.single() }
        assertEquals(1, chosen.count { it.startsWith("Farbe #") })
    }
}

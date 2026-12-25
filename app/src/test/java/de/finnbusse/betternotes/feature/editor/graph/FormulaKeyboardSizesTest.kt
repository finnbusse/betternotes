package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Windows of every size with every size of type: what can be touched lies in the window and on nothing
 * else that can be touched, and no key is ever moved by what is written.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1920dp-h1200dp-land-mdpi")
class FormulaKeyboardSizesTest {
    private val windows = listOf(
        320 to 640, 412 to 915, 600 to 960, 640 to 360, 700 to 500, 840 to 480, 915 to 412, 1000 to 700, 1280 to 800, 1707 to 971,
    ).map { (width, height) -> DpSize(width.dp, height.dp) }

    private class Target(val name: String, val bounds: Rect)

    private fun SemanticsNode.targets(into: MutableList<Target>): List<Target> {
        val name = config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() ?: config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
        if (layoutInfo.isPlaced && config.getOrNull(SemanticsActions.OnClick) != null && name != null) into += Target(name, boundsInRoot)
        children.forEach { it.targets(into) }
        return into
    }

    private fun Rect.holds(other: Rect) = left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    private fun KeyboardOnTable.assertApart(where: String) {
        val targets = ui.onRoot().fetchSemanticsNode().targets(ArrayList()).filter { it.bounds.width > 0 && it.bounds.height > 0 }
        val all = window!!
        val within = Rect(-.5f, -.5f, all.width.value + .5f, all.height.value + .5f)
        assertTrue("$where has its keys: ${targets.map { it.name }}", hasRealKeyboard || targets.size > 25)
        for ((i, one) in targets.withIndex()) {
            assertTrue("$where: ${one.name} ${one.bounds} in the window", within.holds(one.bounds))
            for (other in targets.subList(i + 1, targets.size)) {
                val both = one.bounds.intersect(other.bounds)
                // a number lies in its line
                if (both.width <= 1f || both.height <= 1f || one.bounds.holds(other.bounds) || other.bounds.holds(one.bounds)) continue
                throw AssertionError("$where: ${one.name} ${one.bounds} on ${other.name} ${other.bounds}")
            }
        }
    }

    private fun KeyboardOnTable.everywhere(what: String, act: KeyboardOnTable.(where: String) -> Unit) {
        for (size in windows) for (type in listOf(1f, 2f)) {
            window = size
            typeScale = type
            rest()
            act("$what, ${size.width.value.toInt()} x ${size.height.value.toInt()}, type $type")
        }
    }

    @Test
    fun oneFunctionWithItsChips() = withKeyboard(session = testSession().press("x² − 3")) { everywhere("one") { assertApart(it) } }

    @Test
    fun aSentenceBesideEinpassen() = withKeyboard(session = testSession().press("x² + 4 0")) { everywhere("sentence") { assertApart(it) } }

    @Test
    fun manyLines() = withKeyboard(
        session = testSession().press("x² − 3").apply {
            addDerivative(f)
            addTangent(f)
            addFunction()
            press("k x + 1").addFunction()
            press("sin x")
        },
    ) {
        everywhere("many") { assertApart(it) }
    }

    @Test
    fun units() = withKeyboard(session = testSession().press("x²").apply { openUnits() }) { everywhere("units") { assertApart(it) } }

    @Test
    fun coloursToChoose() = withKeyboard(session = testSession().press("x²").apply { openColors(current) }) { everywhere("colours") { assertApart(it) } }

    @Test
    fun theRowForARealKeyboard() = withKeyboard(session = testSession().press("x² + 4 0"), hasRealKeyboard = true) { everywhere("real") { assertApart(it) } }

    @Test
    @Config(qualifiers = "en-w1920dp-h1200dp-land-mdpi")
    fun englishWordsHaveRoomToo() {
        withKeyboard(session = testSession().press("x² + 4 0")) { everywhere("sentence") { assertApart(it) } }
        withKeyboard(session = testSession().press("x²").apply { openUnits() }) { everywhere("units") { assertApart(it) } }
    }

    /** Nothing that is typed moves a key, as long as no line comes. */
    @Test
    fun keysStayWhileTyping() = withKeyboard(session = testSession()) {
        for (size in windows) {
            window = size
            while (session!!.f.formula.signs.isNotEmpty()) session!!.type(GraphKey.DELETE)
            rest()
            val seven = bounds("7")
            for (key in "x² + 4 0 0 0 0 0 0 0 0 0 0 0 · x −".split(' ')) {
                session!!.press(key)
                ui.waitForIdle()
                assertEquals("$size after $key", seven, bounds("7"))
            }
        }
    }
}

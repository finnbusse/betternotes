package de.finnbusse.betternotes.feature.editor.graph

import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What a screen reader says about letters, numbers and sliders, and after a key. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "de")
class FormulaSpokenTest {
    private val resources: Resources get() = ApplicationProvider.getApplicationContext<android.content.Context>().resources
    private fun end(typed: String) = testSession().press(typed).f.formula.spokenEnd(resources, ',')

    @Test
    fun afterAKeyTheNewEndIsSaid() {
        assertEquals("x Quadrat minus", end("a x² + x² −"))
        assertEquals("plus 12,5", end("x + 1 2 , 5"))
        assertEquals("leer", end(""))
        assertEquals("x", end("x"))
        assertEquals("a bracket that is still open is not closed", "Sinus Klammer auf x", end("x + sin x"))
    }

    @Test
    fun theExponentAtANameIsSaidWithIt() {
        fun said(typed: String) = typed.fold(Formula.EMPTY) { formula, char -> formula.typed(char)!! }.spoken(resources, ',')
        assertEquals("Sinus Quadrat Klammer auf x Klammer zu", said("sin²(x)"))
        assertEquals("Kosinus hoch 3 Klammer auf x Klammer zu", said("cos^3(x)"))
    }

    @Test
    fun aSliderSaysItsValueAndItsEnds() {
        val session = testSession().press("a x²")
        session.countSlider('a', 5)
        assertEquals("Regler a, 1,5, von −3 bis 3", session.sliders.single().spoken(resources, ','))
        session.openValue('a')
        assertEquals("Regler a, 1,5, von −3 bis 3", session.current.spoken(resources, ','))
        session.press("2 ,")
        assertEquals("what stands in the line", "Regler a, 2,, von −3 bis 3", session.current.spoken(resources, ','))
    }

    @Test
    fun whatCanBeCountedSaysWhereItStands() {
        val session = testSession().press("a x² − 3")
        session.addTangent(session.f)
        fun said(line: GraphLine) = session.gripsIn(line).map { grip -> grip.spoken(resources, ',', session.sliders.firstOrNull { it.letter == grip.letter }) }
        assertEquals(listOf("a gleich 1, in f(x)", "2, Zahl in f(x)", "−3, Zahl in f(x)"), said(session.f))
        assertEquals(listOf("2, Zahl in t(x)"), said(session.current))
        session.openValue('a')
        assertEquals("not as a number of the function", listOf("Wert von a, 1"), said(session.current))
        session.openUnits()
        assertEquals(listOf("1, Einheit der x-Achse", "1, Einheit der y-Achse"), session.rows.flatMap(::said))
    }

    @Test
    fun aUnitIsReadWithItsAxis() {
        val session = testSession(unitY = TickUnit.PI_UNIT).press("x")
        session.openUnits()
        assertEquals("1 cm auf der y-Achse sind pi", session.current.spoken(resources, ',').lowercase().replace("1 cm auf der y-achse sind", "1 cm auf der y-Achse sind").replace("π", "pi"))
    }
}

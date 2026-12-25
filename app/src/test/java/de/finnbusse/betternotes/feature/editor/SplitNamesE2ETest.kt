package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.editor.chrome.shareOut
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Which notebook lies where: the capsule of the two in the tab strip, and the names beside the page numbers. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitNamesE2ETest : SplitTouchBase() {
    private val long = "Leistungskurs Biologie: Genetik und Evolution"
    private val tools = listOf(R.string.editor_tool_pen, R.string.editor_tool_highlighter, R.string.editor_tool_eraser, R.string.editor_tool_lasso, R.string.editor_tool_shape, R.string.editor_tool_text, R.string.editor_tool_laser, R.string.editor_tool_pan)

    private fun places(matcher: SemanticsMatcher): List<Rect> = compose.onAllNodes(matcher).fetchSemanticsNodes().map { it.boundsInWindow }

    /** The page number of the half with the notebook called [title]. */
    private fun number(title: String): Rect = places(hasContentDescription(title) and hasText("1 / 1")).single()

    private fun toolbar(): Rect {
        val all = tools.flatMap { places(hasContentDescription(text(it), substring = true) and hasClickAction()) }
        return Rect(all.minOf { it.left }, all.minOf { it.top }, all.maxOf { it.right }, all.maxOf { it.bottom })
    }

    @Test
    fun whatComesIntoAHalfSaysItsNameForAMoment() {
        open(SplitViewState())
        act { open(b.id) }
        frame(50)
        val named = number("Vokabeln")
        assertTrue("$named", named.width > 100f)
        assertTrue("${number("Mechanik")}", number("Mechanik").width > 100f)
        val widths = ArrayList<Float>()
        repeat(160) { frame(); widths += number("Vokabeln").width }
        val bare = number("Vokabeln")
        assertTrue("$bare", bare.width < 75f)
        assertEquals("the number keeps its corner", named.right, bare.right, 0.5f)
        assertTrue("it gets there step by step", widths.toSet().size > 6)
        assertEquals("and only gets smaller", widths.sortedDescending(), widths)
        // it stays quiet until something else comes
        act { activate(SplitSide.START) }
        frame(40)
        assertTrue(number("Vokabeln").width < 75f)
        act { swap() }
        frame(50)
        assertTrue(number("Vokabeln").width > 100f)
        assertTrue(number("Mechanik").width > 100f)
    }

    /** Named or not, and wherever the tools are: the numbers never lie on them, and in their own half. */
    private fun assertClear(vararg fractions: Float) {
        for (anchor in ToolbarAnchor.entries) {
            runBlocking { app.settings.update { it.copy(toolbarAnchor = anchor) } }
            rest()
            for (fraction in fractions) {
                act { settleAt(fraction); swap() }
                var named = 0
                repeat(16) {
                    frame(3)
                    val bar = toolbar()
                    for (title in listOf(long, "Vokabeln")) for (place in places(hasContentDescription(title) and hasText("1 / 1"))) {
                        if (place.width > 100f) named++
                        assertTrue("$anchor at $fraction: $place on the tools at $bar", !place.overlaps(bar))
                        assertTrue("$anchor at $fraction: $place in the window", place.left >= 0f && place.right <= window.width)
                    }
                }
                val (first, second) = listOf(SplitSide.START, SplitSide.END).map { placeOf(of(split.documentOn(it, own)!!)!!) }
                rest()
                val now = listOf(SplitSide.START, SplitSide.END).map { if (split.documentOn(it, own) == b.id) number("Vokabeln") else number(long) }
                assertTrue("$anchor at $fraction: ${now[0]} in $first", first.overlaps(now[0]) && !second.overlaps(now[0]))
                assertTrue("$anchor at $fraction: ${now[1]} in $second", second.overlaps(now[1]) && !first.overlaps(now[1]))
                if (window.width > 1000) assertTrue("$anchor at $fraction: named", named > 0)
            }
        }
    }

    private fun longName() {
        open(SplitViewState()) { a = notebook(long, PaperTemplate.BLANK).also { runBlocking { app.library.openTab(it.id) } } }
        act { open(b.id) }
        rest()
    }

    @Test
    fun theNamesKeepClearOfTheTools() {
        longName()
        assertClear(0.5f, 1f / 3f)
    }

    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun theNamesKeepClearOfTheToolsInTheNarrowestWindow() {
        longName()
        assertClear(0.5f, 1f / 3f)
    }

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun theNamesKeepClearOfTheToolsUpright() {
        longName()
        assertClear(0.5f, 2f / 3f)
    }

    /** The two on screen come first and in the order in which they lie, whatever order the tabs have. */
    @Test
    fun theTwoOnScreenAreOneCapsule() {
        open(SplitViewState()) {
            for (title in listOf("Chemie", "Geschichte")) runBlocking { app.library.openTab(notebook(title, PaperTemplate.RULED).id) }
        }
        act { open(b.id) }
        rest()
        fun inOrder(vararg titles: String) {
            val places = titles.map { placeOfTab(it) }
            for ((one, next) in places.zipWithNext()) assertTrue("${titles.toList()}: $places", one.right <= next.left + 0.5f)
        }
        inOrder("Mechanik", "Vokabeln", "Chemie", "Geschichte")
        assertEquals("they touch", placeOfTab("Mechanik").right, placeOfTab("Vokabeln").left, 3f)
        assertEquals(listOf("Links", "Rechts"), listOf("Mechanik", "Vokabeln").map { tab(it).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription) })
        assertEquals(listOf(false, true), listOf("Mechanik", "Vokabeln").map { tab(it).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) })
        act { swap() }
        rest()
        inOrder("Vokabeln", "Mechanik", "Chemie", "Geschichte")
        assertTrue("the first one is in sight", places(hasText("Vokabeln") and hasClickAction()).any { it.left < 80f })
        // a name makes its half the active one, and nothing moves
        val sheets = canvases()
        placeOfTab("Mechanik").center.let {
            touch(android.view.MotionEvent.ACTION_DOWN, it.x, it.y)
            frame(3)
            touch(android.view.MotionEvent.ACTION_UP, it.x, it.y)
        }
        rest()
        assertEquals(SplitSide.END, split.activeSide)
        assertEquals(sheets, canvases())
        assertEquals(emptyList<String>(), switched)
    }

    /** A tap on the name one writes in already says once more where it lies; it opens no dialog. */
    @Test
    fun aTapOnTheActiveNameSaysWhereItLies() {
        open(SplitViewState())
        act { open(b.id) }
        rest()
        frame(300)
        rest()
        fun tapTab(title: String) = placeOfTab(title).center.let {
            touch(android.view.MotionEvent.ACTION_DOWN, it.x, it.y)
            frame(3)
            touch(android.view.MotionEvent.ACTION_UP, it.x, it.y)
        }
        assertTrue("${number("Vokabeln")}", number("Vokabeln").width < 75f)
        tapTab("Vokabeln")
        frame(50)
        assertTrue("${number("Vokabeln")}", number("Vokabeln").width > 100f)
        assertTrue("only that one", number("Mechanik").width < 75f)
        assertEquals("no dialog", 0, compose.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        frame(250)
        assertTrue("it goes again", number("Vokabeln").width < 75f)
        // the name itself is changed in the menu, for either of them
        hold("Mechanik")
        release()
        rest()
        compose.onNode(hasText("Umbenennen") and hasClickAction()).performClick()
        rest()
        compose.onNode(hasSetTextAction()).performTextReplacement("Optik")
        compose.onNode(hasText("Speichern") and hasClickAction()).performClick()
        waitUntil(message = "renamed") { frame(); runBlocking { app.library.getDocument(a.id)!!.title } == "Optik" }
        assertEquals("Vokabeln", runBlocking { app.library.getDocument(b.id)!!.title })
    }

    /** With the page panel open the two names never fade out within themselves: what does not fit is cut with dots. */
    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun bothNamesEndInTheirCapsuleBesideThePanelUpright() = assertBothEndInTheCapsule()

    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun bothNamesEndInTheirCapsuleBesideThePanel() = assertBothEndInTheCapsule()

    private fun assertBothEndInTheCapsule() {
        val other = "Analysis II, Vorlesung und Übungen"
        open(SplitViewState()) {
            a = notebook(long, PaperTemplate.BLANK)
            b = notebook(other, PaperTemplate.GRID)
            runBlocking {
                app.library.openTab(a.id)
                app.library.openTab(b.id)
                for (title in listOf("Chemie", "Geschichte", "Physik", "Informatik")) app.library.openTab(notebook(title, PaperTemplate.RULED).id)
            }
        }
        act { open(b.id) }
        rest()
        compose.onNode(hasContentDescription(text(R.string.editor_pages)) and hasClickAction()).performClick()
        rest()
        val names = listOf(long, other).map { placeOfTab(it) }
        val end = names.maxOf { it.right }
        // where the strip ends there is the button for one more tab
        val more = places(hasContentDescription(text(R.string.editor_tab_open)) and hasClickAction()).single()
        assertTrue("$names before the fading edge at $more", end <= more.left - 16f)
        assertTrue("$names", names.all { it.width >= 64f })
    }

    /** Two long names, six more tabs, the narrowest window and the page panel: both can be read. */
    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun bothNamesHaveRoomInTheNarrowestWindow() {
        val other = "Analysis II, Vorlesung und Übungen"
        open(SplitViewState()) {
            a = notebook(long, PaperTemplate.BLANK)
            b = notebook(other, PaperTemplate.GRID)
            runBlocking {
                app.library.openTab(a.id)
                app.library.openTab(b.id)
                for (title in listOf("Chemie", "Geschichte", "Physik", "Informatik")) app.library.openTab(notebook(title, PaperTemplate.RULED).id)
            }
        }
        act { open(b.id) }
        rest()
        fun widths() = listOf(long, other).map { placeOfTab(it).width }
        val (first, second) = widths()
        assertTrue("$first, $second", first >= 64f && second >= 64f)
        assertEquals("evenly", first, second, 45f)
        compose.onNode(hasContentDescription(text(R.string.editor_pages)) and hasClickAction()).fetchSemanticsNode().let { node ->
            compose.runOnUiThread { node.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!() }
        }
        rest()
        for (turn in 1..2) {
            val (one, two) = widths()
            assertTrue("$one, $two", one >= 64f && two >= 64f)
            val capsule = listOf(long, other).map { placeOfTab(it) }
            assertTrue("both are in sight: $capsule", capsule.minOf { it.left } >= 60f && capsule.maxOf { it.right } <= 380f)
            // whichever comes to the front
            act { swap() }
            rest()
        }
        // the page panel lies on the second half: its name has what is left of that
        act { swap() }
        frame(50)
        for (title in listOf(long, other)) {
            val half = placeOf(of(if (title == long) a.id else b.id)!!)
            val name = number(title)
            assertTrue("$name in $half", name.left >= half.left && name.right <= half.right)
        }
    }

    @Test
    fun howTwoNamesShareTheirRoom() {
        assertArrayEquals("both fit", intArrayOf(120, 90), shareOut(300, 120, 90, 64))
        assertArrayEquals("both are too long", intArrayOf(100, 100), shareOut(200, 180, 180, 64))
        assertArrayEquals("a short one leaves the rest", intArrayOf(70, 130), shareOut(200, 70, 180, 64))
        assertArrayEquals("whichever it is", intArrayOf(130, 70), shareOut(200, 180, 70, 64))
        assertArrayEquals("nothing is cut to a fragment", intArrayOf(64, 64), shareOut(100, 180, 180, 64))
    }
}

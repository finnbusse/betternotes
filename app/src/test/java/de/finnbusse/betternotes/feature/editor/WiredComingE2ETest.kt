package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.graph.PHONE_LYING
import de.finnbusse.betternotes.feature.editor.graph.WINDOW
import de.finnbusse.betternotes.testing.Compositions
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The formula keyboard comes and goes, seen frame by frame: nothing beside it jumps, and nothing moves twice. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
internal class WiredComingE2ETest : WiredEditorBase() {
    private val dp get() = compose.activity.resources.displayMetrics.density

    /** Where a key is drawn: with the edge of the keyboard, always as far from it. */
    private fun key() = seenNow(hasContentDescription("Sinus") and hasClickAction()).singleOrNull()?.positionInWindow
    private fun message() = seenNow(hasText("Hinweis") or hasText("Graph verworfen")).singleOrNull()?.let { it.positionInWindow.y + it.size.height }

    /** By less than half a pixel it may be drawn somewhere else: what comes grows a little. */
    private fun assertSameWay(what: String, values: List<Float>, down: Boolean) =
        values.zipWithNext { a, b -> assertTrue("$what only goes ${if (down) "down" else "up"}: $values", if (down) b >= a - .5f else b <= a + .5f) }

    // ---------------------------------------------------------------- page and keyboard

    @Test
    fun pageAndKeyboardSetOffInTheSameFrameBothWays() {
        val c = open()
        openGraph(c, "x")
        tapKey("Abbrechen")
        rest()
        val lay = c.viewport.run { listOf(scale, tx, ty) }
        shapes(c)
        hold(hasText("Koordinatensystem"))
        /** The frames in which the page and the keyboard are somewhere else for the first time. */
        fun film(): Pair<Int, Int> {
            val slot = c.slots[0]
            val page = ArrayList<Float>()
            val keys = ArrayList<Float?>()
            repeat(40) {
                // the page above the graph hardly moves, its lower end does
                page += c.toScreenY(slot, 842f)
                keys += key()?.y
                Thread.sleep(2)
                frame()
            }
            fun sets(values: List<Float?>) = values.indexOfFirst { it != null && abs(it - values.firstNotNullOf { first -> first }) > .01f }
            assertTrue("$page $keys", sets(page) > 0 && sets(keys) > 0)
            return sets(page) to sets(keys)
        }
        film().let { (page, keys) -> assertEquals("coming", keys, page) }
        end()
        assertNotEquals(lay[0], c.viewport.scale)
        type("x23456")
        hold(hasContentDescription("Abbrechen"))
        film().let { (page, keys) -> assertEquals("going", keys, page) }
        end()
        assertEquals("where it was", lay, c.viewport.run { listOf(scale, tx, ty) })
    }

    // ---------------------------------------------------------------- what stands above it

    /** It stays where it is until the keyboard comes near, rises with it, and sinks with it until it is where a message belongs. */
    @Test
    fun aMessageNeverMovesAgainstTheKeyboard() {
        val c = open()
        openGraph(c)
        tapKey("Abbrechen")
        rest()
        shapes(c)
        compose.runOnUiThread { c.emit(EditorEvent.Message("Hinweis")) }
        awaitNode(hasText("Hinweis"))
        compose.mainClock.advanceTimeBy(600)
        val rests = message()!!
        beginFromMenu(c)
        /** Where the message ends, and the keyboard as long as it is there. */
        fun film(frames: Int): List<Pair<Float, Float?>> {
            val out = ArrayList<Pair<Float, Float?>>()
            repeat(frames) {
                message()?.let { out += it to key()?.y }
                frame()
            }
            return out
        }
        val coming = film(24)
        val said = coming.map { it.first }
        assertEquals("it does not move before the keyboard does", rests, said[0], .01f)
        assertSameWay("the message", said, down = false)
        val gap = coming.last().run { first - second!! }
        assertTrue("$coming", said.last() < rests)
        for ((at, key) in coming) if (key != null) assertTrue("clear of the keyboard: $at at $key, $gap in $coming", at - key <= gap + .5f)
        end()
        type("x23456")
        hold(hasContentDescription("Abbrechen"))
        val going = film(40)
        val gone = going.map { it.first }
        assertTrue(gone.size > 20)
        assertSameWay("the message", gone, down = true)
        // it says something else by now, and is as far from the keyboard with that
        val begun = going.first().run { first - second!! }
        for ((at, key) in going) if (key != null) assertTrue("clear of the keyboard: $at at $key, $begun in $going", at - key <= begun + .5f)
        assertEquals("$gone", rests, gone.last(), .5f)
        end()
    }

    /** Whatever is composed or laid out in every frame while something moves is late for the next one. */
    @Test
    fun theWindowIsComposedWhenItChangesAndNotInBetween() {
        val c = open()
        val laid = ArrayList<Int>()
        var frame = 0
        compose.runOnUiThread { compose.activity.window.decorView.viewTreeObserver.addOnGlobalLayoutListener { laid += frame } }
        fun film(): List<Compositions> {
            laid.clear()
            return List(40) { i -> frame = i; Compositions.during { Thread.sleep(2); frame() } }
        }
        fun List<Compositions>.with(scope: String) = indices.filter { this[it].of(scope) > 0 }
        shapes(c)
        hold(hasText("Koordinatensystem"))
        for (isComing in listOf(true, false)) {
            val film = film()
            val what = if (isComing) "coming" else "going"
            val all = film.withIndex().joinToString("\n") { (i, ran) -> "frame $i\n$ran" }
            // the menu or the formula has gone; and what gave way to the keyboard comes back while that goes
            assertTrue("$what: $all", film.with(SHELL).size <= 2 && film.with(SHELL).all { it < 6 })
            assertTrue("$what: $all", film.with("$SHELL.<anonymous>").size <= 3)
            assertEquals("$what: a number that is not a scale has nothing to do with it", emptyList<Int>(), film.with("feature.editor.chrome.PageIndicator").filter { it > 10 })
            assertTrue("$what: laid out in $laid", laid.distinct().size <= 5)
            end()
            if (isComing) {
                type("x")
                hold(hasContentDescription("Abbrechen"))
            }
        }
    }

    /** The toolbar is there again while the keyboard goes and the page glides: it was not made in the middle of that. */
    @Test
    fun nothingLargeIsComposedWhileTheKeyboardGoes() {
        val c = open()
        for (name in listOf("Abbrechen", "Fertig")) {
            openGraph(c, "x")
            hold(hasContentDescription(name))
            val film = List(100) { Compositions.during { Thread.sleep(2); frame() } }
            // the graph becomes ink first, and then all of it is composed at once
            val begin = film.indexOfFirst { it.all > HANDFUL }
            val heavy = film.withIndex().filter { (i, ran) -> i > begin + 2 && ran.all > HANDFUL }
            assertTrue("$name: ${film.map { it.all }}\n${heavy.joinToString("\n") { (i, ran) -> "frame $i\n$ran" }}", heavy.isEmpty())
            end()
            assertTrue("$name: it is there", toolbar().isNotEmpty())
            compose.mainClock.advanceTimeBy(6_000)
        }
    }

    // ---------------------------------------------------------------- the toolbar

    /** What is drawn of the toolbar: its buttons and settings and where they are, also of one that fades. */
    private fun toolbar(): List<Triple<String, Float, Int>> {
        fun SemanticsNode.x() = positionInWindow.x % ASIDE
        val all = seenNow(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
            .filter { node -> generateSequence(node) { it.parent }.none { SemanticsProperties.PaneTitle in it.config } }
        val shapes = all.firstOrNull { it.name() == "Formen" } ?: return emptyList()
        return all.filter { abs(it.positionInWindow.y + it.size.height / 2 - shapes.positionInWindow.y - shapes.size.height / 2) < 4 * dp }.map { Triple(it.name(), it.x(), it.size.width) }
    }

    private fun SemanticsNode.name() = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString()

    @Test
    fun theToolbarFadesAsItWasUsedAndComesBackWithThePen() {
        val c = open()
        assertEquals(Tool.PEN, c.tools.active)
        val pen = toolbar()
        shapes(c)
        val used = toolbar()
        assertNotEquals(pen, used)
        hold(hasText("Koordinatensystem"))
        var frames = 0
        for (i in 0 until 40) {
            val now = toolbar()
            if (now.isEmpty() && c.graphs.session != null) break
            assertEquals("in frame $i", used, now)
            frames++
            Thread.sleep(2)
            frame()
        }
        assertTrue("$frames", frames in 3..39)
        assertNotNull(c.graphs.session)
        end()
        assertEquals("the hand has the pen again", Tool.PEN, c.tools.active)
        tapKey("Abbrechen")
        rest()
        assertEquals(pen, toolbar())
    }

    // ---------------------------------------------------------------- a phone lying down

    /** The keyboard comes from the side there: the pill with undo goes along with its edge, and what fades stays where it was. */
    @Test
    @Config(qualifiers = PHONE_LYING)
    fun onAPhoneLyingDownThePillGoesAlongWithTheEdge() {
        val c = open()
        openGraph(c)
        fun undo() = seenNow(hasContentDescription("Rückgängig")).single().positionInWindow.x
        val beside = undo() to key()!!.x
        tapKey("Abbrechen")
        rest()
        val wide = undo()
        shapes(c)
        val used = toolbar()
        hold(hasText("Koordinatensystem"))
        fun film(frames: Int): List<Pair<Float, Float?>> {
            val out = ArrayList<Pair<Float, Float?>>()
            repeat(frames) {
                out += undo() to key()?.x
                toolbar().let { if (it.isNotEmpty()) assertEquals("the toolbar is where it was, and as wide", used, it) }
                Thread.sleep(2)
                frame()
            }
            return out
        }
        val film = film(40)
        val pill = film.map { it.first }
        assertEquals("before the keyboard is seen nothing has moved", wide, pill[0], .01f)
        assertTrue("it goes through all that lies between: $pill", pill.distinct().size > 6)
        assertTrue("$pill", pill.zipWithNext().all { (a, b) -> b <= a + .01f })
        assertEquals(beside.first, pill.last(), 1f)
        for ((at, key) in film) if (key != null) assertTrue("$at beside $key", key - at >= beside.second - beside.first - 1)
        end()
        hold(hasContentDescription("Abbrechen"))
        val back = List(40) { undo().also { frame() } }
        assertTrue("$back", back.zipWithNext().all { (a, b) -> b >= a - .01f } && back.distinct().size > 6)
        assertEquals(wide, back.last(), 1f)
        end()
    }

    private companion object {
        /** What fades is laid out so far beside its place, and drawn there. */
        const val ASIDE = 10_000f
        const val SHELL = "feature.editor.EditorScaffold"

        /** So many small parts may be composed in one frame of a movement. */
        const val HANDFUL = 20
    }
}

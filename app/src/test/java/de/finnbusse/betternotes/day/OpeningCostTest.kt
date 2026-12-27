package de.finnbusse.betternotes.day

import de.finnbusse.betternotes.testing.Compositions
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * What it costs to come to a page, in composables that run and in frames that are drawn. Whatever is
 * composed in the middle of a movement is a frame that comes late, so there it is nothing at all.
 */
@RunWith(VirtualTimeRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-night-xhdpi")
class OpeningCostTest {
    private class Way(val begins: Compositions, val moves: Compositions, val frames: Long) {
        val all get() = begins.all + moves.all
    }

    /** What pressing [name] costs: its first frames, in which everything is made, and what comes after them. */
    private fun Tablet.costOf(name: String): Way {
        VirtualDay.advance(3_000)
        val before = costs()
        val begins = Compositions.during { press(name, BEGINS_MS) }
        val moves = Compositions.during { VirtualDay.advance(2_000) }
        return Way(begins, moves, (costs() - before).frames)
    }

    @Test
    fun a_notebook_opens() = Tablet(MORNING).use { tablet ->
        tablet.notebook("Physik", pages = 5)
        tablet.notebook("Geschichte", pages = 200)
        tablet.worksheet("Blatt", pages = 5)
        tablet.launch()
        val budget = Budget("A notebook opens")
        for (title in listOf("Physik", "Geschichte", "Blatt")) {
            // The first time some things are made that stay for as long as the app runs.
            tablet.press(title)
            tablet.back()
            val way = tablet.costOf(title)
            assertEquals(title, 1, tablet.canvases.size)
            tablet.back()
            budget.atMost("$title: composables", way.all, 440)
            budget.atMost("$title: composables once it moves", way.moves.all, 25, "Start goes when it is covered, and the picture that flew")
            budget.atMost("$title: frames", way.frames, 45)
            budget.atLeast("$title: composables", way.all, 200)
        }
        budget.check()
    }

    @Test
    fun another_tab_and_the_pages() = Tablet(MORNING).use { tablet ->
        val names = listOf("Physik", "Mathe", "Deutsch", "Englisch", "Biologie", "Chemie")
        for (name in names) tablet.notebook(name, pages = 5)
        tablet.launch()
        for (name in names) {
            tablet.press(name)
            if (name != names.last()) tablet.back()
        }
        for (name in names) tablet.press(name)
        val budget = Budget("Another tab, and the pages beside it")
        val tab = tablet.costOf("Deutsch")
        budget.atMost("another tab: composables", tab.all, 620)
        budget.atLeast("another tab: composables", tab.all, 200)
        repeat(2) { tablet.press("Seiten") }
        val come = tablet.costOf("Seiten")
        budget.atMost("the pages come: composables", come.all, 340)
        budget.atMost("the pages come: composables while they glide", come.moves.all, 0)
        val go = tablet.costOf("Seiten")
        budget.atMost("the pages go: composables", go.all, 170)
        budget.atMost("the pages go: composables while they glide", go.moves.all, 1, "the panel is let go of")
        budget.check()
    }

    private companion object {
        val MORNING = LocalDateTime.of(2026, 3, 2, 8, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        /** The first frames, and those in which the pages come from the disk. */
        const val BEGINS_MS = 80L
    }
}

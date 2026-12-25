package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Two notebooks with what pupils have in them: the pages of a book and what is written beside it. For looking at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
internal class SplitScreenshotTest : SplitPictures() {
    private fun stills(dark: Boolean) {
        val tone = if (dark) "_dark" else ""
        lay(SplitViewState(), dark)
        act { open(b.id) }
        rest()
        save("side_by_side$tone")
        act { activate(SplitSide.START); settleAt(1f / 3f) }
        rest()
        save("third$tone")
        compose.onNodeWithContentDescription(text(R.string.editor_pages)).performClick()
        rest()
        save("third_with_pages$tone")
    }

    @Test
    fun light() = stills(dark = false)

    @Test
    fun dark() = stills(dark = true)

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun upright() = stacked(dark = false)

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun uprightDark() = stacked(dark = true)

    private fun stacked(dark: Boolean) {
        val tone = if (dark) "_dark" else ""
        lay(SplitViewState(), dark)
        act { open(b.id) }
        rest()
        save("stacked$tone")
        act { activate(SplitSide.START); settleAt(2f / 3f) }
        rest()
        save("stacked_two_thirds$tone")
    }

    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun narrowest() {
        lay(SplitViewState())
        act { open(b.id) }
        rest()
        save("840")
    }

    @Test
    fun comingAndGoing() {
        lay(SplitViewState())
        act { open(b.id) }
        film("film_opening", watch(24, each = 2))
        rest()
        act { closeSide(SplitSide.START, own)?.let { own = it } }
        film("film_closing", watch(24, each = 2))
    }

    @Test
    fun changingPlaces() {
        lay(SplitViewState())
        act { open(b.id); settleAt(1f / 3f) }
        rest()
        act { swap() }
        val there = watch(8, each = 2)
        act { swap() }
        film("film_swapping_and_back", there + watch(16, each = 2))
    }

    @Test
    fun pulledToTheEdge() {
        lay(SplitViewState())
        act { open(b.id) }
        rest()
        val from = handle()
        touch(MotionEvent.ACTION_DOWN, from.x, from.y)
        val way = ArrayList<Bitmap>()
        pull(from, from.x + 200f, steps = 20) { if (it % 4 == 0) way += photo() }
        save("held")
        pull(Offset(from.x + 200f, from.y), from.x + 520f, steps = 32) { if (it % 4 == 0) way += photo() }
        touch(MotionEvent.ACTION_UP, from.x + 520f, from.y)
        film("film_resizing", way + watch(11, each = 2))
    }

    @Test
    fun anotherNotebookInAHalf() {
        lay(SplitViewState())
        act { open(b.id) }
        rest()
        val c = notebook("Chemie", PaperTemplate.RULED)
        act { own = put(c.id, SplitSide.START, own) }
        film("film_another", watch(8))
        rest()
        act { choose(SplitSide.END) }
        rest()
        save("choosing")
    }
}

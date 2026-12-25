package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the hand does with two notebooks: tabs, the chooser, the menus. For looking at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
internal class SplitTouchScreenshotTest : SplitPictures() {
    private val many = arrayOf("Chemie", "Vokabeln Englisch", "Geschichte", "Physik Praktikum", "Deutsch", "Informatik")

    /** Off the strip, through the bar and into a half, frame by frame. */
    private fun laying(dark: Boolean) {
        val tone = if (dark) "_dark" else ""
        lay(SplitViewState(), dark) { shelf("Chemie", "Geschichte") }
        hold("Analysis II")
        val way = ArrayList<Bitmap>()
        carry(Offset(940f, 420f), steps = 24) { if (it % 2 == 0) way += photo() }
        frame(20)
        way += photo()
        release()
        film("film_laid$tone", way + watch(23, each = 2))
        rest()
        way.clear()
        hold("Chemie")
        carry(Offset(300f, 420f), steps = 16) { if (it % 4 == 0) way += photo() }
        frame(20)
        way += photo()
        carry(Offset(700f, 40f), steps = 8) { if (it % 2 == 0) way += photo() }
        release()
        film("film_home$tone", way + watch(15, each = 2))
    }

    @Test
    fun laidIntoAHalf() = laying(dark = false)

    @Test
    fun laidIntoAHalfDark() = laying(dark = true)

    /** Thrown: nobody has seen yet what it would do when the finger is gone. */
    @Test
    fun thrownIntoAHalf() {
        lay(SplitViewState()) { shelf("Chemie", "Geschichte") }
        hold("Analysis II")
        val way = ArrayList<Bitmap>()
        carry(Offset(900f, 360f), steps = 7) { way += photo() }
        release()
        film("film_thrown", way + watch(21, each = 2))
    }

    private fun lifting(dark: Boolean) {
        val tone = if (dark) "_dark" else ""
        lay(SplitViewState(), dark) { shelf("Chemie", "Geschichte") }
        hold("Analysis II")
        save("tab_loose$tone")
        carry(Offset(500f, 110f))
        frame(30)
        save("tab_half_out$tone")
        carry(Offset(960f, 420f))
        frame(60)
        save("tab_over_right$tone")
        carry(Offset(300f, 420f))
        frame(60)
        save("tab_over_left$tone")
        release()
        rest()
        save("tab_laid$tone")
        hold("Chemie")
        carry(Offset(980f, 380f))
        pass(40)
        save("tab_over_split$tone")
        carry(Offset(980f, 40f))
        release()
        rest()
        pass(40)
        hold("Biologie LK")
        carry(Offset(250f, 380f))
        pass(40)
        save("tab_swaps$tone")
        release()
        rest()
    }

    @Test
    fun light() = lifting(dark = false)

    @Test
    fun dark() = lifting(dark = true)

    private fun asking(dark: Boolean) {
        val tone = if (dark) "_dark" else ""
        lay(SplitViewState(), dark) { shelf(*many, open = 2) }
        act { choose(SplitSide.END) }
        rest()
        pass(30)
        save("chooser$tone")
        awaitNode(hasText(text(R.string.editor_chooser_all)) and hasClickAction()).performClick()
        rest()
        save("chooser_all$tone")
        act { stopChoosing(); open(b.id) }
        frame(40)
        drawn()
        save("names$tone")
        rest()
        tapHandle()
        save("divider_menu$tone")
        touch(MotionEvent.ACTION_DOWN, 300f, 700f)
        frame(4)
        touch(MotionEvent.ACTION_UP, 300f, 700f)
        rest()
        hold("Analysis II")
        release()
        rest()
        save("half_menu$tone")
    }

    @Test
    fun choosing() = asking(dark = false)

    @Test
    fun choosingDark() = asking(dark = true)

    private fun tapHandle() {
        val at = handle()
        touch(MotionEvent.ACTION_DOWN, at.x, at.y)
        frame(4)
        touch(MotionEvent.ACTION_UP, at.x, at.y)
        rest()
    }

    /** The first of two notebooks has a name that fits nowhere, and there are six more tabs. */
    private fun longNames(dark: Boolean, name: String) {
        val tone = if (dark) "_dark" else ""
        lay(SplitViewState(), dark) {
            runBlocking {
                app.library.renameDocument(a.id, "Leistungskurs Biologie: Genetik und Evolution")
                app.library.renameDocument(b.id, "Analysis II, Vorlesung und Übungen")
            }
            shelf(*many)
        }
        act { open(b.id) }
        frame(44)
        drawn()
        save("${name}_named$tone")
        rest()
        act { settleAt(1f / 3f); swap() }
        frame(44)
        drawn()
        save("${name}_third_named$tone")
        rest()
        act { settleAt(0.5f) }
        compose.onNodeWithContentDescription(text(R.string.editor_pages)).performClick()
        rest()
        save("${name}_pages$tone")
    }

    @Test
    fun longNames() = longNames(dark = false, "long")

    @Test
    fun longNamesDark() = longNames(dark = true, "long")

    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun narrowest() = longNames(dark = false, "840")

    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun narrowestDark() = longNames(dark = true, "840")

    @Test
    fun theToolsElsewhere() {
        lay(SplitViewState())
        act { open(b.id); settleAt(1f / 3f) }
        rest()
        for (anchor in listOf(ToolbarAnchor.START, ToolbarAnchor.END, ToolbarAnchor.TOP)) {
            runBlocking { app.settings.update { it.copy(toolbarAnchor = anchor) } }
            rest()
            act { swap() }
            frame(50)
            drawn()
            save("tools_${anchor.name.lowercase()}")
        }
    }

    private fun upright(dark: Boolean) {
        val tone = if (dark) "_dark" else ""
        lay(SplitViewState(), dark) { shelf(*many, open = 2) }
        hold("Analysis II")
        carry(Offset(420f, 960f))
        pass(40)
        save("upright_tab_over_bottom$tone")
        carry(Offset(420f, 330f))
        frame(60)
        save("upright_tab_over_top$tone")
        release()
        pass(90)
        save("upright_named$tone")
        rest()
        tapHandle()
        save("upright_divider_menu$tone")
        touch(MotionEvent.ACTION_DOWN, 300f, 1100f)
        frame(4)
        touch(MotionEvent.ACTION_UP, 300f, 1100f)
        rest()
        act { choose(SplitSide.END) }
        rest()
        pass(30)
        save("upright_chooser$tone")
    }

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun upright() = upright(dark = false)

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun uprightDark() = upright(dark = true)

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun uprightLaid() {
        lay(SplitViewState()) { shelf("Chemie", "Geschichte") }
        hold("Analysis II")
        val way = ArrayList<Bitmap>()
        carry(Offset(420f, 930f), steps = 20) { if (it % 4 == 0) way += photo() }
        frame(20)
        way += photo()
        release()
        film("film_upright_laid", way + watch(18, each = 2), columns = 8)
    }

    /** The only notebook on screen goes to a side, and the other one asks. */
    @Test
    fun theOwnTab() {
        lay(SplitViewState()) { shelf("Chemie", "Geschichte") }
        hold("Biologie LK")
        val way = ArrayList<Bitmap>()
        carry(Offset(940f, 420f), steps = 20) { if (it % 4 == 0) way += photo() }
        for (i in 1..3) way += watch(1, each = 8)
        save("own_tab_over_right")
        release()
        film("film_own_tab", way + watch(16, each = 2))
    }
}

package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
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
    @Test
    fun laidIntoAHalf() {
        lay(SplitViewState()) { shelf("Chemie", "Geschichte") }
        hold("Analysis II")
        val way = ArrayList<Bitmap>()
        carry(Offset(940f, 420f), steps = 24) { if (it % 2 == 0) way += photo() }
        frame(20)
        way += photo()
        release()
        film("film_laid", way + watch(23, each = 2))
        rest()
        way.clear()
        hold("Chemie")
        carry(Offset(300f, 420f), steps = 16) { if (it % 4 == 0) way += photo() }
        frame(20)
        way += photo()
        carry(Offset(700f, 40f), steps = 8) { if (it % 2 == 0) way += photo() }
        release()
        film("film_home", way + watch(15, each = 2))
    }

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
        frame(60)
        save("tab_over_split$tone")
        carry(Offset(980f, 40f))
        release()
        rest()
        hold("Biologie LK")
        carry(Offset(250f, 380f))
        frame(60)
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
        save("chooser$tone")
        awaitNode(hasText(text(R.string.editor_chooser_all)) and hasClickAction()).performClick()
        rest()
        save("chooser_all$tone")
        act { stopChoosing(); open(b.id) }
        frame(40)
        save("names$tone")
        rest()
        val at = handle()
        touch(android.view.MotionEvent.ACTION_DOWN, at.x, at.y)
        frame(4)
        touch(android.view.MotionEvent.ACTION_UP, at.x, at.y)
        rest()
        save("divider_menu$tone")
        touch(android.view.MotionEvent.ACTION_DOWN, 300f, 700f)
        frame(4)
        touch(android.view.MotionEvent.ACTION_UP, 300f, 700f)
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
}

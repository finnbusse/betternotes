package de.finnbusse.betternotes.feature.window

import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The search: before anything was typed, with what it finds, and with nothing. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Windows.TABLET)
internal class SearchWindowTest : WindowWalk() {
    @Test
    fun tablet() = search("tablet")

    @Test
    @Config(qualifiers = Windows.PHONE)
    fun phone() = search("phone")

    @Test
    @Config(qualifiers = Windows.SMALL_UPRIGHT)
    fun smallUpright() = search("small_upright", dark = false)

    @Test
    @Config(qualifiers = Windows.SMALL_LYING)
    fun smallLying() = search("small_lying", dark = false)

    @Test
    @Config(qualifiers = Windows.TABLET_ENGLISH)
    fun tabletEnglish() = search("tablet_english_large", fontScale = 1.3f)

    private fun search(name: String, dark: Boolean = true, fontScale: Float = 1f) {
        library.fill()
        walk(name, "search", dark, fontScale) {
            fun height(title: Int) = nodes(said(title)).first().boundsInRoot.top
            var middle = 0f
            fun open() {
                closeAll()
                hand(start(MainActivity.ACTION_SEARCH))
            }
            part("before anything was typed", ::open) {
                keep(200, "search")
                middle = height(R.string.search_idle_title)
                keyboard(340)
                keep(201, "search_with_keyboard")
                keyboard(0)
            }
            part("something is found", ::open) {
                type("Energie")
                await(containing("Zellatmung liefert"))
                keep(202, "search_found")
                keyboard(340)
                keep(203, "search_found_with_keyboard")
                if (isPhone) assertEquals("the list goes on down to the keyboard", activity.window.decorView.height - activity.dp(340f), nodes(hasScrollToNodeAction()).single().boundsInRoot.bottom, 1f)
                keyboard(0)
                searchKey()
                toTheEnd()
                keep(204, "search_found_scrolled")
            }
            part("a title is found", ::open) {
                type("Weimar", replace = true)
                await(containing(PupilsLibrary.ENDLESS))
                keep(205, "search_found_title")
                searchKey()
            }
            part("nothing is found", ::open) {
                type("Photosynthese", replace = true)
                await(R.string.search_none_title)
                keep(206, "search_nothing")
                // One line of text less, so a little lower.
                assertEquals("both stand in the middle of the pane", middle, height(R.string.search_none_title), activity.dp(24f))
            }
            part("what was searched before", ::open) {
                if (isThere(R.string.search_clear)) tap(R.string.search_clear)
                await(R.string.search_recent)
                keep(207, "search_recent")
            }
            part("handwriting cannot be read yet", {
                backend.downloadedTags.clear()
                app.handwriting.refreshStatus()
                open()
            }) {
                keep(208, "search_model")
            }
        }
    }
}

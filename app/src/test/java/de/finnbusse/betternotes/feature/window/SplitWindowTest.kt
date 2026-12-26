package de.finnbusse.betternotes.feature.window

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasTestTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.SPLIT_DIVIDER_TAG
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import de.finnbusse.betternotes.testing.pretendAudio
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Two notebooks in one window, and the ways to them. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Windows.TABLET)
internal class SplitWindowTest : WindowWalk() {
    @Before
    fun fillTablet() {
        library.fill()
        library.openTabs()
        runBlocking { app.settings.updateToolState { ToolState() } }
    }

    @Test
    fun tablet() = split("tablet")

    @Test
    @Config(qualifiers = Windows.SMALL_UPRIGHT)
    fun smallUpright() = split("small_upright", dark = false)

    @Test
    @Config(qualifiers = Windows.SMALL_LYING)
    fun smallLying() = split("small_lying", dark = false)

    @Test
    @Config(qualifiers = Windows.TABLET_ENGLISH)
    fun tabletEnglish() = split("tablet_english_large", fontScale = 1.3f)

    private val stacked: Boolean get() = context.resources.configuration.run { screenHeightDp > screenWidthDp }
    private val divider = named("the divider", hasTestTag(SPLIT_DIVIDER_TAG))

    private fun open() {
        closeAll()
        runBlocking { app.settings.update { it.copy(pagePanelOpen = false) } }
        hand(start(MainActivity.ACTION_NOTES))
        val id = library.id(PupilsLibrary.PHYSICS)
        hand(start(MainActivity.ACTION_OPEN, MainActivity.EXTRA_DOC_ID to id))
        awaitEditor(id)
        rest()
    }

    private fun tab(title: String) = named("the tab „$title“", said(title) and atTop())

    /** [WidgetTestLibrary.BIOLOGY] stands beside the notebook that was open. */
    private fun two() {
        open()
        hold(tab(WidgetTestLibrary.BIOLOGY), first = true)
        tap(if (stacked) R.string.editor_split_open_bottom else R.string.editor_split_open_right)
        awaitEditor(library.id(WidgetTestLibrary.BIOLOGY))
        rest()
    }

    /** The divider is taken to [share] of the window. */
    private fun divide(share: Float) {
        way += "the divider to ${(share * 100).toInt()} %"
        val at = middle(divider)
        val metrics = activity.resources.displayMetrics
        drag(at, if (stacked) at.copy(y = metrics.heightPixels * share) else at.copy(x = metrics.widthPixels * share), held = false)
    }

    private fun split(name: String, dark: Boolean = true, fontScale: Float = 1f) = walk(name, "split", dark, fontScale, set = { it.copy(pagePanelExpanded = true) }) {
        part("choosing a second notebook", ::open) {
            tap(R.string.action_more)
            tap(R.string.editor_split_choose)
            keep(700, "chooser")
            tap(R.string.editor_chooser_all)
            keep(701, "chooser_all")
        }
        part("a tab is carried onto a half", ::open) {
            way += "drag the tab „${WidgetTestLibrary.BIOLOGY}“ onto the second half"
            val metrics = activity.resources.displayMetrics
            val half = Offset(metrics.widthPixels * (if (stacked) 0.5f else 0.8f), metrics.heightPixels * (if (stacked) 0.8f else 0.5f))
            drag(middle(tab(WidgetTestLibrary.BIOLOGY)), half) {
                // The halves make room for a tab that lingers.
                letPass(1_000)
                keep(702, "tab_over_a_half")
            }
            awaitEditor(library.id(WidgetTestLibrary.BIOLOGY))
            keep(703, "two")
        }
        part("the menu of the divider", ::two) {
            tap(divider)
            keep(704, "divider_menu")
        }
        part("the menus of the tabs", ::two) {
            hold(tab(PupilsLibrary.PHYSICS), first = true)
            keep(705, "tab_menu")
            back()
            hold(tab(WidgetTestLibrary.ANALYSIS), first = true)
            keep(706, "tab_menu_of_a_third")
        }
        part("the menu of the editor", ::two) {
            tap(R.string.action_more)
            keep(707, "more")
        }
        part("the divider at its places", ::two) {
            divide(0.34f)
            keep(708, "divider_a_third")
            divide(0.66f)
            keep(709, "divider_two_thirds")
        }
        part("with the pages beside them", ::two) {
            // The halves have said whose they are, and only the numbers are left.
            letPass(3_000)
            tap(R.string.editor_pages)
            keep(711, "two_with_the_pages")
            tap(R.string.editor_tool_pen)
            keep(712, "two_with_the_pages_pen")
        }
        part("a tool", ::two) {
            tap(R.string.editor_tool_pen)
            keep(710, "two_pen")
        }
        part("a recording in the other notebook", ::two) {
            app.pretendAudio(AudioState.Recording(library.id(WidgetTestLibrary.BIOLOGY), "r", 0, 134_000, 0.6f))
            keep(713, "two_recording")
            app.pretendAudio(AudioState.Idle)
        }
        part("the toolbar at the side", {
            runBlocking { app.settings.update { it.copy(toolbarAnchor = ToolbarAnchor.START) } }
            two()
        }) {
            keep(714, "two_toolbar_start")
            runBlocking { app.settings.update { it.copy(toolbarAnchor = ToolbarAnchor.TOP) } }
        }
        part("another notebook instead", ::two) {
            hold(tab(PupilsLibrary.PHYSICS), first = true)
            tap(R.string.editor_split_another)
            keep(715, "chooser_instead")
        }
        part("only one again", ::two) {
            tap(divider)
            tap(if (stacked) R.string.editor_split_only_top_hint else R.string.editor_split_only_left_hint)
            keep(716, "one_again")
        }
        if (stacked) besideThePages()
    }

    /** An upright tablet has room for few names, and beside the panel of the pages for one: the others are behind "+" there. */
    private fun besideThePages() {
        part("a name that was out of sight", ::open) {
            hold(tab(WidgetTestLibrary.BIOLOGY))
            await(R.string.editor_split_open_bottom)
            keep(717, "tab_menu_of_one_out_of_sight")
        }
        part("the only name beside the pages", {
            open()
            tap(R.string.editor_pages)
        }) {
            assertFalse(isThere(tab(WidgetTestLibrary.BIOLOGY)))
            hold(tab(PupilsLibrary.PHYSICS), first = true)
            await(R.string.action_rename)
            keep(718, "tab_menu_beside_the_pages")
            back()
            tap(R.string.editor_tab_open)
            await(said(WidgetTestLibrary.BIOLOGY))
            keep(719, "the_others_behind_the_plus")
            tap(said(WidgetTestLibrary.BIOLOGY))
            awaitEditor(library.id(WidgetTestLibrary.BIOLOGY))
        }
    }
}

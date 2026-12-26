package de.finnbusse.betternotes.feature.editor

import android.view.MotionEvent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the handle between two notebooks and their names in the tab strip offer. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitMenusE2ETest : SplitTouchBase() {
    private fun two(fraction: Float = 0.5f) {
        open(SplitViewState())
        act { open(b.id); settleAt(fraction) }
        rest()
    }

    private fun tap(x: Float, y: Float) {
        touch(MotionEvent.ACTION_DOWN, x, y)
        frame(3)
        touch(MotionEvent.ACTION_UP, x, y)
        frame()
    }

    private fun tapHandle() = handle().let { tap(it.x, it.y) }

    private fun openMenu() {
        tapHandle()
        rest()
        assertTrue(menuIsOpen())
    }

    /** A row of a menu says what is written on it, a tile of the divider's one the whole sentence. */
    private fun entry(name: String) = hasClickAction() and (hasText(name) or hasContentDescription(name))
    private fun isThere(name: String) = compose.onAllNodes(entry(name)).fetchSemanticsNodes().isNotEmpty()
    private fun menuIsOpen() = isThere("Hefte tauschen")
    private fun shown() = canvases().map { it.controller.docId }
    private fun titles() = runBlocking { app.library.observeTabs().first().map { it.docId } }

    private fun choose(name: String) {
        compose.onNode(entry(name)).performClick()
        rest()
        assertFalse("the menu is gone", menuIsOpen())
    }

    private fun menuOf(title: String) {
        hold(title)
        release()
        rest()
        assertTrue(menuIsOpen())
    }

    @Test
    fun theHandleShowsOneNotebookAloneOrTheOtherWayRound() {
        two()
        val first = of(a.id)!!
        val second = of(b.id)!!
        openMenu()
        assertTrue(isThere("Nur das linke Heft zeigen") && isThere("Nur das rechte Heft zeigen"))
        assertTrue("a tap on the handle is none on a page", split.secondActive)
        choose("Hefte tauschen")
        assertEquals(listOf(b.id, a.id), shown())
        openMenu()
        choose("Nur das rechte Heft zeigen")
        assertSame(first, canvases().single())
        assertEquals(1280, first.width)
        assertFalse(split.isSplit)
        act { open(b.id) }
        rest()
        openMenu()
        choose("Nur das linke Heft zeigen")
        assertSame(first, canvases().single())
        assertFalse(split.isSplit)
        assertTrue("what is not shown is still a tab", b.id in titles() && second !== first)
    }

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun uprightItSpeaksOfAboveAndBelow() {
        two()
        val handle = handle().y
        openMenu()
        assertTrue(isThere("Nur das obere Heft zeigen") && isThere("Nur das untere Heft zeigen"))
        val first = compose.onNode(entry("Hefte tauschen")).fetchSemanticsNode().boundsInWindow
        assertTrue("it hangs below the line, the bar of the upper notebook stays in sight: $first, $handle", first.top > handle)
        choose("Nur das untere Heft zeigen")
        assertEquals(listOf(b.id), shown())
        assertEquals(1280, canvases().single().height)
    }

    /** Twice, and both are as large as each other: of the menu nothing stays. */
    @Test
    fun twoTapsMakeHalves() {
        two(fraction = 1f / 3f)
        tapHandle()
        frame(4)
        tapHandle()
        rest()
        assertEquals(0.5f, split.fraction, 0.001f)
        assertFalse(menuIsOpen())
        assertEquals(634, of(a.id)!!.width)
        // halves already: nothing moves, and nothing is left open either
        tapHandle()
        frame(4)
        tapHandle()
        rest()
        assertEquals(0.5f, split.fraction, 0.001f)
        assertFalse(menuIsOpen())
    }

    /** The touch that closes the menu only closes it: the other half does not become the active one. */
    @Test
    fun aFingerElsewhereOnlyClosesIt() {
        two()
        val page = placeOf(of(a.id)!!)
        openMenu()
        tap(page.center.x, page.center.y + 200f)
        rest()
        assertFalse(menuIsOpen())
        assertTrue(split.secondActive)
        tap(page.center.x, page.center.y + 200f)
        rest()
        assertFalse("the next one means the page", split.secondActive)
    }

    /** Nobody who writes has to close something first. */
    @Test
    fun aPenWritesAtOnce() {
        two()
        openMenu()
        write(of(a.id)!!, line(420f)) { frame() }
        waitUntil(message = "written") { frame(); count(of(a.id)!!) == 1 }
        rest()
        assertFalse(menuIsOpen())
        assertFalse(split.secondActive)
    }

    @OptIn(ExperimentalComposeUiApi::class, ExperimentalTestApi::class)
    @Test
    fun aKeyOpensItAndGoesOnInIt() {
        two()
        compose.runOnUiThread { assertTrue(keys.requestInputMode(InputMode.Keyboard)) }
        val divider = compose.onNodeWithTag(SPLIT_DIVIDER_TAG)
        divider.requestFocus()
        divider.performKeyInput { pressKey(Key.Enter) }
        rest()
        val onlyLeft = compose.onNode(hasContentDescription("Nur das linke Heft zeigen"))
        assertEquals(true, onlyLeft.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused))
        onlyLeft.performKeyInput { pressKey(Key.Enter) }
        rest()
        assertEquals(listOf(a.id), shown())
    }

    /** What a finger finds on the handle a screen reader finds there too. */
    @Test
    fun aScreenReaderOpensItWithATap() {
        two()
        val click = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)!!
        assertEquals("Aufteilung ändern", click.label)
        compose.runOnUiThread { assertTrue(click.action!!()) }
        rest()
        for (what in listOf("Nur das linke Heft zeigen", "Hefte tauschen", "Nur das rechte Heft zeigen")) {
            assertEquals(what, 1, compose.onAllNodes(hasContentDescription(what)).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun theNameOfAHalfShowsItAlone() {
        two()
        menuOf("Vokabeln")
        choose("Nur dieses Heft zeigen")
        assertEquals(listOf(b.id), shown())
        assertFalse(split.isSplit)
        assertEquals(listOf(a.id, b.id).sorted(), titles().sorted())
    }

    @Test
    fun theNameOfAHalfAsksForAnotherNotebook() {
        two()
        val first = of(a.id)!!
        menuOf("Mechanik")
        choose("Anderes Heft wählen")
        assertEquals(SplitSide.START, split.choosing)
        assertSame(right(), canvases().last())
        // nothing else is wanted: it is still there
        act { stopChoosing() }
        rest()
        assertSame(first, of(a.id))
    }

    @Test
    fun theNameOfAHalfChangesPlacesAndClosesItsTab() {
        two()
        menuOf("Vokabeln")
        choose("Hefte tauschen")
        assertEquals(listOf(b.id, a.id), shown())
        menuOf("Vokabeln")
        // the cross in the capsule is called the same
        compose.onNode(hasText("Tab schließen") and hasClickAction()).performClick()
        waitUntil(message = "closed") { frame(); titles() == listOf(a.id) }
        rest()
        assertEquals(listOf(a.id), shown())
        assertEquals(1280, canvases().single().width)
        assertNull(split.secondDocId)
    }

    /** The cross in the capsule closes the active one of the two; the other one gets the whole window, on its way there. */
    @Test
    fun theCrossOfThePair() {
        two()
        val stays = of(a.id)!!
        compose.onNode(hasContentDescription("Tab schließen")).performClick()
        waitUntil(message = "closed") { frame(); titles() == listOf(a.id) }
        val widths = HashSet<Int>()
        repeat(40) { frame(); widths += stays.width }
        assertTrue("$widths", widths.count { it in 635..1279 } > 3)
        rest()
        assertSame(stays, canvases().single())
        assertEquals(1280, stays.width)
    }
}

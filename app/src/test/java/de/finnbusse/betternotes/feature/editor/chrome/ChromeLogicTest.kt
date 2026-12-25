package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.data.SearchHit
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure logic of the editor chrome: colours, snapping, placement, search parsing, shortcuts. */
class ChromeLogicTest {

    // ------------------------------------------------------------------ colour

    @Test
    fun hsvRoundTripKeepsColours() {
        listOf(0xFF1F1F1F, 0xFF1B4FD8, 0xFFD9483B, 0xFF1E8E5A, 0xFFFFE14D, 0xFFFFFFFF, 0xFF000000).forEach { argb ->
            val color = argb.toInt()
            assertEquals(color, hsvToArgb(argbToHsv(color)))
        }
    }

    @Test
    fun hsvOfPrimaries() {
        assertEquals(0f, argbToHsv(0xFFFF0000.toInt()).hue, 0.01f)
        assertEquals(120f, argbToHsv(0xFF00FF00.toInt()).hue, 0.01f)
        assertEquals(240f, argbToHsv(0xFF0000FF.toInt()).hue, 0.01f)
        assertEquals(0f, argbToHsv(0xFF808080.toInt()).saturation, 0.001f)
    }

    @Test
    fun hexParsing() {
        assertEquals(0xFF1B4FD8.toInt(), parseHexColor("#1B4FD8"))
        assertEquals(0xFF1B4FD8.toInt(), parseHexColor("1b4fd8"))
        assertEquals(0xFFFFAA00.toInt(), parseHexColor("fa0"))
        assertEquals(0xFF123456.toInt(), parseHexColor("80123456"))
        assertNull(parseHexColor("12345"))
        assertNull(parseHexColor("zzzzzz"))
        assertEquals("1B4FD8", colorToHex(0xFF1B4FD8.toInt()))
    }

    @Test
    fun recentColoursAreUniqueAndBounded() {
        var recents = emptyList<Int>()
        (1..12).forEach { recents = addRecentColor(recents, 0xFF000000.toInt() + it) }
        assertEquals(8, recents.size)
        assertEquals(0xFF00000C.toInt(), recents.first())
        recents = addRecentColor(recents, 0xFF000008.toInt())
        assertEquals(0xFF000008.toInt(), recents.first())
        assertEquals(8, recents.size)
        assertEquals(recents.size, recents.distinct().size)
    }

    @Test
    fun contrastPicksReadableInk() {
        assertEquals(0xFFFFFFFF.toInt(), contrastOn(0xFF1F1F1F.toInt()))
        assertEquals(0xFF1F1F1F.toInt(), contrastOn(0xFFFFE14D.toInt()))
    }

    @Test
    fun presetsMatchWithinTolerance() {
        val presets = listOf(0.8f, 1.4f, 2.6f)
        assertEquals(1, matchingPreset(presets, 1.42f))
        assertEquals(-1, matchingPreset(presets, 2.0f))
        assertEquals(1.2f, roundWidth(1.23f), 0.0001f)
    }

    // ------------------------------------------------------------------- dock

    private val window = IntSize(1280, 800)

    @Test
    fun toolbarSnapsToNearestEdge() {
        assertEquals(ToolbarAnchor.BOTTOM, nearestAnchor(Offset(640f, 700f), window, ToolbarAnchor.BOTTOM))
        assertEquals(ToolbarAnchor.TOP, nearestAnchor(Offset(640f, 100f), window, ToolbarAnchor.BOTTOM))
        assertEquals(ToolbarAnchor.START, nearestAnchor(Offset(60f, 400f), window, ToolbarAnchor.BOTTOM))
        assertEquals(ToolbarAnchor.END, nearestAnchor(Offset(1230f, 400f), window, ToolbarAnchor.BOTTOM))
        assertEquals(ToolbarAnchor.END, nearestAnchor(Offset(60f, 400f), window, ToolbarAnchor.BOTTOM, rtl = true))
        // On a phone the grip lies in the zone of the side: straight up means the top.
        assertEquals(ToolbarAnchor.TOP, nearestAnchor(Offset(60f, 100f), window, ToolbarAnchor.BOTTOM, without = ToolbarAnchor.START))
        assertEquals(ToolbarAnchor.END, nearestAnchor(Offset(1230f, 100f), window, ToolbarAnchor.BOTTOM, without = ToolbarAnchor.START))
    }

    @Test
    fun snappingHasHysteresis() {
        // Just above the middle: stays at the bottom when it already is there, otherwise goes up.
        val nearMiddle = Offset(640f, 392f)
        assertEquals(ToolbarAnchor.BOTTOM, nearestAnchor(nearMiddle, window, ToolbarAnchor.BOTTOM))
        assertEquals(ToolbarAnchor.TOP, nearestAnchor(nearMiddle, window, ToolbarAnchor.TOP))
    }

    @Test
    fun restingPlacesRespectReservedAreas() {
        val size = IntSize(600, 56)
        assertEquals(IntOffset(340, 728), restingOffset(ToolbarAnchor.BOTTOM, window, size, 16, 80, 16))
        assertEquals(IntOffset(340, 80), restingOffset(ToolbarAnchor.TOP, window, size, 16, 80, 16))
        val column = IntSize(56, 400)
        assertEquals(IntOffset(16, 80 + (800 - 16 - 80 - 400) / 2), restingOffset(ToolbarAnchor.START, window, column, 16, 80, 16))
        assertEquals(1280 - 56 - 16, restingOffset(ToolbarAnchor.END, window, column, 16, 80, 16).x)
        assertEquals(1280 - 56 - 16, restingOffset(ToolbarAnchor.START, window, column, 16, 80, 16, rtl = true).x)
    }

    @Test
    fun toolsStayWhereTheyAreWhateverToolIsActive() {
        val pen = IntSize(740, 56)
        val lasso = IntSize(500, 56)
        val left = restingOffset(ToolbarAnchor.BOTTOM, window, pen, 16, 80, 16, length = 740).x
        assertEquals(270, left)
        assertEquals(left, restingOffset(ToolbarAnchor.BOTTOM, window, lasso, 16, 80, 16, length = 740).x)
        // Right to left the first tool is at the other end, and that end stays.
        val right = restingOffset(ToolbarAnchor.BOTTOM, window, lasso, 16, 80, 16, rtl = true, length = 740).x + lasso.width
        assertEquals(270 + 740, right)
        // Collapsed there is one button, in the middle.
        val button = IntSize(56, 56)
        assertEquals((1280 - 56) / 2, restingOffset(ToolbarAnchor.BOTTOM, window, button, 16, 80, 16, length = 56).x)
        val column = restingOffset(ToolbarAnchor.START, window, IntSize(56, 500), 16, 80, 16, length = 600)
        assertEquals(80 + (800 - 16 - 80 - 600) / 2, column.y)
    }

    @Test
    fun toolbarLayoutDependsOnTheWindowAlone() {
        val states = Tool.entries.map { ToolState(active = it) }
        for (vertical in listOf(false, true)) for (size in listOf(360.dp, 412.dp, 640.dp, 800.dp, 1280.dp)) {
            assertEquals(1, states.map { toolbarLayout(vertical, size, size, it) }.distinct().size)
        }
        assertTrue(toolbarLayout(false, 1248.dp, 800.dp, ToolState()).single)
        assertFalse(toolbarLayout(false, 396.dp, 800.dp, ToolState()).single)
        val phone = toolbarLayout(false, 396.dp, 800.dp, ToolState())
        assertTrue("all tools fit on a phone: $phone", phone.length <= 396.dp && phone.length == phone.tools)
    }

    // ---------------------------------------------------------------- popover

    @Test
    fun popoverOpensAboveBottomToolbarAndStaysInside() {
        val toolbar = IntRect(340, 728, 940, 784)
        val button = IntRect(352, 734, 396, 778)
        val placement = placePopover(button, toolbar, IntSize(344, 400), window, PopoverSide.ABOVE, margin = 16, gap = 12)
        assertEquals(PopoverSide.ABOVE, placement.side)
        assertEquals(728 - 12 - 400, placement.offset.y)
        assertEquals(374 - 172, placement.offset.x)
        // Grows out of the button: the pivot lies below the popover's bottom edge.
        assertTrue(placement.originY > 1f)
    }

    @Test
    fun popoverIsPushedBackFromTheEdge() {
        val toolbar = IntRect(16, 200, 72, 600)
        val button = IntRect(22, 206, 66, 250)
        val placement = placePopover(button, toolbar, IntSize(344, 500), window, PopoverSide.END, margin = 16, gap = 12)
        assertEquals(72 + 12, placement.offset.x)
        assertTrue(placement.offset.y >= 16)
    }

    @Test
    fun popoverFlipsWhenThereIsNoRoom() {
        val anchor = IntRect(600, 20, 644, 64)
        val placement = placePopover(anchor, anchor, IntSize(288, 400), window, PopoverSide.ABOVE, margin = 16, gap = 12)
        assertEquals(PopoverSide.BELOW, placement.side)
        assertEquals(64 + 12, placement.offset.y)
    }

    /** What is too high for the room beside a toolbar scrolls, and the toolbar stays in sight. */
    @Test
    fun aHighPopoverEndsBeforeTheToolbar() {
        fun highest(avoid: IntRect, side: PopoverSide) = highestPopover(avoid, window.height, side, margin = 16, gap = 12, topMargin = 16)
        assertEquals(728 - 12 - 16, highest(IntRect(340, 728, 940, 784), PopoverSide.ABOVE))
        assertEquals(800 - 16 - 72 - 12, highest(IntRect(340, 16, 940, 72), PopoverSide.BELOW))
        assertEquals("beside it there is all of the window", 800 - 32, highest(IntRect(16, 200, 72, 600), PopoverSide.END))
        assertEquals("below a finger in the middle too", 800 - 32, highest(IntRect(600, 400, 600, 400), PopoverSide.BELOW))
    }

    @Test
    fun contextBarPrefersAboveThenBelow() {
        val bar = IntSize(320, 56)
        val middle = IntRect(400, 300, 700, 420)
        assertEquals(IntOffset(390, 300 - 16 - 56), placeContextBar(middle, bar, window, 8, 16, 72, 0))
        // Above a selection it leaves the knob that turns it free; below there is none.
        assertEquals(300 - 44 - 56, placeContextBar(middle, bar, window, 8, 16, 72, 0, gapAbove = 44).y)
        assertEquals(200 + 16, placeContextBar(IntRect(400, 150, 700, 200), bar, window, 8, 16, 72, 0, gapAbove = 44).y)
        val nearTop = IntRect(400, 90, 700, 200)
        assertEquals(200 + 16, placeContextBar(nearTop, bar, window, 8, 16, 72, 0).y)
        val huge = IntRect(-200, -50, 2000, 900)
        val placed = placeContextBar(huge, bar, window, 8, 16, 72, 0)
        assertTrue(placed.y >= 80 && placed.y + 56 <= 800 - 8)
        assertTrue(placed.x >= 8 && placed.x + 320 <= 1280 - 8)
    }

    // ----------------------------------------------------------------- search

    @Test
    fun snippetMarkersBecomeRanges() {
        val snippet = "die ${SearchHit.HIT_START}Ableitung${SearchHit.HIT_END} von f\nund ${SearchHit.HIT_START}Abl${SearchHit.HIT_END}"
        val parsed = parseSnippet(snippet)
        assertEquals("die Ableitung von f und Abl", parsed.text)
        assertEquals(listOf(4..12, 24..26), parsed.hits)
    }

    @Test
    fun regionsMatchQueryPrefixes() {
        val json = """[{"s":"Die","l":10,"t":10,"r":40,"b":30},{"s":"Ableitung,","l":50,"t":10,"r":150,"b":30},{"s":"Integral","l":10,"t":40,"r":90,"b":60}]"""
        val hits = matchingRegions(json, "abl int")
        assertEquals(listOf("Ableitung,", "Integral"), hits.map { it.s })
        assertEquals(50f, hits.first().l, 0f)
        assertTrue(matchingRegions(json, "  ").isEmpty())
        assertTrue(matchingRegions("not json", "abl").isEmpty())
        assertTrue(matchingRegions(null, "abl").isEmpty())
    }

    // -------------------------------------------------------------- shortcuts

    @Test
    fun keyboardShortcuts() {
        assertEquals(EditorShortcut.UNDO, shortcutFor(Key.Z, ctrl = true, shift = false, textEditing = false))
        assertEquals(EditorShortcut.REDO, shortcutFor(Key.Z, ctrl = true, shift = true, textEditing = false))
        assertEquals(EditorShortcut.REDO, shortcutFor(Key.Y, ctrl = true, shift = false, textEditing = false))
        assertEquals(EditorShortcut.COPY, shortcutFor(Key.C, ctrl = true, shift = false, textEditing = false))
        assertEquals(EditorShortcut.CUT, shortcutFor(Key.X, ctrl = true, shift = false, textEditing = false))
        assertEquals(EditorShortcut.PASTE, shortcutFor(Key.V, ctrl = true, shift = false, textEditing = false))
        assertEquals(EditorShortcut.DELETE, shortcutFor(Key.Delete, ctrl = false, shift = false, textEditing = false))
        assertEquals(EditorShortcut.ESCAPE, shortcutFor(Key.Escape, ctrl = false, shift = false, textEditing = true))
        // While typing, the keys belong to the text field.
        assertNull(shortcutFor(Key.Z, ctrl = true, shift = false, textEditing = true))
        assertNull(shortcutFor(Key.Delete, ctrl = false, shift = false, textEditing = true))
        assertNull(shortcutFor(Key.C, ctrl = false, shift = false, textEditing = false))
    }

    @Test
    fun onlyPlainLinksMayBeOpened() {
        assertEquals("https", safeScheme(" https://example.org/a "))
        assertEquals("mailto", safeScheme("MAILTO:someone@example.org"))
        assertEquals("tel", safeScheme("tel:+4930123456"))
        assertNull(safeScheme("intent://scan/#Intent;scheme=zxing;end"))
        assertNull(safeScheme("file:///data/data/x"))
        assertNull(safeScheme("content://media/1"))
        assertNull(safeScheme("javascript:alert(1)"))
        assertNull(safeScheme("example.org"))
        assertNull(safeScheme("https:"))
    }

    // ------------------------------------------------------------------ pages

    @Test
    fun movingKeepsAllElements() {
        assertEquals(listOf(2, 1, 3, 4), listOf(1, 2, 3, 4).moved(1, 0))
        assertEquals(listOf(1, 3, 4, 2), listOf(1, 2, 3, 4).moved(1, 3))
        assertEquals(listOf(1, 2, 3, 4), listOf(1, 2, 3, 4).moved(9, 0))
    }

    @Test
    fun exportRanges() {
        assertNull(exportPageIds(ExportRange.ALL, "p3", listOf("p1")))
        assertEquals(listOf("p3"), exportPageIds(ExportRange.CURRENT, "p3", null))
        assertEquals(listOf("p1", "p2"), exportPageIds(ExportRange.SELECTION, "p3", listOf("p1", "p2")))
        assertEquals(listOf("p2", "p4"), exportPageIds(ExportRange.TODAY, "p3", null, today = listOf("p2", "p4")))
        assertTrue(exportPageIds(ExportRange.CURRENT, null, null)!!.isEmpty())
    }

    @Test
    fun paperSpacingPresets() {
        assertTrue(spacingPresets(PaperTemplate.BLANK).isEmpty())
        val ruled = spacingPresets(PaperTemplate.RULED)
        assertEquals(listOf("7", "9", "11"), ruled.map(::spacingMillimetres))
        // The template's default spacing is one of the presets.
        assertTrue(ruled.any { kotlin.math.abs(it - PaperTemplate.RULED.defaultSpacing) < 0.1f })
        assertEquals("1.6", spacingMillimetres(spacingPresets(PaperTemplate.MUSIC).first()).replace(',', '.'))
    }

    @Test
    fun textSizeStepper() {
        assertEquals(16f, stepTextSize(14f, up = true), 0f)
        assertEquals(12f, stepTextSize(14f, up = false), 0f)
        assertEquals(14f, stepTextSize(13f, up = true), 0f)
        assertEquals(TextSizes.last(), stepTextSize(500f, up = true), 0f)
        assertEquals(TextSizes.first(), stepTextSize(1f, up = false), 0f)
    }

    @Test
    fun stickerCatalogueIsConsistent() {
        val ids = StickerCatalog.all.map { it.id }
        assertEquals(36, ids.size)
        assertEquals(ids.size, ids.distinct().size)
        assertEquals(ids.size, StickerCatalog.all.map { it.drawable }.distinct().size)
        assertEquals("sticker:star", StickerCatalog.asset(StickerCatalog.all.first { it.id == "star" }))
        assertNull(StickerCatalog.drawableFor("does_not_exist"))
        assertFalse(StickerCatalog.categories.any { it.stickers.isEmpty() })
    }
}

package de.finnbusse.betternotes.feature.window

import android.graphics.Rect as AndroidRect
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What is true of every picture of the app, whatever it shows. */
internal enum class WindowRule {
    /** What can be read or tapped lies inside the window, unless it can be scrolled there. */
    INSIDE,

    /** A text that has no room ends with an ellipsis. */
    WHOLE,

    /** Two things that can be tapped do not lie on each other within one surface. */
    APART,

    /** No surface lies on something that can be tapped, unless it is a menu, a sheet or a dialog. */
    CLEAR,

    /** What can be tapped is large enough, with the room around it that is nobody else's. */
    REACH,

    /** What can be tapped says what it does. */
    NAMED,
}

/** [rule] does not hold for [what]; [measure] says by how much, in dp. */
internal data class Finding(val rule: WindowRule, val what: String, val measure: String)

/**
 * Everything on the display at one moment, as the semantics of its windows tell it; places in dp of the display.
 * What is said in [goesWithTheList] stands beside a list and is scrolled with it, as if it were in it.
 */
internal class WindowContents(texts: List<SemanticsNode>, taps: List<SemanticsNode>, private val density: Float, private val width: Float, private val height: Float, private val goesWithTheList: Set<String> = emptySet()) {
    /** One thing of a window: [seen] is what is left of its [place] once its parents have cut it off. */
    inner class Thing(val node: SemanticsNode) {
        val root: RootForTest? = node.root
        val window: View? = (root as? ViewRootForTest)?.view
        private val corner = window?.let(::cornerOf) ?: IntArray(2)
        val seen: Rect = node.boundsInRoot.onDisplay()

        /** Of something that is turned, the position is another corner; as long as nothing cuts it off, what is seen of it is its place. */
        val place: Rect = when {
            node.boundsInRoot.width >= node.size.width - 1 && node.boundsInRoot.height >= node.size.height - 1 -> seen
            else -> node.positionInRoot.let { at -> Rect(at.x, at.y, at.x + node.size.width, at.y + node.size.height) }.onDisplay()
        }
        val touched: Rect = node.touchBoundsInRoot.onDisplay()
        val ancestors: List<SemanticsNode> = generateSequence(node.parent) { it.parent }.toList()
        val scrolls: Boolean = node.said() in goesWithTheList || ancestors.any { SemanticsProperties.VerticalScrollAxisRange in it.config || SemanticsProperties.HorizontalScrollAxisRange in it.config || SemanticsActions.ScrollBy in it.config }
        val surface: Int? = ancestors.firstOrNull { it.isSurface() }?.id
        val label: String = node.said()

        /** What happens on a touch is all that is said about it. */
        val action: String = (node.config.getOrNull(SemanticsActions.OnClick) ?: node.config.getOrNull(SemanticsActions.OnLongClick))?.label.orEmpty()
        val isCut: Boolean = seen.width < place.width - SLACK || seen.height < place.height - SLACK
        val isDisabled: Boolean = SemanticsProperties.Disabled in node.config

        /** It can be read, not only told by its picture. */
        val hasWords: Boolean = node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.isNotBlank() }

        /** There is something of it to be seen. A row that closes leaves a strip of its text. */
        val isVisible: Boolean = seen.width > STRIP && seen.height > STRIP

        /** It lies behind something else and takes all touches beside that. */
        val isGround: Boolean = place.width * place.height >= width * height * 0.6f

        /** The list it is in can be scrolled further, so it can be brought out from under whatever stands over the list. */
        val comesFree: Boolean = ancestors.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) }?.let { it.value() < it.maxValue() } ?: false

        private fun Rect.onDisplay() = Rect((left + corner[0]) / density, (top + corner[1]) / density, (right + corner[0]) / density, (bottom + corner[1]) / density)
    }

    // A list keeps things that are nowhere, to have them at hand when they come back.
    private val written = texts.filter { it.layoutInfo.isPlaced }.map(::Thing)
    private val texts = written.filter { it.isVisible }
    private val placed = taps.filter { it.layoutInfo.isPlaced }.map(::Thing)
    private val taps = placed.filter { it.isVisible }.let { all ->
        // What a scrim lies over cannot be touched; later in the list is further in front.
        all.filterIndexed { i, thing -> thing.isGround || all.drop(i + 1).none { it.isGround && it.root === thing.root && it.seen.overlaps(thing.seen) } }
    }

    /** The menus: narrow surfaces with one line of words below the other. Bars have pictures and stand in one line. */
    private val menus: Set<Int> = this.taps.flatMap { tap -> tap.ancestors.filter { it.isSurface() && it.size.width / density <= MENU * it.layoutInfo.density.fontScale.coerceIn(1f, 1.3f) }.map { it.id to tap } }
        .groupBy({ it.first }, { it.second }).filterValues { inside -> inside.filter { it.hasWords }.distinctBy { it.place.top }.size >= 2 }.keys

    /** Everything that is wrong, for fingers that need [least] dp. */
    fun findings(least: Float): List<Finding> = buildList {
        texts.forEach { whole(it) }
        (texts + taps).distinctBy { it.root to it.node.id }.forEach { inside(it) }
        taps.forEachIndexed { i, one ->
            if (one.label.isEmpty() && !one.isGround) add(Finding(WindowRule.NAMED, nameOf(one), if (one.action.isEmpty()) "at ${one.place.measure()}" else "only what a touch does is said, at ${one.place.measure()}"))
            for (other in taps.drop(i + 1)) apart(one, other)
            reach(one, least)
        }
        // Nothing was left for them in their row.
        for (one in placed) if (one.node.size.width == 0 || one.node.size.height == 0) add(Finding(WindowRule.REACH, "no room for ${nameOf(one)}", one.place.measure()))
    }.distinctBy { it.rule to it.what }

    /** What [thing] says of itself, else where it stands. */
    private fun nameOf(thing: Thing): String = thing.label.ifEmpty { thing.action }.ifEmpty {
        // From the row it is in to the whole window; what has been scrolled away names it as well.
        thing.ancestors.firstNotNullOfOrNull { around ->
            val near = written.filter { it.root === thing.root && it.label.isNotBlank() && it.ancestors.any { parent -> parent.id == around.id } }
            val before = near.filter { it.place.right <= thing.place.left + SLACK && it.place.top < thing.place.bottom && it.place.bottom > thing.place.top }
            val above = near.filter { it.place.left < thing.place.right && it.place.right > thing.place.left && it.place.bottom <= thing.place.top + SLACK && it.place.bottom > thing.place.top - LINE }
            before.minByOrNull { it.place.top }?.let { "beside „${it.label}“" } ?: above.maxByOrNull { it.place.bottom }?.let { "under „${it.label}“" }
        } ?: "nothing beside it"
    }

    private fun MutableList<Finding>.whole(thing: Thing) {
        val text = thing.node.textLayout() ?: return
        if (SemanticsProperties.EditableText in thing.node.config || thing.label.isBlank()) return
        val lines = 0 until text.lineCount
        val width = (lines.maxOf(text::getLineRight) - lines.minOf(text::getLineLeft)) / density
        val height = text.getLineBottom(lines.last) / density
        val hides = text.multiParagraph.didExceedMaxLines && lines.none(text::isLineEllipsized)
        if (hides || width > thing.place.width + SLACK || height > thing.place.height + SLACK) {
            add(Finding(WindowRule.WHOLE, thing.label, "needs ${width.show()} x ${height.show()}${if (hides) " and more lines" else ""}, has ${thing.place.measure()}"))
        } else if (thing.isCut && !thing.scrolls) {
            add(Finding(WindowRule.WHOLE, thing.label, "cut to ${thing.seen.measure()} of ${thing.place.measure()}"))
        }
    }

    private fun MutableList<Finding>.inside(thing: Thing) {
        val window = Rect(-SLACK, -SLACK, width + SLACK, height + SLACK)
        if (thing.scrolls || thing.isGround || thing.label.isBlank()) return
        // What is outside altogether waits there: the drawer of the phone does.
        if (!window.overlaps(thing.place) || window.contains(thing.place)) return
        add(Finding(WindowRule.INSIDE, thing.label, thing.place.measure()))
    }

    private fun MutableList<Finding>.apart(one: Thing, other: Thing) {
        if (one.root !== other.root || one.isGround || other.isGround) return
        if (one.ancestors.any { it.id == other.node.id } || other.ancestors.any { it.id == one.node.id }) return
        val both = one.seen.intersect(other.seen)
        if (both.width <= SLACK || both.height <= SLACK) return
        if (one.surface != other.surface && (one.comesFree || other.comesFree || one.isInMenu != other.isInMenu)) return
        val names = listOf(one.label, other.label).sorted().joinToString(" + ")
        add(Finding(if (one.surface == other.surface) WindowRule.APART else WindowRule.CLEAR, names, "on each other: ${both.measure()}"))
    }

    /** As far as touches beside it still count for [thing], and not for its neighbours. */
    private fun MutableList<Finding>.reach(thing: Thing, least: Float) {
        if (thing.isGround || thing.isDisabled || thing.scrolls && thing.isCut) return
        var (l, t, r, b) = thing.touched
        for (other in taps) {
            if (other === thing || other.root !== thing.root || other.surface != thing.surface || other.isGround) continue
            if (thing.ancestors.any { it.id == other.node.id } || other.ancestors.any { it.id == thing.node.id }) continue
            val beside = min(thing.place.bottom, other.place.bottom) - max(thing.place.top, other.place.top) > SLACK
            val below = min(thing.place.right, other.place.right) - max(thing.place.left, other.place.left) > SLACK
            if (beside && other.place.right <= thing.place.left + SLACK) l = max(l, (other.place.right + thing.place.left) / 2)
            if (beside && other.place.left >= thing.place.right - SLACK) r = min(r, (other.place.left + thing.place.right) / 2)
            if (below && other.place.bottom <= thing.place.top + SLACK) t = max(t, (other.place.bottom + thing.place.top) / 2)
            if (below && other.place.top >= thing.place.bottom - SLACK) b = min(b, (other.place.top + thing.place.bottom) / 2)
        }
        val reached = Rect(l, t, r, b)
        if (reached.width < least - SLACK || reached.height < least - SLACK) {
            add(Finding(WindowRule.REACH, nameOf(thing), "${reached.width.show()} x ${reached.height.show()} to touch, ${thing.place.width.show()} x ${thing.place.height.show()} itself"))
        }
    }

    /** Where [window] begins; a dialog does not know it, only that it stands in the middle. */
    private fun cornerOf(window: View): IntArray {
        val at = IntArray(2).also(window::getLocationOnScreen)
        val params = window.rootView.layoutParams as? WindowManager.LayoutParams ?: return at
        if (at.any { it != 0 } || params.width == WindowManager.LayoutParams.MATCH_PARENT) return at
        val display = AndroidRect(0, 0, (width * density).roundToInt(), (height * density).roundToInt())
        val place = AndroidRect()
        Gravity.apply(params.gravity, window.rootView.width, window.rootView.height, display, params.x, params.y, place)
        return intArrayOf(place.left, place.top)
    }

    /** Every text and everything that can be tapped with its place, for whoever wants to measure. */
    fun table(): String = buildString {
        appendLine("what\tleft\ttop\tright\tbottom\twidth\theight\tsize\ttext")
        for (tap in taps.sortedWith(compareBy({ it.place.top }, { it.place.left }))) line(if (tap.isDisabled) "tap (off)" else "tap", tap, "")
        for (text in texts.sortedWith(compareBy({ it.place.top }, { it.place.left }))) {
            val layout = text.node.textLayout()
            val cut = layout != null && (0 until layout.lineCount).any(layout::isLineEllipsized)
            line(if (layout == null) "icon" else if (cut) "text…" else "text", text, layout?.layoutInput?.style?.let { "${it.fontSize.value.show()} sp / ${it.fontWeight?.weight ?: 400}" }.orEmpty())
        }
    }

    private fun StringBuilder.line(kind: String, thing: Thing, size: String) {
        val p = thing.place
        appendLine(listOf(kind, p.left.show(), p.top.show(), p.right.show(), p.bottom.show(), p.width.show(), p.height.show(), size, thing.label).joinToString("\t"))
    }

    private val Thing.isInMenu: Boolean get() = ancestors.any { it.id in menus }

    private fun Rect.measure() = "${width.show()} x ${height.show()} at ${left.show()}, ${top.show()}"
    private fun Rect.contains(other: Rect) = left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    private companion object {
        /** Rounding to whole pixels is no fault. */
        const val SLACK = 1f
        const val STRIP = 4f

        /** What is written closer above something is its heading. */
        const val LINE = 24f

        /** No menu is wider; with larger letters it is as much wider as they are. */
        const val MENU = 344f

        fun SemanticsNode.isSurface(): Boolean = config.getOrNull(SemanticsProperties.IsTraversalGroup) == true

        fun Float.show(): String = ((this * 10).roundToInt() / 10f).toString().removeSuffix(".0")

        fun SemanticsNode.textLayout(): TextLayoutResult? {
            val results = ArrayList<TextLayoutResult>()
            config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            return results.firstOrNull()
        }

        /** What a node says: its words, or what is read out in their place. */
        fun SemanticsNode.said(): String {
            val description = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            val text = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            val typed = listOfNotNull(config.getOrNull(SemanticsProperties.EditableText)?.text)
            return (description + text + typed).filter { it.isNotBlank() }.joinToString(", ").replace('\n', ' ')
        }
    }
}

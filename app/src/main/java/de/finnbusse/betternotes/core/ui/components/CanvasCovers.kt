package de.finnbusse.betternotes.core.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.UnplacedAwareModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min

/**
 * What the chrome lays over the canvases of an editor, in the same window: pills, panels, popovers,
 * messages, the handle of the split view ([coversCanvas]). Ink that is still wet lies under all of
 * it, and is drawn beside the chrome instead of below it only where nothing covers the canvas.
 */
class CanvasCovers {
    internal class Cover {
        var left = 0f
        var top = 0f
        var right = 0f
        var bottom = 0f

        /** Its shadow reaches so far beyond that, in every direction. */
        var margin = 0f
    }

    private val covers = ArrayList<Cover>()

    /** Called after something has come to lie at another place. */
    internal val onMoved = ArrayList<() -> Unit>()

    /** True when something lies over a part of the area (px of the window). */
    fun touch(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        for (i in covers.indices) {
            val c = covers[i]
            val m = c.margin
            if (left >= c.right + m || right <= c.left - m || top >= c.bottom + m || bottom <= c.top - m) continue
            // a shadow goes round the corners
            val dx = max(0f, max(c.left - right, left - c.right))
            val dy = max(0f, max(c.top - bottom, top - c.bottom))
            if (dx == 0f && dy == 0f || dx * dx + dy * dy < m * m) return true
        }
        return false
    }

    internal fun put(cover: Cover, left: Float, top: Float, right: Float, bottom: Float, margin: Float) {
        cover.left = left
        cover.top = top
        cover.right = right
        cover.bottom = bottom
        cover.margin = margin
        if (cover !in covers) covers += cover
        for (i in onMoved.indices) onMoved[i]()
    }

    internal fun remove(cover: Cover) {
        covers -= cover
    }
}

/** The covers of the canvases around this place; null outside of an editor. */
val LocalCanvasCovers = staticCompositionLocalOf<CanvasCovers?> { null }

/**
 * Marks what may lie over a canvas, where it is now and with every move; [margin] is how far its
 * shadow reaches beyond it. Everything the editor draws above its canvases needs this;
 * [BnFloatingSurface] brings it along.
 */
fun Modifier.coversCanvas(margin: Dp = 0.dp): Modifier = this then CoverElement(margin)

private data class CoverElement(val margin: Dp) : ModifierNodeElement<CoverNode>() {
    override fun create() = CoverNode(margin)
    override fun update(node: CoverNode) {
        node.margin = margin
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "coversCanvas"
        properties["margin"] = margin
    }
}

private class CoverNode(var margin: Dp) : Modifier.Node(), GlobalPositionAwareModifierNode, UnplacedAwareModifierNode, CompositionLocalConsumerModifierNode {
    private var covers: CanvasCovers? = null
    private val cover = CanvasCovers.Cover()

    override fun onAttach() {
        covers = currentValueOf(LocalCanvasCovers)
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val covers = covers ?: return
        // where it is seen: with the layers around it, which move, scale and turn what they hold
        val width = coordinates.size.width.toFloat()
        val height = coordinates.size.height.toFloat()
        val a = coordinates.localToWindow(Offset.Zero)
        val b = coordinates.localToWindow(Offset(width, height))
        val c = coordinates.localToWindow(Offset(width, 0f))
        val d = coordinates.localToWindow(Offset(0f, height))
        val m = with(requireDensity()) { margin.toPx() }
        covers.put(
            cover,
            min(min(a.x, b.x), min(c.x, d.x)),
            min(min(a.y, b.y), min(c.y, d.y)),
            max(max(a.x, b.x), max(c.x, d.x)),
            max(max(a.y, b.y), max(c.y, d.y)),
            m,
        )
    }

    /** It is still there, but laid out nowhere. */
    override fun onUnplaced() {
        covers?.remove(cover)
    }

    override fun onDetach() {
        covers?.remove(cover)
        covers = null
    }
}

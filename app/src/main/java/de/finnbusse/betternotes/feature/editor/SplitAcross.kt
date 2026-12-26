package de.finnbusse.betternotes.feature.editor

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.SelectionLayer

/**
 * What is pulled from one half of [scene] into the other, above both of them and the gap: a half cuts
 * off whatever reaches beyond it. Nothing is there while there is one half, and no touch ends here.
 */
@Composable
internal fun PulledAcross(scene: SplitScene, modifier: Modifier = Modifier) {
    val canvases = scene.places.mapNotNull { place -> (place.paper?.controller as? CanvasEditorController)?.takeIf { !place.leaves && !place.chooses } }
    // a layer of its own: what it shows changes with every step of a finger, and nothing else is drawn for that
    if (canvases.size == 2) Spacer(modifier.fillMaxSize().graphicsLayer().then(AcrossElement(canvases)))
}

private data class AcrossElement(val canvases: List<CanvasEditorController>) : ModifierNodeElement<AcrossNode>() {
    override fun create() = AcrossNode(canvases)
    override fun update(node: AcrossNode) = node.show(canvases)
    override fun InspectorInfo.inspectableProperties() {
        name = "pulledAcross"
    }
}

private class AcrossNode(override var canvases: List<CanvasEditorController>) : Modifier.Node(), DrawModifierNode, SelectionLayer {
    private val at = IntArray(2)

    override fun onAttach() = canvases.forEach { it.travel.above = this }
    override fun onDetach() = leave(canvases)

    fun show(canvases: List<CanvasEditorController>) {
        val before = this.canvases
        this.canvases = canvases
        leave(before - canvases.toSet())
        canvases.forEach { it.travel.above = this }
    }

    private fun leave(canvases: List<CanvasEditorController>) = canvases.forEach { if (it.travel.above === this) it.travel.above = null }

    /** Something was drawn, and is to go again. */
    private var shows = false

    override fun redraw() {
        if (shows || isNeeded()) invalidateDraw()
    }

    private fun isNeeded(): Boolean {
        for (i in canvases.indices) if (canvases[i].travel.isAbove) return true
        return false
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        shows = isNeeded()
        if (!shows) return
        val origin = requireLayoutCoordinates().positionInWindow()
        val canvas = drawContext.canvas.nativeCanvas
        for (i in canvases.indices) {
            val travel = canvases[i].travel
            if (!travel.isAbove) continue
            (canvases[i].host ?: continue).getLocationInWindow(at)
            canvas.save()
            canvas.translate(at[0] - origin.x, at[1] - origin.y)
            travel.drawAbove(canvas)
            canvas.restore()
        }
    }
}

package de.finnbusse.betternotes.core.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints

/**
 * `layout { }` for modifiers that are functions of their own: it names all that [measure] is made of
 * ([keys], the first one says which layout it is). Composed again with the same, it asks for nothing.
 * A plain one is another one each time, and the window is measured and drawn for it.
 */
internal fun Modifier.layoutBy(vararg keys: Any?, measure: MeasureScope.(Measurable, Constraints) -> MeasureResult): Modifier =
    this then LayoutByElement(keys.asList(), measure)

private class LayoutByElement(
    private val keys: List<Any?>,
    private val measure: MeasureScope.(Measurable, Constraints) -> MeasureResult,
) : ModifierNodeElement<LayoutByNode>() {
    override fun create() = LayoutByNode(measure)
    override fun update(node: LayoutByNode) {
        node.measure = measure
    }
    override fun equals(other: Any?) = other is LayoutByElement && keys == other.keys
    override fun hashCode() = keys.hashCode()
    override fun InspectorInfo.inspectableProperties() {
        name = "layoutBy"
        properties["keys"] = keys
    }
}

private class LayoutByNode(var measure: MeasureScope.(Measurable, Constraints) -> MeasureResult) : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult = measure.invoke(this, measurable, constraints)
}

package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.RectF
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A slider as it is read to somebody.
 *
 * @property step how many of its steps the value is from 0, between [first] and [last]
 * @property hasCurve false when no curve with the letter has a value anywhere
 */
@Immutable
internal class KnobNode(
    val ps: PageSlot, val spot: KnobSpot,
    val value: String, val low: String, val high: String,
    val step: Int, val first: Int, val last: Int, val hasCurve: Boolean,
)

/**
 * A finished graph as it is read to somebody.
 *
 * @property axes where its axes lie on the page of [ps], in pt
 */
@Immutable
internal class GraphNode(val ps: PageSlot, val graph: OpenGraph, val axes: PlotArea)

/** The graphs in view and their sliders for screen readers. As long as nobody listens nobody asks for them, and nothing is done. */
internal class KnobNodes(private val c: CanvasEditorController, private val knobs: KnobGuest) {
    /** From the top of the page to its bottom, as they are read. */
    var all: List<KnobNode> by mutableStateOf(emptyList())
        private set

    /** The middle of each on the canvas (px). */
    var places: List<Offset> by mutableStateOf(emptyList())
        private set

    /** The graphs, and where the axes of each lie on the canvas (px). */
    var graphs: List<GraphNode> by mutableStateOf(emptyList())
        private set
    var areas: List<Rect> by mutableStateOf(emptyList())
        private set

    /** Somebody listens. */
    var isWanted = false
        set(value) {
            if (field == value) return
            field = value
            look()
        }
    private var looking: Job? = null

    val canType: Boolean get() = knobs.onType != null

    /** The sliders may be others, or lie elsewhere. */
    fun look() {
        if (!isWanted) {
            if (all.isNotEmpty()) all = emptyList()
            if (graphs.isNotEmpty()) graphs = emptyList()
            return
        }
        looking?.cancel()
        looking = c.scope.launch {
            val found = ArrayList<KnobNode>()
            val plots = ArrayList<GraphNode>()
            for (ps in c.slots.toList()) {
                val page = ps.engine
                if (page == null || page.readOnly || !c.isPageVisible(ps)) continue
                val spots = knobs.spotsOf(ps).filter { it.isPullable }.sortedBy { it.y }
                val part = seenOf(ps)
                c.app.pageStore.withPage(c.docId, ps.id) {
                    withContext(Dispatchers.Default) {
                        found += spots.mapNotNull { node(ps, it) }
                        plots += c.graphDesk.finished.on(ps, part).mapNotNull { node(ps, it) }
                    }
                }
            }
            places = found.map(::placeOf)
            all = found
            areas = plots.map(::areaOf)
            graphs = plots
        }
    }

    /** Any thread. */
    private fun node(ps: PageSlot, spot: KnobSpot): KnobNode? {
        val read = c.engineCall { ps.engine?.let { knobs.readPlot(it, spot) } } ?: return null
        val text = read.text
        val line = text.slider.line
        val step = line.step(text.isWhole).parts
        return KnobNode(
            ps, spot,
            value = text.value.written(text.decimal), low = line.low.written(text.decimal), high = line.high.written(text.decimal),
            step = Math.floorDiv(text.value.parts, step), first = Math.floorDiv(line.low.parts, step), last = Math.floorDiv(line.high.parts, step),
            hasCurve = !read.first.curves.isEmpty,
        )
    }

    /** Any thread. */
    private fun node(ps: PageSlot, graph: OpenGraph): GraphNode? {
        val axes = PlotSheet.of(graph.session, exact = graph.exact)?.area ?: return null
        return GraphNode(ps, graph, axes)
    }

    /** What of [ps] is in the window, in pt of the page. */
    private fun seenOf(ps: PageSlot): RectF {
        val part = RectF(c.toPageX(ps, 0f), c.toPageY(ps, 0f), c.toPageX(ps, c.viewport.width.toFloat()), c.toPageY(ps, c.viewport.height.toFloat()))
        if (!ps.infinite && !part.intersect(0f, 0f, ps.entity.width, ps.entity.height)) part.setEmpty()
        return part
    }

    private fun areaOf(node: GraphNode) = node.axes.run { Rect(c.toScreenX(node.ps, left), c.toScreenY(node.ps, top), c.toScreenX(node.ps, right), c.toScreenY(node.ps, bottom)) }

    fun change(node: GraphNode): Boolean = c.graphDesk.finished.change(node.graph)

    private fun placeOf(node: KnobNode) = Offset(c.toScreenX(node.ps, node.spot.x), c.toScreenY(node.ps, node.spot.y))

    fun count(node: KnobNode, steps: Int): Boolean = knobs.count(node.ps, node.spot, steps)

    fun type(node: KnobNode): Boolean {
        knobs.type(node.ps, node.spot)
        return true
    }
}

/**
 * Back while a finger has a knob: the value goes back to where it was, and nothing else happens. A finger that
 * takes hold and lets go composes nothing.
 */
@Composable
internal fun KnobBack(knobs: KnobGuest) {
    val owner = LocalOnBackPressedDispatcherOwner.current ?: return
    LaunchedEffect(knobs, owner) {
        val back = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = knobs.drop()
        }
        try {
            // whoever comes last is asked first, so it is there for as long as it is wanted
            snapshotFlow { knobs.isHeld }.collect { held ->
                back.remove()
                back.isEnabled = held
                if (held) owner.onBackPressedDispatcher.addCallback(back)
            }
        } finally {
            back.remove()
        }
    }
}

/**
 * The graphs on the pages for screen readers, and their sliders: a graph says its functions and can be
 * changed, a slider says its value and is adjusted step by step. Nothing is drawn here and nothing is
 * touched: fingers take all of it from the canvas. It lies on the canvas, as large as that.
 */
@Composable
internal fun KnobHandles(nodes: KnobNodes, modifier: Modifier = Modifier) {
    WhileSomebodyListens(nodes) { nodes.isWanted = it }
    if (nodes.all.isEmpty() && nodes.graphs.isEmpty()) return
    val nothing = stringResource(R.string.graph_no_values)
    val enter = stringResource(R.string.graph_value_enter)
    val change = stringResource(R.string.graph_change)
    val resources = LocalContext.current.resources
    Box(modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        // below its slider, which lies in it sometimes
        nodes.graphs.forEachIndexed { i, node ->
            key(node.ps.id, node.axes) {
                val spoken = remember(node, resources) { node.graph.session.spokenGraph(resources) }
                Box(
                    Modifier
                        .layout { measurable, _ ->
                            val at = nodes.areas.getOrNull(i) ?: Rect.Zero
                            val placeable = measurable.measure(Constraints.fixed(at.width.roundToInt().coerceAtLeast(0), at.height.roundToInt().coerceAtLeast(0)))
                            layout(placeable.width, placeable.height) { placeable.place(at.left.roundToInt(), at.top.roundToInt()) }
                        }
                        .semantics {
                            contentDescription = spoken
                            onClick(change) { nodes.change(node) }
                        },
                )
            }
        }
        nodes.all.forEachIndexed { i, node ->
            key(node.ps.id, node.spot.letter, node.spot.y) {
                val slider = stringResource(R.string.graph_spoken_slider, node.spot.letter.toString(), node.value, node.low, node.high)
                Box(
                    Modifier
                        .lying { nodes.places.getOrNull(i) }
                        .semantics {
                            contentDescription = if (node.hasCurve) slider else "$slider. $nothing"
                            // the value is said above, and no percentage beside it
                            stateDescription = ""
                            adjusted(node.step, node.first..node.last) { nodes.count(node, it - node.step) }
                            if (nodes.canType) customActions = listOf(CustomAccessibilityAction(enter) { nodes.type(node) })
                        },
                )
            }
        }
    }
}

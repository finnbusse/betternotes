package de.finnbusse.betternotes.feature.editor.graph

import android.view.accessibility.AccessibilityManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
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

/** The sliders in view for screen readers. As long as none is there nobody asks for them, and nothing is done. */
internal class KnobNodes(private val c: CanvasEditorController, private val knobs: KnobGuest) {
    /** From the top of the page to its bottom, as they are read. */
    var all: List<KnobNode> by mutableStateOf(emptyList())
        private set

    /** The middle of each on the canvas (px). */
    var places: List<Offset> by mutableStateOf(emptyList())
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
            return
        }
        looking?.cancel()
        looking = c.scope.launch {
            val found = ArrayList<KnobNode>()
            for (ps in c.slots.toList()) {
                val page = ps.engine
                if (page == null || page.readOnly || !c.isPageVisible(ps)) continue
                val spots = knobs.spotsOf(ps).filter { it.isPullable }.sortedBy { it.y }
                if (spots.isEmpty()) continue
                c.app.pageStore.withPage(c.docId, ps.id) { withContext(Dispatchers.Default) { spots.mapNotNull { node(ps, it) } } }?.let { found += it }
            }
            places = found.map(::placeOf)
            all = found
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

    private fun placeOf(node: KnobNode) = Offset(c.toScreenX(node.ps, node.spot.x), c.toScreenY(node.ps, node.spot.y))

    fun count(node: KnobNode, steps: Int): Boolean {
        knobs.count(node.ps, node.spot, steps)
        return true
    }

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
 * The sliders on the pages for screen readers: each says its value and is adjusted step by step. Nothing is
 * drawn here and nothing is touched: fingers take the knobs from the canvas. It lies on the canvas, as
 * large as that.
 */
@Composable
internal fun KnobHandles(nodes: KnobNodes, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    DisposableEffect(nodes, context) {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val listener = AccessibilityManager.AccessibilityStateChangeListener { nodes.isWanted = it }
        nodes.isWanted = manager.isEnabled
        manager.addAccessibilityStateChangeListener(listener)
        onDispose {
            manager.removeAccessibilityStateChangeListener(listener)
            nodes.isWanted = false
        }
    }
    if (nodes.all.isEmpty()) return
    val nothing = stringResource(R.string.graph_no_values)
    val enter = stringResource(R.string.graph_value_enter)
    Box(modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        nodes.all.forEachIndexed { i, node ->
            key(node.ps.id, node.spot.letter, node.spot.y) {
                val slider = stringResource(R.string.graph_spoken_slider, node.spot.letter.toString(), node.value, node.low, node.high)
                Box(
                    Modifier
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, placeable.height) {
                                // read here: a page that was moved places them anew and does nothing else
                                val at = nodes.places.getOrNull(i) ?: return@layout
                                placeable.place(at.x.roundToInt() - placeable.width / 2, at.y.roundToInt() - placeable.height / 2)
                            }
                        }
                        .size(48.dp)
                        .semantics {
                            contentDescription = if (node.hasCurve) slider else "$slider. $nothing"
                            // the value is said above, and no percentage beside it
                            stateDescription = ""
                            progressBarRangeInfo =
                                ProgressBarRangeInfo(node.step.toFloat(), node.first.toFloat()..node.last.toFloat(), (node.last - node.first - 1).coerceAtLeast(0))
                            setProgress { target -> nodes.count(node, target.roundToInt() - node.step) }
                            if (nodes.canType) customActions = listOf(CustomAccessibilityAction(enter) { nodes.type(node) })
                        },
                )
            }
        }
    }
}

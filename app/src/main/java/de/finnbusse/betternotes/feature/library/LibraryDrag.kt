package de.finnbusse.betternotes.feature.library

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.composed
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import de.finnbusse.betternotes.core.data.db.DocumentEntity

/** What is being dragged: the documents, the folders they come from and how to label the drag. */
data class DragPayload(
    val ids: Set<String>,
    val sourceFolders: Set<String?>,
    /** Title of the one dragged document, or null when several are dragged. */
    val title: String?,
)

/** A folder card or navigation entry that accepts dropped documents. */
class DropTarget internal constructor(val key: Any, val folderId: String) {
    /** Bounds in root coordinates; updated when the target is laid out, never per pointer event. */
    internal var bounds: Rect = Rect.Zero
}

/** The pure parts of dragging documents onto folders. */
object DragLogic {
    /** The documents a drag that starts on [docId] carries: the selection if the document is part of it. */
    fun idsToDrag(docId: String, selecting: Boolean, selected: Set<String>): Set<String> =
        if (selecting && docId in selected) selected else setOf(docId)

    fun payload(docId: String, selecting: Boolean, selected: Set<String>, documents: List<DocumentEntity>): DragPayload {
        val ids = idsToDrag(docId, selecting, selected)
        val dragged = documents.filter { it.id in ids }
        return DragPayload(
            ids = dragged.mapTo(LinkedHashSet()) { it.id }.ifEmpty { ids },
            sourceFolders = dragged.mapTo(HashSet()) { it.folderId },
            title = dragged.singleOrNull()?.title,
        )
    }

    /**
     * The target under [point]: the smallest one containing it (a sub folder wins over its
     * parent's row), or null. Targets that would not change anything are ignored.
     */
    fun hitTest(targets: List<DropTarget>, point: Offset, payload: DragPayload): String? {
        var best: DropTarget? = null
        var bestArea = Float.MAX_VALUE
        for (i in targets.indices) {
            val target = targets[i]
            val bounds = target.bounds
            if (bounds.isEmpty || !bounds.contains(point)) continue
            if (!accepts(payload, target.folderId)) continue
            val area = bounds.width * bounds.height
            if (area < bestArea) {
                best = target
                bestArea = area
            }
        }
        return best?.folderId
    }

    /** True when dropping [payload] on [folderId] moves at least one document. */
    fun accepts(payload: DragPayload, folderId: String): Boolean = payload.sourceFolders.any { it != folderId }

    /** The documents of [ids] that are not in [folderId] yet, with the folder each comes from (for undo). */
    fun moves(ids: Collection<String>, documents: List<DocumentEntity>, folderId: String?): Map<String, String?> =
        documents.filter { it.id in ids && it.folderId != folderId }.associate { it.id to it.folderId }

    /** Undo of [moves]: the documents grouped by the folder they go back to. */
    fun undo(moves: Map<String, String?>): Map<String?, List<String>> = moves.entries.groupBy({ it.value }, { it.key })
}

/**
 * Dragging documents onto folders in the library (tablets). Cards and rows start a drag after a
 * long press and a move; folder tiles and the folders of the navigation column are targets.
 * Pointer updates only change state read in layout/draw (the floating label's offset and the
 * hovered target), so a drag does not recompose the grid on every move.
 */
@Stable
class LibraryDragState(
    private val onDrop: (payload: DragPayload, folderId: String) -> Unit,
    private val onEnterTarget: () -> Unit = {},
) {
    var payload: DragPayload? by mutableStateOf(null)
        private set

    /** Pointer position in root coordinates. */
    var pointer: Offset by mutableStateOf(Offset.Zero)
        private set

    /** Folder currently under the pointer that accepts the drop. */
    var hovered: String? by mutableStateOf(null)
        private set

    private val targets = ArrayList<DropTarget>()

    internal fun register(target: DropTarget) {
        if (target !in targets) targets += target
    }

    internal fun unregister(target: DropTarget) {
        targets -= target
        if (hovered == target.folderId && targets.none { it.folderId == target.folderId }) hovered = null
    }

    fun start(payload: DragPayload, at: Offset) {
        this.payload = payload
        pointer = at
        hovered = null
        update()
    }

    fun moveBy(delta: Offset) {
        if (payload == null) return
        pointer += delta
        update()
    }

    fun end() {
        val dragged = payload
        val target = hovered
        reset()
        if (dragged != null && target != null) onDrop(dragged, target)
    }

    fun cancel() = reset()

    private fun reset() {
        payload = null
        hovered = null
    }

    private fun update() {
        val dragged = payload ?: return
        val hit = DragLogic.hitTest(targets, pointer, dragged)
        if (hit != hovered) {
            hovered = hit
            if (hit != null) onEnterTarget()
        }
    }
}

/** Registers the element as a drop target for [folderId] while it is composed. */
fun Modifier.folderDropTarget(state: LibraryDragState?, folderId: String): Modifier = if (state == null) {
    this
} else {
    composed {
        val target = remember(folderId) { DropTarget(Any(), folderId) }
        DisposableEffect(state, target) {
            state.register(target)
            onDispose { state.unregister(target) }
        }
        onGloballyPositioned { target.bounds = it.boundsInRoot() }
    }
}

/**
 * Long press handling of a document that can be dragged: after the long press ([onHold]) the
 * finger either lifts ([onHoldReleased], e.g. open the context menu) or moves beyond the touch
 * slop, which starts a drag. Taps and scrolling never get here because the long press has to
 * come first. Place it inside the element's clickable (after it in the chain) and give that no
 * `onLongClick`: the released long press is consumed here, so it does not count as a tap.
 *
 * @param payload what the drag carries, asked for when it starts
 */
fun Modifier.documentDrag(
    state: LibraryDragState?,
    payload: () -> DragPayload,
    onHold: () -> Unit,
    onHoldReleased: () -> Unit,
): Modifier = if (state == null) {
    this
} else {
    composed {
        val holder = remember { arrayOfNulls<LayoutCoordinates>(1) }
        this
            .onGloballyPositioned { holder[0] = it }
            .pointerInput(state) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    onHold()
                    var overSlop = Offset.Zero
                    val moved = awaitTouchSlopOrCancellation(longPress.id) { change, over ->
                        change.consume()
                        overSlop = over
                    }
                    if (moved == null) {
                        // Lifted without moving: a plain long press. The up is consumed so the
                        // clickable around does not take it for a tap.
                        val ups = currentEvent.changes
                        if (ups.all { it.changedToUpIgnoreConsumed() }) {
                            ups.forEach { it.consume() }
                            onHoldReleased()
                        }
                        return@awaitEachGesture
                    }
                    val coordinates = holder[0]
                    val origin = if (coordinates != null && coordinates.isAttached) coordinates.localToRoot(moved.position) else moved.position
                    state.start(payload(), origin - overSlop)
                    state.moveBy(overSlop)
                    val completed = drag(moved.id) { change ->
                        state.moveBy(change.positionChange())
                        change.consume()
                    }
                    if (completed) state.end() else state.cancel()
                }
            }
    }
}

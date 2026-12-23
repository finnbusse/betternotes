package de.finnbusse.betternotes.feature.library

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import kotlinx.coroutines.flow.collectLatest

/** What is being dragged, documents or one [folder], and where it comes from. */
data class DragPayload(
    val ids: Set<String>,
    val sourceFolders: Set<String?>,
    /** The dragged documents, for the picture under the finger. */
    val documents: List<DocumentEntity> = emptyList(),
    val folder: FolderEntity? = null,
    /** Folders that cannot take it: a folder does not go into itself or into what it holds. */
    val closedFolders: Set<String> = emptySet(),
)

/** A place that accepts what is dropped: a folder, or the top level (null). */
class DropTarget internal constructor(val key: Any, val folderId: String?) {
    /** Bounds in root coordinates; updated when the target is laid out, never per pointer event. */
    internal var bounds: Rect = Rect.Zero
}

/** The pure parts of dragging notebooks and folders into folders. */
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
            // The one under the finger lies on top.
            documents = dragged.sortedByDescending { it.id == docId },
        )
    }

    fun payload(folder: FolderEntity, folders: List<FolderEntity>): DragPayload = DragPayload(
        ids = setOf(folder.id),
        sourceFolders = setOf(folder.parentId),
        folder = folder,
        closedFolders = LibraryLogic.descendantIds(folder.id, folders),
    )

    /**
     * The target under [point]: the smallest one containing it (a sub folder wins over its
     * parent's row), or null. Targets that would not change anything are ignored.
     */
    fun hitTest(targets: List<DropTarget>, point: Offset, payload: DragPayload): DropTarget? {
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
        return best
    }

    /** True when dropping [payload] on [folderId] (null = the top level) moves something. */
    fun accepts(payload: DragPayload, folderId: String?): Boolean =
        folderId !in payload.closedFolders && payload.sourceFolders.any { it != folderId }

    /** The documents of [ids] that are not in [folderId] yet, with the folder each comes from (for undo). */
    fun moves(ids: Collection<String>, documents: List<DocumentEntity>, folderId: String?): Map<String, String?> =
        documents.filter { it.id in ids && it.folderId != folderId }.associate { it.id to it.folderId }

    /** Undo of [moves]: the documents grouped by the folder they go back to. */
    fun undo(moves: Map<String, String?>): Map<String?, List<String>> = moves.entries.groupBy({ it.value }, { it.key })

    /**
     * How fast a list under the finger goes on, from -1 (up) to 1 (down): nothing in the middle of
     * [list], faster the closer [pointer] is to its upper or lower end ([edge] px deep).
     */
    fun edgeSpeed(pointer: Offset, list: Rect, edge: Float): Float {
        if (list.isEmpty || pointer.x < list.left || pointer.x > list.right) return 0f
        val up = list.top + edge - pointer.y
        val down = pointer.y - (list.bottom - edge)
        return when {
            up > 0f -> -(up / edge).coerceAtMost(1f)
            down > 0f -> (down / edge).coerceAtMost(1f)
            else -> 0f
        }
    }
}

/**
 * Dragging notebooks and folders into folders, as in a file manager. Cards and rows start a drag
 * after a long press and a move; folder cards, the folders of the navigation column and the path
 * above an open folder are targets. Pointer updates only change state read in layout/draw (the
 * picture under the finger and the hovered target), so a drag does not recompose the grid on
 * every move.
 */
@Stable
class LibraryDragState(
    private val onDrop: (payload: DragPayload, folderId: String?) -> Unit,
    private val onEnterTarget: () -> Unit = {},
) {
    var payload: DragPayload? by mutableStateOf(null)
        private set

    /** Pointer position in root coordinates. */
    var pointer: Offset by mutableStateOf(Offset.Zero)
        private set

    /** What is under the pointer and takes the drop. */
    var hovered: DropTarget? by mutableStateOf(null)
        private set

    private val targets = ArrayList<DropTarget>()

    /** Whether letting go now drops into [folderId] (null = the top level). */
    fun isOver(folderId: String?): Boolean = hovered.let { it != null && it.folderId == folderId }

    internal fun register(target: DropTarget) {
        if (target !in targets) targets += target
    }

    internal fun unregister(target: DropTarget) {
        targets -= target
        if (hovered === target) hovered = null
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
        if (dragged != null && target != null) onDrop(dragged, target.folderId)
    }

    fun cancel() = reset()

    private fun reset() {
        payload = null
        hovered = null
    }

    /** Looks again what is under the pointer; also needed when the list moves below a resting finger. */
    internal fun update() {
        val dragged = payload ?: return
        val hit = DragLogic.hitTest(targets, pointer, dragged)
        if (hit !== hovered) {
            val entered = hit != null && !isOver(hit.folderId)
            hovered = hit
            if (entered) onEnterTarget()
        }
    }
}

/** Registers the element as a drop target for [folderId] (null = the top level) while it is composed. */
fun Modifier.folderDropTarget(state: LibraryDragState?, folderId: String?): Modifier = if (state == null) {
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
 * While something is held near the upper or lower end of this list, the list goes on, so a folder
 * out of sight can be reached. Frames are only asked for while it does.
 */
fun Modifier.dragScroll(state: LibraryDragState?, list: ScrollableState): Modifier = if (state == null) {
    this
} else {
    composed {
        val holder = remember { arrayOf(Rect.Zero) }
        val density = LocalDensity.current
        val edge = with(density) { 88.dp.toPx() }
        val fastest = with(density) { 900.dp.toPx() }
        LaunchedEffect(state, list) {
            fun speed() = if (state.payload == null) 0f else DragLogic.edgeSpeed(state.pointer, holder[0], edge)
            // At the end of the list there is nothing to go on to, and no frame to ask for.
            snapshotFlow { speed().let { (it < 0f && list.canScrollBackward) || (it > 0f && list.canScrollForward) } }.collectLatest { onward ->
                if (!onward) return@collectLatest
                list.scroll {
                    var last = withFrameNanos { it }
                    while (true) {
                        val now = withFrameNanos { it }
                        scrollBy(speed() * fastest * ((now - last) / 1e9f).coerceAtMost(0.05f))
                        last = now
                        state.update()
                    }
                }
            }
        }
        onGloballyPositioned { holder[0] = it.boundsInRoot() }
    }
}

/**
 * Long press handling of something that can be dragged: after the long press ([onHold]) the
 * finger either lifts ([onHoldReleased], e.g. open the context menu) or moves beyond the touch
 * slop, which starts a drag. Taps and scrolling never get here because the long press has to
 * come first. Place it inside the element's clickable (after it in the chain) and give that no
 * `onLongClick`: the released long press is consumed here, so it does not count as a tap.
 *
 * @param payload what the drag carries, asked for when it starts
 */
fun Modifier.libraryDrag(
    state: LibraryDragState?,
    payload: () -> DragPayload,
    onHold: () -> Unit,
    onHoldReleased: () -> Unit,
): Modifier = if (state == null) {
    this
} else {
    composed {
        val holder = remember { arrayOfNulls<LayoutCoordinates>(1) }
        // The list may scroll the dragged card out of sight; it has to stay, or the drag ends with it.
        val pins = LocalPinnableContainer.current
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
                    val pin = pins?.pin()
                    var completed = false
                    try {
                        state.start(payload(), origin - overSlop)
                        state.moveBy(overSlop)
                        completed = drag(moved.id) { change ->
                            state.moveBy(change.positionChange())
                            change.consume()
                        }
                    } finally {
                        pin?.release()
                        if (completed) state.end() else state.cancel()
                    }
                }
            }
    }
}

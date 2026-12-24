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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import kotlinx.coroutines.flow.collectLatest

/** What is being dragged, documents or one [folder], and where it comes from. */
data class DragPayload(
    val ids: Set<String>,
    val sourceFolders: Set<String?>,
    /** The dragged documents, or those that stick out of the dragged folder, for the picture under the finger. */
    val documents: List<DocumentEntity> = emptyList(),
    val folder: FolderEntity? = null,
    /** Folders that cannot take it: a folder does not go into itself or into what it holds. */
    val closedFolders: Set<String> = emptySet(),
)

/** A place that accepts what is dropped: a folder, or the top level (null). */
class DropTarget internal constructor(val key: Any, val folderId: String?, val mouth: DropMouth? = null) {
    /** Bounds in root coordinates; updated when the target is laid out, never per pointer event. */
    internal var bounds: Rect = Rect.Zero
}

/** Where on a [DropTarget] things go in: the picture of a folder or its icon. Without one it is the middle of the target. */
class DropMouth(
    /** How far the folder is open, 0..1. */
    internal val open: () -> Float = { 0f },
) {
    internal val picture = Spot()

    /** The front of a folder one can see into; what goes in disappears behind it. */
    internal val flap = Spot()

    /** The notebook that lies in front in this folder; what is dropped lies behind it when it is older. */
    internal var front: DocumentEntity? = null

    /** What was dropped last came to lie in front, in sight all the way: its sheet is there when the picture goes. */
    internal var takesInFront = false
}

/** The picture a card or a row is taken by: what lifts out of it has the same corners and the same thumbnail. */
class DragSource(val radius: Dp, val widthPx: Int) {
    internal val picture = Spot()
}

/** Something on the screen whose place is asked for while it may be moving. */
internal class Spot {
    private var coordinates: LayoutCoordinates? = null
    private var last: Rect? = null

    fun placed(at: LayoutCoordinates) {
        coordinates = at
    }

    /** Whether it is still there. */
    val here: Boolean get() = coordinates?.isAttached == true

    /** In root coordinates, whole even where it is cut off; once it is gone, where it was seen last. */
    fun box(): Rect? = look(cut = false)

    /** As much of it as is to be seen. */
    fun sight(): Rect? = look(cut = true)

    private fun look(cut: Boolean): Rect? {
        val at = coordinates
        if (at != null && at.isAttached) last = at.findRootCoordinates().localBoundingBoxOf(at, clipBounds = cut)
        return last
    }
}

internal fun Modifier.spot(spot: Spot?): Modifier = if (spot == null) this else onGloballyPositioned(spot::placed)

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

    fun payload(folder: FolderEntity, folders: List<FolderEntity>, papers: List<DocumentEntity> = emptyList()): DragPayload = DragPayload(
        ids = setOf(folder.id),
        sourceFolders = setOf(folder.parentId),
        documents = papers,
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

/** Something that was taken out of its place: the finger holds it until it has a [landing]. */
@Stable
class Carried internal constructor(
    val payload: DragPayload,
    internal val source: DragSource?,
    /** The list it was taken from; the picture lies in it as far as that shows it. */
    internal val list: Spot?,
    private var onEnd: (() -> Unit)?,
) {
    /** Where the picture was when it was taken, in root coordinates. */
    internal val from: Rect? = source?.picture?.box()

    /** Set when it is let go. What was to be done is done by then; from here on it only gets there. */
    var landing: Landing? by mutableStateOf(null)
        internal set

    internal fun end() {
        onEnd?.invoke()
        onEnd = null
    }
}

/** The way of something that was let go with [speed] (px/s): into [target], or home when that is null. */
@Stable
class Landing internal constructor(val target: DropTarget?, internal val speed: Offset) {
    /** It is there; what is left of the movement only comes to rest. */
    var arrived by mutableStateOf(false)
        internal set

    /** The list it was let go over is no longer the one on the screen: the picture goes with it. */
    internal var over by mutableStateOf(false)
}

/** [payload] was let go over the folder [folderId]; the lists show it there once the database has written it. */
internal class Dropped(val payload: DragPayload, val folderId: String?) {
    fun showsIn(data: LibraryData): Boolean = if (payload.folder != null) {
        data.foldersById[payload.folder.id].let { it == null || it.parentId == folderId }
    } else {
        data.documents.none { it.id in payload.ids && it.folderId != folderId }
    }
}

/**
 * Dragging notebooks and folders into folders, as in a file manager. Cards and rows start a drag
 * after a long press and a move; folder cards, the folders of the navigation column and the path
 * above an open folder are targets. Pointer updates only change state read in layout/draw (the
 * picture under the finger and the hovered target), so a drag does not recompose the grid on
 * every move.
 *
 * Letting go drops at once. The picture then flies on by itself (`DragLabel`) and says when it
 * has [arrived][arrive]; nobody waits for it, and a new drag ends it. Until the lists show what was
 * dropped where it is now ([heard]), it is away from where it was and in the picture of its folder.
 */
@Stable
class LibraryDragState(
    private val onDrop: (payload: DragPayload, folderId: String?) -> Unit,
    private val onEnterTarget: () -> Unit = {},
    private val onLanded: () -> Unit = {},
) {
    /** What is held, or was let go and is still on its way. */
    var carried: Carried? by mutableStateOf(null)
        private set

    /** What the finger holds. */
    val payload: DragPayload? get() = carried?.takeIf { it.landing == null }?.payload

    /** Pointer position in root coordinates. */
    var pointer: Offset by mutableStateOf(Offset.Zero)
        private set

    /** What is under the pointer and takes the drop. */
    var hovered: DropTarget? by mutableStateOf(null)
        private set

    private val targets = ArrayList<DropTarget>()
    private val lists = ArrayList<Spot>()

    /** What was dropped and is not in the lists yet. */
    internal val dropped = mutableStateListOf<Dropped>()

    /** Whether letting go now drops into [folderId] (null = the top level), or something let go is about to arrive there. */
    fun isOver(folderId: String?): Boolean =
        hovers(folderId) || carried?.landing.let { it?.target != null && it.target.folderId == folderId && !it.arrived }

    private fun hovers(folderId: String?): Boolean = hovered.let { it != null && it.folderId == folderId }

    /** Whether the notebook or folder [id] is away from its place in the list. */
    fun isAway(id: String): Boolean =
        carried.let { it != null && id in it.payload.ids && it.landing?.arrived != true } || dropped.any { id in it.payload.ids }

    /** Whether something is still to be seen on its way into [folderId]. */
    fun landsIn(folderId: String): Boolean = carried?.landing?.target?.folderId == folderId

    /** The notebooks that were let go over [folderId] and are not in the lists there yet. */
    fun droppedInto(folderId: String): List<DocumentEntity> = dropped.filter { it.folderId == folderId }.flatMap { it.payload.documents }

    /** What the lists show now. */
    fun heard(data: LibraryData) {
        dropped.removeAll { it.showsIn(data) }
    }

    /** Another list takes the place of the one that is shown: what is still flying in it goes with it. */
    fun leaveList() {
        carried?.landing?.over = true
    }

    internal fun register(target: DropTarget) {
        if (target !in targets) targets += target
    }

    internal fun unregister(target: DropTarget) {
        targets -= target
        if (hovered === target) hovered = null
    }

    internal fun register(list: Spot) {
        lists += list
    }

    internal fun unregister(list: Spot) {
        lists -= list
    }

    /**
     * @param onEnd called when nothing is to be seen of it any more
     * @return false when another finger holds something already
     */
    fun start(payload: DragPayload, at: Offset, source: DragSource? = null, onEnd: () -> Unit = {}): Boolean {
        if (this.payload != null) return false
        carried?.let(::finish)
        carried = Carried(payload, source, lists.lastOrNull { it.sight()?.contains(at) == true } ?: lists.lastOrNull(), onEnd)
        pointer = at
        hovered = null
        update()
        return true
    }

    fun moveBy(delta: Offset) {
        if (payload == null) return
        pointer += delta
        update()
    }

    /** Lets go: what is under the pointer takes it, now. [speed] is that of the finger, in px/s. */
    fun end(speed: Offset = Offset.Zero) = letGo(hovered, speed)

    /** Lets go without dropping it anywhere. */
    fun cancel() = letGo(null, Offset.Zero)

    private fun letGo(target: DropTarget?, speed: Offset) {
        val dragged = payload ?: return
        carried?.landing = Landing(target, speed)
        hovered = null
        if (target != null) {
            dropped.removeAll { last -> last.payload.ids.any { it in dragged.ids } }
            dropped += Dropped(dragged, target.folderId)
            onDrop(dragged, target.folderId)
        }
    }

    /** [carried] has reached the place it was let go for. */
    internal fun arrive(carried: Carried) {
        val landing = carried.landing ?: return
        if (landing.arrived) return
        landing.arrived = true
        if (landing.target != null) onLanded()
    }

    /** Nothing is to be seen of [carried] any more. */
    internal fun finish(carried: Carried) {
        if (this.carried === carried) this.carried = null
        carried.end()
    }

    /** Looks again what is under the pointer; also needed when the list moves below a resting finger. */
    internal fun update() {
        val dragged = payload ?: return
        val hit = DragLogic.hitTest(targets, pointer, dragged)
        if (hit !== hovered) {
            val entered = hit != null && !hovers(hit.folderId)
            hovered = hit
            if (entered) onEnterTarget()
        }
    }
}

/** Registers the element as a drop target for [folderId] (null = the top level) while it is composed. */
fun Modifier.folderDropTarget(state: LibraryDragState?, folderId: String?, mouth: DropMouth? = null): Modifier = if (state == null) {
    this
} else {
    composed {
        val target = remember(folderId, mouth) { DropTarget(Any(), folderId, mouth) }
        DisposableEffect(state, target) {
            state.register(target)
            onDispose { state.unregister(target) }
        }
        onGloballyPositioned { target.bounds = it.boundsInRoot() }
    }
}

/**
 * A list things are dragged in. While something is held near its upper or lower end the list goes
 * on, so a folder out of sight can be reached. Frames are only asked for while it does.
 */
fun Modifier.dragScroll(state: LibraryDragState?, list: ScrollableState): Modifier = if (state == null) {
    this
} else {
    composed {
        val spot = remember { Spot() }
        val density = LocalDensity.current
        val edge = with(density) { 88.dp.toPx() }
        val fastest = with(density) { 900.dp.toPx() }
        DisposableEffect(state, spot) {
            state.register(spot)
            onDispose { state.unregister(spot) }
        }
        LaunchedEffect(state, list) {
            fun speed() = if (state.payload == null) 0f else DragLogic.edgeSpeed(state.pointer, spot.sight() ?: Rect.Zero, edge)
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
        spot(spot)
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
 * @param source the picture that lifts out of the element, and where it goes home to
 */
fun Modifier.libraryDrag(
    state: LibraryDragState?,
    payload: () -> DragPayload,
    source: DragSource?,
    onHold: () -> Unit,
    onHoldReleased: () -> Unit,
): Modifier = if (state == null) {
    this
} else {
    composed {
        val holder = remember { arrayOfNulls<LayoutCoordinates>(1) }
        // The list may scroll the dragged card out of sight; it has to stay, or the drag ends with
        // it, and until it is home again there has to be a home.
        val pins = LocalPinnableContainer.current
        // What is selected may have changed since the handler was started.
        val currentPayload by rememberUpdatedState(payload)
        val currentOnHold by rememberUpdatedState(onHold)
        val currentOnHoldReleased by rememberUpdatedState(onHoldReleased)
        this
            .onGloballyPositioned { holder[0] = it }
            .pointerInput(state, source) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    currentOnHold()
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
                            currentOnHoldReleased()
                        }
                        return@awaitEachGesture
                    }
                    val coordinates = holder[0]
                    val origin = if (coordinates != null && coordinates.isAttached) coordinates.localToRoot(moved.position) else moved.position
                    val pin = pins?.pin()
                    if (!state.start(currentPayload(), origin - overSlop, source) { pin?.release() }) {
                        pin?.release()
                        return@awaitEachGesture
                    }
                    val speed = VelocityTracker()
                    var completed = false
                    try {
                        state.moveBy(overSlop)
                        speed.addPosition(moved.uptimeMillis, state.pointer)
                        completed = drag(moved.id) { change ->
                            state.moveBy(change.positionChange())
                            speed.addPosition(change.uptimeMillis, state.pointer)
                            change.consume()
                        }
                    } finally {
                        if (completed) {
                            // A finger that rests before it lifts lets go without any speed.
                            speed.addPosition(currentEvent.changes.first().uptimeMillis, state.pointer)
                            val fastest = viewConfiguration.maximumFlingVelocity
                            state.end(speed.calculateVelocity(Velocity(fastest, fastest)).let { Offset(it.x, it.y) })
                        } else {
                            state.cancel()
                        }
                    }
                }
            }
    }
}

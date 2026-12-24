package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.toOffset
import de.finnbusse.betternotes.core.data.db.PageEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** These pages in the [order] of their ids; as they are when that is not about exactly these pages. */
internal fun List<PageEntity>.arranged(order: List<String>?): List<PageEntity> {
    if (order == null || order.size != size) return this
    val byId = associateBy { it.id }
    val arranged = order.mapNotNull(byId::get)
    return if (arranged.size == size) arranged else this
}

/** A page that was let go: from its place in the notebook to the one it was held over. */
internal class PageMove(val id: String, val from: Int, val to: Int, /** Held and let go, but for a shaky finger. */ val still: Boolean)

/**
 * Long-press drag-and-drop for the grid of pages, whose keys are their ids. The held page hangs on
 * the finger where it was gripped, the others make room, the list goes on at its edges. Let go, it
 * flies on into its gap; by then it has long been decided where it is, and the next page can be
 * taken, or the same one out of its flight.
 */
@Stable
internal class PageCarry(private val grid: LazyGridState) {
    /** The ids as they lie while a page is moved and until the notebook says the same; null = as the notebook has them. */
    var order by mutableStateOf<List<String>?>(null)
        private set

    /** The page on the finger. */
    var held by mutableStateOf<String?>(null)
        private set

    /** The finger has gone further than one that only holds. */
    private var underWay by mutableStateOf(false)
    private var finger by mutableStateOf(Offset.Zero)

    /** Where the finger holds the page, from its corner. */
    private var grip = Offset.Zero
    private var pressed = Offset.Zero
    private var before = emptyList<String>()

    /** The place in [order] the held page has at the moment. */
    private var place = 0

    /** The pages have changed places and the list does not show it yet. */
    private var rearranged = false

    private class Flight(val left: Animatable<Offset, AnimationVector2D>) {
        var job: Job? = null
    }

    private val flights = mutableStateMapOf<String, Flight>()

    /** The grid as it lies in the window, and the corner of what scrolls in it (its padding). */
    private var area: LayoutCoordinates? = null
    var corner = Offset.Zero

    fun flies(id: String): Boolean = id in flights

    private fun slotAt(index: Int): LazyGridItemInfo? = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }

    private fun LazyGridItemInfo.at(): Offset = offset.toOffset() + corner

    private fun LazyGridItemInfo.contains(point: Offset, moved: Offset = Offset.Zero): Boolean {
        val at = point - at() - moved
        return at.x >= 0f && at.y >= 0f && at.x <= size.width && at.y <= size.height
    }

    /** Takes the page seen at [position] of the grid; [ids] are its pages as they lie now. */
    fun take(position: Offset, ids: List<String>): Boolean {
        val slots = grid.layoutInfo.visibleItemsInfo
        val slot = slots.firstOrNull { flights[it.key]?.let { flight -> it.contains(position, flight.left.value) } == true }
            ?: slots.firstOrNull { it.contains(position) && it.key !in flights } ?: return false
        val id = ids.getOrNull(slot.index)?.takeIf { it == slot.key } ?: return false
        val flight = flights.remove(id)
        flight?.job?.cancel()
        grip = position - slot.at() - (flight?.left?.value ?: Offset.Zero)
        pressed = position
        finger = position
        underWay = false
        before = ids
        order = ids
        place = slot.index
        held = id
        return true
    }

    /** Follows the finger by [amount]; [slop] is how far one trembles that only holds. True when the pages changed places. */
    fun carry(amount: Offset, slop: Float): Boolean {
        finger += amount
        if (!underWay && (finger - pressed).getDistance() > slop) underWay = true
        return makeRoom()
    }

    /** Gives the held page the place it is over. */
    private fun makeRoom(): Boolean {
        if (held == null || !underWay) return false
        val own = slotAt(place) ?: return false
        val centre = finger - grip + Offset(own.size.width / 2f, own.size.height / 2f)
        val target = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index != place && it.contains(centre) } ?: return false
        order = order?.moved(place, target.index)
        place = target.index
        rearranged = true
        return true
    }

    /**
     * The list has got its pages in the new [order] and is about to lay them out. It would hold on to
     * its first page by its key and go along when that is one that changed places; it stays where it is.
     * Any earlier is too early: laid out once more with the old order, it knows its first page again.
     */
    fun onArranged() {
        if (!rearranged) return
        rearranged = false
        grid.requestScrollToItem(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
    }

    /**
     * Lets go: the page flies the rest of its way in [scope], with the [velocity] of the finger.
     * Taken away from the finger (not [kept]) it flies home again.
     */
    fun letGo(velocity: Offset, scope: CoroutineScope, spec: AnimationSpec<Offset>, kept: Boolean = true): PageMove? {
        val id = held ?: return null
        val from = before.indexOf(id)
        val still = (finger - pressed).getDistance() < (slotAt(place)?.size?.width ?: 0) / 8f
        if (!kept) {
            order = before
            place = from
            rearranged = true
        }
        slotAt(place)?.let { slot ->
            val flight = Flight(Animatable(finger - grip - slot.at(), Offset.VectorConverter))
            flights[id] = flight
            flight.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    flight.left.animateTo(Offset.Zero, spec, velocity)
                } finally {
                    if (flights[id] === flight) flights.remove(id)
                }
            }
        }
        held = null
        underWay = false
        return if (kept) PageMove(id, from, place, still) else null
    }

    /** The notebook has its pages in the order [ids]. */
    fun onStored(ids: List<String>) {
        val mine = order ?: return
        when {
            // Another window took a page away or added one: what is held has no place any more.
            ids.size != mine.size || !ids.containsAll(mine) -> {
                held = null
                underWay = false
                order = null
            }
            held == null && ids != before -> order = null
        }
    }

    /**
     * Goes on with the list while the page is held within [edge] of its upper or lower end, faster
     * towards it, up to [fastest] px a second. Frames are only asked for while there is somewhere to go.
     */
    suspend fun scrollAtEdges(edge: Float, fastest: Float) {
        snapshotFlow { speedAt(finger.y, edge).let { (it < 0f && grid.canScrollBackward) || (it > 0f && grid.canScrollForward) } }.collectLatest { onward ->
            if (!onward) return@collectLatest
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                grid.scrollBy(speedAt(finger.y, edge) * fastest * ((now - last) / 1e9f).coerceAtMost(0.05f))
                last = now
                makeRoom()
            }
        }
    }

    /** From -1 (up) to 1 (down). */
    private fun speedAt(y: Float, edge: Float): Float {
        if (held == null || !underWay) return 0f
        val height = with(grid.layoutInfo) { viewportEndOffset - viewportStartOffset }
        return when {
            height <= 2 * edge -> 0f
            y < edge -> -((edge - y) / edge).coerceAtMost(1f)
            y > height - edge -> ((y - height + edge) / edge).coerceAtMost(1f)
            else -> 0f
        }
    }

    /** For the grid: knows where it is and takes its pages by a long press. */
    fun onGrid(enabled: () -> Boolean, ids: () -> List<String>, onTaken: () -> Unit, onSwap: () -> Unit, onLetGo: (velocity: Offset, kept: Boolean) -> Unit): Modifier =
        Modifier.onPlaced { area = it }.pointerInput(this) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                val at = currentEvent.changes.firstOrNull { it.id == press.id }?.position ?: press.position
                if (!enabled() || !take(at, ids())) return@awaitEachGesture
                onTaken()
                val tracker = VelocityTracker()
                var kept = false
                try {
                    while (true) {
                        // In the first pass: neither the list nor the card under the finger sees it move or leave.
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == press.id }
                        if (change == null || change.isConsumed) break
                        tracker.addPointerInputChange(change)
                        val amount = change.positionChangeIgnoreConsumed()
                        change.consume()
                        if (change.changedToUpIgnoreConsumed()) {
                            kept = true
                            break
                        }
                        if (carry(amount, viewConfiguration.touchSlop)) onSwap()
                    }
                } finally {
                    onLetGo(if (kept) tracker.calculateVelocity().let { Offset(it.x, it.y) } else Offset.Zero, kept)
                }
            }
        }

    /** For the card of [id] while it is held or flies: away from its place, wherever that is just now. */
    fun onCard(id: String): Modifier = Modifier.layout { measurable, constraints ->
        val card = measurable.measure(constraints)
        layout(card.width, card.height) {
            val own = coordinates
            val whole = area?.takeIf { it.isAttached }
            val away = when {
                id == held && own != null && whole != null -> finger - grip - whole.localPositionOf(own, Offset.Zero)
                else -> flights[id]?.left?.value ?: Offset.Zero
            }
            card.place(away.round())
        }
    }
}

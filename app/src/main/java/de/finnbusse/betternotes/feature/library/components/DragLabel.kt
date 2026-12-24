package de.finnbusse.betternotes.feature.library.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.feature.library.Carried
import de.finnbusse.betternotes.feature.library.Landing
import de.finnbusse.betternotes.feature.library.LibraryDragState
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * What is being dragged. Its picture lifts out of the card it lies in and hangs just above the
 * finger, several on top of each other with their number; over a folder it shrinks. Let go, it
 * flies on with the finger's speed: into the folder, where it disappears behind the front, or
 * home. A card lies in a list, and what the list cuts off of it is not to be seen: the picture
 * comes out from under that edge and goes back under it. All of this is read while drawing: the
 * picture is composed once.
 */
@Composable
fun DragLabel(state: LibraryDragState) {
    for (dropped in state.dropped) key(dropped) {
        LaunchedEffect(dropped) {
            delay(DroppedForGoodMs)
            state.dropped -= dropped
        }
    }
    val carried = state.carried ?: return
    key(carried) { CarriedPicture(state, carried) }
}

/** Longer than writing a move takes. What is not in its folder by then is shown again where it is. */
private const val DroppedForGoodMs = 5_000L

@Composable
private fun CarriedPicture(state: LibraryDragState, carried: Carried) {
    val motion = MaterialTheme.motionScheme
    val density = LocalDensity.current
    val lift = remember { Animatable(0f) }
    LaunchedEffect(lift) { lift.animateTo(1f, motion.fastSpatialSpec()) }
    val held = animateFloatAsState(if (state.hovered != null) 0.62f else 1f, motion.fastSpatialSpec(), label = "held")
    val hand = remember { Hand(state, carried, lift.asState(), held, density) }

    val landing = carried.landing
    val flight = if (landing == null) null else remember(landing) { Snapshot.withoutReadObservation { Flight(landing, hand) } }
    if (landing != null && flight != null) {
        LaunchedEffect(flight) {
            val way = launch {
                val moving = this
                fun look() {
                    if (flight.isThere) state.arrive(carried)
                    if (if (flight.staysInSight) flight.isAtRest else flight.isThere) moving.cancel()
                }
                // Nothing swings: a folder is no wider than what goes into it, and a card is itself
                // again as soon as its picture lies on it.
                launch { flight.apart.animateTo(Offset.Zero, motion.defaultEffectsSpec(), landing.speed) { look() } }
                launch { flight.rest.animateTo(0f, motion.defaultEffectsSpec()) { look() } }
            }
            way.join()
            state.arrive(carried)
            // The card under it is itself again before its picture goes.
            if (flight.kind == Flight.Kind.HOME) flight.lying.animateTo(1f, motion.fastEffectsSpec())
            state.finish(carried)
        }
        if (landing.over) {
            LaunchedEffect(flight) {
                state.arrive(carried)
                flight.gone.animateTo(1f, motion.defaultEffectsSpec())
                state.finish(carried)
            }
        }
    }

    val pose: () -> Pose = { flight?.pose() ?: hand.pose() }
    val origin = remember { arrayOf(Offset.Zero) }
    val inside = Modifier.drawWithContent {
        val sight = (if (flight != null) flight.sight() else hand.sight())?.translate(-origin[0])
        val front = flight?.front()
        val hidden = if (front == null) size.height else front - origin[0].y
        // Beyond the window there is nothing to cut off.
        clipRect(sight?.left ?: 0f, sight?.top ?: 0f, sight?.right ?: size.width, minOf(sight?.bottom ?: size.height, hidden)) {
            this@drawWithContent.drawContent()
        }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin[0] = it.positionInRoot() }.then(inside)) {
        val size = with(density) { hand.size.toDpSize() }
        val radius = carried.source?.radius ?: 12.dp
        val widthPx = carried.source?.widthPx ?: 480
        Box(
            Modifier.size(size).graphicsLayer {
                val p = pose()
                translationX = p.center.x - origin[0].x - this.size.width / 2f
                translationY = p.center.y - origin[0].y - this.size.height / 2f
                scaleX = p.width / this.size.width
                scaleY = scaleX
                rotationZ = p.turn
                alpha = flight?.alpha() ?: 1f
            },
        ) {
            val shown = carried.payload
            val folder = shown.folder
            if (folder != null) {
                FolderPicture(folder, shown.documents, Modifier.fillMaxSize(), radius, widthPx)
            } else {
                // The second one looks out from under the first, but only while they are held.
                for (index in shown.documents.lastIndex.coerceAtMost(1) downTo 0) {
                    val sheet = Modifier.fillMaxSize().graphicsLayer {
                        val lifted = pose().lifted
                        rotationZ = 7f * index * lifted
                        shadowElevation = (6 - 2 * index).dp.toPx() * lifted.coerceIn(0f, 1f)
                        shape = RoundedCornerShape(radius)
                    }
                    DocumentPreview(shown.documents[index], sheet, radius, widthPx)
                }
            }
            if (shown.ids.size > 1) {
                val scheme = MaterialTheme.colorScheme
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .graphicsLayer {
                            // Around the corner and as large as it is, whatever became of the picture.
                            val p = pose()
                            val picture = p.width / hand.size.width
                            scaleX = p.lifted.coerceAtLeast(0f) / picture
                            scaleY = scaleX
                            translationX = this.size.width / 2f - 5.dp.toPx() / picture
                            translationY = 5.dp.toPx() / picture - this.size.height / 2f
                        }
                        .background(scheme.primary, CircleShape)
                        .defaultMinSize(minWidth = 26.dp, minHeight = 26.dp)
                        .padding(horizontal = 7.dp),
                    Alignment.Center,
                ) {
                    Text(shown.ids.size.toString(), style = MaterialTheme.typography.labelMediumEmphasized, color = scheme.onPrimary)
                }
            }
        }
    }
}

/** How the picture lies, in root coordinates: around [center], [turn]ed by degrees, [lifted] from 0 (on a card) to 1 (held). */
internal class Pose(val center: Offset, val width: Float, val turn: Float, val lifted: Float)

private fun mix(a: Pose, b: Pose, t: Float) = Pose(lerp(a.center, b.center, t), lerp(a.width, b.width, t), lerp(a.turn, b.turn, t), lerp(a.lifted, b.lifted, t))

private fun lying(box: Rect) = Pose(box.center, box.width, 0f, 0f)

/** This list, open on every side as far as [picture] reaches beyond it, times [by]. */
private fun Rect.openFor(picture: Rect, by: Float) = Rect(
    left - by * (left - picture.left).coerceAtLeast(0f),
    top - by * (top - picture.top).coerceAtLeast(0f),
    right + by * (picture.right - right).coerceAtLeast(0f),
    bottom + by * (picture.bottom - bottom).coerceAtLeast(0f),
)

/** The picture on its way from the card to the finger, and then with it. */
private class Hand(private val state: LibraryDragState, val carried: Carried, private val lift: State<Float>, private val held: State<Float>, val density: Density) {
    private val from: Rect? = carried.from?.takeIf { !it.isEmpty }

    /** As large as the picture on the card. */
    val size: Size = from?.size ?: with(density) { Size(HeldWidth.toPx(), HeldWidth.toPx() / PictureRatio) }

    fun height(width: Float) = width * size.height / size.width

    /** It follows the finger from the first moment on, so it is with it once it has caught up. */
    fun pose(): Pose = if (from == null) hanging() else mix(lying(from), hanging(), lift.value)

    private fun hanging(): Pose = with(density) {
        val width = HeldWidth.toPx() * held.value
        Pose(state.pointer - Offset(0f, 10.dp.toPx() * held.value + height(width) / 2f), width, -3f, 1f)
    }

    /** What is to be seen of it: on its card as much as the list shows, in the hand all of it. */
    fun sight(): Rect? {
        val list = carried.list?.sight() ?: return null
        val held = hanging()
        // It hangs askew, with a second one under it, their number and a shadow.
        val around = with(density) { 24.dp.toPx() }
        return list.openFor(Rect(held.center, 0f).inflate(held.width / 2f + around), lift.value)
    }
}

/** The way of the picture after it was let go: to a place that may be moving itself, with the speed it had. */
private class Flight(landing: Landing, private val hand: Hand) {
    enum class Kind {
        /** Back into its card. */
        HOME,

        /** The card is gone. */
        NOWHERE,

        /** Into a folder, to lie there as the front sheet. */
        FRONT_SHEET,

        /** Into a folder, behind what lies there. */
        BEHIND_FLAP,

        /** Into the icon or the name of a folder. */
        NAME,
    }

    private val target = landing.target
    private val mouth = target?.mouth
    val kind: Kind = when {
        target == null -> if (hand.carried.source?.picture?.here == true) Kind.HOME else Kind.NOWHERE
        mouth?.flap?.here != true -> Kind.NAME
        else -> {
            // The folder shows the latest ones: does the uppermost of these become the front one?
            val dropped = hand.carried.payload.takeIf { it.folder == null }?.documents.orEmpty()
            val latest = (dropped + listOfNotNull(mouth.front)).maxByOrNull { it.modifiedAt }
            if (latest != null && latest === dropped.firstOrNull()) Kind.FRONT_SHEET else Kind.BEHIND_FLAP
        }
    }
    private val behindFlap = kind == Kind.FRONT_SHEET || kind == Kind.BEHIND_FLAP
    private val from = hand.pose()
    private val seenFrom = hand.sight()

    init {
        mouth?.takesInFront = kind == Kind.FRONT_SHEET
    }

    private val bottom = from.center.y + hand.height(from.width) / 2f

    /** How far it still is from where it goes, and how much it still looks as it did in the hand: 1..0. */
    val apart = Animatable(goal().let { from.center - it.center + Offset(0f, above(it, from.center.x - it.center.x)) }, Offset.VectorConverter)
    val rest = Animatable(1f)

    /** 0..1 while it lies on its card and that is itself again. */
    val lying = Animatable(0f)

    /** 0..1 while the list goes in which it flies. */
    val gone = Animatable(0f)

    private val near = with(hand.density) { 2.dp.toPx() }
    val isThere: Boolean get() = rest.value < 0.05f && apart.value.getDistance() < near
    val isAtRest: Boolean get() = apart.value.getDistance() < 0.5f && apart.velocity.getDistance() < 30f && abs(rest.value) < 0.005f

    /** What has arrived is to be seen until the thing itself is there. */
    val staysInSight: Boolean get() = kind == Kind.HOME || kind == Kind.FRONT_SHEET

    fun pose(): Pose {
        val goal = goal()
        val t = rest.value
        // Asked for while it lies there too: the card under it may be moving.
        lying.value
        val center = goal.center + apart.value - Offset(0f, above(goal, apart.value.x))
        return Pose(center, lerp(goal.width, from.width, t).coerceAtLeast(1f), lerp(goal.turn, from.turn, t), from.lifted * t)
    }

    /** Paper goes into a pocket from above: as long as it is [beside] the opening it stays over it by this much. */
    private fun above(goal: Pose, beside: Float): Float {
        if (!behindFlap) return 0f
        val u = besideness(goal, beside)
        return (goal.center.y + hand.height(goal.width) / 2f - mouth!!.flap.box()!!.top).coerceAtLeast(0f) * u * (2f - u)
    }

    /** 1 where it would stick out at the side of the folder, 0 in the middle. */
    private fun besideness(goal: Pose, beside: Float) = (abs(beside) / (goal.width / 4f)).coerceAtMost(1f)

    /** From where on down the front of the folder hides it; null where nothing does. */
    fun front(): Float? {
        if (!behindFlap || besideness(goal(), apart.value.x) == 1f) return null
        val top = mouth!!.flap.box()!!.top
        // Let go before it, it slips behind it from below.
        return maxOf(top, lerp(top, bottom, rest.value.coerceIn(0f, 1f)))
    }

    /** What is to be seen of it: all of it in the hand, at the end as much as the list shows. */
    fun sight(): Rect? {
        val list = hand.carried.list?.sight()
        if (list == null || seenFrom == null || kind == Kind.NOWHERE || kind == Kind.NAME) return null
        return lerp(list, seenFrom, rest.value.coerceIn(0f, 1f))
    }

    fun alpha(): Float = (1f - gone.value / 0.35f).coerceIn(0f, 1f) * when (kind) {
        Kind.NOWHERE -> rest.value.coerceIn(0f, 1f)
        Kind.NAME -> (rest.value * 2f).coerceIn(0f, 1f)
        else -> 1f
    }

    private fun goal(): Pose = when (kind) {
        Kind.HOME -> lying(home())
        Kind.NOWHERE -> from
        Kind.FRONT_SHEET -> frontSheet(mouth!!.picture.box()!!, mouth.open())
        Kind.BEHIND_FLAP -> {
            val width = minOf(from.width, frontSheet(mouth!!.picture.box()!!, 0f).width)
            Pose(Offset(mouth.picture.box()!!.center.x, mouth.flap.box()!!.top + hand.height(width) / 2f), width, 0f, 0f)
        }
        Kind.NAME -> Pose((mouth?.picture?.box() ?: target!!.bounds).center, with(hand.density) { 20.dp.toPx() }, 0f, 0f)
    }

    /** Where its card is; of one that is out of sight, right behind the edge of the list. */
    private fun home(): Rect {
        val box = hand.carried.source!!.picture.box()!!
        val list = hand.carried.list?.sight() ?: return box
        val back = if (box.bottom < list.top) list.top - box.bottom else if (box.top > list.bottom) list.bottom - box.top else 0f
        return box.translate(0f, back)
    }
}

/** Small enough to see where it goes. */
private val HeldWidth = 124.dp

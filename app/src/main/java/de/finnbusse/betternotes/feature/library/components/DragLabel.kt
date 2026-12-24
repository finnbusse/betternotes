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
import androidx.compose.ui.graphics.ClipOp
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
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * What is being dragged. Its picture lifts out of the card it lies in and hangs just above the
 * finger, several on top of each other with their number; over a folder it shrinks. Let go, it
 * flies on with the finger's speed: into the folder, where it disappears behind the front, or
 * home. All of this is read while drawing: the picture is composed once.
 */
@Composable
fun DragLabel(state: LibraryDragState) {
    val carried = state.carried ?: return
    key(carried) { CarriedPicture(state, carried) }
}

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
            val home = flight.kind == Flight.Kind.HOME
            // A folder is no wider than what goes into it: nothing swings out at its other side.
            val into = motion.defaultEffectsSpec<Offset>()
            val way = launch {
                val moving = this
                fun look() {
                    if (flight.isThere) state.arrive(carried)
                    if (if (flight.staysInSight) flight.isAtRest else flight.isThere) moving.cancel()
                }
                launch { flight.apart.animateTo(Offset.Zero, if (home) motion.defaultSpatialSpec() else into, landing.speed) { look() } }
                launch { flight.rest.animateTo(0f, if (home) motion.defaultSpatialSpec() else motion.defaultEffectsSpec()) { look() } }
            }
            way.join()
            state.arrive(carried)
            // The card under it is itself again before its picture goes.
            if (home) Animatable(0f).animateTo(1f, motion.fastEffectsSpec())
            state.finish(carried)
        }
    }

    val pose: () -> Pose = { flight?.pose() ?: hand.pose() }
    val origin = remember { arrayOf(Offset.Zero) }
    val inside = Modifier.drawWithContent {
        val front = flight?.front()?.translate(-origin[0])
        if (front == null) {
            drawContent()
        } else {
            clipRect(front.left, front.top, front.right, front.bottom, ClipOp.Difference) { this@drawWithContent.drawContent() }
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

/** The picture on its way from the card to the finger, and then with it. */
private class Hand(private val state: LibraryDragState, val carried: Carried, private val lift: State<Float>, private val held: State<Float>, val density: Density) {
    private val from: Rect? = carried.from?.takeIf { !it.isEmpty }

    /** As large as the picture on the card. */
    val size: Size = from?.size ?: with(density) { Size(HeldWidth.toPx(), HeldWidth.toPx() / PictureRatio) }

    /** It follows the finger from the first moment on, so it is with it once it has caught up. */
    fun pose(): Pose {
        val hanging = with(density) {
            val width = HeldWidth.toPx() * held.value
            val height = width * size.height / size.width
            Pose(state.pointer - Offset(0f, 10.dp.toPx() * held.value + height / 2f), width, -3f, 1f)
        }
        return if (from == null) hanging else mix(lying(from), hanging, lift.value)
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
    private val from = hand.pose()

    init {
        mouth?.takesInFront = kind == Kind.FRONT_SHEET
    }

    private val bottom = from.center.y + height(from.width) / 2f

    /** How far it still is from where it goes, and how much it still looks as it did in the hand: 1..0. */
    val apart = Animatable(from.center - goal().center, Offset.VectorConverter)
    private val way = apart.value.getDistance()
    val rest = Animatable(1f)

    val isThere: Boolean get() = rest.value < 0.05f && apart.value.getDistance() < maxOf(with(hand.density) { 2.dp.toPx() }, 0.1f * way)
    val isAtRest: Boolean get() = apart.value.getDistance() < 0.5f && apart.velocity.getDistance() < 30f && abs(rest.value) < 0.005f

    /** What has arrived is to be seen until the thing itself is there. */
    val staysInSight: Boolean get() = kind == Kind.HOME || kind == Kind.FRONT_SHEET

    fun pose(): Pose {
        val goal = goal()
        val t = rest.value
        return Pose(goal.center + apart.value, lerp(goal.width, from.width, t).coerceAtLeast(1f), lerp(goal.turn, from.turn, t), from.lifted * t)
    }

    /** Where the front of the folder hides it, all the way down; null where nothing does. */
    fun front(): Rect? {
        val flap = mouth?.flap?.takeIf { kind == Kind.FRONT_SHEET || kind == Kind.BEHIND_FLAP }?.box() ?: return null
        // Let go before it, it slips behind it from below.
        return Rect(flap.left, maxOf(flap.top, lerp(flap.top, bottom, rest.value.coerceIn(0f, 1f))), flap.right, Float.MAX_VALUE / 4f)
    }

    fun alpha(): Float = when (kind) {
        Kind.NOWHERE -> rest.value.coerceIn(0f, 1f)
        Kind.NAME -> (rest.value * 2f).coerceIn(0f, 1f)
        else -> 1f
    }

    private fun height(width: Float) = width * hand.size.height / hand.size.width

    private fun goal(): Pose = when (kind) {
        Kind.HOME -> lying(hand.carried.source!!.picture.box()!!)
        Kind.NOWHERE -> from
        Kind.FRONT_SHEET -> frontSheet(mouth!!.picture.box()!!, mouth.open())
        Kind.BEHIND_FLAP -> {
            val width = minOf(from.width, frontSheet(mouth!!.picture.box()!!, 0f).width)
            Pose(Offset(mouth.picture.box()!!.center.x, mouth.flap.box()!!.top + height(width) / 2f), width, 0f, 0f)
        }
        Kind.NAME -> Pose((mouth?.picture?.box() ?: target!!.bounds).center, with(hand.density) { 20.dp.toPx() }, 0f, 0f)
    }
}

/** Small enough to see where it goes. */
private val HeldWidth = 124.dp

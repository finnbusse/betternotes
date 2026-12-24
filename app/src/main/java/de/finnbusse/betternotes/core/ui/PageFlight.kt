package de.finnbusse.betternotes.core.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// A notebook opens out of its card: the page lifts off the small picture in the library and grows
// into the editor, and goes home into the card, wherever that lies by then. The library stands still
// underneath. Without a card in sight the editor comes and goes with a fade.
//
// What flies is only drawn elsewhere. The editor is composed once and laid out where it belongs from
// the first frame on, so a pen that touches on the way ends the flight and writes where it is. When
// one has left the editor the touches go to the library, as soon as no hand is on the editor any more.

/** Knows the pictures of notebooks in the library, and the change of screens that is under way. */
@Stable
class PageFlights {
    internal val pictures = ArrayList<FlightPictureNode>()

    /** The library as it is laid out now; pictures in windows of their own (menus, sheets) lie in another tree. */
    internal var library: LayoutCoordinates? = null

    /** Where the library was touched last. */
    internal var touched = Offset.Zero

    /** Where the page lay that opened last: of several pictures of a notebook it goes home into the nearest. */
    internal var openedAt = Offset.Zero

    /** One notebook takes the place of another, without the library. */
    internal var overEditor = false
        private set

    /** The back gesture is under way: the finger is the clock. */
    internal var pulled = false
        private set

    private var tapped: FlightPictureNode? = null

    /** The notebook [docId] is about to open by a touch in the library: out of the picture nearest to it. */
    fun openFromCard(docId: String) {
        tapped = find(docId, touched)
    }

    /** Screens begin to change: from one editor to another one ([overEditor]), or [pulled] by a back gesture. */
    fun begin(overEditor: Boolean, pulled: Boolean = false) {
        this.overEditor = overEditor
        this.pulled = pulled
    }

    /** The picture the notebook [docId] opens out of, or null when no card was touched for it. */
    internal fun take(docId: String): FlightPictureNode? = tapped?.takeIf { it.docId == docId && it.isAttached }.also { tapped = null }

    /** The picture of the notebook that is nearest to [near], of those one can see. */
    internal fun find(docId: String, near: Offset): FlightPictureNode? {
        var best: FlightPictureNode? = null
        var distance = Float.MAX_VALUE
        for (picture in pictures) {
            if (picture.docId != docId) continue
            val at = picture.rect() ?: continue
            val d = (at.center - near).getDistanceSquared()
            if (d < distance) {
                best = picture
                distance = d
            }
        }
        return best
    }

    /** The library shows notebooks: one that is not among them has no card there. */
    internal val showsCards: Boolean get() = pictures.any { it.rect() != null }
}

/** Around the library: the pictures of notebooks in it tell where they are. */
val LocalPageFlights = staticCompositionLocalOf<PageFlights?> { null }

/** Around the editor: where it shows the page a notebook opens with. */
val LocalFlightPage = staticCompositionLocalOf<FlightPage?> { null }

/** What a flight asks the canvas that shows the notebook [docId]. */
@Stable
class FlightPage internal constructor(val docId: String) {
    /** The canvas in the editor. */
    var canvas: LayoutCoordinates? = null

    /**
     * What becomes the small picture lies [at] here (px); [isPictured] when it is what the picture
     * shows, and not another page or a part of it seen close up.
     */
    class Place(val at: Rect, val isPictured: Boolean)

    /** Where the page lies on the canvas, and beyond it. Null before it is laid out. */
    var place: () -> Place? = { null }

    /** The page is drawn with everything on it: the small picture need not stand in for it any more. */
    var isShown by mutableStateOf(false)

    internal var editor: LayoutCoordinates? = null

    /** [place] in px of the editor. */
    internal fun inEditor(): Place? {
        val canvas = canvas?.takeIf { it.isAttached } ?: return null
        val editor = editor?.takeIf { it.isAttached } ?: return null
        val place = place() ?: return null
        if (place.at.width < 1f) return null
        return Place(place.at.translate(editor.localPositionOf(canvas, Offset.Zero)), place.isPictured)
    }
}

/** The finger draws the page along: a spring would be home at half the way. */
private val Pulled = tween<Float>(300, easing = CubicBezierEasing(0.3f, 0f, 0.6f, 1f))

/** 0 while the screen is not there, 1 when it is. As long as it moves, the screen below stays as well. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AnimatedVisibilityScope.flightProgress(flights: PageFlights): State<Float> {
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    return transition.animateFloat({ flights.spec(spatial, effects) }, label = "flight") { if (it == EnterExitState.Visible) 1f else 0f }
}

private fun PageFlights.spec(normal: FiniteAnimationSpec<Float>, overEditor: FiniteAnimationSpec<Float>) = when {
    pulled -> Pulled
    this.overEditor -> overEditor
    else -> normal
}

/** The library: stands still under the pages that fly, and knows where its pictures are. */
@Composable
fun AnimatedVisibilityScope.UnderFlights(flights: PageFlights, content: @Composable () -> Unit) {
    flightProgress(flights)
    Box(
        Modifier
            .fillMaxSize()
            .onPlaced { flights.library = it }
            .then(PressElement { flights.touched = it }),
        propagateMinConstraints = true,
    ) { CompositionLocalProvider(LocalPageFlights provides flights, content = content) }
}

/**
 * The editor of the notebook [docId]: grows out of the card it was opened with, and goes back into it.
 * [isGone] when it is not what one is at any more: a way that is turned back is played backwards, and
 * the change of screens itself knows nothing of it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AnimatedVisibilityScope.Flying(flights: PageFlights, docId: String, isGone: Boolean, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    val progress = flightProgress(flights)
    val fadeIn = motion.defaultEffectsSpec<Float>()
    val fadeOver = motion.fastEffectsSpec<Float>()
    val fade = transition.animateFloat({ flights.spec(fadeIn, fadeOver) }, label = "fade") { if (it == EnterExitState.Visible) 1f else 0f }
    val flight = remember(flights, docId) { Flight(flights, docId) }
    val leaving = isGone || transition.targetState != EnterExitState.Visible
    val here = !leaving && transition.currentState == EnterExitState.Visible
    // The small picture stays in the place of the page until that has its ink.
    val cover = animateFloatAsState(if (flight.page.isShown || here) 0f else 1f, motion.defaultEffectsSpec(), label = "cover")
    val backdrop = BnTheme.backdrop
    SideEffect { flight.onState(here, leaving, progress.value) }
    DisposableEffect(flight) { onDispose { flight.end() } }
    Box(
        Modifier
            .fillMaxSize()
            .drawWithContent {
                if (here) drawContent() else with(flight) { draw(leaving, if (isGone && !isHeld) AWAY else 0f, progress, fade, cover, backdrop) }
            },
        propagateMinConstraints = true,
    ) {
        // An editor that one has left lies far away and is drawn back: what is under it gets the touches.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { translationX = if (isGone && !flight.isHeld) AWAY else 0f }
                .then(PressElement(onHold = { flight.isHeld = it }) { flight.land() })
                .onPlaced { flight.page.editor = it },
            propagateMinConstraints = true,
        ) { CompositionLocalProvider(LocalFlightPage provides flight.page, content = content) }
    }
}

/** How far (px) an editor that one has left lies from where it is drawn. */
private const val AWAY = 8192f

/** One editor on its way out of a card and into it. */
internal class Flight(private val flights: PageFlights, private val docId: String) {
    val page = FlightPage(docId)

    /** A finger or pen is on the editor. What it does there goes on where it is, whatever becomes of the editor meanwhile. */
    var isHeld by mutableStateOf(false)

    /** The picture in the library that belongs to the page, empty while the page is away. */
    private var home: FlightPictureNode? = null
        set(value) {
            if (value === field) return
            if (field?.flight === this) field?.flight = null
            field = value
            value?.flight = this
        }

    /** Where that picture lies (px of the window), and what it shows. Null: there is none, or it is not known yet. */
    private var card: Rect? = null
    private var shown: Bitmap? = null
    private var picture: ImageBitmap? = null
    private var paper = Color.White
    private var aspect = 1f
    private var endless = false
    private var spine = Color.Unspecified

    /** How much of the way out of the card the page had behind it when it was drawn last. */
    private var way = 0f

    /** So much of the way it had behind it at the start: it was on its way home when its card was tapped again. */
    private var from = 0f

    /** And that is what became of this one: its page goes on in the editor that was opened then. */
    private var isTaken = false

    /** The progress at which the page fills the window. It is less than 1 when it was touched or found its card on the way ([waited]). */
    private var full = 1f
    private var waited = false

    /** Where on the way (in parts of it) it turned back, and the card it came from. */
    private var turnedAt = 0f
    private var cameFrom: Rect? = null

    private var isLeaving = false
    private var isHere = false
    private var hasLeft = false

    /** No card for it in the library: it fades, on the way back perhaps only from the moment that is known ([late]). */
    private var plain = false
    private var late = false

    /** It came over another editor, or goes away under one. */
    private val replaces = flights.overEditor
    private var isReplaced = false

    /** A touch wants the editor where it is. */
    private var landed by mutableStateOf(false)

    /** Where the editor shows the page, as long as that is only guessed, and from which part of the way on it is known. */
    private var known: FlightPage.Place? = null
    private var knownFrom = 0f

    private val path = Path()
    private val shade = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val veil = Paint()

    private var start = flights.take(docId).takeUnless { replaces }

    init {
        // Once: the library puts what was opened in another place while the page still comes out of here.
        card = start?.rect()?.also { flights.openedAt = it.center }
        if (card != null) start?.let {
            look(it)
            it.flight?.let { old ->
                from = old.way
                known = old.known
            }
        }
        plain = card == null
    }

    private fun look(at: FlightPictureNode) {
        if (at.picture !== shown) {
            shown = at.picture
            picture = shown?.asImageBitmap()
        }
        paper = at.paper
        aspect = at.aspect
        endless = at.endless
        spine = at.spine
    }

    /** How much of the way lies behind the page at [progress]. */
    private fun part(progress: Float) = lerp(from, 1f, progress / full)

    /** The state of the change of screens, before the frame in which it is seen; [progress] of the way. */
    fun onState(here: Boolean, leaving: Boolean, progress: Float) {
        start?.let { if (card != null) home = it }
        start = null
        if (here) {
            page.isShown = true // whoever is in it has seen it: nothing stands in for it any more
            if (!isHere) end()
        } else if (leaving && !isLeaving) {
            isReplaced = flights.overEditor
            if (isHere || landed) {
                // sets out from where it lies, for a card that is still to be found
                full = if (landed) progress.coerceAtLeast(MIN_WAY) else 1f
                waited = false
                plain = false
                card = null
                turnedAt = 0f
                from = 0f
            } else if (!plain) {
                turnedAt = part(progress)
                if (from > 0f) {
                    full = progress.coerceAtLeast(MIN_WAY) / turnedAt
                    from = 0f
                }
                cameFrom = card
                home = null
            }
            landed = false
            hasLeft = true
            // it sets out from here, whatever becomes of the editor from now on
            known = page.inEditor() ?: known
            knownFrom = 0f
        }
        isHere = here
        isLeaving = leaving
    }

    /** The editor is touched while it comes: it is where it belongs from this moment on. */
    fun land() {
        if (!isHere && !isLeaving) landed = true
    }

    /** The way is over: the editor is there, or gone. */
    fun end() {
        home = null
        card = null
        cameFrom = null
        picture = null
        shown = null
        known = null
        knownFrom = 0f
        full = 1f
        from = 0f
        waited = false
        turnedAt = 0f
        plain = false
        late = false
        hasLeft = false
        landed = false
    }

    /** Draws the editor on its way; it lies [away] px from where it belongs. */
    fun ContentDrawScope.draw(leaving: Boolean, away: Float, progress: State<Float>, fade: State<Float>, cover: State<Float>, backdrop: Color) {
        if (landed && !leaving) return drawContent()
        if (leaving && isReplaced) return drawAt(away)
        if (replaces && !hasLeft) return faded(fade.value) { drawContent() }
        val p = progress.value
        if (leaving && !plain) findHome(p)
        home?.flight?.let { if (it !== this@Flight) isTaken = true }
        if (isTaken) return
        // out of the card it may swing a little beyond its place; a page that was pulled lies back down in it
        val q = part(p).coerceIn(0f, if (hasLeft) 1f else 2f)
        way = q
        val card = card
        if (card == null) {
            if (plain) {
                // first the library goes, then the editor comes, and the other way round
                val there = if (late) q else fade.value
                drawRect(backdrop, alpha = (2f * there).coerceIn(0f, 1f))
                if (there > 0.5f) faded(2f * there - 1f) {
                    val s = lerp(0.96f, 1f, (2f * q - 1f).coerceAtLeast(0f))
                    withTransform({ scale(s, s) }) { this@draw.drawAt(away) }
                }
            } else {
                waited = true
                drawAt(away)
            }
            return
        }
        // arrived: the card has its picture back, in the frame before this one
        if (leaving && p <= 0f) {
            if (home?.flight == null) return
            home?.flight = null
        } else {
            home?.flight = this@Flight
        }
        val at = if (turnedAt > 0f) lerp(card, cameFrom ?: card, (q / turnedAt).coerceIn(0f, 1f)) else card
        fly(q, at, away, cover.value, backdrop)
    }

    /** Looks where the page belongs in the library, in every frame: the list may still be coming, or move. */
    private fun findHome(p: Float) {
        val from = home?.takeIf { it.rect() != null } ?: flights.find(docId, flights.openedAt)
        if (from != null) {
            if (card == null && waited) {
                full = p.coerceAtLeast(MIN_WAY)
                known = page.inEditor() ?: known
            }
            home = from
            card = from.rect()
            look(from)
        } else if (card == null && (flights.showsCards || p < full * WAIT)) {
            plain = true
            late = true
            if (waited) full = p.coerceAtLeast(MIN_WAY)
        }
    }

    /**
     * The page a part [q] of the way from the [card] to where the editor shows it, under the small
     * picture as far as that has to [cover] it.
     */
    private fun ContentDrawScope.fly(q: Float, card: Rect, away: Float, cover: Float, backdrop: Color) {
        val inside = q.coerceIn(0f, 1f)
        // where the whole page would lie, of which the card shows the upper part, and where it goes
        val side = if (endless) 0f else 12.dp.toPx()
        val guess = Rect(Offset(side, if (endless) 0f else 88.dp.toPx()), Size(size.width - 2 * side, (size.width - 2 * side) / aspect))
        val now = page.inEditor()
        if (!isLeaving && now != null) {
            if (known == null) knownFrom = inside
            known = now
        }
        val there = known?.at ?: guess
        // an editor that one leaves may still be laid out anew: the page is taken from where it lies in it
        val real = now?.at ?: there
        // The picture lies on the page it shows. In place of anything else it comes after that has
        // gone from the paper: never are two things to be read on top of each other.
        val isPictured = known?.isPictured ?: true
        val covered = max(cover, if (hasLeft) 1f - q / (if (isPictured) 0.4f else 0.7f) else 0f).coerceIn(0f, 1f)
        val target = if (knownFrom > 0f && inside < 1f) lerp(guess, there, ((inside - knownFrom) / (1f - knownFrom)).coerceIn(0f, 1f)) else there
        val width = max(card.width, card.height * aspect)
        val left = lerp(card.center.x - width / 2f, target.left, q)
        val top = lerp(card.top, target.top, q)
        val wide = lerp(width, target.width, q)
        val box = lerp(card, size.toRect(), inside)
        val radius = lerp(min(12.dp.toPx(), card.height * 0.16f), 0f, inside)
        drawIntoCanvas {
            // soft, and gone at both ends: in the card it lies on the paper, in the end it is the window
            val alpha = 44f * min(1f, inside / 0.1f) * (1f - inside)
            // around a page lies the window, a board has no end
            shade.color = (if (endless) paper else backdrop).toArgb()
            shade.setShadowLayer(18.dp.toPx(), 0f, 5.dp.toPx(), alpha.roundToInt() shl 24)
            it.nativeCanvas.drawRoundRect(box.left, box.top, box.right, box.bottom, radius, radius, shade)
        }
        path.rewind()
        path.addRoundRect(RoundRect(box, CornerRadius(radius)))
        clipPath(path) {
            if (covered < if (isPictured) 1f else 0.5f) {
                val s = wide / real.width
                // what of the page lies beyond the canvas is not drawn there
                drawRect(paper, Offset(left, top), Size(wide, real.height * s))
                withTransform({
                    translate(left - real.left * s, top - real.top * s)
                    scale(s, s, Offset.Zero)
                }) { this@fly.drawAt(away) }
            }
            if (!isPictured && covered > 0f) drawRect(paper, box.topLeft, box.size, (covered * 2f).coerceAtMost(1f))
            val seen = if (isPictured) covered else covered * 2f - 1f
            if (seen > 0f) drawPicture(left, top, wide, seen)
            if (spine.isSpecified && q < 0.2f) drawSpine(spine, box, 1f - q / 0.2f)
        }
    }

    /** The small picture, as large as the page. */
    private fun DrawScope.drawPicture(left: Float, top: Float, width: Float, alpha: Float) {
        val height = width / aspect
        val picture = picture ?: return drawRect(paper, Offset(left, top), Size(width, height), alpha)
        drawImage(
            picture,
            dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
            dstSize = IntSize(width.roundToInt(), height.roundToInt()),
            alpha = alpha,
        )
    }

    private fun ContentDrawScope.drawAt(away: Float) {
        if (away == 0f) drawContent() else withTransform({ translate(-away, 0f) }) { this@drawAt.drawContent() }
    }

    private inline fun ContentDrawScope.faded(alpha: Float, block: ContentDrawScope.() -> Unit) {
        if (alpha >= 1f) return block()
        drawIntoCanvas {
            veil.alpha = alpha.coerceIn(0f, 1f)
            it.saveLayer(size.toRect(), veil)
            block()
            it.restore()
        }
    }

    private companion object {
        /** So much of the way back is left to a library that still reads what is in it. */
        const val WAIT = 0.7f
        const val MIN_WAY = 0.05f
    }
}

/**
 * The small picture of the first page of [docId] in the library: a page that opens lifts out of it.
 * [picture] is what it shows at the moment, on [paper] and with the [aspect] of the page, which is
 * [endless] when it is a whiteboard. A [spine] at its left edge goes along as long as the page is small.
 */
internal fun Modifier.flightPicture(docId: String, picture: Bitmap?, paper: Color, aspect: Float, endless: Boolean = false, spine: Color = Color.Unspecified): Modifier =
    this then FlightPictureElement(docId, picture, paper, aspect, endless, spine)

private data class FlightPictureElement(
    val docId: String,
    val picture: Bitmap?,
    val paper: Color,
    val aspect: Float,
    val endless: Boolean,
    val spine: Color,
) : ModifierNodeElement<FlightPictureNode>() {
    override fun create() = FlightPictureNode().also(::update)
    override fun update(node: FlightPictureNode) {
        node.docId = docId
        node.picture = picture
        node.paper = paper
        node.aspect = aspect
        node.endless = endless
        node.spine = spine
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "flightPicture"
        properties["docId"] = docId
    }
}

/** Plain fields, asked while a page flies: nothing is composed or laid out for them. */
internal class FlightPictureNode : Modifier.Node(), LayoutAwareModifierNode, DrawModifierNode, CompositionLocalConsumerModifierNode {
    var docId = ""
    var picture: Bitmap? = null
    var paper = Color.White
    var aspect = 1f
    var endless = false
    var spine = Color.Unspecified

    private var flights: PageFlights? = null
    private var coordinates: LayoutCoordinates? = null

    /** The page is on its way there: it is not in its card as well. */
    var flight: Flight? = null
        set(value) {
            if (field === value) return
            val wasAway = field != null
            field = value
            if (isAttached && wasAway != (value != null)) invalidateDraw()
        }

    override fun onAttach() {
        flights = currentValueOf(LocalPageFlights)?.also { it.pictures += this }
    }

    override fun onDetach() {
        flights?.pictures?.remove(this)
        flights = null
        coordinates = null
        flight = null
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }

    override fun ContentDrawScope.draw() {
        if (flight != null) return
        drawContent()
        if (spine.isSpecified) drawSpine(spine, size.toRect(), 1f)
    }

    /** Where it lies in the window of the library; null when less than half of it is seen, or it lies askew (in a folder, in the hand). */
    fun rect(): Rect? {
        val at = coordinates?.takeIf { it.isAttached } ?: return null
        val library = flights?.library?.takeIf { it.isAttached } ?: return null
        val root = at.findRootCoordinates()
        if (root !== library.findRootCoordinates()) return null
        val w = at.size.width.toFloat()
        val h = at.size.height.toFloat()
        val a = root.localPositionOf(at, Offset.Zero)
        val b = root.localPositionOf(at, Offset(w, h))
        val c = root.localPositionOf(at, Offset(w, 0f))
        if (abs(a.y - c.y) > 0.5f || b.x - a.x < 1f || b.y - a.y < 1f) return null
        val seen = at.boundsInRoot()
        if (seen.width * seen.height < (b.x - a.x) * (b.y - a.y) / 2f) return null
        return Rect(a, b)
    }
}

/** The slim spine of a notebook along the left edge of [page]. */
private fun DrawScope.drawSpine(color: Color, page: Rect, alpha: Float) = drawRect(color, page.topLeft, Size(4.dp.toPx(), page.height), alpha)

/**
 * Tells where a finger or pen comes down before anybody else hears of it ([onPress]), and whether
 * there is one ([onHold]): the last one is gone when everybody has heard of that.
 */
private data class PressElement(val onHold: (Boolean) -> Unit = {}, val onPress: (Offset) -> Unit) : ModifierNodeElement<PressNode>() {
    override fun create() = PressNode(onHold, onPress)
    override fun update(node: PressNode) {
        node.onHold = onHold
        node.onPress = onPress
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "press"
    }
}

private class PressNode(var onHold: (Boolean) -> Unit, var onPress: (Offset) -> Unit) : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        val changes = pointerEvent.changes
        if (pass == PointerEventPass.Initial && pointerEvent.type == PointerEventType.Press) {
            onHold(true)
            onPress((changes.firstOrNull { it.changedToDownIgnoreConsumed() } ?: return).position)
        } else if (pass == PointerEventPass.Final && pointerEvent.type == PointerEventType.Release && changes.none { it.pressed }) {
            onHold(false)
        }
    }

    override fun onCancelPointerInput() = onHold(false)
}

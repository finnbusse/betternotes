package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toRect
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.DocumentThumbnail
import de.finnbusse.betternotes.core.ui.FlightPage
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.coversCanvas
import de.finnbusse.betternotes.core.ui.drawSpine
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.SplitHost
import de.finnbusse.betternotes.feature.editor.SplitSide
import de.finnbusse.betternotes.feature.library.components.NEUTRAL_COLOR
import de.finnbusse.betternotes.feature.library.components.PictureRatio
import kotlin.math.roundToInt
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where a tab lies in the strip, also while that scrolls or the tab glides. */
internal class TabSpot {
    var at: LayoutCoordinates? = null
    private var last = Rect.Zero

    /** In px of the root; of a tab that is not laid out any more where it was. */
    fun bounds(): Rect {
        at?.takeIf { it.isAttached }?.let { last = it.findRootCoordinates().localBoundingBoxOf(it, clipBounds = false) }
        return last
    }
}

/** A tab that has come off the strip: under the finger, and after that on its way into a half or home. */
@Stable
internal class LiftedTab(
    val key: String,
    val docId: String,
    val label: String,
    val active: Boolean,
    val coverColor: Int,
    val home: TabSpot,
) {
    /** The place it was taken from, and where the finger took it (px of the root). */
    val from: Rect = home.bounds()
    var taken = Offset.Zero
        internal set
    var pointer by mutableStateOf(Offset.Zero)
        internal set

    /** The half that lies under the finger; null in the bar. */
    var aim by mutableStateOf<SplitSide?>(null)
        internal set

    /** The half it is held over, and in which it would lie; null in the bar. */
    var over: SplitSide? = null
        internal set

    /** Let go: where it goes, and how fast it was (px per second). Null while it is held. */
    var landing by mutableStateOf<Landing?>(null)
        internal set

    /** It is where it goes, and what is there can be seen again: only its picture still fades. */
    var isThere by mutableStateOf(false)
        internal set

    /**
     * @property side the half it was let go over; null: it goes home
     * @property brings its notebook was on neither half yet
     */
    class Landing(val side: SplitSide?, val brings: Boolean, val speed: Offset)
}

/**
 * Tabs that are lifted out of the strip and laid into a half of the editor. In the bar a lifted tab
 * changes its place among the others; below it the desk shows at once what letting go would do
 * ([SplitHost.offer]).
 */
@Stable
internal class TabLiftState {
    /** The tab that is held or on its way. */
    var lifted by mutableStateOf<LiftedTab?>(null)
        private set

    /** The documents of the strip as they lie while a tab is moved in it, and until the library says the same. */
    var order by mutableStateOf<List<String>?>(null)
        private set

    /** Where the canvas lies that a lifted tab becomes, and whether its page is drawn. */
    var page by mutableStateOf(FlightPage())
        private set

    private var host: SplitHost? = null
    private var tabs = emptyList<String>()
    private var origin = Offset.Zero
    private var barEnd = 0f
    private var isRtl = false
    private var onSorted: (List<String>) -> Unit = {}

    private var strip: LazyListState? = null
    var stripAt: LayoutCoordinates? = null
    private var sorted = 0
    private var rearranged = false

    /** The two names of the halves have changed places under the finger. */
    private var turned = false

    val isHeld: Boolean get() = lifted?.let { it.landing == null } == true

    /**
     * What the tabs are laid into: the halves of [host], in an editor that begins at [origin] and whose
     * bar ends at [barEnd] (px of the root). [onSorted] keeps a new order of the [tabs].
     */
    fun attach(host: SplitHost, tabs: List<String>, origin: Offset, barEnd: Float, isRtl: Boolean, onSorted: (List<String>) -> Unit) {
        this.host = host
        this.tabs = tabs
        this.origin = origin
        this.barEnd = barEnd
        this.isRtl = isRtl
        this.onSorted = onSorted
    }

    /** The place of this tab in the strip is empty. */
    fun isAway(key: String): Boolean = lifted?.let { it.key == key && !it.isThere && it.landing?.side == null } == true

    /** The page of the lifted tab comes to lie in this half. */
    fun landsOn(docId: String, side: SplitSide): Boolean = lifted?.let { it.docId == docId && it.landing?.side == side } == true

    /** Where the half on [side] lies (px of the root), also while it moves. */
    private fun boundsOf(side: SplitSide): Rect? {
        val half = host?.placeOf(side)?.half ?: return null
        return host?.desk?.boundsOf(half)?.toRect()?.translate(origin)
    }

    /** Where [tab] goes that was let go: what it brings lies down where its half will be, and goes along with one that is there. */
    fun goalOf(tab: LiftedTab): Rect? {
        val landing = tab.landing ?: return null
        val side = landing.side ?: return tab.home.bounds()
        if (!landing.brings) return boundsOf(side)
        val half = host?.placeOf(side)?.half ?: return null
        return host?.desk?.goalOf(half)?.toRect()?.translate(origin)
    }

    /** Where the page of the lifted tab lies in the half on [side], as far as that is known; else where one would lie that is [aspect] wide. */
    fun pageIn(side: SplitSide?, aspect: Float): Rect? {
        val bounds = side?.let(::boundsOf) ?: return null
        val canvas = page.canvas?.takeIf { it.isAttached }
        val place = page.place()?.at?.takeIf { it.width >= 1f }
        if (canvas != null && place != null) return place.translate(canvas.positionInRoot() - bounds.topLeft)
        return Rect(0f, (barEnd - bounds.top).coerceAtLeast(0f), bounds.width, (barEnd - bounds.top).coerceAtLeast(0f) + bounds.width / aspect)
    }

    /** The strip as it is laid out; its first [sorted] tabs belong to the halves and keep their places. */
    fun onStrip(list: LazyListState, sorted: Int) {
        strip = list
        this.sorted = sorted
        if (!rearranged) return
        // It would hold on to its first tab and go along when that is one that has moved.
        rearranged = false
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    }

    /** A finger takes [tab]. False when another one holds a tab already: there is one card, and one answer. */
    fun take(tab: LiftedTab, at: Offset): Boolean {
        if (isHeld) return false
        lifted?.let(::finish)
        turned = false
        tab.taken = at
        tab.pointer = at
        lifted = tab
        return true
    }

    /** Follows the finger. In the bar the other tabs make room ([onSwap]). */
    fun moveTo(at: Offset, onSwap: () -> Unit) {
        val tab = lifted?.takeIf { it.landing == null } ?: return
        tab.pointer = at
        tab.aim = if (at.y > barEnd) host?.sideAt(at - origin, tab.aim) else null
        if (tab.aim == null && makeRoom(tab)) onSwap()
    }

    /**
     * Shows what the tab would do where it is held, as soon as the finger lingers there: the halves do
     * not follow one that is only on its way to the other side.
     */
    suspend fun followAim(tab: LiftedTab, lingers: Float, onZone: () -> Unit) = snapshotFlow { tab.aim }.collectLatest { aim ->
        if (aim == tab.over) return@collectLatest
        for (i in 1..LINGER_STEPS) {
            val before = tab.pointer
            delay(LINGER_MS)
            if ((tab.pointer - before).getDistance() < lingers) break
        }
        offer(tab)
        if (aim != null) onZone()
    }

    private fun offer(tab: LiftedTab) {
        if (tab.over == tab.aim || tab.landing != null) return
        tab.over = tab.aim
        host?.offer(tab.docId, tab.over)
    }

    /** Lets go: into the half it is over, or home. True when it was laid somewhere. */
    fun letGo(speed: Offset): Boolean {
        val tab = lifted?.takeIf { it.landing == null } ?: return false
        offer(tab)
        val side = tab.over
        val host = host
        if (side == null || host == null) {
            tab.landing = LiftedTab.Landing(null, false, speed)
            order?.let(onSorted)
            return false
        }
        order = null
        page = FlightPage()
        tab.landing = LiftedTab.Landing(side, host.state.offer?.brings == true, speed)
        host.lay(tab.docId, side)
        return true
    }

    /** Taken away from the finger, or something more important has begun: it goes home and nothing has changed. False when none is held. */
    fun cancel(): Boolean {
        val tab = lifted?.takeIf { it.landing == null } ?: return false
        tab.aim = null
        offer(tab)
        order = null
        if (turned) host?.swap()
        turned = false
        tab.landing = LiftedTab.Landing(null, false, Offset.Zero)
        return true
    }

    /** Whoever is on its way is there at once. */
    fun land() {
        lifted?.takeIf { it.landing != null }?.let(::finish)
    }

    fun arrive(tab: LiftedTab) {
        if (tab.isThere) return
        tab.isThere = true
        if (tab.landing?.side != null) host?.landed()
    }

    fun finish(tab: LiftedTab) {
        if (lifted !== tab) return
        cancel()
        arrive(tab)
        lifted = null
    }

    /** The library has the tabs in the order [ids]. */
    fun onStored(ids: List<String>) {
        val mine = order ?: return
        if (ids == mine || ids.size != mine.size || !ids.containsAll(mine)) order = null
    }

    /**
     * The tab under the finger takes the place it is held over. The names of the two halves have their
     * places among themselves, and the halves change theirs with them; so have all the others.
     */
    private fun makeRoom(tab: LiftedTab): Boolean {
        val list = strip ?: return false
        val seen = list.layoutInfo.visibleItemsInfo
        val own = seen.firstOrNull { it.key == tab.key } ?: return false
        val paired = own.index < sorted
        val at = along(tab.pointer) ?: return false
        val target = seen.firstOrNull { it.index < sorted == paired && it.index != own.index && at in it.offset.toFloat()..(it.offset + it.size).toFloat() } ?: return false
        val middle = target.offset + target.size / 2f
        if (if (target.index > own.index) at < middle else at > middle) return false
        if (paired) {
            val host = host ?: return false
            // Also not once more before the strip shows it.
            if (host.documentOn(SplitSide.entries[own.index]) != tab.docId || host.documentOn(SplitSide.entries[target.index]) == tab.docId) return false
            host.swap()
            turned = !turned
            return true
        }
        val other = target.key as? String ?: return false
        val now = (order ?: tabs).toMutableList()
        val to = now.indexOf(other)
        // The strip has still to show the last step.
        if (to < 0 || to > now.indexOf(tab.docId) != target.index > own.index || !now.remove(tab.docId)) return false
        now.add(to, tab.docId)
        order = now
        rearranged = true
        return true
    }

    /** Where [at] lies along the strip, as its layout counts. */
    private fun along(at: Offset): Float? {
        val info = strip?.layoutInfo ?: return null
        val coordinates = stripAt?.takeIf { it.isAttached } ?: return null
        val x = at.x - coordinates.positionInRoot().x
        return if (info.reverseLayout != isRtl) info.viewportSize.width - x else x
    }

    /** Goes on with the strip while a tab is held at one of its ends. */
    suspend fun scrollAtEnds(edge: Float, onSwap: () -> Unit) {
        val list = strip ?: return
        val fastest = edge * 16f // px per second
        fun speed(): Float {
            val tab = lifted?.takeIf { it.landing == null && it.aim == null } ?: return 0f
            if ((tab.pointer - tab.taken).getDistance() < edge / 2) return 0f
            val x = along(tab.pointer) ?: return 0f
            val width = list.layoutInfo.viewportSize.width
            return if (x < edge) -((edge - x) / edge).coerceAtMost(1f) else if (x > width - edge) ((x - width + edge) / edge).coerceAtMost(1f) else 0f
        }
        snapshotFlow { speed().let { (it < 0f && list.canScrollBackward) || (it > 0f && list.canScrollForward) } }.collectLatest { onward ->
            if (!onward) return@collectLatest
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                list.scrollBy(speed() * fastest * ((now - last) / 1e9f).coerceAtMost(0.05f))
                last = now
                lifted?.takeIf { it.landing == null }?.let { if (makeRoom(it)) onSwap() }
            }
        }
    }
}

/**
 * Lifts a tab out of the strip: a finger or pen by a long press, a mouse as soon as it pulls. Held
 * and let go without having moved it opens the menu. Taps and the strip's own scrolling never get
 * here, because the long press has to come first.
 */
internal fun Modifier.liftsOut(state: TabLiftState, tab: () -> LiftedTab, onMenu: () -> Unit): Modifier = composed {
    // The strip may scroll the tab out of sight; its place has to stay, or the drag ends with it.
    val pins = LocalPinnableContainer.current
    val haptics = rememberChromeHaptics()
    val make by rememberUpdatedState(tab)
    val menu by rememberUpdatedState(onMenu)
    pointerInput(state) {
        awaitEachGesture {
            // The cross answers for itself.
            val down = awaitFirstDown()
            val byMouse = down.type == PointerType.Mouse
            if (byMouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            val press = if (byMouse) down else awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val held = make()
            fun Offset.inRoot() = held.home.at?.takeIf { it.isAttached }?.localToRoot(this) ?: held.pointer
            val pin = pins?.pin()
            val speed = VelocityTracker()
            var kept = false
            try {
                if (!byMouse) {
                    if (!state.take(held, press.position.inRoot())) {
                        // Nor is it a tap for the clickable around it.
                        do {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == press.id } ?: break
                            change.consume()
                        } while (change.pressed)
                        return@awaitEachGesture
                    }
                    haptics.longPress()
                }
                val moved = awaitTouchSlopOrCancellation(press.id) { change, _ -> change.consume() }
                if (moved == null) {
                    val ups = currentEvent.changes
                    if (!byMouse && ups.all { it.changedToUpIgnoreConsumed() }) {
                        // the clickable around it does not take this for a tap
                        ups.forEach { it.consume() }
                        state.letGo(Offset.Zero)
                        menu()
                    }
                    return@awaitEachGesture
                }
                if (byMouse && !state.take(held, down.position.inRoot())) return@awaitEachGesture
                fun follow(at: Offset, time: Long) {
                    speed.addPosition(time, at)
                    state.moveTo(at, onSwap = haptics::tick)
                }
                follow(moved.position.inRoot(), moved.uptimeMillis)
                kept = drag(moved.id) { change ->
                    follow(change.position.inRoot(), change.uptimeMillis)
                    change.consume()
                }
                if (kept) {
                    // A finger that rests before it lifts lets go without any speed.
                    speed.addPosition(currentEvent.changes.first().uptimeMillis, held.pointer)
                    val fastest = viewConfiguration.maximumFlingVelocity
                    if (state.letGo(speed.calculateVelocity(Velocity(fastest, fastest)).let { Offset(it.x, it.y) })) haptics.confirm()
                }
            } finally {
                if (!kept && state.lifted === held) state.cancel()
                pin?.release()
            }
        }
    }
}

/** How a lifted tab lies, in px of the root. */
private class LiftPose(
    val box: Rect,
    /** 0 as it is in the strip, 1 a whole card. */
    val out: Float,
    val turn: Float,
    /** 0 a card, 1 as large as the half it was laid into. */
    val grown: Float = 0f,
    /** 1 off the strip, 0 a tab again. */
    val loose: Float = 1f,
)

/** The measures of the card. */
private class CardSize(density: Density) {
    val width = with(density) { 156.dp.toPx() }
    val inset = with(density) { 8.dp.toPx() }
    val name = with(density) { 44.dp.toPx() }
    val picture = (width - 2 * inset) / PictureRatio
    val height = inset + picture + name
    /** So far above the finger it hangs once it is out of the bar. */
    val clear = with(density) { 10.dp.toPx() }
}

/**
 * The tab under the finger. In the bar it is the tab itself. Pulled down it draws a sheet out of the
 * bar with it, and when that is out, the card hangs just above the finger: only the way of the finger
 * decides how it lies.
 */
private class Hand(private val tab: LiftedTab, val card: CardSize) {
    private val grip = tab.taken - tab.from.topLeft
    private val whole = card.height + card.clear - grip.y

    fun pose(): LiftPose {
        val at = tab.pointer
        val out = ((at.y - tab.taken.y) / whole).coerceIn(0f, 1f)
        val bottom = at.y + lerp(tab.from.height - grip.y, -card.clear, out)
        val width = lerp(tab.from.width, card.width, out)
        val center = at.x + lerp(tab.from.width / 2f - grip.x, 0f, out)
        val height = lerp(tab.from.height, card.height, out)
        return LiftPose(Rect(center - width / 2f, bottom - height, center + width / 2f, bottom), out, -TILT * out)
    }
}

/** The way of the tab after it was let go, to a place that may be moving itself. */
private class TabFlight(private val state: TabLiftState, private val tab: LiftedTab, private val landing: LiftedTab.Landing, private val from: LiftPose) {
    private val apart = Animatable(Offset.Zero, Offset.VectorConverter)
    private val rest = Animatable(STEPS)
    private var isOn by mutableStateOf(false)

    /** Goes on with the speed of the finger, and does not swing: a sheet lies flush in its half, a tab in its place. */
    suspend fun go(spec: FiniteAnimationSpec<Offset>, restSpec: FiniteAnimationSpec<Float>) = coroutineScope {
        val goal = state.goalOf(tab) ?: return@coroutineScope
        apart.snapTo(from.box.center - goal.center)
        isOn = true
        val way = launch {
            launch { apart.animateTo(Offset.Zero, spec, landing.speed) }
            launch { rest.animateTo(0f, restSpec) }
        }
        // It is there as soon as nobody sees it move any more.
        snapshotFlow { apart.value.getDistance() < 0.5f && rest.value < 0.1f && apart.velocity.getDistance() < 60f }.first { it }
        way.cancelAndJoin()
        apart.snapTo(Offset.Zero)
        rest.snapTo(0f)
    }

    fun pose(): LiftPose {
        val goal = (if (isOn) state.goalOf(tab) else null) ?: return from
        val r = (rest.value / STEPS).coerceIn(0f, 1f)
        val center = goal.center + apart.value
        val width = lerp(goal.width, from.box.width, r)
        val height = lerp(goal.height, from.box.height, r)
        return LiftPose(
            Rect(center.x - width / 2f, center.y - height / 2f, center.x + width / 2f, center.y + height / 2f),
            out = if (landing.side == null) from.out * r else from.out,
            turn = from.turn * r,
            grown = if (landing.side == null) 0f else 1f - r,
            loose = r,
        )
    }
}

/** The lifted tab. While it is held it lies above everything, laid down it goes under the chrome. */
@Composable
internal fun LiftedTabLayer(state: TabLiftState) {
    val tab = state.lifted ?: return
    key(tab) { LiftedCard(state, tab) }
}

@Composable
private fun LiftedCard(state: TabLiftState, tab: LiftedTab) {
    val motion = MaterialTheme.motionScheme
    val density = LocalDensity.current
    val card = remember(density) { CardSize(density) }
    val hand = remember(card) { Hand(tab, card) }
    val lift = remember { Animatable(0f) }
    LaunchedEffect(lift) { lift.animateTo(1f, motion.fastSpatialSpec()) }
    val haptics = rememberChromeHaptics()
    LaunchedEffect(tab) { state.followAim(tab, lingers = with(density) { LingerWay.toPx() }, onZone = haptics::tick) }
    val landing = tab.landing
    val flight = if (landing == null) null else remember(landing) { Snapshot.withoutReadObservation { TabFlight(state, tab, landing, hand.pose()) } }
    val gone = remember { Animatable(0f) }
    if (landing != null && flight != null) {
        LaunchedEffect(flight) {
            when {
                landing.side == null -> flight.go(motion.defaultEffectsSpec(), motion.defaultEffectsSpec())
                landing.brings -> {
                    flight.go(motion.slowEffectsSpec(), motion.slowEffectsSpec())
                    withTimeoutOrNull(DRAWN_MS) { snapshotFlow { state.page.isShown }.first { it } }
                }
                // The page lies there already: the card only sinks into it.
                else -> coroutineScope {
                    val way = launch { flight.go(motion.slowEffectsSpec(), motion.slowEffectsSpec()) }
                    gone.animateTo(1f, motion.fastEffectsSpec())
                    way.cancel()
                }
            }
            state.arrive(tab)
            gone.animateTo(1f, if (landing.brings) motion.defaultEffectsSpec() else motion.fastEffectsSpec())
            state.finish(tab)
        }
    }
    DisposableEffect(tab) { onDispose { state.finish(tab) } }

    val pose: () -> LiftPose = { flight?.pose() ?: hand.pose() }
    val backdrop = BnTheme.backdrop
    val pages by LocalAppContainer.current.firstPages.collectAsStateWithLifecycle()
    val paper = pages[tab.docId]
    val aspect = paper?.let { it.width / it.height.coerceAtLeast(1f) } ?: PictureRatio
    val spine = if (tab.coverColor != NEUTRAL_COLOR) BnPalette.tone(tab.coverColor).accent else Color.Unspecified
    Layout(
        content = {
            BnFloatingSurface(Modifier.coversCanvas(LeaningShadow), shape = CardShape) {
                Layout(
                    content = {
                        Box(
                            Modifier.graphicsLayer {
                                clip = true
                                shape = RoundedCornerShape(lerp(PictureCorner.value, 0f, pose().grown).dp)
                            }.background(paper?.let { Color(it.paperColor) } ?: Color.White).drawWithContent {
                                drawContent()
                                // Only what is small has a cover.
                                val covered = 1f - pose().grown / 0.3f
                                if (spine.isSpecified && covered > 0f) drawSpine(spine, size.toRect(), covered)
                            },
                        ) {
                            DocumentThumbnail(
                                tab.docId,
                                Modifier.fillMaxSize().graphicsLayer {
                                    // Opened at another page than the one it shows, the paper arrives empty.
                                    val place = state.page.place()
                                    alpha = if (place == null || place.isPictured) 1f else (1f - pose().grown).coerceIn(0f, 1f)
                                },
                            )
                        }
                        Text(
                            tab.label,
                            style = if (tab.active) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.graphicsLayer { alpha = (1f - pose().grown / 0.3f).coerceIn(0f, 1f) },
                        )
                    },
                    modifier = Modifier.fillMaxSize().drawBehind { drawRect(backdrop, alpha = pose().grown.coerceIn(0f, 1f)) },
                ) { measurables, constraints ->
                    val p = pose()
                    val box = Rect(0f, 0f, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
                    val inCard = Rect((box.width - card.width) / 2f + card.inset, 0f, (box.width + card.width) / 2f - card.inset, 0f)
                        .let { Rect(it.left, box.bottom - card.name - card.picture, it.right, box.bottom - card.name) }
                    val picture = if (p.grown == 0f) inCard else lerp(
                        Rect(card.inset, card.inset, card.width - card.inset, card.inset + card.picture),
                        state.pageIn(landing?.side, aspect) ?: box,
                        p.grown,
                    )
                    val sheet = measurables[0].measure(Constraints.fixed(picture.width.roundToInt().coerceAtLeast(1), picture.height.roundToInt().coerceAtLeast(1)))
                    val edge = 14.dp.roundToPx()
                    val name = measurables[1].measure(Constraints(maxWidth = (minOf(box.width, maxOf(card.width, tab.from.width)).roundToInt() - 2 * edge).coerceAtLeast(0)))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        if (p.out > 0f) sheet.place(picture.left.roundToInt(), picture.top.roundToInt())
                        name.place(edge, (picture.bottom + (card.name - name.height) / 2f).roundToInt())
                    }
                }
            }
        },
        modifier = Modifier
            .zIndex(if (landing?.side == null) 1f else 0f)
            .fillMaxSize()
            .clearAndSetSemantics {},
    ) { measurables, constraints ->
        val p = pose()
        val sheet = measurables[0].measure(Constraints.fixed(p.box.width.roundToInt().coerceAtLeast(1), p.box.height.roundToInt().coerceAtLeast(1)))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val origin = coordinates?.positionInRoot() ?: Offset.Zero
            sheet.placeWithLayer((p.box.left - origin.x).roundToInt(), (p.box.top - origin.y).roundToInt()) {
                transformOrigin = TransformOrigin(0.5f, 1f)
                rotationZ = p.turn
                // It comes loose at once, and as a card it has its own size.
                scaleX = 1f + LOOSE * lift.value * (1f - p.out) * p.loose
                scaleY = scaleX
                alpha = 1f - gone.value.coerceIn(0f, 1f)
            }
        }
    }
}

/** How far a held card leans (degrees), and by how much a tab grows that comes loose. */
private const val TILT = 3f
private const val LOOSE = 0.06f

/** A finger that has come less than this far within one step lingers; after the last one it has been waited for long enough. */
private val LingerWay = 40.dp
private const val LINGER_MS = 60L
private const val LINGER_STEPS = 5

/** What a card has to grow by is counted in steps far smaller than a pixel. */
private const val STEPS = 100f

/** The picture of a page stands in for it until it is drawn, but no longer than this. */
private const val DRAWN_MS = 1_200L

/** How far the shadow is seen around a sheet that leans: further than around one that lies flush. */
private val LeaningShadow = 60.dp

private val CardShape = RoundedCornerShape(22.dp)
private val PictureCorner = 14.dp

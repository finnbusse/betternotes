package de.finnbusse.betternotes.feature.editor

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.feature.editor.chrome.PEN_HAS_RESTED_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object SplitDefaults {
    /** Narrowest window with two notebooks side by side (the expanded width class). */
    val MinWindowWidth = 840.dp

    /** Smallest window higher than wide with two notebooks one above the other. */
    val MinStackedWidth = 600.dp
    val MinStackedHeight = 840.dp

    /** Where the divider rests: a third, half, two thirds of the window. */
    val SNAPS = floatArrayOf(1f / 3f, 0.5f, 2f / 3f)

    /** Released this close to an edge (share of the window), the divider closes the half there. */
    const val CLOSE_EDGE = 0.15f

    /** From here on to [CLOSE_EDGE] what lies in that half fades: one sees what letting go will do. */
    const val FADE_EDGE = 0.25f

    /** Gap between the halves; the handle sits in it. */
    val Gap = 12.dp

    /** So far over the middle a tab that is held has to go before the other half is meant. */
    val Reluctance = 24.dp

    /** Radius of the corners at the gap. The outer edges of the halves are those of the window. */
    val Corner = 20.dp
}

/**
 * How two notebooks lie in a window of [width] x [height]: beside each other, in one that is higher
 * than wide one above the other. Null: there is no room for two.
 */
internal fun splitAxis(width: Dp, height: Dp): Orientation? = when {
    height > width && width >= SplitDefaults.MinStackedWidth && height >= SplitDefaults.MinStackedHeight -> Orientation.Vertical
    width >= SplitDefaults.MinWindowWidth -> Orientation.Horizontal
    else -> null
}

/** What happens when the divider is let go. */
internal sealed interface SplitSettle {
    /** The divider rests at [fraction]. */
    data class Snap(val fraction: Float) : SplitSettle

    /** Dragged to the end edge: the half that stands first stays alone. */
    data object KeepFirst : SplitSettle

    /** Dragged to the start edge: the other half stays alone. */
    data object KeepSecond : SplitSettle
}

/** Where a divider released at [fraction] (share of the window, start = 0) settles. */
internal fun splitSettle(fraction: Float): SplitSettle = when {
    fraction < SplitDefaults.CLOSE_EDGE -> SplitSettle.KeepSecond
    fraction > 1f - SplitDefaults.CLOSE_EDGE -> SplitSettle.KeepFirst
    else -> SplitSettle.Snap(nearestSnap(fraction))
}

private fun nearestSnap(fraction: Float) = SplitDefaults.SNAPS.minBy { abs(it - fraction) }

/** A number on its way to [goal]; read it only while laying out or drawing. */
@Stable
internal class Moving(initial: Float, private val units: Float = 1f) {
    var value by mutableFloatStateOf(initial)
        private set
    var goal = initial
        private set

    /** Per second. */
    private var speed = 0f
    private var spec: AnimationSpec<Float>? = null
    private var job: Job? = null

    val isThere: Boolean get() = job == null && value == goal

    /** It is at [to] from now on. */
    fun put(to: Float) {
        rest()
        goal = to
        value = to
    }

    /** A finger has it: it is where the finger is. */
    fun hold(at: Float) {
        rest()
        value = at
    }

    /** The finger lets go with [speed]; whoever sends it somewhere sends it on with that. */
    fun throwOn(speed: Float) {
        this.speed = speed
    }

    /** Stands still where it is. */
    fun rest() {
        job?.cancel()
        job = null
        speed = 0f
    }

    /** Will go to [to] by [by] with the next [CoroutineScope.move]. */
    fun aim(to: Float, by: AnimationSpec<Float>) {
        if (goal != to) {
            job?.cancel()
            job = null
        }
        goal = to
        spec = by
    }

    /** Goes to its [goal]; [mayMove] is asked in every frame before anything moves, [onEnd] comes when it is there. */
    fun CoroutineScope.move(mayMove: () -> Boolean, onEnd: () -> Unit) {
        val by = spec
        if (job != null || value == goal && speed == 0f || by == null) return
        job = launch(start = CoroutineStart.UNDISPATCHED) {
            animate(value * units, goal * units, speed * units, by) { v, s ->
                if (!mayMove()) throw CancellationException()
                value = v / units
                speed = s / units
            }
            value = goal
            speed = 0f
            job = null
            onEnd()
        }
    }
}

/** A notebook in a half, with the controller it has for as long as one sees it there. */
@Stable
internal class SplitPaper(val docId: String) {
    /** Given to it once, by the composition that shows it first and before anybody asks for it: nothing composes for that. */
    var controller: EditorController? = null

    val isWrittenOn: Boolean get() = controller?.isDrawing?.value == true

    /** How much of it is there: another notebook for the same half fades in over the one before. */
    val shown = Moving(1f)
}

/**
 * A half of the window, wherever it lies at the moment. It stays the same when the halves change
 * places, when its notebook takes the whole window, and when it gets another notebook.
 */
@Stable
internal class SplitHalf {
    /** 0 = it stands first, 1 = it stands last. */
    val lead = Moving(0f, FINE)

    /** The share of the window it is at least laid out with: one that comes or goes slides, it does not grow. */
    val least = Moving(0f, FINE)

    /** How much of the chooser is there. */
    val chooser = Moving(0f)

    /** How much of it is cleared for a tab that is held over it or on its way there. */
    val cleared = Moving(0f)

    /** How strongly it shines because the tab would be let go into it. */
    val light = Moving(0f)
}

/** Up to here the divider lies in the room the halves share. */
private const val BeforeEnd = 1f - SplitDefaults.CLOSE_EDGE

/** Shares of a window are moved in steps far smaller than a pixel. */
private const val FINE = 100f

/** What has to be on screen. */
internal data class SplitWish(
    val own: String,
    val second: String?,
    val secondActive: Boolean,
    val secondLeads: Boolean,
    val choosing: SplitSide?,
    val promotions: Int,
    val axis: Orientation?,
    /** Two halves have been decided on, whatever a tab that is held makes of them. */
    val isSplit: Boolean,
    /** The half that is cleared for a tab, and the one that shines because the tab is held over it. */
    val clears: SplitSide? = null,
    val lights: SplitSide? = null,
    /** The tab was let go: when nothing is cleared any more, its card lies there. */
    val lands: Boolean = false,
) {
    constructor(own: String, state: SplitViewState, axis: Orientation?) :
        this(own, state.secondDocId, state.secondActive, state.secondLeads, state.choosing, state.promotions, axis, state.isSplit)

    companion object {
        /**
         * What has to be seen of [state]. While a tab is held over a half everything lies already as it
         * will lie when it is let go: letting go only decides it.
         */
        fun of(own: String, state: SplitViewState, axis: Orientation?): SplitWish {
            val now = SplitWish(own, state, axis)
            val offer = state.offer ?: return now
            val clears = offer.side.takeIf { offer.brings }
            return when {
                axis == null -> now
                offer.lands -> now.copy(clears = clears.takeIf { state.isSplit }, lands = true)
                // The notebook that is alone goes to the other side; what comes is not there before it is let go.
                offer.brings -> now.copy(secondLeads = if (state.isSplit) state.secondLeads else offer.side == SplitSide.START, clears = clears, lights = offer.side)
                else -> state.withOffer(own).let { now.copy(secondLeads = it.secondLeads, choosing = it.choosing, lights = offer.side) }
            }
        }
    }
}

/** Whose notebook a half shows: the editor's own or the second one. Null: it is on its way out. */
internal enum class SplitRole { OWN, SECOND }

/** A half with what lies in it: [papers] from below, of which [paper] is the one that counts. */
internal class SplitPlace(
    val half: SplitHalf,
    val role: SplitRole?,
    val side: SplitSide,
    val papers: List<SplitPaper>,
    val paper: SplitPaper?,
    val chooses: Boolean,
    /** The chooser is still seen, or already. */
    val showsChooser: Boolean = chooses,
    /** Cleared for a tab, and shining because one would be let go into it. */
    val isCleared: Boolean = false,
    val isLit: Boolean = false,
    /** Something of that is still seen, or already. */
    val showsField: Boolean = isCleared || isLit,
) {
    val leaves: Boolean get() = role == null

    fun with(role: SplitRole? = this.role, papers: List<SplitPaper> = this.papers, showsChooser: Boolean = this.showsChooser, isLit: Boolean = this.isLit, showsField: Boolean = this.showsField) =
        SplitPlace(half, role, side, papers, paper, chooses, showsChooser, isCleared, isLit, showsField)
}

/**
 * The halves on screen, those that are leaving included. [next] finds for every notebook that is
 * asked for the half and the controller it already has, so nothing that stays on screen is made anew.
 */
internal class SplitScene private constructor(private val wish: SplitWish?, val places: List<SplitPlace>, val isCut: Boolean) {
    constructor() : this(null, emptyList(), true)

    val axis: Orientation? get() = wish?.axis

    /** Two halves share the window. */
    val isSplit: Boolean get() = places.count { !it.leaves } == 2

    /** They also do so when no tab is held over them. */
    val isDecided: Boolean get() = isSplit && wish?.isSplit == true

    /** The card of a tab is on its way into one of them. */
    val lands: Boolean get() = wish?.lands == true

    /** Everything that has a controller. */
    val papers: List<SplitPaper> get() = places.flatMap { it.papers }

    fun on(role: SplitRole): SplitPlace? = places.firstOrNull { it.role == role }

    /** The half whose notebook the chrome acts on. */
    val active: SplitPlace?
        get() = places.singleOrNull { !it.leaves } ?: on(if (wish?.secondActive == true) SplitRole.SECOND else SplitRole.OWN)

    fun with(places: List<SplitPlace>) = SplitScene(wish, places, isCut)

    fun next(wish: SplitWish): SplitScene {
        if (wish == this.wish) return this
        val before = this.wish
        // Another window, or another way to lie in it: everything is where it belongs at once.
        val isCut = before == null || before.axis != wish.axis
        val promoted = before != null && before.promotions != wish.promotions
        val free = places.toMutableList()
        fun take(match: (SplitPlace) -> Boolean): SplitPlace? = free.firstOrNull(match)?.also { free -= it }
        fun SplitPlace.shows(docId: String) = paper?.docId == docId

        fun lay(there: SplitPlace?, role: SplitRole, docId: String?, side: SplitSide?, chooses: Boolean): SplitPlace {
            val papers = there?.papers.orEmpty()
            val known = papers.lastOrNull { it.docId == docId }
            val paper = known ?: docId?.let(::SplitPaper)
            val covered = when {
                isCut -> listOfNotNull(paper)
                paper == null -> papers
                known != null -> papers
                else -> papers + paper
            }
            return SplitPlace(
                half = there?.half ?: SplitHalf(),
                role = role,
                side = side ?: there?.side ?: SplitSide.START,
                papers = covered,
                paper = paper,
                chooses = chooses,
                showsChooser = chooses || !isCut && there?.showsChooser == true,
                isCleared = side != null && side == wish.clears,
                isLit = side != null && side == wish.lights,
                showsField = side != null && (side == wish.clears || side == wish.lights) || !isCut && there?.showsField == true,
            )
        }

        val own = wish.own
        val second = wish.second
        val places = ArrayList<SplitPlace>(3)
        if (wish.axis != null && (second != null || wish.choosing != null || wish.clears != null)) {
            val secondSide = if (wish.secondLeads) SplitSide.START else SplitSide.END
            val mine = take { it.role == SplitRole.OWN && it.shows(own) }
                ?: take { it.shows(own) && !(it.role == SplitRole.SECOND && own == second) }
                ?: take { it.role == SplitRole.OWN }
                ?: take { !it.leaves && it.role != SplitRole.SECOND }
            val other = second?.let { id -> take { it.role == SplitRole.SECOND && it.shows(id) } ?: take { it.shows(id) } }
                ?: take { it.role == SplitRole.SECOND }
                ?: take { it.leaves }
            places += lay(mine, SplitRole.OWN, own, secondSide.other, wish.choosing == secondSide.other)
            places += lay(other, SplitRole.SECOND, second, secondSide, wish.choosing == secondSide)
        } else {
            // alone, or the active one of two that do not fit into the window
            val role = if (second != null && wish.secondActive) SplitRole.SECOND else SplitRole.OWN
            val docId = if (role == SplitRole.SECOND) second!! else own
            val stays = (if (promoted) take { it.role == SplitRole.SECOND && it.shows(docId) } else null)
                ?: take { it.role == role && it.shows(docId) }
                ?: take { it.shows(docId) }
                ?: take { it.role == role }
                ?: take { !it.leaves }
            places += lay(stays, role, docId, side = null, chooses = false)
            if (!isCut && wish.axis != null) {
                // what was beside it goes out at the side where it was
                free.filter { it.half !== stays?.half }.mapTo(places) { it.with(role = null, isLit = false) }
            }
        }
        return SplitScene(wish, places, isCut)
    }
}

/**
 * The desk under the notebooks: where the halves lie ([boundsOf]) and how they get to where they
 * belong. Opening, closing, changing places and the divider under a finger are one and the same
 * movement of a few numbers that are only read while laying out and drawing; the page follows its
 * room as in a pinch ([de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController.onSizeChanged]).
 *
 * The pen owns the page: from the moment one writes everything stands where it is, and goes on
 * once the pen has rested. Whoever has switched animations off sees everything in its place at once,
 * and waits for the pen like everybody else.
 */
@Stable
internal class SplitDesk(private val scope: CoroutineScope, private val flush: (EditorController) -> Unit = {}) {
    var scene by mutableStateOf(SplitScene())
        private set

    /** Where the divider is: 0 = the half that stands first has nothing, 1 = it has everything. */
    val divider = Moving(1f, FINE)

    /** The specs of the theme: for large things, for what is resized, for what comes and what goes. */
    lateinit var motion: Motion

    class Motion(val large: AnimationSpec<Float>, val resize: AnimationSpec<Float>, val fade: AnimationSpec<Float>)

    /**
     * What lies at the end of the window and is no desk: a side panel, or the keyboard while one types in
     * the lower half. The halves share what it leaves; the last one goes on under it. Asked for while laying out.
     */
    var apart: () -> Dp = { 0.dp }

    private var window by mutableStateOf(IntSize.Zero)
    private var density by mutableStateOf(Density(1f))
    private var direction by mutableStateOf(LayoutDirection.Ltr)

    private var pulled = false
    private var isHeld = false

    // ---------------------------------------------------------------- what is to be seen

    /** Everything goes to where [next] has it, the divider to [fraction] when there are two halves. */
    fun show(next: SplitScene, fraction: Float) {
        val before = scene
        if (next === before) {
            if (next.isSplit && divider.goal != fraction) settle(fraction)
            return
        }
        for (place in before.places) for (paper in place.papers) {
            val still = next.places.any { !it.leaves && it.paper === paper }
            // What goes is saved now, not only when it is gone: nobody knows how long that takes.
            if (paper === place.paper && !place.leaves && !still) paper.controller?.let(flush)
        }
        // Whoever has switched animations off sees everything in its place at once, but not under the pen.
        val cut = next.isCut || !moves && !isHeld && !isWriting()
        scene = next
        val alone = next.places.singleOrNull { !it.leaves }
        val fromOne = before.places.singleOrNull()
        val opens = next.isSplit && !before.isSplit
        if (opens && !cut) {
            // The one that was alone lies on its side already, with everything beside it out of sight.
            val stays = next.places.firstOrNull { it.half === fromOne?.half }
            if (stays != null) {
                stays.half.lead.put(stays.side.at)
                divider.put(if (stays.side == SplitSide.START) 1f else 0f)
            }
        }
        for (place in next.places) {
            val half = place.half
            val isNew = before.places.none { it.half === half }
            if (cut || isNew) half.lead.put(place.side.at) else half.lead.aim(place.side.at, motion.large)
            when {
                cut -> half.least.put(0f)
                isNew -> half.least.put(shareOf(place.side, fraction))
                // comes back before it was gone
                opens && half.least.value > 0f -> half.least.aim(shareOf(place.side, fraction), motion.large)
                place.leaves && before.places.any { it.half === half && !it.leaves } -> half.least.put(max(half.least.value, shareNow(half)))
            }
            val chooser = if (place.chooses) 1f else 0f
            if (cut || isNew) half.chooser.put(chooser) else half.chooser.aim(chooser, motion.fade)
            if (!place.leaves) {
                val cleared = if (place.isCleared) 1f else 0f
                // What was let go has landed: its card lies there, and the notebook under it.
                if (cut || isNew || before.lands && !next.lands) half.cleared.put(cleared) else half.cleared.aim(cleared, motion.fade)
            }
            half.light.aim(if (place.isLit) 1f else 0f, motion.fade)
            if (cut) half.light.put(half.light.goal)
            val top = place.papers.indexOf(place.paper)
            place.papers.forEachIndexed { i, paper ->
                if (cut) return@forEachIndexed paper.shown.put(1f)
                if (i > 0 && before.papers.none { it === paper }) paper.shown.put(0f)
                if (i >= top) paper.shown.aim(if (i == top) 1f else 0f, motion.fade)
            }
        }
        val at = if (alone == null) fraction else if (alone.side == SplitSide.START) 1f else 0f
        if (cut || alone != null) pulled = false
        if (cut) divider.put(at) else if (!pulled) divider.aim(at, motion.large)
        go()
    }

    private val moves: Boolean get() = scope.coroutineContext[MotionDurationScale]?.scaleFactor != 0f

    /** Where the halves lie. */
    private fun ways(): List<Moving> = buildList {
        add(divider)
        for (place in scene.places) {
            add(place.half.lead)
            add(place.half.least)
        }
    }

    /** What comes and goes in a half without moving it. */
    private fun fadesOf(place: SplitPlace): List<Moving> = place.papers.map { it.shown } + place.half.run { listOf(chooser, cleared, light) }

    /** Everything goes to its goal: at once what only fades, the halves not before the pen has rested. */
    private fun go() {
        val writing = isWriting()
        if (writing) hold()
        val all = (if (isHeld) emptyList() else ways()) + if (writing) emptyList() else scene.places.flatMap(::fadesOf)
        for (one in all) {
            if (one === divider && pulled) continue
            if (moves) with(one) { scope.move(mayMove = ::mayMove, onEnd = ::tidy) } else one.put(one.goal)
        }
        tidy()
    }

    /** Nothing is kept that is not seen any more; its controller saves and goes with it. A page that is written on is kept. */
    private fun tidy() {
        val open = divider.isThere
        var changed = false
        val places = scene.places.mapNotNull { place ->
            if (place.leaves && open && place.papers.none { it.isWrittenOn }) {
                changed = true
                return@mapNotNull null
            }
            if (open && !pulled) place.half.least.put(0f)
            val top = place.papers.indexOf(place.paper)
            val seen = place.papers.filterIndexed { i, paper ->
                i == top || i > top && paper.shown.value > 0f || i < top && place.paper?.shown?.isThere == false || paper.isWrittenOn
            }
            val chooser = place.chooses || place.half.chooser.value > 0f
            val field = place.isCleared || place.isLit || place.half.cleared.value > 0f || place.half.light.value > 0f
            if (seen.size == place.papers.size && chooser == place.showsChooser && field == place.showsField) return@mapNotNull place
            changed = true
            place.with(papers = seen, showsChooser = chooser, showsField = field)
        }
        if (changed) scene = scene.with(places)
    }

    // --------------------------------------------------------------------------- the pen

    /** Also on a page that is on its way out: a stroke ends where it has begun. */
    private fun isWriting() = scene.papers.any { it.isWrittenOn }

    private fun mayMove(): Boolean = !isWriting().also { if (it) hold() }

    /**
     * Every half stands where it is until the pen has rested. What was fading in one is there, or gone,
     * at once: the page the pen has come down on is the one that is seen. Only what comes over a page
     * that is being written on waits until the pen is off it.
     */
    private fun hold() {
        ways().forEach { it.rest() }
        for (place in scene.places) {
            val waits = place.papers.any { it.isWrittenOn && (it !== place.paper || place.chooses || place.isCleared) }
            for (one in fadesOf(place)) if (waits) one.rest() else one.put(one.goal)
        }
        if (isHeld) return
        isHeld = true
        scope.launch {
            do {
                pens.first { !it }
                go()
            } while (withTimeoutOrNull(PEN_HAS_RESTED_MS) { pens.first { it } } != null)
            isHeld = false
            go()
        }
    }

    /** Whether somebody writes on any of the pages, also on one that has only just come. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val pens: Flow<Boolean> = snapshotFlow { scene.papers.mapNotNull { it.controller?.isDrawing } }
        .flatMapLatest { all -> if (all.isEmpty()) flowOf(false) else combine(all) { on -> on.any { it } } }

    // ------------------------------------------------------------------------ the finger

    /** The finger takes the divider where it is. */
    fun grab() {
        pulled = true
        divider.hold(divider.value)
    }

    /** The finger has moved by [px] in reading direction. A half that cannot close is not pushed out of the window. */
    fun pull(px: Float) {
        if (!pulled) return
        val first = scene.places.firstOrNull { it.side == SplitSide.START && !it.leaves }
        val last = scene.places.firstOrNull { it.side == SplitSide.END && !it.leaves }
        val from = if (first == null || mayClose(first)) 0f else SplitDefaults.FADE_EDGE
        val to = if (last == null || mayClose(last)) 1f else 1f - SplitDefaults.FADE_EDGE
        divider.hold(dividerAt(centre + px).coerceIn(from, to))
    }

    /** The finger is gone, with [speed] px/s; [settle] says where to. */
    fun letGo(speed: Float) {
        pulled = false
        divider.throwOn(speed / if (divider.value < BeforeEnd) shared else beyond)
    }

    /** The divider goes to [fraction], the halves with it. */
    fun settle(fraction: Float) {
        if (pulled || !scene.isSplit) return
        divider.aim(fraction, motion.resize)
        for (place in scene.places) if (place.half.least.value > 0f) place.half.least.aim(shareOf(place.side, fraction), motion.resize)
        go()
    }

    // -------------------------------------------------------------------------- geometry

    /** The window as it is laid out now. */
    fun onWindow(size: IntSize, density: Density, direction: LayoutDirection) {
        window = size
        if (density.density != this.density.density) this.density = Density(density.density, density.fontScale)
        this.direction = direction
    }

    val windowSize: IntSize get() = window
    val pxPerDp: Float get() = density.density
    val axis: Orientation? get() = scene.axis
    private val length: Float get() = (if (axis == Orientation.Vertical) window.height else window.width).toFloat()
    private val halfGap: Float get() = with(density) { SplitDefaults.Gap.toPx() } / 2f

    /** The way of the divider from where the one half has nothing to where it has everything. */
    private val span: Float get() = (length + 2 * halfGap).coerceAtLeast(1f)

    /** The middle of the gap (px along the axis in reading direction); out of sight while there is only one half. */
    val centre: Float get() = centreAt(divider.value)

    private val covered: Float get() = with(density) { apart().toPx() }.coerceIn(0f, length * 0.6f)

    /** The way of the divider (px) per share of the window: over the desk, and where it closes the last half, which goes out behind what lies there. */
    private val shared: Float get() = span - covered
    private val beyond: Float get() = span + covered * BeforeEnd / (1f - BeforeEnd)

    private fun centreAt(divider: Float): Float {
        val at = divider.coerceIn(0f, 1f)
        return min(at, BeforeEnd) * shared + (at - BeforeEnd).coerceAtLeast(0f) * beyond - halfGap
    }

    /** The divider whose gap has its middle at [centre] ([centreAt]). */
    private fun dividerAt(centre: Float): Float {
        val way = centre + halfGap
        val knee = BeforeEnd * shared
        return if (way <= knee) way / shared else BeforeEnd + (way - knee) / beyond
    }

    /** How far (0..1) the halves are from lying beside each other: 1 = one lies over the other. */
    val crossing: Float get() = scene.places.maxOfOrNull { it.half.lead.value.coerceIn(0f, 1f).let { lead -> 2f * min(lead, 1f - lead) } } ?: 0f

    private fun shareOf(side: SplitSide, fraction: Float) = if (side == SplitSide.START) fraction else 1f - fraction

    /** The share of the window that is free for [half] now. */
    fun shareNow(half: SplitHalf): Float {
        val at = divider.value.coerceIn(0f, 1f)
        return lerp(at, 1f - at, half.lead.value.coerceIn(0f, 1f))
    }

    private fun sizeOf(share: Float, lead: Float) = share * shared - 2 * halfGap + lead * covered

    /** [half] is the only one, and has the whole window. */
    private fun isAlone(half: SplitHalf) = axis == null || scene.places.singleOrNull()?.half === half

    /** Where [half] lies in the window (px), at whatever place it is on its way: one that has gone is out of sight. */
    fun boundsOf(half: SplitHalf): IntRect = boundsAt(half, divider.value, half.lead.value, half.least.value)

    /** Where [half] will lie once everything has arrived. */
    fun goalOf(half: SplitHalf): IntRect = boundsAt(half, divider.goal, half.lead.goal, half.least.goal)

    private fun boundsAt(half: SplitHalf, divider: Float, side: Float, room: Float): IntRect {
        val axis = axis
        if (isAlone(half)) return IntRect(0, 0, window.width, window.height)
        val centre = centreAt(divider)
        val end = centre - halfGap
        val start = centre + halfGap
        val lead = side.coerceIn(0f, 1f)
        val least = sizeOf(max(room, SplitDefaults.CLOSE_EDGE), lead).roundToInt().coerceAtLeast(1)
        // before the gap and behind it; what is less than the least it has lies partly out of the window
        val firstSize = max(end.roundToInt(), least)
        val firstAt = end.roundToInt() - firstSize
        val lastAt = start.roundToInt()
        val lastSize = max(length.roundToInt() - lastAt, least)
        val at = lerp(firstAt, lastAt, lead)
        val size = lerp(firstSize, lastSize, lead)
        return when {
            axis == Orientation.Vertical -> IntRect(0, at, window.width, at + size)
            direction == LayoutDirection.Rtl -> (window.width - at).let { IntRect(it - size, 0, it, window.height) }
            else -> IntRect(at, 0, at + size, window.height)
        }
    }

    /**
     * The side of the window [at] (px) lies on when the divider rests at [fraction]. The side it was on a
     * moment ago ([now]) keeps a little more than its own: a hand that trembles does not change its mind.
     */
    fun sideAt(at: Offset, fraction: Float, now: SplitSide?): SplitSide {
        val along = when {
            axis == Orientation.Vertical -> at.y
            direction == LayoutDirection.Rtl -> window.width - at.x
            else -> at.x
        }
        val more = with(density) { SplitDefaults.Reluctance.toPx() }
        val middle = centreAt(fraction) + if (now == SplitSide.START) more else if (now == SplitSide.END) -more else 0f
        return if (along < middle) SplitSide.START else SplitSide.END
    }

    /**
     * How far (0..1) the half [place] has gone from the paper because letting go of the divider here
     * closes it; the same on its way in and out. A half beside one that waits for a notebook stays.
     */
    fun fadeOf(place: SplitPlace): Float {
        if (scene.places.size < 2 || !place.leaves && !mayClose(place)) return 0f
        return ((SplitDefaults.FADE_EDGE - shareNow(place.half)) / (SplitDefaults.FADE_EDGE - SplitDefaults.CLOSE_EDGE)).coerceIn(0f, 1f)
    }

    /** Whether something is left when [place] closes. */
    fun mayClose(place: SplitPlace): Boolean = scene.places.any { it !== place && !it.leaves && it.paper != null }

    /** What letting go of the divider at [at] does. */
    fun settleAt(at: Float): SplitSettle {
        val settle = splitSettle(at)
        val goes = when (settle) {
            is SplitSettle.Snap -> return settle
            SplitSettle.KeepFirst -> SplitSide.END
            SplitSettle.KeepSecond -> SplitSide.START
        }
        val place = scene.places.firstOrNull { !it.leaves && it.side == goes }
        return if (place == null || mayClose(place)) settle else SplitSettle.Snap(nearestSnap(at))
    }

    /** The corners at the gap; there are none yet where the gap is still out of sight. */
    fun cornerOf(half: SplitHalf): Float {
        if (isAlone(half)) return 0f
        val out = lerp(length - (centre - halfGap), centre + halfGap, half.lead.value.coerceIn(0f, 1f))
        return out.coerceIn(0f, with(density) { SplitDefaults.Corner.toPx() })
    }

    /**
     * The outline of [half]: a plain rounded rectangle that reaches beyond the edge of the window, so
     * that only the corners at the gap are seen (and the display can cut it without a mask).
     */
    fun shapeOf(half: SplitHalf): Shape = HalfShape(cornerOf(half), half.lead.value.coerceIn(0f, 1f), axis ?: Orientation.Horizontal)

    private val SplitSide.at: Float get() = if (this == SplitSide.START) 0f else 1f
}

private data class HalfShape(private val corner: Float, private val lead: Float, private val axis: Orientation) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        if (corner <= 0f) return Outline.Rectangle(size.toRect())
        val before = corner * (1f - lead)
        val behind = corner * lead
        val radius = CornerRadius(corner)
        return Outline.Rounded(
            when {
                axis == Orientation.Vertical -> RoundRect(0f, -before, size.width, size.height + behind, radius)
                layoutDirection == LayoutDirection.Rtl -> RoundRect(-behind, 0f, size.width + before, size.height, radius)
                else -> RoundRect(-before, 0f, size.width + behind, size.height, radius)
            },
        )
    }
}

private fun lerp(from: Int, to: Int, part: Float) = (from + (to - from) * part).roundToInt()

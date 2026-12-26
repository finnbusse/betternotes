package de.finnbusse.betternotes.feature.editor.canvas

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.feature.editor.chrome.CompactWidth
import de.finnbusse.betternotes.feature.editor.chrome.GripSize
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.feature.editor.chrome.PlaceOnLine
import de.finnbusse.betternotes.feature.editor.chrome.RoomGripState
import de.finnbusse.betternotes.feature.editor.chrome.TargetSize
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What [MakeRoom] tells the editor. Main thread. */
internal interface RoomHost {
    /** Lines went to a new page. That is one step for undo, [step], and the latest there is; it goes to [MakeRoom.step]. */
    fun record(step: RoomStep)

    /** Says [text] for a moment, with a way to [show] what it is about if there is one. */
    fun tell(text: String, show: (() -> Unit)?)

    /** The hand feels [tick], unless that is switched off. */
    fun feel(tick: Tick)
}

/** What was selected is on its way to a page that is there already ([MakeRoom.carry]). Main thread. */
internal interface RoomArrival {
    /** It has come to the page [target] as [copies], but may still have to go again: nothing shows it there until then. */
    fun copied(target: EnginePage, copies: LongArray)

    /** It is there for good, and has left the page it was on. Its step for undo is recorded. */
    fun arrived()

    /** Nothing of it has moved. */
    fun failed()
}

/**
 * Making room: a dashed line between two lines of a page, with a grip at its end. What lies below
 * the line hangs on the finger that pulls it and comes to rest on the lines of the paper; what no
 * longer fits on the page goes to a new one behind it. One per canvas, made with it. Main thread.
 *
 * Finding a place: [look] when a menu is about to open, [looked] waits for the answer, [canOpen]
 * says whether its row is there, [open] when it is chosen. From then on it is a guest of [guests]
 * until everything has come to rest: there it gets the touches, the frames and the news of the view,
 * and draws the dashed line. The grip is a layer of the editor (`MakeRoomGrip` with [grip]), so is
 * the [pill].
 *
 * What the canvas asks for itself, because no guest does it:
 * - [lifts]: the boxes of the page that are selected are drawn here, not with the page
 * - [drawInk]: the lifted lines, on the overlay above the pages and below wet ink
 * - [checkLeaving] after the pages were drawn, and [onTileReady] with every tile
 * - [shiftOf], [inLayout], [hides] and [pagesMove]: a new page opens its place, and what follows
 *   moves down; [hold] says when the pen is on a page
 * - [reposition] whenever the view has moved, before the frame is laid out: line and grip are one
 *
 * The line goes when something else begins: the guest hears of taps and strokes, [close] is for
 * everything else (another tool, read mode). What is written is [RoomCommit]'s, and so is what
 * [carry] takes to another page; undo of a step that spans two pages comes back to [step].
 */
internal class MakeRoom(
    private val c: CanvasEditorController,
    private val guests: PageGuests,
    private val pill: MeasurePillState,
    private val host: RoomHost,
) : PageGuest {
    /** Above everything else that lies on the page: it was asked for just now, and goes with the next touch beside it. */
    override val z get() = Z

    val grip = RoomGripState()

    private enum class State {
        /** There is no line, or one that goes. */
        AWAY,

        /** The line lies on the page and can be pulled. */
        OPEN,

        /** Lines are being written to a new page. */
        WRITING,
    }

    private var state = State.AWAY
        set(value) {
            field = value
            isOpen = value == State.OPEN
        }

    /** The line lies on the page and waits for a pull: it is what goes first with Back, and [close] takes it away. Snapshot state. */
    var isOpen by mutableStateOf(false)
        private set
    private val dp = c.density
    private val words = RoomWords(c.context.resources)
    private val rows = RoomRows(c.docId, c.app.pages, c.app.trash, c.app.integrity)
    private val commit = RoomCommit(c.docId, c.app.pageStore, Pages(), c.app.files.arrivals, c.history)

    /** The line as it is seen, also while it goes: at the height [split] of the page [on] (pt), between [left] and [right] (NaN: over all of it). */
    private var on: PageSlot? = null
    private var split = 0f
    private var left = Float.NaN
    private var right = Float.NaN
    private val guide = DashedGuide(dp)
    private val seen = CanvasSprings.defaultEffects()
    private val look = HeldLook()

    /** Where the line ends: 0 before the grip, 1 before the pill. */
    private val end = CanvasSprings.fastEffects()
    private val place = PlaceOnLine {
        c.host?.invalidateOverlay()
        c.requestFrame()
    }

    /** What hangs on the finger, and what a pull does with it; null until its pictures are there. */
    private var ink: RoomInk? = null
    private var pull: RoomPull? = null

    /** How far it is pulled from where it lies on the page (pt): by the finger that holds it, or by [nudge]. */
    private var pulled = 0f

    /** On top of that: what it still has to go since it was let go. */
    private val rest = SpringAxis(SPRING_STIFFNESS, SPRING_DAMPING)
    private var held = false

    /** The touch was taken away in this moment, see [keepSoon]. */
    private var undecided = false

    /** A touch that has nothing to pull. */
    private var idle = false
    private var grabbedAt = 0f
    private var grabY = 0f
    private var fingerY = 0f
    private var scrolled = false
    private var feel: RoomFeel? = null
    private var saidAmount = 0
    private var saidGoing = 0

    /** Lifted lines that go back to the tiles, and those that come to a new page. */
    private val leaving = ArrayList<RoomInk>()
    private var arriving: RoomInk? = null
    private var move: Move? = null
    private var following: Following? = null

    /** What was selected and is being written to another page. */
    private var arrival: RoomArrival? = null

    /** A page that is just being taken out of the document. */
    private var going: PageSlot? = null

    /** A step over two pages is being written or taken back; [waiting] is what has to wait for it. */
    private var busy = false
    private val waiting = ArrayList<Waiting>()

    private class Waiting(val undo: Boolean, val then: () -> Unit)

    /** The page is changed from here right now, and something else has changed the document while lines were written to a new page. */
    private var mine = false
    private var touched = false
    private val onHistory: () -> Unit = {
        if (state == State.WRITING) touched = true else if (!mine) drop()
    }
    private var watches = false
    private val range = FloatArray(2)

    // ------------------------------------------------------------------ finding a place

    /** A gap that was found, before anybody asked for the line in it. */
    private class Gap(val slot: PageSlot, val page: EnginePage, val x: Float, val y: Float, val ids: LongArray, val out: FloatArray, val revision: Long)

    private var gap: Gap? = null
    private var asked = 0
    private var looking: Job? = null

    /**
     * There was something to pull at the place [look] was called with last. Snapshot state; it stays
     * as it is when the line was laid there, so that no row goes from a menu that is fading.
     */
    var canOpen by mutableStateOf(false)
        private set

    /** Waits for what [look] finds, for a moment at most: a menu that opens then has all of its rows. Gives [canOpen]. */
    suspend fun looked(): Boolean {
        withTimeoutOrNull(LOOK_MS) { looking?.join() }
        return canOpen
    }

    /** Looks for a gap at ([x], [y]) (px); [canOpen] says a moment later what came of it. */
    fun look(x: Float, y: Float) {
        val vp = c.viewport
        val slot = c.slotAt(vp.docX(x), vp.docY(y))
        if (slot == null) forget() else look(slot, c.toPageX(slot, x), c.toPageY(slot, y)) {}
    }

    /** The same without a place: at the upper edge of what is selected, otherwise in the middle of the page in view. */
    fun look() {
        val vp = c.viewport
        val selected = c.selectionState.slot
        if (selected != null) {
            val b = c.selectionState.bounds
            look(selected, (b[0] + b[2]) / 2, b[1]) {}
            return
        }
        val slot = c.slots.getOrNull(vp.centerPage()) ?: return forget()
        val top = max(vp.padTop, c.toScreenY(slot, 0f))
        val bottom = vp.height - vp.padBottom
        val middle = (top + if (slot.infinite) bottom else min(bottom, c.toScreenY(slot, slot.entity.height))) / 2
        look(slot, Float.NaN, c.toPageY(slot, middle)) {}
    }

    private fun forget() {
        asked++
        gap = null
        looking = null
        canOpen = false
    }

    private fun look(slot: PageSlot, x: Float, y: Float, then: () -> Unit) {
        forget()
        val page = slot.engine ?: return
        if (busy || c.readOnly || page.readOnly || c.pageText.holds(slot) || c.pageText.frameOn(slot) != null) return
        val ask = asked
        looking = c.scope.launch {
            val found = withContext(RoomInk.worker) {
                c.engineCall {
                    val revision = NativeEngine.pageRevision(page.handle)
                    val out = FloatArray(NativeEngine.SPREAD_HEADER + NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_ALL))
                    Gap(slot, page, x, y, NativeEngine.spreadPlan(page.handle, x, y, out), out, revision)
                }
            }
            if (ask != asked || found == null || found.ids.isEmpty()) return@launch
            // a graph that is not ink yet would stay where it is while the writing around it goes
            if (SharedPages.hasNewGraph(c.docId, slot.id, below = found.out[0])) return@launch
            gap = found
            canOpen = true
            then()
        }
    }

    /** Lays the line in the gap that was found. False when there is none any more. */
    fun open(): Boolean {
        val g = gap ?: return false
        gap = null
        if (busy || g.slot.engine !== g.page || c.readOnly) return false
        // it has come since, in the other half
        if (SharedPages.hasNewGraph(c.docId, g.slot.id, below = g.out[0])) {
            canOpen = false
            return false
        }
        SharedPages.dropPulls(c.docId)
        c.textEditor.finish()
        c.selectionState.clear()
        close(atOnce = true)
        giveBack()
        SharedPages.graphOn(c.docId, g.slot.id)?.makeWay()
        if (c.engineCall { NativeEngine.pageRevision(g.page.handle) } != g.revision) {
            // it has changed since
            look(g.slot, g.x, g.y) { open() }
            return false
        }
        val lifted = RoomInk.lift(c, g.slot, g.page, RoomPlan.blocksOf(g.ids, g.out), g.out[3].toInt()) { ready -> if (ready) onReady(g) else close(atOnce = true) } ?: return false
        ink = lifted
        on = g.slot
        split = g.out[0]
        left = g.out[4]
        right = g.out[5]
        state = State.OPEN
        watch(true)
        seen.snapTo(0f)
        fade(seen, 1f, DEFAULT_EFFECTS)
        end.snapTo(0f)
        rest.snapTo(0f)
        grip.value = null
        grip.stepsUp = 0
        grip.stepsDown = 0
        grip.step = 0
        grip.onStep = ::goTo
        grip.onDone = { close() }
        grip.isShown = true
        pill.prepare()
        guests.add(this)
        show()
        return true
    }

    private fun onReady(g: Gap) {
        val lifted = ink ?: return
        if (state != State.OPEN) return
        val e = g.slot.entity
        // what is printed on a page of a PDF has lines of its own, or none
        val paper = RoomPaper.of(if (e.pdfAsset != null) PaperTemplate.BLANK else e.template, e.spacing, if (g.slot.infinite) 0f else e.width, if (g.slot.infinite) 0f else e.height)
        offer(RoomPull(paper, RoomPlan(split, g.out[1], g.out[2], left, right, lifted.blocks, kept = g.out[6])))
        if (held) moved() else show()
    }

    private fun offer(p: RoomPull) {
        pull = p
        grip.step = 0
        val step = stepOf(p)
        grip.stepsUp = (-p.up / step + ROUNDING).toInt()
        grip.stepsDown = min((p.down / step + ROUNDING), MAX_STEPS).toInt()
    }

    // ------------------------------------------------------------------ the finger

    private fun lineY(slot: PageSlot): Float = c.toScreenY(slot, split + (ink?.offset ?: 0f))

    override fun claim(x: Float, y: Float, kind: PointerKind): Boolean {
        val slot = on ?: return false
        if (state == State.AWAY || kind == PointerKind.PALM) return false
        val dy = abs(y - lineY(slot))
        val target = TargetSize.value * dp / 2
        val takes = if (kind == PointerKind.FINGER) {
            dy <= target && x <= grip.x + target && x >= place.start
        } else {
            hypot(x - grip.x, dy) <= GripSize.value * dp / 2
        }
        if (!takes) return false
        idle = state == State.WRITING
        if (idle) return true
        held = true
        look.held = true
        scrolled = false
        // what TalkBack has pulled goes on from there
        grabbedAt = c.toPageY(slot, y) - pulled
        grabY = y
        fingerY = y
        feel = pull?.let(::RoomFeel)?.also { it.moved(pulled) }
        if (pulled == 0f) unsay()
        c.requestFrame()
        return true
    }

    override fun move(x: Float, y: Float) {
        if (!held) return
        fingerY = y
        moved()
        if (scrollSpeed() != 0f) c.requestFrame()
    }

    /** The finger is at another place of the page. */
    private fun moved() {
        val slot = on ?: return
        pulled = c.toPageY(slot, fingerY) - grabbedAt
        val p = pull
        if (p != null) {
            val f = feel ?: RoomFeel(p).also { feel = it }
            f.moved(pulled)?.let(host::feel)
        }
        show()
    }

    override fun end(x: Float, y: Float, vx: Float, vy: Float, tap: Boolean, cancelled: Boolean) {
        if (idle) {
            idle = false
            return
        }
        if (!held) return
        held = false
        look.held = false
        feel = null
        if (scrolled) c.onViewportSettled()
        val p = pull
        when {
            p == null || cancelled && p.amount(pulled) == 0 -> keep()
            cancelled -> keepSoon()
            else -> release(if (p.moves(pulled)) vy / c.viewport.scale else 0f)
        }
        c.requestFrame()
    }

    /**
     * The touch was taken away. When the pen has come, what the pill has said counts, and a stroke
     * that begins keeps it by itself. When the canvas goes from under the finger, [takeBack] is called
     * before the main thread does anything else.
     */
    private fun keepSoon() {
        undecided = true
        c.scope.launch(Dispatchers.Main) {
            if (undecided && state == State.OPEN && !held) keep()
        }
    }

    /** The pull ends without being let go: the pen has come. What the pill has said counts, less than that was no pull. */
    private fun keep() {
        undecided = false
        if (pull.let { it != null && it.amount(pulled) != 0 }) return release(0f)
        settle(0f, 0f)
        pill.hide()
    }

    /**
     * The canvas goes from under the finger: another tab, or its half is closed. The lines were never
     * let go, and they are where they lie on the page. Call it before the touch is cancelled, or right after.
     */
    fun takeBack() {
        if (!held && !undecided) return
        undecided = false
        pulled = 0f
        unsay()
    }

    /** Where they are shown now, from where they lie on the page. */
    private fun shownNow(): Float = (pull?.shown(pulled) ?: 0f) + rest.value

    /** Lets go of the pull; from where they are they go to [target] with [speed] (pt/s). */
    private fun settle(target: Float, speed: Float) {
        val now = shownNow()
        pulled = 0f
        rest.value = now
        rest.velocity = speed
        rest.target = target
        if (!ValueAnimator.areAnimatorsEnabled()) rest.snapTo(target)
        show()
    }

    /** What was pulled is kept. */
    private fun release(speed: Float) {
        val p = pull ?: return
        val dy = p.kept(pulled)
        val from = p.firstGoing(pulled)
        val said = said()
        // a knob that hangs on a finger in the other half goes back first: its graph is about to move
        if (dy != 0f) SharedPages.dropPulls(c.docId)
        when {
            dy == 0f -> {
                settle(0f, speed)
                pill.hide()
            }
            from == p.plan.blocks.size -> {
                val slot = checkNotNull(on)
                val page = checkNotNull(slot.engine)
                val dirty = FloatArray(4)
                settle(dy, speed)
                mine = true
                val done = c.engineCall { NativeEngine.spreadApply(page.handle, p.plan.ids, dy, NOTHING, dirty) } ?: false
                if (done) c.applied(slot, dirty, 1)
                mine = false
                if (done) {
                    placed(dy)
                    offer(p.movedBy(dy))
                    grip.value = said
                    host.feel(Tick.SOFT)
                    pill.letGo(c::requestFrame)
                } else {
                    rest.target = 0f
                    pill.hide()
                }
                show()
            }
            else -> {
                grip.value = said
                state = State.WRITING
                settle(dy, speed)
                pill.letGo(c::requestFrame)
                overflow(p, dy, from)
            }
        }
        c.requestFrame()
    }

    /** The page has them [dy] pt lower than before: from there it is as much less to go. */
    private fun placed(dy: Float) {
        split += dy
        rest.value -= dy
        rest.target -= dy
        ink?.placed(dy)
        ink?.offset = shownNow()
    }

    // ------------------------------------------------------------------ without a finger

    private fun stepOf(p: RoomPull): Float = if (p.paper.step == 0f) BLANK_STEP else p.paper.step

    /** TalkBack pulls them to the [step]th line from where they lie. It is kept with "Fertig", or when the line goes. */
    private fun goTo(step: Int) {
        val p = pull ?: return
        if (state != State.OPEN || held) return
        val now = shownNow()
        pulled = (step * stepOf(p)).coerceIn(p.up, p.down)
        rest.target = 0f
        rest.value = if (ValueAnimator.areAnimatorsEnabled()) now - p.shown(pulled) else 0f
        rest.velocity = 0f
        grip.step = step
        if (pulled == 0f) unsay()
        show()
        grip.value = said()
        c.requestFrame()
    }

    // ------------------------------------------------------------------ what is seen of it

    /** Something has moved: pictures, line, grip and pill go to their places. */
    private fun show() {
        val p = pull
        ink?.offset = shownNow()
        if (p != null && state == State.OPEN) {
            ink?.pale(p.firstGoing(pulled))
            say(p)
        }
        reposition()
        c.host?.invalidateOverlay()
        c.requestFrame()
    }

    private fun unsay() {
        saidAmount = 0
        saidGoing = 0
        pill.hide()
    }

    private fun said(): String? {
        val p = pull ?: return null
        val amount = p.amount(pulled)
        if (amount == 0) return null
        val going = p.going(pulled)
        val text = words.amount(p.paper.unit, amount)
        return if (going == 0) text else text + SEPARATOR + words.going(p.paper.unit, going, p.onlyLines(p.firstGoing(pulled)))
    }

    /** The pill can still be read for a moment after the line has gone: not any more once something else happens. */
    private fun hush() {
        if (pill.isShown && pill.place === place) pill.hide()
    }

    /** The pill says how much, and how many go to a new page. */
    private fun say(p: RoomPull) {
        if (!held && pulled == 0f) return
        val amount = p.amount(pulled)
        val going = p.going(pulled)
        if (amount == saidAmount && going == saidGoing) return
        saidAmount = amount
        saidGoing = going
        if (amount == 0) {
            pill.hide()
            return
        }
        val more = if (going == 0) null else words.going(p.paper.unit, going, p.onlyLines(p.firstGoing(pulled)))
        pill.show(words.amount(p.paper.unit, amount), place, more = more)
    }

    /**
     * The view has moved, or the line has: the grip and the pill go with it, in the same frame. Call
     * it before the frame is laid out.
     */
    fun reposition() {
        following?.stay()
        val slot = on
        if (slot == null) {
            hush()
            return
        }
        val vp = c.viewport
        val paged = !slot.infinite
        val s = vp.scale
        val pageLeft = c.pageLeft(slot)
        val inset = (if (vp.width < CompactWidth.value * dp) LINE_INSET_COMPACT else LINE_INSET) * dp
        var from = max(vp.padLeft, if (paged) vp.screenX(pageLeft) else 0f) + inset
        var to = min(vp.width.toFloat(), if (paged) vp.screenX(pageLeft + slot.entity.width) else Float.MAX_VALUE) - GRIP_INSET * dp
        val beside = (GripSize.value / 2 + DOCK_GAP) * dp
        if (vp.padRight > 0f) to = min(to, vp.width - vp.padRight - beside)
        c.graphDesk.keyboardBeside?.let { to = min(to, it - beside) }
        if (!left.isNaN()) from = max(from, vp.screenX(pageLeft + left))
        if (!right.isNaN()) to = min(to, vp.screenX(pageLeft + right) - GRIP_INSET * dp)
        val y = vp.screenY(c.pageTop(slot) + split + (ink?.offset ?: 0f))
        // it stays as it was while the pill can still be read
        pull?.plan?.blocks?.firstOrNull()?.let {
            place.firstBelow = (it.top - split) * s
            place.firstLeft = vp.screenX(pageLeft + it.left)
            place.firstRight = vp.screenX(pageLeft + it.right)
        }
        if (s <= 0f || (to == grip.x && y == grip.y && from == place.start)) return
        grip.x = to
        grip.y = y
        place.gripX = to
        place.y = y
        place.start = from
        // told now, not after the frame: they are laid out with this one
        Snapshot.sendApplyNotifications()
    }

    override fun draw(canvas: Canvas) {
        val slot = on ?: return
        val alpha = seen.value.coerceIn(0f, 1f)
        if (alpha <= 0f) return
        val y = lineY(slot)
        val toGrip = grip.x - (GripSize.value / 2 + PlaceOnLine.LineClearance.value) * dp
        val edge = place.edge
        val to = if (edge.isNaN()) toGrip else toGrip + (edge - PlaceOnLine.LineClearance.value * dp - toGrip) * end.value.coerceIn(0f, 1f)
        guide.draw(canvas, place.start, y, to, y, PageGuide.color(InkContrast.paperOf(slot.entity)), alpha)
    }

    override fun covers(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        val slot = on ?: return false
        val y = lineY(slot)
        return state != State.AWAY && top <= y + dp && bottom >= y - dp
    }

    /** Draws the lines that hang on the finger, those that still go back to the tiles and those that come to a new page. */
    fun drawInk(canvas: Canvas) {
        for (i in leaving.indices) leaving[i].draw(canvas)
        ink?.let {
            if (it.isDisturbed) c.scope.launch(Dispatchers.Main) { if (ink === it && it.isDisturbed) drop() }
            it.draw(canvas)
        }
        arriving?.draw(canvas)
    }

    /** What is selected in the engine on [ps] is drawn by [drawInk], the page must not show it. */
    fun lifts(ps: PageSlot): Boolean = ink.let { it != null && it.isLifted && it.slot === ps } || arriving.let { it != null && it.isLifted && it.slot === ps }

    /** The overlay shows something of it above the ink. */
    val isSeen: Boolean get() = ink != null || arriving != null || leaving.isNotEmpty()

    /** No picture is being made and nothing is being written. */
    val isIdle: Boolean get() = !busy && ink?.isIdle != false

    /** A tile shows something new: maybe lines that are above it. */
    fun onTileReady() {
        if (isSeen) c.host?.invalidateOverlay()
    }

    /** After the pages were drawn: lets go of lines that all their tiles have again. */
    fun checkLeaving() {
        if (leaving.isNotEmpty()) leaving.removeAll { it.isGone() }
    }

    // ------------------------------------------------------------------ frames

    private fun fade(axis: SpringAxis, target: Float, stiffness: Float) {
        axis.stiffness = stiffness
        axis.target = target
        if (!ValueAnimator.areAnimatorsEnabled()) axis.snapTo(target)
    }

    private fun SpringAxis.goOn(dt: Float, delta: Float, speed: Float): Boolean = (value != target || velocity != 0f) && step(dt, delta, speed)

    override fun step(dt: Float): Boolean {
        var again = scroll(dt)
        val px = 1f / max(c.viewport.scale, MIN_SCALE)
        if (rest.goOn(dt, REST_PX * px, REST_SPEED_PX * px)) again = true
        if (seen.goOn(dt, REST_ALPHA, REST_ALPHA_SPEED)) again = true
        val before = if (pill.isShown && !place.edge.isNaN()) 1f else 0f
        if (end.target != before) fade(end, before, FAST_EFFECTS)
        if (end.goOn(dt, REST_ALPHA, REST_ALPHA_SPEED)) again = true
        if (look.step(dt)) again = true
        grip.alpha = seen.value
        grip.held = look.value
        val lifted = ink
        if (lifted != null) {
            lifted.offset = shownNow()
            if (lifted.step(dt)) again = true
            if (state == State.AWAY && !again) {
                giveBack()
            }
        }
        val come = arriving
        if (come != null && !come.step(dt)) {
            come.leave()
            leaving += come
            arriving = null
        }
        if (come != null) again = true
        val f = following
        if (f != null && !isHeldStill) {
            if (f.way.goOn(dt, REST_PX * px / f.size, REST_SPEED_PX * px / f.size)) again = true else if (f.isFree) following = null
            c.host?.invalidatePages()
        }
        reposition()
        // the pill is still beside the line for a moment
        if (state == State.AWAY && ink == null && arriving == null && following == null && seen.value == 0f) over()
        return again
    }

    /** Nothing of it is there any more. */
    private fun over() {
        on = null
        grip.isShown = false
        guests.remove(this)
    }

    /** How fast the page moves on under the finger (px/s, down the document positive): the faster the closer it is to what lies at the edge of the window. */
    private fun scrollSpeed(): Float {
        val p = pull ?: return 0f
        if (!held) return 0f
        val vp = c.viewport
        val zone = SCROLL_ZONE * dp
        val top = vp.padTop - PAD_GAP * dp + zone
        val bottom = vp.height - vp.padBottom + PAD_GAP * dp - zone
        // not where it was taken hold of, only where it was pulled to
        return when {
            fingerY > bottom && fingerY > grabY + SCROLL_SLOP * dp && pulled < p.down -> min(1f, (fingerY - bottom) / zone)
            fingerY < top && fingerY < grabY - SCROLL_SLOP * dp && pulled > p.up -> -min(1f, (top - fingerY) / zone)
            else -> 0f
        } * SCROLL_SPEED * dp
    }

    /** Moves the page on by [dt] seconds; the lines stay at the finger. */
    private fun scroll(dt: Float): Boolean {
        val by = scrollSpeed() * dt
        if (by == 0f) return false
        val vp = c.viewport
        vp.tyRange(vp.scale, range)
        val before = vp.ty
        if (by > 0f && before > range[0]) vp.ty = max(range[0], before - by)
        if (by < 0f && before < range[1]) vp.ty = min(range[1], before - by)
        if (vp.ty == before) return false
        scrolled = true
        c.onViewportChanged()
        moved()
        return true
    }

    // ------------------------------------------------------------------ going

    /**
     * The line goes, and what lies below it is part of the page again. [atOnce] when the page or
     * the tool is about to be used for something else; otherwise the lines come to rest first.
     * Does nothing without a line, and nothing while lines go to a new page: then it goes by itself.
     */
    fun close(atOnce: Boolean = false) {
        if (state != State.OPEN) return
        if (held || pulled != 0f) {
            held = false
            look.held = false
            feel = null
            keep()
            if (state != State.OPEN) return
        }
        state = State.AWAY
        gone()
        pill.hide()
        if (atOnce) giveBack()
        c.requestFrame()
    }

    /** The page is not the one that was pulled any more: what was not written yet is forgotten. */
    private fun drop() {
        pulled = 0f
        close(atOnce = true)
    }

    /** The lifted lines go back to the page now, wherever they are. */
    private fun giveBack() {
        rest.snapTo(0f)
        ink?.let {
            it.leave()
            leaving += it
        }
        ink = null
    }

    private fun gone() {
        pull = null
        feel = null
        saidAmount = 0
        saidGoing = 0
        watch(false)
        fade(seen, 0f, FAST_EFFECTS)
        c.host?.invalidateOverlay()
    }

    /** Whatever else changes the page or is undone there ends it. */
    private fun watch(on: Boolean) {
        if (watches == on) return
        watches = on
        if (on) c.history.listeners += onHistory else c.history.listeners -= onHistory
    }

    override fun onStrokeStarting(ps: PageSlot?): Boolean = closes()

    override fun onTapBeside(x: Float, y: Float): Boolean = closes()

    private fun closes(): Boolean {
        val open = state == State.OPEN
        close()
        return open
    }

    override fun onViewSettled() {
        ink?.refresh()
        val slot = on ?: return
        if (state == State.OPEN && !held && !c.isPageVisible(slot)) close(atOnce = true)
    }

    override fun onPageGone(pageId: String) {
        if (on?.id == pageId) close(atOnce = true)
    }

    /** The canvas is closing. */
    fun dispose() {
        watch(false)
        ink?.leave()
        arriving?.leave()
        ink = null
        arriving = null
        leaving.clear()
        commit.letGo()
        state = State.AWAY
    }

    // ------------------------------------------------------------------ to a new page

    /** Lines on their way to a new page. */
    private class Move(val ink: RoomInk, val from: Int, val rise: Float, val dy: Float) {
        var page: EnginePage? = null
        var copies = NOTHING

        /** Nothing was taken from them since their pictures were made. */
        var isWhole = true
    }

    private fun overflow(p: RoomPull, dy: Float, from: Int) {
        val source = checkNotNull(on).engine ?: return
        val lifted = checkNotNull(ink)
        val blocks = p.plan.blocks
        val stays = blocks.subList(0, from).flatMap { it.ids.asList() }.toLongArray()
        val m = Move(lifted, from, p.rise(from), dy)
        move = m
        c.updateHistoryFlags()
        touched = false
        perform {
            var written: RoomStep? = null
            val result = commit.overflow(source, stays, dy, p.plan.idsFrom(from), m.rise) { step ->
                written = step
                left(m)
                host.record(step)
                host.feel(Tick.SOFT)
            }
            move = null
            c.updateHistoryFlags()
            val step = written
            if (result != RoomResult.DONE) {
                stayed(result)
            } else if (step != null) {
                tell(step, blocks.subList(from, blocks.size), m.rise, p.onlyLines(from))
            }
        }
    }

    /** Nothing was moved: everything is where it was, and the lines spring back to it. */
    private fun stayed(result: RoomResult) {
        nothingDone()
        state = State.OPEN
        rest.target = 0f
        if (!ValueAnimator.areAnimatorsEnabled()) rest.snapTo(0f)
        grip.value = null
        unsay()
        show()
        if (touched) drop()
        if (result == RoomResult.NOT_WRITTEN) host.tell(c.context.getString(R.string.room_not_saved), null)
    }

    /** Does [work], which spans two pages; others wait for it ([defer]). */
    private fun perform(work: suspend () -> Unit) {
        busy = true
        c.scope.launch {
            try {
                work()
            } finally {
                busy = false
                val next = waiting.toList()
                waiting.clear()
                for (w in next) if (!defer(w.undo, w.then)) w.then()
            }
        }
    }

    /** True while a step over two pages is under way: [then], which takes back a step ([undo]) or brings one back, is called after it. */
    fun defer(undo: Boolean, then: () -> Unit): Boolean {
        if (busy) waiting += Waiting(undo, then)
        return busy
    }

    val isBusy: Boolean get() = busy

    /** Lines are on their way to another page. Undo can be pressed already, and takes them back when they are there. */
    val isWriting: Boolean get() = move != null || arrival != null

    /**
     * The elements [ids] of [source] go to [target], a page of this document that is there already, to
     * where [matrix] takes them; [arrival] hears what becomes of it. One step for undo. Not to be
     * called while a step over two pages is under way in the document ([SharedPages.movesLines]).
     */
    fun carry(source: EnginePage, target: EnginePage, ids: LongArray, matrix: FloatArray, arrival: RoomArrival) {
        close(atOnce = true)
        this.arrival = arrival
        c.updateHistoryFlags()
        perform {
            var isThere = false
            try {
                val result = commit.move(source, target, ids, matrix) { step ->
                    isThere = true
                    host.record(step)
                    arrival.arrived()
                }
                if (result != RoomResult.DONE) nothingDone()
                if (result == RoomResult.NOT_WRITTEN) host.tell(c.context.getString(R.string.room_not_saved), null)
            } finally {
                this.arrival = null
                if (!isThere) arrival.failed()
                c.updateHistoryFlags()
            }
        }
    }

    /** The step under way could not be done: undo that was pressed meanwhile meant it, and has nothing left to do. */
    private fun nothingDone() {
        val i = waiting.indexOfFirst { it.undo }
        if (i >= 0) waiting.removeAt(i)
    }

    /** They have left the page, which has what stays where it is shown to go. */
    private fun left(m: Move) {
        m.ink.leftPage(m.from)
        placed(m.dy)
        state = State.AWAY
        gone()
        c.requestFrame()
    }

    /**
     * Takes [step] back ([undo]) or brings it back, and says in [then] what has become of it. The
     * pen may have written meanwhile: whoever keeps the order of the steps finds this one in it by
     * what it is, not by where it was.
     */
    fun step(step: RoomStep, undo: Boolean, then: (RoomResult) -> Unit) {
        close(atOnce = true)
        giveBack()
        hush()
        perform {
            val result = if (!undo) commit.redo(step) else if (commit.undo(step)) RoomResult.DONE else RoomResult.OVER
            if (!undo && result != RoomResult.DONE) nothingDone()
            then(result)
            // where the lines are now; a page that was made for them opens in view of the one before it
            val page = step.target?.takeIf { !undo && step.stays } ?: step.source
            val slot = c.slot(page)
            if (result == RoomResult.DONE && slot != null && !c.isPageVisible(slot)) c.scrollToPage(slot.index, animate = true)
            if (result == RoomResult.NOT_WRITTEN) host.tell(c.context.getString(R.string.room_not_saved), null)
            if (result == RoomResult.OVER) whyNot(step, undo)?.let { host.tell(c.context.getString(it), null) }
        }
    }

    /** Why [step] cannot be taken back ([undo]) or brought back any more, if that has to do with the page the lines went to. */
    private fun whyNot(step: RoomStep, undo: Boolean): Int? = when {
        !step.stays -> R.string.room_page_elsewhere.takeIf { undo && step.isElsewhere }
        step.isElsewhere -> R.string.selection_page_elsewhere
        else -> R.string.selection_page_deleted.takeIf { !undo && step.deleted != null }
    }

    /**
     * Nobody has the page open that the lines of [step] went to: [then], which takes the step back
     * ([undo]) or brings it back, is called when it is known what has become of it. False when that is
     * known already.
     */
    fun looksFor(step: RoomStep, undo: Boolean, then: () -> Unit): Boolean {
        if (commit.isAtHand(step)) return false
        waiting.add(0, Waiting(undo, then))
        perform {
            commit.find(step)
            if (!c.scope.isActive) commit.letGo()
        }
        return true
    }

    /** Says where the lines went, unless they are all in view. */
    private fun tell(step: RoomStep, went: List<RoomBlock>, rise: Float, onlyLines: Boolean) {
        val target = step.target ?: return
        val slot = c.slot(target) ?: return
        val vp = c.viewport
        val top = c.toScreenY(slot, went.minOf { it.top } - rise)
        val bottom = c.toScreenY(slot, went.maxOf { it.bottom } - rise)
        val inView = top >= vp.padTop - PAD_GAP * dp && bottom <= vp.height - vp.padBottom + PAD_GAP * dp &&
            c.toScreenX(slot, went.minOf { it.left }) >= 0f && c.toScreenX(slot, went.maxOf { it.right }) <= vp.width
        if (inView) return
        host.tell(words.moved(went.size, onlyLines, slot.index + 1)) { glideTo(target, went.first().top - rise) }
    }

    /** Glides to the page [pageId] so that its height [y] (pt) is a little below the pills at the top. */
    private fun glideTo(pageId: String, y: Float) {
        val slot = c.slot(pageId) ?: return
        val vp = c.viewport
        // the same part of the width as now, also where the pages lie side by side
        val now = c.slots.getOrNull(vp.centerPage()) ?: slot
        c.takeTo(slot, PageView(vp.scale, c.toScreenX(now, 0f), vp.padTop + SHOWN_BELOW * dp - y * vp.scale), animate = ValueAnimator.areAnimatorsEnabled())
    }

    // ------------------------------------------------------------------ the pages behind it

    /**
     * The pages behind [source] while a page comes between or goes from there: the document knows it
     * at once, and they are seen where they were until [free], then they glide to their place.
     */
    private inner class Following(val source: PageSlot, /** The page that goes; null when one comes. */ val goes: PageSlot?) {
        /** What followed before. */
        private val next = c.slots.getOrNull(source.index + 1)?.id

        /** How far they have to go, as a part of [size]; the height of a page and the gap below it (pt). */
        val way = SpringAxis(SPRING_STIFFNESS, SPRING_DAMPING).apply { snapTo(1f) }
        val size = (goes ?: source).entity.height + c.viewport.layout.gap
        var isFree = false
            private set

        /** The page that has come, once the canvas has it. */
        val come: PageSlot? get() = if (goes != null) null else c.slots.getOrNull(source.index + 1)?.takeIf { it.id != next }

        fun shiftOf(ps: PageSlot): Float = when {
            goes != null -> if (ps.index <= source.index || c.slot(goes.id) != null) 0f else size * way.value
            come == null || ps.index <= source.index + 1 -> 0f
            else -> -size * way.value
        }

        /** Where the layout has what is seen at the height [y] of the document. */
        fun inLayout(y: Float): Float {
            val behind = c.slots.getOrNull(source.index + if (come == null) 1 else 2) ?: return y
            val shift = shiftOf(behind)
            return if (y >= c.viewport.layout.top(behind.index) + shift) y - shift else y
        }

        fun free() {
            isFree = true
            guests.add(this@MakeRoom)
            c.invalidate()
            if (!isHeldStill) go()
        }

        fun go() {
            stay()
            way.target = 0f
            val edge = c.toScreenY(source, source.entity.height)
            if (edge < 0f) {
                // only pages behind it are in view: they stay where they are, and what is above them moves
                val shift = c.slots.lastOrNull()?.let(this@MakeRoom::shiftOf) ?: 0f
                way.snapTo(0f)
                moveView(shift * c.viewport.scale)
            }
            if (edge > c.viewport.height || !ValueAnimator.areAnimatorsEnabled()) way.snapTo(0f)
            c.requestFrame()
        }

        /** How many pages there were when that was looked at last, and where the upper edge of [source] was seen (px). */
        private var count = c.slots.size
        private var top = c.toScreenY(source, 0f)

        /**
         * With one page more or less the view holds on to the page in its middle. That may be one
         * behind the new one, and the others would jump: it is [source] that stays.
         */
        fun stay() {
            if (!isVertical) return
            if (c.slots.size != count) {
                count = c.slots.size
                moveView(top - c.toScreenY(source, 0f))
                c.onViewportSettled()
            }
            top = c.toScreenY(source, 0f)
        }

        private fun moveView(dy: Float) {
            c.viewport.ty += dy
            c.animator.onPlaced(0f, -dy / c.viewport.scale)
            c.onViewportChanged()
        }
    }

    private var isHeldStill = false

    /**
     * Something is written or dragged on a page from now on, or not any more. Under the pen no page
     * moves: one that glides is at its place at once, one that is about to go waits. Call it before
     * the page under the pen is looked up.
     */
    fun hold(on: Boolean) {
        isHeldStill = on
        val f = following ?: return
        if (!f.isFree) return
        if (on && f.way.target == 0f) {
            following = null
            c.invalidate()
            c.requestFrame()
        } else if (!on) {
            f.go()
        }
    }

    private val isVertical: Boolean get() = c.viewport.layout.let { it.mode == ScrollMode.VERTICAL && !it.infinite }

    /** Pages are not where the layout has them, up to one page away: one more is drawn on either side. */
    val pagesMove: Boolean get() = following != null

    /** How far [ps] is seen below its place in the layout (pt); 0 almost always. */
    fun shiftOf(ps: PageSlot): Float {
        val f = following ?: return 0f
        return if (isVertical) f.shiftOf(ps) else 0f
    }

    /** Where the layout has what is seen at the height [docY] of the document: whoever looks for the page there asks for it. */
    fun inLayout(docY: Float): Float {
        val f = following ?: return docY
        return if (isVertical) f.inLayout(docY) else docY
    }

    /** [ps] was put into the document, but nobody is to see it yet. */
    fun hides(ps: PageSlot): Boolean {
        val f = following ?: return false
        return !f.isFree && f.come === ps
    }

    /** Nothing can be written on [ps]: it is hidden, or just being taken out of the document. */
    fun isClosed(ps: PageSlot): Boolean = ps === going || hides(ps)

    /** The pages were saved: see [RoomCommit.settle]. */
    suspend fun settle() = commit.settle()

    /** What [RoomCommit] needs: the rows of the library, and this canvas. */
    private inner class Pages : RoomPages {
        override suspend fun addBehind(pageId: String, id: String): PageEntity {
            following = c.slot(pageId)?.let { Following(it, null) }
            return rows.addBehind(pageId, id)
        }

        override suspend fun remove(pageId: String, untouched: () -> Boolean) {
            arriving = null
            val slot = c.slot(pageId)
            if (slot != null && following == null) following = c.slots.getOrNull(slot.index - 1)?.let { Following(it, slot) }
            val f = following
            try {
                check(!SharedPages.isWrittenOn(c.docId, pageId)) { "the pen is on the page" }
                going = slot
                rows.remove(pageId, untouched)
            } catch (e: Exception) {
                // it stays, and is a page like any other
                going = null
                if (f?.goes != null) following = null else f?.free()
                throw e
            }
            c.scope.launch(Dispatchers.Main) {
                withTimeoutOrNull(PATIENCE_MS) { c.pages.first { all -> all.none { it.id == pageId } } }
                if (going === slot) going = null
                if (following !== f || f == null) return@launch
                if (f.goes != null) f.free() else following = null
            }
        }

        override suspend fun whereIs(pageId: String): RoomPlace = rows.whereIs(pageId)

        override suspend fun leaveOut(pageId: String, copies: LongArray) = rows.leaveOut(pageId, copies)

        override fun copied(target: EnginePage, copies: LongArray) {
            arrival?.let { return it.copied(target, copies) }
            val m = move ?: return
            m.isWhole = m.page == null
            m.page = target
            m.copies = copies
            // the tiles do without them from the first one on
            c.engineCall { NativeEngine.selectIds(target.handle, copies, FloatArray(4)) }
        }

        override fun changed(page: EnginePage, dirty: FloatArray) {
            c.slot(page.pageId)?.let { c.applied(it, dirty, steps = 0, record = false) }
        }

        override fun passed(from: EnginePage, left: FloatArray, to: EnginePage, came: FloatArray) {
            changed(to, came)
            changed(from, left)
            // whichever half they are in
            TilesAtOnce(Handler(Looper.getMainLooper())).begin(
                SharedPages.inWindow(c).filter { it.docId == c.docId }.associate { canvas ->
                    canvas.tiles to HashSet<Long>().also {
                        canvas.slot(from.pageId)?.let { slot -> canvas.renderer.outOfDate(slot, area(left), it) }
                        canvas.slot(to.pageId)?.let { slot -> canvas.renderer.outOfDate(slot, area(came), it) }
                    }
                },
            )
        }

        private fun area(dirty: FloatArray) = RectF(dirty[0] - 1f, dirty[1] - 1f, dirty[2] + 1f, dirty[3] + 1f)

        override suspend fun taken(pageId: String) {
            val waits = c.scope.launch(Dispatchers.Main) { c.pages.first { all -> all.any { it.id == pageId } } }
            withTimeoutOrNull(PATIENCE_MS) { waits.join() }
            waits.cancel()
            val slot = c.slot(pageId)
            val page = slot?.let(c::loadNow)
            val m = move
            if (m != null) {
                if (page != null && m.isWhole) {
                    arriving = m.ink.arriving(m.from, m.dy + m.rise, slot, page, m.copies)
                } else {
                    m.page?.let { c.engineCall { NativeEngine.selectionClear(it.handle, FloatArray(4)) } }
                }
            }
            if (slot == null) following = null else following?.free()
        }
    }

    private companion object {
        const val Z = 40
        const val SEPARATOR = " · "

        /** With which the lines come to rest, and pages glide to their place. */
        const val SPRING_STIFFNESS = 420f
        const val SPRING_DAMPING = 0.92f

        /** All of the following in dp: from the edge of the page to the line, on narrow windows as well, and to the middle of the grip. */
        const val LINE_INSET = 16f
        const val LINE_INSET_COMPACT = 12f
        const val GRIP_INSET = 36f

        /** From the grip to a toolbar at the right edge. */
        const val DOCK_GAP = 12f

        /** The padding of the view begins this far below the pills at the top and above the toolbar. */
        const val PAD_GAP = 12f

        /** So close to them the page moves on, up to [SCROLL_SPEED] dp/s, once the finger was pulled there by [SCROLL_SLOP]. */
        const val SCROLL_ZONE = 48f
        const val SCROLL_SPEED = 600f
        const val SCROLL_SLOP = 8f

        /** What is shown lies this far below the pills at the top. */
        const val SHOWN_BELOW = 24f

        /** What TalkBack pulls by on paper without lines: half a centimetre. */
        const val BLANK_STEP = RoomPaper.PT_PER_CM / 2

        /** A board has no end, a slider needs one. */
        const val MAX_STEPS = 40f
        const val ROUNDING = 1e-3f

        /** At rest: nobody sees that much of a px, or of a fade. */
        const val REST_PX = 0.25f
        const val REST_SPEED_PX = 4f
        const val REST_ALPHA = 0.004f
        const val REST_ALPHA_SPEED = 0.05f
        const val MIN_SCALE = 1e-3f

        /** A menu does not wait longer than this for its last row. */
        const val LOOK_MS = 100L

        /** As long the canvas gets to notice that a page has come or gone. */
        const val PATIENCE_MS = 5_000L
        val NOTHING = LongArray(0)
    }
}

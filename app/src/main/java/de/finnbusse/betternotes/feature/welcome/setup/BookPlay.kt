package de.finnbusse.betternotes.feature.welcome.setup

import android.graphics.Matrix
import android.graphics.Path
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.materialkolor.hct.Hct
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.feature.editor.canvas.SpringAxis
import de.finnbusse.betternotes.feature.library.components.NEUTRAL_COLOR
import de.finnbusse.betternotes.feature.welcome.FirstNotebook
import de.finnbusse.betternotes.feature.welcome.SignedLine
import de.finnbusse.betternotes.feature.welcome.Subject
import de.finnbusse.betternotes.feature.welcome.WelcomePlace
import de.finnbusse.betternotes.feature.welcome.ink.InkWell
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.channels.Channel

/** A notebook beside one's own: what stands on its label, and its colour. */
internal data class BookTitle(val id: String, val title: String, val color: Int)

/** An ink in light and in dark surroundings. */
internal data class BookTint(val light: Int, val dark: Int) {
    fun at(night: Float): Int = ColorUtils.blendARGB(light, dark, night.coerceIn(0f, 1f))

    /** The same ink, but for what rounding makes of it in the two themes. */
    fun isLike(other: BookTint): Boolean = isLike(light, other.light) && isLike(dark, other.dark)

    private fun isLike(a: Int, b: Int): Boolean = (0..16 step 8).all { abs((a shr it and 0xFF) - (b shr it and 0xFF)) < 14 }
}

/** Everything the notebook is to show. */
internal data class BookWish(
    val place: WelcomePlace, val name: String, val others: List<BookTitle>, val ink: BookTint, val isDark: Boolean, val paper: BookPaper,
)

/** One notebook on the desk. It goes from where it is to where it belongs, with the speed it has. */
internal class BookOne(val id: String) {
    private val x = SpringAxis(MOVES, InkWell.ROOM_DAMPING)
    private val y = SpringAxis(MOVES, InkWell.ROOM_DAMPING)
    private val scale = SpringAxis(MOVES, .86f)
    private val turn = SpringAxis(MOVES, .7f)
    private val tilt = SpringAxis(MOVES, 1f)
    private val coming = SpringAxis(320f, 1f).apply { snapTo(1f) }
    val hand = BookHand(BookLook.LABEL_ROOM)
    val pose = BookPose()
    var cover = 0
    var isGoing = false
    var isNew = false

    /** What lies on what: one with a higher number lies over one with a lower. It takes its new place when it goes there. */
    var layer = 0
        private set
    private var nextLayer = 0

    /** How much of it is to be seen while it comes or goes. */
    val here: Float get() = coming.value.coerceIn(0f, 1f)

    /** Where it goes as soon as [waits] s are over. */
    private val next = BookPose()
    private var waits = 0f

    /** It belongs [to] there from now on, in this [layer], or after [waits] s; null: as soon as it was to go anyway. */
    fun aim(to: BookPose, layer: Int, waits: Float?) {
        next.set(to)
        nextLayer = layer
        if (waits != null) this.waits = waits
        if (this.waits <= 0f) go()
    }

    private fun go() {
        layer = nextLayer
        x.target = next.x
        y.target = next.y
        scale.target = next.scale
        turn.target = next.turn
        tilt.target = next.tilt
    }

    fun put(at: BookPose, here: Float) {
        x.snapTo(at.x)
        y.snapTo(at.y)
        scale.snapTo(at.scale)
        turn.snapTo(at.turn)
        tilt.snapTo(at.tilt)
        coming.snapTo(here)
        coming.target = 1f
        take(1f)
    }

    fun leave() {
        coming.target = 0f
        isGoing = true
    }

    fun settle() {
        waits = 0f
        go()
        listOf(x, y, scale, turn, tilt, coming).forEach { it.snapTo(it.target) }
        hand.settle()
        take(1f)
    }

    fun advance(dt: Float, room: Float): Boolean {
        var moves = waits > 0f
        if (moves) {
            waits -= dt
            if (waits <= 0f) go()
        }
        if (x.step(dt, .1f, 1f)) moves = true
        if (y.step(dt, .1f, 1f)) moves = true
        if (scale.step(dt, .0002f, .002f)) moves = true
        if (turn.step(dt, .02f, .2f)) moves = true
        if (tilt.step(dt, .02f, .2f)) moves = true
        if (waits <= 0f && coming.step(dt, .004f, .04f)) moves = true
        // the title is written when it lies on the desk
        if (waits <= 0f && pose.lift < LIFTED * .3f && hand.advance(dt)) moves = true
        take(room)
        return moves
    }

    /** What has a way to go is lifted from the desk, and lands with it. */
    private fun take(room: Float) {
        pose.x = x.value
        pose.y = y.value
        pose.scale = scale.value
        pose.turn = turn.value
        pose.tilt = tilt.value
        pose.lift = LIFTED * min(1f, hypot(x.target - x.value, y.target - y.value) / room * 2.4f)
    }

    /** It lies where it belongs, or so near to it that nobody sees the difference. */
    val isThere: Boolean
        get() = waits <= 0f && hypot(next.x - x.value, next.y - y.value) < NEAR * BookSize.HEIGHT * next.scale && abs(next.scale / scale.value - 1f) < NEAR && here > .95f

    private companion object {
        const val MOVES = InkWell.ROOM_STIFFNESS
        const val LIFTED = 110f
        const val NEAR = .012f
    }
}

/** Ink that falls on the cover and spreads: from ([u], [v]) on it, for [time] s so far. */
internal class BookSpill(val tint: BookTint, val u: Float, val v: Float, val seed: Float) {
    var time = 0f

    /** 1 as long as the drop falls … 0 when it has hit the cover. */
    val falls: Float get() = 1f - (time / FALLS).coerceIn(0f, 1f)

    /** How far it has spread over the cover, 0 … 1. */
    val spread: Float
        get() {
            val u = ((time - FALLS) / SPREADS).coerceIn(0f, 1f)
            return u * (2f - u)
        }

    val isOver: Boolean get() = time >= FALLS + SPREADS

    private companion object {
        const val FALLS = .17f
        const val SPREADS = .85f
    }
}

/**
 * What the notebooks of the setup do, without a word about how they look ([BookPainter]): one's own, and those one chooses beside it.
 * They lie in px of the window, so that they glide when the room they have on the page changes. Everything runs on the main thread.
 */
@Stable
internal class BookPlay(private val onLaid: (Boolean) -> Unit) {
    val own = BookOne("")

    /** The others, the first chosen first; those that leave are among them until they are gone. */
    val others = ArrayList<BookOne>()

    /** All of them, the lowest first. */
    val pile = ArrayList<BookOne>()
        get() {
            field.clear()
            field += others
            field += own
            field.sortBy { it.layer }
            return field
        }

    /** How far the cover of one's own is open (degrees). */
    private val cover = SpringAxis(COVER, .86f)
    val open: Float get() = cover.value.coerceIn(0f, 180f)

    /** Which colour the ink has now, and what is on its way over it. */
    var tint = BookTint(0, 0)
        private set
    val spills = ArrayList<BookSpill>()
    private val nightfall = SpringAxis(60f, 1f)
    val night: Float get() = nightfall.value

    val ruling = BookRuling()
    val space = BookSpace()
    val paper: BookPaper get() = wish?.paper ?: BookPaper(PaperTemplate.BLANK, 0f, PaperColors.WHITE)

    /** The room in the window. */
    var left = 0f
        private set
    var top = 0f
        private set
    var width = 0f
        private set
    var height = 0f
        private set
    var density = 1f
        private set

    /** What lies under the room, a keyboard above all. When that comes or goes everything on the page glides, and so do the edges of the room. */
    private var foot = 0f
    private val upper = SpringAxis(InkWell.ROOM_STIFFNESS, InkWell.ROOM_DAMPING)
    private val lower = SpringAxis(InkWell.ROOM_STIFFNESS, InkWell.ROOM_DAMPING)

    /** Where a notebook runs out above and below (px from the upper edge of the room). */
    val ceiling: Float get() = upper.value
    val floor: Float get() = height + lower.value

    private var wish: BookWish? = null
    private var spilt = 0

    /** A new picture is needed: read while drawing. */
    var frame by mutableIntStateOf(0)
        private set
    private var isAwake = false
    private val touched = Channel<Unit>(Channel.CONFLATED)

    fun wake() {
        isAwake = true
        touched.trySend(Unit)
    }

    suspend fun sleep() = touched.receive()

    /** The room it has in the window (px), and what is under that. The first time it is simply there. */
    fun room(left: Float, top: Float, width: Float, height: Float, density: Float, foot: Float) {
        if (width <= 0f || height <= 0f) return
        val glides = foot != this.foot
        this.foot = foot
        if (left == this.left && top == this.top && width == this.width && height == this.height && density == this.density) return
        val isFirst = this.width == 0f
        if (glides && !isFirst) {
            upper.value += this.top - top
            lower.value += this.top + this.height - top - height
        }
        this.left = left
        this.top = top
        this.width = width
        this.height = height
        this.density = density
        if (isFirst) {
            wish?.let { show(it, atOnce = true) }
        } else {
            aim(isNewPlace = false)
            wake()
        }
        frame++
    }

    /** It is to look like [to], [atOnce] or in a movement. */
    fun show(to: BookWish, atOnce: Boolean) {
        val from = wish
        if (to == from && !atOnce) return
        wish = to
        val isNew = from == null || width == 0f
        ink(to, from, isNew || atOnce)
        own.hand.write(to.name, isNew || atOnce)
        ruling.show(to.paper, isNew || atOnce)
        cover.target = if (to.place == WelcomePlace.PEN || to.place == WelcomePlace.PAPER) 180f else 0f
        if (width > 0f) {
            val hadPlace = from?.place
            bring(if (to.place >= WelcomePlace.NOTEBOOKS) to.others else emptyList())
            aim(isNewPlace = hadPlace != to.place)
            if (to.place != WelcomePlace.READY || hadPlace != to.place) onLaid(false)
        }
        if (isNew || atOnce) settle() else wake()
    }

    private fun ink(to: BookWish, from: BookWish?, atOnce: Boolean) {
        nightfall.target = if (to.isDark) 1f else 0f
        if (atOnce) {
            tint = to.ink
            spills.clear()
        } else if (from != null && !from.ink.isLike(to.ink)) {
            val at = DROPS[spilt++ % DROPS.size]
            spills += BookSpill(to.ink, at[0], at[1], spilt * 1.7f)
        } else if (spills.isEmpty()) tint = to.ink
    }

    /** Notebooks one has chosen come, and what is not among them any more goes. */
    private fun bring(titles: List<BookTitle>) {
        for (one in others) if (!one.isGoing && titles.none { it.id == one.id }) one.leave()
        titles.forEachIndexed { i, title ->
            var one = others.firstOrNull { it.id == title.id && !it.isGoing }
            if (one == null) {
                one = BookOne(title.id)
                one.isNew = true
                others += one
                one.put(BookPose(left + width * 1.05f, top + height * .95f, own.pose.scale, 26f, 12f), 0f)
            }
            one.cover = title.color
            one.hand.write(title.title, false)
        }
        // in the order in which they were chosen
        others.sortBy { one -> titles.indexOfFirst { it.id == one.id } }
    }

    private fun aim(isNewPlace: Boolean) {
        val wish = wish ?: return
        if (width == 0f) return
        val here = others.filter { !it.isGoing }
        val form = BookForm(width, height, density)
        val poses = form.lay(wish.place, here.size)
        val isInTurn = isNewPlace && wish.place == WelcomePlace.READY
        val pause = min(PAUSE, IN_ALL / max(here.size, 1))
        var new = 0
        poses.forEachIndexed { i, pose ->
            pose.x += left
            pose.y += top
            val one = if (i == 0) own else here[i - 1]
            // Among the others one's own lies in front, and the first chosen before the later ones; in rows each lies over those before it.
            val layer = if (wish.place == WelcomePlace.READY) ROWS + i else if (i == 0) FRONT else -i
            one.aim(pose, layer, if (isInTurn) FIRST + i * pause else if (one.isNew) COMES * new++ else if (isNewPlace) 0f else null)
            one.isNew = false
        }
        for (one in others) if (one.isGoing) {
            one.aim(BookPose(one.pose.x + width * .2f, one.pose.y + height * .5f, one.pose.scale * .9f, 18f, 12f), one.layer, 0f)
        }
    }

    /** [dt] s have passed. False when everything lies still. */
    fun advance(dt: Float): Boolean {
        if (width == 0f) return false
        var moves = isAwake
        isAwake = false
        if (own.advance(dt, height)) moves = true
        val all = others.iterator()
        while (all.hasNext()) {
            val one = all.next()
            if (one.advance(dt, height)) moves = true
            if (one.isGoing && one.here < .02f) all.remove()
        }
        if (upper.step(dt, .1f, 1f)) moves = true
        if (lower.step(dt, .1f, 1f)) moves = true
        if (cover.step(dt, .05f, .5f)) moves = true
        // It lands on the desk or on the pages, and nothing swings through them.
        if (cover.value > 180f || cover.value < 0f) {
            cover.value = cover.value.coerceIn(0f, 180f)
            cover.velocity *= -.18f
        }
        if (nightfall.step(dt, .004f, .04f)) moves = true
        if (ruling.advance(dt, isSeen = open > 0f)) moves = true
        val spilling = spills.iterator()
        while (spilling.hasNext()) {
            val spill = spilling.next()
            spill.time += dt
            moves = true
            if (spill.isOver) {
                tint = spill.tint
                // what had fallen before it is under it
                while (spills.first() !== spill) spills.removeAt(0)
                spills.removeAt(0)
                break
            }
        }
        if (dries > 0f) {
            dries -= dt / DRIES
            if (dries <= 0f) drying.clear()
            moves = true
        }
        laid()
        frame++
        return moves
    }

    /** Everything at its end. */
    fun settle() {
        own.settle()
        others.removeAll { it.isGoing }
        others.forEach(BookOne::settle)
        listOf(cover, nightfall, upper, lower).forEach { it.snapTo(it.target) }
        ruling.settle()
        spills.lastOrNull()?.let { tint = it.tint }
        spills.clear()
        drying.clear()
        dries = 0f
        laid()
        frame++
    }

    private fun laid() {
        if (width > 0f && wish?.place == WelcomePlace.READY && own.isThere && others.all { it.isThere }) onLaid(true)
    }

    // ---------------------------------------------------------------------------------------------
    // What one writes on the first page
    // ---------------------------------------------------------------------------------------------

    /** The lines of the signature, each as it was given and as it is drawn. */
    private val written = ArrayList<Pair<SignedLine, PenLine>>()

    /** The line under the pen. It is drawn by itself: [wet] counts its pictures. */
    var line: PenLine? = null
        private set
    var wet by mutableIntStateOf(0)
        private set

    /** Ink that dries away, and how much of it is left. */
    val drying = ArrayList<Path>()
    var dries = 0f
        private set

    private val toPage = Matrix()
    private val place = FloatArray(2)

    /** The point of the page (pt) that lies under ([x], [y]) (px of the window), or null beside the page. */
    fun onPage(x: Float, y: Float): FloatArray? {
        if (open < 150f) return null
        space.look(own.pose, 0f, 0f)
        space.lying(BookSize.BOARD + BookSize.PAGES, toPage)
        if (!toPage.invert(toPage)) return null
        place[0] = x
        place[1] = y
        toPage.mapPoints(place)
        return place.takeIf { it[0] in 0f..BookSize.PAGE_WIDTH && it[1] in 0f..BookSize.PAGE_HEIGHT }
    }

    fun begin(width: Float) {
        line = PenLine(width)
    }

    /** There are new points of the line; they are seen with the next picture. */
    fun ink() {
        wet++
    }

    /** The line is over: it stays as it is, as [signed], or is taken back. */
    fun end(signed: SignedLine?) {
        val done = line ?: return
        line = null
        if (signed != null) {
            done.finish()
            written += signed to done
        }
        wet++
        frame++
    }

    /** The signature is [lines]. What is not in it any more dries away. */
    fun signed(lines: List<SignedLine>, width: Float, atOnce: Boolean) {
        if (written.size == lines.size && written.indices.all { written[it].first === lines[it] }) return
        val gone = written.filter { old -> lines.none { it === old.first } }
        if (gone.isNotEmpty() && !atOnce && open > 0f) {
            drying.clear()
            gone.mapTo(drying) { it.second.whole }
            dries = 1f
        }
        val kept = written.toList()
        written.clear()
        lines.mapTo(written) { line -> kept.firstOrNull { it.first === line } ?: (line to PenLine.of(line, width)) }
        frame++
        wake()
    }

    /** The signature with a pen of this [width]. Made anew only when that has changed, and only when it is drawn. */
    fun signature(width: Float): List<Pair<SignedLine, PenLine>> {
        for (i in written.indices) if (written[i].second.width != width) written[i] = written[i].first to PenLine.of(written[i].first, width)
        return written
    }

    private companion object {
        /** The cover is heavy: it takes its time. */
        const val COVER = 46f

        /** s: before the first notebook lies down, between two of them, for all of them at most; and between two that come together. */
        const val FIRST = .12f
        const val PAUSE = .13f
        const val IN_ALL = 1.3f
        const val COMES = .05f

        /** The layers of the rows are over those of the group, and one's own is in front of that. */
        const val ROWS = 100
        const val FRONT = 1000
        const val DRIES = .5f

        /** Where drops fall on the cover, one after the other (pt). */
        val DROPS = arrayOf(floatArrayOf(410f, 470f), floatArrayOf(230f, 610f), floatArrayOf(440f, 690f), floatArrayOf(210f, 430f))
    }
}

/**
 * The colours of the notebooks one has chosen, as an index into [BnPalette], in their order: that of the subject, and for one's own
 * titles one that none of the notebooks before it has, first of all those that hardly any subject has: they are least likely to come
 * again beside it. Graphite is the last of all: in the library a notebook of that colour has none.
 */
internal fun coverColors(notebooks: List<FirstNotebook>): List<Int> {
    val used = ArrayList<Int>()
    for (notebook in notebooks) {
        used += notebook.subject?.color ?: run {
            val from = Math.floorMod(notebook.id.hashCode(), BnPalette.size)
            val free = (0 until BnPalette.size).map { (from + it * 3) % BnPalette.size }
                .sortedBy { tone -> if (tone == NEUTRAL_COLOR) Int.MAX_VALUE else Subject.entries.count { it.color == tone } }
            free.firstOrNull { it !in used } ?: free.first { it != used.lastOrNull() }
        }
    }
    return used
}

/** The colour of the cover of a notebook with the colour [index] of [BnPalette]. It is a thing, and no lamp: the same in light and dark. */
internal fun coverOf(index: Int): Int = BnPalette.tone(index, dark = false).accent.toArgb()

/** [ink] as it is written on this [paper]: on dark paper it is as light as it is dark on white. */
internal fun inkOn(paper: BookPaper, ink: BookTint): Int {
    if (!paper.isDark) return ink.light
    val hct = Hct.fromInt(ink.light)
    return Hct.from(hct.hue, min(hct.chroma, 44.0), 80.0).toInt()
}

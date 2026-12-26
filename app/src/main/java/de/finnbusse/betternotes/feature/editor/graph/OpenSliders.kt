package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.canvas.CanvasSprings
import de.finnbusse.betternotes.feature.editor.canvas.SpringAxis
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.feature.editor.render.InkGround
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** What of a slider a finger is on. */
internal enum class SliderPart { NAME, LINE }

/**
 * The sliders of a graph that is open: where they lie, how they come and go, and how one looks while a
 * finger has it. The session says what they stand for, the engine draws them, each in pt from its 0 mark
 * ([LetterPicture]); here they are put on the page. Main thread; belongs to the overlay.
 *
 * @param glides false where nothing takes its time
 * @param reach see [PlotOutlines.reach]
 */
internal class OpenSliders(
    private val session: GraphSession,
    private val canvas: PlotCanvas,
    private val isExact: Boolean,
    private val glides: () -> Boolean,
    private val reach: (term: String, from: Double, to: Double, out: DoubleArray) -> Boolean,
) {
    private class Number(var picture: NumberPicture) {
        val fade = Fade(1f)
        val painter = InkPainter()
    }

    private inner class View(var letter: PlotLetter) {
        val slider get() = session.sliders.firstOrNull { it.letter == letter.letter }
        var picture: LetterPicture? = null
        val presence = Fade(0f)

        /** Its 0 mark is drawn so far beside its place, and glides there (pt). */
        val wayX: SpringAxis = CanvasSprings.defaultSpatial()
        val wayY: SpringAxis = CanvasSprings.defaultSpatial()

        /** Knob and value while a finger has them; what they are drawn from lies at [lookAt] from the origin, however far the 0 mark goes. */
        var look: KnobLook? = null
        var lookAt = Offset.Zero
        var lookLine = letter.line

        /** The knob runs from 0 as this goes its way. */
        var run: TermGlide? = null
        val numbers = ArrayList<Number>()
        val fixed = InkPainter()
        val name = InkPainter()
        val knob = InkPainter()

        val isShown: Boolean get() = presence.value > 0f && picture != null
        val isGoing: Boolean get() = presence.target == 0f

        /** Where what the engine has drawn begins, in pt from the origin. */
        val x: Float get() = (if (look != null) lookAt.x else letter.x!! - (picture?.slider?.x?.toFloat() ?: 0f)) + wayX.value
        val y: Float get() = (if (look != null) lookAt.y else letter.y!!) + wayY.value

        /** Where the 0 mark is, in pt from there. */
        val beside: Float get() = if (look != null) letter.x!! - lookAt.x else 0f
        val tickPt: Float get() = CENTIMETRE * letter.stretchX.toFloat()

        /** What the knob stands at while it runs, and what is written of that: a tenth. */
        val running: Float get() = run?.let { it.progress * letter.value.parts } ?: letter.value.parts.toFloat()
        val said: Exact
            get() = if (run == null) letter.value else letter.line.step(slider?.isWhole == true).parts.let { Exact((running / it).roundToInt() * it) }
    }

    private val views = ArrayList<View>()
    private val four = DoubleArray(4)
    private val box = RectF()

    /** Where the origin of the axes is on the page. */
    private var originX = 0f
    private var originY = 0f

    /** The letter whose knob a finger has, or whose value. */
    private var held: View? = null

    /** The letters it holds or has held a moment ago: the pictures of these have to come with the frame. */
    val isLarge: Boolean get() = views.any { it.look != null }

    // ----------------------------------------------------------------------------- places

    /** The part of the page a slider takes, with its 0 mark at ([x], [y]) on the page. */
    private fun boxOf(letter: PlotLetter, x: Float, y: Float): Rect {
        val b = SliderSpots.box(letter.line)
        val sx = letter.stretchX.toFloat()
        val sy = letter.stretchY.toFloat()
        return Rect(x + b.left * sx, y + b.top * sy, x + b.right * sx, y + b.bottom * sy)
    }

    /** The boxes of the sliders on the page but that of [letter]. */
    fun boxes(but: Char? = null): List<Rect> = views.filter { !it.isGoing && it.letter.letter != but }.map { v -> boxOf(v.letter, originX + v.letter.x!!, originY + v.letter.y!!) }

    /** Every slider of the session that has no place yet gets one beside [area]. Before the graph is drawn. */
    fun placeNew(area: PlotArea) {
        var others: ArrayList<Rect>? = null
        for (s in session.sliders) {
            if (s.place != null) continue
            val taken = others ?: ArrayList(session.sliders.filter { it.place != null }.map { o -> SliderSpots.box(o.line, session.originX + o.place!!.x, session.originY + o.place!!.y) }).also { others = it }
            val at = SliderSpots.find(s.line, session.originX, session.originY, area, taken, canvas.sliderPage, canvas.isNarrow)
            session.placeSlider(s.letter, at.x - session.originX, at.y - session.originY)
            taken += SliderSpots.box(s.line, at.x, at.y)
        }
    }

    /**
     * The axes have been pulled to [area], or all of it has been moved: a slider that is in the way now, or
     * no longer on the page, finds another place. One that was put somewhere by hand stays, as long as it is
     * on the page.
     */
    fun makeWay(area: PlotArea) {
        val page = canvas.sliderPage
        for (v in views) {
            if (v.isGoing) continue
            val x = originX + v.letter.x!!
            val y = originY + v.letter.y!!
            val isAway = !page.holds(boxOf(v.letter, x, y))
            if (!isAway && (v.slider?.place?.isByHand == true || !SliderSpots.isInTheWay(v.letter.line, x, y, area))) continue
            val at = SliderSpots.find(v.letter.line, originX, originY, area, boxes(but = v.letter.letter), page, canvas.isNarrow)
            session.placeSlider(v.letter.letter, at.x - originX, at.y - originY)
        }
    }

    /** Whether the line of [letter] may go from tick [from] to tick [to], counted from its 0 mark; for a knob in the hand from the one it had when it was taken. */
    fun hasRoom(letter: Char, from: Int, to: Int): Boolean {
        val v = views.firstOrNull { it.letter.letter == letter } ?: return false
        val isHeld = v === held && v.look != null
        val at = if (isHeld) v.lookAt else Offset(v.letter.x!!, v.letter.y!!)
        val now = if (isHeld) v.lookLine else v.letter.line
        val sx = v.letter.stretchX.toFloat()
        val sy = v.letter.stretchY.toFloat()
        fun small(r: Rect) = Rect(r.left / sx, r.top / sy, r.right / sx, r.bottom / sy)
        val p = canvas.sliderPage
        // a slider that was stretched is looked at as if everything else had been shrunk
        val page = if (sx == 1f && sy == 1f) p else SliderPage(p.width / sx, p.height / sy, p.grid) { p.ink.under(Rect(it.left * sx, it.top * sy, it.right * sx, it.bottom * sy)) }
        val a = area ?: return false
        return SliderSpots.hasRoom(
            now, now.copy(from = from, to = to), (originX + at.x) / sx, (originY + at.y) / sy,
            PlotArea(a.left / sx, a.top / sy, a.right / sx, a.bottom / sy), boxes(but = letter).map(::small), page,
        )
    }

    private var area: PlotArea? = null

    // ----------------------------------------------------------------------------- showing

    /**
     * From now on they are those of [sheet]. The knob of a new one runs from 0 to its value when a curve goes the
     * same way at the same time, which [glide] knows: then one sees that the two belong together.
     */
    fun show(sheet: PlotSheet, glide: PlotGlide) {
        area = sheet.area
        val oldX = originX
        val oldY = originY
        originX = sheet.originX
        originY = sheet.originY
        val seen = sheet.letters.filter { it.x != null && !it.isAway }
        for (v in views) {
            v.run = null
            if (seen.none { it.letter == v.letter.letter } && !v.isGoing) {
                v.presence.to(0f, glides(), fast = true)
                v.look = null
                if (held === v) held = null
            }
        }
        for (l in seen) {
            var v = views.firstOrNull { it.letter.letter == l.letter }
            val isNew = v == null || v.isGoing
            if (v == null) {
                v = View(l)
                views += v
            } else if (!isNew && v.look == null && (v.letter.x != l.x || v.letter.y != l.y) && v !== held && glides()) {
                v.wayX.value += oldX + v.letter.x!! - originX - l.x!!
                v.wayY.value += oldY + v.letter.y!! - originY - l.y!!
            }
            v.letter = l
            if (isNew) {
                v.presence.to(1f, glide = false)
                v.run = runOf(l, sheet, glide)
            }
        }
    }

    /** The graph has been moved as a whole, and its sliders with it. */
    fun moved() {
        originX = session.originX
        originY = session.originY
    }

    /** The curve whose way the knob of the new [letter] goes along with; null when none shows that they belong together. */
    private fun runOf(letter: PlotLetter, sheet: PlotSheet, glide: PlotGlide): TermGlide? {
        if (letter.value.parts == 0) return null
        for (c in sheet.curves) {
            if (c.kind != CurveKind.FUNCTION || PlotTerms.values(c.term).none { it[0] == letter.letter }) continue
            val way = glide.wayOf(c.line.function) ?: continue
            val (old, new) = way.bends ?: continue
            val at0 = c.term.replace("${letter.letter}=${letter.value.term}|", "${letter.letter}=0|")
            if (areApart(old, new, sheet) && areApart(at0, c.term, sheet)) return way
        }
        return null
    }

    /** Whether one could see a difference between the curves of two terms. */
    private fun areApart(one: String, other: String, sheet: PlotSheet): Boolean {
        val term = "(${PlotTerms.filled(one)})-(${PlotTerms.filled(other)})"
        if (!reach(term, sheet.range.left * sheet.unitX.value, sheet.range.right * sheet.unitX.value, four)) return true
        val pt = maxOf(abs(four[0]), abs(four[1])) / sheet.unitY.value * sheet.tickY
        return pt >= SEEN_PT
    }

    /** What the engine has to draw of them now. */
    fun frames(): List<LetterFrame> = views.filter { !it.isGoing }.map { LetterFrame(if (it.run == null) it.letter else it.letter.copy(value = it.said), it.beside.toDouble()) }

    /** The engine has drawn them. */
    fun take(pictures: List<LetterPicture>) {
        for (p in pictures) {
            val v = views.firstOrNull { it.letter.letter == p.letter.letter } ?: continue
            v.picture = p
            v.numbers.removeAll { n -> p.sliders.numbers.none { it.place == n.picture.place } }
            for (n in p.sliders.numbers) v.numbers.firstOrNull { it.picture.place == n.place }?.let { it.picture = n } ?: v.numbers.add(Number(n))
            v.look?.show(p.name, p.sliders)
        }
    }

    /** Goes on by [dt] seconds; true while something moves. [onSmall]: a picture without a large knob is needed. */
    fun step(dt: Float, onSmall: () -> Unit): Boolean {
        var moves = false
        val scale = canvas.scale
        for (i in views.indices) {
            val v = views[i]
            if (v.presence.step(dt)) moves = true
            if (v.run?.isResting == true) v.run = null else if (v.run != null) moves = true
            if (goOn(v.wayX, dt) or goOn(v.wayY, dt)) moves = true
            val look = v.look
            if (look != null) {
                if (look.step(dt, scale)) moves = true
                if (look.isGone && v !== held) {
                    v.look = null
                    onSmall()
                }
            }
        }
        for (i in views.indices) if (giveWay(views[i], dt, scale)) moves = true
        views.removeAll { it.isGoing && it.presence.isResting }
        return moves
    }

    private fun goOn(way: SpringAxis, dt: Float) = (way.value != 0f || way.velocity != 0f) && way.step(dt, REST_PT, REST_PT * 10)

    /** Numbers of a slider fade where the large knob of another one, or its value, would touch them. */
    private fun giveWay(v: View, dt: Float, scale: Float): Boolean {
        if (!v.isShown) return false
        var moves = false
        for (i in v.numbers.indices) {
            val n = v.numbers[i]
            var isNear = false
            for (k in views.indices) {
                val other = views[k]
                val look = other.look ?: continue
                if (other === v || !look.isLarge || look.isFading) continue
                box.set(n.picture.area)
                box.offset(v.x - other.x, v.y - other.y)
                if (look.isNear(box, scale)) isNear = true
            }
            n.fade.to(if (isNear) 0f else 1f, glides(), fast = true)
            if (n.fade.step(dt)) moves = true
        }
        return moves
    }

    /** Draws lines, numbers, knobs and names on [canvas], which is in pt of the page; [alpha] of all that. */
    fun draw(canvas: Canvas, ground: InkGround, alpha: Float) {
        for (i in views.indices) {
            val v = views[i]
            val p = v.picture ?: continue
            if (!v.isShown) continue
            val a = alpha * v.presence.value
            val x = originX + v.x
            val y = originY + v.y
            canvas.save()
            canvas.translate(x, y)
            v.fixed.draw(canvas, p.sliders.fixed, ground, isExact, a, x, y)
            for (k in v.numbers.indices) {
                val n = v.numbers[k]
                n.painter.draw(canvas, n.picture.ink, ground, isExact, a * n.fade.value * (v.look?.presenceOf(n.picture.place) ?: 1f), x, y)
            }
            if (v.look?.isFading != false) {
                if (p.hasName) v.name.draw(canvas, p.name.ink, ground, isExact, a, x, y)
                if (p.hasKnob) {
                    // while it runs it is between the tenths that are written
                    val beside = (v.running - p.letter.value.parts) / v.letter.line.tick.parts * v.tickPt
                    canvas.translate(beside, 0f)
                    v.knob.draw(canvas, p.name.knob, ground, isExact, a, x, y)
                }
            }
            canvas.restore()
        }
    }

    /** Draws knobs and values that a finger has, on [canvas] in px and above everything else. */
    fun drawLarge(canvas: Canvas, ground: InkGround) {
        for (i in views.indices) {
            val v = views[i]
            val look = v.look ?: continue
            val x = originX + v.x
            val y = originY + v.y
            look.draw(canvas, ground, this.canvas.scale, this.canvas.screenX(x), this.canvas.screenY(y), overInk = false, x, y)
        }
    }

    /** All that they take on the page. */
    fun addTo(area: RectF) {
        for (v in views) {
            val b = boxOf(v.letter, originX + v.letter.x!!, originY + v.letter.y!!)
            area.union(b.left, b.top, b.right, b.bottom)
        }
    }

    // ---------------------------------------------------------------------------- touching

    /** The letter of the nearest knob within [reach] px of ([x], [y]), and how far that is: into [out]. Null when there is none. */
    fun knobAt(x: Float, y: Float, reach: Float, out: FloatArray): Char? {
        var best = reach
        var found: Char? = null
        for (v in views) {
            val at = knobOf(v) ?: continue
            val way = hypot(at.x - x, at.y - y)
            if (way <= best) {
                best = way
                found = v.letter.letter
            }
        }
        out[0] = best
        return found
    }

    /** The middle of a knob that is there, on the screen. */
    private fun knobOf(v: View): Offset? {
        val p = v.picture ?: return null
        if (v.isGoing || !p.hasKnob) return null
        val tick = v.letter.value.parts.toFloat() / v.letter.line.tick.parts
        return Offset(canvas.screenX(originX + v.letter.x!! + v.wayX.value + tick * v.tickPt), canvas.screenY(originY + v.letter.y!! + v.wayY.value))
    }

    /** The middle of the knob of [letter] on the screen; null when it has none. */
    fun knob(letter: Char): Offset? = views.firstOrNull { it.letter.letter == letter }?.let(::knobOf)

    /** The slider within [reach] px of ([x], [y]), and what of it is there. */
    fun partAt(x: Float, y: Float, reach: Float): Pair<Char, SliderPart>? {
        val px = canvas.pageX(x)
        val py = canvas.pageY(y)
        val around = reach / canvas.scale
        var best: View? = null
        var least = Float.MAX_VALUE
        for (v in views) {
            if (v.isGoing) continue
            val b = boxOf(v.letter, originX + v.letter.x!!, originY + v.letter.y!!)
            val away = hypot((b.left - px).coerceAtLeast(px - b.right).coerceAtLeast(0f), (b.top - py).coerceAtLeast(py - b.bottom).coerceAtLeast(0f))
            if (away > around) continue
            // between two of them their lines decide
            val from = abs(py - originY - v.letter.y!!) + away
            if (from < least) {
                least = from
                best = v
            }
        }
        val v = best ?: return null
        val n = v.picture?.takeIf { it.hasName }?.name?.ink?.bounds
        val isName = n != null && px in originX + v.x + n.left - around..originX + v.x + n.right + around && py < originY + v.y - NAME_FROM_PT * v.letter.stretchY.toFloat()
        return v.letter.letter to if (isName) SliderPart.NAME else SliderPart.LINE
    }

    /** A finger takes the knob of [letter]: it grows, and the session follows it from here. False when it cannot be taken. */
    fun grab(letter: Char, ms: Long): Boolean {
        val v = views.firstOrNull { it.letter.letter == letter } ?: return false
        val p = v.picture ?: return false
        v.run = null
        // where it was going it is at once: the finger has it there
        v.wayX.snapTo(0f)
        v.wayY.snapTo(0f)
        val before = v.look
        val l = v.letter
        val look = KnobLook(
            SliderInk(l.argb, "", l.letter, l.line, 0.0, 0.0, l.stretchX, l.stretchY), if (p.hasName) RectF(p.name.ink.bounds) else null, p.hasKnob, isExact, canvas.density, before, glides,
        )
        // what was drawn for the pull before is counted from another place
        if (p.slider.x == 0.0) look.show(p.name, p.sliders)
        look.put(l.value.parts.toFloat() / l.line.tick.parts)
        look.isLarge = true
        v.look = look
        v.lookAt = Offset(l.x!!, l.y!!)
        v.lookLine = l.line
        held = v
        if (session.grabKnob(letter, v.tickPt * canvas.scale / canvas.density, ms)) return true
        held = null
        v.look = null
        return false
    }

    /** The knob stands where the session has it. [byHand]: how far the finger has gone since the last time, in px. */
    fun follow(byHand: Float) {
        val v = held ?: return
        val look = v.look ?: return
        val s = v.slider ?: return
        look.moveTo(v.beside / v.tickPt + s.shown.parts.toFloat() / s.line.tick.parts, byHand / (v.tickPt * canvas.scale))
    }

    /** The finger is gone. The knob stays large until [shrink]; at once small when the pull was [dropped]. */
    fun letGo(dropped: Boolean) {
        val v = held ?: return
        follow(0f)
        held = null
        if (dropped) v.look?.isLarge = false
    }

    /** What is large and in no hand becomes ink again. */
    fun shrink() {
        for (v in views) if (v !== held) v.look?.fade()
    }

    /** The slider of [letter] is carried by a finger: it is drawn where it is put, and glides nowhere. Where its 0 mark is on the page. */
    fun carry(letter: Char): Offset? {
        val v = views.firstOrNull { it.letter.letter == letter } ?: return null
        v.look = null
        v.run = null
        v.wayX.snapTo(0f)
        v.wayY.snapTo(0f)
        held = v
        return Offset(originX + v.letter.x!!, originY + v.letter.y!!)
    }

    /**
     * Puts the slider of [letter] with its 0 mark to ([x], [y]) on the page, where it falls onto printed lines and below
     * the others, and never off the page.
     *
     * @return what it has fallen onto; NaN where that is nothing
     */
    fun put(letter: Char, x: Float, y: Float): Offset {
        val v = views.firstOrNull { it.letter.letter == letter } ?: return Offset(Float.NaN, Float.NaN)
        val page = canvas.sliderPage
        val b = boxOf(v.letter, 0f, 0f)
        fun inside(at: Float, low: Float, high: Float, size: Float) = if (size <= 0f || low + high > size) at else at.coerceIn(low, size - high)
        val inX = inside(x, SliderPage.EDGE - b.left, SliderPage.EDGE + b.right, page.width)
        val inY = inside(y, SliderPage.EDGE - b.top, SliderPage.EDGE + b.bottom, page.height)
        val at = SliderSpots.caught(v.letter.line, inX, inY, boxes(but = letter), page.grid, CATCH_DP * canvas.density / canvas.scale)
        val isInside = page.holds(boxOf(v.letter, at.x, at.y))
        val to = if (isInside) at else Offset(inX, inY)
        session.placeSlider(letter, to.x - originX, to.y - originY, isByHand = true)
        return Offset(if (isInside && at.x != inX) at.x else Float.NaN, if (isInside && at.y != inY) at.y else Float.NaN)
    }

    private companion object {
        /** A slider that is carried falls into place so near to it. */
        const val CATCH_DP = 8f

        /** Everything of a slider that is higher above its line than this is its name. */
        const val NAME_FROM_PT = 6f

        /** Curves nearer to each other than this look the same. */
        const val SEEN_PT = 0.5f
        const val REST_PT = 0.02f
    }
}

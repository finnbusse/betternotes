package de.finnbusse.betternotes.feature.news.stage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** What a layer is. When one film follows another, layers that are the same thing in both go from place to place. */
internal enum class Role { PAGE, PAGE_2, PAGE_3, BAR, TOOLS, CARD, CARD_2, CARD_3, CARD_4, CARD_5, CARD_6, CHIP, CHIP_2, FINGER, FINGER_2, PEN }

/** A sheet of paper on the stage, in pt: 20 x 29 cm, so that a line of squared paper goes through its middle both ways. */
internal object Sheet {
    const val CM = 72f / 2.54f

    /** One square of squared paper. */
    const val SQUARE = CM / 2f
    const val WIDTH = 40 * SQUARE
    const val HEIGHT = 58 * SQUARE

    /** So far writing lies nearer to the middle of an open notebook than to the middle of its page. */
    const val ASIDE = 6 * SQUARE

    /** Where writing stands on the ruled line number [n], counted from one a little above the middle of the page. */
    fun line(n: Int): Float = PaperTemplate.RULED.defaultSpacing.let { PaperGeometry.ruledTop(it) + (n + 4) * it } - HEIGHT / 2f
}

/**
 * What a film draws with: layers that float over one another, from the lowest to the highest, and a [camera] that looks at them.
 * Lengths are points of a page ([Sheet]). A film says for the time it is given where everything is, and nothing else: what is on its
 * way from the film before, or back to the beginning, is moved by the [Show].
 */
internal class StageScope(private val pictures: Pictures) {
    val colors: StageColors get() = pictures.colors

    /** The colours of every film: `mood.ink` is the coloured ink. */
    val mood: Light get() = colors.light

    private val space = Space()
    private val pencil = Pencil(pictures, space)
    private val painter = PaperPainter()
    private var canvas: Canvas? = null
    private val matrix = Matrix()
    private val pose = Pose()
    private val view = View()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f }
    private val image = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val soft = Paint(Paint.FILTER_BITMAP_FLAG)
    private val lamp = Paint(Paint.DITHER_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val lampPlace = Matrix()

    /**
     * The shade of the film round the light of the lamp. No gradient that a film draws on the screen has more than three colours, from 0 to
     * 1: for more pieces than two Android looks each pixel up in a table, and there are drawing programs that read beside it where the
     * gradient has ended. The one of the Android 15 emulator is ended by that.
     */
    private val evening = pictures.colors.light.let { light ->
        fun a(color: Int, alpha: Float) = color and 0xFFFFFF or ((255 * alpha).toInt() shl 24)
        RadialGradient(0f, 0f, 1f, intArrayOf(a(light.dusk, 0f), a(light.dusk, .07f), a(light.night, .64f)), floatArrayOf(0f, .42f, 1f), Shader.TileMode.CLAMP)
    }
    private val rulings = Rulings()

    /** The ruling is clear below the lamp and gets lost in the evening. */
    private val ruled = pictures.colors.light.ruling.let { RadialGradient(0f, 0f, 1f, intArrayOf(it, it, it and 0xFFFFFF or (0x5A shl 24)), floatArrayOf(0f, .30f, 1f), Shader.TileMode.CLAMP) }

    // ---- what the show asks for
    /** Only the layer with this number is drawn; ALL for all of them, NONE to look where they are. */
    private var only = ALL
    private var frame: Frame? = null
    private var number = 0
    private var overPose: Pose? = null
    private var pictureFade = 1f
    private var blockFade = 1f
    private var lampFade = 1f
    private var wander = 0f
    private var width = 0f
    private var height = 0f
    private var unit = 1f

    /** Sheets and cards drawn so far, on which what floats above them throws its shadow. */
    private class Ground {
        val pose = Pose()
        val outline = Path()
        var alpha = 1f
    }

    private val grounds = Array(MOST_GROUNDS) { Ground() }
    private var groundCount = 0

    internal fun open(canvas: Canvas, width: Float, height: Float, unit: Float, wander: Float) {
        this.canvas = canvas
        this.width = width
        this.height = height
        this.unit = unit
        this.wander = wander
        groundCount = 0
    }

    /** The film as it is at one moment, on the stage or, with [into], only where its layers are. */
    internal fun play(film: StageScope.(Float) -> Unit, t: Float, only: Int = ALL, over: Pose? = null, look: View? = null, pictureFade: Float = 1f, blockFade: Float = 1f, lampFade: Float = pictureFade, into: Frame? = null) {
        this.only = only
        this.frame = into
        this.overPose = over
        this.pictureFade = pictureFade
        this.blockFade = blockFade
        this.lampFade = lampFade
        fixed = look
        number = 0
        into?.count = 0
        film(t)
        this.frame = null
    }

    /** Where the camera is instead of where the film wants it, on the way from one film to the next. */
    private var fixed: View? = null

    // ------------------------------------------------------------------ camera

    /** Where the camera is at [t]: it goes from shot to shot. Comes first in a film. */
    fun camera(t: Float, shots: Array<Shot>) {
        val first = shots[0]
        view.set(first.x, first.y, first.z, first.zoom, first.tilt, first.turn)
        for (i in 1 until shots.size) {
            val a = shots[i - 1]
            val b = shots[i]
            val s = part(t, b.at, b.at + b.over)
            if (s <= 0f) continue
            val u = s * s * s * (s * (s * 6f - 15f) + 10f)
            view.x += (b.x - a.x) * u
            view.y += (b.y - a.y) * u
            view.z += (b.z - a.z) * u
            view.zoom += (b.zoom - a.zoom) * u
            view.tilt += (b.tilt - a.tilt) * u
            view.turn += (b.turn - a.turn) * u
        }
        frame?.view?.set(view)
        fixed?.let { view.set(it) }
        look()
    }

    /** One place for the whole film; the camera still breathes a little. */
    fun camera(shot: Shot) {
        view.set(shot.x, shot.y, shot.z, shot.zoom, shot.tilt, shot.turn)
        frame?.view?.set(view)
        fixed?.let { view.set(it) }
        look()
    }

    private fun look() {
        view.turn += 1.3f * sin(wander * .42f)
        view.tilt += .9f * sin(wander * .31f + 1f)
        space.look(view, width / 2f, height * MIDDLE, unit)
    }

    // ------------------------------------------------------------------ layers

    /**
     * A sheet of real paper, lying at ([x], [y]) in the height [z]. [on] draws on it. [under] sheets lie below it, as in a notebook.
     */
    inline fun sheet(
        paper: PaperTemplate = PaperTemplate.RULED, x: Float = 0f, y: Float = 0f, z: Float = 0f, scale: Float = 1f, turn: Float = 0f,
        alpha: Float = 1f, tone: Int = PaperColors.WHITE, spacing: Float = paper.defaultSpacing, under: Int = 2, role: Role = Role.PAGE,
        on: Pencil.() -> Unit = {},
    ) {
        val pencil = beginSheet(role, paper, tone, spacing, under, x, y, z, scale, turn, alpha) ?: return
        pencil.on()
        endSheet()
    }

    /** Something floating: a bar, a card, a chip. [on] draws on it what changes. */
    inline fun layer(
        role: Role, picture: Picture, x: Float = 0f, y: Float = 0f, z: Float = 30f, scale: Float = 1f, turn: Float = 0f, alpha: Float = 1f,
        on: Pencil.() -> Unit = {},
    ) {
        val pencil = beginLayer(role, picture, x, y, z, scale, turn, alpha) ?: return
        pencil.on()
        endLayer()
    }

    /** Notes where this layer is and says whether it is to be drawn now; its place is in [pose] then. */
    private fun enter(role: Role, x: Float, y: Float, z: Float, scale: Float, turn: Float, alpha: Float, picture: Any?, kind: Int = 0): Boolean {
        val i = number++
        frame?.let {
            it.put(role, x, y, z, scale, turn, alpha, picture, kind)
            return false
        }
        if (only != ALL && only != i || alpha <= 0f) return false
        pose.set(x, y, z, scale, turn)
        overPose?.let { pose.set(it) }
        return true
    }

    private var alphaNow = 1f
    private val hidden = Path()

    /** What of the present sheet is on the stage, and what [sees] works with. */
    private val paperSeen = RectF()
    private val seen = RectF()
    private val cut = Rect()
    private val back = Matrix()
    private val place = Matrix()
    private val corners = FloatArray(8)
    private val nine = FloatArray(9)

    /** What the first sheet of [frame] hides of the air behind it, or null when that shines through. Nobody needs to paint there. */
    internal fun hiddenBySheet(frame: Frame): Path? {
        for (i in 0 until frame.count) {
            if (frame.pictures[i] !is PaperTemplate || frame.alphas[i] < .99f) continue
            view.set(frame.view)
            look()
            pose.set(frame.poses[i])
            outline(hidden, Sheet.WIDTH - INSIDE, Sheet.HEIGHT - INSIDE, 0f)
            return hidden
        }
        return null
    }

    internal fun beginSheet(
        role: Role, paper: PaperTemplate, tone: Int, spacing: Float, under: Int, x: Float, y: Float, z: Float, scale: Float, turn: Float, alpha: Float,
    ): Pencil? {
        if (!enter(role, x, y, z, scale, turn, alpha, paper, 31 * tone + spacing.toRawBits())) return null
        val canvas = canvas!!
        alphaNow = alpha
        val a = alpha * pictureFade
        val w = Sheet.WIDTH / 2f
        val h = Sheet.HEIGHT / 2f
        // beside the stage, with all its shadow
        space.lying(pose, 0f, matrix)
        if (!sees(matrix, Sheet.WIDTH, Sheet.HEIGHT, SHADOW)) return null
        // or only its shadow is there
        val isThere = sees(matrix, Sheet.WIDTH, Sheet.HEIGHT)
        paperSeen.set(seen)
        val part = paperSeen
        if (a > 0f) {
            shadows(sheetShape, a * 1.25f)
            // the deep ground far below, only where it is seen
            canvas.save()
            if (a > .99f && isThere) {
                outline(hidden, Sheet.WIDTH - INSIDE, Sheet.HEIGHT - INSIDE, 0f)
                canvas.clipOutPath(hidden)
            }
            canvas.save()
            for (j in 0 until groundCount) canvas.clipOutPath(grounds[j].outline)
            deepShadow(.55f * a)
            canvas.restore()
            for (j in 0 until groundCount) {
                if (grounds[j].alpha > .99f) continue
                canvas.save()
                canvas.clipPath(grounds[j].outline)
                for (k in 0 until groundCount) if (k != j && grounds[k].alpha > .99f) canvas.clipOutPath(grounds[k].outline)
                deepShadow(.55f * a * (1f - grounds[j].alpha))
                canvas.restore()
            }
            canvas.restore()
        }
        if (!isThere) return null
        if (a > 0f) {
            if (a < 1f) canvas.saveLayerAlpha(0f, 0f, width, height, (255 * a).toInt()) else canvas.save()
            for (i in under downTo 1) {
                canvas.save()
                space.plane(pose.x + 1.5f * i, pose.y + 2.4f * i, pose.z - 3.6f * i, cosOf(pose) * pose.scale, sinOf(pose) * pose.scale, 0f, -sinOf(pose) * pose.scale, cosOf(pose) * pose.scale, 0f, matrix)
                canvas.concat(matrix)
                fill.color = between(tone, mood.dusk, .20f + .12f * i)
                canvas.drawRect(part, fill)
                canvas.restore()
            }
            canvas.save()
            space.lying(pose, 0f, matrix)
            canvas.concat(matrix)
            fill.color = tone
            canvas.drawRect(part, fill)
            canvas.translate(-w, -h)
            val dark = PaperColors.isDark(tone)
            if (!dark) {
                placeLamp()
                lampPlace.postTranslate(w, h)
                ruled.setLocalMatrix(lampPlace)
            }
            if (!rulings.draw(canvas, paper, spacing, part, if (dark) -0x1 else mood.ruling, if (dark) null else ruled)) {
                painter.draw(canvas, paper, spacing, tone, 2 * w, 2 * h, part.left + w, part.top + h, part.right + w, part.bottom + h, unit * view.zoom * pose.scale, drawPaper = false, adaptive = false)
            }
            edge.color = between(tone, -0x1, .7f)
            canvas.drawRect(part.left + w + .6f, part.top + h + .6f, part.right + w - .6f, part.bottom + h - .6f, edge)
            canvas.restore()
            canvas.restore()
        }
        stand(Sheet.WIDTH, Sheet.HEIGHT, 0f, a)
        pencil.begin(canvas, pose, INK, alpha * blockFade)
        return pencil
    }

    /** The ruling of [paper] on the present sheet, a blank one, from [top] to [bottom]: so one paper gives way to another. */
    fun Pencil.ruling(paper: PaperTemplate, top: Float = -Sheet.HEIGHT / 2f, bottom: Float = Sheet.HEIGHT / 2f) {
        if (bottom <= top) return
        val canvas = this@StageScope.canvas!!
        canvas.save()
        canvas.clipRect(-Sheet.WIDTH / 2f, top, Sheet.WIDTH / 2f, bottom)
        canvas.translate(-Sheet.WIDTH / 2f, -Sheet.HEIGHT / 2f)
        rulings.draw(canvas, paper, paper.defaultSpacing, paperSeen, mood.ruling, ruled, alphaNow * blockFade)
        canvas.restore()
    }

    /** The evening falls over the present layer, [width] x [height] with round corners, as it does over a sheet. */
    fun Pencil.evening(width: Float, height: Float, corner: Float, much: Float = 1f) {
        if (much <= 0f) return
        placeLamp()
        evening.setLocalMatrix(lampPlace)
        lamp.shader = evening
        lamp.alpha = (255 * (much * fade).coerceIn(0f, 1f)).toInt()
        canvas!!.drawRoundRect(-width / 2f, -height / 2f, width / 2f, height / 2f, corner, corner, lamp)
    }

    internal fun endSheet() {
        pencil.end()
        val a = alphaNow * lampFade
        if (a <= 0f) return
        // The lamp goes with the camera: near it the paper is bright, away from it the shade of the film falls over it.
        val canvas = canvas!!
        canvas.save()
        space.lying(pose, 0f, matrix)
        canvas.concat(matrix)
        placeLamp()
        evening.setLocalMatrix(lampPlace)
        lamp.shader = evening
        lamp.alpha = (255 * a).toInt()
        // a little over the edge, or the smooth edge of the paper shines through
        canvas.drawRect(paperSeen.left - .5f, paperSeen.top - .5f, paperSeen.right + .5f, paperSeen.bottom + .5f, lamp)
        canvas.restore()
    }

    /** Where the lamp is over the present layer. */
    private fun placeLamp() {
        val s = LAMP / view.zoom / pose.scale
        lampPlace.setScale(s, s)
        lampPlace.postTranslate((view.x - pose.x - 30f + 16f * sin(wander * .5f)) / pose.scale, (view.y - pose.y - 26f + 12f * cos(wander * .4f)) / pose.scale)
    }

    private fun deepShadow(alpha: Float) = shadowAt(sheetShape, pictures[sheetShape], pose.x + 40f, pose.y + 62f, pose.z - DEEP, 3, alpha)

    /** From here on this layer catches the shadows of what comes above it. */
    private fun stand(width: Float, height: Float, corner: Float, alpha: Float) {
        if (groundCount == MOST_GROUNDS) return
        val g = grounds[groundCount]
        g.pose.set(pose)
        g.alpha = alpha
        outline(g.outline, width, height, corner)
        // what is beside the stage hides nothing
        if (!g.outline.isEmpty) groundCount++
    }

    /** The edge of the present layer as it is seen on the stage. */
    private fun outline(path: Path, width: Float, height: Float, corner: Float) {
        path.rewind()
        if (corner == 0f) {
            space.lying(pose, 0f, place)
            if (!sees(place, width, height)) return
            corner(path, seen.left, seen.top, true)
            corner(path, seen.right, seen.top)
            corner(path, seen.right, seen.bottom)
            corner(path, seen.left, seen.bottom)
            return path.close()
        }
        val w = width / 2f
        val h = height / 2f
        val r = min(corner, min(w, h))
        onStage(-w + r, -h)
        path.moveTo(space.px, space.py)
        side(path, w - r, -h, w, -h, w, -h + r)
        side(path, w, h - r, w, h, w - r, h)
        side(path, -w + r, h, -w, h, -w, h - r)
        side(path, -w, -h + r, -w, -h, -w + r, -h)
        path.close()
    }

    private fun corner(path: Path, x: Float, y: Float, first: Boolean = false) {
        onStage(x, y)
        if (first) path.moveTo(space.px, space.py) else path.lineTo(space.px, space.py)
    }

    /**
     * Which part of something [width] x [height] round the middle of [plane] is on the stage, with [spare] round it, into [seen]; false when
     * nothing is. What lies far beside the stage may come so near the camera that it would be endless; it is not drawn.
     */
    private fun sees(plane: Matrix, width: Float, height: Float, spare: Float = SPARE): Boolean {
        seen.set(-width / 2f, -height / 2f, width / 2f, height / 2f)
        if (!plane.invert(back)) return true
        val at = corners
        // the horizon is on the stage: there is no end to what is seen
        back.getValues(nine)
        val right = nine[Matrix.MPERSP_0] * this.width
        val down = nine[Matrix.MPERSP_1] * this.height
        val near = nine[Matrix.MPERSP_2]
        if (near * (near + right) <= 0f || near * (near + down) <= 0f || near * (near + right + down) <= 0f) return true
        at.fill(0f)
        at[2] = this.width
        at[4] = this.width
        at[5] = this.height
        at[7] = this.height
        back.mapPoints(at)
        return seen.intersect(
            min(min(at[0], at[2]), min(at[4], at[6])) - spare, min(min(at[1], at[3]), min(at[5], at[7])) - spare,
            max(max(at[0], at[2]), max(at[4], at[6])) + spare, max(max(at[1], at[3]), max(at[5], at[7])) + spare,
        )
    }

    /** One side of a layer to ([x], [y]), and round the corner ([cx], [cy]) to ([x2], [y2]). */
    private fun side(path: Path, x: Float, y: Float, cx: Float, cy: Float, x2: Float, y2: Float) {
        onStage(x, y)
        path.lineTo(space.px, space.py)
        if (x == x2 && y == y2) return
        onStage(cx, cy)
        val px = space.px
        val py = space.py
        onStage(x2, y2)
        path.quadTo(px, py, space.px, space.py)
    }

    /** Where a place of the present layer is on the stage. */
    private fun onStage(x: Float, y: Float) {
        val c = cosOf(pose) * pose.scale
        val s = sinOf(pose) * pose.scale
        space.project(pose.x + x * c - y * s, pose.y + x * s + y * c, pose.z)
    }

    internal fun beginLayer(role: Role, picture: Picture, x: Float, y: Float, z: Float, scale: Float, turn: Float, alpha: Float): Pencil? {
        if (!enter(role, x, y, z, scale, turn, alpha, picture)) return null
        val canvas = canvas!!
        val a = alpha * pictureFade
        if (a > 0f) {
            shadows(picture, a)
            space.lying(pose, 0f, matrix)
            show(picture, matrix, a)
            if (picture.shadow && picture.outline == null) stand(picture.width, picture.height, picture.corner, a)
        }
        pencil.begin(canvas, pose, colors.text, alpha * blockFade)
        return pencil
    }

    internal fun endLayer() = pencil.end()

    private fun show(picture: Picture, plane: Matrix, alpha: Float) {
        val canvas = canvas!!
        val painted = pictures[picture]
        image.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        lay(painted.bitmap ?: return, painted.scale, plane, image)
    }

    // ------------------------------------------------------------------ shadows

    /** What floats at [pose] throws its shadow on everything below it, softer and further away the higher it floats. */
    private fun shadows(shape: Picture, alpha: Float) {
        if (!shape.shadow) return
        val painted = pictures[shape]
        val canvas = canvas!!
        canvas.save()
        // what is of glass is clear: its shadow lies only beside it
        shape.outline?.let {
            space.lying(pose, 0f, matrix)
            it.transform(matrix, hidden)
            canvas.clipOutPath(hidden)
        }
        for (i in 0 until groundCount) {
            val g = grounds[i]
            val h = pose.z - g.pose.z
            // What lies on it throws none. It comes with the first height and not all at once.
            val lifted = part(h, .5f, 2f)
            if (lifted <= 0f) continue
            val blur = 1.4f + h * .20f
            var step = 0
            while (step < Pictures.Blurs.size - 2 && Pictures.Blurs[step + 1] < blur) step++
            val u = part(blur, Pictures.Blurs[step], Pictures.Blurs[step + 1])
            val strength = alpha * g.alpha * lifted * (.36f + .12f * part(h, 0f, 20f)) / (1f + h * .004f)
            val x = pose.x + h * LIGHT_X
            val y = pose.y + h * LIGHT_Y
            val places = 1 shl veils(i)
            var under = 0
            do {
                val seen = clipTo(i, under)
                if (seen > 0f) {
                    shadowAt(shape, painted, x, y, g.pose.z, step, strength * (1f - u) * seen)
                    shadowAt(shape, painted, x, y, g.pose.z, step + 1, strength * u * seen)
                }
                canvas.restore()
            } while (++under < places)
        }
        canvas.restore()
    }

    /**
     * Only where ground number [i] is seen: beside all that hides it and under those of its [veils] whose bit is set in [under]. Says how
     * much of it is seen there; 0 where there is no such place.
     */
    private fun clipTo(i: Int, under: Int): Float {
        val canvas = canvas!!
        canvas.save()
        var isAny = canvas.clipPath(grounds[i].outline)
        var seen = 1f
        var bit = 1
        for (j in i + 1 until groundCount) {
            if (!isAny) return 0f
            if (!isOver(j, i)) continue
            if (isVeil(j) && under and bit != 0) {
                isAny = canvas.clipPath(grounds[j].outline)
                seen *= 1f - grounds[j].alpha
            } else {
                isAny = canvas.clipOutPath(grounds[j].outline)
            }
            if (isVeil(j)) bit = bit shl 1
        }
        return if (isAny) seen else 0f
    }

    /** How many lie over ground [i] and let it shine through, for they are just coming or going. */
    private fun veils(i: Int): Int {
        var n = 0
        for (j in i + 1 until groundCount) if (isOver(j, i) && isVeil(j)) n++
        return n
    }

    private fun isVeil(j: Int) = grounds[j].alpha < .99f

    /** What was drawn later hides what was there, also a page that is pulled aside and has not yet risen above what comes. */
    private fun isOver(j: Int, i: Int) = j > i && grounds[j].alpha > .01f

    private fun shadowAt(shape: Picture, painted: Pictures.Painted, x: Float, y: Float, z: Float, step: Int, alpha: Float) {
        if (alpha < .01f) return
        val bitmap = pictures.shadow(shape, painted, step)
        val scale = painted.shadowScales[step]
        space.plane(x, y, z, cosOf(pose) * pose.scale, sinOf(pose) * pose.scale, 0f, -sinOf(pose) * pose.scale, cosOf(pose) * pose.scale, 0f, matrix)
        soft.color = mood.shadow
        soft.alpha = (255 * min(1f, alpha)).toInt()
        lay(bitmap, scale, matrix, soft)
    }

    /** Draws what of [bitmap], painted [scale] px large for a point, is on the stage when its middle lies in the middle of [plane]. */
    private fun lay(bitmap: Bitmap, scale: Float, plane: Matrix, brush: Paint) {
        val canvas = canvas!!
        val w = bitmap.width / 2f
        val h = bitmap.height / 2f
        if (!sees(plane, 2 * w / scale, 2 * h / scale)) return
        cut.set((seen.left * scale + w).toInt(), (seen.top * scale + h).toInt(), ceil(seen.right * scale + w).toInt(), ceil(seen.bottom * scale + h).toInt())
        if (!cut.intersect(0, 0, bitmap.width, bitmap.height)) return
        seen.set(cut.left - w, cut.top - h, cut.right - w, cut.bottom - h)
        canvas.save()
        canvas.concat(plane)
        canvas.scale(1f / scale, 1f / scale)
        canvas.drawBitmap(bitmap, cut, seen, brush)
        canvas.restore()
    }

    private fun cosOf(pose: Pose) = cos(pose.turn * Space.RAD)
    private fun sinOf(pose: Pose) = sin(pose.turn * Space.RAD)

    // ------------------------------------------------------------------ pen and finger

    /**
     * The pen with its tip at ([x], [y]), [z] above what it writes on. [here] 0..1: how far it has come; at 0 it is away, above the
     * right edge. [sway] turns it a little, as a hand does while it writes. [flat] 1 lays it down, as one holds a pencil to shade.
     */
    fun pen(x: Float, y: Float, z: Float = 0f, here: Float = 1f, sway: Float = 0f, on: Float = 0f, flat: Float = 0f) {
        val away = 1f - here
        val seen = part(here, 0f, .3f)
        if (!enter(Role.PEN, x + 120f * away, y + 30f * away, on + z + 150f * away, 1f, 0f, seen, null)) return
        val canvas = canvas!!
        val a = seen * pictureFade
        var ax = .60f + .05f * sin(sway)
        var ay = -.22f + .04f * cos(sway * 1.3f)
        var az = mix(.77f, .24f, flat)
        val n = 1f / sqrt(ax * ax + ay * ay + az * az)
        ax *= n
        ay *= n
        az *= n
        // its shadow: a streak from below the tip, away from the light
        val dx = ax + az * LIGHT_X
        val dy = ay + az * LIGHT_Y
        val long = hypot(dx, dy)
        val streak = pictures[Props.streak]
        for (i in 0 until groundCount) {
            val h = pose.z - grounds[i].pose.z
            if (h < -.5f) continue
            space.plane(pose.x + h * LIGHT_X, pose.y + h * LIGHT_Y, grounds[i].pose.z, dx, dy, 0f, -dy / long, dx / long, 0f, matrix)
            val s = 1f / streak.scale
            val strength = 255 * a * grounds[i].alpha * .62f / (1f + max(0f, h) * .02f)
            val bitmap = streak.bitmap!!
            val places = 1 shl veils(i)
            var under = 0
            do {
                image.alpha = (strength * clipTo(i, under)).toInt()
                canvas.concat(matrix)
                canvas.translate(Props.PEN / 2f, 0f)
                canvas.scale(s, s)
                canvas.drawBitmap(bitmap, -bitmap.width / 2f, -bitmap.height / 2f, image)
                canvas.restore()
            } while (++under < places)
        }
        space.leaning(pose.x, pose.y, pose.z, ax, ay, az, matrix)
        matrix.preTranslate(Props.PEN / 2f, 0f)
        show(Props.pen, matrix, a)
    }

    /**
     * A fingertip at ([x], [y]), [z] above the ground. [here] as with the [pen]; [press] 0..1 how firmly it lies; [since] the seconds
     * since it touched, for the ring that goes out from it once. A second finger has another [role].
     */
    fun finger(x: Float, y: Float, z: Float = 0f, here: Float = 1f, press: Float = 0f, since: Float = -1f, role: Role = Role.FINGER) {
        val away = 1f - here
        val seen = part(here, 0f, .3f)
        if (!enter(role, x + 60f * away, y + 70f * away, z + 3f + 130f * away, 1f - .13f * press, 0f, seen, Props.fingertip)) return
        val a = seen * pictureFade
        shadows(Props.fingertip, a * (1f - .45f * press))
        space.lying(pose, 0f, matrix)
        show(Props.fingertip, matrix, a)
        if (since in 0f..RIPPLE) {
            val u = since / RIPPLE
            pencil.begin(canvas!!, pose, -0x1, a * (1f - u))
            pencil.ring(0f, 0f, 20f + 32f * u, 3f * (1f - u) + .5f, mood.pale)
            pencil.ring(0f, 0f, 21.4f + 32f * u, .9f, mood.ink, .6f)
            pencil.end()
        }
    }

    /** Something of the film that depends on the language or the theme. */
    operator fun <T> Prop<T>.invoke(): T = pictures[this]

    /** Where the pen is in [line] at [upTo], see [Pencil.tip]. */
    fun tip(line: Prop<Writing>, upTo: Float): FloatArray = pencil.tip(line, upTo)

    internal companion object {
        const val ALL = -1

        /** Black ink of the app's pens, as it looks on white paper by lamplight. */
        const val INK = 0xFF1B1F2E.toInt()
        const val MOST_GROUNDS = 8

        /** Where in the height of the stage the place lies that the camera looks at. */
        private const val MIDDLE = .55f

        /** So much round the stage is drawn as well, … */
        private const val SPARE = 24f

        /** … and so far from a sheet its shadow is seen. */
        private const val SHADOW = 150f
        private const val LAMP = 330f
        private const val DEEP = 120f

        /** So far inside its edge a sheet hides everything, also where the edge is smooth. */
        private const val INSIDE = 6f
        private const val LIGHT_X = .22f
        private const val LIGHT_Y = .34f
        private const val RIPPLE = .55f

        private val sheetShape = Picture(Sheet.WIDTH, Sheet.HEIGHT, near = .1f) {}

        fun between(a: Int, b: Int, u: Float): Int {
            fun part(shift: Int) = mix((a shr shift and 0xFF).toFloat(), (b shr shift and 0xFF).toFloat(), u).toInt() shl shift
            return 0xFF shl 24 or part(16) or part(8) or part(0)
        }
    }
}

/** Where the layers of a film are at one moment. */
internal class Frame {
    val view = View()
    val roles = arrayOfNulls<Role>(MOST)
    val pictures = arrayOfNulls<Any>(MOST)
    val kinds = IntArray(MOST)
    val poses = Array(MOST) { Pose() }
    val alphas = FloatArray(MOST)
    var count = 0

    fun put(role: Role, x: Float, y: Float, z: Float, scale: Float, turn: Float, alpha: Float, picture: Any?, kind: Int) {
        check(count < MOST) { "a film with more than $MOST layers" }
        roles[count] = role
        pictures[count] = picture
        kinds[count] = kind
        poses[count].set(x, y, z, scale, turn)
        alphas[count++] = alpha
    }

    /** The layer that is [role] here, or -1. */
    fun of(role: Role): Int {
        for (i in 0 until count) if (roles[i] == role && alphas[i] > .01f) return i
        return -1
    }

    /** Nothing else is below the layer [i]: a page, a shelf. */
    fun lies(i: Int): Boolean {
        if (pictures[i] == null) return false
        for (k in 0 until count) if (pictures[k] != null && alphas[k] > .01f && poses[k].z < poses[i].z - Show.LEVEL) return false
        return true
    }

    companion object {
        const val MOST = 32
    }
}

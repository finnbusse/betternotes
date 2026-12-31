package de.finnbusse.betternotes.feature.welcome.setup

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.ColorUtils
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The shapes of a notebook (pt). */
internal object BookLook {
    const val LABEL_SIDE = 26f

    /** What is written on the label may be so wide: slanted letters reach a little farther than their line. */
    const val LABEL_ROOM = BookSize.LABEL_WIDTH - 2 * LABEL_SIDE - 24f

    /** Round at the open side, nearly square at the spine. */
    val cover = sheet(0f, -BookSize.OVER, BookSize.WIDTH, BookSize.PAGE_HEIGHT + BookSize.OVER, 8f, 30f)
    val page = sheet(0f, 0f, BookSize.PAGE_WIDTH, BookSize.PAGE_HEIGHT, 2f, 20f)
    val lining = sheet(0f, 6f, BookSize.PAGE_WIDTH - 5f, BookSize.PAGE_HEIGHT - 6f, 2f, 18f)

    private fun sheet(left: Float, top: Float, right: Float, bottom: Float, spine: Float, open: Float) = Path().apply {
        addRoundRect(RectF(left, top, right, bottom), floatArrayOf(spine, spine, open, open, open, open, spine, spine), Path.Direction.CW)
    }
}

/**
 * Draws notebooks as they lie on the desk. A thickness is the same shape drawn a few times, each a little higher: so the edges of the
 * pages and the round corners are right from every side. Shapes, words and shadows are made once; only where they are changes.
 */
internal class BookPainter {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shaded = Paint(Paint.ANTI_ALIAS_FLAG)
    private val print = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        typeface = TextFonts.typeface(TextFont.SERIF)
        textAlign = Paint.Align.CENTER
    }
    private val at = Matrix()
    private val box = RectF()
    private val blob = Path()
    private val wetCover = Path()

    private val near = shadow(7f)
    private val far = shadow(34f)
    private val sheen = LinearGradient(0f, 0f, BookSize.WIDTH, BookSize.PAGE_HEIGHT, intArrayOf(0x1CFFFFFF, 0x00FFFFFF, 0x22000000), null, Shader.TileMode.CLAMP)
    private val crease = LinearGradient(26f, 0f, 54f, 0f, intArrayOf(0x00000000, 0x38000000, 0x00000000), null, Shader.TileMode.CLAMP)
    private val gutter = LinearGradient(0f, 0f, 70f, 0f, intArrayOf(0x3A000000, 0x0E000000, 0x00000000), null, Shader.TileMode.CLAMP)
    private val falling = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(-0x1000000, 0x66000000, 0x00000000), null, Shader.TileMode.CLAMP)
    private val shift = Matrix()
    private val ending = LinearGradient(0f, 0f, 0f, 1f, 0x00000000, -0x1000000, Shader.TileMode.CLAMP)
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    /**
     * Everything on the desk, what lies lowest first. [width] is that of the pen of the signature, [owner] what is printed on the page.
     * One's own runs out softly where it is too large for its room, and [isOverAnswers] so do the others.
     */
    fun draw(canvas: Canvas, play: BookPlay, width: Float, owner: String, isOverAnswers: Boolean) {
        for (one in play.pile) {
            if (one === play.own) within(canvas, play, one) { book(canvas, play, one, play.open, play.tint.at(play.night), play.tint.light, play.spills, width, owner) }
            else if (one.here > .01f) within(canvas, play, one, isOverAnswers) {
                faded(canvas, play, one) { book(canvas, play, one, 0f, one.cover, play.tint.light, emptyList(), width, owner) }
            }
        }
    }

    /**
     * What of it stands over the lower or the upper edge of the room fades there, the more the farther it does: it itself, on a sheet of
     * its own, and nothing of the page round it.
     */
    private inline fun within(canvas: Canvas, play: BookPlay, one: BookOne, isCut: Boolean = true, draw: () -> Unit) {
        val soft = BOOK_EDGE * play.density
        val half = BookSize.HEIGHT * .97f / 2f * one.pose.scale
        val middle = one.pose.y - play.top
        val below = ((middle + half - play.floor) / soft).coerceIn(0f, 1f)
        val above = ((play.ceiling - middle + half) / soft).coerceIn(0f, 1f)
        if (!isCut || below == 0f && above == 0f) return draw()
        val from = play.ceiling + soft * (above - 1f)
        val to = play.floor + soft * (1f - below)
        val saved = canvas.saveLayer(-FAR, if (above > 0f) from else -FAR, FAR, if (below > 0f) to else FAR, null)
        draw()
        if (below > 0f) fade(canvas, to, -soft)
        if (above > 0f) fade(canvas, from, soft)
        canvas.restoreToCount(saved)
    }

    /** From nothing at [edge], and beyond it, for a sheet ends on a whole pixel, to everything, [soft] px further inside. */
    private fun fade(canvas: Canvas, edge: Float, soft: Float) {
        shift.setScale(1f, soft)
        shift.postTranslate(0f, edge)
        ending.setLocalMatrix(shift)
        mask.shader = ending
        canvas.drawRect(-FAR, min(edge - soft, edge + soft), FAR, max(edge - soft, edge + soft), mask)
    }

    /** One that comes or goes is seen through, all of it at once. */
    private inline fun faded(canvas: Canvas, play: BookPlay, one: BookOne, draw: () -> Unit) {
        val far = BookSize.HEIGHT * one.pose.scale
        val saved = if (one.here >= .99f) canvas.save() else {
            val x = one.pose.x - play.left
            val y = one.pose.y - play.top
            canvas.saveLayerAlpha(x - far, y - far, x + far, y + far, (one.here * 255).toInt())
        }
        draw()
        canvas.restoreToCount(saved)
    }

    private fun book(
        canvas: Canvas, play: BookPlay, one: BookOne, open: Float, cover: Int, ink: Int, spills: List<BookSpill>, width: Float, owner: String,
    ) {
        val space = play.space
        val scale = one.pose.scale
        space.look(one.pose, play.left, play.top)
        shadows(canvas, space, one.pose, open, play.night)

        // One level is hardly more than a pixel above the one before it, but what lies flat needs none.
        val rise = scale * sin(one.pose.tilt * PI.toFloat() / 180f)
        val edge = ColorUtils.blendARGB(running(cover, spills, play.night), BLACK, .28f)
        fill.color = edge
        val boards = ceil(BookSize.BOARD * rise / 1.2f).toInt().coerceIn(1, 4)
        for (i in 0 until boards) lying(canvas, space, BookSize.BOARD * i / boards) { canvas.drawPath(BookLook.cover, fill) }
        // dark paper has dark edges
        val isDark = one === play.own && play.paper.isDark
        val light = if (isDark) ColorUtils.blendARGB(play.paper.color, WHITE, .22f) else SHEET_LIGHT
        val dark = if (isDark) ColorUtils.blendARGB(play.paper.color, BLACK, .3f) else SHEET_DARK
        val sheets = ceil(BookSize.PAGES * rise / 1.5f).toInt().coerceIn(1, 14)
        for (i in 0 until sheets) {
            val high = BookSize.BOARD + BookSize.PAGES * i / sheets
            lying(canvas, space, high) {
                fill.color = if (i % 2 == 0) dark else light
                canvas.drawPath(BookLook.page, fill)
                fill.color = edge
                canvas.drawRect(-1.5f, -2f, 5f, BookSize.PAGE_HEIGHT + 2f, fill)
            }
        }
        if (open > 0f) {
            // Sheets lie never quite on each other.
            for (i in 3 downTo 1) lying(canvas, space, BookSize.BOARD + BookSize.PAGES, i * 1.6f) {
                fill.color = if (i % 2 == 0) light else dark
                canvas.drawPath(BookLook.page, fill)
            }
            lying(canvas, space, BookSize.BOARD + BookSize.PAGES) { page(canvas, play, scale, open, width, owner) }
        }
        cover(canvas, space, one, open, cover, edge, ink, spills, play.night, rise)
    }

    private inline fun lying(canvas: Canvas, space: BookSpace, high: Float, aside: Float = 0f, draw: () -> Unit) {
        canvas.save()
        canvas.concat(space.lying(high, at, aside))
        draw()
        canvas.restore()
    }

    // ---------------------------------------------------------------------------------------------
    // The cover
    // ---------------------------------------------------------------------------------------------

    private fun cover(
        canvas: Canvas, space: BookSpace, one: BookOne, open: Float, color: Int, edge: Int, ink: Int, spills: List<BookSpill>, night: Float, rise: Float,
    ) {
        val isFront = isFront(space, open)
        val leaning = sin(open * PI.toFloat() / 180f)
        val levels = ceil(BookSize.BOARD * max(rise, one.pose.scale * leaning) / 1.2f).toInt().coerceIn(1, 6)
        fill.color = ColorUtils.blendARGB(edge, BLACK, .18f * leaning)
        for (i in 0 until levels) {
            val up = i / levels.toFloat()
            canvas.save()
            canvas.concat(space.cover(open, if (isFront) BookSize.BOARD * (up - 1f) else -BookSize.BOARD * up, at))
            canvas.drawPath(BookLook.cover, fill)
            canvas.restore()
        }
        canvas.save()
        canvas.concat(space.cover(open, if (isFront) 0f else -BookSize.BOARD, at))
        if (isFront) front(canvas, one, open, color, ink, spills, night) else inside(canvas, running(color, spills, night))
        // It turns out of the light, and into it again.
        val shade = (if (isFront) .38f else .42f) * leaning
        if (shade > .004f) {
            fill.color = ColorUtils.setAlphaComponent(BLACK, (shade * 255).toInt())
            canvas.drawPath(BookLook.cover, fill)
        }
        canvas.restore()
    }

    /** The [color] of what the ink that runs over the cover does not touch itself: it goes over with it, and not all at once at its end. */
    private fun running(color: Int, spills: List<BookSpill>, night: Float): Int =
        spills.lastOrNull()?.let { ColorUtils.blendARGB(color, it.tint.at(night), it.spread) } ?: color

    /** Whether one looks at the outer side: that depends on where the eye is, not only on the angle. */
    private fun isFront(space: BookSpace, open: Float): Boolean {
        space.cover(open, 0f, at)
        corners[0] = 0f
        corners[1] = 0f
        corners[2] = BookSize.WIDTH
        corners[3] = 0f
        corners[4] = 0f
        corners[5] = BookSize.PAGE_HEIGHT
        at.mapPoints(corners)
        return (corners[2] - corners[0]) * (corners[5] - corners[1]) - (corners[3] - corners[1]) * (corners[4] - corners[0]) > 0f
    }

    private val corners = FloatArray(6)

    private fun front(canvas: Canvas, one: BookOne, open: Float, color: Int, ink: Int, spills: List<BookSpill>, night: Float) {
        fill.color = color
        canvas.drawPath(BookLook.cover, fill)
        for (spill in spills) spread(canvas, spill, night)
        shaded.shader = sheen
        canvas.drawPath(BookLook.cover, shaded)
        shaded.shader = crease
        canvas.drawRect(26f, -BookSize.OVER, 54f, BookSize.PAGE_HEIGHT + BookSize.OVER, shaded)
        shaded.shader = null
        band(canvas, open, color, spills, night)
        label(canvas, one.hand, spills.lastOrNull()?.let { ColorUtils.blendARGB(ink, it.tint.light, it.spread) } ?: ink)
        for (spill in spills) drop(canvas, spill, night)
    }

    /** The elastic that keeps it shut. One pulls it aside before the cover opens. */
    private fun band(canvas: Canvas, open: Float, color: Int, spills: List<BookSpill>, night: Float) {
        val gone = (open / BAND_OFF).coerceIn(0f, 1f)
        if (gone >= 1f) return
        val x = 528f + 70f * gone * gone
        val now = running(color, spills, night)
        val alpha = ((1f - gone * gone) * 255).toInt()
        fill.color = ColorUtils.setAlphaComponent(BLACK, alpha / 7)
        canvas.drawRect(x - 2f, -BookSize.OVER, x + 19f, BookSize.PAGE_HEIGHT + BookSize.OVER, fill)
        fill.color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(now, BLACK, .42f), alpha)
        canvas.drawRect(x, -BookSize.OVER - 1f, x + 15f, BookSize.PAGE_HEIGHT + BookSize.OVER + 1f, fill)
        fill.color = ColorUtils.setAlphaComponent(WHITE, alpha / 22)
        canvas.drawRect(x + 2f, -BookSize.OVER - 1f, x + 5f, BookSize.PAGE_HEIGHT + BookSize.OVER + 1f, fill)
    }

    private fun label(canvas: Canvas, hand: BookHand, ink: Int) {
        val l = BookSize.LABEL_LEFT
        val t = BookSize.LABEL_TOP
        val r = l + BookSize.LABEL_WIDTH
        val b = t + BookSize.LABEL_HEIGHT
        fill.color = 0x26000000
        canvas.drawRoundRect(l - 1f, t, r + 1.5f, b + 3f, 15f, 15f, fill)
        fill.color = LABEL
        canvas.drawRoundRect(l, t, r, b, 14f, 14f, fill)
        line.color = 0x2E000000
        line.strokeWidth = 1.6f
        val base = b - 54f
        canvas.drawLine(l + BookLook.LABEL_SIDE, base, r - BookLook.LABEL_SIDE, base, line)
        if (hand.isEmpty) return
        fill.color = ink
        canvas.save()
        canvas.translate(l + BookLook.LABEL_SIDE + 4f, base - 4f)
        hand.draw(canvas, fill)
        canvas.restore()
    }

    /** Ink runs over the cover from where the drop fell, not quite evenly. */
    private fun spread(canvas: Canvas, spill: BookSpill, night: Float) {
        val far = spill.spread
        if (far <= 0f) return
        val radius = far * 1.16f * hypot(max(spill.u, BookSize.WIDTH - spill.u), max(spill.v, BookSize.PAGE_HEIGHT - spill.v))
        blob.rewind()
        for (i in 0 until AROUND) {
            val a = 2f * PI.toFloat() * i / AROUND
            val uneven = 1f + .055f * sin(3f * a + spill.seed) + .04f * sin(5f * a - 2f * spill.seed) + .02f * sin(9f * a + 3f * spill.seed)
            val x = spill.u + radius * uneven * cos(a)
            val y = spill.v + radius * uneven * sin(a)
            if (i == 0) blob.moveTo(x, y) else blob.lineTo(x, y)
        }
        blob.close()
        fill.color = spill.tint.at(night)
        if (wetCover.op(blob, BookLook.cover, Path.Op.INTERSECT)) canvas.drawPath(wetCover, fill)
        // as long as it runs, more ink stands at its edge
        line.color = ColorUtils.setAlphaComponent(BLACK, (46 * (1f - far)).toInt())
        line.strokeWidth = 9f
        canvas.save()
        canvas.clipPath(BookLook.cover)
        canvas.drawPath(blob, line)
        canvas.restore()
    }

    /** The drop on its way down. */
    private fun drop(canvas: Canvas, spill: BookSpill, night: Float) {
        val high = spill.falls
        if (high <= 0f) return
        fill.color = ColorUtils.setAlphaComponent(BLACK, (40 * (1f - high)).toInt())
        canvas.drawCircle(spill.u, spill.v, 30f, fill)
        fill.color = spill.tint.at(night)
        canvas.drawCircle(spill.u, spill.v - 330f * high * high, 26f + 20f * high, fill)
    }

    private fun inside(canvas: Canvas, color: Int) {
        fill.color = color
        canvas.drawPath(BookLook.cover, fill)
        fill.color = ColorUtils.blendARGB(color, BLACK, .2f)
        canvas.drawPath(BookLook.lining, fill)
        shaded.shader = gutter
        canvas.drawPath(BookLook.cover, shaded)
        shaded.shader = null
    }

    // ---------------------------------------------------------------------------------------------
    // The first page
    // ---------------------------------------------------------------------------------------------

    private fun page(canvas: Canvas, play: BookPlay, scale: Float, open: Float, width: Float, owner: String) {
        val color = play.ruling.color
        val dark = ColorUtils.calculateLuminance(color) < .2
        fill.color = color
        canvas.drawPath(BookLook.page, fill)
        canvas.save()
        canvas.clipPath(BookLook.page)
        play.ruling.draw(canvas, scale)

        print.color = if (dark) 0xB3FFFFFF.toInt() else 0xA61C1B19.toInt()
        print.textSize = BookSize.OWNER_SIZE
        val room = BookSize.SIGN_RIGHT - BookSize.SIGN_LEFT
        print.textSize = min(BookSize.OWNER_SIZE, BookSize.OWNER_SIZE * room / max(print.measureText(owner), 1f))
        canvas.drawText(owner, (BookSize.SIGN_LEFT + BookSize.SIGN_RIGHT) / 2f, BookSize.OWNER_LINE, print)
        line.color = if (dark) 0x8CFFFFFF.toInt() else 0x8C1C1B19.toInt()
        line.strokeWidth = max(1.1f, 1f / scale)
        canvas.drawLine(BookSize.SIGN_LEFT, BookSize.SIGN_LINE, BookSize.SIGN_RIGHT, BookSize.SIGN_LINE, line)

        val ink = inkOn(play.paper, play.tint)
        if (play.dries > 0f) {
            fill.color = ColorUtils.setAlphaComponent(ink, (255 * play.dries * play.dries).toInt())
            play.drying.forEach { canvas.drawPath(it, fill) }
        }
        fill.color = ink
        for (written in play.signature(width)) canvas.drawPath(written.second.whole, fill)

        shaded.shader = gutter
        canvas.drawRect(0f, 0f, 70f, BookSize.PAGE_HEIGHT, shaded)
        shade(canvas, open)
        canvas.restore()
    }

    /** What the cover keeps from the light while it stands over the page. */
    private fun shade(canvas: Canvas, open: Float) {
        val dark = .5f * (1f - (open / 130f).coerceIn(0f, 1f))
        if (dark <= 0f) return
        val over = BookSize.WIDTH * max(cos(open * PI.toFloat() / 180f), 0f)
        val soft = 120f + 480f * sin(open * PI.toFloat() / 180f)
        shift.setScale(soft, 1f)
        shift.postTranslate(over, 0f)
        falling.setLocalMatrix(shift)
        shaded.shader = falling
        shaded.alpha = (dark * 255).toInt()
        canvas.drawRect(0f, 0f, BookSize.PAGE_WIDTH, BookSize.PAGE_HEIGHT, shaded)
        shaded.alpha = 255
        shaded.shader = null
    }

    /** The line under the pen, on the same page. */
    fun wet(canvas: Canvas, play: BookPlay) {
        val wet = play.line ?: return
        play.space.look(play.own.pose, play.left, play.top)
        fill.color = inkOn(play.paper, play.tint)
        wet.show()
        lying(canvas, play.space, BookSize.BOARD + BookSize.PAGES) {
            canvas.clipPath(BookLook.page)
            wet.pieces.forEach { canvas.drawPath(it, fill) }
            canvas.drawPath(wet.rest, fill)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Shadows
    // ---------------------------------------------------------------------------------------------

    private class Shadow(val picture: Bitmap, val reach: Float)

    /** A sheet as large as the cover, blurred by [blur] pt. */
    private fun shadow(blur: Float): Shadow {
        val reach = blur * 2.4f
        val small = min(.5f, 5f / blur)
        val picture = Bitmap.createBitmap(ceil((BookSize.WIDTH + 2 * reach) * small).toInt(), ceil((BookSize.HEIGHT + 2 * reach) * small).toInt(), Bitmap.Config.ALPHA_8)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(blur * small * 1.5f, BlurMaskFilter.Blur.NORMAL) }
        Canvas(picture).drawRoundRect(
            reach * small, reach * small, picture.width - reach * small, picture.height - reach * small, 26f * small, 26f * small, paint,
        )
        return Shadow(picture, reach)
    }

    private fun shadows(canvas: Canvas, space: BookSpace, pose: BookPose, open: Float, night: Float) {
        val lift = pose.lift
        val high = min(lift / 110f, 1f)
        val strength = 1f + .9f * night
        canvas.save()
        canvas.concat(space.lying(-lift, at))
        val dx = 5f + lift * .16f
        val dy = 12f + lift * .42f
        fun one(from: Float, to: Float) {
            shadow(canvas, far, from, to, dx, dy, (.30f - .10f * high) * strength)
            shadow(canvas, near, from, to, dx * .3f, dy * .3f, .26f * (1f - high) * strength)
        }
        // the open cover beside the pages has its own
        val aside = -BookSize.WIDTH * cos(open * PI.toFloat() / 180f)
        if (aside > 40f) one(-aside, 0f)
        one(0f, BookSize.WIDTH)
        canvas.restore()
    }

    private fun shadow(canvas: Canvas, shadow: Shadow, from: Float, to: Float, dx: Float, dy: Float, alpha: Float) {
        fill.color = ColorUtils.setAlphaComponent(BLACK, (alpha.coerceIn(0f, 1f) * 255).toInt())
        val side = shadow.reach * abs(to - from) / BookSize.WIDTH
        box.set(from - side + dx, -BookSize.OVER - shadow.reach + dy, to + side + dx, BookSize.PAGE_HEIGHT + BookSize.OVER + shadow.reach + dy)
        canvas.drawBitmap(shadow.picture, null, box, fill)
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val LABEL = 0xFFFDFCF9.toInt()
        const val SHEET_LIGHT = 0xFFF7F5EF.toInt()
        const val SHEET_DARK = 0xFFD5D1C7.toInt()

        /** So far the cover is open when the elastic is out of the way (degrees). */
        const val BAND_OFF = 16f
        const val AROUND = 72
        const val FAR = 1e5f
    }
}

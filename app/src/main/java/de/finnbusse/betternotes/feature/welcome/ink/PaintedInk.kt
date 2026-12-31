package de.finnbusse.betternotes.feature.welcome.ink

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.max

/**
 * The same ink drawn with paths, for a device without [InkShader]. It rises, bulges, tears and drains in the same way; it only does
 * not bend what lies below it.
 */
internal class PaintedInk {
    private val body = FloatArray(4)
    private val drop = FloatArray(4)
    private val bulge = FloatArray(4)
    private val ring = FloatArray(4)
    private val shape = Path()
    private val neck = Path()

    fun DrawScope.draw(ink: InkWell, colors: InkColors) {
        ink.body(body)
        ink.drop(drop)
        ink.bulge(bulge)
        ink.ring(ring)
        val u = ink.unit
        withTransform({
            translate(size.width / 2f, size.height / 2f)
            scale(u, u, Offset.Zero)
        }) {
            shape.reset()
            surface(ink)
            if (!ink.isOpen) {
                // The light round the ink follows its surface, as that is a part of a circle.
                val far = body[2] + GLOW
                val near = colors.royalColor.copy(alpha = .20f + .14f * colors.dark)
                val glow = Brush.radialGradient(body[2] / far to near, 1f to Color.Transparent, center = Offset(body[0], body[1]), radius = far)
                drawCircle(glow, far, Offset(body[0], body[1]))
            }
            if (bulge[2] > 0f) hill(ink, bulge[0], bulge[1], bulge[2])
            if (drop[2] > 0f && ink.drop != InkWell.Drop.FREE) hill(ink, drop[0], drop[1], drop[2])
            drawPath(shape, colors.deepColor)
            clipPath(shape) {
                drawPath(shape, colors.royalColor, style = Stroke(.055f))
                drawPath(shape, Color.White.copy(alpha = .30f), style = Stroke(.018f))
                if (ring[3] > .02f) for (i in 0..1) {
                    val r = max(ring[2] * .75f - i * .14f, 0f)
                    drawCircle(colors.royalColor.copy(alpha = (ring[3] * .5f).coerceIn(0f, 1f)), r, Offset(ring[0], ring[1]), style = Stroke(.02f))
                }
            }
            // Where the ink is over it, it is ink again.
            if (drop[2] > 0f && ink.drop == InkWell.Drop.FREE) clipPath(shape, ClipOp.Difference) { free(colors) }
        }
    }

    private fun surface(ink: InkWell) {
        val left = -ink.halfWide - .1f
        val right = ink.halfWide + .1f
        shape.moveTo(left, ink.halfHigh + 1f)
        for (i in 0..STEPS) {
            val x = left + (right - left) * i / STEPS
            shape.lineTo(x, ink.surface(x) - ink.sway * x * .3f)
        }
        shape.lineTo(right, ink.halfHigh + 1f)
        shape.close()
    }

    /** Ink that is pulled up round a ball at ([x], [y]). */
    private fun hill(ink: InkWell, x: Float, y: Float, r: Float) {
        val foot = r * 2.6f
        val base = ink.surface(x)
        if (y - r > base) return
        neck.reset()
        neck.moveTo(x - foot, ink.surface(x - foot) + .02f)
        neck.cubicTo(x - r * 1.1f, base, x - r * .8f, max(y + r * .9f, y), x - r, y)
        neck.cubicTo(x - r, y - r * 1.33f, x + r, y - r * 1.33f, x + r, y)
        neck.cubicTo(x + r * .8f, max(y + r * .9f, y), x + r * 1.1f, base, x + foot, ink.surface(x + foot) + .02f)
        neck.lineTo(x, base + r + .1f)
        neck.close()
        shape.op(shape, neck, androidx.compose.ui.graphics.PathOperation.Union)
    }

    private fun DrawScope.free(colors: InkColors) {
        val at = Offset(drop[0], drop[1])
        val r = drop[2]
        val body = colors.royalColor
        drawCircle(Brush.radialGradient(listOf(body.copy(alpha = .10f), body.copy(alpha = .22f), body.copy(alpha = .62f)), at, r), r, at)
        drawCircle(body.copy(alpha = .8f), r - .004f, at, style = Stroke(.008f))
        drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = .9f), Color.Transparent), Offset(at.x - r * .35f, at.y - r * .45f), r * .34f), r * .34f, Offset(at.x - r * .35f, at.y - r * .45f))
    }

    private companion object {
        const val STEPS = 48
        const val GLOW = .42f
    }
}

package de.finnbusse.betternotes.feature.news

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.news.stage.Pictures
import de.finnbusse.betternotes.feature.news.stage.Show
import de.finnbusse.betternotes.feature.news.stage.StageColors
import java.io.File
import kotlin.math.roundToInt

/** Draws films without a window: moments of them, side by side. */
internal object FilmStrips {
    /** The dark theme with the ink of the app, and the light one. */
    val dark = StageColors(true, 0xFF2D2B29.toInt(), 0xFF383633.toInt(), 0xFF5A5853.toInt(), 0xFFEDEAE4.toInt(), 0xFFB5B1A9.toInt(), 0xFFF3F0EA.toInt(), 0xFF1C1B19.toInt())
    val light = StageColors(false, -0x1, 0xFFF7F5F1.toInt(), 0xFFE4E1DA.toInt(), 0xFF1C1B19.toInt(), 0xFF5F5C56.toInt(), 0xFF1C1B19.toInt(), -0x1)

    /** A stage of [w] x [h] dp on a [ground] of these colours. */
    fun stage(w: Int = 384, h: Int = 330, density: Float = 1.5f, colors: StageColors = dark, ground: IntArray = colors.light.ground): Pair<Show, Bitmap> {
        warmUpNativeGraphics()
        val px = Bitmap.createBitmap((w * density).roundToInt(), (h * density).roundToInt(), Bitmap.Config.ARGB_8888)
        val pictures = Pictures(ApplicationProvider.getApplicationContext(), colors, Show.unitOf(w.toFloat(), h.toFloat()) * density, ground)
        return Show(pictures, px.width.toFloat(), px.height.toFloat(), density) to px
    }

    /** One moment of a film. */
    fun still(scene: Scene, t: Float, w: Int = 384, h: Int = 330, density: Float = 1.5f, colors: StageColors = dark): Bitmap {
        val (show, px) = stage(w, h, density, colors)
        show.begin(scene, t)
        show.draw(Canvas(px))
        return px
    }

    /** The [moments] of a film with the round button of the popup in its corner, in rows of [columns]. */
    fun strip(name: String, scene: Scene, moments: List<Float>, columns: Int = 3, w: Int = 384, h: Int = 330, density: Float = 1.5f, colors: StageColors = dark) =
        save(name, moments.map { still(scene, it, w, h, density, colors) }, columns, density)

    fun save(name: String, pictures: List<Bitmap>, columns: Int, density: Float) {
        val gap = 12
        val w = pictures[0].width
        val h = pictures[0].height
        val rows = (pictures.size + columns - 1) / columns
        val sheet = Bitmap.createBitmap(columns * (w + gap) + gap, rows * (h + gap) + gap, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet).apply { drawColor(0xFF121110.toInt()) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        pictures.forEachIndexed { i, p ->
            val x = gap + (i % columns) * (w + gap).toFloat()
            val y = gap + (i / columns) * (h + gap).toFloat()
            canvas.drawBitmap(p, x, y, null)
            paint.color = 0xE61C1B19.toInt()
            canvas.drawCircle(x + 38f * density, y + 38f * density, 22f * density, paint)
            paint.color = Color.WHITE
            paint.strokeWidth = 1.8f * density
            for (s in intArrayOf(-1, 1)) canvas.drawLine(x + 31f * density, y + (38f - 7f * s) * density, x + 45f * density, y + (38f + 7f * s) * density, paint)
        }
        val out = File("build/outputs/roborazzi/$name.png").apply { parentFile!!.mkdirs() }
        out.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

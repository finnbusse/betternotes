package de.finnbusse.betternotes.testing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.feature.pdf.PdfLink
import de.finnbusse.betternotes.feature.pdf.PdfOutlineItem
import de.finnbusse.betternotes.feature.pdf.PdfPageSource
import java.io.File
import java.util.Random

/** Things ink is written on in tests: a printed worksheet, a night photo, a drawing without a background, PDF pages. */
object Backdrops {
    /** A white worksheet: heading, printed text, a table and an empty field to write in. */
    fun worksheet(w: Int = 990, h: Int = 690): Bitmap = picture(w, h) { c ->
        c.drawColor(Color.WHITE)
        val s = w / 330f
        c.scale(s, s)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF111111.toInt(); typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); textSize = 13f }
        c.drawText("Arbeitsblatt 7: Linsen", 16f, 26f, p)
        p.typeface = Typeface.SANS_SERIF
        p.textSize = 8.5f
        listOf(
            "Ein Lichtstrahl trifft auf eine Sammellinse. Zeichne den",
            "Verlauf der drei Hauptstrahlen und bestimme die Lage",
            "des Bildes. Notiere Brennweite und Gegenstandsweite.",
        ).forEachIndexed { i, line -> c.drawText(line, 16f, 44f + i * 12f, p) }
        p.style = Paint.Style.STROKE
        p.strokeWidth = 0.7f
        val bottom = h / s - 12f
        for (i in 0..4) c.drawLine(200f + i * 28f, bottom - 60f, 200f + i * 28f, bottom, p)
        for (i in 0..3) c.drawLine(200f, bottom - 60f + i * 20f, 312f, bottom - 60f + i * 20f, p)
    }

    /** A photo of a lake at night: dark, with a bright moon, its reflection and sensor noise. */
    fun nightPhoto(w: Int = 960, h: Int = 680, seed: Long = 7): Bitmap = picture(w, h) { c ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.62f, 0xFF0B1230.toInt(), 0xFF3A3F66.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h * 0.62f, p)
        p.shader = LinearGradient(0f, h * 0.62f, 0f, h.toFloat(), 0xFF262C4D.toInt(), 0xFF070B1A.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, h * 0.62f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.color = 0xFF0C1020.toInt()
        val hills = Path().apply {
            moveTo(0f, h * 0.62f); lineTo(0f, h * 0.48f); lineTo(w * 0.16f, h * 0.4f); lineTo(w * 0.33f, h * 0.52f)
            lineTo(w * 0.55f, h * 0.38f); lineTo(w * 0.74f, h * 0.55f); lineTo(w * 0.9f, h * 0.45f); lineTo(w.toFloat(), h * 0.52f); lineTo(w.toFloat(), h * 0.62f); close()
        }
        c.drawPath(hills, p)
        p.color = 0xFFF4EFD8.toInt()
        c.drawCircle(w * 0.8f, h * 0.2f, h * 0.055f, p)
        val r = Random(seed)
        for (i in 0 until 60) {
            p.color = Color.argb(60 + r.nextInt(120), 220, 215, 190)
            val y = h * (0.65f + 0.3f * r.nextFloat())
            val x = w * 0.8f + (r.nextFloat() - 0.5f) * w * 0.12f
            c.drawRect(x, y, x + w * 0.02f, y + 2f, p)
        }
        for (i in 0 until w * h / 40) {
            val v = 90 + r.nextInt(120)
            p.color = Color.argb(34, v, v, v)
            val x = r.nextInt(w).toFloat()
            val y = r.nextInt(h).toFloat()
            c.drawRect(x, y, x + 2f, y + 2f, p)
        }
    }

    /** A photo full of things, light and dark ones of every size (leaves against the light, a crowd). */
    fun busyPhoto(seed: Long, w: Int = 800, h: Int = 600): Bitmap = picture(w, h) { c ->
        val r = Random(seed)
        c.drawColor(0xFF6A7060.toInt())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0 until 260) {
            val v = 20 + r.nextInt(225)
            p.color = Color.rgb(v, minOf(255, v + 8), v * 9 / 10)
            val size = w * (0.02f + 0.09f * r.nextFloat())
            val x = r.nextFloat() * w
            val y = r.nextFloat() * h
            c.save()
            c.rotate(r.nextFloat() * 180f, x, y)
            c.drawOval(x - size, y - size * 0.6f, x + size, y + size * 0.6f, p)
            c.restore()
        }
    }

    /** A drawing without a background: axes and two curves in colour. */
    fun transparentDrawing(w: Int = 800, h: Int = 600): Bitmap = picture(w, h) { c ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = w / 130f; strokeCap = Paint.Cap.ROUND; color = 0xFF8A8A8A.toInt() }
        c.drawLine(w * 0.06f, h * 0.5f, w * 0.95f, h * 0.5f, p)
        c.drawLine(w * 0.12f, h * 0.05f, w * 0.12f, h * 0.95f, p)
        for ((phase, color) in listOf(0f to 0xFFE8743B.toInt(), 1.6f to 0xFF3B9BE8.toInt())) {
            p.color = color
            val path = Path()
            for (i in 0..100) {
                val x = w * (0.12f + 0.8f * i / 100f)
                val y = h * (0.5f - 0.36f * kotlin.math.sin(i / 100f * 6.4f + phase))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            c.drawPath(path, p)
        }
    }

    private inline fun picture(w: Int, h: Int, draw: (Canvas) -> Unit): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    /** Writes [bmp] as the image file [name] of the document. */
    fun save(app: AppContainer, docId: String, name: String, bmp: Bitmap): String {
        val dir = app.files.assetsDir(docId).apply { mkdirs() }
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return name
    }

    /**
     * Makes [app] show PDF pages drawn by [draw] (canvas in pt). `PdfRenderer` has no
     * implementation on the JVM, so the page source of the container is replaced.
     */
    fun fakePdf(app: AppContainer, source: FakePdf): FakePdf {
        val field = AppContainer::class.java.getDeclaredField("pdfSource\$delegate").apply { isAccessible = true }
        field.set(app, lazyOf<PdfPageSource>(source))
        return source
    }

    class FakePdf(private val outline: List<PdfOutlineItem> = emptyList(), private val draw: (asset: String, page: Int, canvas: Canvas) -> Unit) : PdfPageSource {
        @Volatile var renders = 0

        /** Whether the file can be read. */
        @Volatile var isReadable = true

        override suspend fun render(docId: String, asset: String, pageIndex: Int, region: RectF, dst: Bitmap): Boolean {
            renders++
            if (!isReadable) return false
            dst.eraseColor(Color.WHITE)
            val c = Canvas(dst)
            c.scale(dst.width / region.width(), dst.height / region.height())
            c.translate(-region.left, -region.top)
            draw(asset, pageIndex, c)
            return true
        }

        override suspend fun links(docId: String, asset: String, pageIndex: Int): List<PdfLink> = emptyList()
        override suspend fun outline(docId: String, asset: String): List<PdfOutlineItem> = outline
        override fun release(docId: String) = Unit
    }

    /** A printed page: heading, text over the whole width, a dark header bar when [bar]. */
    fun printedPage(c: Canvas, w: Float = 595f, h: Float = 842f, background: Int = Color.WHITE, ink: Int = 0xFF101010.toInt(), bar: Boolean = false) {
        c.drawColor(background)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (bar) {
            p.color = 0xFF14233F.toInt()
            c.drawRect(0f, 0f, w, 90f, p)
            p.color = Color.WHITE
            p.textSize = 26f
            c.drawText("Kapitel 3: Optik", 50f, 56f, p)
        }
        p.color = ink
        p.textSize = 11f
        var y = 130f
        while (y < h - 60f) {
            c.drawText("Licht breitet sich in einem einheitlichen Stoff geradlinig aus und wird an Grenzen gebrochen.", 50f, y, p)
            y += 16f
        }
    }
}

package de.finnbusse.betternotes.feature.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathIterator
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.Inflater
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * `PdfDocument` for the JVM, where the system has none: what the exporter draws becomes a real file with the
 * same operators as on a device, a path for a path and an image for a picture. Clips are left out; text is
 * not known, because the exporter draws none on these pages.
 */
@Implements(PdfDocument::class)
class WritingPdfDocument {
    private val pages = ArrayList<Pair<PdfDocument.PageInfo, PdfCanvas>>()

    @Implementation
    fun __constructor__() = Unit

    @Implementation
    fun startPage(info: PdfDocument.PageInfo): PdfDocument.Page {
        val canvas = PdfCanvas(info.pageWidth, info.pageHeight)
        pages += info to canvas
        return ReflectionHelpers.callConstructor(PdfDocument.Page::class.java, ClassParameter.from(Canvas::class.java, canvas), ClassParameter.from(PdfDocument.PageInfo::class.java, info))
    }

    @Implementation
    fun finishPage(@Suppress("UNUSED_PARAMETER") page: PdfDocument.Page) = Unit

    @Implementation
    fun close() = Unit

    @Implementation
    fun finalize() = Unit

    @Implementation
    fun writeTo(out: OutputStream) {
        val file = ByteArrayOutputStream()
        val places = ArrayList<Int>()
        fun write(text: String) = file.write(text.toByteArray(Charsets.ISO_8859_1))
        fun thing(text: String) {
            places += file.size()
            write("${places.size} 0 obj\n$text\nendobj\n")
        }
        write("%PDF-1.4\n")
        thing("<< /Type /Catalog /Pages 2 0 R >>")
        thing("<< /Type /Pages /Count ${pages.size} /Kids [${pages.indices.joinToString(" ") { "${3 + 2 * it} 0 R" }}] >>")
        val images = pages.sumOf { it.second.images }
        val imageAt = 3 + 2 * pages.size
        pages.forEachIndexed { i, (info, canvas) ->
            val used = if (canvas.images > 0) "/XObject << /Im $imageAt 0 R >>" else ""
            val alphas = canvas.alphas.withIndex().joinToString(" ") { (n, a) -> "/A$n << /ca ${number(a / 255f)} >>" }
            thing("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${info.pageWidth} ${info.pageHeight}] /Contents ${4 + 2 * i} 0 R /Resources << $used /ExtGState << $alphas >> >> >>")
            thing("<< /Length ${canvas.content.length} >>\nstream\n${canvas.content}\nendstream")
        }
        if (images > 0) thing("<< /Type /XObject /Subtype /Image /Width 1 /Height 1 /ColorSpace /DeviceGray /BitsPerComponent 8 /Length 1 >>\nstream\n0\nendstream")
        val start = file.size()
        write("xref\n0 ${places.size + 1}\n0000000000 65535 f \n" + places.joinToString("") { "%010d 00000 n \n".format(Locale.ROOT, it) })
        write("trailer\n<< /Size ${places.size + 1} /Root 1 0 R >>\nstartxref\n$start\n%%EOF\n")
        out.write(file.toByteArray())
    }
}

private fun number(v: Float) = "%.4f".format(Locale.ROOT, v).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }

/** The page of a [WritingPdfDocument]: everything drawn on it becomes operators of its content. */
internal class PdfCanvas(width: Int, height: Int) : Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)) {
    val content = StringBuilder("1 0 0 -1 0 $height cm\n")
    val alphas = LinkedHashSet<Int>()
    var images = 0
        private set
    private val m = Matrix()
    private val nine = FloatArray(9)

    private inline fun put(ops: StringBuilder.() -> Unit) {
        @Suppress("DEPRECATION") getMatrix(m)
        m.getValues(nine)
        content.append("q ")
        for (i in intArrayOf(Matrix.MSCALE_X, Matrix.MSKEW_Y, Matrix.MSKEW_X, Matrix.MSCALE_Y, Matrix.MTRANS_X, Matrix.MTRANS_Y)) content.append(number(nine[i])).append(' ')
        content.append("cm\n")
        content.ops()
        content.append("Q\n")
    }

    private fun StringBuilder.colour(paint: Paint) {
        val c = paint.color
        if (Color.alpha(c) < 255) {
            alphas += Color.alpha(c)
            append("/A").append(alphas.indexOf(Color.alpha(c))).append(" gs ")
        }
        val rgb = listOf(Color.red(c), Color.green(c), Color.blue(c)).joinToString(" ") { number(it / 255f) }
        append(rgb).append(" rg ").append(rgb).append(" RG ").append(number(paint.strokeWidth)).append(" w\n")
    }

    private fun StringBuilder.at(x: Float, y: Float, op: String = "") = append(number(x)).append(' ').append(number(y)).append(' ').append(op)

    override fun drawPath(path: Path, paint: Paint) = put {
        colour(paint)
        val p = FloatArray(8)
        val steps = path.pathIterator
        while (steps.hasNext()) when (steps.next(p, 0)) {
            PathIterator.VERB_MOVE -> at(p[0], p[1], "m\n")
            PathIterator.VERB_LINE -> at(p[2], p[3], "l\n")
            PathIterator.VERB_QUAD -> {
                at(p[0] + (p[2] - p[0]) * 2 / 3, p[1] + (p[3] - p[1]) * 2 / 3)
                at(p[4] + (p[2] - p[4]) * 2 / 3, p[5] + (p[3] - p[5]) * 2 / 3)
                at(p[4], p[5], "c\n")
            }
            PathIterator.VERB_CUBIC -> {
                at(p[2], p[3])
                at(p[4], p[5])
                at(p[6], p[7], "c\n")
            }
            PathIterator.VERB_CLOSE -> append("h\n")
            PathIterator.VERB_CONIC -> error("no circle is drawn here")
        }
        append(if (paint.style == Paint.Style.STROKE) "S\n" else if (path.fillType == Path.FillType.EVEN_ODD) "f*\n" else "f\n")
    }

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = put {
        colour(paint)
        at(left, top)
        at(right - left, bottom - top, if (paint.style == Paint.Style.STROKE) "re S\n" else "re f\n")
    }

    override fun drawRect(r: RectF, paint: Paint) = drawRect(r.left, r.top, r.right, r.bottom, paint)
    override fun drawRect(r: Rect, paint: Paint) = drawRect(RectF(r), paint)

    override fun drawLine(startX: Float, startY: Float, stopX: Float, stopY: Float, paint: Paint) = put {
        colour(paint)
        at(startX, startY, "m ")
        at(stopX, stopY, "l S\n")
    }

    override fun drawLines(pts: FloatArray, offset: Int, count: Int, paint: Paint) {
        for (i in offset until offset + count step 4) drawLine(pts[i], pts[i + 1], pts[i + 2], pts[i + 3], paint)
    }

    override fun drawPoints(pts: FloatArray, offset: Int, count: Int, paint: Paint) = put {
        colour(paint)
        append("1 J\n")
        for (i in offset until offset + count step 2) {
            at(pts[i], pts[i + 1], "m ")
            at(pts[i], pts[i + 1], "l S\n")
        }
    }

    override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) = image()
    override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) = image()
    override fun drawBitmap(bitmap: Bitmap, matrix: Matrix, paint: Paint?) = image()

    private fun image() {
        images++
        content.append("q 1 0 0 1 0 0 cm /Im Do Q\n")
    }
}

/** What is in a PDF file, as far as these tests ask. */
internal class ReadPdf(file: ByteArray) {
    private val text = String(file, Charsets.ISO_8859_1)
    val images: Int = Regex("/Subtype\\s*/Image").findAll(text).count()
    val fonts: Int = Regex("/Type\\s*/Font\\b").findAll(text).count()

    /** Everything that is drawn: the streams with operators, as text. */
    val contents: List<String> = Regex("<<(?:(?!endobj).)*?>>\\s*stream\\r?\\n", RegexOption.DOT_MATCHES_ALL).findAll(text).mapNotNull { head ->
        val length = Regex("/Length\\s+(\\d+)(?!\\s+\\d+\\s+R)").find(head.value)?.groupValues?.get(1)?.toInt() ?: return@mapNotNull null
        val data = file.copyOfRange(head.range.last + 1, head.range.last + 1 + length).let { if ("/ASCII85Decode" in head.value) fromAscii(it) else it }
        val plain = if ("/FlateDecode" in head.value) inflate(data) else data
        String(plain, Charsets.ISO_8859_1).takeIf { OPERATOR.containsMatchIn(it) && "/FontFile" !in head.value }
    }.toList()

    /** How many areas are filled. */
    val filled: Int get() = contents.sumOf { s -> FILL.findAll(s).count() }

    /** Draws the filled paths and lines of the content [index] at [scale]. */
    fun draw(index: Int, width: Int, height: Int, scale: Float): Bitmap {
        val bmp = Bitmap.createBitmap((width * scale).toInt(), (height * scale).toInt(), Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val canvas = Canvas(bmp)
        canvas.scale(scale, -scale)
        canvas.translate(0f, -height.toFloat())
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val path = Path()
        val at = ArrayList<Float>()
        for (word in contents[index].splitToSequence(' ', '\n', '\r').filter { it.isNotEmpty() }) {
            word.toFloatOrNull()?.let { at += it; return@let } ?: run {
                when (word) {
                    "q" -> canvas.save()
                    "Q" -> canvas.restore()
                    "cm" -> canvas.concat(Matrix().apply { setValues(floatArrayOf(at[0], at[2], at[4], at[1], at[3], at[5], 0f, 0f, 1f)) })
                    "rg" -> fill.color = Color.rgb(at[0], at[1], at[2])
                    "RG" -> stroke.color = Color.rgb(at[0], at[1], at[2])
                    "w" -> stroke.strokeWidth = at[0]
                    "m" -> path.moveTo(at[0], at[1])
                    "l" -> path.lineTo(at[0], at[1])
                    "c" -> path.cubicTo(at[0], at[1], at[2], at[3], at[4], at[5])
                    "h" -> path.close()
                    "re" -> path.addRect(at[0], at[1], at[0] + at[2], at[1] + at[3], Path.Direction.CW)
                    "f", "S" -> {
                        canvas.drawPath(path, if (word == "f") fill else stroke)
                        path.rewind()
                    }
                }
                at.clear()
            }
        }
        return bmp
    }

    /** Five letters stand for four bytes, z for four zeros. */
    private fun fromAscii(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var number = 0L
        var letters = 0
        for (c in data) when (c.toInt().toChar()) {
            '~' -> break
            'z' -> out.write(ByteArray(4))
            in '!'..'u' -> {
                number = number * 85 + (c - 33)
                if (++letters == 5) {
                    for (shift in 24 downTo 0 step 8) out.write((number shr shift).toInt())
                    number = 0
                    letters = 0
                }
            }
            else -> Unit
        }
        if (letters > 1) {
            for (i in letters until 5) number = number * 85 + 84
            for (i in 0 until letters - 1) out.write((number shr 24 - 8 * i).toInt())
        }
        return out.toByteArray()
    }

    private fun inflate(data: ByteArray): ByteArray {
        val from = Inflater().apply { setInput(data) }
        val out = ByteArrayOutputStream()
        val part = ByteArray(1 shl 16)
        while (!from.finished()) {
            val n = from.inflate(part)
            if (n == 0 && (from.needsInput() || from.needsDictionary())) break
            out.write(part, 0, n)
        }
        return out.toByteArray()
    }

    private companion object {
        val OPERATOR = Regex("(?m)(^|\\s)(cm|re|Do|Tj|TJ|f)(\\s|$)")
        val FILL = Regex("(?m)(?<=\\s)f\\*?(?=\\s|$)")
    }
}

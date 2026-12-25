package de.finnbusse.betternotes.feature.library.importing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import de.finnbusse.betternotes.feature.editor.canvas.ImageImport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import kotlin.math.max

/**
 * Puts pictures (photographed worksheets, screenshots) into one PDF, a page each. That way they
 * arrive in the library like a scan does: as paper one writes on and cannot push away by accident.
 */
internal object ImagePdf {
    /** The long side of a page: that of A4, so pens are as wide as on any other sheet. */
    const val LONG_SIDE = 842f

    /**
     * Writes the pictures at [uris] into [target], in this order; returns false when none of them
     * can be read. [workDir] holds one picture at a time. Blocking; call on an I/O dispatcher.
     */
    suspend fun write(context: Context, uris: List<Uri>, target: File, workDir: File, onProgress: (Float) -> Unit = {}): Boolean =
        write(uris, target, workDir, onProgress) { PickedFiles.open(context, it) }

    /** Writes one [picture], a file the app has copied itself, into [target]. */
    suspend fun write(picture: File, target: File, workDir: File): Boolean = write(listOf(picture), target, workDir, {}) { it.inputStream() }

    private suspend fun <T> write(pictures: List<T>, target: File, workDir: File, onProgress: (Float) -> Unit, open: (T) -> InputStream): Boolean {
        workDir.mkdirs()
        var pages = 0
        target.outputStream().buffered().use { out ->
            val pdf = Writer(out)
            pictures.forEachIndexed { index, picture ->
                currentCoroutineContext().ensureActive()
                jpeg(workDir) { open(picture) }?.let { (bytes, width, height) ->
                    pdf.page(bytes, width, height)
                    pages++
                }
                onProgress((index + 1f) / pictures.size)
            }
            pdf.finish()
        }
        return pages > 0
    }

    /** The picture upright, at a size that stays sharp when zoomed in, on white. */
    private fun jpeg(workDir: File, open: () -> InputStream): Triple<ByteArray, Int, Int>? {
        val raw = File.createTempFile("picture", null, workDir)
        var upright: File? = null
        try {
            open().use { input -> raw.outputStream().use { input.copyTo(it) } }
            upright = ImageImport.importFile(raw, workDir)?.let { File(workDir, it.name) } ?: return null
            val picture = BitmapFactory.decodeFile(upright.absolutePath) ?: return null
            val flat = if (picture.hasAlpha()) {
                Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).also {
                    Canvas(it).apply { drawColor(Color.WHITE) }.drawBitmap(picture, 0f, 0f, null)
                    picture.recycle()
                }
            } else {
                picture
            }
            val bytes = ByteArrayOutputStream().also { flat.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
            return Triple(bytes, flat.width, flat.height).also { flat.recycle() }
        } catch (e: IOException) {
            return null
        } catch (e: SecurityException) {
            return null
        } catch (e: OutOfMemoryError) {
            return null
        } finally {
            raw.delete()
            upright?.delete()
        }
    }

    /** The few parts of a PDF that pictures on pages need. */
    class Writer(out: OutputStream) {
        private val out = Counting(out)
        private val offsets = ArrayList<Long>()
        private val pages = ArrayList<Int>()

        init {
            text("%PDF-1.4\n")
            // The first two objects are written last, when the pages are known.
            offsets += 0L
            offsets += 0L
        }

        fun page(jpeg: ByteArray, width: Int, height: Int) {
            val scale = LONG_SIDE / max(width, height)
            val w = "%.2f".format(Locale.ROOT, width * scale)
            val h = "%.2f".format(Locale.ROOT, height * scale)
            val image = begin()
            text("<< /Type /XObject /Subtype /Image /Width $width /Height $height /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n")
            out.write(jpeg)
            text("\nendstream\nendobj\n")
            val drawing = "q $w 0 0 $h 0 0 cm /I Do Q"
            val content = begin()
            text("<< /Length ${drawing.length} >>\nstream\n$drawing\nendstream\nendobj\n")
            pages += begin()
            text("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $w $h] /Resources << /XObject << /I $image 0 R >> >> /Contents $content 0 R >>\nendobj\n")
        }

        fun finish() {
            begin(1)
            text("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            begin(2)
            text("<< /Type /Pages /Count ${pages.size} /Kids [${pages.joinToString(" ") { "$it 0 R" }}] >>\nendobj\n")
            val xref = out.count
            text("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
            offsets.forEach { text("%010d 00000 n \n".format(Locale.ROOT, it)) }
            text("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        }

        private fun begin(number: Int = offsets.size + 1): Int {
            if (number > offsets.size) offsets += out.count else offsets[number - 1] = out.count
            text("$number 0 obj\n")
            return number
        }

        private fun text(value: String) = out.write(value.toByteArray(Charsets.ISO_8859_1))
    }

    private class Counting(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }
    }
}

package de.finnbusse.betternotes.feature.library.importing

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What a file is follows from its content; its name and the type a provider claims do not count. */
@RunWith(AndroidJUnit4::class)
class PickedFilesTest {
    private val pdf by lazy { PdfFixtures.copy("fixture.pdf").readBytes() }

    private fun format(name: String, bytes: ByteArray) = PickedFiles.format(name) { bytes.inputStream() }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
            }
        }
    }.toByteArray()

    private fun picture(format: Bitmap.CompressFormat) = ByteArrayOutputStream().also {
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(format, 90, it)
    }.toByteArray()

    @Test
    fun aPdfIsKnownWithoutItsExtension() {
        assertEquals(FileFormat.PDF, format("Arbeitsblatt", pdf))
        assertEquals(FileFormat.PDF, format("Arbeitsblatt.jpg", pdf))
        // Some servers put a few bytes in front.
        assertEquals(FileFormat.PDF, format("Arbeitsblatt.pdf", "\n\n".toByteArray() + pdf))
    }

    @Test
    fun picturesAreKnownByTheirContent() {
        assertEquals(FileFormat.IMAGE, format("Tafelbild.jpg", picture(Bitmap.CompressFormat.JPEG)))
        assertEquals(FileFormat.IMAGE, format("Tafelbild", picture(Bitmap.CompressFormat.PNG)))
        assertEquals(FileFormat.IMAGE, format("Tafelbild.webp", picture(Bitmap.CompressFormat.WEBP)))
    }

    @Test
    fun zipsAreToldApart() {
        assertEquals(FileFormat.ARCHIVE, format("export.zip", zip("Schule/Mathe/Analysis.pdf" to pdf)))
        assertEquals(FileFormat.OTHER, format("Referat.docx", zip("[Content_Types].xml" to ByteArray(3), "word/document.xml" to ByteArray(3))))
        assertEquals(FileFormat.OTHER, format("Referat.odt", zip("mimetype" to ByteArray(3), "content.xml" to ByteArray(3))))
        assertEquals(FileFormat.GOODNOTES, format("Heft.goodnotes", zip("index.notes.pb" to ByteArray(3))))
        assertEquals("renamed by a messenger", FileFormat.GOODNOTES, format("Heft.zip", zip("index.notes.pb" to ByteArray(3))))
    }

    @Test
    fun onlyOurOwnBackupIsABackup() {
        val ours = """{"app":"BetterNotes","format":1}""".toByteArray()
        assertEquals(FileFormat.BACKUP, format("anything", zip("manifest.json" to ours, "db/documents.json" to ByteArray(2))))
        assertEquals(FileFormat.ARCHIVE, format("other.zip", zip("manifest.json" to """{"app":"Other"}""".toByteArray())))
        assertEquals(FileFormat.ARCHIVE, format("other.zip", zip("manifest.json" to "not json".toByteArray())))
    }

    @Test
    fun theRestIsNamedAsUnsupported() {
        assertEquals(FileFormat.OTHER, format("Notiz.txt", "just text".toByteArray()))
        assertEquals(FileFormat.OTHER, format("leer.pdf", ByteArray(0)))
        assertEquals(FileFormat.GOODNOTES, format("Alt.goodnotes", ByteArray(64) { 7 }))
    }
}

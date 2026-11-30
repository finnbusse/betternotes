package de.finnbusse.betternotes.feature.pdf

import de.finnbusse.betternotes.core.engine.NativePdf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.Files

/**
 * Smoke test of the real JNI functions against the host build of the native library. Runs under
 * Robolectric like the other tests so the library is loaded by one class loader only.
 */
@RunWith(AndroidJUnit4::class)
class NativePdfJniTest {
    private val dir: File = Files.createTempDirectory("bn-pdf-jni").toFile()
    private val fixture = PdfFixtures.copy("fixture.pdf", dir)

    @Test
    fun inspectReportsPagesAndTitle() {
        val info = NativePdfToolkit.inspect(fixture.absolutePath)
        assertEquals(4, info.pageCount)
        assertEquals("Fixture Title", info.title)
        assertEquals(listOf(PdfPageSize(600f, 800f), PdfPageSize(600f, 500f), PdfPageSize(300f, 400f), PdfPageSize(800f, 600f)), info.pages)
        assertEquals(listOf("Intro", "Sub", "Chapter 2"), info.outline.map { it.title })
        assertTrue(NativePdfToolkit.inspect(PdfFixtures.copy("locked.pdf", dir).absolutePath).encrypted)
    }

    @Test
    fun inspectThrowsForGarbage() {
        val garbage = File(dir, "garbage.pdf").apply { writeText("no pdf") }
        val error = runCatching { NativePdf.inspect(garbage.absolutePath) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test
    fun linksAndText() {
        val links = NativePdfToolkit.pageLinks(fixture.absolutePath, 0)
        assertEquals(PdfLinkEntry(72f, 90f, 200f, 110f, uri = "https://example.org/hello"), links[0])
        assertEquals(listOf(2, 3, 0), links.drop(1).map { it.page })
        val texts = NativePdfToolkit.extractText(fixture.absolutePath, 0, 5)
        assertEquals(listOf("Hello World Kerning Two Words", "Rotated page", "Upside down", "Inside form", ""), texts)
        assertTrue(runCatching { NativePdf.pageLinks(fixture.absolutePath, 10) }.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun composeWritesOutputOrReturnsError() {
        val output = File(dir, "out.pdf")
        val plan = ComposePlan(
            output = output.absolutePath,
            overlay = fixture.absolutePath,
            title = "Notizen",
            pages = listOf(ComposePage(fixture.absolutePath, 1), ComposePage(null)),
            links = listOf(ComposeLink(1, listOf(10f, 10f, 100f, 30f), "https://example.org")),
        )
        assertEquals("", NativePdfToolkit.compose(ExportSupport.planJson(plan)))
        val info = NativePdfToolkit.inspect(output.absolutePath)
        assertEquals("Notizen", info.title)
        assertEquals(listOf(PdfPageSize(600f, 500f), PdfPageSize(600f, 500f)), info.pages)
        assertEquals("https://example.org", NativePdfToolkit.pageLinks(output.absolutePath, 1).last().uri)

        val broken = plan.copy(pages = listOf(ComposePage(File(dir, "missing.pdf").absolutePath, 0)))
        assertTrue(NativePdfToolkit.compose(ExportSupport.planJson(broken)).isNotEmpty())
        assertTrue(NativePdf.compose("{").isNotEmpty())
    }
}

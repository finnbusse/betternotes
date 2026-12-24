package de.finnbusse.betternotes.feature.editor.chrome

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.pdf.PdfOutlineItem
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking

/** One page as a pupil leaves it: its paper or PDF page, a picture ([photo]) and what is written on it by hand. */
internal class WrittenPage(
    template: PaperTemplate = PaperTemplate.GRID,
    paper: Int = PaperColors.WHITE,
    size: Pair<Float, Float> = PaperSize.A4.run { width to height },
    val pdf: String? = null,
    val photo: Photo? = null,
    val bookmarked: Boolean = false,
    val ink: ((WidgetTestLibrary.Pen) -> Unit)? = null,
) {
    enum class Photo { NIGHT, LEAVES }

    val spec = PageSpec(size.first, size.second, template, paper)

    companion object {
        private val landscape = PaperSize.A4.landscape()
        private val slide = 842f to 474f

        /** A notebook with a bit of everything: 24 pages of every paper and shape, the ordinary ones first. */
        val mixed = with(WidgetTestLibrary) {
            listOf(
                WrittenPage(ink = ::integrals),
                WrittenPage(PaperTemplate.RULED_MARGIN, bookmarked = true, ink = ::woyzeck),
                WrittenPage(PaperTemplate.DOTTED, ink = ::cells),
                WrittenPage(PaperTemplate.GRID, PaperColors.IVORY, ink = ::benzene),
                WrittenPage(PaperTemplate.BLANK, pdf = "skript.pdf", bookmarked = true, ink = { it.mark(50f, 158f, 300f); it.write("Klausur!", 380f, 70f, 13f, 0xFFF2C14E.toInt()) }),
                WrittenPage(PaperTemplate.DOTTED, PaperColors.SLATE, ink = ::stars),
                WrittenPage(PaperTemplate.RULED, photo = Photo.NIGHT, ink = { it.write("Exkursion am See", 54f, 60f, 14f) }),
                WrittenPage(ink = ::freeFall),
                WrittenPage(PaperTemplate.BLANK, PaperColors.INK, ink = ::stars),
                WrittenPage(PaperTemplate.RULED_MARGIN, bookmarked = true, ink = ::vocabulary),
                WrittenPage(PaperTemplate.BLANK, size = slide, pdf = "hell.pdf"),
                WrittenPage(PaperTemplate.RULED, PaperColors.SAND, ink = ::diary),
                WrittenPage(size = PaperSize.SQUARE.run { width to height }, ink = ::integrals),
                WrittenPage(PaperTemplate.RULED, PaperColors.MINT, ink = ::shopping),
                WrittenPage(size = landscape, ink = ::plates),
                WrittenPage(size = PaperSize.TABLET.run { width to height }, ink = ::plates),
                WrittenPage(PaperTemplate.BLANK, photo = Photo.LEAVES),
                WrittenPage(PaperTemplate.BLANK, size = slide, pdf = "dunkel.pdf"),
                WrittenPage(PaperTemplate.RULED, ink = ::diary),
                WrittenPage(PaperTemplate.GRAPH_MM, ink = ::freeFall),
                WrittenPage(PaperTemplate.CORNELL),
                WrittenPage(PaperTemplate.GRID, PaperColors.SKY, ink = ::benzene),
                WrittenPage(PaperTemplate.BLANK, pdf = "skript.pdf"),
                WrittenPage(),
            )
        }

        /** The slides of a lecture, every tenth with a page of notes behind it. */
        val slides = List(24) { i ->
            if (i == 9 || i == 19) WrittenPage(ink = WidgetTestLibrary::freeFall) else WrittenPage(PaperTemplate.BLANK, size = slide, pdf = if (i % 7 == 5) "dunkel.pdf" else "hell.pdf")
        }

        /** Nothing but slides. */
        val onlySlides = List(12) { WrittenPage(PaperTemplate.BLANK, size = slide, pdf = if (it % 7 == 5) "dunkel.pdf" else "hell.pdf") }

        /** Nothing but square pages. */
        val squares = List(12) { WrittenPage(size = PaperSize.SQUARE.run { width to height }, ink = if (it % 2 == 0) WidgetTestLibrary::integrals else WidgetTestLibrary::cells) }
    }
}

/** Fills the notebook [docId], which has one empty page, with [pages]; their small pictures are there at once. PDF pages have [contents]. */
internal fun AppContainer.write(docId: String, pages: List<WrittenPage>, contents: Boolean = false) = runBlocking {
    Backdrops.fakePdf(
        this@write,
        Backdrops.FakePdf(if (contents) listOf(PdfOutlineItem("Optik", 0, 0)) else emptyList()) { asset, _, canvas ->
            if (asset == "skript.pdf") Backdrops.printedPage(canvas, bar = true) else WidgetTestLibrary.slide(canvas, dark = asset == "dunkel.pdf")
        },
    )
    val first = this@write.pages.getPages(docId).single()
    pages.forEach { page -> this@write.pages.addPage(docId, spec = page.spec, pdf = page.pdf?.let { PdfBackground(it, 0) }) }
    this@write.pages.deletePages(docId, listOf(first.id))
    val stored = this@write.pages.getPages(docId)
    pages.forEachIndexed { i, page ->
        val id = stored[i].id
        if (page.bookmarked) this@write.pages.setBookmarked(id, true)
        if (page.photo == null && page.ink == null) return@forEachIndexed
        RealInk.fill(this@write, docId, id) { handle ->
            if (page.photo != null) {
                val night = page.photo == WrittenPage.Photo.NIGHT
                val name = Backdrops.save(this@write, docId, "photo$i.png", if (night) Backdrops.nightPhoto() else Backdrops.busyPhoto(3, 595, 842))
                val payload = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(name))
                val at = if (night) floatArrayOf(1f, 0f, 0f, 1f, 54f, 90f) else floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
                NativeEngine.elementAdd(handle, NativeEngine.KIND_IMAGE, at, if (night) 487f else 595f, if (night) 345f else 842f, payload, 0L)
            }
            page.ink?.invoke(WidgetTestLibrary.Pen(handle))
        }
    }
    this@write.pages.getPages(docId).forEach { page -> listOf(360, 480).forEach { thumbnails.load(page, it) } }
}

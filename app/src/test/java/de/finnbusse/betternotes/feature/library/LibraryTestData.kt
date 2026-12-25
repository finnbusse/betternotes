package de.finnbusse.betternotes.feature.library

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.runBlocking
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** A believable student library for screenshots and view-model tests. */
object LibraryTestData {
    /** Monday evening; everything below is dated relative to it. */
    val now: Instant = Instant.parse("2026-11-30T19:20:00Z")
    val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    class Ids(val uni: String, val analysis: String, val analysisDoc: String, val skript: String, val privat: String)

    fun seed(app: AppContainer, name: String = "Finn"): Ids = runBlocking {
        val t = now.toEpochMilli()
        val library = app.library
        runCatching { app.settings.update { it.copy(displayName = name, dynamicColor = false) } }

        val uni = library.createFolder("Uni", colorIndex = 6)
        val analysis = library.createFolder("Analysis II", uni.id, colorIndex = 5)
        library.createFolder("Experimentalphysik", uni.id, colorIndex = 4)
        val privat = library.createFolder("Privat", colorIndex = 3)
        library.createFolder("Reisen", colorIndex = 1)

        val exam = library.createTag("Klausur", 0)
        val important = library.createTag("Wichtig", 8)
        val idea = library.createTag("Idee", 3)

        suspend fun doc(
            title: String,
            type: DocumentType = DocumentType.NOTEBOOK,
            folder: String? = null,
            modifiedAgo: Long,
            openedAgo: Long? = modifiedAgo,
            pages: Int = 1,
            cover: Int = 9,
            favorite: Boolean = false,
            template: PaperTemplate = PaperTemplate.RULED,
            paper: Int = PaperColors.WHITE,
            tags: List<String> = emptyList(),
        ): String {
            val spec = PageSpec(595f, 842f, template, paper)
            val created = library.createDocument(type, title, folder, spec, cover)
            if (type == DocumentType.PDF) app.pages.addPage(created.id, spec = spec)
            repeat(pages - 1) { app.pages.addPage(created.id) }
            val fresh = library.getDocument(created.id)!!
            library.updateDocument(
                fresh.copy(
                    modifiedAt = t - modifiedAgo,
                    createdAt = t - modifiedAgo - 3 * DAY,
                    lastOpenedAt = openedAgo?.let { t - it },
                    favorite = favorite,
                ),
            )
            if (tags.isNotEmpty()) library.setDocumentTags(created.id, tags)
            return created.id
        }

        val analysisDoc = doc("Analysis II – Vorlesung", folder = analysis.id, modifiedAgo = 5 * MINUTE, pages = 24, favorite = true, template = PaperTemplate.GRID, tags = listOf(exam.id, important.id))
        doc("Übungsblatt 7", folder = analysis.id, modifiedAgo = 2 * DAY, pages = 4, tags = listOf(exam.id))
        doc("Formelsammlung", folder = analysis.id, modifiedAgo = 9 * DAY, pages = 6, cover = 5, favorite = true, paper = PaperColors.IVORY)
        val skript = doc("Skript Experimentalphysik", DocumentType.PDF, uni.id, modifiedAgo = DAY + 3 * HOUR, pages = 86, cover = 4, tags = listOf(important.id))
        doc("Biologie LK", modifiedAgo = 3 * HOUR, pages = 12, cover = 3, template = PaperTemplate.DOTTED)
        doc("Ideen", DocumentType.WHITEBOARD, modifiedAgo = 2 * DAY + 4 * HOUR, cover = 1, favorite = true, template = PaperTemplate.DOTTED, tags = listOf(idea.id))
        doc("Projektplan Bachelorarbeit", DocumentType.WHITEBOARD, uni.id, modifiedAgo = 4 * DAY, template = PaperTemplate.GRID, paper = PaperColors.MIST)
        doc("Tagebuch", folder = privat.id, modifiedAgo = 26 * HOUR, pages = 31, cover = 8, paper = PaperColors.SAND)
        doc("Mietvertrag", DocumentType.PDF, privat.id, modifiedAgo = 40 * DAY, openedAgo = null, pages = 9)
        doc("Einkaufsliste", modifiedAgo = 20 * MINUTE, pages = 1, template = PaperTemplate.BLANK)
        doc("Lineare Algebra – Zusammenfassung", modifiedAgo = 6 * DAY, pages = 18, cover = 6, tags = listOf(exam.id))
        doc("Rezepte", modifiedAgo = 12 * DAY, openedAgo = null, pages = 7, cover = 0, paper = PaperColors.ROSE)

        val old = doc("Alte Mitschrift", modifiedAgo = 20 * DAY, pages = 3)
        val scan = doc("Scan 12", DocumentType.PDF, modifiedAgo = 15 * DAY, pages = 2)
        library.trashDocuments(listOf(old, scan))
        library.updateDocument(library.getDocument(old)!!.copy(trashedAt = t - 3 * DAY))
        library.updateDocument(library.getDocument(scan)!!.copy(trashedAt = t - 21 * DAY))

        val analysisPages = app.pages.getPages(analysisDoc)
        app.search.setPageText(analysisDoc, analysisPages[2].id, SearchKind.HANDWRITING, "Die Ableitung von sin x ist cos x, die Ableitung von cos x ist minus sin x. Kettenregel beachten!")
        app.search.setPageText(analysisDoc, analysisPages[7].id, SearchKind.TEXT, "Satz: Jede differenzierbare Funktion ist stetig. Die Ableitung beschreibt die lokale Änderungsrate.")
        val skriptPages = app.pages.getPages(skript)
        app.search.setPageText(skript, skriptPages[11].id, SearchKind.PDF, "Die Geschwindigkeit ist die zeitliche Ableitung des Ortes, die Beschleunigung die der Geschwindigkeit.")
        val derivative = doc("Ableitungen üben", modifiedAgo = 7 * DAY, pages = 2)
        app.search.setPageText(derivative, app.pages.getPages(derivative)[0].id, SearchKind.HANDWRITING, "Produktregel und Quotientenregel")

        Ids(uni.id, analysis.id, analysisDoc, skript, privat.id)
    }
}

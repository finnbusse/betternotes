package de.finnbusse.betternotes.core.data

import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.model.PageSpec

/** The id of the own paper this page is written on, or null. */
val PageEntity.ownPaper: String? get() = OwnPaper.of(pdfAsset)

/** A page of an imported PDF: what is behind it is the document, not a paper that could be another one. */
val PageEntity.isImported: Boolean get() = pdfAsset != null && ownPaper == null

/** The paper of this page. */
fun PageEntity.paper(): PageSpec =
    PageSpec(width, height, template, paperColor, spacing, ownPaper?.let { OwnSheet(it, pdfPageIndex, width, height) })

/**
 * A new page with this paper, not in the library yet. The PDF of an own paper has to be in the
 * notebook before ([DocumentFiles.ensurePaper]). [pdf] is the page of an imported PDF behind it.
 */
internal fun PageSpec.newPage(docId: String, position: Int, now: Long, id: String = newId(), pdf: PdfBackground? = null): PageEntity {
    val sheet = own?.spec() ?: this
    return PageEntity(
        id = id,
        docId = docId,
        position = position,
        width = sheet.width,
        height = sheet.height,
        template = sheet.template,
        paperColor = sheet.paperColor,
        spacing = sheet.spacing,
        pdfAsset = pdf?.asset ?: own?.let { OwnPaper.asset(it.paper) },
        pdfPageIndex = pdf?.pageIndex ?: own?.page ?: 0,
        createdAt = now,
        modifiedAt = now,
    )
}

/** The paper new pages of this document get when no page before them says otherwise. */
fun DocumentEntity.paper(): PageSpec = PageSpec(defaultWidth, defaultHeight, defaultTemplate, defaultPaperColor, defaultSpacing)

/**
 * This document with [spec] as the paper of new pages. An own paper is not noted here (the database
 * has no place for it): new pages have it from the page before them ([paperAt]).
 */
fun DocumentEntity.withPaper(spec: PageSpec): DocumentEntity = copy(
    defaultTemplate = spec.template,
    defaultPaperColor = spec.paperColor,
    defaultWidth = spec.width,
    defaultHeight = spec.height,
    defaultSpacing = spec.spacing,
)

/**
 * The paper of a new page at [position] of these pages, in their order: that of the page before
 * it. Behind an imported page it is the paper written on last before that one, in the size of the
 * imported page; without any page to follow it is [standard].
 */
fun List<PageEntity>.paperAt(position: Int, standard: PageSpec): PageSpec {
    val before = take(position.coerceAtLeast(0))
    val last = before.lastOrNull() ?: return standard
    val paper = before.lastOrNull { !it.isImported }?.paper() ?: standard
    return if (last.isImported && paper.own == null) paper.copy(width = last.width, height = last.height) else paper
}

package de.finnbusse.betternotes.core.data.safety

import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a document says about itself in `docs/<id>/notebook.json`: everything the database knows
 * about it that its page files do not hold. Only read to rebuild a library whose database is lost
 * ([LibraryRebuild]) and to notice that a page file is gone ([LostPages]).
 *
 * Values that are the usual ones are left out; unknown fields of a newer version are ignored.
 */
@Serializable
data class NotebookDescription(
    val id: String,
    val type: String,
    val title: String,
    /** The folders the document lies in, outermost first. */
    val folders: List<FolderStep> = emptyList(),
    val cover: Int = 0,
    val createdAt: Long,
    val modifiedAt: Long,
    val openedAt: Long? = null,
    val favorite: Boolean = false,
    /** When it was put into the trash. */
    val trashedAt: Long? = null,
    val scroll: String = ScrollMode.VERTICAL.name,
    /** What new pages look like. */
    val template: String,
    val color: Int = WHITE,
    val width: Float = A4_WIDTH,
    val height: Float = A4_HEIGHT,
    val spacing: Float = 0f,
    val lastPage: Int = 0,
    val view: String? = null,
    val tags: List<TagLine> = emptyList(),
    /** The pages in their order. */
    val pages: List<PageLine> = emptyList(),
    val recordings: List<RecordingLine> = emptyList(),
    /** Number of the last [DeletionNotes] note when this was read from the database. */
    val notes: Long = 0,
    /**
     * Grows with every description that is written, whatever the clock says. A copy of the database
     * remembers the last one before it ([DatabaseCopies.Info.described]): that is how one can tell
     * which of the two is newer.
     */
    val revision: Long = 0,
) {
    fun document(): DocumentEntity = DocumentEntity(
        id = id,
        folderId = folders.lastOrNull()?.id,
        type = named(type, DocumentType.NOTEBOOK),
        title = title,
        coverColor = cover,
        createdAt = createdAt,
        modifiedAt = modifiedAt,
        lastOpenedAt = openedAt,
        favorite = favorite,
        trashedAt = trashedAt,
        pageCount = pages.size,
        scrollMode = named(scroll, ScrollMode.VERTICAL),
        defaultTemplate = named(template, PaperTemplate.BLANK),
        defaultPaperColor = color,
        defaultWidth = width,
        defaultHeight = height,
        defaultSpacing = spacing,
        lastPageIndex = lastPage,
        viewState = view,
    )

    fun pageRows(): List<PageEntity> = pages.mapIndexed { index, page -> page.row(id, index) }
}

@Serializable
data class FolderStep(val id: String, val name: String, val color: Int = 0)

@Serializable
data class TagLine(val id: String, val name: String, val color: Int = 0, val createdAt: Long = 0) {
    fun row() = TagEntity(id, name, color, createdAt)
}

@Serializable
data class PageLine(
    val id: String,
    @SerialName("w") val width: Float = A4_WIDTH,
    @SerialName("h") val height: Float = A4_HEIGHT,
    val template: String,
    val color: Int = WHITE,
    val spacing: Float = 0f,
    /** The PDF file behind the page and the page of it. */
    val pdf: String? = null,
    val pdfPage: Int = 0,
    val bookmark: Boolean = false,
    val createdAt: Long,
    val modifiedAt: Long,
    /** Version of the page's picture, see `PageEntity.thumbVersion`. */
    val version: Long = 0,
    /** The page has something on it: its file must be there. */
    val content: Boolean = false,
    /** Size of its file in bytes. */
    val size: Long = 0,
) {
    fun row(docId: String, position: Int) = PageEntity(
        id = id,
        docId = docId,
        position = position,
        width = width,
        height = height,
        template = named(template, PaperTemplate.BLANK),
        paperColor = color,
        spacing = spacing,
        pdfAsset = pdf,
        pdfPageIndex = pdfPage,
        bookmarked = bookmark,
        createdAt = createdAt,
        modifiedAt = modifiedAt,
        thumbVersion = version,
    )
}

@Serializable
data class RecordingLine(
    val id: String,
    val page: String? = null,
    val title: String,
    val file: String,
    val startedAt: Long,
    val durationMs: Long,
    val size: Long = 0,
) {
    fun row(docId: String) = RecordingEntity(id, docId, page, title, file, startedAt, durationMs, size)
}

/** `library.json`: all folders and tags, also those no document uses. */
@Serializable
data class LibraryDescription(
    val folders: List<FolderLine> = emptyList(),
    val tags: List<TagLine> = emptyList(),
    /** Name of the library this is about ([DeletionNotes.Content.library]). */
    val library: String = "",
    val notes: Long = 0,
)

@Serializable
data class FolderLine(
    val id: String,
    val parent: String? = null,
    val name: String,
    val color: Int = 0,
    val createdAt: Long,
    val modifiedAt: Long,
) {
    fun row() = FolderEntity(id, parent, name, color, createdAt, modifiedAt)
}

internal const val WHITE = 0xFFFFFFFF.toInt()
internal const val A4_WIDTH = 595f
internal const val A4_HEIGHT = 842f

private inline fun <reified T : Enum<T>> named(name: String, fallback: T): T = enumValues<T>().firstOrNull { it.name == name } ?: fallback

/** [content] tells the size of a page's file and whether something is on the page. */
internal fun describe(
    document: DocumentEntity,
    pages: List<PageEntity>,
    folders: List<FolderEntity>,
    tags: List<TagEntity>,
    recordings: List<RecordingEntity>,
    notes: Long,
    revision: Long,
    content: (pageId: String) -> PageContent,
) = NotebookDescription(
    id = document.id,
    type = document.type.name,
    title = document.title,
    folders = folders.map { FolderStep(it.id, it.name, it.colorIndex) },
    cover = document.coverColor,
    createdAt = document.createdAt,
    modifiedAt = document.modifiedAt,
    openedAt = document.lastOpenedAt,
    favorite = document.favorite,
    trashedAt = document.trashedAt,
    scroll = document.scrollMode.name,
    template = document.defaultTemplate.name,
    color = document.defaultPaperColor,
    width = document.defaultWidth,
    height = document.defaultHeight,
    spacing = document.defaultSpacing,
    lastPage = document.lastPageIndex,
    view = document.viewState,
    tags = tags.map(::tagLine),
    pages = pages.sortedBy { it.position }.map { page ->
        val file = content(page.id)
        PageLine(
            id = page.id,
            width = page.width,
            height = page.height,
            template = page.template.name,
            color = page.paperColor,
            spacing = page.spacing,
            pdf = page.pdfAsset,
            pdfPage = page.pdfPageIndex,
            bookmark = page.bookmarked,
            createdAt = page.createdAt,
            modifiedAt = page.modifiedAt,
            version = page.thumbVersion,
            content = file.written,
            size = file.size,
        )
    },
    recordings = recordings.map { RecordingLine(it.id, it.pageId, it.title, it.fileName, it.startedAt, it.durationMs, it.sizeBytes) },
    notes = notes,
    revision = revision,
)

internal fun tagLine(tag: TagEntity) = TagLine(tag.id, tag.name, tag.colorIndex, tag.createdAt)

internal class PageContent(val written: Boolean, val size: Long)

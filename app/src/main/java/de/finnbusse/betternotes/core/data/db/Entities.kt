package de.finnbusse.betternotes.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import kotlinx.serialization.Serializable

/** A folder of the library. Folders nest through [parentId] (null = top level). */
@Entity(tableName = "folders", indices = [Index("parentId")])
data class FolderEntity(
    @PrimaryKey val id: String,
    val parentId: String?,
    val name: String,
    /** Index into `BnPalette.folderColors`. */
    val colorIndex: Int,
    val createdAt: Long,
    val modifiedAt: Long,
)

/**
 * A notebook, whiteboard or PDF. Page content lives in engine files, see `DocumentFiles`.
 *
 * [DocumentEntity], [PageEntity] and [RecordingEntity] are serializable for the trash, which keeps
 * the row of a deleted page or recording next to its files (`TrashStore`): keep the names of their
 * fields, and give new ones a default.
 */
@Serializable
@Entity(
    tableName = "documents",
    indices = [Index("folderId"), Index("trashedAt"), Index("lastOpenedAt"), Index("modifiedAt")],
)
data class DocumentEntity(
    @PrimaryKey val id: String,
    /** null = library root. */
    val folderId: String?,
    val type: DocumentType,
    val title: String,
    /** Index into `BnPalette.coverColors`. */
    val coverColor: Int,
    val createdAt: Long,
    val modifiedAt: Long,
    val lastOpenedAt: Long?,
    val favorite: Boolean = false,
    /** Non-null while the document is in the trash. */
    val trashedAt: Long? = null,
    /** Denormalised number of pages, maintained by `PageRepository`. */
    val pageCount: Int = 0,
    val scrollMode: ScrollMode = ScrollMode.VERTICAL,
    /** Template settings applied to newly added pages. */
    val defaultTemplate: PaperTemplate = PaperTemplate.RULED,
    val defaultPaperColor: Int = 0xFFFFFFFF.toInt(),
    val defaultWidth: Float = 595f,
    val defaultHeight: Float = 842f,
    val defaultSpacing: Float = 25.5f,
    /** Page shown when the document was last closed. */
    val lastPageIndex: Int = 0,
    /** Opaque editor view state (JSON: zoom and offset), written by the editor. */
    val viewState: String? = null,
)

/**
 * One page. For whiteboards there is exactly one page with [width] = [height] = 0 (infinite canvas).
 * The ink/elements of a page are stored by the engine in `docs/<docId>/pages/<id>.bnp`.
 */
@Serializable
@Entity(
    tableName = "pages",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["docId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("docId", "position")],
)
data class PageEntity(
    @PrimaryKey val id: String,
    val docId: String,
    /** Zero based order inside the document; dense and unique per document. */
    val position: Int,
    /** Size in pt (1/72 inch). 0 x 0 = infinite canvas. */
    val width: Float,
    val height: Float,
    val template: PaperTemplate,
    /** ARGB paper tint. */
    val paperColor: Int,
    /** Distance between rulings in pt. */
    val spacing: Float,
    /** File name inside `docs/<docId>/assets/` of the PDF providing this page's background, or null. */
    val pdfAsset: String? = null,
    val pdfPageIndex: Int = 0,
    val bookmarked: Boolean = false,
    val createdAt: Long,
    val modifiedAt: Long,
    /** Incremented whenever the rendered appearance changes; cache key for thumbnails. */
    val thumbVersion: Long = 0,
) {
    val isInfinite: Boolean get() = width <= 0f || height <= 0f
}

@Entity(tableName = "tags", indices = [Index(value = ["name"], unique = true)])
data class TagEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** Index into `BnPalette.tagColors`. */
    val colorIndex: Int,
    val createdAt: Long,
)

@Entity(
    tableName = "document_tags",
    primaryKeys = ["docId", "tagId"],
    foreignKeys = [
        ForeignKey(DocumentEntity::class, ["id"], ["docId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(TagEntity::class, ["id"], ["tagId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("tagId")],
)
data class DocumentTagCrossRef(val docId: String, val tagId: String)

/** Documents currently open as tabs in the editor. */
@Entity(
    tableName = "open_tabs",
    foreignKeys = [ForeignKey(DocumentEntity::class, ["id"], ["docId"], onDelete = ForeignKey.CASCADE)],
)
data class OpenTabEntity(
    @PrimaryKey val docId: String,
    val position: Int,
    val openedAt: Long,
)

/**
 * An audio recording attached to a document. Ink is synchronised through timestamps: every
 * element stores its creation wall-clock time, a recording covers [startedAt, startedAt + durationMs].
 */
@Serializable
@Entity(
    tableName = "recordings",
    foreignKeys = [ForeignKey(DocumentEntity::class, ["id"], ["docId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("docId")],
)
data class RecordingEntity(
    @PrimaryKey val id: String,
    val docId: String,
    /** Page that was visible when the recording started. */
    val pageId: String?,
    val title: String,
    /** File name inside `docs/<docId>/audio/`. */
    val fileName: String,
    /** Wall clock (epoch ms) of the first recorded sample. */
    val startedAt: Long,
    val durationMs: Long,
    val sizeBytes: Long = 0,
)

/** What a row of the search index describes. */
object SearchKind {
    const val TITLE = "title"
    const val TEXT = "text"
    const val HANDWRITING = "ink"
    const val PDF = "pdf"
}

/**
 * Full text index. One row per (page, kind); the document title is a row with an empty pageId.
 * [regions] optionally holds JSON `[{"s":"word","l":..,"t":..,"r":..,"b":..}]` in page coordinates
 * so hits can be highlighted on the page.
 */
@Fts4(tokenizer = FtsOptions.TOKENIZER_UNICODE61, notIndexed = ["doc_id", "page_id", "kind", "regions"])
@Entity(tableName = "search_index")
data class SearchIndexEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Int = 0,
    // Not named "docId": FTS4 tables have a hidden column "docid".
    @ColumnInfo(name = "doc_id") val docId: String,
    @ColumnInfo(name = "page_id") val pageId: String,
    val kind: String,
    val text: String,
    val regions: String?,
)

/** Bookkeeping for the background handwriting indexer. */
@Entity(tableName = "page_index_state")
data class PageIndexStateEntity(
    @PrimaryKey val pageId: String,
    val docId: String,
    /** `PageEntity.modifiedAt` of the content that was indexed. */
    val indexedModifiedAt: Long,
    /** Recognition language, or [TEXT_ONLY] when the handwriting was not indexed or not all of it. */
    val language: String,
) {
    companion object {
        /** [language] of pages whose typed text is indexed and whose handwriting is still to come. */
        const val TEXT_ONLY = ""
    }
}

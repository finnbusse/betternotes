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

/** A notebook, whiteboard, PDF or flashcard deck. Page content lives in engine files, see `DocumentFiles`. */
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

/** Scheduling state of a flashcard. */
enum class CardState { NEW, LEARNING, REVIEW }

/**
 * A flashcard of a deck (= document of type FLASHCARDS). Both sides are ordinary engine pages of
 * that document, so cards can contain handwriting, text and images.
 */
@Entity(
    tableName = "flashcards",
    foreignKeys = [ForeignKey(DocumentEntity::class, ["id"], ["deckId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("deckId", "position"), Index("dueAt")],
)
data class FlashcardEntity(
    @PrimaryKey val id: String,
    val deckId: String,
    val frontPageId: String,
    val backPageId: String,
    val position: Int,
    /** Plain text of typed card sides (for lists and search); empty for handwritten sides. */
    val frontText: String = "",
    val backText: String = "",
    val state: CardState = CardState.NEW,
    /** Epoch ms when the card is due next. */
    val dueAt: Long = 0,
    val intervalDays: Float = 0f,
    val ease: Float = 2.5f,
    val reps: Int = 0,
    val lapses: Int = 0,
    val lastReviewedAt: Long? = null,
    val createdAt: Long,
)

@Entity(tableName = "review_log", indices = [Index("deckId"), Index("reviewedAt")])
data class ReviewLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val cardId: String,
    val deckId: String,
    val reviewedAt: Long,
    /** 0 = again, 1 = hard, 2 = good, 3 = easy. */
    val rating: Int,
    val intervalDays: Float,
)

/** What a row of the search index describes. */
object SearchKind {
    const val TITLE = "title"
    const val TEXT = "text"
    const val HANDWRITING = "ink"
    const val PDF = "pdf"
    const val CARD = "card"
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
    val language: String,
)

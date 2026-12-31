package de.finnbusse.betternotes.feature.library

import androidx.compose.runtime.Immutable
import de.finnbusse.betternotes.core.data.TrashItem
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.model.DocumentType

/** Top-level destinations of the library shell. */
enum class LibrarySection {
    HOME, NOTES, SEARCH, TRASH, SETTINGS;

    /** The two places one lives in; the others are visited from there, and back returns to it. */
    val isPlace: Boolean get() = this == HOME || this == NOTES
}

/** The pages of the settings, each a tap behind their menu; [DEBUGGING] only once it was asked for. */
enum class SettingsPage { PEN, PAPER, HANDWRITING, LOOK, DATA, NEWS, DEBUGGING }

/** Window width buckets the shell adapts to (see `docs/DESIGN.md`, Layout). */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

/**
 * One consistent snapshot of everything the library screens show. Built from the repository
 * flows by [LibraryViewModel]; screens derive their lists from it with the pure helpers in
 * [LibraryLogic].
 */
@Immutable
data class LibraryData(
    /** False until the first database emission arrived (nothing is drawn before, no skeletons). */
    val loaded: Boolean = false,
    val folders: List<FolderEntity> = emptyList(),
    /** All documents that are not in the trash, newest change first. */
    val documents: List<DocumentEntity> = emptyList(),
    val trash: List<DocumentEntity> = emptyList(),
    val tags: List<TagEntity> = emptyList(),
    val documentTags: Map<String, List<TagEntity>> = emptyMap(),
    /** Single pages and recordings in the trash, newest first. */
    val deleted: List<TrashItem> = emptyList(),
) {
    val foldersById: Map<String, FolderEntity> = folders.associateBy { it.id }
    val isEmpty: Boolean get() = documents.isEmpty() && folders.isEmpty()

    /** For each folder the notebooks that show in its picture: the newest ones in it or below it. */
    val folderPapers: Map<String, List<DocumentEntity>> by lazy { LibraryLogic.folderPapers(foldersById, documents) }

    fun tagsOf(docId: String): List<TagEntity> = documentTags[docId].orEmpty()
}

/** A folder with its position in the tree and document counts. */
@Immutable
data class FolderNode(
    val folder: FolderEntity,
    val depth: Int,
    val children: List<FolderNode>,
    /** Documents directly inside the folder. */
    val documentCount: Int,
    /** Documents inside the folder and all of its sub folders. */
    val totalCount: Int,
)

/** What Start shows below its greeting; every notebook appears once. */
@Immutable
data class StartShelves(
    /** To go on with: what is pinned, then what was opened last. */
    val next: List<DocumentEntity> = emptyList(),
    /** The top level of the library, without what [next] shows already. */
    val folders: List<FolderNode> = emptyList(),
    val loose: List<DocumentEntity> = emptyList(),
)

/** Type and tag filter of the notes browser. Tags combine with AND. */
@Immutable
data class DocumentFilter(
    val type: DocumentType? = null,
    val tagIds: Set<String> = emptySet(),
) {
    val isActive: Boolean get() = type != null || tagIds.isNotEmpty()

    /** Whether a list is narrowed here by something that does not narrow it in [other]. */
    fun addsTo(other: DocumentFilter): Boolean = (type != null && type != other.type) || !other.tagIds.containsAll(tagIds)
}

/** Part of the day the greeting on Start refers to. */
enum class DayPart { MORNING, DAY, EVENING, NIGHT }

/** A point in time relative to now, ready to be turned into words. */
sealed interface RelativeTime {
    data object JustNow : RelativeTime
    data class Minutes(val count: Int) : RelativeTime
    data class Hours(val count: Int) : RelativeTime
    data object Yesterday : RelativeTime
    data class Days(val count: Int) : RelativeTime

    /** Older than a week: shown as a calendar date, with the year when it differs from now. */
    data class Date(val epochMillis: Long, val sameYear: Boolean) : RelativeTime
}

/** One-shot results of library actions that the shell reports in a snackbar. */
sealed interface LibraryEvent {
    /** Documents were moved to the trash; can be undone. */
    data class Trashed(val ids: List<String>) : LibraryEvent
    /** [title]: of the first of them. */
    data class Restored(val count: Int, val title: String) : LibraryEvent
    /** [inCopy]: the copy on the tablet still has all of the notebooks. */
    data class DeletedForever(val count: Int, val inCopy: Boolean = false) : LibraryEvent

    /** Pages or recordings came back into the notebook [title]; [failed] says that some could not. */
    data class ItemsRestored(val pages: Int, val recordings: Int, val title: String, val failed: Boolean) : LibraryEvent
    data class ItemsDeleted(val count: Int) : LibraryEvent
    data class TrashEmptied(val inCopy: Boolean = false) : LibraryEvent
    /** [undo] (document → folder it came from) is set when the move can be undone from the snackbar. */
    data class Moved(val count: Int, val folderName: String?, val undo: Map<String, String?>? = null) : LibraryEvent
    /** The folder [id] moved into the folder [targetName] (null = out of all folders); [from] is where it was. */
    data class FolderMoved(val id: String, val name: String, val targetName: String?, val from: String?) : LibraryEvent
    data class Duplicated(val count: Int) : LibraryEvent
    /** A notebook could not be made: its paper did not fit into the storage. */
    data object NotCreated : LibraryEvent
    data class FolderDeleted(val name: String, val trashedDocuments: Int) : LibraryEvent
    data object ExportSaved : LibraryEvent
}
